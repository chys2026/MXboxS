package com.ssmhdssmhd.mxboxs.api.loader;

import android.text.TextUtils;

import com.ssmhdssmhd.mxboxs.api.config.LiveConfig;
import com.ssmhdssmhd.mxboxs.api.config.VodConfig;
import com.ssmhdssmhd.mxboxs.bean.Live;
import com.ssmhdssmhd.mxboxs.bean.Site;
import com.ssmhdssmhd.mxboxs.utils.Task;
import com.github.catvod.crawler.Spider;
import com.github.catvod.crawler.SpiderNull;
import com.github.catvod.utils.Util;

import org.json.JSONObject;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import dalvik.system.DexClassLoader;

public class BaseLoader {

    private final ExecutorService warm = Executors.newFixedThreadPool(2, r -> new Thread(r, "loader-warm"));

    private JarLoader jarLoader;
    private PyLoader pyLoader;
    private JsLoader jsLoader;

    public static BaseLoader get() {
        return Loader.INSTANCE;
    }

    private static boolean isJs(String api) {
        return api.contains(".js");
    }

    private static boolean isPy(String api) {
        return api.contains(".py");
    }

    private static boolean isCsp(String api) {
        return api.startsWith("csp_");
    }

    private JarLoader jar() {
        if (jarLoader != null) return jarLoader;
        synchronized (this) {
            if (jarLoader == null) jarLoader = new JarLoader();
            return jarLoader;
        }
    }

    private PyLoader py() {
        if (pyLoader != null) return pyLoader;
        synchronized (this) {
            if (pyLoader == null) pyLoader = new PyLoader();
            return pyLoader;
        }
    }

    private JsLoader js() {
        if (jsLoader != null) return jsLoader;
        synchronized (this) {
            if (jsLoader == null) jsLoader = new JsLoader();
            return jsLoader;
        }
    }

    public void clear() {
        JarLoader jar = jarLoader;
        PyLoader py = pyLoader;
        JsLoader js = jsLoader;
        Task.execute(() -> {
            if (jar != null) jar.clear();
            if (py != null) py.clear();
            if (js != null) js.clear();
        });
    }

    public Spider getSpider(String key, String api, String ext, String jar) {
        if (isPy(api)) return py().getSpider(key, api, ext);
        else if (isJs(api)) return js().getSpider(key, api, ext, jar);
        else if (isCsp(api)) return jar().getSpider(key, api, ext, jar);
        else return new SpiderNull();
    }

    public Spider getSpider(String key) {
        Site site = VodConfig.get().getSite(key);
        Live live = LiveConfig.get().getLive(key);
        if (!site.isEmpty()) return site.spider();
        if (!live.isEmpty()) return live.spider();
        return new SpiderNull();
    }

    public void setRecent(String key, String api, String jar) {
        if (isJs(api)) js().setRecent(key);
        else if (isPy(api)) py().setRecent(key);
        else if (isCsp(api)) jar().setRecent(Util.md5(jar));
    }

    public Object[] proxy(Map<String, String> params) throws Exception {
        if (params.containsKey("siteKey")) return getSpider(params.get("siteKey")).proxy(params);
        if ("js".equals(params.get("do"))) return js().proxy(params);
        if ("py".equals(params.get("do"))) return py().proxy(params);
        return jar().proxy(params);
    }

    public void parseJar(String jar, boolean recent) {
        if (TextUtils.isEmpty(jar)) return;
        String key = Util.md5(jar);
        jar().parseJar(key, jar);
        if (recent) jar().setRecent(key);
    }

    public DexClassLoader dex(String jar) {
        return jar().dex(jar);
    }

    public JSONObject jsonExt(String key, LinkedHashMap<String, String> jxs, String url) throws Throwable {
        return jar().jsonExt(key, jxs, url);
    }

    public JSONObject jsonExtMix(String flag, String key, String name, LinkedHashMap<String, HashMap<String, String>> jxs, String url) throws Throwable {
        return jar().jsonExtMix(flag, key, name, jxs, url);
    }

    /**
     * 配置加载完成后在独立线程池里预热：jar 提前下载并预编译 dex，Python / JS 运行时提前拉起。
     * 只准备运行时，不预先创建站点 spider，避免预热失败影响站点后续正常加载。
     */
    public void preload(List<Site> sites) {
        if (sites == null || sites.isEmpty()) return;
        warm.execute(() -> warm(sites));
    }

    private void warm(List<Site> sites) {
        Set<String> jars = new LinkedHashSet<>();
        boolean hasPy = false;
        boolean hasJs = false;
        for (Site site : sites) {
            String api = site.getApi();
            if (isCsp(api)) {
                if (!TextUtils.isEmpty(site.getJar())) jars.add(site.getJar());
            } else if (isPy(api)) {
                hasPy = true;
            } else if (isJs(api)) {
                hasJs = true;
            }
        }
        for (String jar : jars) warm.execute(() -> jar().parseJar(Util.md5(jar), jar));
        if (hasPy) warm.execute(this::py);
        if (hasJs) warm.execute(this::js);
    }

    private static class Loader {
        static volatile BaseLoader INSTANCE = new BaseLoader();
    }
}
