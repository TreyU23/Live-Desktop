package com.localassistant.os.service;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;

@Service
public class WindowsMediaSessionService {
    private static final Set<String> ACTIONS = Set.of("snapshot", "play", "pause", "next", "previous", "shuffle", "mute");
    private final WindowsBridgeClient bridge;

    public WindowsMediaSessionService(WindowsBridgeClient bridge) {
        this.bridge = bridge;
    }

    public Map<String, Object> snapshot() {
        return snapshot("music");
    }

    public Map<String, Object> snapshot(String provider) {
        return invoke("snapshot", normalizeProvider(provider));
    }

    public byte[] artwork(String version) {
        if (!version.matches("[0-9]{1,20}-[0-9]{1,20}-[0-9]{1,20}")) return null;
        var result = bridge.request("media.artwork", Map.of("version", version));
        Object data = result.get("data");
        if (!(data instanceof String value) || value.length() > 6 * 1024 * 1024) return null;
        int comma = value.indexOf(',');
        if (comma < 0 || !value.substring(0, comma).matches("data:image/(jpeg|png|webp|gif);base64")) return null;
        try {
            byte[] bytes = java.util.Base64.getDecoder().decode(value.substring(comma + 1));
            return bytes.length <= 4 * 1024 * 1024 ? bytes : null;
        } catch (IllegalArgumentException ignored) { return null; }
    }

    public Map<String, Object> control(String action) {
        return control(action, "music");
    }

    public Map<String, Object> control(String action, String provider) {
        String normalized = action == null ? "" : action.trim().toLowerCase(Locale.ROOT);
        if (!ACTIONS.contains(normalized) || normalized.equals("snapshot")) {
            throw new IllegalArgumentException("Media action must be play, pause, next, previous, shuffle, or mute.");
        }
        return invoke(normalized, normalizeProvider(provider));
    }

    private String normalizeProvider(String provider) {
        String normalized = provider == null ? "music" : provider.trim().toLowerCase(Locale.ROOT);
        if (!Set.of("apple", "spotify", "music").contains(normalized)) {
            throw new IllegalArgumentException("Music provider must be apple or spotify.");
        }
        return normalized;
    }

    private Map<String, Object> invoke(String action, String provider) {
        Map<String, Object> result = bridge.request("media." + action, Map.of("provider", provider));
        if (action.equals("mute")) {
            // Mute is endpoint-wide; never replace the active provider's track metadata.
            Map<String, Object> audio = new LinkedHashMap<>();
            Object muted = result.get("muted");
            audio.put("muted", muted instanceof Boolean ? muted : null);
            audio.put("actionSucceeded", muted instanceof Boolean && Boolean.TRUE.equals(result.get("actionSucceeded")));
            return audio;
        }
        return result.containsKey("title") ? result : unavailable(provider, String.valueOf(result.getOrDefault("detail", "Windows media controls are unavailable.")));
    }

    private Map<String, Object> unavailable(String provider, String detail) {
        String providerName = provider.equals("apple") ? "Apple Music" : provider.equals("spotify") ? "Spotify" : "Music";
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("available", false);
        result.put("ready", false);
        result.put("playing", false);
        result.put("title", "Nothing playing");
        result.put("artist", providerName);
        result.put("album", "Start a track in " + providerName + " or the web player");
        result.put("artwork", "/assets/album-cover.png");
        result.put("elapsed", 0);
        result.put("duration", 0);
        result.put("shuffled", false);
        result.put("muted", null);
        result.put("detail", detail);
        return result;
    }
}
