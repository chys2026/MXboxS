package com.ssmhdssmhd.mxboxs.player.exo;

import androidx.annotation.Nullable;

import com.ssmhdssmhd.mxboxs.setting.Setting;

import java.math.BigInteger;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** Pure HLS manifest cleaner. Network and playback concerns stay outside this class. */
public final class HlsManifestCleaner {

    private static final double MAX_REMOVAL_RATIO = 0.35;
    private static final double MAX_REMOVED_DURATION_SEC = 90;
    private static final int MAX_MANIFEST_CHARS = 2 * 1024 * 1024;
    private static final int MAX_MANIFEST_LINES = 20_000;
    private static final int MAX_REGEX_COUNT = 32;
    private static final int MAX_REGEX_LENGTH = 512;

    private HlsManifestCleaner() {}

    /** 由内置广告标记/URI 特征与用户自定义规则、命名片段组装出结构化规则列表。 */
    public static List<Rule> rulesFromSettings() {
        List<Rule> rules = new ArrayList<>();

        rules.add(Rule.builder("builtin.uri")
                .uriPatterns("(^|[/?&=_.-])(adjump|ads?|adv|advert(?:isement|ising)?|commercial|preroll|pre-roll|midroll|mid-roll|postroll|post-roll|sponsor|scte|vast|vmap|interstitial|bumper)([/?&=_.-]|$)")
                .minimumSignals(1)
                .build());
        rules.add(Rule.builder("builtin.marker")
                .requireAdMarker()
                .minimumSignals(1)
                .build());

        for (Setting.CustomFilterRule rule : Setting.getCustomFilterRules()) {
            if (rule.value == null || rule.value.trim().isEmpty()) continue;
            String value = rule.value.trim();
            if (rule.type == Setting.CustomFilterRule.DOMAIN) {
                rules.add(Rule.builder("user.domain." + value)
                        .segmentHosts(value)
                        .minimumSignals(1)
                        .build());
            } else {
                rules.add(Rule.builder("user.keyword." + value)
                        .uriPatterns(Pattern.quote(value))
                        .minimumSignals(1)
                        .build());
            }
        }

        for (Setting.FilterSnippet snippet : Setting.getFilterSnippets()) {
            if (!snippet.enabled || snippet.pattern.isEmpty()) continue;
            Rule.Builder builder = Rule.builder("snippet." + snippet.name);
            builder.uriPatterns(snippet.pattern);
            builder.minimumSignals(1);
            try {
                rules.add(builder.build());
            } catch (RuntimeException ignored) {
            }
        }
        return rules;
    }

    public static Result clean(@Nullable String baseUrl, @Nullable String manifest, List<Rule> rules) {
        if (manifest == null || rules == null || rules.isEmpty() || !manifest.trim().startsWith("#EXTM3U")) return Result.unchanged(manifest);
        if (isMaster(manifest)) return Result.unchanged(manifest);
        if (manifest.length() > MAX_MANIFEST_CHARS || lineCount(manifest) > MAX_MANIFEST_LINES
                || manifest.contains("#EXT-X-BYTERANGE") || manifest.contains("#EXT-X-PART:")
                || manifest.contains("#EXT-X-PRELOAD-HINT:") || manifest.contains("#EXT-X-SKIP:")) {
            return Result.fallback(manifest);
        }
        try {
            List<Node> nodes = parse(manifest);
            List<Segment> segments = new ArrayList<>();
            for (Node node : nodes) if (node instanceof Segment segment) segments.add(segment);
            if (segments.isEmpty()) return Result.unchanged(manifest);

            double totalDuration = 0;
            int removedCount = 0;
            double removedDuration = 0;
            int leadingRemoved = 0;
            boolean retainedSeen = false;
            Map<String, Integer> counts = new LinkedHashMap<>();
            List<RemovedSegment> details = new ArrayList<>();

            for (Segment segment : segments) {
                totalDuration += segment.duration;
                Rule rule = match(baseUrl, segment, rules);
                if (rule == null) {
                    retainedSeen = true;
                    continue;
                }
                if (!hasEndList(manifest) && retainedSeen) return Result.fallback(manifest);
                segment.removed = true;
                removedCount++;
                removedDuration += segment.duration;
                if (!hasEndList(manifest)) {
                    leadingRemoved++;
                    if (segment.discontinuityBefore) segment.discontinuityRemoved = true;
                }
                String host = host(resolve(baseUrl, segment.uri));
                counts.merge(rule.id, 1, Integer::sum);
                details.add(new RemovedSegment(host, rule.id, segment.startSeconds, segment.duration));
            }

            if (removedCount == 0) return Result.unchanged(manifest);
            if (removedCount == segments.size() || (double) removedCount / segments.size() > MAX_REMOVAL_RATIO
                    || removedDuration > MAX_REMOVED_DURATION_SEC || totalDuration <= 0) return Result.fallback(manifest);
            if (!hasEndList(manifest) && (leadingRemoved > 0 && !manifest.contains("#EXT-X-MEDIA-SEQUENCE:"))) return Result.fallback(manifest);
            int discontinuitiesRemoved = 0;
            for (Segment segment : segments) if (segment.removed && segment.discontinuityRemoved) discontinuitiesRemoved++;
            if (!hasEndList(manifest) && discontinuitiesRemoved > 0 && !manifest.contains("#EXT-X-DISCONTINUITY-SEQUENCE:")) return Result.fallback(manifest);

            String output = render(nodes, manifest.endsWith("\n"), leadingRemoved, discontinuitiesRemoved);
            if (!isPlayable(output)) return Result.fallback(manifest);
            return new Result(output, true, false, removedCount, removedDuration,
                    Collections.unmodifiableMap(counts), Collections.unmodifiableList(details));
        } catch (RuntimeException e) {
            return Result.fallback(manifest);
        }
    }

    private static Rule match(@Nullable String baseUrl, Segment segment, List<Rule> rules) {
        String baseHost = host(baseUrl);
        String resolved = resolve(baseUrl, segment.uri);
        String segmentHost = host(resolved);
        for (Rule rule : rules) {
            if (!rule.playlistHostSuffixes.isEmpty() && !matchesHost(baseHost, rule.playlistHostSuffixes)) continue;
            int signals = 0;
            if (matchesHost(segmentHost, rule.segmentHostSuffixes)) signals++;
            if (matchesPattern(resolved, rule.uriPatterns)) signals++;
            if (rule.hasDuration && segment.duration >= rule.minDuration && segment.duration <= rule.maxDuration) signals++;
            if (rule.requireDiscontinuity && segment.discontinuityBefore) signals++;
            if (rule.requireCrossDomain && !baseHost.isEmpty() && !segmentHost.isEmpty() && !baseHost.equals(segmentHost)) signals++;
            if (rule.requireAdMarker && segment.adMarker) signals++;
            if (signals >= rule.minimumSignals) return rule;
        }
        return null;
    }

    private static boolean matchesHost(String host, List<String> suffixes) {
        if (host == null || host.isEmpty()) return false;
        for (String suffix : suffixes) {
            String value = suffix.toLowerCase(Locale.ROOT);
            if (host.equals(value) || host.endsWith("." + value)) return true;
        }
        return false;
    }

    private static boolean matchesPattern(String value, List<Pattern> patterns) {
        for (Pattern pattern : patterns) if (pattern.matcher(value).find()) return true;
        return false;
    }

    private static List<Node> parse(String manifest) {
        String normalized = manifest.replace("\r\n", "\n").replace('\r', '\n');
        String[] lines = normalized.split("\n", -1);
        List<Node> nodes = new ArrayList<>();
        List<String> pending = new ArrayList<>();
        boolean discontinuity = false;
        boolean adMarker = false;
        double startSeconds = 0;
        for (String line : lines) {
            String value = line.trim();
            if (value.equals("#EXT-X-DISCONTINUITY")) discontinuity = true;
            if (isAdMarker(value)) adMarker = true;
            if (value.startsWith("#EXTINF:")) {
                flushLines(nodes, pending);
                pending.add(line);
                continue;
            }
            if (!value.isEmpty() && !value.startsWith("#") && hasExtInf(pending)) {
                double duration = duration(pending);
                nodes.add(new Segment(new ArrayList<>(pending), line, duration, startSeconds, discontinuity, adMarker));
                startSeconds += duration;
                pending.clear();
                discontinuity = false;
                adMarker = false;
                continue;
            }
            pending.add(line);
        }
        flushLines(nodes, pending);
        return nodes;
    }

    private static boolean hasExtInf(List<String> pending) {
        for (String line : pending) if (line.trim().startsWith("#EXTINF:")) return true;
        return false;
    }

    private static double duration(List<String> pending) {
        for (String line : pending) {
            String value = line.trim();
            if (!value.startsWith("#EXTINF:")) continue;
            String number = value.substring(8);
            int comma = number.indexOf(',');
            return Double.parseDouble(comma < 0 ? number : number.substring(0, comma));
        }
        throw new IllegalArgumentException("Missing EXTINF");
    }

    private static boolean isAdMarker(String line) {
        String value = line.toLowerCase(Locale.ROOT);
        return value.startsWith("#ext-x-cue-out") || value.startsWith("#ext-oatcls-scte35")
                || value.startsWith("#ext-x-scte35") || value.startsWith("#ext-x-splicepoint-scte35")
                || value.startsWith("#ext-x-vmap-ad-break")
                || (value.startsWith("#ext-x-daterange") && (value.contains("scte35-out")
                    || value.contains("x-asset-uri") || value.contains("interstitial")));
    }

    private static void flushLines(List<Node> nodes, List<String> pending) {
        for (String line : pending) nodes.add(new Line(line));
        pending.clear();
    }

    private static String render(List<Node> nodes, boolean trailingNewline, int mediaIncrement, int discontinuityIncrement) {
        StringBuilder output = new StringBuilder();
        for (int i = 0; i < nodes.size(); i++) {
            Node node = nodes.get(i);
            if (node instanceof Segment segment && segment.removed) continue;
            if (node instanceof Line line && isSegmentPrefix(line.value) && prefixesRemovedSegment(nodes, i)) continue;
            for (String raw : node.lines()) {
                String line = raw;
                if (mediaIncrement > 0 && line.trim().startsWith("#EXT-X-MEDIA-SEQUENCE:")) {
                    line = increment(line, "#EXT-X-MEDIA-SEQUENCE:", mediaIncrement);
                } else if (discontinuityIncrement > 0 && line.trim().startsWith("#EXT-X-DISCONTINUITY-SEQUENCE:")) {
                    line = increment(line, "#EXT-X-DISCONTINUITY-SEQUENCE:", discontinuityIncrement);
                }
                output.append(line).append('\n');
            }
        }
        if (!trailingNewline && output.length() > 0) output.setLength(output.length() - 1);
        return output.toString();
    }

    private static boolean isSegmentPrefix(String raw) {
        String line = raw.trim();
        return line.equals("#EXT-X-DISCONTINUITY") || line.startsWith("#EXT-X-PROGRAM-DATE-TIME:");
    }

    private static boolean prefixesRemovedSegment(List<Node> nodes, int index) {
        for (int i = index + 1; i < nodes.size(); i++) {
            Node next = nodes.get(i);
            if (next instanceof Segment segment) return segment.removed;
            if (!(next instanceof Line line) || (!isSegmentPrefix(line.value) && !isStateTag(line.value))) return false;
        }
        return false;
    }

    private static boolean isStateTag(String raw) {
        String line = raw.trim();
        return line.startsWith("#EXT-X-KEY:") || line.startsWith("#EXT-X-MAP:");
    }

    private static String increment(String line, String tag, int amount) {
        BigInteger value = new BigInteger(line.trim().substring(tag.length()).trim());
        if (value.signum() < 0 || value.bitLength() > 64) throw new IllegalArgumentException("Invalid sequence");
        BigInteger result = value.add(BigInteger.valueOf(amount));
        if (result.bitLength() > 64) throw new IllegalArgumentException("Sequence overflow");
        return tag + result;
    }

    private static boolean isPlayable(String manifest) {
        if (manifest == null || !manifest.trim().startsWith("#EXTM3U") || isMaster(manifest)) return false;
        boolean pending = false;
        int count = 0;
        for (String raw : manifest.split("\\r?\\n")) {
            String line = raw.trim();
            if (line.startsWith("#EXTINF:")) pending = true;
            else if (!line.isEmpty() && !line.startsWith("#")) {
                if (pending) count++;
                pending = false;
            }
        }
        return count > 0 && !pending;
    }

    private static boolean isMaster(String manifest) {
        return manifest.contains("#EXT-X-STREAM-INF") || manifest.contains("#EXT-X-I-FRAME-STREAM-INF");
    }

    private static boolean hasEndList(String manifest) {
        return manifest.contains("#EXT-X-ENDLIST");
    }

    private static int lineCount(String manifest) {
        int count = 1;
        for (int i = 0; i < manifest.length(); i++) if (manifest.charAt(i) == '\n') count++;
        return count;
    }

    private static String resolve(@Nullable String base, String uri) {
        try { return base == null ? uri : URI.create(base).resolve(uri).toString(); }
        catch (RuntimeException e) { return uri; }
    }

    private static String host(@Nullable String url) {
        if (url == null) return "";
        try {
            String host = URI.create(url).getHost();
            return host == null ? "" : host.toLowerCase(Locale.ROOT);
        } catch (RuntimeException e) {
            return "";
        }
    }

    public static final class Rule {
        private final String id;
        private final List<String> segmentHostSuffixes;
        private final List<String> playlistHostSuffixes;
        private final List<Pattern> uriPatterns;
        private final int minimumSignals;
        private final boolean hasDuration;
        private final double minDuration;
        private final double maxDuration;
        private final boolean requireDiscontinuity;
        private final boolean requireCrossDomain;
        private final boolean requireAdMarker;

        private Rule(Builder builder) {
            id = builder.id;
            segmentHostSuffixes = List.copyOf(builder.segmentHostSuffixes);
            playlistHostSuffixes = List.copyOf(builder.playlistHostSuffixes);
            uriPatterns = compilePatterns(builder.uriPatterns);
            minimumSignals = Math.max(1, builder.minimumSignals);
            hasDuration = builder.hasDuration;
            minDuration = builder.minDuration;
            maxDuration = builder.maxDuration;
            requireDiscontinuity = builder.requireDiscontinuity;
            requireCrossDomain = builder.requireCrossDomain;
            requireAdMarker = builder.requireAdMarker;
        }

        public static Builder builder(String id) { return new Builder(id); }

        private static List<Pattern> compilePatterns(List<String> values) {
            if (values.size() > MAX_REGEX_COUNT) throw new IllegalArgumentException("Too many HLS patterns");
            List<Pattern> result = new ArrayList<>();
            for (String value : values) {
                if (value == null || value.length() > MAX_REGEX_LENGTH || looksDangerous(value)) throw new IllegalArgumentException("Unsafe HLS pattern");
                result.add(Pattern.compile(value, Pattern.CASE_INSENSITIVE));
            }
            return List.copyOf(result);
        }

        private static boolean looksDangerous(String value) {
            return value.contains(".*.*") || value.contains(".+.+") || value.matches(".*\\([^)]*[+*][^)]*\\)[+*].*");
        }

        public static final class Builder {
            private final String id;
            private final List<String> segmentHostSuffixes = new ArrayList<>();
            private final List<String> playlistHostSuffixes = new ArrayList<>();
            private final List<String> uriPatterns = new ArrayList<>();
            private int minimumSignals = 1;
            private boolean hasDuration;
            private double minDuration;
            private double maxDuration;
            private boolean requireDiscontinuity;
            private boolean requireCrossDomain;
            private boolean requireAdMarker;

            private Builder(String id) { this.id = id == null || id.isBlank() ? "unnamed" : id; }
            public Builder segmentHosts(String... values) { if (values != null) Collections.addAll(segmentHostSuffixes, values); return this; }
            public Builder playlistHosts(String... values) { if (values != null) Collections.addAll(playlistHostSuffixes, values); return this; }
            public Builder uriPatterns(String... values) { if (values != null) Collections.addAll(uriPatterns, values); return this; }
            public Builder duration(double min, double max) { hasDuration = true; minDuration = min; maxDuration = max; return this; }
            public Builder minimumSignals(int value) { minimumSignals = value; return this; }
            public Builder requireDiscontinuity() { requireDiscontinuity = true; return this; }
            public Builder requireCrossDomain() { requireCrossDomain = true; return this; }
            public Builder requireAdMarker() { requireAdMarker = true; return this; }
            public Rule build() { return new Rule(this); }
        }
    }

    public record RemovedSegment(String host, String ruleId, double startSeconds, double durationSeconds) {}

    public static final class Result {
        public final String manifest;
        public final boolean changed;
        public final boolean fallback;
        public final int removedSegments;
        public final double removedDurationSeconds;
        public final Map<String, Integer> ruleCounts;
        public final List<RemovedSegment> removedDetails;

        private Result(String manifest, boolean changed, boolean fallback, int removedSegments,
                       double removedDurationSeconds, Map<String, Integer> ruleCounts,
                       List<RemovedSegment> removedDetails) {
            this.manifest = manifest;
            this.changed = changed;
            this.fallback = fallback;
            this.removedSegments = removedSegments;
            this.removedDurationSeconds = removedDurationSeconds;
            this.ruleCounts = ruleCounts;
            this.removedDetails = removedDetails;
        }

        private static Result unchanged(String manifest) { return new Result(manifest, false, false, 0, 0, Map.of(), List.of()); }
        private static Result fallback(String manifest) { return new Result(manifest, false, true, 0, 0, Map.of(), List.of()); }
    }

    private interface Node { List<String> lines(); }
    private record Line(String value) implements Node { @Override public List<String> lines() { return List.of(value); } }

    private static final class Segment implements Node {
        final List<String> leading;
        final String uri;
        final double duration;
        final double startSeconds;
        final boolean discontinuityBefore;
        final boolean adMarker;
        boolean removed;
        boolean discontinuityRemoved;

        Segment(List<String> leading, String uri, double duration, double startSeconds, boolean discontinuityBefore, boolean adMarker) {
            this.leading = leading;
            this.uri = uri;
            this.duration = duration;
            this.startSeconds = startSeconds;
            this.discontinuityBefore = discontinuityBefore;
            this.adMarker = adMarker;
        }

        @Override public List<String> lines() {
            List<String> lines = new ArrayList<>(leading);
            lines.add(uri);
            return lines;
        }
    }
}
