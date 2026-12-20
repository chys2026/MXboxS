package com.ssmhdssmhd.mxboxs.ui.fragment;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.text.InputType;
import android.view.LayoutInflater;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.viewbinding.ViewBinding;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.ssmhdssmhd.mxboxs.R;
import com.ssmhdssmhd.mxboxs.databinding.FragmentAdFilterBinding;
import com.ssmhdssmhd.mxboxs.setting.Setting;
import com.ssmhdssmhd.mxboxs.ui.adapter.CustomFilterAdapter;
import com.ssmhdssmhd.mxboxs.ui.base.BaseFragment;
import com.ssmhdssmhd.mxboxs.utils.ResUtil;

public class AdFilterFragment extends BaseFragment implements CustomFilterAdapter.Listener {

    private FragmentAdFilterBinding binding;
    private CustomFilterAdapter adapter;
    private String[] levels;

    public static AdFilterFragment newInstance() {
        return new AdFilterFragment();
    }

    @Override
    protected ViewBinding getBinding(@NonNull LayoutInflater inflater, @Nullable ViewGroup container) {
        return binding = FragmentAdFilterBinding.inflate(inflater, container, false);
    }

    @Override
    protected void initMenu() {
        binding.toolbar.setNavigationIcon(R.drawable.ic_back);
        binding.toolbar.setNavigationOnClickListener(v -> ((com.ssmhdssmhd.mxboxs.ui.activity.HomeActivity) requireActivity()).change(2));
        binding.toolbar.inflateMenu(R.menu.menu_custom_filter);
        binding.toolbar.setOnMenuItemClickListener(this::onMenuItemClick);
    }

    @Override
    protected void initView() {
        adapter = new CustomFilterAdapter(this);
        binding.list.setLayoutManager(new LinearLayoutManager(requireContext()));
        binding.list.setAdapter(adapter);
        binding.enableText.setText(Setting.getSwitch(Setting.isAdblock()));
        levels = ResUtil.getStringArray(R.array.select_ad_filter_level);
        binding.levelText.setText(levels[Setting.getAdFilterLevel()]);
        updateCount();
    }

    @Override
    protected void initEvent() {
        binding.enable.setOnClickListener(this::setEnable);
        binding.level.setOnClickListener(this::onLevel);
        binding.legacy.setOnClickListener(v -> showLegacyRegexDialog());
    }

    private void setEnable(View view) {
        Setting.putAdblock(!Setting.isAdblock());
        binding.enableText.setText(Setting.getSwitch(Setting.isAdblock()));
    }

    private void onLevel(View view) {
        if (levels == null) levels = ResUtil.getStringArray(R.array.select_ad_filter_level);
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.ad_filter_level)
                .setNegativeButton(R.string.dialog_negative, null)
                .setSingleChoiceItems(levels, Setting.getAdFilterLevel(), (dialog, which) -> {
                    Setting.putAdFilterLevel(which);
                    binding.levelText.setText(levels[which]);
                    dialog.dismiss();
                })
                .show();
    }

    private boolean onMenuItemClick(MenuItem item) {
        if (item.getItemId() == R.id.legacy) {
            showLegacyRegexDialog();
            return true;
        }
        if (item.getItemId() == R.id.add) {
            showRuleDialog(-1, null);
            return true;
        }
        if (item.getItemId() == R.id.copy) {
            StringBuilder text = new StringBuilder();
            for (Setting.CustomFilterRule rule : Setting.getCustomFilterRules()) {
                text.append(getString(rule.type == Setting.CustomFilterRule.DOMAIN ? R.string.custom_filter_domain : R.string.custom_filter_keyword)).append('\t').append(rule.value).append('\n');
            }
            ClipboardManager clipboard = (ClipboardManager) requireContext().getSystemService(Context.CLIPBOARD_SERVICE);
            clipboard.setPrimaryClip(ClipData.newPlainText("custom_filter_rules", text.toString()));
            return true;
        }
        return false;
    }

    private void showLegacyRegexDialog() {
        EditText input = new EditText(requireContext());
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setMinLines(4);
        input.setMaxLines(12);
        input.setText(Setting.getCustomFilterSnippets());
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.player_custom_filter_snippets)
                .setMessage(R.string.player_custom_filter_snippets_hint)
                .setView(input)
                .setPositiveButton(R.string.dialog_positive, (dialog, which) -> {
                    Setting.putCustomFilterSnippets(input.getText().toString());
                    updateCount();
                })
                .setNegativeButton(R.string.dialog_negative, null)
                .show();
    }

    private void showRuleDialog(int position, Setting.CustomFilterRule current) {
        EditText input = new EditText(requireContext());
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setHint(R.string.custom_filter_value_hint);
        input.setText(current == null ? "" : current.value);
        input.setPadding(40, 24, 40, 8);
        LinearLayout content = new LinearLayout(requireContext());
        content.setOrientation(LinearLayout.VERTICAL);
        content.addView(input);
        String[] types = {getString(R.string.custom_filter_domain), getString(R.string.custom_filter_keyword)};
        int selected = current == null ? Setting.CustomFilterRule.KEYWORD : current.type;
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(current == null ? R.string.custom_filter_add : R.string.custom_filter_edit)
                .setView(content)
                .setSingleChoiceItems(types, selected, (dialog, which) -> input.setTag(which))
                .setPositiveButton(R.string.dialog_positive, (dialog, which) -> {
                    String value = input.getText().toString().trim();
                    if (value.isEmpty()) return;
                    Object selectedType = input.getTag();
                    int type = selectedType instanceof Integer ? (Integer) selectedType : selected;
                    Setting.CustomFilterRule rule = new Setting.CustomFilterRule(type, value);
                    if (position < 0) adapter.add(rule);
                    else adapter.update(position, rule);
                    updateCount();
                })
                .setNegativeButton(R.string.dialog_negative, null)
                .show();
    }

    private void updateCount() {
        int count = adapter == null ? 0 : adapter.getItemCount();
        String snippets = Setting.getCustomFilterSnippets();
        if (snippets != null && !snippets.trim().isEmpty()) {
            for (String line : snippets.split("\\n")) {
                String value = line.trim();
                if (!value.isEmpty() && !value.startsWith("#")) count++;
            }
        }
        binding.count.setText(getString(R.string.custom_filter_count, count));
    }

    @Override
    public void edit(int position, Setting.CustomFilterRule rule) {
        showRuleDialog(position, rule);
    }

    @Override
    public void delete(int position) {
        new MaterialAlertDialogBuilder(requireContext())
                .setMessage(R.string.custom_filter_delete_confirm)
                .setNegativeButton(R.string.dialog_negative, null)
                .setPositiveButton(R.string.custom_filter_delete, (dialog, which) -> {
                    adapter.remove(position);
                    updateCount();
                }).show();
    }
}
