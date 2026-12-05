package com.localassistant.os.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.Map;
import org.junit.jupiter.api.Test;

class WindowsMediaSessionServiceTest {
    private final WindowsBridgeClient bridge = mock(WindowsBridgeClient.class);
    private final WindowsMediaSessionService service = new WindowsMediaSessionService(bridge);

    @Test
    void muteReturnsConfirmedEndpointStateWithoutReplacingTrackMetadata() {
        when(bridge.request("media.mute", Map.of("provider", "apple")))
                .thenReturn(Map.of("muted", true, "actionSucceeded", true));
        assertEquals(Map.of("muted", true, "actionSucceeded", true), service.control("mute", "apple"));
    }

    @Test
    void unavailableAndLegacyMuteDoNotReportSuccessOrPretendToKnowState() {
        when(bridge.request("media.mute", Map.of("provider", "apple")))
                .thenReturn(Map.of("available", false), Map.of("title", "Old response", "actionSucceeded", true));
        for (int attempt = 0; attempt < 2; attempt++) {
            var result = service.control("mute", "apple");
            assertTrue(result.containsKey("muted"));
            assertNull(result.get("muted"));
            assertEquals(false, result.get("actionSucceeded"));
            assertFalse(result.containsKey("title"));
        }
    }

    @Test
    void snapshotCarriesEndpointStateEvenWithoutAMediaSession() {
        when(bridge.request("media.snapshot", Map.of("provider", "spotify")))
                .thenReturn(Map.of("title", "Nothing playing", "available", false, "muted", true));
        assertEquals(true, service.snapshot("spotify").get("muted"));
    }
}
