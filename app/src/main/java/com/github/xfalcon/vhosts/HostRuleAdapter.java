package com.github.xfalcon.vhosts;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.RecyclerView;

import com.github.xfalcon.vhosts.data.HostRule;
import com.google.android.material.materialswitch.MaterialSwitch;

import java.util.ArrayList;
import java.util.List;

public class HostRuleAdapter extends RecyclerView.Adapter<HostRuleAdapter.ViewHolder> {

    public interface Listener {
        void onRuleClick(HostRule rule);

        void onRuleEnabledChanged(HostRule rule, boolean enabled);
    }

    private final List<HostRule> items = new ArrayList<>();
    private final Listener listener;

    public HostRuleAdapter(Listener listener) {
        this.listener = listener;
    }

    public void submitList(List<HostRule> rules) {
        items.clear();
        if (rules != null) {
            items.addAll(rules);
        }
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_host_rule, parent, false);
        return new ViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        HostRule rule = items.get(position);
        holder.domain.setText(rule.getDomain());
        holder.ip.setText(rule.getIp());
        holder.wildcardBadge.setVisibility(rule.isWildcard() ? View.VISIBLE : View.GONE);

        float contentAlpha = rule.isEnabled() ? 1f : 0.55f;
        holder.ruleContent.setAlpha(contentAlpha);

        holder.enabledSwitch.setOnCheckedChangeListener(null);
        holder.enabledSwitch.setChecked(rule.isEnabled());
        holder.enabledSwitch.setContentDescription(holder.itemView.getContext().getString(
                R.string.cd_rule_switch, rule.getDomain()));
        holder.enabledSwitch.setOnCheckedChangeListener((buttonView, isChecked) ->
                listener.onRuleEnabledChanged(rule, isChecked));

        holder.itemView.setOnClickListener(v -> listener.onRuleClick(rule));
        holder.iconTint.setImageTintList(ContextCompat.getColorStateList(
                holder.itemView.getContext(),
                rule.isEnabled() ? R.color.primary : R.color.on_surface_variant
        ));
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static class ViewHolder extends RecyclerView.ViewHolder {
        final View ruleContent;
        final ImageView iconTint;
        final TextView domain;
        final TextView ip;
        final TextView wildcardBadge;
        final MaterialSwitch enabledSwitch;

        ViewHolder(@NonNull View itemView) {
            super(itemView);
            ruleContent = itemView.findViewById(R.id.rule_content);
            iconTint = itemView.findViewById(R.id.icon_rule);
            domain = itemView.findViewById(R.id.text_domain);
            ip = itemView.findViewById(R.id.text_ip);
            wildcardBadge = itemView.findViewById(R.id.text_wildcard_badge);
            enabledSwitch = itemView.findViewById(R.id.switch_enabled);
        }
    }
}
