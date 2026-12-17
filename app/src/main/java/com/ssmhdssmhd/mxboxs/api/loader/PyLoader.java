package com.ssmhdssmhd.mxboxs.api.loader;

import com.ssmhdssmhd.mxboxs.App;
import com.fongmi.chaquo.Loader;
import com.github.catvod.crawler.Spider;
import com.github.catvod.crawler.SpiderNull;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public class PyLoader {

    private final ConcurrentHashMap<String, Spider> spiders;
    private final Loader loader;
    private volatile String recent;

    public PyLoader() {
        spiders = new ConcurrentHashMap<>();
        loader = new Loader();
    }

    public void clear() {
        spiders.values().forEach(Spider::destroy);
        spiders.clear();
        recent = null;
    }

    public void setRecent(String recent) {
        this.recent = recent;
    }

    public Spider getSpider(String key, String api, String ext) {
        Spider cached = spiders.get(key);
        if (cached != null) return cached;
        Spider created = spiders.computeIfAbsent(key, k -> create(key, api, ext));
        return created == null ? new SpiderNull() : created;
    }

    private Spider create(String key, String api, String ext) {
        try {
            Spider spider = loader.spider(api);
            spider.siteKey = key;
            spider.init(com.ssmhdssmhd.mxboxs.api.SpiderContext.get(), ext);
            return spider;
        } catch (Throwable e) {
            e.printStackTrace();
            return null;
        }
    }

    public Object[] proxy(Map<String, String> params) throws Exception {
        if (recent == null) return null;
        Spider spider = spiders.get(recent);
        return spider != null ? spider.proxy(params) : null;
    }
}
