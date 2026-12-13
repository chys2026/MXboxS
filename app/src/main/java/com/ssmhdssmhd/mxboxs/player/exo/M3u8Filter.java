package com.ssmhdssmhd.mxboxs.player.exo;

import androidx.annotation.Nullable;
import android.util.Log;

import com.ssmhdssmhd.mxboxs.setting.Setting;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * M3U8 广告过滤核心：在 ExoPlayer 解析清单前对文本做两轮净化。
 * 移植自 whitebox M3u8.purify()，增加自定义正则片段消费。
 */
public final class M3u8Filter {

    private static final String TAG = "M3u8Filter";

    private static final String TAG_DISCONTINUITY = "#EXT-X-DISCONTINUITY";
    private static final String TAG_MEDIA_DURATION = "#EXTINF";
    private static final String TAG_ENDLIST = "#EXT-X-ENDLIST";
    private static final String TAG_KEY = "#EXT-X-KEY";
    private static final String TAG_MAP = "#EXT-X-MAP";
    private static final String TAG_CUE_OUT = "#EXT-X-CUE-OUT";
    private static final String TAG_CUE_IN = "#EXT-X-CUE-IN";
    private static final String TAG_DATERANGE = "#EXT-X-DATERANGE";

    private static final Pattern REGEX_MEDIA_DURATION = Pattern.compile("#EXTINF:([\\d.]+)\\b");
    private static final Pattern REGEX_X_DISCONTINUITY = Pattern.compile(
            "#EXT-X-DISCONTINUITY[\\s\\S]*?(?=#EXT-X-DISCONTINUITY|$)");

    private static final Pattern REGEX_AD_SEGMENT_URI = Pattern.compile(
            "(?i)(^|[/?&=_.-])(ads?|adv|advert(ise(ment)?)?|commercial|preroll|pre-roll|midroll|mid-roll|postroll|post-roll|sponsor|scte|vast|vmap|interstitial|bumper)([/?&=_.-]|$)"
    );

    private static final String[] AD_DOMAIN_KEYWORDS = {
            "adservice", "adserver", "adsystem", "doubleclick", "googlesyndication",
            "advertising", "2mdn.net", "moatads", "scorecardresearch", "quantserve"
    };

    public static final class Result {
        @Nullable public final String content;
        public final int removedSegments;
        public final boolean filtered;

        Result(@Nullable String content, int removedSegments, boolean filtered) {
            this.content = content;
            this.removedSegments = removedSegments;
            this.filtered = filtered;
        }

        @Override
        public String toString() {
            return "Result{filtered=" + filtered + ", removed=" + removedSegments + "}";
        }
    }

    /**
     * 主入口：对 M3U8 清单文本做广告净化。
     *
     * @param baseUrl   原始 M3U8 URL（用于解析相对路径 TS 段）
     * @param m3u8Text  完整 M3U8 文本
     * @return 净化结果；若无需过滤则 content 为原文、filtered=false
     */
    public static Result purify(@Nullable String baseUrl, @Nullable String m3u8Text) {
        if (m3u8Text == null || m3u8Text.length() == 0) return new Result(null, 0, false);
        if (m3u8Text.startsWith("\ufeff")) m3u8Text = m3u8Text.substring(1);
        if (!m3u8Text.startsWith("#EXTM3U")) return new Result(m3u8Text, 0, false);

        int totalSegments = countSegments(m3u8Text);
        int[] adCount = {0};

        String result = removeMinorityUrl(baseUrl, m3u8Text, adCount);
        if (result == null || adCount[0] == 0) {
            result = applyAdRegex(baseUrl, m3u8Text, adCount);
        } else {
            result = applyAdRegex(baseUrl, result, adCount);
        }

        result = keepEndList(m3u8Text, result);

        if (totalSegments > 0 && adCount[0] > totalSegments * 0.3) {
            Log.w(TAG, "suspicious removal ratio " + adCount[0] + "/" + totalSegments + ", fallback to original");
            return new Result(m3u8Text, 0, false);
        }

        if (adCount[0] > 0 && !isPlayableMediaPlaylist(result)) {
            Log.w(TAG, "invalid playlist after filter, fallback to original");
            return new Result(m3u8Text, 0, false);
        }

        boolean filtered = adCount[0] > 0 && !m3u8Text.equals(result);
        if (filtered) Log.i(TAG, "purified: removed " + adCount[0] + " segments");
        return new Result(result, adCount[0], filtered);
    }

    // ---- 第一轮：少数派 CDN 剔除 ----

    private static @Nullable String removeMinorityUrl(@Nullable String baseUrl, String m3u8, int[] adCount) {
        String[] lines = splitLines(m3u8);
        HashMap<String, Integer> preUrlMap = new HashMap<>();

        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.length() == 0 || trimmed.charAt(0) == '#') continue;
            String absoluteUrl = toAbsoluteUrl(baseUrl, trimmed);
            int ilast = absoluteUrl.lastIndexOf('.');
            if (ilast <= 4) continue;
            String preUrl = absoluteUrl.substring(0, ilast - 4);
            preUrlMap.put(preUrl, preUrlMap.getOrDefault(preUrl, 0) + 1);
        }

        if (preUrlMap.size() <= 1) return null;

        boolean domainFiltering = false;
        if (maxPercent(preUrlMap) < 0.8) {
            preUrlMap.clear();
            for (String line : lines) {
                String trimmed = line.trim();
                if (trimmed.length() == 0 || trimmed.charAt(0) == '#') continue;
                String absoluteUrl = toAbsoluteUrl(baseUrl, trimmed);
                if (!absoluteUrl.startsWith("http://") && !absoluteUrl.startsWith("https://")) return null;
                int ifirst = absoluteUrl.indexOf('/', 9);
                if (ifirst <= 0) continue;
                String host = absoluteUrl.substring(0, ifirst);
                preUrlMap.put(host, preUrlMap.getOrDefault(host, 0) + 1);
            }
            if (preUrlMap.size() <= 1) return null;
            if (maxPercent(preUrlMap) < 0.8) return null;
            boolean allExceed = true;
            for (int c : preUrlMap.values()) { if (c <= 15) { allExceed = false; break; } }
            if (allExceed) return null;
            domainFiltering = true;
        }

        int maxTimes = 0;
        String maxKey = "";
        for (Map.Entry<String, Integer> e : preUrlMap.entrySet()) {
            if (e.getValue() > maxTimes) { maxTimes = e.getValue(); maxKey = e.getKey(); }
        }
        if (maxTimes == 0) return null;

        int totalSegments = countSegments(m3u8);
        StringBuilder filtered = new StringBuilder();
        List<String> pendingTags = new ArrayList<>();
        int removed = 0;

        for (String line : lines) {
            String item = line.trim();
            if (item.length() == 0) {
                if (pendingTags.isEmpty()) filtered.append(line).append('\n');
                else pendingTags.add(line);
                continue;
            }
            if (item.charAt(0) == '#') {
                if (isSegmentTag(item)) pendingTags.add(line);
                else {
                    for (String p : pendingTags) filtered.append(p).append('\n');
                    pendingTags.clear();
                    filtered.append(line).append('\n');
                }
                continue;
            }
            String absoluteUrl = toAbsoluteUrl(baseUrl, item);
            if (shouldKeep(absoluteUrl, domainFiltering, maxKey, preUrlMap)) {
                for (String p : pendingTags) filtered.append(p).append('\n');
                pendingTags.clear();
                filtered.append(absoluteUrl).append('\n');
            } else {
                pendingTags.clear();
                removed++;
            }
        }
        for (String p : pendingTags) filtered.append(p).append('\n');

        adCount[0] += removed;
        if (totalSegments > 0 && removed > totalSegments * 0.3) {
            adCount[0] -= removed;
            return null;
        }
        return filtered.toString();
    }

    // ---- 第二轮：广告正则扫描（含自定义片段）----

    private static String applyAdRegex(@Nullable String baseUrl, String m3u8, int[] adCount) {
        m3u8 = resolveContent(baseUrl, m3u8);
        m3u8 = cleanCommonAdMarkers(m3u8, adCount);

        if (hasEndList(m3u8) && m3u8.contains(TAG_DISCONTINUITY)) {
            m3u8 = cleanDecimalPrecisionGroups(m3u8, adCount);
            m3u8 = cleanFrameRateGroups(m3u8, adCount);
        }

        int before = adCount[0];
        m3u8 = cleanDiscontinuityGroups(m3u8, adCount);
        if (adCount[0] == before) {
            m3u8 = applyCustomSnippets(m3u8, adCount);
        }
        return applyCustomRules(baseUrl, m3u8, adCount);
    }

    private static String applyCustomRules(@Nullable String baseUrl, String m3u8, int[] adCount) {
        List<Setting.CustomFilterRule> rules = Setting.getCustomFilterRules();
        if (rules.isEmpty()) return m3u8;
        int before = adCount[0];
        String[] lines = splitLines(m3u8);
        StringBuilder filtered = new StringBuilder();
        List<String> pendingTags = new ArrayList<>();
        for (String line : lines) {
            String item = line.trim();
            if (item.isEmpty()) {
                if (pendingTags.isEmpty()) filtered.append(line).append('\n');
                else pendingTags.add(line);
            } else if (item.charAt(0) == '#') {
                if (isSegmentTag(item)) pendingTags.add(line);
                else if (!pendingTags.isEmpty()) pendingTags.add(line);
                else filtered.append(line).append('\n');
            } else {
                String absoluteUrl = toAbsoluteUrl(baseUrl, item);
                boolean blocked = false;
                String lowerUrl = absoluteUrl.toLowerCase(java.util.Locale.ROOT);
                for (Setting.CustomFilterRule rule : rules) {
                    if (rule.type == Setting.CustomFilterRule.DOMAIN) {
                        String host = getHost(absoluteUrl).toLowerCase(java.util.Locale.ROOT);
                        String domain = rule.value.toLowerCase(java.util.Locale.ROOT);
                        blocked = host.equals(domain) || host.endsWith("." + domain);
                    } else {
                        blocked = lowerUrl.contains(rule.value.toLowerCase(java.util.Locale.ROOT));
                    }
                    if (blocked) break;
                }
                if (blocked) {
                    pendingTags.clear();
                    adCount[0]++;
                } else {
                    for (String tag : pendingTags) filtered.append(tag).append('\n');
                    pendingTags.clear();
                    filtered.append(line).append('\n');
                }
            }
        }
        for (String tag : pendingTags) filtered.append(tag).append('\n');
        if (adCount[0] == before) return m3u8;
        if (!isPlayableMediaPlaylist(filtered.toString())) {
            adCount[0] = before;
            return m3u8;
        }
        return filtered.toString();
    }

    private static String getHost(String url) {
        try {
            return new java.net.URI(url).getHost() == null ? url : new java.net.URI(url).getHost();
        } catch (Exception e) {
            return url;
        }
    }

    /** 把用户自定义正则片段逐行应用，命中即整段删除。 */
    private static String applyCustomSnippets(String m3u8, int[] adCount) {
        String snippets = Setting.getCustomFilterSnippets();
        if (snippets == null || snippets.trim().isEmpty()) return m3u8;

        for (String raw : snippets.split("\n")) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            try {
                Pattern p = Pattern.compile(line, Pattern.MULTILINE);
                Matcher m = p.matcher(m3u8);
                while (m.find()) {
                    String matched = m.group();
                    Matcher durM = REGEX_MEDIA_DURATION.matcher(matched);
                    int cnt = 0;
                    while (durM.find()) cnt++;
                    m3u8 = m3u8.replace(matched, "");
                    adCount[0] += cnt;
                }
            } catch (Exception e) {
                Log.w(TAG, "invalid custom snippet: " + line, e);
            }
        }
        return m3u8;
    }

    private static String cleanCommonAdMarkers(String m3u8, int[] adCount) {
        StringBuilder sb = new StringBuilder();
        List<String> pending = new ArrayList<>();
        boolean inAdBreak = false;
        boolean changed = false;

        for (String raw : m3u8.split("\n", -1)) {
            String item = raw.trim();
            if (item.length() == 0) {
                if (pending.isEmpty()) sb.append(raw).append('\n');
                else pending.add(raw);
                continue;
            }
            if (item.startsWith("#")) {
                if (item.startsWith(TAG_CUE_IN)) {
                    if (inAdBreak || hasAdSignal(pending)) {
                        inAdBreak = false;
                        pending.clear();
                        changed = true;
                        continue;
                    }
                }
                if (isAdBreakStart(item)) {
                    flush(sb, pending);
                    inAdBreak = true;
                    pending.add(raw);
                    changed = true;
                    continue;
                }
                if (inAdBreak) {
                    pending.add(raw);
                    changed = true;
                    continue;
                }
                if (isStandaloneAdTag(item)) {
                    flush(sb, pending);
                    adCount[0] += 1;
                    changed = true;
                    continue;
                }
                if (isSegmentTag(item) || isAdSignalTag(item)) {
                    pending.add(raw);
                } else {
                    flush(sb, pending);
                    sb.append(raw).append('\n');
                }
                continue;
            }
            if (inAdBreak || hasAdSignal(pending) || isAdSegmentUri(item) || hasAdDomain(item)) {
                pending.clear();
                adCount[0] += 1;
                changed = true;
                continue;
            }
            flush(sb, pending);
            sb.append(raw).append('\n');
        }
        if (!inAdBreak) flush(sb, pending);
        return changed ? sb.toString() : m3u8;
    }

    // ---- 小数精度检测 ----

    private static String cleanDecimalPrecisionGroups(String m3u8, int[] adCount) {
        List<Group> groups = buildGroups(m3u8);
        if (groups.size() < 2) return m3u8;

        Map<Integer, Integer> precisionCounts = new HashMap<>();
        int totalSegments = 0;
        for (Group g : groups) {
            for (String raw : g.lines) {
                int prec = getDecimalPrecision(raw);
                if (prec < 0) continue;
                totalSegments++;
                precisionCounts.put(prec, precisionCounts.getOrDefault(prec, 0) + 1);
            }
        }
        if (totalSegments < 8 || precisionCounts.size() < 2) return m3u8;

        int majorPrec = -1, majorCount = 0;
        for (Map.Entry<Integer, Integer> e : precisionCounts.entrySet()) {
            if (e.getValue() > majorCount) { majorPrec = e.getKey(); majorCount = e.getValue(); }
        }
        if (majorPrec < 0 || majorCount * 1.0 / totalSegments < 0.7) return m3u8;

        boolean[] removeGroups = new boolean[groups.size()];
        int removable = 0;
        for (int i = 0; i < groups.size(); i++) {
            Group g = groups.get(i);
            if (i == groups.size() - 1 || g.segmentCount == 0 || g.segmentCount > 12) continue;
            int mismatched = 0, total = 0;
            for (String raw : g.lines) {
                int prec = getDecimalPrecision(raw);
                if (prec < 0) continue;
                total++;
                if (prec != majorPrec) mismatched++;
            }
            if (total > 0 && mismatched == total) {
                removeGroups[i] = true;
                removable += g.segmentCount;
            }
        }
        if (removable == 0 || removable > totalSegments * 0.3) return m3u8;

        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < groups.size(); i++) {
            if (removeGroups[i]) {
                adCount[0] += groups.get(i).segmentCount;
            } else {
                groups.get(i).appendTo(sb);
            }
        }
        return sb.toString();
    }

    // ---- 帧率检测 ----

    private static String cleanFrameRateGroups(String m3u8, int[] adCount) {
        List<Group> groups = buildGroups(m3u8);
        if (groups.size() < 2) return m3u8;

        int c30 = 0, c25 = 0, c24 = 0;
        for (Group g : groups) {
            for (String raw : g.lines) {
                BigDecimal dur = parseExtInfDuration(raw);
                if (dur == null) continue;
                int fr = getExclusiveFrameRate(dur);
                if (fr == 30) c30++;
                else if (fr == 25) c25++;
                else if (fr == 24) c24++;
            }
        }
        int max = Math.max(c30, Math.max(c25, c24));
        if (max < 2) return m3u8;
        int masterFrameRate;
        int winners = (max == c30 ? 1 : 0) + (max == c25 ? 1 : 0) + (max == c24 ? 1 : 0);
        if (winners != 1) return m3u8;
        masterFrameRate = max == c30 ? 30 : (max == c25 ? 25 : 24);

        boolean[] removeGroups = new boolean[groups.size()];
        int removable = 0;
        for (int i = 0; i < groups.size(); i++) {
            Group g = groups.get(i);
            if (i == groups.size() - 1 || g.segmentCount == 0 || g.segmentCount > 12) continue;
            int matched = 0, mismatched = 0;
            for (String raw : g.lines) {
                BigDecimal dur = parseExtInfDuration(raw);
                if (dur == null) continue;
                int fr = getExclusiveFrameRate(dur);
                if (fr == masterFrameRate) matched++;
                else if (fr != 0) mismatched++;
            }
            if (mismatched > 0 && mismatched >= matched) {
                removeGroups[i] = true;
                removable += g.segmentCount;
            }
        }
        if (removable == 0) return m3u8;

        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < groups.size(); i++) {
            if (removeGroups[i]) adCount[0] += groups.get(i).segmentCount;
            else groups.get(i).appendTo(sb);
        }
        return sb.toString();
    }

    // ---- DISCONTINUITY 分组过滤 ----

    private static String cleanDiscontinuityGroups(String m3u8, int[] adCount) {
        List<Group> groups = buildGroups(m3u8);
        if (groups.size() < 3) return m3u8;

        Group main = null;
        for (Group g : groups) {
            if (g.segmentCount == 0) continue;
            if (main == null || g.score() > main.score()) main = g;
        }
        if (main == null || main.segmentCount < 3) return m3u8;

        StringBuilder sb = new StringBuilder();
        boolean changed = false;
        for (int i = 0; i < groups.size(); i++) {
            Group g = groups.get(i);
            if (g == main || g.segmentCount == 0) {
                g.appendTo(sb);
                continue;
            }
            boolean shortGroup = g.segmentCount <= 2
                    || (main.totalDuration > 0 && g.totalDuration > 0
                        && g.totalDuration < main.totalDuration * 0.18);
            boolean diffHost = main.host.length() > 0 && g.host.length() > 0
                    && !main.host.equals(g.host);
            boolean diffPath = main.pathPrefix.length() > 0 && g.pathPrefix.length() > 0
                    && !main.pathPrefix.equals(g.pathPrefix);
            boolean isolated = diffPath && isIsolatedPathChange(groups, i, g);
            boolean hasAdFeature = g.adLikeCount > 0 || hasAdDomain(g.host) || isAdSegmentUri(g.pathPrefix);
            boolean adLike = hasAdFeature || diffHost || isolated || (g.segmentCount <= 2 && diffPath);
            if ((shortGroup || isolated) && adLike) {
                adCount[0] += g.segmentCount;
                changed = true;
            } else {
                g.appendTo(sb);
            }
        }
        return changed ? sb.toString() : m3u8;
    }

    // ---- 工具方法 ----

    private static int countSegments(String m3u8) {
        int count = 0;
        for (String line : m3u8.split("\n")) {
            String t = line.trim();
            if (t.length() > 0 && t.charAt(0) != '#') count++;
        }
        return count;
    }

    private static double maxPercent(Map<String, Integer> map) {
        int max = 0, total = 0;
        for (int v : map.values()) {
            if (v > max) max = v;
            total += v;
        }
        return total == 0 ? 0 : max * 1.0 / total;
    }

    private static boolean isSegmentTag(String line) {
        if (line.startsWith("#EXT-X-DISCONTINUITY-SEQUENCE")) return false;
        return line.startsWith(TAG_MEDIA_DURATION)
                || line.startsWith("#EXT-X-BYTERANGE")
                || line.startsWith("#EXT-X-PROGRAM-DATE-TIME")
                || line.startsWith(TAG_DISCONTINUITY)
                || line.startsWith("#EXT-X-PART")
                || line.startsWith("#EXT-X-PRELOAD-HINT");
    }

    private static boolean isAdBreakStart(String line) {
        return line.startsWith(TAG_CUE_OUT);
    }

    private static boolean isAdSignalTag(String line) {
        return line.startsWith("#EXT-OATCLS-SCTE35")
                || line.startsWith("#EXT-X-SCTE35")
                || line.startsWith("#EXT-X-SPLICEPOINT-SCTE35")
                || line.startsWith("#EXT-X-CUE")
                || line.startsWith("#EXT-X-VMAP-AD-BREAK")
                || line.startsWith("#EXT-X-AD");
    }

    private static boolean isStandaloneAdTag(String line) {
        if (!line.startsWith(TAG_DATERANGE)) return false;
        return isAdLikeText(line) || line.contains("X-ASSET-URI") || line.contains("X-ASSET-LIST");
    }

    private static boolean isAdLikeText(String line) {
        String lower = line.toLowerCase();
        return lower.contains("scte") || lower.contains("cue")
                || lower.contains("interstitial") || lower.contains("vmap")
                || lower.contains("vast") || lower.contains("advert")
                || lower.contains("commercial") || lower.contains("preroll")
                || lower.contains("midroll") || lower.contains("postroll")
                || lower.contains("bumper");
    }

    private static boolean isAdSegmentUri(String line) {
        return REGEX_AD_SEGMENT_URI.matcher(line).find();
    }

    private static boolean hasAdDomain(String url) {
        if (url == null) return false;
        String lower = url.toLowerCase();
        for (String kw : AD_DOMAIN_KEYWORDS) {
            if (lower.contains(kw)) return true;
        }
        return false;
    }

    private static boolean hasAdSignal(List<String> pending) {
        for (String line : pending) {
            String t = line.trim();
            if (isAdBreakStart(t) || isAdSignalTag(t)) return true;
        }
        return false;
    }

    private static void flush(StringBuilder sb, List<String> pending) {
        for (String line : pending) sb.append(line).append('\n');
        pending.clear();
    }

    private static String toAbsoluteUrl(@Nullable String base, String url) {
        if (url == null) return "";
        String line = url.trim();
        if (line.length() == 0) return "";
        if (line.startsWith("http://") || line.startsWith("https://")) return line;
        if (base == null || base.length() == 0) return line;
        try {
            java.net.URL baseUri = new java.net.URL(base);
            java.net.URL absolute = new java.net.URL(baseUri, line);
            return absolute.toString();
        } catch (Exception e) {
            return line;
        }
    }

    private static String resolveContent(@Nullable String baseUrl, String m3u8) {
        StringBuilder sb = new StringBuilder();
        for (String line : m3u8.split("\n")) {
            String t = line.trim();
            if (t.length() == 0) { sb.append(line).append('\n'); continue; }
            boolean shouldResolve = (!t.startsWith("#") && !t.startsWith("http"))
                    || t.startsWith(TAG_KEY) || t.startsWith(TAG_MAP);
            if (shouldResolve && baseUrl != null && baseUrl.length() > 0) {
                if (t.startsWith(TAG_KEY) || t.startsWith(TAG_MAP)) {
                    Matcher m = Pattern.compile("URI=\"(.+?)\"").matcher(t);
                    if (m.find()) {
                        String resolved = toAbsoluteUrl(baseUrl, m.group(1));
                        sb.append(t.replace(m.group(1), resolved)).append('\n');
                        continue;
                    }
                } else if (!t.startsWith("#")) {
                    sb.append(toAbsoluteUrl(baseUrl, t)).append('\n');
                    continue;
                }
            }
            sb.append(line).append('\n');
        }
        return sb.toString();
    }

    private static boolean shouldKeep(String absoluteUrl, boolean domainFiltering,
                                       String maxKey, Map<String, Integer> map) {
        if (!domainFiltering) return absoluteUrl.startsWith(maxKey);
        int ifirst = absoluteUrl.indexOf('/', 9);
        String domain = ifirst > 0 ? absoluteUrl.substring(0, ifirst) : absoluteUrl;
        int cnt = map.getOrDefault(domain, 0);
        return domain.equals(maxKey) || cnt > 15;
    }

    private static boolean isIsolatedPathChange(List<Group> groups, int index, Group group) {
        String prev = "";
        for (int i = index - 1; i >= 0; i--) {
            if (groups.get(i).segmentCount > 0) { prev = groups.get(i).pathPrefix; break; }
        }
        String next = "";
        for (int i = index + 1; i < groups.size(); i++) {
            if (groups.get(i).segmentCount > 0) { next = groups.get(i).pathPrefix; break; }
        }
        return prev.length() > 0 && prev.equals(next) && !prev.equals(group.pathPrefix);
    }

    private static String hostOf(String url) {
        if (url == null || (!url.startsWith("http://") && !url.startsWith("https://"))) return "";
        int start = url.indexOf("://") + 3;
        int end = url.indexOf('/', start);
        return end > start ? url.substring(start, end) : url.substring(start);
    }

    private static String pathPrefixOf(String url) {
        String clean = url;
        int q = clean.indexOf('?');
        if (q >= 0) clean = clean.substring(0, q);
        int slash = clean.lastIndexOf('/');
        return slash > 0 ? clean.substring(0, slash + 1) : "";
    }

    private static List<Group> buildGroups(String m3u8) {
        List<Group> groups = new ArrayList<>();
        Group group = new Group();
        for (String raw : m3u8.split("\n")) {
            String line = raw.trim();
            if (line.startsWith(TAG_DISCONTINUITY) && !line.startsWith("#EXT-X-DISCONTINUITY-SEQUENCE")
                    && group.hasMedia()) {
                groups.add(group);
                group = new Group();
            }
            group.add(raw);
        }
        if (group.hasMedia() || !group.lines.isEmpty()) groups.add(group);
        return groups;
    }

    private static int getDecimalPrecision(String line) {
        int start = getExtInfValueStart(line);
        if (start < 0) return -1;
        int end = getExtInfValueEnd(line, start);
        int dot = line.indexOf('.', start);
        return dot < 0 || dot >= end ? 0 : end - dot - 1;
    }

    private static int getExtInfValueStart(String line) {
        if (line == null) return -1;
        int len = line.length();
        int start = 0;
        while (start < len && line.charAt(start) <= ' ') start++;
        if (!line.startsWith(TAG_MEDIA_DURATION, start)) return -1;
        start += TAG_MEDIA_DURATION.length();
        if (start >= len || line.charAt(start) != ':') return -1;
        start++;
        while (start < len && line.charAt(start) <= ' ') start++;
        return start < len ? start : -1;
    }

    private static int getExtInfValueEnd(String line, int start) {
        int end = line.indexOf(',', start);
        if (end < 0) end = line.length();
        while (end > start && line.charAt(end - 1) <= ' ') end--;
        return end;
    }

    @Nullable
    private static BigDecimal parseExtInfDuration(String line) {
        int start = getExtInfValueStart(line);
        if (start < 0) return null;
        int end = getExtInfValueEnd(line, start);
        try {
            return new BigDecimal(line.substring(start, end)).stripTrailingZeros();
        } catch (Exception ignored) {
        }
        return null;
    }

    private static int getExclusiveFrameRate(BigDecimal duration) {
        boolean is30 = isFrameAligned(duration, 30);
        boolean is25 = isFrameAligned(duration, 25);
        boolean is24 = isFrameAligned(duration, 24);
        if (is30 && !is25 && !is24) return 30;
        if (is25 && !is30 && !is24) return 25;
        if (is24 && !is30 && !is25) return 24;
        return 0;
    }

    private static boolean isFrameAligned(BigDecimal duration, int frameRate) {
        if (duration == null) return false;
        BigDecimal fraction = duration.remainder(BigDecimal.ONE).abs().stripTrailingZeros();
        if (fraction.compareTo(BigDecimal.ZERO) == 0) return true;
        for (int scale = 3; scale <= 6; scale++) {
            BigDecimal value = fraction.setScale(scale, BigDecimal.ROUND_HALF_UP).stripTrailingZeros();
            BigDecimal expected = BigDecimal.valueOf(1.0 / frameRate).multiply(BigDecimal.valueOf(1))
                    .setScale(6, BigDecimal.ROUND_HALF_UP);
            if (value.compareTo(expected) <= 0) {
                BigDecimal frame = value.multiply(BigDecimal.valueOf(frameRate));
                if (frame.compareTo(frame.setScale(0, BigDecimal.ROUND_DOWN)) < 0) return true;
            }
        }
        return fraction.compareTo(BigDecimal.valueOf(1.0 / frameRate).add(BigDecimal.valueOf(0.01))) <= 0
                && frameRate * duration.intValue() >= duration.intValue();
    }

    private static @Nullable String keepEndList(String original, @Nullable String result) {
        if (result == null) return null;
        if (!hasEndList(original) || hasEndList(result)) return result;
        return result + (result.endsWith("\n") ? "" : "\n") + TAG_ENDLIST + "\n";
    }

    private static boolean hasEndList(String content) {
        if (content == null) return false;
        for (String raw : content.split("\n")) {
            if (raw.trim().startsWith(TAG_ENDLIST)) return true;
        }
        return false;
    }

    private static boolean isPlayableMediaPlaylist(String content) {
        if (content == null || !content.startsWith("#EXTM3U")) return false;
        int mediaCount = 0;
        boolean pendingExtInf = false;
        for (String raw : content.split("\n")) {
            String line = raw.trim();
            if (line.length() == 0) continue;
            if (line.startsWith(TAG_MEDIA_DURATION)) {
                if (pendingExtInf) return false;
                pendingExtInf = true;
            } else if (!line.startsWith("#")) {
                mediaCount++;
                pendingExtInf = false;
            } else if (line.startsWith(TAG_ENDLIST) && pendingExtInf) {
                return false;
            }
        }
        return mediaCount > 0 && !pendingExtInf;
    }

    private static String[] splitLines(String m3u8) {
        String sep = m3u8.contains("\r\n") ? "\r\n" : "\n";
        return m3u8.split(sep);
    }

    private static final class Group {
        final List<String> lines = new ArrayList<>();
        int segmentCount = 0;
        int adLikeCount = 0;
        double totalDuration = 0;
        String host = "";
        String pathPrefix = "";

        void add(String raw) {
            lines.add(raw);
            String line = raw.trim();
            BigDecimal dur = parseExtInfDuration(line);
            if (dur != null) totalDuration += dur.doubleValue();
            if (line.length() == 0 || line.startsWith("#")) {
                if (isAdSignalTag(line) || isStandaloneAdTag(line)) adLikeCount++;
                return;
            }
            segmentCount++;
            if (isAdSegmentUri(line) || hasAdDomain(line)) adLikeCount++;
            if (host.length() == 0) host = hostOf(line);
            if (pathPrefix.length() == 0) pathPrefix = pathPrefixOf(line);
        }

        boolean hasMedia() { return segmentCount > 0; }

        void appendTo(StringBuilder sb) {
            for (String line : lines) sb.append(line).append('\n');
        }

        double score() { return totalDuration > 0 ? totalDuration : segmentCount; }
    }
}
