package com.universal.messenger.conversation.internal;

import com.universal.messenger.conversation.internal.Views.AttachmentView;
import com.universal.messenger.conversation.internal.Views.CallView;
import com.universal.messenger.conversation.internal.Views.GroupCallView;
import com.universal.messenger.conversation.internal.Views.MessageView;
import com.universal.messenger.push.PushMessage;
import com.universal.messenger.push.PushPreferences;
import com.universal.messenger.push.PushService;
import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.concurrent.CustomizableThreadFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Decides which messages and calls are worth a notification on people's devices. */
@Component
class PushNotifier {

    private static final Logger log = LoggerFactory.getLogger(PushNotifier.class);
    private static final int MAX_TEXT = 180;

    private final PushService push;
    private final ConversationRepository conversations;
    private final ParticipantRepository participants;
    private final MessageRepository messages;
    private final CallRepository calls;
    private final GroupCallMemberRepository groupCallMembers;
    private final CallProperties callProperties;
    private final Duration messageDelay;
    private final Duration ringInterval;
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(
            daemon("push-timer-"));

    PushNotifier(PushService push, ConversationRepository conversations, ParticipantRepository participants,
            MessageRepository messages, CallRepository calls, GroupCallMemberRepository groupCallMembers, CallProperties callProperties,
            @Value("${app.push.message-delay:3s}") Duration messageDelay,
            @Value("${app.push.ring-interval:12s}") Duration ringInterval) {
        this.push = push;
        this.conversations = conversations;
        this.participants = participants;
        this.messages = messages;
        this.calls = calls;
        this.groupCallMembers = groupCallMembers;
        this.callProperties = callProperties;
        this.messageDelay = messageDelay;
        this.ringInterval = ringInterval;
    }

    /** Waits a moment first, so a message read at once on the computer doesn't also buzz the phone. */
    void messageCreated(MessageView message) {
        afterCommit(() -> later(messageDelay, () -> notifyUnread(message)));
    }

    private void notifyUnread(MessageView message) {
        boolean gone = messages.findById(message.id()).map(Message::isDeleted).orElse(true);
        Conversation conversation = gone ? null : conversations.findById(message.conversationId()).orElse(null);
        if (conversation == null) {
            return;
        }
        List<UUID> recipients = participants.findByConversationIdIn(List.of(conversation.getId())).stream()
                .filter(p -> p.isActive() && !p.isMuted() && p.getLastReadSeq() < message.seq())
                .map(ConversationParticipant::getUserId)
                .filter(id -> !id.equals(message.sender().id())).toList();
        String sender = message.sender().displayName();
        String text = text(message);
        Map<UUID, PushPreferences> wanted = push.preferences(recipients);
        List<UUID> interested = recipients.stream().filter(id -> conversation.isGroup() ? wanted.get(id).groupMessages()
                : wanted.get(id).directMessages()).toList();
        push.send(interested.stream().filter(id -> wanted.get(id).showPreview()).toList(),
                messagePush(conversation, sender, conversation.isGroup() ? sender + ": " + text : text));
        push.send(interested.stream().filter(id -> !wanted.get(id).showPreview()).toList(),
                messagePush(conversation, sender, "New message"));
    }

    private static PushMessage messagePush(Conversation conversation, String sender, String body) {
        return new PushMessage("message", conversation.isGroup() ? conversation.getTitle() : sender, body,
                url(conversation.getOrganizationId(), conversation.getId()), "conversation:" + conversation.getId(),
                Duration.ofDays(1), true, null);
    }

    /** A notification can't keep ringing, so it is repeated until the call is answered or ends. */
    void ringing(CallView call) {
        afterCommit(() -> ring(call, true));
    }

    private void ring(CallView call, boolean first) {
        boolean stillRinging = first || calls.findById(call.id()).map(c -> c.getStatus() == CallStatus.RINGING).orElse(false);
        if (stillRinging) {
            aboutCall(call, callMessage("call", call,
                    call.kind() == CallKind.VIDEO ? "Incoming video call" : "Incoming voice call",
                    callProperties.ringTimeout()));
            later(ringInterval, () -> ring(call, false));
        }
    }

    /** Answered, declined or given up: devices stop showing it as ringing. */
    void ringingEnded(CallView call) {
        boolean missed = call.outcome() == CallOutcome.MISSED || call.outcome() == CallOutcome.CANCELED;
        afterCommit(() -> aboutCall(call, missed
                ? callMessage("call-missed", call, call.kind() == CallKind.VIDEO ? "Missed video call" : "Missed voice call",
                        Duration.ofDays(1))
                : callMessage("call-closed", call, "Call answered or declined", callProperties.ringTimeout())));
    }

    /** After the caller's transaction has committed: never let a failure here reach them. */
    private void aboutCall(CallView call, PushMessage message) {
        UUID callee = call.callee().id();
        later(Duration.ZERO, () -> {
            if (push.preferences(List.of(callee)).get(callee).calls()) {
                push.send(List.of(callee), message);
            }
        });
    }

    private static PushMessage callMessage(String type, CallView call, String body, Duration ttl) {
        return new PushMessage(type, call.caller().displayName(), body, url(call.organizationId(), call.conversationId()),
                "call:" + call.id(), ttl, true, call.id().toString().replace("-", ""));
    }

    /** A group call rings these people's devices, each until they join or decline. */
    void ringing(GroupCallView call, List<UUID> people) {
        afterCommit(() -> ring(call, people));
    }

    private void ring(GroupCallView call, List<UUID> people) {
        if (people.isEmpty()) {
            return;
        }
        sendAboutCall(people, groupCallMessage("call", call, call.starter().displayName()
                + (call.kind() == CallKind.VIDEO ? " started a video call" : " started a voice call"), callProperties.ringTimeout()));
        later(ringInterval, () -> ring(call, groupCallMembers.findByCallId(call.id()).stream()
                .filter(m -> m.is(GroupCallState.RINGING)).map(GroupCallMember::getUserId).toList()));
    }

    void ringingEnded(GroupCallView call, List<UUID> people, boolean missed) {
        if (!people.isEmpty()) {
            afterCommit(() -> sendAboutCall(people, missed
                    ? groupCallMessage("call-missed", call, call.kind() == CallKind.VIDEO ? "Missed group video call" : "Missed group voice call",
                            Duration.ofDays(1))
                    : groupCallMessage("call-closed", call, "Call answered or declined", callProperties.ringTimeout())));
        }
    }

    private void sendAboutCall(List<UUID> people, PushMessage message) {
        later(Duration.ZERO, () -> {
            Map<UUID, PushPreferences> wanted = push.preferences(people);
            push.send(people.stream().filter(id -> wanted.get(id).calls()).toList(), message);
        });
    }

    private static PushMessage groupCallMessage(String type, GroupCallView call, String body, Duration ttl) {
        return new PushMessage(type, call.title(), body, url(call.organizationId(), call.conversationId()),
                "group-call:" + call.id(), ttl, true, call.id().toString().replace("-", ""));
    }

    private static String url(UUID organizationId, UUID conversationId) {
        return "/app/" + organizationId + "/messages/" + conversationId;
    }

    private static String text(MessageView message) {
        if (message.body() != null && !message.body().isBlank()) {
            String line = message.body().strip().replaceAll("\\s+", " ");
            return line.codePointCount(0, line.length()) <= MAX_TEXT ? line
                    : line.substring(0, line.offsetByCodePoints(0, MAX_TEXT)) + "…";
        }
        List<AttachmentView> files = message.attachments();
        if (files.size() > 1) {
            return "Sent " + files.size() + " files";
        }
        return switch (files.get(0).kind()) {
            case IMAGE -> "Sent a photo";
            case VIDEO -> "Sent a video";
            case AUDIO -> files.get(0).durationMs() != null ? "Sent a voice message" : "Sent an audio file";
            case DOCUMENT -> "Sent a file: " + files.get(0).fileName();
        };
    }

    private void later(Duration delay, Runnable task) {
        if (timer.isShutdown()) {
            return;
        }
        timer.schedule(() -> {
            try {
                task.run();
            } catch (RuntimeException e) {
                log.warn("Could not prepare a notification: {}", e.getMessage());
            }
        }, delay.toMillis(), TimeUnit.MILLISECONDS);
    }

    private static void afterCommit(Runnable task) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                task.run();
            }
        });
    }

    private static ThreadFactory daemon(String prefix) {
        CustomizableThreadFactory factory = new CustomizableThreadFactory(prefix);
        factory.setDaemon(true);
        return factory;
    }

    @PreDestroy
    void stop() {
        timer.shutdownNow();
    }
}
