package com.localassistant.os.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.localassistant.os.config.AssistantProperties;
import com.localassistant.os.profile.ProfilePaths;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/** Runs against the built Swift helpers (`swift build -c release` in native-macos/). Skipped if absent. */
@EnabledOnOs(OS.MAC)
class MacBridgeIntegrationTest {
    @TempDir Path tempDir;

    private static Path root() { return Path.of(System.getProperty("user.dir")).resolve("..").normalize(); }

    private static Path bridgeExecutable() {
        return WindowsBridgeClient.defaultExecutable(root());
    }

    @Test
    void bridgeAnswersReadsRefusesUnsafeRequestsAndRelaunchesCleanly() throws Exception {
        Path executable = bridgeExecutable();
        Assumptions.assumeTrue(Files.isRegularFile(executable), "Build native-macos to run the live bridge test.");
        for (int launch = 0; launch < 2; launch++) {
            try (var bridge = new WindowsBridgeClient(executable)) {
                assertThat(bridge.request("bridge.health", Map.of())).containsEntry("status", "ok");
                var processField = WindowsBridgeClient.class.getDeclaredField("process");
                processField.setAccessible(true);
                ((Process) processField.get(bridge)).destroyForcibly().waitFor();
                // A dead peer is replaced on the next read; nothing is replayed.
                assertThat(bridge.request("bridge.health", Map.of())).containsEntry("status", "ok");
                assertThat(bridge.request("radio.snapshot", Map.of())).containsEntry("available", true).containsKeys("wifi", "bluetooth");
                assertThat(bridge.request("system.staticSnapshot", Map.of())).containsKeys("device", "windows");
                assertThat(bridge.request("power.snapshot", Map.of())).containsKeys("available", "percent", "detail");
                assertThat(bridge.request("system.ioCounters", Map.of())).containsKeys("networkInBytes", "networkOutBytes", "diskAvailable");
                assertThat(bridge.request("process.knownApps", Map.of())).containsKey("processes");
                assertThat(bridge.request("media.snapshot", Map.of("provider", "music"))).containsKeys("available", "title", "duration", "artwork");
                assertThat(bridge.request("system.openUri", Map.of("uri", "file:///etc/passwd"))).containsEntry("available", false);
                assertThat(bridge.request("browser.openUrl", Map.of("uri", "javascript:alert(1)"))).containsEntry("available", false);
                assertThat(bridge.request("unregistered.operation", Map.of())).containsEntry("available", false);
                assertThat(bridge.request("bridge.health", Map.of())).containsEntry("status", "ok");
            }
        }
    }

    @Test
    void credentialsRoundTripThroughKeychainHelperWithoutStoringPlaintext() throws Exception {
        Assumptions.assumeTrue(Files.isRegularFile(root().resolve("native-macos/.build/release/live-desktop-credentials")),
                "Build native-macos to run the credential test.");
        AssistantProperties properties = new AssistantProperties();
        properties.setDataDir(tempDir.toString());
        properties.overrideInstallRoot(root().toString());
        var store = new ProfileCredentialStore(new ProfilePaths(properties));
        String key = "sk-test-mac-key-1234567890";
        store.saveOpenAiKey(key);
        assertThat(store.loadOpenAiKey()).contains(key);
        try (var files = Files.list(tempDir)) {
            for (Path file : files.toList()) assertThat(Files.readString(file)).doesNotContain(key);
        }
        store.clearOpenAiKey();
        assertThat(store.loadOpenAiKey()).isEmpty();
    }
}
