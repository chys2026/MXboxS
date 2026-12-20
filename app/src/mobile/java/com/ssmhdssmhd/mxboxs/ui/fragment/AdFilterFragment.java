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
import com.ssmhdssmhd.mxboxs.ui.adapter.FilterSnippetAdapter;
import com.ssmhdssmhd.mxboxs.ui.base.BaseFragment;
import com.ssmhdssmhd.mxboxs.utils.ResUtil;

public class AdFilterFragment extends BaseFragment
        implements CustomFilterAdapter.Listener, FilterSnippetAdapter.Listener {

    private FragmentAdFilterBinding binding;
    private CustomFilterAdapter ruleAdapter;
    private FilterSnippetAdapter snippetAdapter;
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
        ruleAdapter = new CustomFilterAdapter(this);
        binding.list.setLayoutManager(new LinearLayoutManager(requireContext()));
        binding.list.setAdapter(ruleAdapter);

        snippetAdapter = new FilterSnippetAdapter(this);
        binding.snippetList.setLayoutManager(new LinearLayoutManager(requireContext()));
        binding.snippetList.setAdapter(snippetAdapter);

        binding.enableText.setText(Setting.getSwitch(Setting.isAdblock()));
        levels = ResUtil.getStringArray(R.array.select_ad_filter_level);
        binding.levelText.setText(levels[Setting.getAdFilterLevel()]);
        updateCount();
    }

    @Override
    protected void initEvent() {
        binding.enable.setOnClickListener(this::setEnable);
        binding.level.setOnClickListener(this::onLevel);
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
        if (item.getItemId() == R.id.addSnippet) {
            showSnippetDialog(-1, null);
            return true;
        }
        if (item.getItemId() == R.id.sample) {
            snippetAdapter.loadSamples();
            updateCount();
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

    private void showSnippetDialog(int position, Setting.FilterSnippet current) {
        EditText nameInput = new EditText(requireContext());
        nameInput.setSingleLine(true);
        nameInput.setHint(R.string.filter_snippet_name_hint);
        nameInput.setText(current == null ? "" : current.name);

        EditText patternInput = new EditText(requireContext());
        patternInput.setSingleLine(true);
        patternInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        patternInput.setHint(R.string.filter_snippet_pattern_hint);
        patternInput.setText(current == null ? "" : current.pattern);

        LinearLayout content = new LinearLayout(requireContext());
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(40, 24, 40, 8);
        content.addView(nameInput);
        content.addView(patternInput);

        String[] scopes = {
                getString(R.string.filter_scope_uri),
                getString(R.string.filter_scope_tags),
                getString(R.string.filter_scope_all)
        };
        int selected = current == null ? Setting.FilterSnippet.SCOPE_ALL : current.scope;

        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(current == null ? R.string.filter_snippet_add : R.string.custom_filter_edit)
                .setView(content)
                .setSingleChoiceItems(scopes, selected, (dialog, which) -> patternInput.setTag(which))
                .setPositiveButton(R.string.dialog_positive, (dialog, which) -> {
                    String pattern = patternInput.getText().toString().trim();
                    if (pattern.isEmpty()) return;
                    Object selectedScope = patternInput.getTag();
                    int scope = selectedScope instanceof Integer ? (Integer) selectedScope : selected;
                    String name = nameInput.getText().toString().trim();
                    boolean enabled = current == null || current.enabled;
                    Setting.FilterSnippet snippet = new Setting.FilterSnippet(name, pattern, scope, enabled);
                    if (position < 0) snippetAdapter.add(snippet);
                    else snippetAdapter.update(position, snippet);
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
                    if (position < 0) ruleAdapter.add(rule);
                    else ruleAdapter.update(position, rule);
                    updateCount();
                })
                .setNegativeButton(R.string.dialog_negative, null)
                .show();
    }

    private void updateCount() {
        int count = ruleAdapter == null ? 0 : ruleAdapter.getItemCount();
        count += snippetAdapter == null ? 0 : snippetAdapter.count();
        binding.count.setText(getString(R.string.custom_filter_count, count));
    }

    // ---- 规则回调 ----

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
                    ruleAdapter.remove(position);
                    updateCount();
                }).show();
    }

    // ---- 片段回调 ----

    @Override
    public void editSnippet(int position, Setting.FilterSnippet snippet) {
        showSnippetDialog(position, snippet);
    }

    @Override
    public void deleteSnippet(int position) {
        new MaterialAlertDialogBuilder(requireContext())
                .setMessage(R.string.filter_snippet_delete_confirm)
                .setNegativeButton(R.string.dialog_negative, null)
                .setPositiveButton(R.string.custom_filter_delete, (dialog, which) -> {
                    snippetAdapter.remove(position);
                    updateCount();
                }).show();
    }

    @Override
    public void toggleSnippet(int position, Setting.FilterSnippet snippet, boolean enabled) {
        updateCount();
    }
}
