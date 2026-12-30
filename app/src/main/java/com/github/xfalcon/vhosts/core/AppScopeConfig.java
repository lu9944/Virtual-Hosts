package com.github.xfalcon.vhosts.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Explicit VPN application scope. The previous hardcoded exclusion list is
 * exposed as an editable preset so upgrades do not silently change routing.
 */
public final class AppScopeConfig {
    public static final String LEGACY_PRESET_PACKAGES = String.join(",", Arrays.asList(
            "com.android.vending",
            "com.google.android.apps.docs",
            "com.google.android.apps.photos",
            "com.google.android.gm",
            "com.google.android.apps.translate"
    ));

    public enum Mode {
        ALL,
        SELECTED,
        EXCLUDED
    }

    public static final class AppEntry {
        public final String packageName;
        public final String label;

        public AppEntry(String packageName, String label) {
            this.packageName = packageName == null ? "" : packageName.trim();
            this.label = label == null ? "" : label;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof AppEntry
                    && packageName.equals(((AppEntry) o).packageName);
        }

        @Override
        public int hashCode() {
            return packageName.hashCode();
        }
    }

    public static final class Resolution {
        public final Mode mode;
        public final List<String> packages;
        public final boolean requiresReselection;
        public final boolean excludedListBecameEmpty;

        Resolution(Mode mode, List<String> packages, boolean requiresReselection,
                   boolean excludedListBecameEmpty) {
            this.mode = mode;
            this.packages = Collections.unmodifiableList(packages);
            this.requiresReselection = requiresReselection;
            this.excludedListBecameEmpty = excludedListBecameEmpty;
        }
    }

    private final Mode mode;
    private final List<AppEntry> entries;

    public AppScopeConfig(Mode mode, List<AppEntry> entries) {
        this.mode = mode == null ? Mode.ALL : mode;
        Map<String, AppEntry> unique = new LinkedHashMap<>();
        if (entries != null) {
            for (AppEntry entry : entries) {
                if (entry != null && isValidPackageName(entry.packageName)) {
                    if (!unique.containsKey(entry.packageName)) {
                        unique.put(entry.packageName, entry);
                    }
                }
            }
        }
        this.entries = Collections.unmodifiableList(new ArrayList<>(unique.values()));
    }

    public static AppScopeConfig legacyCompatibleDefault() {
        List<AppEntry> entries = new ArrayList<>();
        for (String packageName : LEGACY_PRESET_PACKAGES.split(",")) {
            entries.add(new AppEntry(packageName, packageName));
        }
        return new AppScopeConfig(Mode.EXCLUDED, entries);
    }

    public static AppScopeConfig allApps() {
        return new AppScopeConfig(Mode.ALL, Collections.<AppEntry>emptyList());
    }

    public Mode getMode() {
        return mode;
    }

    public List<AppEntry> getEntries() {
        return entries;
    }

    public List<String> packageNames() {
        List<String> names = new ArrayList<>();
        for (AppEntry entry : entries) {
            names.add(entry.packageName);
        }
        return names;
    }

    /**
     * Resolves which configured packages still exist on the device.
     * SELECTED with an empty effective list refuses to establish so it can
     * never accidentally become a global VPN.
     */
    public Resolution resolve(java.util.Set<String> installedPackages) {
        List<String> effective = new ArrayList<>();
        for (AppEntry entry : entries) {
            if (installedPackages == null || installedPackages.contains(entry.packageName)) {
                effective.add(entry.packageName);
            }
        }
        boolean reselect = mode == Mode.SELECTED && effective.isEmpty();
        boolean excludedBecameEmpty = mode == Mode.EXCLUDED
                && !entries.isEmpty() && effective.isEmpty();
        return new Resolution(mode, effective, reselect, excludedBecameEmpty);
    }

    public String describe() {
        switch (mode) {
            case SELECTED:
                return entries.isEmpty() ? "selected apps (none)"
                        : "only " + entries.size() + " selected app(s)";
            case EXCLUDED:
                return entries.isEmpty() ? "all apps (empty exclusion list)"
                        : "all apps except " + entries.size();
            default:
                return "all apps";
        }
    }

    public String toJson() {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("mode", mode.name());
        List<Object> list = new ArrayList<>();
        for (AppEntry entry : entries) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("package", entry.packageName);
            item.put("label", entry.label);
            list.add(item);
        }
        root.put("entries", list);
        return MiniJson.write(root);
    }

    public static AppScopeConfig fromJson(String json) {
        if (json == null || json.trim().isEmpty()) {
            return legacyCompatibleDefault();
        }
        try {
            Object parsed = MiniJson.parse(json);
            if (!(parsed instanceof Map)) {
                return legacyCompatibleDefault();
            }
            Map<?, ?> root = (Map<?, ?>) parsed;
            Mode parsedMode = Mode.ALL;
            Object modeObj = root.get("mode");
            if (modeObj instanceof String) {
                try {
                    parsedMode = Mode.valueOf((String) modeObj);
                } catch (IllegalArgumentException ignored) {
                    parsedMode = Mode.ALL;
                }
            }
            List<AppEntry> entries = new ArrayList<>();
            Object entriesObj = root.get("entries");
            if (entriesObj instanceof List) {
                for (Object item : (List<?>) entriesObj) {
                    if (item instanceof Map) {
                        Map<?, ?> map = (Map<?, ?>) item;
                        Object pkg = map.get("package");
                        Object label = map.get("label");
                        if (pkg instanceof String) {
                            entries.add(new AppEntry((String) pkg,
                                    label instanceof String ? (String) label : (String) pkg));
                        }
                    }
                }
            }
            return new AppScopeConfig(parsedMode, entries);
        } catch (MiniJson.JsonException e) {
            return legacyCompatibleDefault();
        }
    }

    public static boolean isValidPackageName(String name) {
        if (name == null || name.isEmpty() || name.length() > 255) {
            return false;
        }
        String[] parts = name.split("\\.", -1);
        if (parts.length < 2) {
            return false;
        }
        for (String part : parts) {
            if (part.isEmpty()) {
                return false;
            }
            char first = part.charAt(0);
            if (!((first >= 'a' && first <= 'z') || (first >= 'A' && first <= 'Z')
                    || first == '_')) {
                return false;
            }
            for (int i = 1; i < part.length(); i++) {
                char c = part.charAt(i);
                if (!((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                        || (c >= '0' && c <= '9') || c == '_')) {
                    return false;
                }
            }
        }
        return true;
    }
}
