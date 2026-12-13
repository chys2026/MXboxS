package com.ssmhdssmhd.mxboxs.player.exo;

import android.net.Uri;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.media3.common.C;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.TransferListener;

import com.ssmhdssmhd.mxboxs.setting.Setting;
import com.github.catvod.net.OkHttp;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/**
 * 包装上游 {@link DataSource}，在 M3U8 清单请求时拦截并过滤广告片段。
 * 非 M3U8 请求直接透传上游，不影响 TS 段下载。
 */
public class M3u8FilterDataSource implements DataSource {

    private static final String TAG = "M3u8FilterDS";

    private final DataSource upstream;
    private final String m3u8Url;
    private final Map<String, String> headers;

    @Nullable private byte[] filteredBytes;
    private int readPosition;
    private boolean servingFiltered;
    @Nullable private Uri currentUri;
    private final List<TransferListener> transferListeners = new ArrayList<>();
    private long bytesTransferred;

    public M3u8FilterDataSource(DataSource upstream, @Nullable String m3u8Url,
                                @NonNull Map<String, String> headers) {
        this.upstream = upstream;
        this.m3u8Url = m3u8Url;
        this.headers = headers;
        upstream.addTransferListener(new TransferListener() {
            @Override
            public void onTransferInitializing(@NonNull DataSource dataSource, @NonNull DataSpec dataSpec, boolean cacheRead) {
                for (TransferListener l : transferListeners) l.onTransferInitializing(M3u8FilterDataSource.this, dataSpec, cacheRead);
            }

            @Override
            public void onTransferStart(@NonNull DataSource dataSource, @NonNull DataSpec dataSpec, boolean cacheRead) {
                for (TransferListener l : transferListeners) l.onTransferStart(M3u8FilterDataSource.this, dataSpec, cacheRead);
            }

            @Override
            public void onBytesTransferred(@NonNull DataSource dataSource, @NonNull DataSpec dataSpec, boolean cacheRead, int bytes) {
                bytesTransferred += bytes;
                for (TransferListener l : transferListeners) l.onBytesTransferred(M3u8FilterDataSource.this, dataSpec, cacheRead, bytes);
            }

            @Override
            public void onTransferEnd(@NonNull DataSource dataSource, @NonNull DataSpec dataSpec, boolean cacheRead) {
                for (TransferListener l : transferListeners) l.onTransferEnd(M3u8FilterDataSource.this, dataSpec, cacheRead);
            }
        });
    }

    /** 创建包装工厂：仅当 adblock 开启且 URL 像 M3U8 时才生效。 */
    public static DataSource.Factory wrap(DataSource.Factory base, @Nullable String playbackUrl,
                                          @NonNull Map<String, String> headers) {
        if (!Setting.isAdblock() || playbackUrl == null || !playbackUrl.contains(".m3u8")) {
            return base;
        }
        return () -> new M3u8FilterDataSource(base.createDataSource(), playbackUrl, headers);
    }

    @Override
    public long open(@NonNull DataSpec dataSpec) throws IOException {
        currentUri = dataSpec.uri;
        if (m3u8Url != null && dataSpec.position == 0 && m3u8Url.equals(dataSpec.uri.toString())) {
            byte[] bytes = fetchAndFilter(m3u8Url, dataSpec);
            if (bytes != null) {
                filteredBytes = bytes;
                readPosition = 0;
                servingFiltered = true;
                return bytes.length;
            }
        }
        servingFiltered = false;
        filteredBytes = null;
        return upstream.open(dataSpec);
    }

    @Override
    public int read(@NonNull byte[] buffer, int offset, int length) throws IOException {
        if (servingFiltered && filteredBytes != null) {
            int remaining = filteredBytes.length - readPosition;
            int toRead = Math.min(length, remaining);
            if (toRead <= 0) return C.RESULT_END_OF_INPUT;
            System.arraycopy(filteredBytes, readPosition, buffer, offset, toRead);
            readPosition += toRead;
            return toRead;
        }
        return upstream.read(buffer, offset, length);
    }

    @Override
    public void close() throws IOException {
        if (servingFiltered) {
            filteredBytes = null;
            readPosition = 0;
            servingFiltered = false;
            currentUri = null;
            return;
        }
        upstream.close();
    }

    @Override
    public @Nullable Uri getUri() {
        if (servingFiltered) return currentUri;
        try {
            java.lang.reflect.Method m = upstream.getClass().getMethod("getUri");
            Object result = m.invoke(upstream);
            return result instanceof Uri ? (Uri) result : null;
        } catch (Exception e) {
            return currentUri;
        }
    }

    @Override
    public void addTransferListener(@NonNull TransferListener listener) {
        transferListeners.add(listener);
    }

    @Override
    public void removeTransferListener(@NonNull TransferListener listener) {
        transferListeners.remove(listener);
    }

    private @Nullable byte[] fetchAndFilter(String url, DataSpec dataSpec) {
        try {
            OkHttpClient client = OkHttp.player();
            Request.Builder rb = new Request.Builder().url(url);
            for (Map.Entry<String, String> e : headers.entrySet()) {
                if (e.getValue() != null && !e.getValue().isEmpty()) {
                    rb.header(e.getKey(), e.getValue());
                }
            }
            Response resp = client.newCall(rb.build()).execute();
            try {
                if (!resp.isSuccessful()) {
                    Log.w(TAG, "M3U8 fetch failed: HTTP " + resp.code());
                    return null;
                }
                String body = resp.body() != null ? resp.body().string() : null;
                if (body == null || body.isEmpty()) return null;

                M3u8Filter.Result result = M3u8Filter.purify(url, body);
                String finalContent = (result.filtered && result.content != null) ? result.content : body;
                if (result.filtered) Log.i(TAG, "filtered " + result.removedSegments + " ad segments");
                return finalContent.getBytes(StandardCharsets.UTF_8);
            } finally {
                resp.close();
            }
        } catch (Exception e) {
            Log.w(TAG, "M3U8 filter fetch error", e);
            return null;
        }
    }
}
