package com.ssmhdssmhd.mxboxs.player.exo;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class HlsManifestCleanerTest {

    private static final String BASE = "https://video.example.com/path/index.m3u8";

    @Test
    public void removesSegmentWhenTwoSignalsMatch() {
        String m = "#EXTM3U\n#EXT-X-TARGETDURATION:8\n#EXT-X-DISCONTINUITY\n#EXTINF:7.166667,\nhttps://ads.example.com/preroll/ad-1.ts\n#EXT-X-DISCONTINUITY\n#EXTINF:8.0,\nmain-1.ts\n#EXTINF:8.0,\nmain-2.ts\n#EXT-X-ENDLIST\n";
        HlsManifestCleaner.Rule rule = HlsManifestCleaner.Rule.builder("r1")
                .segmentHosts("ads.example.com").uriPatterns("/preroll/").minimumSignals(2).build();
        HlsManifestCleaner.Result res = HlsManifestCleaner.clean(BASE, m, List.of(rule));
        assertTrue(res.changed);
        assertEquals(1, res.removedSegments);
        assertFalse(res.manifest.contains("ad-1.ts"));
        assertTrue(res.manifest.contains("main-1.ts"));
        assertTrue(res.manifest.startsWith("#EXTM3U"));
    }

    @Test
    public void leavesUnchangedWhenRuleDoesNotMatch() {
        String m = "#EXTM3U\n#EXTINF:8.0,\nmain-1.ts\n#EXT-X-ENDLIST\n";
        HlsManifestCleaner.Result res = HlsManifestCleaner.clean(BASE, m,
                List.of(HlsManifestCleaner.Rule.builder("r2").segmentHosts("ads.example.com").build()));
        assertFalse(res.changed);
        assertEquals(m, res.manifest);
    }

    @Test
    public void fallsBackWhenRemovingTooMuch() {
        String m = "#EXTM3U\n#EXTINF:7.0,\nhttps://ads.example.com/a1.ts\n#EXTINF:7.0,\nhttps://ads.example.com/a2.ts\n#EXTINF:8.0,\nmain.ts\n#EXT-X-ENDLIST\n";
        HlsManifestCleaner.Result res = HlsManifestCleaner.clean(BASE, m,
                List.of(HlsManifestCleaner.Rule.builder("r3").segmentHosts("ads.example.com").build()));
        assertTrue(res.fallback);
        assertFalse(res.changed);
        assertEquals("removal_ratio_limit", res.reason);
        assertEquals(2, res.removedSegments);
        assertEquals(m, res.manifest);
    }

    @Test
    public void doesNotFilterMasterPlaylist() {
        String m = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=800000\nlow/index.m3u8\n";
        HlsManifestCleaner.Result res = HlsManifestCleaner.clean(BASE, m,
                List.of(HlsManifestCleaner.Rule.builder("r4").uriPatterns("index\\.m3u8").build()));
        assertFalse(res.changed);
        assertEquals(m, res.manifest);
    }

    @Test
    public void removesCrossDomainDiscontinuityBlock() {
        String m = "#EXTM3U\n#EXT-X-DISCONTINUITY\n#EXTINF:7.0,\nhttps://cdn.other.example/ad.ts\n#EXT-X-DISCONTINUITY\n#EXTINF:8.0,\nmain-1.ts\n#EXTINF:8.0,\nmain-2.ts\n#EXT-X-ENDLIST\n";
        HlsManifestCleaner.Result res = HlsManifestCleaner.clean(BASE, m,
                List.of(HlsManifestCleaner.Rule.builder("r5").requireDiscontinuity().requireCrossDomain().minimumSignals(2).build()));
        assertTrue(res.changed);
        assertEquals(1, res.removedSegments);
        assertTrue(Math.abs(res.removedDurationSeconds - 7.0) < 0.001);
        assertFalse(res.manifest.contains("ad.ts"));
    }

    @Test
    public void removesLeadingLiveSegmentAndAdvancesSequences() {
        String m = "#EXTM3U\n#EXT-X-MEDIA-SEQUENCE:100\n#EXT-X-DISCONTINUITY-SEQUENCE:5\n#EXT-X-DISCONTINUITY\n#EXTINF:7.0,\nhttps://ads.example.com/ad.ts\n#EXTINF:8.0,\nmain-1.ts\n#EXTINF:8.0,\nmain-2.ts\n#EXTINF:8.0,\nmain-3.ts\n";
        HlsManifestCleaner.Result res = HlsManifestCleaner.clean(BASE, m,
                List.of(HlsManifestCleaner.Rule.builder("r6").segmentHosts("ads.example.com").build()));
        assertTrue(res.changed);
        assertFalse(res.fallback);
        assertTrue(res.manifest.contains("#EXT-X-MEDIA-SEQUENCE:101"));
        assertTrue(res.manifest.contains("#EXT-X-DISCONTINUITY-SEQUENCE:6"));
        assertFalse(res.manifest.contains("ad.ts"));
    }

    @Test
    public void removesMiddleLiveSegmentWithoutDiscardingPlaylist() {
        String m = "#EXTM3U\n#EXT-X-MEDIA-SEQUENCE:100\n#EXTINF:8.0,\nmain-1.ts\n#EXTINF:7.0,\nhttps://ads.example.com/ad.ts\n#EXTINF:8.0,\nmain-2.ts\n";
        HlsManifestCleaner.Result res = HlsManifestCleaner.clean(BASE, m,
                List.of(HlsManifestCleaner.Rule.builder("r7").segmentHosts("ads.example.com").build()));
        assertTrue(res.changed);
        assertFalse(res.fallback);
        assertFalse(res.manifest.contains("ad.ts"));
        assertTrue(res.manifest.contains("main-1.ts"));
    }

    @Test
    public void removesAdMarkerSegment() {
        String m = "#EXTM3U\n#EXT-X-CUE-OUT:10\n#EXTINF:5.0,\nad.ts\n#EXT-X-CUE-IN\n#EXTINF:10.0,\nmain-1.ts\n#EXTINF:10.0,\nmain-2.ts\n#EXTINF:10.0,\nmain-3.ts\n#EXT-X-ENDLIST\n";
        HlsManifestCleaner.Result res = HlsManifestCleaner.clean(BASE, m,
                List.of(HlsManifestCleaner.Rule.builder("r8").requireAdMarker().build()));
        assertTrue(res.changed);
        assertFalse(res.manifest.contains("ad.ts"));
    }

    @Test
    public void removesShortDiscontinuityGroupWithFilenameLengthOutlier() {
        String m = "#EXTM3U\n#EXT-X-TARGETDURATION:8\n"
                + "#EXTINF:8.0,\nseg0001.ts\n#EXTINF:8.0,\nseg0002.ts\n"
                + "#EXTINF:8.0,\nseg0003.ts\n#EXTINF:8.0,\nseg0004.ts\n"
                + "#EXTINF:8.0,\nseg0005.ts\n#EXT-X-DISCONTINUITY\n"
                + "#EXTINF:5.0,\nlongadvertisement0001.ts\n#EXTINF:5.0,\nlongadvertisement0002.ts\n#EXT-X-DISCONTINUITY\n"
                + "#EXTINF:8.0,\nseg0006.ts\n#EXT-X-ENDLIST\n";
        HlsManifestCleaner.Result res = HlsManifestCleaner.clean(BASE, m, List.of());
        assertTrue(res.changed);
        assertFalse(res.manifest.contains("longadvertisement0001.ts"));
        assertFalse(res.manifest.contains("longadvertisement0002.ts"));
        assertTrue(res.manifest.contains("seg0006.ts"));
    }

    @Test
    public void preservesContinuousSequenceAcrossDiscontinuity() {
        String m = "#EXTM3U\n#EXT-X-TARGETDURATION:8\n"
                + "#EXTINF:8.0,\nseg0001.ts\n#EXTINF:8.0,\nseg0002.ts\n"
                + "#EXTINF:8.0,\nseg0003.ts\n#EXTINF:8.0,\nseg0004.ts\n"
                + "#EXTINF:8.0,\nseg0005.ts\n#EXT-X-DISCONTINUITY\n"
                + "#EXTINF:8.0,\nseg0006.ts\n#EXTINF:8.0,\nseg0007.ts\n"
                + "#EXTINF:8.0,\nseg0008.ts\n#EXTINF:8.0,\nseg0009.ts\n"
                + "#EXT-X-ENDLIST\n";
        HlsManifestCleaner.Result res = HlsManifestCleaner.clean(BASE, m, List.of());
        assertFalse(res.changed);
        assertEquals(m, res.manifest);
    }

    @Test
    public void detectsShortCrossDomainAdGroupWithoutAdKeywords() {
        String m = "#EXTM3U\n#EXT-X-TARGETDURATION:8\n"
                + "#EXTINF:8.0,\nhttps://main.example/v/seg0001.ts\n"
                + "#EXTINF:8.0,\nhttps://main.example/v/seg0002.ts\n"
                + "#EXTINF:8.0,\nhttps://main.example/v/seg0003.ts\n"
                + "#EXTINF:8.0,\nhttps://main.example/v/seg0004.ts\n"
                + "#EXTINF:8.0,\nhttps://main.example/v/seg0005.ts\n#EXT-X-DISCONTINUITY\n"
                + "#EXTINF:3.0,\nhttps://media-cdn.example/x91.ts\n"
                + "#EXTINF:3.0,\nhttps://media-cdn.example/x92.ts\n#EXT-X-DISCONTINUITY\n"
                + "#EXTINF:8.0,\nhttps://main.example/v/seg0006.ts\n"
                + "#EXTINF:8.0,\nhttps://main.example/v/seg0007.ts\n"
                + "#EXTINF:8.0,\nhttps://main.example/v/seg0008.ts\n"
                + "#EXT-X-ENDLIST\n";
        HlsManifestCleaner.Result res = HlsManifestCleaner.clean(BASE, m, List.of());
        assertTrue(res.changed);
        assertFalse(res.manifest.contains("x91.ts"));
        assertFalse(res.manifest.contains("x92.ts"));
        assertTrue(res.manifest.contains("seg0006.ts"));
    }

    @Test
    public void preservesNormalLongDiscontinuityGroup() {
        String m = "#EXTM3U\\n#EXT-X-TARGETDURATION:8\\n"
                + "#EXTINF:8.0,\nmain-1.ts\n#EXTINF:8.0,\nmain-2.ts\n"
                + "#EXTINF:8.0,\nmain-3.ts\n#EXTINF:8.0,\nmain-4.ts\n"
                + "#EXT-X-DISCONTINUITY\n#EXTINF:8.0,\nsegment-5.ts\n"
                + "#EXTINF:8.0,\nsegment-6.ts\n#EXTINF:8.0,\nsegment-7.ts\n"
                + "#EXTINF:8.0,\nsegment-8.ts\n#EXT-X-ENDLIST\n";
        HlsManifestCleaner.Result res = HlsManifestCleaner.clean(BASE, m, List.of());
        assertFalse(res.changed);
        assertEquals(m, res.manifest);
    }

    @Test
    public void playlistHostRegexScopesRule() {
        String m = "#EXTM3U\n#EXTINF:7.0,\nhttps://ads.example.com/ad.ts\n#EXTINF:8.0,\nmain-1.ts\n#EXTINF:8.0,\nmain-2.ts\n#EXTINF:8.0,\nmain-3.ts\n#EXT-X-ENDLIST\n";
        // 清单 host 匹配 video.example.com → 命中；规则限定 playlistHostRegex 才生效
        HlsManifestCleaner.Rule scoped = HlsManifestCleaner.Rule.builder("r-scoped")
                .playlistHostRegex("video\\.example\\.com")
                .segmentHosts("ads.example.com")
                .build();
        HlsManifestCleaner.Result hit = HlsManifestCleaner.clean(BASE, m, List.of(scoped));
        assertTrue(hit.changed);
        assertFalse(hit.manifest.contains("ad.ts"));

        // 清单 host 不匹配 other.com → 不生效
        HlsManifestCleaner.Rule other = HlsManifestCleaner.Rule.builder("r-other")
                .playlistHostRegex("other\\.example\\.com")
                .segmentHosts("ads.example.com")
                .build();
        HlsManifestCleaner.Result miss = HlsManifestCleaner.clean(BASE, m, List.of(other));
        assertFalse(miss.changed);
    }
}
