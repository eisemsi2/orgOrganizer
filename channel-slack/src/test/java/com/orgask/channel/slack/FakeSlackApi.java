package com.orgask.channel.slack;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** An in-memory Slack for tests: members, and a record of every call made. */
final class FakeSlackApi implements SlackApi {

    final Map<String, SlackUser> members = new LinkedHashMap<>();
    final List<String> calls = new ArrayList<>();

    FakeSlackApi member(SlackUser user) {
        members.put(user.id(), user);
        return this;
    }

    @Override
    public Optional<SlackUser> user(String userId) {
        calls.add("users.info " + userId);
        return Optional.ofNullable(members.get(userId));
    }

    @Override
    public Optional<SlackUser> userByEmail(String email) {
        calls.add("users.lookupByEmail " + email);
        return members.values().stream().filter(u -> u.email().filter(email::equalsIgnoreCase).isPresent()).findFirst();
    }
}
