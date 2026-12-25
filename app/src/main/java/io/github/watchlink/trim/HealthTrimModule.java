package io.github.watchlink.trim;

import io.github.watchlink.setup.HealthTrimConfig;

/** Shared constants for the Health UI-trim submodules. */
final class HealthTrimModule {
    static final String HOST = "com.huawei.health";
    /** Health 17.0.10.330, the version the WristKit rule set was verified against. */
    static final long VERIFIED_HOST_VERSION = HealthTrimConfig.VERIFIED_HEALTH_VERSION_CODE;

    private HealthTrimModule() {}
}
