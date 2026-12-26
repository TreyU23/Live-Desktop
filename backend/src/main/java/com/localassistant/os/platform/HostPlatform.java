package com.localassistant.os.platform;

import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The operating system Live Desktop is running on, and the few OS-specific facts the backend needs:
 * which native bridge to start and which system URIs a user may approve. Policy (what needs approval)
 * stays in Java; the bridge only executes the constrained operations listed here.
 */
public final class HostPlatform {
    public enum Os { WINDOWS, MACOS, OTHER }

    private static final Os CURRENT = detect(System.getProperty("os.name", ""));

    private HostPlatform() {}

    static Os detect(String osName) {
        String name = osName == null ? "" : osName.toLowerCase(Locale.ROOT);
        if (name.contains("windows")) return Os.WINDOWS;
        if (name.contains("mac") || name.contains("darwin")) return Os.MACOS;
        return Os.OTHER;
    }

    public static Os current() { return CURRENT; }
    public static boolean isWindows() { return CURRENT == Os.WINDOWS; }
    public static boolean isMac() { return CURRENT == Os.MACOS; }
    /** True where a native bridge exists (Windows and macOS). */
    public static boolean nativeSupported() { return CURRENT != Os.OTHER; }

    /** Name used in user-facing text. */
    public static String displayName() { return isMac() ? "macOS" : "Windows"; }
    public static String settingsAppName() { return isMac() ? "System Settings" : "Windows Settings"; }
    public static String calendarAppName() { return isMac() ? "Calendar" : "Windows Calendar"; }

    /** Bridge operation that opens an allowlisted system URI. */
    public static String openUriOperation() { return isMac() ? "system.openUri" : "windows.openUri"; }

    public static String calendarUri() { return isMac() ? "applecalendar:" : "outlookcal:"; }
    public static String musicUri() { return "spotify:"; }

    /** Settings pane for each control id, per platform. Ids are shared with the frontend. */
    public static Map<String, String> settingsUris() {
        if (isMac()) {
            return Map.of(
                    "wifi", "x-apple.systempreferences:com.apple.wifi-settings-extension",
                    "bluetooth", "x-apple.systempreferences:com.apple.BluetoothSettings",
                    "focus", "x-apple.systempreferences:com.apple.Focus-Settings.extension",
                    "night-light", "x-apple.systempreferences:com.apple.Displays-Settings.extension",
                    "microphone", "x-apple.systempreferences:com.apple.preference.security?Privacy_Microphone",
                    "battery-saver", "x-apple.systempreferences:com.apple.Battery-Settings.extension");
        }
        return Map.of(
                "wifi", "ms-settings:network-wifi",
                "bluetooth", "ms-settings:bluetooth",
                "focus", "ms-settings:quiethours",
                "night-light", "ms-settings:nightlight",
                "microphone", "ms-settings:privacy-microphone",
                "battery-saver", "ms-settings:batterysaver");
    }

    /** Every system URI an approved action may open on this platform. */
    public static Set<String> allowedUris() {
        var all = new java.util.HashSet<>(settingsUris().values());
        all.add(calendarUri());
        all.add(musicUri());
        if (!isMac()) all.add("ms-phone:");
        return Set.copyOf(all);
    }
}
