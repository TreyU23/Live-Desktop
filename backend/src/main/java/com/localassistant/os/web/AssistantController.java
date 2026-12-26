package com.localassistant.os.web;

import com.localassistant.os.agent.AssistantAgent;
import com.localassistant.os.agent.AssistantProvider;
import com.localassistant.os.error.ClientErrors;
import com.localassistant.os.model.Conversation;
import com.localassistant.os.model.ConversationMessage;
import com.localassistant.os.profile.ProfileContext;
import com.localassistant.os.profile.ProfileLifecycle;
import com.localassistant.os.service.ActionService;
import com.localassistant.os.service.ChatActionDrafts;
import com.localassistant.os.service.MemoryService;
import com.localassistant.os.service.ProfileCredentialStore;
import com.localassistant.os.service.ProfileDataService;
import com.localassistant.os.service.RuntimeService;
import com.localassistant.os.service.ICloudCalendarService;
import com.localassistant.os.service.SystemService;
import com.localassistant.os.service.WindowsMediaSessionService;
import com.localassistant.os.store.StateStore;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.time.LocalDate;
import java.util.Locale;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class AssistantController {
    private final StateStore store;
    private final AssistantAgent agent;
    private final ActionService actions;
    private final MemoryService memories;
    private final SystemService system;
    private final RuntimeService runtime;
    private final ICloudCalendarService iCloudCalendar;
    private final WindowsMediaSessionService mediaSession;
    private final ProfileCredentialStore profileCredentials;
    private final ProfileDataService profileData;
    private final InFlightConversations inFlight = new InFlightConversations();

    public AssistantController(
            StateStore store,
            AssistantAgent agent,
            ActionService actions,
            MemoryService memories,
            SystemService system,
            RuntimeService runtime,
            ICloudCalendarService iCloudCalendar,
            WindowsMediaSessionService mediaSession,
            ProfileCredentialStore profileCredentials,
            ProfileDataService profileData) {
        this.store = store;
        this.agent = agent;
        this.actions = actions;
        this.memories = memories;
        this.system = system;
        this.runtime = runtime;
        this.iCloudCalendar = iCloudCalendar;
        this.mediaSession = mediaSession;
        this.profileCredentials = profileCredentials;
        this.profileData = profileData;
    }

    @GetMapping("/health")
    public Map<String, Object> health() {
        AssistantProvider provider = agent.provider();
        return Map.of("status", "ok", "provider", provider.id(), "assistantConfigured", agent.configured(provider));
    }

    /**
     * The profile's settings plus the names of any state files that were set aside because they could not
     * be read, so the UI can say the data was preserved. Names only, never paths.
     */
    private Map<String, Object> settingsWithRecovery() {
        Map<String, Object> settings = new java.util.LinkedHashMap<>(agent.settings());
        settings.put("stateRecovery", Map.of("files", store.recoveredFiles()));
        return settings;
    }

    @GetMapping("/api/profile/settings")
    public Map<String, Object> profileSettings() {
        return settingsWithRecovery();
    }

    @DeleteMapping("/api/profile/state-recovery/{name}")
    public ResponseEntity<?> deleteRecoveredState(@PathVariable String name) {
        try {
            return store.deleteRecoveredFile(name)
                    ? ResponseEntity.noContent().build()
                    : ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "Kept state file not found."));
        } catch (IllegalArgumentException invalidName) {
            return ResponseEntity.badRequest().body(Map.of("error", "Invalid kept state file name."));
        } catch (IOException error) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(Map.of("error", "The kept state file could not be deleted."));
        }
    }

    @PostMapping("/api/profile/assistant-provider")
    public ResponseEntity<?> saveAssistantProvider(@RequestBody AssistantProviderRequest request) {
        try {
            profileCredentials.saveProvider(AssistantProvider.fromId(request.provider()));
            return ResponseEntity.ok(settingsWithRecovery());
        } catch (Exception error) {
            return ResponseEntity.badRequest().body(error(error));
        }
    }

    @PostMapping("/api/profile/openai-key")
    public ResponseEntity<?> saveProfileOpenAiKey(@RequestBody ApiKeyRequest request) {
        return saveProfileKey(AssistantProvider.OPENAI, request);
    }

    @DeleteMapping("/api/profile/openai-key")
    public ResponseEntity<?> deleteProfileOpenAiKey() {
        return deleteProfileKey(AssistantProvider.OPENAI);
    }

    @PostMapping("/api/profile/anthropic-key")
    public ResponseEntity<?> saveProfileAnthropicKey(@RequestBody ApiKeyRequest request) {
        return saveProfileKey(AssistantProvider.ANTHROPIC, request);
    }

    @DeleteMapping("/api/profile/anthropic-key")
    public ResponseEntity<?> deleteProfileAnthropicKey() {
        return deleteProfileKey(AssistantProvider.ANTHROPIC);
    }

    private ResponseEntity<?> saveProfileKey(AssistantProvider provider, ApiKeyRequest request) {
        try {
            profileCredentials.saveKey(provider, request == null ? null : request.apiKey());
            return ResponseEntity.ok(settingsWithRecovery());
        } catch (Exception error) {
            return ResponseEntity.badRequest().body(error(error));
        }
    }

    private ResponseEntity<?> deleteProfileKey(AssistantProvider provider) {
        try {
            profileCredentials.clearKey(provider);
            return ResponseEntity.ok(settingsWithRecovery());
        } catch (Exception error) {
            return ResponseEntity.badRequest().body(error(error));
        }
    }

    @DeleteMapping("/api/profile/data")
    public ResponseEntity<?> deleteProfileData() {
        try {
            profileData.deleteCurrent();
            return ResponseEntity.noContent().build();
        } catch (Exception error) {
            return ResponseEntity.badRequest().body(error(error));
        }
    }

    @GetMapping("/api/conversations")
    public Object conversations() {
        return store.conversationSummaries();
    }

    @GetMapping("/api/conversations/{id}")
    public ResponseEntity<?> conversation(@PathVariable String id) {
        return store.conversation(id)
                .<ResponseEntity<?>>map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.status(HttpStatus.NOT_FOUND)
                        .body(Map.of("error", "Conversation not found.")));
    }

    @DeleteMapping("/api/conversations/{id}")
    public ResponseEntity<?> deleteConversation(@PathVariable String id) {
        // Claim the conversation like a chat turn does, so a reply that is still being written can't
        // save into it (or bring it back) while it is being removed.
        try (var claim = inFlight.tryClaim(ProfileContext.currentId(), id)) {
            if (claim == null) {
                return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of(
                        "error", "This conversation is still answering a message. Wait for the reply, then delete it.",
                        "code", "conversation_busy"));
            }
            return store.deleteConversation(id)
                    ? ResponseEntity.noContent().build()
                    : ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "Conversation not found."));
        } catch (IOException error) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(error(error));
        }
    }

    @PostMapping("/api/chat")
    public ResponseEntity<?> chat(@Valid @RequestBody ChatRequest request) {
        AssistantProvider provider = agent.provider();
        if (!agent.configured(provider)) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("error", AssistantAgent.missingKeyMessage(provider), "code", "assistant_not_configured"));
        }
        try {
            Conversation requested = store.conversationForTurn(request.conversationId());
            // One turn per conversation at a time. Nothing is saved until the reply exists, so a failed request
            // leaves no orphaned conversation or unanswered message, and a retry doesn't duplicate the message.
            try (var claim = inFlight.tryClaim(ProfileContext.currentId(), requested.id())) {
                if (claim == null) {
                    return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of(
                            "error", "This conversation is still answering another message. Wait for that reply, then send again.",
                            "code", "conversation_busy"));
                }
                // Re-read under the claim: another request may have finished a turn or deleted it meanwhile.
                Conversation conversation = requested.messages().isEmpty()
                        ? store.conversation(requested.id()).orElse(requested)
                        : store.conversation(requested.id()).orElseThrow(StateStore.InvalidConversationIdException::new);
                var user = new ConversationMessage(java.util.UUID.randomUUID().toString(), "user",
                        request.message().trim(), java.time.Instant.now().toString());
                var messages = new java.util.ArrayList<>(conversation.messages());
                messages.add(user);
                try (var drafts = ChatActionDrafts.open(conversation.id(), user.id())) {
                    String reply = agent.reply(new Conversation(conversation.id(), conversation.title(), messages,
                            conversation.createdAt(), conversation.updatedAt()));
                    ConversationMessage message = store.appendTurn(conversation, user, reply, drafts.actions());
                    return ResponseEntity.ok(Map.of("conversationId", conversation.id(), "message", message));
                }
            }
        } catch (StateStore.InvalidConversationIdException error) {
            return ResponseEntity.badRequest().body(error(error));
        } catch (ProfileLifecycle.ProfileDeletedException error) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(error(error));
        } catch (AssistantAgent.AgentDeadlineException error) {
            return ResponseEntity.status(HttpStatus.GATEWAY_TIMEOUT).body(error(error));
        } catch (Exception error) {
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(error(error));
        }
    }

    @GetMapping("/api/actions")
    public Object actions(@RequestParam(required = false) String status) {
        return actions.listForDisplay(status);
    }

    @PostMapping("/api/actions/{id}/approve")
    public ResponseEntity<?> approve(@PathVariable String id) {
        try {
            return ResponseEntity.ok(actions.forDisplay(actions.approve(id)));
        } catch (Exception error) {
            return ResponseEntity.badRequest().body(error(error));
        }
    }

    @PostMapping("/api/actions/{id}/reject")
    public ResponseEntity<?> reject(@PathVariable String id) {
        try {
            return ResponseEntity.ok(actions.forDisplay(actions.reject(id)));
        } catch (Exception error) {
            return ResponseEntity.badRequest().body(error(error));
        }
    }

    @GetMapping("/api/memories")
    public Object memories() {
        return memories.list();
    }

    @GetMapping("/api/system")
    public Object system() {
        return system.snapshot();
    }

    @GetMapping("/api/system/apps")
    public Object runningApps() {
        return system.runningApps();
    }

    @GetMapping("/api/runtime")
    public Object runtime() {
        return runtime.status();
    }

    @PostMapping("/api/runtime/{action}")
    public ResponseEntity<?> lifecycle(@PathVariable String action) {
        try {
            return ResponseEntity.status(HttpStatus.ACCEPTED).body(runtime.request(action));
        } catch (Exception error) {
            return ResponseEntity.badRequest().body(error(error));
        }
    }

    @GetMapping("/api/integrations/phone-link")
    public Object phoneLink(@RequestParam(required = false) Long refresh) {
        return system.phoneLink(refresh != null);
    }

    @PostMapping("/api/system/controls/{id}")
    public ResponseEntity<?> openSystemControl(
            @PathVariable String id,
            @RequestBody(required = false) SystemControlRequest request) {
        try {
            var control = system.control(id);
            var action = control.direct()
                    ? proposeDirectSystemControl(control, request)
                    : actions.propose(
                            "windows_open_uri",
                            Map.of("uri", control.settingsUri()),
                            "Open " + com.localassistant.os.platform.HostPlatform.displayName() + " " + control.label() + " settings.");
            return ResponseEntity.status(HttpStatus.ACCEPTED).body(action);
        } catch (Exception error) {
            return ResponseEntity.badRequest().body(error(error));
        }
    }

    private Object proposeDirectSystemControl(
            SystemService.ControlDefinition control,
            SystemControlRequest request) throws IOException {
        if (request == null || request.enabled() == null) {
            throw new IllegalArgumentException("enabled is required for direct system controls.");
        }
        boolean enabled = request.enabled();
        return actions.propose(
                "windows_set_control",
                Map.of("control", control.id(), "enabled", enabled),
                "Turn " + control.label() + " " + (enabled ? "on" : "off") + ".");
    }

    @PostMapping("/api/integrations/phone-link/open")
    public ResponseEntity<?> openPhoneLink() {
        try {
            var phone = system.phoneLink();
            if (!phone.installed()) {
                return ResponseEntity.status(HttpStatus.NOT_FOUND)
                        .body(Map.of("error", "Microsoft Phone Link is not installed."));
            }
            var action = actions.propose(
                    "windows_open_uri",
                    Map.of("uri", phone.uri()),
                    "Open Microsoft Phone Link.");
            return ResponseEntity.status(HttpStatus.ACCEPTED).body(action);
        } catch (Exception error) {
            return ResponseEntity.badRequest().body(error(error));
        }
    }

    @GetMapping("/api/integrations/icloud-calendar")
    public Object iCloudCalendar(
            @RequestParam(required = false) LocalDate date,
            @RequestParam(required = false) Long refresh) {
        return iCloudCalendar.snapshot(date == null ? LocalDate.now() : date, refresh != null);
    }

    @PostMapping("/api/integrations/icloud-calendar/connect")
    public ResponseEntity<?> connectICloudCalendar(@RequestBody ICloudCalendarRequest request) {
        try {
            return ResponseEntity.ok(iCloudCalendar.connect(request.email(), request.appSpecificPassword()));
        } catch (Exception error) {
            return ResponseEntity.badRequest().body(error(error));
        }
    }

    @DeleteMapping("/api/integrations/icloud-calendar")
    public ResponseEntity<?> disconnectICloudCalendar() {
        try {
            return ResponseEntity.ok(iCloudCalendar.disconnect());
        } catch (Exception error) {
            return ResponseEntity.badRequest().body(error(error));
        }
    }

    @PostMapping("/api/integrations/icloud-calendar/open")
    public ResponseEntity<?> openICloudCalendar() {
        try {
            var action = actions.propose(
                    "windows_open_uri",
                    Map.of("uri", com.localassistant.os.platform.HostPlatform.calendarUri()),
                    "Open " + com.localassistant.os.platform.HostPlatform.calendarAppName() + " externally.");
            return ResponseEntity.status(HttpStatus.ACCEPTED).body(action);
        } catch (Exception error) {
            return ResponseEntity.badRequest().body(error(error));
        }
    }

    @PostMapping("/api/integrations/icloud-calendar/open-web")
    public ResponseEntity<?> openICloudCalendarWeb() {
        try {
            var action = actions.propose(
                    "browser_open_url",
                    Map.of("url", "https://www.icloud.com/calendar"),
                    "Open iCloud Calendar on the web externally.");
            return ResponseEntity.status(HttpStatus.ACCEPTED).body(action);
        } catch (Exception error) {
            return ResponseEntity.badRequest().body(error(error));
        }
    }

    @GetMapping("/api/integrations/media-session")
    public Object mediaSession(@RequestParam(required = false, defaultValue = "music") String provider) {
        return mediaSession.snapshot(provider);
    }

    @PostMapping("/api/integrations/media-session/open-external")
    public ResponseEntity<?> openMusicExternally(
            @RequestParam(required = false, defaultValue = "apple") String provider) {
        try {
            String normalized = provider == null ? "apple" : provider.trim().toLowerCase(Locale.ROOT);
            if ("spotify".equals(normalized)) {
                var action = actions.propose(
                        "windows_open_uri",
                        Map.of("uri", "spotify:"),
                        "Open Spotify externally.");
                return ResponseEntity.status(HttpStatus.ACCEPTED).body(action);
            }
            if ("apple".equals(normalized) || "music".equals(normalized)) {
                var action = actions.propose(
                        "browser_open_url",
                        Map.of("url", "https://music.apple.com/"),
                        "Open Apple Music externally.");
                return ResponseEntity.status(HttpStatus.ACCEPTED).body(action);
            }
            return ResponseEntity.badRequest().body(Map.of("error", "Unknown music provider."));
        } catch (Exception error) {
            return ResponseEntity.badRequest().body(error(error));
        }
    }

    @GetMapping("/api/integrations/media-session/artwork/{version}")
    public ResponseEntity<byte[]> mediaArtwork(@PathVariable String version) {
        byte[] bytes = mediaSession.artwork(version);
        if (bytes == null) return ResponseEntity.notFound().build();
        // The native bridge only accepts raster image types. Never serve arbitrary
        // paths or active content. Versions are scoped to this bridge lifetime.
        String type = artworkContentType(bytes);
        if (type == null) return ResponseEntity.notFound().build();
        return ResponseEntity.ok().header("Content-Type", type)
                .header("Cache-Control", "private, max-age=30").header("X-Content-Type-Options", "nosniff").body(bytes);
    }

    static String artworkContentType(byte[] bytes) {
        if (hasSignature(bytes, 0, 0x89, 'P', 'N', 'G', 13, 10, 26, 10)) return "image/png";
        if (hasSignature(bytes, 0, 0xff, 0xd8, 0xff)) return "image/jpeg";
        if (hasSignature(bytes, 0, 'G', 'I', 'F', '8', '7', 'a')
                || hasSignature(bytes, 0, 'G', 'I', 'F', '8', '9', 'a')) return "image/gif";
        if (hasSignature(bytes, 0, 'R', 'I', 'F', 'F')
                && hasSignature(bytes, 8, 'W', 'E', 'B', 'P')) return "image/webp";
        return null;
    }

    private static boolean hasSignature(byte[] bytes, int offset, int... signature) {
        if (bytes.length < offset + signature.length) return false;
        for (int index = 0; index < signature.length; index++) {
            if (Byte.toUnsignedInt(bytes[offset + index]) != signature[index]) return false;
        }
        return true;
    }

    @PostMapping("/api/integrations/media-session/{action}")
    public ResponseEntity<?> controlMediaSession(
            @PathVariable String action,
            @RequestParam(required = false, defaultValue = "music") String provider) {
        try {
            return ResponseEntity.ok(mediaSession.control(action, provider));
        } catch (Exception error) {
            return ResponseEntity.badRequest().body(error(error));
        }
    }

    @PostMapping("/api/memories")
    public ResponseEntity<?> createMemory(@RequestBody MemoryRequest request) {
        try {
            return ResponseEntity.status(HttpStatus.CREATED)
                    .body(memories.add(request.content(), request.category()));
        } catch (Exception error) {
            return ResponseEntity.badRequest().body(error(error));
        }
    }

    @DeleteMapping("/api/memories/{id}")
    public ResponseEntity<?> deleteMemory(@PathVariable String id) throws IOException {
        return memories.delete(id)
                ? ResponseEntity.noContent().build()
                : ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "Memory not found."));
    }

    private Map<String, String> error(Exception error) {
        return ClientErrors.body(error);
    }

    public record ChatRequest(
            String conversationId,
            @NotBlank @Size(max = 20_000) String message) {}

    public record MemoryRequest(String content, String category) {}

    public record ICloudCalendarRequest(String email, String appSpecificPassword) {}
    public record ApiKeyRequest(String apiKey) {}
    public record AssistantProviderRequest(String provider) {}
    public record SystemControlRequest(Boolean enabled) {}

}
