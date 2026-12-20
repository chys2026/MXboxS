package com.ssmhdssmhd.mxboxs.player.exo;

import android.util.Log;

import androidx.annotation.Nullable;

import com.ssmhdssmhd.mxboxs.setting.Setting;

import java.net.URI;
import java.net.URL;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** HLS media-playlist ad detection and removal. */
public final class M3u8Filter {

    private static final String TAG = "M3u8Filter";
    private static final Pattern EXTINF = Pattern.compile("^#EXTINF:([0-9]+(?:\\.[0-9]+)?)");
    private static final Pattern AD_URI = Pattern.compile("(?i)(^|[/?&=_.-])(adjump|ads?|adv|advert(?:isement|ising)?|commercial|preroll|pre-roll|midroll|mid-roll|postroll|post-roll|sponsor|vast|vmap|interstitial|bumper)([/?&=_.-]|$)");
    private static final String[] AD_HOSTS = {"doubleclick.net", "googlesyndication.com", "adservice.", "adserver.", "adsystem.", "moatads.com", "scorecardresearch.com", "quantserve.com"};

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
        List<Segment> segments = new ArrayList<>();
        List<String> pending = new ArrayList<>();
        List<String> trailer = new ArrayList<>();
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

            double duration = durationOf(pending);
            Segment segment = new Segment(raw, pending, duration, group);
            segment.discontinuityBefore = pendingDiscontinuity;
            segment.ad = inCueBreak || hasCueOut(pending) || hasAdUri(baseUrl, line) || hasAdMarker(pending);
            segments.add(segment);
            pendingDiscontinuity = false;
            pending = new ArrayList<>();
        }
        if (!pending.isEmpty()) {
            if (segments.isEmpty()) header.addAll(pending);
            else trailer.addAll(pending);
        }
        if (segments.isEmpty()) return new Result(text, 0, false);

        applyCustomRules(baseUrl, segments);
        applyDiscontinuityHeuristics(segments);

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
        if (removeCount == 0 || firstKept < 0 || removeCount > Math.max(1, (int) Math.floor(segments.size() * 0.30))) {
            return new Result(text, 0, false);
        }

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
        for (int i = 0; i < segments.size(); i++) {
            Segment segment = segments.get(i);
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
                if (trimmed.startsWith("#EXT-X-CUE") || trimmed.startsWith("#EXT-OATCLS-SCTE35") || trimmed.startsWith("#EXT-X-SCTE35") || isAdMarker(trimmed)) continue;
                output.append(line).append(newline);
            }
            output.append(segment.uri).append(newline);
            written++;
        }
        for (String line : trailer) output.append(line).append(newline);
        if (removedLeadingDiscontinuities > 0) adjustDiscontinuitySequence(output, removedLeadingDiscontinuities);

        String filtered = output.toString();
        if (!isPlayable(filtered)) return new Result(text, 0, false);
        Log.i(TAG, "removed=" + removeCount + ", duration=" + String.format(Locale.ROOT, "%.1f", removedDuration) + "s");
        return new Result(filtered, removeCount, !text.equals(filtered));
    }

    private static void applyCustomRules(@Nullable String baseUrl, List<Segment> segments) {
        List<Setting.CustomFilterRule> rules = Setting.getCustomFilterRules();
        String snippets = Setting.getCustomFilterSnippets();
        List<Pattern> patterns = new ArrayList<>();
        if (snippets != null) for (String raw : snippets.split("\\r?\\n")) {
            String value = raw.trim();
            if (value.isEmpty() || value.startsWith("#")) continue;
            try { patterns.add(Pattern.compile(value, Pattern.CASE_INSENSITIVE)); }
            catch (Exception e) { Log.w(TAG, "invalid custom filter pattern"); }
        }
        for (Segment segment : segments) {
            String absolute = resolve(baseUrl, segment.uri);
            String lower = absolute.toLowerCase(Locale.ROOT);
            String host = hostOf(absolute).toLowerCase(Locale.ROOT);
            for (Setting.CustomFilterRule rule : rules) {
                String value = rule.value.toLowerCase(Locale.ROOT);
                if (rule.type == Setting.CustomFilterRule.DOMAIN
                        ? (host.equals(value) || host.endsWith("." + value))
                        : lower.contains(value)) {
                    segment.ad = true;
                    break;
                }
            }
            if (!segment.ad) for (Pattern pattern : patterns) {
                if (pattern.matcher(String.join("\n", segment.tags) + "\n" + segment.uri).find()) {
                    segment.ad = true;
                    break;
                }
            }
        }
    }

    private static void applyDiscontinuityHeuristics(List<Segment> segments) {
        Map<Integer, GroupStats> groups = new LinkedHashMap<>();
        for (Segment segment : segments) {
            GroupStats stats = groups.get(segment.group);
            if (stats == null) { stats = new GroupStats(); groups.put(segment.group, stats); }
            stats.duration += segment.duration;
            stats.count++;
            if (hasAdUri(null, segment.uri)) stats.urlHits++;
        }
        if (groups.size() < 3) return;
        GroupStats main = null;
        for (GroupStats stats : groups.values()) if (main == null || stats.duration > main.duration) main = stats;
        if (main == null || main.duration <= 0) return;
        List<Double> durations = new ArrayList<>();
        for (GroupStats stats : groups.values()) durations.add(stats.duration);
        durations.sort(Double::compareTo);
        double median = durations.get(durations.size() / 2);
        for (Map.Entry<Integer, GroupStats> entry : groups.entrySet()) {
            GroupStats stats = entry.getValue();
            if (stats == main) continue;
            boolean shortOutlier = stats.count <= 3 && stats.duration > 0
                    && stats.duration < Math.min(30.0, main.duration * 0.18);
            boolean minority = stats.duration < median * 0.35;
            boolean structuralOutlier = false;
            if (shortOutlier && minority) {
                int index = entry.getKey();
                GroupStats previous = groups.get(index - 1);
                GroupStats next = groups.get(index + 1);
                structuralOutlier = previous != null && next != null
                        && previous.duration >= stats.duration * 3
                        && next.duration >= stats.duration * 3;
                if (index == 0 && next != null) structuralOutlier = next.duration >= stats.duration * 3 && stats.duration <= 15;
                if (index == groups.size() - 1 && previous != null) structuralOutlier = previous.duration >= stats.duration * 3 && stats.duration <= 15;
            }
            if (structuralOutlier) {
                for (Segment segment : segments) if (segment.group == entry.getKey()) segment.ad = true;
            }
        }
    }

    private static boolean isMasterPlaylist(String text) {
        return text.contains("#EXT-X-STREAM-INF") || text.contains("#EXT-X-I-FRAME-STREAM-INF");
    }

    private static boolean isAdMarker(String line) {
        String lower = line.toLowerCase(Locale.ROOT);
        return lower.contains("scte35-out") || lower.contains("x-asset-uri") || lower.contains("x-asset-list")
                || lower.contains("interstitial") || lower.contains("vmap") || lower.contains("vast")
                || lower.contains("commercial") || lower.contains("advertisement");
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
            if (lower.startsWith("#ext-x-cue-out") || lower.startsWith("#ext-x-cue-out-cont")
                    || lower.startsWith("#ext-oatcls-scte35") || lower.startsWith("#ext-x-scte35")
                    || lower.startsWith("#ext-x-splicepoint-scte35") || lower.startsWith("#ext-x-vmap-ad-break") || lower.startsWith("#ext-x-ad")
                    || (lower.startsWith("#ext-x-daterange") && isAdMarker(lower))) return true;
        }
        return false;
    }

    private static boolean hasAdUri(@Nullable String baseUrl, String uri) {
        String absolute = resolve(baseUrl, uri).toLowerCase(Locale.ROOT);
        if (AD_URI.matcher(absolute).find()) return true;
        for (String host : AD_HOSTS) if (absolute.contains(host)) return true;
        return false;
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

    private static double durationOf(List<String> tags) {
        for (int i = tags.size() - 1; i >= 0; i--) {
            Matcher matcher = EXTINF.matcher(tags.get(i).trim());
            if (matcher.find()) try { return Double.parseDouble(matcher.group(1)); }
            catch (NumberFormatException ignored) { return 0; }
        }
        return 0;
    }

    private static boolean isSegmentMetadata(String line) {
        return line.startsWith("#EXTINF:") || line.startsWith("#EXT-X-BYTERANGE")
                || line.startsWith("#EXT-X-PROGRAM-DATE-TIME") || line.startsWith("#EXT-X-PART:")
                || line.startsWith("#EXT-X-PRELOAD-HINT:");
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

    private static final class Segment {
        final String uri;
        final List<String> tags;
        final double duration;
        final int group;
        boolean ad;
        boolean discontinuityBefore;

        Segment(String uri, List<String> tags, double duration, int group) {
            this.uri = uri;
            this.tags = new ArrayList<>(tags);
            this.duration = duration;
            this.group = group;
        }
    }

    private static final class GroupStats {
        double duration;
        int count;
        int urlHits;
    }
}
