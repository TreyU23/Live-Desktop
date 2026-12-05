package com.localassistant.os.service;

import com.localassistant.os.model.AssistantAction;
import com.localassistant.os.profile.ProfileContext;
import java.util.ArrayList;
import java.util.List;

/**
 * First-time approvals generated on the synchronous chat request thread. Until the
 * completed turn is written, they are neither persisted nor visible to approval APIs.
 */
public final class ChatActionDrafts implements AutoCloseable {
    private static final ThreadLocal<ChatActionDrafts> CURRENT = new ThreadLocal<>();

    private final String profileId = ProfileContext.currentId();
    private final AssistantAction.Origin origin;
    private final List<AssistantAction> actions = new ArrayList<>();

    private ChatActionDrafts(String conversationId, String userMessageId) {
        origin = new AssistantAction.Origin(conversationId, userMessageId);
    }

    public static ChatActionDrafts open(String conversationId, String userMessageId) {
        if (CURRENT.get() != null) throw new IllegalStateException("A chat action draft is already active.");
        var drafts = new ChatActionDrafts(conversationId, userMessageId);
        CURRENT.set(drafts);
        return drafts;
    }

    static ChatActionDrafts current() {
        ChatActionDrafts drafts = CURRENT.get();
        if (drafts != null && !drafts.profileId.equals(ProfileContext.currentId())) {
            throw new IllegalStateException("The chat action draft belongs to another profile.");
        }
        return drafts;
    }

    AssistantAction.Origin origin() {
        return origin;
    }

    void add(AssistantAction action) {
        actions.add(action);
    }

    public List<AssistantAction> actions() {
        return List.copyOf(actions);
    }

    @Override
    public void close() {
        CURRENT.remove();
    }
}
