package com.orgask.channel.slack;

import static com.orgask.channel.slack.SlackText.MAX_SECTION;

import com.orgask.graph.GraphNode;
import com.orgask.orchestration.ReviewView;
import com.slack.api.model.block.ContextBlock;
import com.slack.api.model.block.ContextBlockElement;
import com.slack.api.model.block.InputBlock;
import com.slack.api.model.block.LayoutBlock;
import com.slack.api.model.block.SectionBlock;
import com.slack.api.model.block.composition.MarkdownTextObject;
import com.slack.api.model.block.composition.OptionObject;
import com.slack.api.model.block.composition.PlainTextObject;
import com.slack.api.model.block.element.PlainTextInputElement;
import com.slack.api.model.block.element.RadioButtonsElement;
import com.slack.api.model.block.element.StaticSelectElement;
import com.slack.api.model.view.View;
import com.slack.api.model.view.ViewClose;
import com.slack.api.model.view.ViewSubmit;
import com.slack.api.model.view.ViewTitle;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/** The modals (ADR-0020). Block ids equal action ids, so a submission's values are keyed by block id. */
public final class SlackViews {

    public static final String ASK_CALLBACK = "orgask_ask";
    public static final String ANSWER_CALLBACK = "orgask_answer";
    public static final String DECLINE_CALLBACK = "orgask_decline";
    public static final String REVIEW_CALLBACK = "orgask_review";
    public static final String TOOL_REVIEW_CALLBACK = "orgask_tool_review";
    public static final String REWRITE = "rewrite";
    public static final String NODE = "node";
    public static final String QUESTION = "question";
    public static final String ANSWER = "answer";
    public static final String REASON = "reason";
    public static final String WITHIN = "within";
    /** At most this many claims in the review modal: two blocks each, well under Slack's 100 blocks per view. */
    static final int MAX_REVIEW_CLAIMS = 25;
    /** Held statements a tool review modal shows; each takes up to five blocks of Slack's 100 (ADR-0025 §8d). */
    static final int MAX_TOOL_REVIEW_CLAIMS = 10;
    /** Slack's limits: blocks in a modal, and elements in a context block. */
    static final int MAX_BLOCKS = 100;
    private static final int MAX_EVIDENCE_LINES = 10;
    /** Slack's limit for a context element's text. */
    private static final int MAX_CONTEXT = 2000;
    /** Slack shows at most 100 options in a static select. */
    static final int MAX_OPTIONS = 100;

    private SlackViews() {}

    /** The case timeouts an asker can choose in "Answer within" (ADR-0022 §6). */
    public static final List<Duration> WITHIN_CHOICES = List.of(Duration.ofHours(1), Duration.ofDays(1),
            Duration.ofDays(3), Duration.ofDays(7), Duration.ofDays(14), Duration.ofDays(30));

    /**
     * The ask modal, with the question pre-filled and an optional "Answer within". With several nodes the asker
     * picks one; with one, it is named and its id travels in the private metadata (and is checked again on submit).
     */
    public static View ask(List<GraphNode> nodes, String question, Duration defaultTimeout) {
        List<LayoutBlock> blocks = new ArrayList<>();
        String metadata = "";
        if (nodes.size() == 1) {
            blocks.add(SectionBlock.builder()
                    .text(markdown("Asking at *" + SlackText.escape(nodes.getFirst().title()) + "*")).build());
            metadata = nodes.getFirst().id().toString();
        } else {
            List<OptionObject> options = nodes.stream().limit(MAX_OPTIONS)
                    .map(node -> OptionObject.builder().text(plain(truncate(node.title(), 75))).value(node.id().toString()).build())
                    .toList();
            blocks.add(InputBlock.builder().blockId(NODE).label(plain("Ask at"))
                    .element(StaticSelectElement.builder().actionId(NODE).placeholder(plain("Choose a node"))
                            .options(options).build())
                    .build());
        }
        blocks.add(InputBlock.builder().blockId(QUESTION).label(plain("Question"))
                .element(PlainTextInputElement.builder().actionId(QUESTION).multiline(true).maxLength(MAX_SECTION)
                        .initialValue(truncate(question, MAX_SECTION)).build())
                .build());
        blocks.add(InputBlock.builder().blockId(WITHIN).label(plain("Answer within")).optional(true)
                .element(StaticSelectElement.builder().actionId(WITHIN)
                        .placeholder(plain("Default: " + duration(defaultTimeout)))
                        .options(WITHIN_CHOICES.stream()
                                .map(d -> OptionObject.builder().text(plain(duration(d))).value(d.toString()).build())
                                .toList())
                        .build())
                .build());
        return modal(ASK_CALLBACK, "Ask OrgAsk", "Ask", metadata, blocks);
    }

    /** "1 hour", "3 days", "90 minutes": the largest whole unit. */
    static String duration(Duration duration) {
        long minutes = duration.toMinutes();
        if (minutes % (24 * 60) == 0) {
            return plural(minutes / (24 * 60), "day");
        }
        if (minutes % 60 == 0) {
            return plural(minutes / 60, "hour");
        }
        return plural(minutes, "minute");
    }

    private static String plural(long count, String unit) {
        return count + " " + unit + (count == 1 ? "" : "s");
    }

    /** Write an answer; {@code metadata} identifies the request and its DM. */
    public static View answer(String metadata, String nodeTitle, String question) {
        return reply(ANSWER_CALLBACK, "Answer", "Send", ANSWER, "Your answer", metadata, nodeTitle, question, null,
                null);
    }

    /**
     * The answer modal prefilled with a hybrid node's draft (ADR-0023): what the person sends goes up as their answer,
     * so it is submitted like any answer. A draft longer than Slack's input allows starts empty instead.
     */
    public static View edit(String metadata, String nodeTitle, String question, String draft) {
        boolean fits = draft.length() <= MAX_SECTION;
        return reply(ANSWER_CALLBACK, "Edit the draft", "Send", ANSWER, "Your answer", metadata, nodeTitle, question,
                fits ? draft : null,
                fits ? null : "The draft is too long to edit here: write the answer, or edit it in the web inbox.");
    }

    /** Decline with a reason; {@code metadata} identifies the request and its DM. */
    public static View decline(String metadata, String nodeTitle, String question) {
        return reply(DECLINE_CALLBACK, "Decline", "Decline", REASON, "Why can't you answer?", metadata, nodeTitle,
                question, null, null);
    }

    /** A held answer as its reviewer may see it, with a field to write the answer (ADR-0022). */
    public static View review(String metadata, ReviewView review) {
        List<LayoutBlock> blocks = new ArrayList<>();
        blocks.add(SectionBlock.builder()
                .text(markdown("Question at *" + SlackText.escape(review.nodeTitle()) + "*:")).build());
        SlackText.chunks(review.question(), MAX_SECTION).stream().limit(5)
                .forEach(chunk -> blocks.add(SectionBlock.builder().text(markdown(chunk)).build()));
        // Held claims first: they're what the decision is about.
        List<ReviewView.Claim> claims = review.claims().stream()
                .sorted(java.util.Comparator.comparing(claim -> !claim.held())).toList();
        for (ReviewView.Claim claim : claims.subList(0, Math.min(claims.size(), MAX_REVIEW_CLAIMS))) {
            String lead = claim.confidence() != null
                    ? "⚠ *Conflict* (" + Math.round(claim.confidence() * 100) + "% sure): "
                    : "• ";
            String cut = " _… (cut: the web inbox shows all of it)_";
            List<String> chunks = SlackText.chunks(claim.text(), MAX_SECTION - lead.length() - cut.length());
            blocks.add(SectionBlock.builder()
                    .text(markdown(lead + chunks.getFirst() + (chunks.size() > 1 ? cut : ""))).build());
            blocks.add(ContextBlock.builder().elements(List.of(markdown(about(claim)))).build());
        }
        if (claims.size() > MAX_REVIEW_CLAIMS) {
            blocks.add(context("_" + (claims.size() - MAX_REVIEW_CLAIMS) + " more statements aren't shown here; "
                    + "the web inbox lists them all._"));
        }
        if (review.unseenClaims() > 0) {
            blocks.add(context(review.unseenClaims() == 1
                    ? "1 held statement isn't shown: you may not see the answer it comes from. It goes up unreviewed, with a note."
                    : review.unseenClaims() + " held statements aren't shown: you may not see the answers they come "
                            + "from. They go up unreviewed, with a note."));
        }
        if (review.claims().stream().noneMatch(ReviewView.Claim::held)) {
            blocks.add(context("There is nothing here for you to rewrite. Close this and press *Approve* to send it "
                    + "up marked as not reviewed, or let it escalate."));
            return View.builder().type("modal").callbackId(REVIEW_CALLBACK).privateMetadata(metadata)
                    .title(ViewTitle.builder().type("plain_text").text("Review").build())
                    .close(ViewClose.builder().type("plain_text").text("Close").build())
                    .blocks(blocks).build();
        }
        blocks.add(InputBlock.builder().blockId(REWRITE).label(plain("Write the answer"))
                .element(PlainTextInputElement.builder().actionId(REWRITE).multiline(true).maxLength(MAX_SECTION).build())
                .build());
        blocks.add(context("It replaces the held statements you see and goes up with your name on it. To send the "
                + "answer up as it is, close this and press *Approve*."));
        return modal(REVIEW_CALLBACK, "Review", "Send answer", metadata, blocks);
    }

    /** Where a claim comes from, its label, its categories, and whether the decision covers it. */
    private static String about(ReviewView.Claim claim) {
        List<String> parts = new ArrayList<>();
        if (!claim.sources().isEmpty()) {
            parts.add(SlackText.escape(String.join("; ", claim.sources())));
        }
        parts.add(SlackText.escape(claim.label()));
        if (!claim.categories().isEmpty()) {
            parts.add(SlackText.escape(String.join(", ", claim.categories())));
        }
        if (!claim.held()) {
            parts.add("not held: goes up as it is");
        }
        return String.join(" · ", parts);
    }

    /**
     * A tool-data review (ADR-0025 §8d), for the holder whose token fetched the data, built when they press Review.
     * Per group: its source and a choice for all its statements. Per held statement: its text, evidence and suggested
     * summary, a choice that overrides the group's, and a text for Rewrite. Then where it goes up to.
     *
     * <p>Statements, evidence and summaries come from tools or a model reading them, so they are plain text: Slack
     * shows them literally, with no mentions, links or formatting. Labels we write are escaped mrkdwn.
     *
     * <p>Over {@link #MAX_TOOL_REVIEW_CLAIMS} held statements don't fit a modal (100 blocks): it says to use the web
     * inbox, and the message's Approve all and Withhold all still work.
     */
    public static View toolReview(String metadata, ReviewView review) {
        List<ReviewView.Claim> held = review.claims().stream().filter(ReviewView.Claim::held).toList();
        List<LayoutBlock> blocks = new ArrayList<>();
        blocks.add(SectionBlock.builder()
                .text(markdown("Your agent at *" + SlackText.escape(review.nodeTitle()) + "* answered with data it "
                        + "fetched using your access:")).build());
        SlackText.chunks(review.question(), MAX_SECTION).stream().limit(2)
                .forEach(chunk -> blocks.add(SectionBlock.builder().text(markdown(chunk)).build()));
        if (held.size() > MAX_TOOL_REVIEW_CLAIMS) {
            return toolReviewTooBig(metadata, review, held.size());
        }
        if (review.goesUpTo() != null) {
            blocks.add(context(goesUpTo(review.goesUpTo())));
        }
        for (ReviewView.Group group : review.groups()) {
            List<ReviewView.Claim> claims = held.stream().filter(c -> group.id().equals(c.groupId())).toList();
            if (claims.isEmpty()) {
                continue;
            }
            blocks.add(SectionBlock.builder().text(markdown("*" + SlackText.escape(group.label()) + "*: "
                    + plural(claims.size(), "statement") + (group.withSummary() > 0
                            ? ", " + group.withSummary() + " with a suggested summary" : ""))).build());
            List<OptionObject> groupChoices = new ArrayList<>(List.of(option("Approve all", "approve")));
            if (group.withSummary() > 0) {
                groupChoices.add(option("Send summaries (the others are withheld)", "summary"));
            }
            groupChoices.add(option("Withhold all", "withhold"));
            blocks.add(InputBlock.builder().blockId("group:" + group.id()).optional(true)
                    .label(plain("For this group"))
                    .element(RadioButtonsElement.builder().actionId("group").options(groupChoices).build()).build());
            for (ReviewView.Claim claim : claims) {
                blocks.add(SectionBlock.builder().text(plain(truncate(claim.text(), MAX_SECTION))).build());
                // One context block per statement, at most 10 lines (Slack's limit per block), so the modal's size
                // depends on the number of statements only.
                if (!claim.evidence().isEmpty()) {
                    List<String> lines = new ArrayList<>(claim.evidence().stream().limit(MAX_EVIDENCE_LINES)
                            .map(evidence -> evidence.tool() + " · \u201c" + evidence.quote() + "\u201d").toList());
                    int more = claim.evidence().size() - lines.size();
                    if (more > 0) {
                        lines.set(lines.size() - 1, lines.getLast() + " \u2026 and " + more + " more in the web inbox");
                    }
                    blocks.add(ContextBlock.builder()
                            .elements(lines.stream().<ContextBlockElement>map(line -> plain(truncate(line, MAX_CONTEXT)))
                                    .toList()).build());
                }
                if (claim.summary() != null) {
                    blocks.add(ContextBlock.builder().elements(List.of(
                            plain(truncate("Suggested summary: " + claim.summary(), MAX_CONTEXT)))).build());
                }
                List<OptionObject> choices = new ArrayList<>(List.of(option("Approve", "approve")));
                if (claim.summary() != null) {
                    choices.add(option("Send summary", "summary"));
                }
                choices.add(option("Rewrite", "rewrite"));
                choices.add(option("Withhold", "withhold"));
                blocks.add(InputBlock.builder().blockId("claim:" + claim.claimId()).optional(true)
                        .label(plain("This statement (otherwise as its group)"))
                        .element(RadioButtonsElement.builder().actionId("claim").options(choices).build()).build());
                blocks.add(InputBlock.builder().blockId("text:" + claim.claimId()).optional(true)
                        .label(plain("Your version, for Rewrite"))
                        .element(PlainTextInputElement.builder().actionId("text").multiline(true)
                                .maxLength(MAX_SECTION).build()).build());
            }
        }
        long notHeld = review.claims().stream().filter(c -> !c.held()).count();
        if (notHeld > 0) {
            blocks.add(context(plural(notHeld, "other statement") + " from the charter go up as written."));
        }
        blocks.add(context("Statements you leave undecided, here and in their group, are withheld."));
        if (blocks.size() > MAX_BLOCKS) {
            // Not reachable with the caps above; Slack would refuse the whole modal, so point to the web inbox.
            return toolReviewTooBig(metadata, review, held.size());
        }
        return modal(TOOL_REVIEW_CALLBACK, "Review", "Decide", metadata, blocks);
    }

    private static View toolReviewTooBig(String metadata, ReviewView review, int held) {
        List<LayoutBlock> blocks = new ArrayList<>();
        blocks.add(SectionBlock.builder()
                .text(markdown("Your agent at *" + SlackText.escape(review.nodeTitle()) + "* answered with data it "
                        + "fetched using your access.")).build());
        blocks.add(context(held + " statements wait for you: too many to decide here. Decide them in the web inbox, "
                + "or close this and use *Approve all* or *Withhold all* on the message."));
        return View.builder().type("modal").callbackId(TOOL_REVIEW_CALLBACK).privateMetadata(metadata)
                .title(ViewTitle.builder().type("plain_text").text("Review").build())
                .close(ViewClose.builder().type("plain_text").text("Close").build())
                .blocks(blocks).build();
    }

    private static String goesUpTo(com.orgask.orchestration.GoesUpTo path) {
        List<String> steps = new ArrayList<>(path.positions().stream().map(SlackText::escape).toList());
        steps.add(SlackText.escape(path.asker()) + " (who asked)");
        return "Goes up to: " + String.join(" \u2192 ", steps) + ". " + SlackText.escape(path.note());
    }

    private static OptionObject option(String text, String value) {
        return OptionObject.builder().text(plain(text)).value(value).build();
    }

    /** A request that can no longer be answered. */
    public static View noLongerOpen() {
        return noLongerOpen(SlackInteractions.NO_LONGER_OPEN);
    }

    /** A request that can no longer be acted on, saying so. */
    public static View noLongerOpen(String text) {
        return View.builder().type("modal").title(ViewTitle.builder().type("plain_text").text("OrgAsk").build())
                .close(ViewClose.builder().type("plain_text").text("Close").build())
                .blocks(List.of(SectionBlock.builder().text(markdown(text)).build()))
                .build();
    }

    private static ContextBlock context(String mrkdwn) {
        return ContextBlock.builder().elements(List.of(markdown(mrkdwn))).build();
    }

    /**
     * @param initial the input's starting text (plain text, not escaped: Slack shows it as typed); null for none
     * @param note    a line under the question, or null
     */
    private static View reply(String callback, String title, String submit, String input, String label, String metadata,
            String nodeTitle, String question, String initial, String note) {
        List<LayoutBlock> blocks = new ArrayList<>();
        blocks.add(SectionBlock.builder()
                .text(markdown("Question at *" + SlackText.escape(nodeTitle) + "*:")).build());
        SlackText.chunks(question, MAX_SECTION).stream().limit(5)
                .forEach(chunk -> blocks.add(SectionBlock.builder().text(markdown(chunk)).build()));
        if (note != null) {
            blocks.add(context("_" + SlackText.escape(note) + "_"));
        }
        blocks.add(InputBlock.builder().blockId(input).label(plain(label))
                .element(PlainTextInputElement.builder().actionId(input).multiline(true).maxLength(MAX_SECTION)
                        .initialValue(initial).build())
                .build());
        blocks.add(ContextBlock.builder().elements(List.of(markdown("Your reply goes to whoever asked, with your name on it.")))
                .build());
        return modal(callback, title, submit, metadata, blocks);
    }

    private static View modal(String callback, String title, String submit, String metadata, List<LayoutBlock> blocks) {
        return View.builder().type("modal").callbackId(callback).privateMetadata(metadata)
                .title(ViewTitle.builder().type("plain_text").text(title).build())
                .submit(ViewSubmit.builder().type("plain_text").text(submit).build())
                .close(ViewClose.builder().type("plain_text").text("Cancel").build())
                .blocks(blocks)
                .build();
    }

    private static PlainTextObject plain(String text) {
        return PlainTextObject.builder().text(text).emoji(false).build();
    }

    private static MarkdownTextObject markdown(String mrkdwn) {
        return MarkdownTextObject.builder().text(mrkdwn).verbatim(true).build();
    }

    private static String truncate(String text, int max) {
        return text.length() <= max ? text : text.substring(0, max - 1) + "…";
    }
}
