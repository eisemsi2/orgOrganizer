package com.orgask.channel.slack;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.orgask.orchestration.Gap;
import com.orgask.orchestration.notify.CaseResultNotice;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** ADR-0020 AC9, AC14: the answer goes back to the asker's DM thread, once, and never into a shared channel. */
class SlackCaseResultNotifierIT {

    private final SlackFixture org = new SlackFixture();
    private final FakeSlackApi slack = new FakeSlackApi();
    private final SlackCaseResultNotifier notifier =
            new SlackCaseResultNotifier(SlackFixture.TRANSACTIONS, slack, org.workspace);

    @Test
    void theAnswerIsRepliedInTheQuestionsDmThreadOnlyOnce() {
        Map<String, String> ref = dm("D-U1");
        storeRef(ref);

        notifier.notify(notice("answered", "Alice is on call.", ref));
        notifier.notify(notice("answered", "Alice is on call.", refWithAnswer()));   // a retried activity

        assertThat(slack.posts).singleElement().satisfies(posted -> {
            assertThat(posted.ref().channel()).isEqualTo("D-U1");
            assertThat(posted.threadTs()).contains("1700000000.000100");
            assertThat(posted.message().text()).contains("Alice is on call.");
        });
        assertThat(storedRef()).containsEntry("answer_ts", slack.posts.getFirst().ref().ts());
    }

    @Test
    void aPartialAnswerEndsWithWhatItDoesNotCover() {   // ADR-0024
        Map<String, String> ref = dm("D-U1");
        storeRef(ref);

        notifier.notify(new CaseResultNotice(org.tenant.value(), org.caseId, org.user, "partially_answered",
                Optional.of("On track."), ref, List.of(new Gap("VP Sales", Gap.Reason.TIMED_OUT, ""))));

        assertThat(slack.posts).singleElement().satisfies(posted -> assertThat(posted.message().text())
                .contains("On track.").contains("Not covered:").contains("- VP Sales: no answer before the deadline"));
    }

    @Test
    void aFailedCaseSaysSo() {
        notifier.notify(notice("failed", null, dm("D-U1")));

        assertThat(slack.posts).singleElement()
                .satisfies(posted -> assertThat(posted.message().text()).containsIgnoringCase("could not be answered"));
    }

    @Test
    void nothingIsPostedOutsideADmOrForAnotherWorkspaceOrChannelTool() {
        Map<String, String> sharedChannel = new HashMap<>(dm("C0GENERAL"));
        Map<String, String> otherWorkspace = new HashMap<>(dm("D-U1"));
        otherWorkspace.put("team", "T0OTHER");
        Map<String, String> teams = new HashMap<>(dm("D-U1"));
        teams.put("provider", "teams");

        notifier.notify(notice("answered", "Confidential numbers.", sharedChannel));
        notifier.notify(notice("answered", "Confidential numbers.", otherWorkspace));
        notifier.notify(notice("answered", "Confidential numbers.", teams));

        assertThat(slack.posts).isEmpty();
    }

    @Test
    void aPermanentSlackErrorIsLoggedAndATransientOneRetried() {
        slack.failure = new SlackException(SlackException.Kind.PERMANENT, "slack: channel_not_found");
        notifier.notify(notice("answered", "A.", dm("D-U1")));

        slack.failure = new SlackException(SlackException.Kind.TRANSIENT, "slack: ratelimited");
        assertThatThrownBy(() -> notifier.notify(notice("answered", "A.", dm("D-U1"))))
                .isInstanceOf(SlackException.class);
    }

    // ------------------------------------------------------------------ helpers

    private Map<String, String> dm(String channel) {
        return Map.of("provider", "slack", "team", org.workspace, "channel", channel, "ts", "1700000000.000100");
    }

    private Map<String, String> refWithAnswer() {
        return storedRef();
    }

    private CaseResultNotice notice(String status, String answer, Map<String, String> ref) {
        return new CaseResultNotice(org.tenant.value(), org.caseId, org.user, status, Optional.ofNullable(answer), ref);
    }

    private void storeRef(Map<String, String> ref) {
        SlackFixture.TRANSACTIONS.runInTenant(org.tenant, tx -> tx.sql("""
                        update cases set channel_ref = jsonb_build_object('provider', ?::text, 'team', ?::text,
                                'channel', ?::text, 'ts', ?::text) where id = ?""")
                .params(ref.get("provider"), ref.get("team"), ref.get("channel"), ref.get("ts"), org.caseId)
                .update());
    }

    private Map<String, String> storedRef() {
        Map<String, String> ref = new HashMap<>();
        SlackFixture.TRANSACTIONS.runInTenant(org.tenant, tx -> tx.sql(
                        "select key, value from cases, jsonb_each_text(channel_ref) where id = ?")
                .param(org.caseId)
                .query((rs, row) -> ref.put(rs.getString("key"), rs.getString("value")))
                .list());
        return ref;
    }
}
