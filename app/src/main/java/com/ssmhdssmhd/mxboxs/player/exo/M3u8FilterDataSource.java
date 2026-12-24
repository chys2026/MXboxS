package com.ssmhdssmhd.mxboxs.player.exo;

import android.net.Uri;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.media3.common.C;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.TransferListener;

import com.ssmhdssmhd.mxboxs.setting.Setting;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Filters HLS manifests while leaving media segments on the upstream data source. */
public class M3u8FilterDataSource implements DataSource {

    private static final int MANIFEST_LIMIT_BYTES = 4 * 1024 * 1024;

    private final DataSource upstream;
    private final List<TransferListener> transferListeners = new ArrayList<>();
    @Nullable private byte[] manifestBytes;
    @Nullable private Uri currentUri;
    private int readPosition;
    private boolean servingManifest;

    public M3u8FilterDataSource(DataSource upstream, @Nullable String m3u8Url,
                                @NonNull Map<String, String> headers) {
        this.upstream = upstream;
        upstream.addTransferListener(new TransferListener() {
            @Override
            public void onTransferInitializing(@NonNull DataSource dataSource, @NonNull DataSpec dataSpec, boolean cacheRead) {
                for (TransferListener listener : transferListeners) listener.onTransferInitializing(M3u8FilterDataSource.this, dataSpec, cacheRead);
            }

            @Override
            public void onTransferStart(@NonNull DataSource dataSource, @NonNull DataSpec dataSpec, boolean cacheRead) {
                for (TransferListener listener : transferListeners) listener.onTransferStart(M3u8FilterDataSource.this, dataSpec, cacheRead);
            }

            @Override
            public void onBytesTransferred(@NonNull DataSource dataSource, @NonNull DataSpec dataSpec, boolean cacheRead, int bytes) {
                for (TransferListener listener : transferListeners) listener.onBytesTransferred(M3u8FilterDataSource.this, dataSpec, cacheRead, bytes);
            }

            @Override
            public void onTransferEnd(@NonNull DataSource dataSource, @NonNull DataSpec dataSpec, boolean cacheRead) {
                for (TransferListener listener : transferListeners) listener.onTransferEnd(M3u8FilterDataSource.this, dataSpec, cacheRead);
            }
        });
    }

    public static DataSource.Factory wrap(DataSource.Factory base, @Nullable String playbackUrl,
                                          @NonNull Map<String, String> headers) {
        if (!Setting.isAdblock() || playbackUrl == null) return base;
        return () -> new M3u8FilterDataSource(base.createDataSource(), playbackUrl, headers);
    }

    private static boolean looksLikeHls(String url) {
        try {
            String path = Uri.parse(url).getPath();
            if (path != null && (path.toLowerCase(java.util.Locale.ROOT).endsWith(".m3u8")
                    || path.toLowerCase(java.util.Locale.ROOT).endsWith(".m3u"))) return true;
        } catch (Exception ignored) {
        }
        String lower = url.toLowerCase(java.util.Locale.ROOT);
        return lower.contains("m3u8") || lower.contains("m3u");
    }

    @Override
    public long open(@NonNull DataSpec dataSpec) throws IOException {
        clearManifest();
        currentUri = dataSpec.uri;
        long upstreamLength;
        try {
            upstreamLength = upstream.open(dataSpec);
        } catch (IOException e) {
            HlsAdFilterLogger.error(dataSpec.uri.toString(), "upstream_open:" + e.getClass().getSimpleName());
            throw e;
        }
        if (dataSpec.position != 0) {
            HlsAdFilterLogger.bypass(dataSpec.uri.toString(), "range_request", upstreamLength);
            return upstreamLength;
        }
        boolean urlLooksLikeHls = looksLikeHls(dataSpec.uri.toString());
        boolean responseLooksLikeHls = isHlsResponse();
        if (!urlLooksLikeHls && !responseLooksLikeHls) {
            HlsAdFilterLogger.bypass(dataSpec.uri.toString(), "non_hls_url_and_content_type", upstreamLength);
            return upstreamLength;
        }

        byte[] original = readManifest(upstreamLength);
        if (original == null) {
            HlsAdFilterLogger.bypass(dataSpec.uri.toString(), "manifest_size_limit", upstreamLength);
            return upstreamLength;
        }
        String body = new String(original, StandardCharsets.UTF_8);
        if (!body.startsWith("#EXTM3U")) {
            HlsAdFilterLogger.notManifest(dataSpec.uri.toString(), original.length);
            manifestBytes = original;
            readPosition = 0;
            servingManifest = true;
            return original.length;
        }

        HlsManifestCleaner.Result cleaned = HlsManifestCleaner.clean(
                dataSpec.uri.toString(), body, HlsRulesProvider.get());
        byte[] finalBytes;
        if (cleaned.changed) {
            finalBytes = cleaned.manifest.getBytes(StandardCharsets.UTF_8);
            HlsAdFilterLogger.filtered(dataSpec.uri.toString(), cleaned);
        } else {
            finalBytes = original;
            HlsAdFilterLogger.unchanged(dataSpec.uri.toString(), cleaned);
        }
        manifestBytes = finalBytes;
        readPosition = 0;
        servingManifest = true;
        return finalBytes.length;
    }

    private boolean isHlsResponse() {
        for (Map.Entry<String, List<String>> entry : upstream.getResponseHeaders().entrySet()) {
            if (!"content-type".equalsIgnoreCase(entry.getKey())) continue;
            for (String value : entry.getValue()) {
                String lower = value == null ? "" : value.toLowerCase(java.util.Locale.ROOT);
                if (lower.contains("mpegurl") || lower.contains("m3u")) return true;
            }
        }
        return false;
    }

    @Nullable
    private byte[] readManifest(long upstreamLength) throws IOException {
        if (upstreamLength > MANIFEST_LIMIT_BYTES) return null;
        ByteArrayOutputStream output = new ByteArrayOutputStream(upstreamLength > 0 ? (int) upstreamLength : 8192);
        byte[] buffer = new byte[8192];
        int total = 0;
        while (true) {
            int read = upstream.read(buffer, 0, buffer.length);
            if (read == C.RESULT_END_OF_INPUT) break;
            if (read <= 0) continue;
            total += read;
            if (total > MANIFEST_LIMIT_BYTES) {
                output.write(buffer, 0, read);
                byte[] prefix = output.toByteArray();
                ByteArrayOutputStream fallback = new ByteArrayOutputStream(total + 8192);
                fallback.write(prefix);
                while (true) {
                    read = upstream.read(buffer, 0, buffer.length);
                    if (read == C.RESULT_END_OF_INPUT) break;
                    if (read > 0) fallback.write(buffer, 0, read);
                }
                return fallback.toByteArray();
            }
            output.write(buffer, 0, read);
        }
        return output.toByteArray();
    }

    @Override
    public int read(@NonNull byte[] buffer, int offset, int length) throws IOException {
        if (!servingManifest || manifestBytes == null) return upstream.read(buffer, offset, length);
        int remaining = manifestBytes.length - readPosition;
        int count = Math.min(length, remaining);
        if (count <= 0) return C.RESULT_END_OF_INPUT;
        System.arraycopy(manifestBytes, readPosition, buffer, offset, count);
        readPosition += count;
        return count;
    }

    @Override
    public void close() throws IOException {
        try {
            upstream.close();
        } finally {
            clearManifest();
            currentUri = null;
        }
    }

    @Override
    @Nullable
    public Uri getUri() {
        if (currentUri != null) return currentUri;
        return upstream.getUri();
    }

    @Override
    public void addTransferListener(@NonNull TransferListener listener) {
        transferListeners.add(listener);
    }

    public void removeTransferListener(@NonNull TransferListener listener) {
        transferListeners.remove(listener);
    }

    private void clearManifest() {
        manifestBytes = null;
        readPosition = 0;
        servingManifest = false;
    }
}
