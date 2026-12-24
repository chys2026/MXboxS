package com.ssmhdssmhd.mxboxs.player.exo;

import android.net.Uri;
import android.util.Log;

import androidx.annotation.Nullable;

import java.util.Map;

/** Structured diagnostics for HLS ad filtering. */
public final class HlsAdFilterLogger {

    private static final String TAG = "HlsAdFilter";

    private HlsAdFilterLogger() {}

    public static void bypass(@Nullable String url, String reason, long length) {
        Log.d(TAG, fields("bypass", url, "reason", reason, "length", length));
    }

    public static void notManifest(@Nullable String url, int bytes) {
        Log.w(TAG, fields("not_manifest", url, "bytes", bytes));
    }

    public static void filtered(@Nullable String url, HlsManifestCleaner.Result result) {
        Log.i(TAG, fields("filtered", url,
                "removed", result.removedSegments,
                "total", result.totalSegments,
                "duration_seconds", result.removedDurationSeconds,
                "rules", result.ruleCounts));
    }

    public static void unchanged(@Nullable String url, HlsManifestCleaner.Result result) {
        Log.i(TAG, fields("unchanged", url,
                "reason", result.reason,
                "matched", result.removedSegments,
                "total", result.totalSegments,
                "fallback", result.fallback));
    }

    public static void error(@Nullable String url, String reason) {
        Log.e(TAG, fields("error", url, "reason", reason));
    }

    private static String fields(String event, @Nullable String url, Object... values) {
        StringBuilder out = new StringBuilder("event=").append(event)
                .append(" host=").append(host(url));
        for (int i = 0; i + 1 < values.length; i += 2) {
            out.append(' ').append(values[i]).append('=').append(format(values[i + 1]));
        }
        return out.toString();
    }

    private static String format(Object value) {
        if (value instanceof Map<?, ?>) return value.toString();
        String text = String.valueOf(value);
        return text.replace('\n', ' ').replace('\r', ' ');
    }

    private static String host(@Nullable String url) {
        if (url == null) return "unknown";
        try {
            String host = Uri.parse(url).getHost();
            return host == null || host.isEmpty() ? "unknown" : host;
        } catch (RuntimeException e) {
            return "unknown";
        }
    }
}
