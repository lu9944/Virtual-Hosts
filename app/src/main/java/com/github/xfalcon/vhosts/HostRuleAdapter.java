package com.github.xfalcon.vhosts;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.RecyclerView;

import com.github.xfalcon.vhosts.data.HostRule;
import com.github.xfalcon.vhosts.data.MissingPolicy;
import com.github.xfalcon.vhosts.data.RuleKind;
import com.google.android.material.materialswitch.MaterialSwitch;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class HostRuleAdapter extends RecyclerView.Adapter<HostRuleAdapter.ViewHolder> {

    public interface Listener {
        void onRuleClick(HostRule rule);

        void onRuleLongClick(HostRule rule);

        void onRuleEnabledChanged(HostRule rule, boolean enabled);
    }

    private List<HostRule> items = Collections.emptyList();
    private final Listener listener;
    private boolean selectionMode;
    private final Set<Long> selectedIds = new HashSet<>();

    public HostRuleAdapter(Listener listener) {
        this.listener = listener;
        setHasStableIds(true);
    }

    public void submitList(List<HostRule> newItems) {
        final List<HostRule> oldItems = items;
        final List<HostRule> copy = new ArrayList<>();
        if (newItems != null) {
            copy.addAll(newItems);
        }
        items = copy;
        DiffUtil.calculateDiff(new DiffUtil.Callback() {
            @Override
            public int getOldListSize() {
                return oldItems.size();
            }

            @Override
            public int getNewListSize() {
                return copy.size();
            }

            @Override
            public boolean areItemsTheSame(int oldItemPosition, int newItemPosition) {
                return oldItems.get(oldItemPosition).getId()
                        == copy.get(newItemPosition).getId();
            }

            @Override
            public boolean areContentsTheSame(int oldItemPosition, int newItemPosition) {
                HostRule oldRule = oldItems.get(oldItemPosition);
                HostRule newRule = copy.get(newItemPosition);
                return oldRule.equals(newRule)
                        && oldRule.getUpdatedAt() == newRule.getUpdatedAt();
            }
        }).dispatchUpdatesTo(this);
    }

    public void setSelectionMode(boolean enabled) {
        selectionMode = enabled;
        if (!enabled) {
            selectedIds.clear();
        }
        notifyDataSetChanged();
    }

    public boolean isSelectionMode() {
        return selectionMode;
    }

    public void setSelectedIds(Set<Long> ids) {
        selectedIds.clear();
        if (ids != null) {
            selectedIds.addAll(ids);
        }
        notifyDataSetChanged();
    }

    @Override
    public long getItemId(int position) {
        return items.get(position).getId();
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_host_rule, parent, false);
        return new ViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull final ViewHolder holder, int position) {
        final HostRule rule = items.get(position);
        holder.domain.setText(rule.getDisplayDomain());
        StringBuilder meta = new StringBuilder(rule.getAddressSummary());
        meta.append(" · ").append(holder.itemView.getContext().getString(
                R.string.rule_meta_ttl, rule.getTtlSec()));
        if (rule.getMissingPolicy() == MissingPolicy.LOCAL_ONLY) {
            meta.append(" · ").append(holder.itemView.getContext().getString(
                    R.string.rule_meta_local_only));
        }
        holder.ip.setText(meta.toString());
        if (rule.getKind() == RuleKind.EXACT) {
            holder.wildcardBadge.setVisibility(View.GONE);
        } else {
            holder.wildcardBadge.setVisibility(View.VISIBLE);
            holder.wildcardBadge.setText(rule.getKind() == RuleKind.SUBDOMAINS
                    ? R.string.badge_subdomains : R.string.badge_suffix);
        }
        boolean selected = selectedIds.contains(rule.getId());
        holder.ruleContent.setAlpha(rule.isEnabled() ? 1f : 0.55f);
        holder.itemView.setSelected(selected);
        if (selectionMode) {
            holder.enabledSwitch.setVisibility(View.GONE);
            holder.itemView.setAlpha(selected ? 1f : 0.85f);
            int primary = ContextCompat.getColor(holder.itemView.getContext(), R.color.primary);
            int outline = ContextCompat.getColor(holder.itemView.getContext(), R.color.outline);
            if (holder.itemView instanceof com.google.android.material.card.MaterialCardView) {
                ((com.google.android.material.card.MaterialCardView) holder.itemView)
                        .setStrokeColor(selected ? primary : outline);
                ((com.google.android.material.card.MaterialCardView) holder.itemView)
                        .setStrokeWidth(selected ? 2 : 1);
            }
            holder.iconTint.setImageTintList(
                    android.content.res.ColorStateList.valueOf(selected ? primary : outline));
        } else {
            holder.enabledSwitch.setVisibility(View.VISIBLE);
            if (holder.itemView instanceof com.google.android.material.card.MaterialCardView) {
                ((com.google.android.material.card.MaterialCardView) holder.itemView)
                        .setStrokeColor(ContextCompat.getColor(holder.itemView.getContext(),
                                selected ? R.color.primary : R.color.outline));
                ((com.google.android.material.card.MaterialCardView) holder.itemView)
                        .setStrokeWidth(1);
            }
            holder.enabledSwitch.setOnCheckedChangeListener(null);
            holder.enabledSwitch.setChecked(rule.isEnabled());
            holder.enabledSwitch.setContentDescription(holder.itemView.getContext().getString(
                    R.string.cd_rule_switch, rule.getDisplayDomain()));
            holder.enabledSwitch.setOnCheckedChangeListener((buttonView, isChecked) ->
                    listener.onRuleEnabledChanged(rule, isChecked));
            holder.iconTint.setImageTintList(ContextCompat.getColorStateList(
                    holder.itemView.getContext(),
                    rule.isEnabled() ? R.color.primary : R.color.on_surface_variant
            ));
        }
        holder.itemView.setOnClickListener(v -> listener.onRuleClick(rule));
        holder.itemView.setOnLongClickListener(v -> {
            listener.onRuleLongClick(rule);
            return true;
        });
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
