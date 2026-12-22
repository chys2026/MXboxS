package com.ssmhdssmhd.mxboxs.player.exo;

import android.util.Log;

import androidx.annotation.Nullable;

import com.ssmhdssmhd.mxboxs.setting.Setting;

import java.math.BigDecimal;
import java.net.URI;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 智能去广告系统：解析 HLS 媒体清单，综合多路信号识别并剔除广告片段。
 *
 * 信号按可靠度从高到低：
 *   1. 显式广告标记（CUE-OUT/IN、SCTE35、DATERANGE、VMAP）
 *   2. 广告 URL / 域名特征
 *   3. 少数派 CDN / 路径剔除（多数分片同源、少数异源为广告）
 *   4. EXTINF 小数精度分组（多数精度一致、异精度组为广告）
 *   5. 帧率对齐分组（30/25/24，异帧率组为广告）
 *   6. DISCONTINUITY 分组（短组 / 异主机 / 异路径 / 孤立路径）
 *   7. 用户自定义规则与正则片段
 *
 * 重建时保留 KEY/MAP、修正 MEDIA-SEQUENCE / DISCONTINUITY-SEQUENCE，
 * 并做删除比例上限与可播放性兜底，避免误删导致无法播放。
 */
public final class M3u8Filter {

    private static final String TAG = "M3u8Filter";
    private static final Pattern EXTINF = Pattern.compile("^#EXTINF:([0-9]+(?:\\.[0-9]+)?)");
    private static final Pattern AD_URI = Pattern.compile(
            "(?i)(^|[/?&=_.-])(adjump|ads?|adv|advert(?:isement|ising)?|commercial|preroll|pre-roll|midroll|mid-roll|postroll|post-roll|sponsor|scte|vast|vmap|interstitial|bumper)([/?&=_.-]|$)"
    );
    private static final String[] AD_HOSTS = {
            "adservice", "adserver", "adsystem", "doubleclick", "googlesyndication",
            "advertising", "2mdn.net", "moatads", "scorecardresearch", "quantserve"
    };

    // 兜底规则：始终生效的广告特征（任何档位都参与，只命中最明确的特征）
    private static final String[] FALLBACK_AD_HOSTS = {
            "doubleclick.net", "googlesyndication.com", "googleadservices.com",
            "moatads.com", "scorecardresearch.com", "quantserve.com", "2mdn.net",
            "adservice.google", "adserver.", "adsystem.", "advertising.",
            "adnxs.com", "adobedtm.com", "amazon-adsystem.com", "smaato.net",
            "adcolony.com", "applovin.com", "unityads", "vungle.com",
            "facebook.com/tr", "fbsbx.com", "youtube.com/pagead", "youtube.com/api/stats"
    };
    private static final String[] FALLBACK_AD_PATH = {
            "/adjump/", "/advert", "/ads/", "/ad/", "preroll", "pre-roll", "midroll",
            "mid-roll", "postroll", "post-roll", "-ad-", "_ad_", "sponsor"
    };

    private M3u8Filter() {}

    public static final class Result {
        @Nullable public final String content;
        public final int removedSegments;
        public final boolean filtered;

        Result(@Nullable String content, int removedSegments, boolean filtered) {
            this.content = content;
            this.removedSegments = removedSegments;
            this.filtered = filtered;
        }

        @Override public String toString() {
            return "Result{filtered=" + filtered + ", removed=" + removedSegments + "}";
        }
    }

    public static Result purify(@Nullable String baseUrl, @Nullable String text) {
        if (text == null || text.isEmpty()) return new Result(text, 0, false);
        if (text.startsWith("\ufeff")) text = text.substring(1);
        if (!text.startsWith("#EXTM3U") || isMasterPlaylist(text)) return new Result(text, 0, false);

        String newline = text.contains("\r\n") ? "\r\n" : "\n";
        String[] lines = text.split("\\r?\\n", -1);
        List<String> header = new ArrayList<>();
        List<String> trailer = new ArrayList<>();
        List<Segment> segments = new ArrayList<>();
        List<String> pending = new ArrayList<>();
        int group = 0;
        boolean inCueBreak = false;
        boolean pendingDiscontinuity = false;

        for (String raw : lines) {
            String line = raw.trim();
            if (line.startsWith("#EXT-X-CUE-OUT")) {
                inCueBreak = true;
                pending.add(raw);
                continue;
            }
            if (line.startsWith("#EXT-X-DATERANGE") && isAdMarker(line)) {
                String lower = line.toLowerCase(Locale.ROOT);
                if (lower.contains("scte35-out")) inCueBreak = true;
                if (lower.contains("scte35-in")) inCueBreak = false;
                pending.add(raw);
                continue;
            }
            if (line.startsWith("#EXT-X-CUE-IN")) {
                pending.add(raw);
                inCueBreak = false;
                continue;
            }
            if (line.startsWith("#EXT-X-DISCONTINUITY") && !line.startsWith("#EXT-X-DISCONTINUITY-SEQUENCE")) {
                group++;
                pendingDiscontinuity = true;
                pending.add(raw);
                continue;
            }
            if (line.isEmpty() || line.startsWith("#")) {
                if (isSegmentMetadata(line)) pending.add(raw);
                else if (segments.isEmpty() && pending.isEmpty()) header.add(raw);
                else pending.add(raw);
                continue;
            }

            Segment segment = new Segment(raw, pending, durationOf(pending), group);
            segment.extinfLine = extinfOf(pending);
            segment.discontinuityBefore = pendingDiscontinuity;
            segment.inCueBreak = inCueBreak;
            segment.ad = inCueBreak || hasCueOut(pending) || hasAdMarker(pending);
            segment.uriAd = hasAdUri(baseUrl, raw);
            if (segment.uriAd) segment.ad = true;
            segments.add(segment);
            pending = new ArrayList<>();
            pendingDiscontinuity = false;
        }
        if (!pending.isEmpty()) {
            if (segments.isEmpty()) header.addAll(pending);
            else trailer.addAll(pending);
        }
        if (segments.isEmpty()) return new Result(text, 0, false);

        enrichSegments(baseUrl, segments);
        int level = Setting.getAdFilterLevel();
        if (level >= Setting.AD_FILTER_LEVEL_BALANCED) {
            markMinorityUrl(segments, level == Setting.AD_FILTER_LEVEL_HIGH);
            markPrecisionGroups(segments, hasEndList(trailer, text));
            markFrameRateGroups(segments, hasEndList(trailer, text));
            markDiscontinuityGroups(segments, level == Setting.AD_FILTER_LEVEL_HIGH,
                    hasEndList(trailer, text));
        }
        markCustomRules(baseUrl, segments);
        markFallbackAds(segments);

        int removeCount = 0;
        double removedDuration = 0;
        int firstKept = -1;
        for (int i = 0; i < segments.size(); i++) {
            Segment segment = segments.get(i);
            if (segment.ad) {
                removeCount++;
                removedDuration += segment.duration;
            } else if (firstKept < 0) firstKept = i;
        }
        double cap = level == Setting.AD_FILTER_LEVEL_LOW ? 0.20
                : level == Setting.AD_FILTER_LEVEL_HIGH ? 0.40 : 0.30;
        if (removeCount == 0 || firstKept < 0 || removeCount > Math.max(1, (int) Math.floor(segments.size() * cap))) {
            return new Result(text, 0, false);
        }

        String filtered = rebuild(header, trailer, segments, firstKept, newline);
        if (!isPlayable(filtered)) return new Result(text, 0, false);
        Log.i(TAG, "removed=" + removeCount + ", duration=" + String.format(Locale.ROOT, "%.1f", removedDuration) + "s");
        return new Result(filtered, removeCount, !text.equals(filtered));
    }

    private static void enrichSegments(@Nullable String baseUrl, List<Segment> segments) {
        for (Segment segment : segments) {
            segment.absoluteUri = resolve(baseUrl, segment.uri);
            segment.host = hostOf(segment.absoluteUri);
            segment.pathPrefix = pathPrefixOf(segment.absoluteUri);
            BigDecimal duration = parseExtInfDuration(segment.extinfLine);
            if (duration != null) {
                segment.frameRate = getExclusiveFrameRate(duration);
                segment.precision = getDecimalPrecision(segment.extinfLine);
            }
        }
    }

    // ---- 信号 3：少数派 CDN / 路径剔除 ----

    private static void markMinorityUrl(List<Segment> segments, boolean aggressive) {
        double ratioThreshold = aggressive ? 0.7 : 0.8;
        Map<String, Integer> preUrlCount = new HashMap<>();
        for (Segment segment : segments) {
            String preUrl = preUrlOf(segment.absoluteUri);
            if (preUrl != null) preUrlCount.merge(preUrl, 1, Integer::sum);
        }
        if (preUrlCount.size() > 1 && maxRatio(preUrlCount) >= ratioThreshold) {
            String main = maxKey(preUrlCount);
            for (Segment segment : segments) {
                String preUrl = preUrlOf(segment.absoluteUri);
                if (preUrl != null && !preUrl.equals(main)) segment.ad = true;
            }
            return;
        }

        Map<String, Integer> hostCount = new HashMap<>();
        for (Segment segment : segments) {
            if (!segment.host.isEmpty() && segment.absoluteUri.startsWith("http")) {
                hostCount.merge(segment.host, 1, Integer::sum);
            }
        }
        if (hostCount.size() <= 1 || maxRatio(hostCount) < ratioThreshold) return;
        int hostLimit = aggressive ? 20 : 15;
        boolean allExceed = true;
        for (int count : hostCount.values()) if (count <= hostLimit) { allExceed = false; break; }
        if (allExceed) return;
        String main = maxKey(hostCount);
        for (Segment segment : segments) {
            if (!segment.host.isEmpty() && !segment.host.equals(main) && hostCount.getOrDefault(segment.host, 0) <= hostLimit) {
                segment.ad = true;
            }
        }
    }

    private static String preUrlOf(String url) {
        int lastDot = url.lastIndexOf('.');
        if (lastDot <= 4) return null;
        return url.substring(0, lastDot - 4);
    }

    private static double maxRatio(Map<String, Integer> map) {
        int max = 0, total = 0;
        for (int value : map.values()) {
            if (value > max) max = value;
            total += value;
        }
        return total == 0 ? 0 : max * 1.0 / total;
    }

    private static String maxKey(Map<String, Integer> map) {
        int max = -1;
        String key = "";
        for (Map.Entry<String, Integer> entry : map.entrySet()) {
            if (entry.getValue() > max) {
                max = entry.getValue();
                key = entry.getKey();
            }
        }
        return key;
    }

    private static int modeKey(Map<Integer, Integer> map) {
        int max = -1, key = -1;
        for (Map.Entry<Integer, Integer> entry : map.entrySet()) {
            if (entry.getValue() > max) {
                max = entry.getValue();
                key = entry.getKey();
            }
        }
        return key;
    }

    // ---- 信号 4：EXTINF 小数精度分组 ----

    private static void markPrecisionGroups(List<Segment> segments, boolean hasEndList) {
        if (!hasEndList) return;
        Map<Integer, Integer> precisionCounts = new HashMap<>();
        int total = 0;
        for (Segment segment : segments) {
            if (segment.precision < 0) continue;
            total++;
            precisionCounts.merge(segment.precision, 1, Integer::sum);
        }
        if (total < 8 || precisionCounts.size() < 2) return;
        int majorPrec = modeKey(precisionCounts);
        int majorCount = precisionCounts.getOrDefault(majorPrec, 0);
        if (majorPrec < 0 || majorCount * 1.0 / total < 0.7) return;

        Map<Integer, GroupInfo> groups = buildGroupInfo(segments);
        int size = groups.size();
        int index = 0;
        for (Map.Entry<Integer, GroupInfo> entry : groups.entrySet()) {
            GroupInfo groupInfo = entry.getValue();
            int groupIndex = index++;
            if (groupIndex == size - 1 || groupInfo.count == 0 || groupInfo.count > 12) continue;
            int mismatched = 0, totalInGroup = 0;
            for (Segment segment : segments) {
                if (segment.group != entry.getKey()) continue;
                if (segment.precision < 0) continue;
                totalInGroup++;
                if (segment.precision != majorPrec) mismatched++;
            }
            if (totalInGroup > 0 && mismatched == totalInGroup) {
                for (Segment segment : segments) if (segment.group == entry.getKey()) segment.ad = true;
            }
        }
    }

    // ---- 信号 5：帧率对齐分组 ----

    private static void markFrameRateGroups(List<Segment> segments, boolean hasEndList) {
        if (!hasEndList) return;
        int c30 = 0, c25 = 0, c24 = 0;
        for (Segment segment : segments) {
            if (segment.frameRate == 30) c30++;
            else if (segment.frameRate == 25) c25++;
            else if (segment.frameRate == 24) c24++;
        }
        int max = Math.max(c30, Math.max(c25, c24));
        if (max < 2) return;
        int winners = (max == c30 ? 1 : 0) + (max == c25 ? 1 : 0) + (max == c24 ? 1 : 0);
        if (winners != 1) return;
        int master = max == c30 ? 30 : (max == c25 ? 25 : 24);

        Map<Integer, GroupInfo> groups = buildGroupInfo(segments);
        int size = groups.size();
        int index = 0;
        for (Map.Entry<Integer, GroupInfo> entry : groups.entrySet()) {
            GroupInfo groupInfo = entry.getValue();
            int groupIndex = index++;
            if (groupIndex == size - 1 || groupInfo.count == 0 || groupInfo.count > 12) continue;
            int matched = 0, mismatched = 0;
            for (Segment segment : segments) {
                if (segment.group != entry.getKey()) continue;
                if (segment.frameRate == master) matched++;
                else if (segment.frameRate != 0) mismatched++;
            }
            if (mismatched > 0 && mismatched >= matched) {
                for (Segment segment : segments) if (segment.group == entry.getKey()) segment.ad = true;
            }
        }
    }

    // ---- 信号 6：DISCONTINUITY 分组 ----

    private static void markDiscontinuityGroups(List<Segment> segments, boolean aggressive, boolean endList) {
        Map<Integer, GroupInfo> groups = buildGroupInfo(segments);
        if (groups.size() < 2) return;
        GroupInfo main = null;
        for (GroupInfo groupInfo : groups.values()) {
            if (groupInfo.count == 0) continue;
            if (main == null || score(groupInfo) > score(main)) main = groupInfo;
        }
        if (main == null || main.count < 3) return;

        int shortCountLimit = aggressive ? 3 : 2;
        double durationRatio = aggressive ? 0.25 : 0.18;
        for (Map.Entry<Integer, GroupInfo> entry : groups.entrySet()) {
            GroupInfo groupInfo = entry.getValue();
            int group = entry.getKey();
            if (groupInfo == main || groupInfo.count == 0) continue;

            boolean shortGroup = groupInfo.count <= shortCountLimit
                    || (main.totalDuration > 0 && groupInfo.totalDuration > 0
                        && groupInfo.totalDuration < main.totalDuration * durationRatio);
            boolean diffHost = !main.host.isEmpty() && !groupInfo.host.isEmpty() && !main.host.equals(groupInfo.host);
            boolean diffPath = !main.pathPrefix.isEmpty() && !groupInfo.pathPrefix.isEmpty()
                    && !main.pathPrefix.equals(groupInfo.pathPrefix);
            boolean isolated = diffPath && isIsolatedPathChange(groups, group, groupInfo);
            boolean hasAdFeature = groupInfo.adLike > 0 || hasAdDomain(groupInfo.host) || isAdSegmentUri(groupInfo.pathPrefix);
            boolean shortBreak = groupInfo.count <= shortCountLimit
                    && groupInfo.totalDuration > 0 && groupInfo.totalDuration <= 30
                    && main.totalDuration > groupInfo.totalDuration * 2;
            if (!endList) shortBreak = false;
            boolean adLike = hasAdFeature || diffHost || isolated || (groupInfo.count <= shortCountLimit && diffPath)
                    || shortBreak;

            if ((shortGroup || isolated) && adLike) {
                for (Segment segment : segments) if (segment.group == group) segment.ad = true;
            }
        }
    }

    private static boolean isIsolatedPathChange(Map<Integer, GroupInfo> groups, int group, GroupInfo groupInfo) {
        String prev = pathPrefixOfNeighbor(groups, group, -1);
        String next = pathPrefixOfNeighbor(groups, group, 1);
        return !prev.isEmpty() && prev.equals(next) && !prev.equals(groupInfo.pathPrefix);
    }

    private static String pathPrefixOfNeighbor(Map<Integer, GroupInfo> groups, int group, int step) {
        int current = group + step;
        while (groups.containsKey(current)) {
            GroupInfo neighbor = groups.get(current);
            if (neighbor != null && neighbor.count > 0 && !neighbor.pathPrefix.isEmpty()) return neighbor.pathPrefix;
            current += step;
        }
        return "";
    }

    private static double score(GroupInfo groupInfo) {
        return groupInfo.totalDuration > 0 ? groupInfo.totalDuration : groupInfo.count;
    }

    private static Map<Integer, GroupInfo> buildGroupInfo(List<Segment> segments) {
        Map<Integer, GroupInfo> groups = new LinkedHashMap<>();
        for (Segment segment : segments) {
            GroupInfo groupInfo = groups.get(segment.group);
            if (groupInfo == null) {
                groupInfo = new GroupInfo();
                groups.put(segment.group, groupInfo);
            }
            groupInfo.count++;
            groupInfo.totalDuration += segment.duration;
            if (segment.uriAd || hasAdDomain(segment.host)) groupInfo.adLike++;
            if (groupInfo.host.isEmpty()) groupInfo.host = segment.host;
            if (groupInfo.pathPrefix.isEmpty()) groupInfo.pathPrefix = segment.pathPrefix;
        }
        return groups;
    }

    // ---- 信号 7：自定义规则与正则 ----

    private static void markCustomRules(@Nullable String baseUrl, List<Segment> segments) {
        List<Setting.CustomFilterRule> rules = Setting.getCustomFilterRules();
        List<Pattern> snippetPatterns = new ArrayList<>();
        List<Integer> snippetScopes = new ArrayList<>();
        for (Setting.FilterSnippet snippet : Setting.getFilterSnippets()) {
            if (!snippet.enabled || snippet.pattern.isEmpty()) continue;
            try {
                snippetPatterns.add(Pattern.compile(snippet.pattern, Pattern.CASE_INSENSITIVE));
                snippetScopes.add(snippet.scope);
            } catch (Exception e) {
                Log.w(TAG, "invalid filter snippet: " + snippet.pattern);
            }
        }
        for (Segment segment : segments) {
            String lower = segment.absoluteUri.toLowerCase(Locale.ROOT);
            String host = segment.host.toLowerCase(Locale.ROOT);
            for (Setting.CustomFilterRule rule : rules) {
                String value = rule.value.toLowerCase(Locale.ROOT);
                if (rule.type == Setting.CustomFilterRule.DOMAIN
                        ? (host.equals(value) || host.endsWith("." + value))
                        : lower.contains(value)) {
                    segment.ad = true;
                    break;
                }
            }
            if (!segment.ad) for (int i = 0; i < snippetPatterns.size(); i++) {
                Pattern pattern = snippetPatterns.get(i);
                int scope = snippetScopes.get(i);
                boolean hit = false;
                if (scope == Setting.FilterSnippet.SCOPE_URI) {
                    hit = pattern.matcher(segment.absoluteUri).find();
                } else if (scope == Setting.FilterSnippet.SCOPE_TAGS) {
                    for (String tag : segment.tags) if (pattern.matcher(tag).find()) { hit = true; break; }
                } else {
                    hit = pattern.matcher(String.join("\n", segment.tags) + "\n" + segment.uri).find();
                }
                if (hit) {
                    segment.ad = true;
                    break;
                }
            }
        }
    }

    // ---- 兜底规则：始终生效的广告特征（最后防线）----

    private static void markFallbackAds(List<Segment> segments) {
        for (Segment segment : segments) {
            if (segment.ad) continue;
            String lower = segment.absoluteUri.toLowerCase(Locale.ROOT);
            for (String host : FALLBACK_AD_HOSTS) {
                if (lower.contains(host)) {
                    segment.ad = true;
                    break;
                }
            }
            if (segment.ad) continue;
            for (String path : FALLBACK_AD_PATH) {
                if (lower.contains(path)) {
                    segment.ad = true;
                    break;
                }
            }
        }
    }

    // ---- 重建 ----

    private static String rebuild(List<String> header, List<String> trailer,
                                  List<Segment> segments, int firstKept, String newline) {
        StringBuilder output = new StringBuilder();
        for (String line : header) {
            if (line.startsWith("#EXT-X-MEDIA-SEQUENCE:")) {
                long sequence = parseLong(line.substring(line.indexOf(':') + 1), 0);
                int removedBefore = 0;
                for (int i = 0; i < firstKept; i++) if (segments.get(i).ad) removedBefore++;
                output.append("#EXT-X-MEDIA-SEQUENCE:").append(sequence + removedBefore).append(newline);
            } else {
                output.append(line).append(newline);
            }
        }

        int written = 0;
        int removedLeadingDiscontinuities = 0;
        for (int i = 0; i < firstKept; i++) if (segments.get(i).discontinuityBefore) removedLeadingDiscontinuities++;

        for (Segment segment : segments) {
            if (segment.ad) {
                for (String tag : segment.tags) {
                    String trimmed = tag.trim();
                    if (trimmed.startsWith("#EXT-X-KEY:") || trimmed.startsWith("#EXT-X-MAP:")) output.append(tag).append(newline);
                }
                continue;
            }
            if (written > 0 && segment.discontinuityBefore) output.append("#EXT-X-DISCONTINUITY").append(newline);
            for (String line : segment.tags) {
                String trimmed = line.trim();
                if (trimmed.startsWith("#EXT-X-CUE") || trimmed.startsWith("#EXT-OATCLS-SCTE35")
                        || trimmed.startsWith("#EXT-X-SCTE35") || trimmed.startsWith("#EXT-X-SPLICEPOINT-SCTE35")
                        || trimmed.startsWith("#EXT-X-VMAP-AD-BREAK") || trimmed.startsWith("#EXT-X-AD")
                        || isAdMarker(trimmed)) continue;
                output.append(line).append(newline);
            }
            output.append(segment.uri).append(newline);
            written++;
        }
        for (String line : trailer) output.append(line).append(newline);
        if (removedLeadingDiscontinuities > 0) adjustDiscontinuitySequence(output, removedLeadingDiscontinuities);
        return output.toString();
    }

    // ---- 工具方法 ----

    private static boolean isMasterPlaylist(String text) {
        return text.contains("#EXT-X-STREAM-INF") || text.contains("#EXT-X-I-FRAME-STREAM-INF");
    }

    private static boolean isAdMarker(String line) {
        String lower = line.toLowerCase(Locale.ROOT);
        return lower.contains("scte35-out") || lower.contains("scte35-in") || lower.contains("x-asset-uri")
                || lower.contains("x-asset-list") || lower.contains("interstitial") || lower.contains("vmap")
                || lower.contains("vast") || lower.contains("commercial") || lower.contains("advertisement");
    }

    private static boolean hasCueOut(List<String> tags) {
        for (String tag : tags) {
            String lower = tag.toLowerCase(Locale.ROOT);
            if (lower.startsWith("#ext-x-cue-out") || lower.startsWith("#ext-x-cue-out-cont")) return true;
        }
        return false;
    }

    private static boolean hasAdMarker(List<String> tags) {
        for (String tag : tags) {
            String lower = tag.toLowerCase(Locale.ROOT);
            if (lower.startsWith("#ext-oatcls-scte35") || lower.startsWith("#ext-x-scte35")
                    || lower.startsWith("#ext-x-splicepoint-scte35") || lower.startsWith("#ext-x-vmap-ad-break")
                    || lower.startsWith("#ext-x-ad")
                    || (lower.startsWith("#ext-x-daterange") && isAdMarker(lower))) return true;
        }
        return false;
    }

    private static boolean hasAdUri(@Nullable String baseUrl, String uri) {
        String absolute = resolve(baseUrl, uri).toLowerCase(Locale.ROOT);
        if (AD_URI.matcher(absolute).find()) return true;
        return hasAdDomain(absolute);
    }

    private static boolean hasAdDomain(String value) {
        if (value == null) return false;
        String lower = value.toLowerCase(Locale.ROOT);
        for (String keyword : AD_HOSTS) if (lower.contains(keyword)) return true;
        return false;
    }

    private static boolean isAdSegmentUri(String value) {
        return value != null && AD_URI.matcher(value.toLowerCase(Locale.ROOT)).find();
    }

    private static String resolve(@Nullable String base, String uri) {
        if (base == null || base.isEmpty()) return uri;
        try { return new URL(new URL(base), uri).toString(); }
        catch (Exception e) { return uri; }
    }

    private static String hostOf(String url) {
        try { String host = new URI(url).getHost(); return host == null ? "" : host; }
        catch (Exception e) { return ""; }
    }

    private static String pathPrefixOf(String url) {
        String clean = url;
        int query = clean.indexOf('?');
        if (query >= 0) clean = clean.substring(0, query);
        int slash = clean.lastIndexOf('/');
        return slash > 0 ? clean.substring(0, slash + 1) : "";
    }

    private static double durationOf(List<String> tags) {
        for (int i = tags.size() - 1; i >= 0; i--) {
            Matcher matcher = EXTINF.matcher(tags.get(i).trim());
            if (matcher.find()) try { return Double.parseDouble(matcher.group(1)); }
            catch (NumberFormatException ignored) { return 0; }
        }
        return 0;
    }

    private static String extinfOf(List<String> tags) {
        for (String tag : tags) if (tag.trim().startsWith("#EXTINF:")) return tag.trim();
        return null;
    }

    private static boolean isSegmentMetadata(String line) {
        return line.startsWith("#EXTINF:") || line.startsWith("#EXT-X-BYTERANGE")
                || line.startsWith("#EXT-X-PROGRAM-DATE-TIME") || line.startsWith("#EXT-X-PART:")
                || line.startsWith("#EXT-X-PRELOAD-HINT:");
    }

    private static boolean hasEndList(List<String> trailer, String text) {
        for (String line : trailer) if (line.trim().startsWith("#EXT-X-ENDLIST")) return true;
        return text.contains("#EXT-X-ENDLIST");
    }

    private static boolean isPlayable(String text) {
        if (!text.startsWith("#EXTM3U") || isMasterPlaylist(text)) return false;
        int segments = 0;
        boolean pendingExtinf = false;
        for (String raw : text.split("\\r?\\n")) {
            String line = raw.trim();
            if (line.startsWith("#EXTINF:")) pendingExtinf = true;
            else if (!line.isEmpty() && !line.startsWith("#")) {
                if (pendingExtinf) segments++;
                pendingExtinf = false;
            }
        }
        return segments > 0 && !pendingExtinf;
    }

    private static long parseLong(String value, long fallback) {
        try { return Long.parseLong(value.trim()); }
        catch (Exception e) { return fallback; }
    }

    private static void adjustDiscontinuitySequence(StringBuilder content, int count) {
        String text = content.toString();
        Pattern pattern = Pattern.compile("(?m)^#EXT-X-DISCONTINUITY-SEQUENCE:(\\d+)[ \\t]*$");
        Matcher matcher = pattern.matcher(text);
        if (matcher.find()) {
            long sequence = parseLong(matcher.group(1), 0) + count;
            content.replace(matcher.start(), matcher.end(), "#EXT-X-DISCONTINUITY-SEQUENCE:" + sequence);
        }
    }

    @Nullable
    private static BigDecimal parseExtInfDuration(@Nullable String line) {
        if (line == null) return null;
        int start = getExtInfValueStart(line);
        if (start < 0) return null;
        int end = getExtInfValueEnd(line, start);
        try {
            return new BigDecimal(line.substring(start, end)).stripTrailingZeros();
        } catch (Exception ignored) {
        }
        return null;
    }

    private static int getDecimalPrecision(@Nullable String line) {
        if (line == null) return -1;
        int start = getExtInfValueStart(line);
        if (start < 0) return -1;
        int end = getExtInfValueEnd(line, start);
        int dot = line.indexOf('.', start);
        return dot < 0 || dot >= end ? 0 : end - dot - 1;
    }

    private static int getExtInfValueStart(String line) {
        int length = line.length();
        int start = 0;
        while (start < length && line.charAt(start) <= ' ') start++;
        if (!line.startsWith("#EXTINF", start)) return -1;
        start += "#EXTINF".length();
        if (start >= length || line.charAt(start) != ':') return -1;
        start++;
        while (start < length && line.charAt(start) <= ' ') start++;
        return start < length ? start : -1;
    }

    private static int getExtInfValueEnd(String line, int start) {
        int end = line.indexOf(',', start);
        if (end < 0) end = line.length();
        while (end > start && line.charAt(end - 1) <= ' ') end--;
        return end;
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
            BigDecimal expected = BigDecimal.valueOf(1.0 / frameRate)
                    .setScale(6, BigDecimal.ROUND_HALF_UP);
            if (value.compareTo(expected) <= 0) {
                BigDecimal frame = value.multiply(BigDecimal.valueOf(frameRate));
                if (frame.compareTo(frame.setScale(0, BigDecimal.ROUND_DOWN)) < 0) return true;
            }
        }
        return fraction.compareTo(BigDecimal.valueOf(1.0 / frameRate).add(BigDecimal.valueOf(0.01))) <= 0
                && frameRate * duration.intValue() >= duration.intValue();
    }

    private static final class Segment {
        final String uri;
        final List<String> tags;
        final double duration;
        final int group;
        boolean ad;
        boolean discontinuityBefore;
        boolean inCueBreak;
        boolean uriAd;
        String absoluteUri = "";
        String host = "";
        String pathPrefix = "";
        String extinfLine;
        int frameRate = 0;
        int precision = -1;

        Segment(String uri, List<String> tags, double duration, int group) {
            this.uri = uri;
            this.tags = new ArrayList<>(tags);
            this.duration = duration;
            this.group = group;
        }
    }

    private static final class GroupInfo {
        int count;
        double totalDuration;
        int adLike;
        String host = "";
        String pathPrefix = "";
    }
}
