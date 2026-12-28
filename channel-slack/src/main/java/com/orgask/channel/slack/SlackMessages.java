package com.orgask.channel.slack;

import static com.orgask.channel.slack.SlackText.MAX_SECTION;
import static com.orgask.channel.slack.SlackText.escape;

import com.orgask.orchestration.notify.HumanTaskNotice;
import com.slack.api.model.block.ActionsBlock;
import com.slack.api.model.block.ContextBlock;
import com.slack.api.model.block.LayoutBlock;
import com.slack.api.model.block.SectionBlock;
import com.slack.api.model.block.composition.ConfirmationDialogObject;
import com.slack.api.model.block.composition.MarkdownTextObject;
import com.slack.api.model.block.composition.PlainTextObject;
import com.slack.api.model.block.element.ButtonElement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** The Block Kit messages OrgAsk posts (ADR-0020). Every user- or model-written string goes through {@link SlackText}. */
public final class SlackMessages {

    /** The action id of the button that opens the answer modal; its value is the request id. */
    public static final String ANSWER_ACTION = "orgask_answer";
    /** The action id of the button that opens the decline modal; its value is the request id. */
    public static final String DECLINE_ACTION = "orgask_decline";
    /** The action id of the button that opens the review modal (ADR-0022); its value is the request id. */
    public static final String REVIEW_ACTION = "orgask_review";
    /** The action id of the button that approves a held answer as it is; its value is the request id. */
    public static final String APPROVE_ACTION = "orgask_approve";
    /** The action id of the button that approves a hybrid node's draft as it is (ADR-0023); its value is the request id. */
    public static final String APPROVE_DRAFT_ACTION = "orgask_approve_draft";
    /** The action id of the button that opens the answer modal prefilled with the draft; its value is the request id. */
    public static final String EDIT_ACTION = "orgask_edit";
    public static final String APPROVE_ALL_ACTION = "orgask_approve_all";
    public static final String WITHHOLD_ALL_ACTION = "orgask_withhold_all";
    /** At most this many sections of a draft or notes in a DM; the rest is counted, not shown. */
    static final int MAX_DRAFT_SECTIONS = 10;
    /** At most this many sections of answer text, leaving room under Slack's 50 blocks per message. */
    static final int MAX_ANSWER_SECTIONS = 45;

    private SlackMessages() {}

    /** A question for the person who must answer it, with Answer and Decline buttons. */
    public static SlackMessage question(HumanTaskNotice notice) {
        return question(notice, Optional.empty(), Optional.empty());
    }

    /**
     * A question at a hybrid node (ADR-0023): with the agent's notes (L1), or saying why the agent couldn't draft.
     * The notes come from the person's own node's agent, so they are shown; they are context and never go up.
     */
    public static SlackMessage question(HumanTaskNotice notice, Optional<String> notes, Optional<String> agentCouldNotDraft) {
        String node = escape(notice.nodeTitle());
        List<LayoutBlock> blocks = new ArrayList<>();
        blocks.add(section(notice.reminder()
                ? "*Reminder:* a question at *" + node + "* is still waiting for your answer."
                : "*New question* for you at *" + node + "*:"));
        quoted(notice.question()).forEach(blocks::add);
        notes.ifPresent(text -> {
            blocks.add(section("*Notes from your node's agent* (for you; they don't go up):"));
            blocks.addAll(cut(text, "notes"));
        });
        agentCouldNotDraft.ifPresent(reason -> blocks.add(context("_Your node's agent couldn't draft an answer: "
                + escape(reason) + "_")));
        blocks.add(context("Please answer by " + date(notice.dueAt()) + "."));
        blocks.add(ActionsBlock.builder()
                .elements(List.of(
                        button(ANSWER_ACTION, "Answer", notice.requestId().toString(), "primary"),
                        button(DECLINE_ACTION, "Decline", notice.requestId().toString(), null)))
                .build());
        String text = (notice.reminder() ? "Reminder: question at " : "New question at ") + node + ": "
                + SlackText.chunks(notice.question(), 2000).stream().findFirst().orElse("");
        return new SlackMessage(text, blocks);
    }

    /**
     * A hybrid node's draft for its holder to approve (ADR-0023 §5): the question and the draft, with Approve (after a
     * confirmation), Edit and Decline. The draft comes from the person's own node's agent, so it is quoted.
     *
     * @param deadline when the draft goes up unreviewed if nobody acts; empty if the task has none
     */
    public static SlackMessage draft(HumanTaskNotice notice, String draft, Optional<Instant> deadline) {
        String node = escape(notice.nodeTitle());
        List<LayoutBlock> blocks = new ArrayList<>();
        blocks.add(section(notice.reminder()
                ? "*Reminder:* a draft at *" + node + "* is still waiting for you."
                : "*New draft* for you at *" + node + "*: your node's agent drafted the answer to this question."));
        quoted(notice.question()).forEach(blocks::add);
        blocks.add(section("*Draft:*"));
        blocks.addAll(cut(draft, "draft"));
        blocks.add(context("Please approve, edit or decline by " + date(notice.dueAt()) + "."
                + deadline.map(at -> " If nobody approves it by " + date(at)
                        + ", it goes up marked as not reviewed.").orElse("")));
        String request = notice.requestId().toString();
        ButtonElement approve = button(APPROVE_DRAFT_ACTION, "Approve", request, "primary");
        approve.setConfirm(ConfirmationDialogObject.builder()
                .title(plain("Approve the draft?"))
                .text(plain("The draft goes up as it is, with you as its approver."))
                .confirm(plain("Approve"))
                .deny(plain("Cancel"))
                .build());
        blocks.add(ActionsBlock.builder()
                .elements(List.of(approve, button(EDIT_ACTION, "Edit", request, null),
                        button(DECLINE_ACTION, "Decline", request, null)))
                .build());
        String text = (notice.reminder() ? "Reminder: draft at " : "New draft at ") + node + ": "
                + SlackText.chunks(notice.question(), 2000).stream().findFirst().orElse("");
        return new SlackMessage(text, blocks);
    }

    /** A draft or notes as sections, at most {@link #MAX_DRAFT_SECTIONS}, then how much was left out. */
    private static List<LayoutBlock> cut(String text, String what) {
        List<String> chunks = SlackText.chunks(text, MAX_SECTION);
        List<LayoutBlock> blocks = new ArrayList<>();
        chunks.stream().limit(MAX_DRAFT_SECTIONS).map(SlackMessages::section).forEach(blocks::add);
        if (chunks.size() > MAX_DRAFT_SECTIONS) {
            int omitted = chunks.subList(MAX_DRAFT_SECTIONS, chunks.size()).stream()
                    .mapToInt(SlackText::unescapedLength).sum();
            blocks.add(context("_The " + what + " was cut: " + omitted + " characters not shown; the web inbox shows "
                    + "all of it._"));
        }
        return blocks;
    }

    /**
     * A held answer waiting for this reviewer (ADR-0022): the question, how much is held, and the deadlines, with
     * Review and Approve. It never quotes a claim: what the reviewer may see is checked when they open it, and a DM
     * stays in Slack after access is gone.
     */
    public static SlackMessage review(HumanTaskNotice notice, ReviewSummary summary) {
        if (summary.toolData()) {
            return toolReview(notice, summary);
        }
        String node = escape(notice.nodeTitle());
        List<LayoutBlock> blocks = new ArrayList<>();
        blocks.add(section(notice.reminder()
                ? "*Reminder:* a review at *" + node + "* is still waiting for your decision."
                : "*New review* for you at *" + node + "*: the answers to this question disagree."));
        quoted(notice.question()).forEach(blocks::add);
        blocks.add(section(count(summary.conflicts(), "conflict") + ", " + count(summary.heldClaims(), "statement")
                + " held."));
        blocks.add(context("Please decide by " + date(notice.dueAt()) + ". If nobody decides by "
                + date(summary.windowEndsAt()) + ", " + ifNobodyDecides(summary.onTimeout()) + "."));
        String request = notice.requestId().toString();
        ButtonElement approve = button(APPROVE_ACTION, "Approve", request, null);
        approve.setConfirm(ConfirmationDialogObject.builder()
                .title(plain("Approve?"))
                .text(plain("The answer goes up as it is, with you as its approver."))
                .confirm(plain("Approve"))
                .deny(plain("Cancel"))
                .build());
        blocks.add(ActionsBlock.builder()
                .elements(List.of(button(REVIEW_ACTION, "Review", request, "primary"), approve))
                .build());
        String text = (notice.reminder() ? "Reminder: review at " : "New review at ") + node + ": "
                + SlackText.chunks(notice.question(), 2000).stream().findFirst().orElse("");
        return new SlackMessage(text, blocks);
    }

    /**
     * Statements the person's own agent based on data it fetched with their access (ADR-0025 §5): Approve all and
     * Withhold all, each after a confirmation, and Review, which opens the statements one by one (ADR-0025 §8d). Like
     * any review notice it quotes nothing: the data is shown only in the modal, checked when it opens.
     */
    private static SlackMessage toolReview(HumanTaskNotice notice, ReviewSummary summary) {
        String node = escape(notice.nodeTitle());
        List<LayoutBlock> blocks = new ArrayList<>();
        blocks.add(section(notice.reminder()
                ? "*Reminder:* your agent at *" + node + "* is still waiting for your decision."
                : "*New review* for you at *" + node + "*: your agent answered with data it fetched using your access."));
        quoted(notice.question()).forEach(blocks::add);
        blocks.add(section(count(summary.heldClaims(), "statement") + " based on that data "
                + (summary.heldClaims() == 1 ? "waits" : "wait") + " for you before going up."));
        blocks.add(context("Please decide by " + date(notice.dueAt()) + ". If you don't decide by "
                + date(summary.windowEndsAt()) + ", they are withheld and the rest goes up. Press Review to see the "
                + "data each statement rests on and decide them one by one."));
        String request = notice.requestId().toString();
        ButtonElement approve = button(APPROVE_ALL_ACTION, "Approve all", request, null);
        approve.setConfirm(ConfirmationDialogObject.builder()
                .title(plain("Approve all?"))
                .text(plain("Every statement goes up as it is, with you as its approver, and can be seen by "
                        + "whoever sees the answer."))
                .confirm(plain("Approve all"))
                .deny(plain("Cancel"))
                .build());
        ButtonElement withhold = button(WITHHOLD_ALL_ACTION, "Withhold all", request, null);
        withhold.setConfirm(ConfirmationDialogObject.builder()
                .title(plain("Withhold all?"))
                .text(plain("None of these statements go up; the asker sees that some were withheld."))
                .confirm(plain("Withhold all"))
                .deny(plain("Cancel"))
                .build());
        blocks.add(ActionsBlock.builder()
                .elements(List.of(button(REVIEW_ACTION, "Review", request, "primary"), approve, withhold)).build());
        String text = (notice.reminder() ? "Reminder: review at " : "New review at ") + node + ": "
                + SlackText.chunks(notice.question(), 2000).stream().findFirst().orElse("");
        return new SlackMessage(text, blocks);
    }

    /**
     * A request handed on from someone who didn't reply in time (#17), so its recipient knows why it reached them: the
     * person's name and when it was due, before the usual message. Their manager sees that; nobody else does.
     */
    public static SlackMessage escalatedFrom(SlackMessage message, String name, Instant dueAt) {
        List<LayoutBlock> blocks = new ArrayList<>();
        blocks.add(context("*Escalated to you:* " + escape(name) + " didn't reply by " + date(dueAt) + "."));
        blocks.addAll(message.blocks());
        return new SlackMessage("Escalated from " + escape(name) + ": " + message.text(), blocks);
    }

    /** The review message after it was decided: the question, and what happened instead of buttons. */
    public static SlackMessage reviewHandled(String nodeTitle, String question, String outcome) {
        String node = escape(nodeTitle);
        List<LayoutBlock> blocks = new ArrayList<>();
        blocks.add(section("Review at *" + node + "*:"));
        quoted(question).forEach(blocks::add);
        blocks.add(context("*" + escape(outcome) + "*"));
        return new SlackMessage(escape(outcome) + ": review at " + node, blocks);
    }

    private static String ifNobodyDecides(String onTimeout) {
        return switch (onTimeout) {
            case "release_marked" -> "it goes up marked as not reviewed";
            case "withhold_held" -> "the held statements are withheld and the rest goes up";
            case "withhold_all" -> "nothing goes up";
            default -> "its timeout action applies";
        };
    }

    private static String count(int n, String unit) {
        return n + " " + unit + (n == 1 ? "" : "s");
    }

    /** The question message after it was handled: the question, and a line saying what happened instead of buttons. */
    public static SlackMessage handled(String nodeTitle, String question, String outcome) {
        String node = escape(nodeTitle);
        List<LayoutBlock> blocks = new ArrayList<>();
        blocks.add(section("Question at *" + node + "*:"));
        quoted(question).forEach(blocks::add);
        blocks.add(context("*" + escape(outcome) + "*"));
        return new SlackMessage(escape(outcome) + ": question at " + node, blocks);
    }

    /** The asker's copy of their question, when asking failed. */
    public static SlackMessage askFailed(String nodeTitle, String question, String reason) {
        String node = escape(nodeTitle);
        List<LayoutBlock> blocks = new ArrayList<>();
        blocks.add(section("Could not ask at *" + node + "*: " + escape(reason)));
        quoted(question).forEach(blocks::add);
        return new SlackMessage("Could not ask at " + node, blocks);
    }

    /** The asker's copy of their question; its thread is where the answer arrives. */
    public static SlackMessage asked(String nodeTitle, String question) {
        String node = escape(nodeTitle);
        List<LayoutBlock> blocks = new ArrayList<>();
        blocks.add(section("You asked at *" + node + "*:"));
        quoted(question).forEach(blocks::add);
        blocks.add(context("The answer will arrive in this thread."));
        return new SlackMessage("You asked at " + node, blocks);
    }

    /** The outcome of a case and its final answer, as a reply in the question's thread. */
    public static SlackMessage result(String caseStatus, Optional<String> answer) {
        String heading = switch (caseStatus) {
            case "answered" -> "Here is the answer:";
            case "partially_answered" -> "Partial answer (not every node answered):";
            case "unanswered" -> "Nobody could answer your question.";
            case "cancelled" -> "Your question was cancelled.";
            case "failed" -> "Your question could not be answered.";
            default -> "Your question ended: " + escape(caseStatus);
        };
        List<LayoutBlock> blocks = new ArrayList<>();
        blocks.add(section("*" + heading + "*"));
        List<String> chunks = answer.map(text -> SlackText.chunks(text, MAX_SECTION)).orElse(List.of());
        chunks.stream().limit(MAX_ANSWER_SECTIONS).map(SlackMessages::section).forEach(blocks::add);
        if (chunks.size() > MAX_ANSWER_SECTIONS) {
            int omitted = chunks.subList(MAX_ANSWER_SECTIONS, chunks.size()).stream()
                    .mapToInt(SlackText::unescapedLength).sum();
            blocks.add(context("_The answer was cut: " + omitted + " characters not shown._"));
        }
        String text = heading + chunks.stream().findFirst()
                .map(first -> " " + SlackText.chunks(SlackText.unescape(first), MAX_SECTION - heading.length() - 1).getFirst())
                .orElse("");
        return new SlackMessage(text, blocks);
    }

    // ------------------------------------------------------------------ blocks

    private static List<SectionBlock> quoted(String text) {
        return SlackText.chunks(text, MAX_SECTION).stream().map(SlackMessages::section).toList();
    }

    private static SectionBlock section(String mrkdwn) {
        return SectionBlock.builder().text(markdown(mrkdwn)).build();
    }

    private static ContextBlock context(String mrkdwn) {
        return ContextBlock.builder().elements(List.of(markdown(mrkdwn))).build();
    }

    /** Verbatim: Slack does not auto-link URLs or channel names, or parse bare mentions, in this text. */
    private static MarkdownTextObject markdown(String mrkdwn) {
        return MarkdownTextObject.builder().text(mrkdwn).verbatim(true).build();
    }

    private static PlainTextObject plain(String text) {
        return PlainTextObject.builder().text(text).emoji(false).build();
    }

    private static ButtonElement button(String actionId, String label, String value, String style) {
        return ButtonElement.builder().actionId(actionId).value(value).style(style)
                .text(PlainTextObject.builder().text(label).emoji(false).build())
                .build();
    }

    /** Slack shows the date in the reader's own time zone; the fallback is UTC. */
    private static String date(Instant instant) {
        return "<!date^" + instant.getEpochSecond() + "^{date_short_pretty} at {time}|" + instant + ">";
    }
}
