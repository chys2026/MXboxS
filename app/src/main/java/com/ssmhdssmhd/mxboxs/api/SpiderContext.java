package com.ssmhdssmhd.mxboxs.api;

import android.content.Context;
import android.content.ContextWrapper;

import com.ssmhdssmhd.mxboxs.App;

/**
 * 传给 Spider 的上下文。部分 jar 型订阅在 init 时按 context.getPackageName()
 * 判断宿主是否为原版「影视」「OK影视」，不是就提示不兼容并关闭网盘与直播。
 * 这里只改包名相关取值，其余能力仍走真实 Application。
 */
public final class SpiderContext extends ContextWrapper {

    public static final String PACKAGE = "com.fongmi.android.tv";

    private static SpiderContext instance;

    private SpiderContext(Context base) {
        super(base);
    }

    public static Context get() {
        if (instance == null) instance = new SpiderContext(App.get());
        return instance;
    }

    @Override
    public String getPackageName() {
        return PACKAGE;
    }

    @Override
    public String getOpPackageName() {
        return PACKAGE;
    }

    @Override
    public Context getApplicationContext() {
        return this;
    }
}
