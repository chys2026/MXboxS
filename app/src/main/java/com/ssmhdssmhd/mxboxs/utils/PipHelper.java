package com.ssmhdssmhd.mxboxs.utils;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.PendingIntent;
import android.app.PictureInPictureParams;
import android.app.RemoteAction;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Rational;

import androidx.activity.ComponentActivity;
import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;
import androidx.core.content.ContextCompat;
import androidx.lifecycle.Lifecycle;

import java.util.ArrayList;
import java.util.List;

/**
 * 画中画(小窗)通用辅助器（移植自 MBox PipHelper，已去除 MBox 专属依赖）。
 */
public class PipHelper {

    public interface Callback {
        boolean isPlaying();
        void togglePlay();
        void pause();
        void playPrevious();
        void playNext();
        boolean isFullscreen();
        void enterFullscreen();
        void exitFullscreen();
        int[] getVideoSize();
        void onClose();
    }

    public static final String BROADCAST_ACTION = "com.ssmhdssmhd.mxboxs.PIP_ACTION";
    public static final int ACTION_PREV = 1;
    public static final int ACTION_PLAYPAUSE = 2;
    public static final int ACTION_NEXT = 3;
    public static final int ACTION_CLOSE = 4;

    private final ComponentActivity activity;
    private final Callback callback;
    private final Handler main = new Handler(Looper.getMainLooper());

    private boolean pipActive = false;
    private boolean pipPrevPlaying = false;
    private boolean pausePending = false;
    private boolean closeReturnFlag = false;
    private Rational pipRatio = new Rational(16, 9);
    private BroadcastReceiver remoteActionReceiver;

    public PipHelper(ComponentActivity activity, Callback callback) {
        this.activity = activity;
        this.callback = callback;
    }

    public boolean isActive() { return pipActive; }

    public static boolean isInPip(@Nullable Activity activity) {
        if (activity == null) return false;
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false;
        try { return activity.isInPictureInPictureMode(); }
        catch (Throwable th) { return false; }
    }

    @RequiresApi(api = Build.VERSION_CODES.O)
    public void enterPip() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        pausePending = false;
        closeReturnFlag = false;
        pipPrevPlaying = callback.isPlaying();
        pipActive = true;
        int[] size = callback.getVideoSize();
        int vWidth = size != null && size.length >= 2 ? size[0] : 0;
        int vHeight = size != null && size.length >= 2 ? size[1] : 0;
        Rational ratio;
        if (vWidth != 0 && vHeight != 0) {
            if (((double) vWidth) / vHeight > 2.39) vHeight = (int) (vWidth / 2.35);
            ratio = new Rational(vWidth, vHeight);
        } else ratio = new Rational(16, 9);
        pipRatio = ratio;
        PictureInPictureParams params = new PictureInPictureParams.Builder()
                .setAspectRatio(ratio).setActions(buildActions()).build();
        main.postDelayed(() -> { if (pipActive && !callback.isFullscreen()) callback.enterFullscreen(); }, 300);
        registerReceiver();
        activity.enterPictureInPictureMode(params);
        main.postDelayed(() -> {
            if (pipActive && pipPrevPlaying && !callback.isPlaying()) callback.togglePlay();
            refreshActions();
        }, 400);
    }

    @RequiresApi(api = Build.VERSION_CODES.O)
    public void onPictureInPictureModeChanged(boolean isInPictureInPictureMode) {
        if (isInPictureInPictureMode) registerReceiver();
        else { unregisterReceiver(); scheduleExitCheck(); }
    }

    public void onConfigurationChanged() {
        if (pipActive && !isInPip(activity)) scheduleExitCheck();
    }

    public void onActivityStarted() {
        if (pipActive) pipActive = false;
    }

    public void onActivityResumed() {
        if (pausePending) {
            pausePending = false;
            callback.pause();
            main.postDelayed(() -> callback.pause(), 250);
            main.postDelayed(() -> callback.pause(), 500);
        }
    }

    public boolean consumePipCloseAnimation() {
        boolean v = closeReturnFlag; closeReturnFlag = false; return v;
    }

    public void setReceiverEnabled(boolean enabled) {
        if (enabled) registerReceiver(); else unregisterReceiver();
    }

    private void scheduleExitCheck() {
        if (!pipActive) return;
        main.postDelayed(this::checkExit, 600);
    }

    private void checkExit() {
        if (!pipActive) return;
        boolean inForeground = activity.getLifecycle().getCurrentState() == Lifecycle.State.STARTED
                || activity.getLifecycle().getCurrentState() == Lifecycle.State.RESUMED;
        if (inForeground) { pipActive = false; return; }
        pipActive = false;
        pausePending = true;
        closeReturnFlag = true;
        if (callback.isPlaying()) callback.pause();
        if (callback.isFullscreen()) callback.exitFullscreen();
        bringToFront();
    }

    private void bringToFront() {
        try {
            ActivityManager am = (ActivityManager) activity.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                for (ActivityManager.AppTask task : am.getAppTasks()) {
                    ActivityManager.RecentTaskInfo info = task.getTaskInfo();
                    if (info != null && info.baseActivity != null
                            && activity.getClass().getName().equals(info.baseActivity.getClassName())) {
                        task.moveToFront(); return;
                    }
                }
            }
            Intent intent = new Intent(activity, activity.getClass());
            intent.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_NEW_TASK);
            activity.startActivity(intent);
        } catch (Throwable ignored) {}
    }

    @RequiresApi(api = Build.VERSION_CODES.O)
    private List<RemoteAction> buildActions() {
        boolean playing = callback.isPlaying();
        List<RemoteAction> actions = new ArrayList<>();
        actions.add(generateAction(android.R.drawable.ic_media_previous, ACTION_PREV, "上一集"));
        actions.add(generateAction(playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play,
                ACTION_PLAYPAUSE, playing ? "暂停" : "播放"));
        actions.add(generateAction(android.R.drawable.ic_media_next, ACTION_NEXT, "下一集"));
        return actions;
    }

    @RequiresApi(api = Build.VERSION_CODES.O)
    private RemoteAction generateAction(int iconResId, int actionCode, String title) {
        PendingIntent pi = PendingIntent.getBroadcast(activity, actionCode,
                new Intent(BROADCAST_ACTION).putExtra("action", actionCode).setPackage(activity.getPackageName()),
                PendingIntent.FLAG_IMMUTABLE);
        return new RemoteAction(Icon.createWithResource(activity, iconResId), title, title, pi);
    }

    private void refreshActions() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || !isInPip(activity)) return;
        try {
            activity.setPictureInPictureParams(new PictureInPictureParams.Builder()
                    .setAspectRatio(pipRatio).setActions(buildActions()).build());
        } catch (Throwable ignored) {}
    }

    private void registerReceiver() {
        if (remoteActionReceiver != null) return;
        remoteActionReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (intent == null || !BROADCAST_ACTION.equals(intent.getAction())) return;
                int code = intent.getIntExtra("action", 0);
                if (code == ACTION_PREV) { callback.playPrevious(); refreshActions(); }
                else if (code == ACTION_PLAYPAUSE) { callback.togglePlay(); refreshActions(); }
                else if (code == ACTION_NEXT) { callback.playNext(); refreshActions(); }
                else if (code == ACTION_CLOSE) { callback.onClose(); }
            }
        };
        ContextCompat.registerReceiver(activity, remoteActionReceiver,
                new IntentFilter(BROADCAST_ACTION), ContextCompat.RECEIVER_EXPORTED);
    }

    private void unregisterReceiver() {
        if (remoteActionReceiver != null) {
            activity.unregisterReceiver(remoteActionReceiver);
            remoteActionReceiver = null;
        }
    }
}
