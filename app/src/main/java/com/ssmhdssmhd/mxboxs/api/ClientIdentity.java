package com.ssmhdssmhd.mxboxs.api;

import android.text.TextUtils;
import android.util.Log;

import com.github.catvod.net.OkHttp;
import com.github.catvod.utils.Json;
import com.github.catvod.utils.Path;
import com.github.catvod.utils.Prefers;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.File;
import java.io.FileWriter;
import java.util.ArrayList;
import java.util.List;

/**
 * 部分订阅接口按客户端标识（User-Agent）区分原版「影视」「OK影视」与本应用，
 * 非原版会在配置里塞入降级提示 notice 并关闭网盘与直播。
 * 这里在拿到降级提示时用备选标识重试，把第一个不再降级的标识记下来复用。
 */
public final class ClientIdentity {

    private static final String TAG = "ClientIdentity";
    private static final String PREF = "client_ua";
    private static final String MARKER = "不是原版";
    private static final String[] CANDIDATES = {"okhttp/5.5.0", "okhttp/5.5.1", "okhttp/5.4.0", "okhttp/5.0.0-alpha.14", "okhttp/4.12.0", "okhttp/3.12.13"};

    private ClientIdentity() {
    }

    public static void apply() {
        String ua = Prefers.getString(PREF);
        if (!TextUtils.isEmpty(ua)) OkHttp.setUserAgent(ua);
    }

    public static boolean rejected(String notice) {
        return !TextUtils.isEmpty(notice) && notice.contains(MARKER);
    }

    public static boolean resolve(String url) {
        if (TextUtils.isEmpty(url) || !url.startsWith("http")) return false;
        for (String ua : candidates()) {
            String notice = notice(url, ua);
            if (notice == null) continue;
            if (!notice.contains(MARKER)) {
                Prefers.put(PREF, ua);
                OkHttp.setUserAgent(ua);
                log("accepted ua=" + ua);
                return true;
            }
        }
        return false;
    }

    private static List<String> candidates() {
        List<String> items = new ArrayList<>();
        String cached = Prefers.getString(PREF);
        if (!TextUtils.isEmpty(cached)) items.add(cached);
        for (String item : CANDIDATES) if (!items.contains(item)) items.add(item);
        return items;
    }

    private static String notice(String url, String ua) {
        try {
            JsonElement element = Json.parse(Decoder.getJson(url, TAG, ua));
            if (!element.isJsonObject()) return null;
            JsonObject object = element.getAsJsonObject();
            String notice = object.has("urls") ? "" : Json.safeString(object, "notice");
            log("ua=" + ua + " notice=" + notice);
            return notice;
        } catch (Throwable e) {
            log("ua=" + ua + " fail=" + e);
            return null;
        }
    }

    private static void log(String text) {
        Log.w(TAG, text);
        try {
            File file = new File(Path.cache(), "client_ua.txt");
            try (FileWriter writer = new FileWriter(file, true)) {
                writer.write(text + "\n");
            }
        } catch (Throwable ignored) {
        }
    }
}
