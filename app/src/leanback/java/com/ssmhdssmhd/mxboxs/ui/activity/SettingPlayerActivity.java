package com.ssmhdssmhd.mxboxs.ui.activity;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;

import androidx.viewbinding.ViewBinding;

import com.ssmhdssmhd.mxboxs.R;
import com.ssmhdssmhd.mxboxs.databinding.ActivitySettingPlayerBinding;
import com.ssmhdssmhd.mxboxs.impl.SpeedListener;
import com.ssmhdssmhd.mxboxs.impl.UaListener;
import com.ssmhdssmhd.mxboxs.setting.PlayerSetting;
import com.ssmhdssmhd.mxboxs.setting.Setting;
import com.ssmhdssmhd.mxboxs.ui.base.BaseActivity;
import com.ssmhdssmhd.mxboxs.ui.dialog.MpvConfDialog;
import com.ssmhdssmhd.mxboxs.ui.dialog.SpeedDialog;
import com.ssmhdssmhd.mxboxs.ui.dialog.UaDialog;
import com.ssmhdssmhd.mxboxs.utils.ResUtil;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.text.DecimalFormat;

public class SettingPlayerActivity extends BaseActivity implements UaListener, SpeedListener {

    private ActivitySettingPlayerBinding mBinding;
    private DecimalFormat format;
    private String[] caption;
    private String[] render;
    private String[] scale;
    private String[] engine;

    public static void start(Activity activity) {
        activity.startActivity(new Intent(activity, SettingPlayerActivity.class));
    }

    @Override
    protected ViewBinding getBinding() {
        return mBinding = ActivitySettingPlayerBinding.inflate(getLayoutInflater());
    }

    @Override
    protected void initView(Bundle savedInstanceState) {
        setVisible();
        setPlaybackModeText();
        mBinding.engine.requestFocus();
        format = new DecimalFormat("0.#");
        mBinding.speedText.setText(format.format(PlayerSetting.getSpeed()));
        mBinding.adblockText.setText(Setting.getSwitch(Setting.isAdblock()));
        updateCustomFilterSnippetsText();
        mBinding.mpvVulkanText.setText(Setting.getSwitch(PlayerSetting.isMpvVulkan()));
        mBinding.mpvGpuNextText.setText(Setting.getSwitch(PlayerSetting.isMpvGpuNext()));
        mBinding.tunnelText.setText(Setting.getSwitch(PlayerSetting.isTunnel()));
        mBinding.audioPassThroughText.setText(Setting.getSwitch(PlayerSetting.isAudioPassThrough()));
        mBinding.audioPreferText.setText(Setting.getSwitch(PlayerSetting.isAudioPrefer()));
        mBinding.videoPreferText.setText(Setting.getSwitch(PlayerSetting.isVideoPrefer()));
        mBinding.preferAacText.setText(Setting.getSwitch(PlayerSetting.isPreferAAC()));
        mBinding.dv7FallbackText.setText(Setting.getSwitch(PlayerSetting.isDv7HevcFallback()));
        mBinding.backgroundText.setText(Setting.getSwitch(PlayerSetting.isBackgroundOn()));
        mBinding.scaleText.setText((scale = ResUtil.getStringArray(R.array.select_scale))[PlayerSetting.getScale()]);
        mBinding.captionText.setText((caption = ResUtil.getStringArray(R.array.select_caption))[PlayerSetting.isCaption() ? 1 : 0]);
    }

    @Override
    protected void initEvent() {
        mBinding.engine.setOnClickListener(this::setEngine);
        mBinding.liveEngine.setOnClickListener(this::setLiveEngine);
        mBinding.mpvConf.setOnClickListener(this::onMpvConf);
        mBinding.mpvGpuNext.setOnClickListener(this::setMpvGpuNext);
        mBinding.mpvVulkan.setOnClickListener(this::setMpvVulkan);
        mBinding.render.setOnClickListener(this::setRender);
        mBinding.scale.setOnClickListener(this::setScale);
        mBinding.caption.setOnClickListener(this::setCaption);
        mBinding.caption.setOnLongClickListener(this::onCaption);
        mBinding.speed.setOnClickListener(this::onSpeed);
        mBinding.background.setOnClickListener(this::onBackground);
        mBinding.adblock.setOnClickListener(this::setAdblock);
        mBinding.customFilterSnippets.setOnClickListener(this::onCustomFilterSnippets);
        mBinding.tunnel.setOnClickListener(this::setTunnel);
        mBinding.audioPassThrough.setOnClickListener(this::setAudioPassThrough);
        mBinding.audioPrefer.setOnClickListener(this::setAudioPrefer);
        mBinding.videoPrefer.setOnClickListener(this::setVideoPrefer);
        mBinding.preferAac.setOnClickListener(this::setPreferAac);
        mBinding.dv7Fallback.setOnClickListener(this::setDv7Fallback);
        mBinding.preload.setOnClickListener(this::onPreloadSetting);
        mBinding.decode.setOnClickListener(this::onDecodeSetting);
        mBinding.ua.setOnClickListener(this::onUa);
    }

    private void setVisible() {
        boolean exo = !PlayerSetting.isMpv() && !PlayerSetting.isSystem();
        boolean mpv = PlayerSetting.isMpv();
        if (PlayerSetting.isBackgroundPiP()) PlayerSetting.putBackground(1);
        mBinding.mpvConf.setVisibility(mpv ? View.VISIBLE : View.GONE);
        mBinding.mpvVulkan.setVisibility(mpv ? View.VISIBLE : View.GONE);
        mBinding.mpvGpuNext.setVisibility(mpv ? View.VISIBLE : View.GONE);
        mBinding.decode.setVisibility(exo ? View.VISIBLE : View.GONE);
        mBinding.adblock.setVisibility(exo ? View.VISIBLE : View.GONE);
        mBinding.customFilterSnippets.setVisibility(exo ? View.VISIBLE : View.GONE);
        mBinding.tunnel.setVisibility(exo ? View.VISIBLE : View.GONE);
        mBinding.audioPassThrough.setVisibility(exo || mpv ? View.VISIBLE : View.GONE);
        mBinding.audioPrefer.setVisibility(exo ? View.VISIBLE : View.GONE);
        mBinding.videoPrefer.setVisibility(exo ? View.VISIBLE : View.GONE);
        mBinding.preferAac.setVisibility(exo ? View.VISIBLE : View.GONE);
        mBinding.dv7Fallback.setVisibility(exo ? View.VISIBLE : View.GONE);
        mBinding.caption.setVisibility(PlayerSetting.hasCaption() ? View.VISIBLE : View.GONE);
    }

    private void setEngine(View view) {
        if (engine == null) engine = ResUtil.getStringArray(R.array.select_engine);
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.player_engine)
                .setNegativeButton(R.string.dialog_negative, null)
                .setSingleChoiceItems(engine, PlayerSetting.getEngine(), (dialog, which) -> {
                    PlayerSetting.putEngine(which);
                    setPlaybackModeText();
                    setVisible();
                    dialog.dismiss();
                })
                .show();
    }

    private void setLiveEngine(View view) {
        if (engine == null) engine = ResUtil.getStringArray(R.array.select_engine);
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.player_engine_live)
                .setNegativeButton(R.string.dialog_negative, null)
                .setSingleChoiceItems(engine, PlayerSetting.getLiveEngine(), (dialog, which) -> {
                    PlayerSetting.putLiveEngine(which);
                    setPlaybackModeText();
                    dialog.dismiss();
                })
                .show();
    }

    private void onMpvConf(View view) {
        MpvConfDialog.show(this);
    }

    private void setMpvGpuNext(View view) {
        PlayerSetting.putMpvGpuNext(!PlayerSetting.isMpvGpuNext());
        mBinding.mpvGpuNextText.setText(Setting.getSwitch(PlayerSetting.isMpvGpuNext()));
    }

    private void setMpvVulkan(View view) {
        PlayerSetting.putMpvVulkan(!PlayerSetting.isMpvVulkan());
        mBinding.mpvVulkanText.setText(Setting.getSwitch(PlayerSetting.isMpvVulkan()));
    }

    private void setRender(View view) {
        int index = (PlayerSetting.getRender() + 1) % render.length;
        PlayerSetting.putRender(index);
        setPlaybackModeText();
    }

    private void setPlaybackModeText() {
        engine = ResUtil.getStringArray(R.array.select_engine);
        render = ResUtil.getStringArray(R.array.select_render);
        mBinding.engineText.setText(engine[PlayerSetting.getEngine()]);
        mBinding.liveEngineText.setText(engine[PlayerSetting.getLiveEngine()]);
        mBinding.renderText.setText(render[PlayerSetting.getRender()]);
    }

    private void setScale(View view) {
        int index = (PlayerSetting.getScale() + 1) % scale.length;
        mBinding.scaleText.setText(scale[index]);
        PlayerSetting.putScale(index);
    }

    private void setCaption(View view) {
        PlayerSetting.putCaption(!PlayerSetting.isCaption());
        mBinding.captionText.setText(caption[PlayerSetting.isCaption() ? 1 : 0]);
    }

    private boolean onCaption(View view) {
        if (PlayerSetting.isCaption()) startActivity(new Intent(Settings.ACTION_CAPTIONING_SETTINGS));
        return PlayerSetting.isCaption();
    }

    private void onSpeed(View view) {
        SpeedDialog.show(this);
    }

    @Override
    public void setSpeed(float speed) {
        mBinding.speedText.setText(format.format(speed));
        PlayerSetting.putSpeed(speed);
    }

    private void onBackground(View view) {
        PlayerSetting.putBackground(PlayerSetting.isBackgroundOn() ? 0 : 1);
        mBinding.backgroundText.setText(Setting.getSwitch(PlayerSetting.isBackgroundOn()));
    }

    private void setAdblock(View view) {
        Setting.putAdblock(!Setting.isAdblock());
        mBinding.adblockText.setText(Setting.getSwitch(Setting.isAdblock()));
    }

    private void onCustomFilterSnippets(View view) {
        String[] actions = {getString(R.string.custom_filter_add), getString(R.string.custom_filter_edit), getString(R.string.custom_filter_delete), getString(R.string.player_custom_filter_snippets)};
        new MaterialAlertDialogBuilder(this).setTitle(R.string.custom_filter_title).setItems(actions, (dialog, which) -> {
            if (which == 0) showCustomRuleDialog(-1, null);
            else if (which == 1 || which == 2) chooseCustomRule(which == 1);
            else showLegacyCustomFilterSnippets();
        }).show();
    }

    private void chooseCustomRule(boolean edit) {
        java.util.List<Setting.CustomFilterRule> rules = Setting.getCustomFilterRules();
        if (rules.isEmpty()) return;
        String[] values = new String[rules.size()];
        for (int i = 0; i < rules.size(); i++) {
            Setting.CustomFilterRule rule = rules.get(i);
            values[i] = (rule.type == Setting.CustomFilterRule.DOMAIN ? getString(R.string.custom_filter_domain) : getString(R.string.custom_filter_keyword)) + ": " + rule.value;
        }
        new MaterialAlertDialogBuilder(this).setItems(values, (d, position) -> {
            if (edit) showCustomRuleDialog(position, rules.get(position));
            else new MaterialAlertDialogBuilder(this).setMessage(R.string.custom_filter_delete_confirm).setNegativeButton(R.string.dialog_negative, null).setPositiveButton(R.string.custom_filter_delete, (confirm, button) -> {
                rules.remove(position);
                Setting.putCustomFilterRules(rules);
                updateCustomFilterSnippetsText();
            }).show();
        }).show();
    }

    private void showCustomRuleDialog(int position, Setting.CustomFilterRule current) {
        android.widget.EditText input = new android.widget.EditText(this);
        input.setSingleLine(true);
        input.setHint(R.string.custom_filter_value_hint);
        input.setText(current == null ? "" : current.value);
        input.setPadding(32, 16, 32, 0);
        String[] types = {getString(R.string.custom_filter_domain), getString(R.string.custom_filter_keyword)};
        int selected = current == null ? Setting.CustomFilterRule.KEYWORD : current.type;
        new MaterialAlertDialogBuilder(this).setTitle(current == null ? R.string.custom_filter_add : R.string.custom_filter_edit)
                .setSingleChoiceItems(types, selected, (d, which) -> input.setTag(which)).setView(input)
                .setPositiveButton(R.string.dialog_positive, (d, w) -> {
                    String value = input.getText().toString().trim();
                    if (value.isEmpty()) return;
                    Object tag = input.getTag();
                    int type = tag instanceof Integer ? (Integer) tag : selected;
                    java.util.List<Setting.CustomFilterRule> rules = Setting.getCustomFilterRules();
                    Setting.CustomFilterRule rule = new Setting.CustomFilterRule(type, value);
                    if (position < 0) rules.add(rule); else rules.set(position, rule);
                    Setting.putCustomFilterRules(rules);
                    updateCustomFilterSnippetsText();
                }).setNegativeButton(R.string.dialog_negative, null).show();
    }

    private void showLegacyCustomFilterSnippets() {
        String current = Setting.getCustomFilterSnippets();
        android.widget.EditText et = new android.widget.EditText(this);
        et.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        et.setMinLines(4);
        et.setMaxLines(12);
        et.setText(current);
        et.setSelection(current == null ? 0 : current.length());
        et.setPadding(32, 16, 32, 0);
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.player_custom_filter_snippets)
                .setMessage(R.string.player_custom_filter_snippets_hint)
                .setView(et)
                .setPositiveButton(R.string.dialog_positive, (d, w) -> {
                    Setting.putCustomFilterSnippets(et.getText().toString());
                    updateCustomFilterSnippetsText();
                })
                .setNegativeButton(R.string.dialog_negative, null)
                .show();
    }

    private void updateCustomFilterSnippetsText() {
        String snippets = Setting.getCustomFilterSnippets();
        int count = 0;
        if (snippets != null && !snippets.trim().isEmpty()) {
            for (String line : snippets.split("\n")) {
                String t = line.trim();
                if (!t.isEmpty() && !t.startsWith("#")) count++;
            }
        }
        count += Setting.getCustomFilterRules().size();
        mBinding.customFilterSnippetsText.setText(count > 0 ? getString(R.string.custom_filter_configured, count) : "—");
    }

    private void setTunnel(View view) {
        PlayerSetting.putTunnel(!PlayerSetting.isTunnel());
        mBinding.tunnelText.setText(Setting.getSwitch(PlayerSetting.isTunnel()));
        setVisible();
    }

    private void setAudioPassThrough(View view) {
        PlayerSetting.putAudioPassThrough(!PlayerSetting.isAudioPassThrough());
        mBinding.audioPassThroughText.setText(Setting.getSwitch(PlayerSetting.isAudioPassThrough()));
    }

    private void setAudioPrefer(View view) {
        PlayerSetting.putAudioPrefer(!PlayerSetting.isAudioPrefer());
        mBinding.audioPreferText.setText(Setting.getSwitch(PlayerSetting.isAudioPrefer()));
    }

    private void setVideoPrefer(View view) {
        PlayerSetting.putVideoPrefer(!PlayerSetting.isVideoPrefer());
        mBinding.videoPreferText.setText(Setting.getSwitch(PlayerSetting.isVideoPrefer()));
    }

    private void setPreferAac(View view) {
        PlayerSetting.putPreferAAC(!PlayerSetting.isPreferAAC());
        mBinding.preferAacText.setText(Setting.getSwitch(PlayerSetting.isPreferAAC()));
    }

    private void setDv7Fallback(View view) {
        PlayerSetting.putDv7HevcFallback(!PlayerSetting.isDv7HevcFallback());
        mBinding.dv7FallbackText.setText(Setting.getSwitch(PlayerSetting.isDv7HevcFallback()));
    }

    private void onPreloadSetting(View view) {
        SettingPreloadActivity.start(this);
    }

    private void onDecodeSetting(View view) {
        SettingDecodeActivity.start(this);
    }

    private void onUa(View view) {
        UaDialog.show(this);
    }

    @Override
    public void setUa(String ua) {
        Setting.putUa(ua);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (mBinding != null) setPlaybackModeText();
    }
}
