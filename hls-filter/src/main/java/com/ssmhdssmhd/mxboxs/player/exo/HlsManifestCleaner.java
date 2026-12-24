package com.ssmhdssmhd.mxboxs.player.exo;

import javax.annotation.Nullable;

import java.math.BigInteger;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Pure HLS manifest cleaner. Network and playback concerns stay outside this class. */
public final class HlsManifestCleaner {

    private static final double MAX_REMOVAL_RATIO = 0.35;
    private static final double MAX_REMOVED_DURATION_SEC = 90;
    private static final int MAX_MANIFEST_CHARS = 2 * 1024 * 1024;
    private static final int MAX_MANIFEST_LINES = 20_000;
    private static final int MAX_REGEX_COUNT = 32;
    private static final int MAX_REGEX_LENGTH = 512;
    private static final Rule NAMING_RULE = Rule.builder("builtin.naming-anomaly").build();
    private static final Pattern AD_URI = Pattern.compile(
            "(?i)(^|[/?&=_.-])(adjump|ads?|adv|advert(?:isement|ising)?|commercial|preroll|pre-roll|midroll|mid-roll|postroll|post-roll|sponsor|scte|vast|vmap|interstitial|bumper)([/?&=_.-]|$)");

    private HlsManifestCleaner() {}


    public static Result clean(@Nullable String baseUrl, @Nullable String manifest, List<Rule> rules) {
        if (manifest == null || rules == null || !manifest.trim().startsWith("#EXTM3U")) return Result.unchanged(manifest);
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

            markAutomaticAds(baseUrl, segments, hasEndList(manifest));
            markGlobalMinority(baseUrl, segments);

            double totalDuration = 0;
            int removedCount = 0;
            double removedDuration = 0;
            int leadingRemoved = 0;
            boolean retainedSeen = false;
            Map<String, Integer> counts = new LinkedHashMap<>();
            List<RemovedSegment> details = new ArrayList<>();

            for (Segment segment : segments) {
                totalDuration += segment.duration;
                Rule rule = segment.namingAd ? NAMING_RULE : match(baseUrl, segment, rules);
                if (rule == null) {
                    retainedSeen = true;
                    continue;
                }
                segment.removed = true;
                removedCount++;
                removedDuration += segment.duration;
                if (!hasEndList(manifest) && !retainedSeen) {
                    leadingRemoved++;
                    if (segment.discontinuityBefore) segment.discontinuityRemoved = true;
                }
                String host = host(resolve(baseUrl, segment.uri));
                counts.merge(rule.id, 1, Integer::sum);
                details.add(new RemovedSegment(host, rule.id, segment.startSeconds, segment.duration));
            }

            if (removedCount == 0) return Result.unchanged(manifest, segments.size(), sampleOf(segments));
            if (removedCount == segments.size()) return Result.fallback(manifest, segments.size(), removedCount, "all_segments_matched");
            if ((double) removedCount / segments.size() > MAX_REMOVAL_RATIO) return Result.fallback(manifest, segments.size(), removedCount, "removal_ratio_limit");
            if (removedDuration > MAX_REMOVED_DURATION_SEC) return Result.fallback(manifest, segments.size(), removedCount, "removed_duration_limit");
            if (totalDuration <= 0) return Result.fallback(manifest, segments.size(), removedCount, "invalid_duration");
            if (!hasEndList(manifest) && (leadingRemoved > 0 && !manifest.contains("#EXT-X-MEDIA-SEQUENCE:"))) return Result.fallback(manifest, segments.size(), removedCount, "live_sequence_missing");
            int discontinuitiesRemoved = 0;
            for (Segment segment : segments) if (segment.removed && segment.discontinuityRemoved) discontinuitiesRemoved++;
            if (!hasEndList(manifest) && discontinuitiesRemoved > 0 && !manifest.contains("#EXT-X-DISCONTINUITY-SEQUENCE:")) return Result.fallback(manifest, segments.size(), removedCount, "live_discontinuity_sequence_missing");

            String output = render(nodes, manifest.endsWith("\n"), leadingRemoved, discontinuitiesRemoved);
            if (!isPlayable(output)) return Result.fallback(manifest, segments.size(), removedCount, "output_not_playable");
            return new Result(output, true, false, removedCount, removedDuration, segments.size(), "filtered", "",
                    Collections.unmodifiableMap(counts), Collections.unmodifiableList(details));
        } catch (RuntimeException e) {
            return Result.fallback(manifest, 0, 0, "parse_error:" + e.getClass().getSimpleName());
        }
    }

    private static String sampleOf(List<Segment> segments) {
        StringBuilder out = new StringBuilder();
        int count = Math.min(segments.size(), 8);
        for (int i = 0; i < count; i++) {
            Segment segment = segments.get(i);
            if (out.length() > 0) out.append(" | ");
            out.append(segment.duration).append("s ").append(segment.uri);
        }
        return out.toString();
    }

    private static void markGlobalMinority(@Nullable String baseUrl, List<Segment> segments) {
        if (segments.size() < 4) return;
        Map<String, Integer> hostCount = new LinkedHashMap<>();
        Map<String, Integer> dirCount = new LinkedHashMap<>();
        for (Segment segment : segments) {
            String uri = resolve(baseUrl, segment.uri);
            hostCount.merge(host(uri), 1, Integer::sum);
            dirCount.merge(directory(path(uri)), 1, Integer::sum);
        }
        if (hostCount.size() <= 1 && dirCount.size() <= 1) return;
        String mainHost = maxKey(hostCount);
        String mainDir = maxKey(dirCount);
        int total = segments.size();
        for (Segment segment : segments) {
            String uri = resolve(baseUrl, segment.uri);
            String host = host(uri);
            String dir = directory(path(uri));
            boolean minorHost = hostCount.size() > 1 && !host.equals(mainHost)
                    && hostCount.getOrDefault(host, 0) * 100 / Math.max(1, total) < 15;
            boolean minorDir = dirCount.size() > 1 && !dir.equals(mainDir)
                    && dirCount.getOrDefault(dir, 0) * 100 / Math.max(1, total) < 15;
            if (minorHost || minorDir) segment.namingAd = true;
        }
    }

    private static String maxKey(Map<String, Integer> map) {
        String key = "";
        int max = -1;
        for (Map.Entry<String, Integer> entry : map.entrySet()) {
            if (entry.getValue() > max) {
                max = entry.getValue();
                key = entry.getKey();
            }
        }
        return key;
    }

    private static void markAutomaticAds(@Nullable String baseUrl, List<Segment> segments, boolean endList) {
        markNamingAnomalies(segments, endList);
        List<List<Segment>> groups = splitGroups(segments);
        if (groups.size() < 2) return;

        double mainDuration = 0;
        int mainCount = 0;
        for (List<Segment> group : groups) {
            double duration = groupDuration(group);
            if (duration > mainDuration) {
                mainDuration = duration;
                mainCount = group.size();
            }
        }
        if (mainDuration <= 0) return;

        String mainHost = "";
        String mainPath = "";
        List<Segment> longest = null;
        for (List<Segment> group : groups) if (groupDuration(group) == mainDuration) { longest = group; break; }
        if (longest != null && !longest.isEmpty()) {
            String uri = resolve(baseUrl, longest.get(0).uri);
            mainHost = host(uri);
            mainPath = directory(path(uri));
        }

        for (List<Segment> group : groups) {
            if (group.isEmpty() || (group.size() == mainCount && groupDuration(group) == mainDuration)) continue;
            double duration = groupDuration(group);
            int score = 0;
            boolean explicitAd = false;
            boolean sequenceGap = hasSequenceGap(group);
            boolean lengthOutlier = false;
            for (Segment segment : group) {
                String uri = resolve(baseUrl, segment.uri);
                String lower = uri.toLowerCase(Locale.ROOT);
                boolean uriAd = AD_URI.matcher(lower).find();
                boolean hostAd = containsAdHost(host(uri));
                if (uriAd || hostAd || segment.adMarker) {
                    explicitAd = true;
                    segment.namingAd = true;
                }
                if (segment.namingAd) lengthOutlier = true;
            }
            if (explicitAd) score += 3;
            if (lengthOutlier) score += 2;
            if (sequenceGap) score += 2;
            boolean shortGroup = group.size() <= 3 && duration > 0 && duration <= 30
                    && duration < mainDuration * 0.30;
            if (shortGroup) score += 2;
            boolean diffHost = false;
            boolean diffPath = false;
            for (Segment segment : group) {
                String uri = resolve(baseUrl, segment.uri);
                String segmentHost = host(uri);
                String segmentPath = directory(path(uri));
                if (!mainHost.isEmpty() && !segmentHost.isEmpty() && !segmentHost.equals(mainHost)) diffHost = true;
                if (!mainPath.isEmpty() && !segmentPath.isEmpty() && !segmentPath.equals(mainPath)) diffPath = true;
            }
            if (diffHost) score++;
            if (diffPath) score++;
            if (group.size() * 1.0 <= Math.max(1, mainCount) * 0.30) score++;
            if (score >= 3 && (!shortGroup || diffHost || diffPath || explicitAd || sequenceGap || lengthOutlier)) {
                for (Segment segment : group) segment.namingAd = true;
            }
        }
    }

    private static List<List<Segment>> splitGroups(List<Segment> segments) {
        List<List<Segment>> groups = new ArrayList<>();
        List<Segment> current = new ArrayList<>();
        for (Segment segment : segments) {
            if (segment.discontinuityBefore && !current.isEmpty()) {
                groups.add(current);
                current = new ArrayList<>();
            }
            current.add(segment);
        }
        if (!current.isEmpty()) groups.add(current);
        return groups;
    }

    private static double groupDuration(List<Segment> group) {
        double duration = 0;
        for (Segment segment : group) duration += segment.duration;
        return duration;
    }

    private static String directory(String path) {
        int slash = path.lastIndexOf('/');
        return slash < 0 ? "" : path.substring(0, slash + 1);
    }

    private static boolean containsAdHost(String host) {
        String lower = host.toLowerCase(Locale.ROOT);
        return lower.contains("adservice") || lower.contains("adserver") || lower.contains("adsystem")
                || lower.contains("doubleclick") || lower.contains("googlesyndication")
                || lower.contains("advertising") || lower.contains("moatads")
                || lower.contains("scorecardresearch") || lower.contains("quantserve")
                || lower.contains("adnxs") || lower.contains("amazon-adsystem")
                || lower.contains("smaato") || lower.contains("adcolony")
                || lower.contains("applovin") || lower.contains("unityads") || lower.contains("vungle");
    }

    private static void markNamingAnomalies(List<Segment> segments, boolean endList) {
        Map<String, List<Segment>> groups = new LinkedHashMap<>();
        for (Segment segment : segments) {
            String path = path(resolve(null, segment.uri));
            int slash = path.lastIndexOf('/');
            String directory = slash < 0 ? "" : path.substring(0, slash + 1);
            groups.computeIfAbsent(directory, ignored -> new ArrayList<>()).add(segment);
        }
        for (List<Segment> siblings : groups.values()) {
            if (siblings.size() < 5) continue;
            Map<Integer, Integer> lengthCount = new LinkedHashMap<>();
            for (Segment sibling : siblings) lengthCount.merge(filename(sibling.uri).length(), 1, Integer::sum);
            int commonLength = 0;
            int commonCount = 0;
            for (Map.Entry<Integer, Integer> entry : lengthCount.entrySet()) {
                if (entry.getValue() > commonCount) { commonLength = entry.getKey(); commonCount = entry.getValue(); }
            }
            if (commonCount >= 4 && commonCount * 1.0 / siblings.size() >= 0.7) {
                for (Segment sibling : siblings) {
                    if (filename(sibling.uri).length() != commonLength) sibling.namingAd = true;
                }
            }
            if (hasSequenceGap(siblings)) {
                for (Segment sibling : siblings) {
                    if (isSequenceOutlier(sibling, siblings)) sibling.namingAd = true;
                }
            }
        }
    }

    private static boolean hasSequenceGap(List<Segment> group) {
        List<BigInteger> values = new ArrayList<>();
        for (Segment segment : group) {
            Matcher matcher = Pattern.compile("(\\d+)(?=\\.[^.]+(?:[?#].*)?$)").matcher(filename(segment.uri));
            if (!matcher.find()) return false;
            values.add(new BigInteger(matcher.group(1)));
        }
        if (values.size() < 2) return false;
        BigInteger min = Collections.min(values);
        BigInteger max = Collections.max(values);
        BigInteger expected = BigInteger.valueOf(values.size() - 1L);
        return max.subtract(min).subtract(expected).compareTo(BigInteger.valueOf(2)) >= 0;
    }

    private static boolean isSequenceOutlier(Segment target, List<Segment> group) {
        Matcher targetMatcher = Pattern.compile("(\\d+)(?=\\.[^.]+(?:[?#].*)?$)").matcher(filename(target.uri));
        if (!targetMatcher.find()) return false;
        BigInteger targetValue = new BigInteger(targetMatcher.group(1));
        List<BigInteger> others = new ArrayList<>();
        for (Segment segment : group) {
            if (segment == target) continue;
            Matcher matcher = Pattern.compile("(\\d+)(?=\\.[^.]+(?:[?#].*)?$)").matcher(filename(segment.uri));
            if (!matcher.find()) return false;
            others.add(new BigInteger(matcher.group(1)));
        }
        if (others.size() < 2) return false;
        BigInteger min = Collections.min(others);
        BigInteger max = Collections.max(others);
        BigInteger range = max.subtract(min);
        BigInteger gap = targetValue.compareTo(min) < 0 ? min.subtract(targetValue)
                : targetValue.compareTo(max) > 0 ? targetValue.subtract(max) : BigInteger.ZERO;
        return range.compareTo(BigInteger.valueOf(others.size())) <= 0
                && gap.compareTo(BigInteger.valueOf(others.size() + 2L)) >= 0;
    }

    private static String path(String uri) {
        try { return URI.create(uri).getPath() == null ? uri : URI.create(uri).getPath(); }
        catch (RuntimeException e) { return uri; }
    }

    private static String filename(String uri) {
        String path = path(uri);
        int slash = path.lastIndexOf('/');
        return slash < 0 ? path : path.substring(slash + 1);
    }

    private static Rule match(@Nullable String baseUrl, Segment segment, List<Rule> rules) {
        String baseHost = host(baseUrl);
        String resolved = resolve(baseUrl, segment.uri);
        String segmentHost = host(resolved);
        for (Rule rule : rules) {
            boolean scopedBySuffix = !rule.playlistHostSuffixes.isEmpty() && matchesHost(baseHost, rule.playlistHostSuffixes);
            boolean scopedByPattern = !rule.playlistHostPatterns.isEmpty() && matchesPattern(baseHost, rule.playlistHostPatterns);
            if ((!rule.playlistHostSuffixes.isEmpty() || !rule.playlistHostPatterns.isEmpty())
                    && !scopedBySuffix && !scopedByPattern) continue;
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
        private final List<Pattern> playlistHostPatterns;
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
            playlistHostPatterns = compilePatterns(builder.playlistHostPatterns);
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
            private final List<String> playlistHostPatterns = new ArrayList<>();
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
            public Builder playlistHostRegex(String... values) { if (values != null) Collections.addAll(playlistHostPatterns, values); return this; }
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
        public final int totalSegments;
        public final String reason;
        public final double removedDurationSeconds;
        public final String sample;
        public final Map<String, Integer> ruleCounts;
        public final List<RemovedSegment> removedDetails;

        private Result(String manifest, boolean changed, boolean fallback, int removedSegments,
                       double removedDurationSeconds, int totalSegments, String reason, String sample, Map<String, Integer> ruleCounts,
                       List<RemovedSegment> removedDetails) {
            this.manifest = manifest;
            this.changed = changed;
            this.fallback = fallback;
            this.removedSegments = removedSegments;
            this.totalSegments = totalSegments;
            this.reason = reason;
            this.removedDurationSeconds = removedDurationSeconds;
            this.sample = sample;
            this.ruleCounts = ruleCounts;
            this.removedDetails = removedDetails;
        }

        private static Result unchanged(String manifest) { return unchanged(manifest, 0, ""); }
        private static Result unchanged(String manifest, int totalSegments, String sample) { return new Result(manifest, false, false, 0, 0, totalSegments, "no_match", sample, Map.of(), List.of()); }
        private static Result fallback(String manifest) { return fallback(manifest, 0, 0, "fallback"); }
        private static Result fallback(String manifest, int totalSegments, int removedSegments, String reason) {
            return new Result(manifest, false, true, removedSegments, 0, totalSegments, reason, "", Map.of(), List.of());
        }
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
        boolean namingAd;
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
