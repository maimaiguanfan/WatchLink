package io.github.watchlink.trim;

import io.github.watchlink.setup.HealthTrimConfig;

/** Shared constants for the Health UI-trim submodules. */
final class HealthTrimModule {
    static final String HOST = "com.huawei.health";
    /** Health 17.0.10.330, the version the WristKit rule set was verified against. */
    static final long VERIFIED_HOST_VERSION = HealthTrimConfig.VERIFIED_HEALTH_VERSION_CODE;

    static final String NAVIGATION = "com.huawei.uikit.hwbottomnavigationview.widget.HwBottomNavigationView";
    static final String SPORT = "com.huawei.ui.homehealth.runcard.trackfragments.SportEntranceFragment";
    static final String PROFILE = "com.huawei.ui.main.stories.userprofile.activity.PersonalCenterRecyclerViewAdapter";

    /** The APK contract test checks the method bodies, not just the obfuscated signatures. */
    record Symbols(String badge, String jump, String tabClass, String tabId, String tabFragment,
                   String tabTitle, String currentTab, String marketingCallback, String marketingResult) {}

    static Symbols symbols(long version) {
        if (version == VERIFIED_HOST_VERSION) {
            return new Symbols("c", "e", "rzu", "b", "a", "g", "ca", PROFILE + "$c$2", "d");
        }
        if (version == 1700011300L) {
            return new Symbols("a", "a", "sac", "a", "c", "i", "bz", PROFILE + "$e$4", "c");
        }
        return null;
    }

    private HealthTrimModule() {}
}
