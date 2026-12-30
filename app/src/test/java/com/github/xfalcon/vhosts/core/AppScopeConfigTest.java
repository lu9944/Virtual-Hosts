package com.github.xfalcon.vhosts.core;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class AppScopeConfigTest {
    @Test
    public void legacyDefaultIsVisibleEditableExclusionPreset() {
        AppScopeConfig config = AppScopeConfig.legacyCompatibleDefault();
        assertEquals(AppScopeConfig.Mode.EXCLUDED, config.getMode());
        assertEquals(5, config.getEntries().size());
        assertTrue(config.packageNames().contains("com.android.vending"));
        assertTrue(config.describe().contains("5"));
    }

    @Test
    public void jsonRoundTripKeepsPackagesAndLabels() {
        AppScopeConfig config = new AppScopeConfig(AppScopeConfig.Mode.SELECTED,
                Arrays.asList(new AppScopeConfig.AppEntry("com.example.a", "Example A")));
        AppScopeConfig decoded = AppScopeConfig.fromJson(config.toJson());
        assertEquals(AppScopeConfig.Mode.SELECTED, decoded.getMode());
        assertEquals(1, decoded.getEntries().size());
        assertEquals("Example A", decoded.getEntries().get(0).label);
        AppScopeConfig fallback = AppScopeConfig.fromJson("not-json");
        assertEquals(AppScopeConfig.Mode.EXCLUDED, fallback.getMode());
    }

    @Test
    public void selectedModeWithNoInstalledAppsRefusesToExpandToGlobal() {
        AppScopeConfig config = new AppScopeConfig(AppScopeConfig.Mode.SELECTED,
                Collections.singletonList(new AppScopeConfig.AppEntry("com.example.gone", "Gone")));
        AppScopeConfig.Resolution resolution = config.resolve(new HashSet<String>());
        assertTrue(resolution.requiresReselection);
        assertTrue(resolution.packages.isEmpty());
        assertEquals(0, resolution.packages.size());
    }

    @Test
    public void excludedListBecameEmptyIsFlagged() {
        AppScopeConfig config = new AppScopeConfig(AppScopeConfig.Mode.EXCLUDED,
                Collections.singletonList(new AppScopeConfig.AppEntry("com.example.gone", "Gone")));
        AppScopeConfig.Resolution resolution = config.resolve(Collections.<String>emptySet());
        assertTrue(resolution.excludedListBecameEmpty);
        assertFalse(resolution.requiresReselection);
        AppScopeConfig all = AppScopeConfig.allApps();
        assertFalse(all.resolve(Collections.<String>emptySet()).excludedListBecameEmpty);
    }

    @Test
    public void invalidPackageNamesAreRejected() {
        assertTrue(AppScopeConfig.isValidPackageName("com.example.app"));
        assertFalse(AppScopeConfig.isValidPackageName(""));
        assertFalse(AppScopeConfig.isValidPackageName("single"));
        assertFalse(AppScopeConfig.isValidPackageName("com..bad"));
        assertFalse(AppScopeConfig.isValidPackageName("com.1bad"));
        AppScopeConfig config = new AppScopeConfig(AppScopeConfig.Mode.ALL,
                Arrays.asList(new AppScopeConfig.AppEntry("bad name", "bad"),
                        new AppScopeConfig.AppEntry("com.ok.app", "ok")));
        assertEquals(1, config.getEntries().size());
    }
}
