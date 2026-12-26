package com.localassistant.os.platform;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class HostPlatformTest {
    @Test
    void detectsPlatformsFromOsName() {
        assertThat(HostPlatform.detect("Windows 11")).isEqualTo(HostPlatform.Os.WINDOWS);
        assertThat(HostPlatform.detect("Mac OS X")).isEqualTo(HostPlatform.Os.MACOS);
        assertThat(HostPlatform.detect("Darwin")).isEqualTo(HostPlatform.Os.MACOS);
        assertThat(HostPlatform.detect("Linux")).isEqualTo(HostPlatform.Os.OTHER);
        assertThat(HostPlatform.detect(null)).isEqualTo(HostPlatform.Os.OTHER);
    }

    @Test
    void everyControlHasAnApprovedSettingsUri() {
        assertThat(HostPlatform.settingsUris()).containsOnlyKeys(
                "wifi", "bluetooth", "focus", "night-light", "microphone", "battery-saver");
        assertThat(HostPlatform.allowedUris()).containsAll(HostPlatform.settingsUris().values())
                .contains(HostPlatform.calendarUri(), HostPlatform.musicUri());
    }
}
