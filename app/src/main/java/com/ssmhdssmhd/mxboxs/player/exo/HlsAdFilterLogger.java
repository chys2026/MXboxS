package com.ssmhdssmhd.mxboxs.player.exo;

import android.net.Uri;
import android.util.Log;

import com.ssmhdssmhd.mxboxs.App;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

import androidx.annotation.Nullable;

import java.util.Map;

/** Structured diagnostics for HLS ad filtering. */
public final class HlsAdFilterLogger {

    private static final String TAG = "HlsAdFilter";
    private static final String FILE_NAME = "hls-ad-filter.log";
    private static final long MAX_FILE_BYTES = 512 * 1024;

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
                "fallback", result.fallback,
                "sample", result.sample));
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
        String message = out.toString();
        persist(message);
        return message;
    }

    public static synchronized String readAll() {
        File file = logFile();
        if (!file.isFile()) return "暂无去广告日志。播放一次 HLS 视频后，日志会显示在这里。";
        try {
            StringBuilder out = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                    new FileInputStream(file), StandardCharsets.UTF_8))) {
                char[] buffer = new char[8192];
                int read;
                while ((read = reader.read(buffer)) != -1) out.append(buffer, 0, read);
            }
            return out.toString();
        } catch (IOException e) {
            return "读取日志失败：" + e.getClass().getSimpleName();
        }
    }

    public static synchronized void clear() {
        File file = logFile();
        if (file.exists() && !file.delete()) {
            try { new FileOutputStream(file).close(); }
            catch (IOException ignored) {}
        }
    }

    private static synchronized void persist(String message) {
        try {
            File file = logFile();
            file.getParentFile().mkdirs();
            String line = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.ROOT)
                    .format(new Date()) + " " + message + System.lineSeparator();
            try (OutputStreamWriter writer = new OutputStreamWriter(
                    new FileOutputStream(file, true), StandardCharsets.UTF_8)) {
                writer.write(line);
            }
            if (file.length() > MAX_FILE_BYTES) {
                trimToTail(file);
            }
        } catch (Exception ignored) {
        }
    }

    private static void trimToTail(File file) throws IOException {
        int keep = (int) (MAX_FILE_BYTES * 0.75);
        byte[] data = new byte[(int) file.length()];
        try (FileInputStream in = new FileInputStream(file)) {
            int offset = 0;
            int read;
            while (offset < data.length && (read = in.read(data, offset, data.length - offset)) != -1) offset += read;
        }
        int start = Math.max(0, data.length - keep);
        while (start < data.length && data[start] != '\n') start++;
        int begin = Math.min(start + 1, data.length);
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(data, begin, data.length - begin);
        }
    }

    private static File logFile() {
        return new File(App.get().getFilesDir(), FILE_NAME);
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
