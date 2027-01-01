package com.orgask.channel.slack;

import com.slack.api.model.view.View;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** An in-memory Slack for tests: members, DM channels and posted messages, and a record of every call made. */
final class FakeSlackApi implements SlackApi {

    /** A message as posted or last updated. */
    record Posted(MessageRef ref, Optional<String> threadTs, SlackMessage message) {}

    final Map<String, SlackUser> members = new LinkedHashMap<>();
    final List<String> calls = new ArrayList<>();
    final List<Posted> posts = new ArrayList<>();
    final Map<MessageRef, SlackMessage> updates = new LinkedHashMap<>();
    /** When set, every call that writes to Slack throws it. */
    volatile SlackException failure;
    /** Runs before every lookup of a member. */
    Runnable beforeRead = () -> {};
    private int ts = 1000;

    FakeSlackApi member(SlackUser user) {
        members.put(user.id(), user);
        return this;
    }

    @Override
    public SlackWorkspace workspace() {
        return new SlackWorkspace("T0ACME", "Acme");
    }

    @Override
    public Optional<SlackUser> user(String userId) {
        calls.add("users.info " + userId);
        beforeRead.run();
        return Optional.ofNullable(members.get(userId));
    }

    @Override
    public Optional<SlackUser> userByEmail(String email) {
        calls.add("users.lookupByEmail " + email);
        beforeRead.run();
        return members.values().stream().filter(u -> u.email().filter(email::equalsIgnoreCase).isPresent()).findFirst();
    }

    @Override
    public synchronized String openDm(String userId) {
        calls.add("conversations.open " + userId);
        fail();
        return "D-" + userId;
    }

    @Override
    public synchronized MessageRef post(String channel, SlackMessage message, Optional<String> threadTs) {
        calls.add("chat.postMessage " + channel);
        fail();
        MessageRef ref = new MessageRef(channel, (ts++) + ".000100");
        posts.add(new Posted(ref, threadTs, message));
        return ref;
    }

    @Override
    public synchronized void update(MessageRef message, SlackMessage replacement) {
        calls.add("chat.update " + message.channel());
        fail();
        updates.put(message, replacement);
    }

    final List<View> modals = new ArrayList<>();

    @Override
    public synchronized void openModal(String triggerId, View view) {
        calls.add("views.open " + triggerId);
        fail();
        modals.add(view);
    }

    synchronized List<Posted> postsTo(String channel) {
        return posts.stream().filter(p -> p.ref().channel().equals(channel)).toList();
    }

    private void fail() {
        if (failure != null) {
            throw failure;
        }
    }
}
