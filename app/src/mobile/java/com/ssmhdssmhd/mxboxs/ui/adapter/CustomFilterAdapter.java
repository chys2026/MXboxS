package com.ssmhdssmhd.mxboxs.ui.adapter;

import android.view.LayoutInflater;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.ssmhdssmhd.mxboxs.R;
import com.ssmhdssmhd.mxboxs.databinding.AdapterCustomFilterBinding;
import com.ssmhdssmhd.mxboxs.setting.Setting;

import java.util.ArrayList;
import java.util.List;

public class CustomFilterAdapter extends RecyclerView.Adapter<CustomFilterAdapter.ViewHolder> {

    public interface Listener {
        void edit(int position, Setting.CustomFilterRule rule);
        void delete(int position);
    }

    private final List<Setting.CustomFilterRule> rules = new ArrayList<>();
    private final Listener listener;

    public CustomFilterAdapter(Listener listener) {
        this.listener = listener;
        rules.addAll(Setting.getCustomFilterRules());
    }

    public void add(Setting.CustomFilterRule rule) {
        int position = rules.size();
        rules.add(rule);
        Setting.putCustomFilterRules(rules);
        notifyItemInserted(position);
    }

    public void update(int position, Setting.CustomFilterRule rule) {
        rules.set(position, rule);
        Setting.putCustomFilterRules(rules);
        notifyItemChanged(position);
    }

    public void remove(int position) {
        rules.remove(position);
        Setting.putCustomFilterRules(rules);
        notifyItemRemoved(position);
    }

    @Override
    public int getItemCount() {
        return rules.size();
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new ViewHolder(AdapterCustomFilterBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        Setting.CustomFilterRule rule = rules.get(position);
        holder.binding.type.setText(rule.type == Setting.CustomFilterRule.DOMAIN ? R.string.custom_filter_domain : R.string.custom_filter_keyword);
        holder.binding.value.setText(rule.value);
        holder.binding.edit.setOnClickListener(v -> listener.edit(holder.getBindingAdapterPosition(), rule));
        holder.binding.delete.setOnClickListener(v -> listener.delete(holder.getBindingAdapterPosition()));
    }

    static class ViewHolder extends RecyclerView.ViewHolder {
        final AdapterCustomFilterBinding binding;

        ViewHolder(AdapterCustomFilterBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}
