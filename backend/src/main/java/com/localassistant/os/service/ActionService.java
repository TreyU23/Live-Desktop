package com.localassistant.os.service;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.localassistant.os.error.ClientErrors;
import com.localassistant.os.model.AssistantAction;
import com.localassistant.os.model.Conversation;
import com.localassistant.os.store.StateStore;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import org.springframework.stereotype.Service;

@Service
public class ActionService {
    private static final Set<String> ALLOWED_WINDOWS_URIS = Set.of(
            "ms-settings:network-wifi",
            "ms-settings:bluetooth",
            "ms-settings:quiethours",
            "ms-settings:nightlight",
            "ms-settings:privacy-microphone",
            "ms-settings:batterysaver",
            "ms-phone:",
            "outlookcal:",
            "spotify:");
    private final StateStore store;
    private final WorkspaceService workspace;
    private final MemoryService memories;
    private final WindowsSystemControlService systemControls;

    public ActionService(
            StateStore store,
            WorkspaceService workspace,
            MemoryService memories,
            WindowsSystemControlService systemControls) {
        this.store = store;
        this.workspace = workspace;
        this.memories = memories;
        this.systemControls = systemControls;
    }

    public List<AssistantAction> list(String status) {
        return store.actions().stream().filter(action -> matchesStatus(action, status)).toList();
    }

    public record ActionView(@JsonUnwrapped AssistantAction action, AssistantAction.Origin origin, String originatingMessage) {}

    public List<ActionView> listForDisplay(String status) {
        var conversations = new HashMap<String, Optional<Conversation>>();
        return list(status).stream()
                .map(action -> forDisplay(action, id -> conversations.computeIfAbsent(id, store::conversation)))
                .toList();
    }

    public ActionView forDisplay(AssistantAction action) {
        return forDisplay(action, store::conversation);
    }

    private static ActionView forDisplay(AssistantAction action, Function<String, Optional<Conversation>> findConversation) {
        var origin = action.origin();
        var text = origin == null || origin.conversationId() == null || origin.userMessageId() == null
                ? null : findConversation.apply(origin.conversationId())
                .stream().flatMap(conversation -> conversation.messages().stream())
                .filter(message -> "user".equals(message.role()) && origin.userMessageId().equals(message.id()))
                .findFirst().map(message -> message.content()).orElse(null);
        return new ActionView(action, origin, excerpt(text));
    }

    private static boolean matchesStatus(AssistantAction action, String status) {
        return status == null || status.isBlank() || action.status().equals(status);
    }

    private static String excerpt(String text) {
        if (text == null || text.codePointCount(0, text.length()) <= 400) return text;
        return text.substring(0, text.offsetByCodePoints(0, 400)) + "…";
    }

    public AssistantAction propose(String kind, Map<String, Object> arguments, String reason) throws IOException {
        validate(kind, arguments);
        Map<String, Object> storedArguments = arguments;
        if (kind.equals("workspace_write_file")) {
            storedArguments = new LinkedHashMap<>(arguments);
            storedArguments.put("workspaceId", workspace.approvalWorkspaceId());
        }
        String approvalKey = approvalKey(kind, storedArguments);
        boolean previouslyApproved = hasPreviousApproval(approvalKey);
        ChatActionDrafts drafts = ChatActionDrafts.current();
        AssistantAction action = AssistantAction.proposal(kind, storedArguments,
                requireString(reason, "reason", 1, 2_000), drafts == null ? null : drafts.origin());
        if (previouslyApproved) {
            // The existing reusable approval still applies; record its outcome even if the reply fails.
            return executeApproved(store.saveAction(replaceStatus(action, "approved", null, null)));
        }
        if (drafts == null) return store.saveAction(action);
        drafts.add(action);
        return action;
    }

    public AssistantAction reject(String id) throws IOException {
        return store.updateAction(id, action -> {
            requirePending(action);
            return replaceStatus(action, "rejected", null, null);
        });
    }

    public AssistantAction approve(String id) throws IOException {
        AssistantAction approved = store.updateAction(id, action -> {
            requirePending(action);
            return replaceStatus(action, "approved", null, null);
        });

        return executeApproved(approved);
    }

    private AssistantAction executeApproved(AssistantAction approved) throws IOException {
        try {
            Object result = execute(approved);
            return store.updateAction(approved.id(), action -> replaceStatus(action, "completed", result, null));
        } catch (Exception error) {
            return store.updateAction(approved.id(), action -> replaceStatus(action, "failed", null, ClientErrors.message(error)));
        }
    }

    private void validate(String kind, Map<String, Object> arguments) throws IOException {
        switch (kind) {
            case "workspace_write_file" -> {
                workspace.resolveWritablePath(requireString(arguments.get("path"), "path", 1, 500));
                requireString(arguments.get("content"), "content", 0, 500_000);
            }
            case "browser_open_url" -> parseWebUri(requireString(arguments.get("url"), "url", 1, 2_000));
            case "windows_open_uri" -> parseWindowsUri(requireString(arguments.get("uri"), "uri", 1, 200));
            case "windows_set_control" -> {
                String control = requireString(arguments.get("control"), "control", 1, 40);
                if (!systemControls.supports(control)) {
                    throw new IllegalArgumentException("Windows control is not in the approved direct-control list.");
                }
                if (!(arguments.get("enabled") instanceof Boolean)) {
                    throw new IllegalArgumentException("enabled must be a boolean.");
                }
            }
            case "remember" -> {
                requireString(arguments.get("content"), "content", 1, 2_000);
                requireString(arguments.get("category"), "category", 1, 32);
            }
            default -> throw new IllegalArgumentException("Unknown action kind.");
        }
    }

    private boolean hasPreviousApproval(String approvalKey) throws IOException {
        for (AssistantAction action : store.actions()) {
            if (Set.of("approved", "completed").contains(action.status())
                    && approvalKeyOrNull(action).equals(approvalKey)) {
                return true;
            }
        }
        return false;
    }

    private String approvalKeyOrNull(AssistantAction action) {
        try {
            return approvalKey(action.kind(), action.arguments());
        } catch (IOException | RuntimeException error) {
            // An old action that no longer passes validation can never vouch for a new one.
            return "";
        }
    }

    private String approvalKey(String kind, Map<String, Object> arguments) throws IOException {
        return switch (kind) {
            case "workspace_write_file" -> {
                String workspaceId = workspace.approvalWorkspaceId();
                if (!workspaceId.equals(arguments.get("workspaceId"))) {
                    throw new IllegalArgumentException("The assistant workspace changed. Propose this write again for approval.");
                }
                Path path = workspace.resolveWritablePath(String.valueOf(arguments.get("path")));
                yield kind + ":" + workspaceId + ":" + workspace.root().relativize(path).normalize().toString()
                        .toLowerCase(Locale.ROOT) + ":" + contentHash(arguments);
            }
            case "browser_open_url" -> kind + ":"
                    + parseWebUri(String.valueOf(arguments.get("url"))).normalize();
            case "windows_open_uri" -> kind + ":"
                    + parseWindowsUri(String.valueOf(arguments.get("uri"))).toLowerCase(Locale.ROOT);
            case "windows_set_control" -> kind + ":"
                    + String.valueOf(arguments.get("control")).toLowerCase(Locale.ROOT);
            case "remember" -> kind + ":"
                    + String.valueOf(arguments.get("category")).toLowerCase(Locale.ROOT) + ":"
                    + AssistantAction.sha256(String.valueOf(arguments.get("content")));
            default -> throw new IllegalArgumentException("Unknown action kind.");
        };
    }

    private Object execute(AssistantAction action) throws IOException {
        if (action.kind().equals("workspace_write_file")) {
            if (!workspace.approvalWorkspaceId().equals(action.arguments().get("workspaceId"))) {
                throw new IllegalArgumentException("The assistant workspace changed. Propose this write again for approval.");
            }
            String candidate = String.valueOf(action.arguments().get("path"));
            String content = String.valueOf(action.arguments().get("content"));
            Path path = workspace.resolveWritablePath(candidate);
            Files.createDirectories(path.getParent());
            Files.writeString(path, content, StandardCharsets.UTF_8);
            return Map.of("path", workspace.root().relativize(path).toString(), "bytes", content.getBytes(StandardCharsets.UTF_8).length);
        }
        if (action.kind().equals("browser_open_url")) {
            URI uri = parseWebUri(String.valueOf(action.arguments().get("url")));
            if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("windows")) {
                throw new IllegalStateException("The browser launcher is currently implemented for Windows only.");
            }
            return systemControls.open("browser.openUrl", uri.toString());
        }
        if (action.kind().equals("windows_open_uri")) {
            String uri = parseWindowsUri(String.valueOf(action.arguments().get("uri")));
            if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("windows")) {
                throw new IllegalStateException("Windows settings are available on Windows only.");
            }
            return systemControls.open("windows.openUri", uri);
        }
        if (action.kind().equals("windows_set_control")) {
            return systemControls.set(
                    String.valueOf(action.arguments().get("control")),
                    Boolean.TRUE.equals(action.arguments().get("enabled")));
        }
        return memories.add(
                String.valueOf(action.arguments().get("content")),
                String.valueOf(action.arguments().get("category")));
    }

    /** Finished writes keep only the content hash (see {@link AssistantAction#compacted()}). */
    private static String contentHash(Map<String, Object> arguments) {
        return arguments.get("contentSha256") instanceof String hash
                ? hash
                : AssistantAction.sha256(String.valueOf(arguments.get("content")));
    }

    private void requirePending(AssistantAction action) {
        if (!action.status().equals("pending")) {
            throw new IllegalArgumentException("Only pending actions can be changed.");
        }
    }

    private AssistantAction replaceStatus(
            AssistantAction action, String status, Object result, String error) {
        return new AssistantAction(
                action.id(), action.kind(), status, action.arguments(), action.reason(), result, error,
                action.createdAt(), action.updatedAt(), action.origin()).compacted();
    }

    private URI parseWebUri(String value) {
        URI uri = URI.create(value);
        if (!("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))) {
            throw new IllegalArgumentException("Only HTTP and HTTPS URLs are allowed.");
        }
        return uri;
    }

    private String parseWindowsUri(String value) {
        if (!ALLOWED_WINDOWS_URIS.contains(value)) {
            throw new IllegalArgumentException("Windows URI is not in the approved capability list.");
        }
        return value;
    }

    private String requireString(Object value, String name, int minimum, int maximum) {
        if (!(value instanceof String string) || string.length() < minimum || string.length() > maximum) {
            throw new IllegalArgumentException(
                    name + " must be a string between " + minimum + " and " + maximum + " characters.");
        }
        return string;
    }
}
