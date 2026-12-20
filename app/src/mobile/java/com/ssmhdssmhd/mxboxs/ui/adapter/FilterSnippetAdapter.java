package com.ssmhdssmhd.mxboxs.ui.adapter;

import android.view.LayoutInflater;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.ssmhdssmhd.mxboxs.R;
import com.ssmhdssmhd.mxboxs.databinding.AdapterFilterSnippetBinding;
import com.ssmhdssmhd.mxboxs.setting.Setting;

import java.util.ArrayList;
import java.util.List;

public class FilterSnippetAdapter extends RecyclerView.Adapter<FilterSnippetAdapter.ViewHolder> {

    public interface Listener {
        void editSnippet(int position, Setting.FilterSnippet snippet);
        void deleteSnippet(int position);
        void toggleSnippet(int position, Setting.FilterSnippet snippet, boolean enabled);
    }

    private final List<Setting.FilterSnippet> snippets = new ArrayList<>();
    private final Listener listener;

    public FilterSnippetAdapter(Listener listener) {
        this.listener = listener;
        snippets.addAll(Setting.getFilterSnippets());
    }

    public void add(Setting.FilterSnippet snippet) {
        int position = snippets.size();
        snippets.add(snippet);
        Setting.putFilterSnippets(snippets);
        notifyItemInserted(position);
    }

    public void update(int position, Setting.FilterSnippet snippet) {
        snippets.set(position, snippet);
        Setting.putFilterSnippets(snippets);
        notifyItemChanged(position);
    }

    public void remove(int position) {
        snippets.remove(position);
        Setting.putFilterSnippets(snippets);
        notifyItemRemoved(position);
    }

    public void setEnabled(int position, boolean enabled) {
        Setting.FilterSnippet old = snippets.get(position);
        snippets.set(position, new Setting.FilterSnippet(old.name, old.pattern, old.scope, enabled));
        Setting.putFilterSnippets(snippets);
    }

    public void loadSamples() {
        for (Setting.FilterSnippet sample : Setting.sampleFilterSnippets()) {
            boolean exists = false;
            for (Setting.FilterSnippet existing : snippets) {
                if (existing.pattern.equals(sample.pattern)) { exists = true; break; }
            }
            if (!exists) snippets.add(sample);
        }
        Setting.putFilterSnippets(snippets);
        notifyDataSetChanged();
    }

    public int count() {
        return snippets.size();
    }

    @Override
    public int getItemCount() {
        return snippets.size();
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new ViewHolder(AdapterFilterSnippetBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        Setting.FilterSnippet snippet = snippets.get(position);
        holder.binding.name.setText(snippet.name.isEmpty() ? snippet.pattern : snippet.name);
        holder.binding.pattern.setText(snippet.pattern);
        holder.binding.scope.setText(scopeLabel(snippet.scope));
        holder.binding.toggle.setChecked(snippet.enabled);
        holder.binding.toggle.setOnClickListener(v -> {
            boolean enabled = holder.binding.toggle.isChecked();
            int pos = holder.getBindingAdapterPosition();
            if (pos != RecyclerView.NO_POSITION) {
                setEnabled(pos, enabled);
                listener.toggleSnippet(pos, snippets.get(pos), enabled);
            }
        });
        holder.binding.edit.setOnClickListener(v -> listener.editSnippet(holder.getBindingAdapterPosition(), snippet));
        holder.binding.delete.setOnClickListener(v -> listener.deleteSnippet(holder.getBindingAdapterPosition()));
    }

    private int scopeLabel(int scope) {
        if (scope == Setting.FilterSnippet.SCOPE_URI) return R.string.filter_scope_uri;
        if (scope == Setting.FilterSnippet.SCOPE_TAGS) return R.string.filter_scope_tags;
        return R.string.filter_scope_all;
    }

    static class ViewHolder extends RecyclerView.ViewHolder {
        final AdapterFilterSnippetBinding binding;

        ViewHolder(AdapterFilterSnippetBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}
