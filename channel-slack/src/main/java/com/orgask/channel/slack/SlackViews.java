package com.orgask.channel.slack;

import static com.orgask.channel.slack.SlackText.MAX_SECTION;

import com.orgask.graph.GraphNode;
import com.slack.api.model.block.ContextBlock;
import com.slack.api.model.block.InputBlock;
import com.slack.api.model.block.LayoutBlock;
import com.slack.api.model.block.SectionBlock;
import com.slack.api.model.block.composition.MarkdownTextObject;
import com.slack.api.model.block.composition.OptionObject;
import com.slack.api.model.block.composition.PlainTextObject;
import com.slack.api.model.block.element.PlainTextInputElement;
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
    public static final String NODE = "node";
    public static final String QUESTION = "question";
    public static final String ANSWER = "answer";
    public static final String REASON = "reason";
    public static final String WITHIN = "within";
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
        return reply(ANSWER_CALLBACK, "Answer", "Send", ANSWER, "Your answer", metadata, nodeTitle, question);
    }

    /** Decline with a reason; {@code metadata} identifies the request and its DM. */
    public static View decline(String metadata, String nodeTitle, String question) {
        return reply(DECLINE_CALLBACK, "Decline", "Decline", REASON, "Why can't you answer?", metadata, nodeTitle,
                question);
    }

    /** A request that can no longer be answered. */
    public static View noLongerOpen() {
        return View.builder().type("modal").title(ViewTitle.builder().type("plain_text").text("OrgAsk").build())
                .close(ViewClose.builder().type("plain_text").text("Close").build())
                .blocks(List.of(SectionBlock.builder().text(markdown(SlackInteractions.NO_LONGER_OPEN)).build()))
                .build();
    }

    private static View reply(String callback, String title, String submit, String input, String label, String metadata,
            String nodeTitle, String question) {
        List<LayoutBlock> blocks = new ArrayList<>();
        blocks.add(SectionBlock.builder()
                .text(markdown("Question at *" + SlackText.escape(nodeTitle) + "*:")).build());
        SlackText.chunks(question, MAX_SECTION).stream().limit(5)
                .forEach(chunk -> blocks.add(SectionBlock.builder().text(markdown(chunk)).build()));
        blocks.add(InputBlock.builder().blockId(input).label(plain(label))
                .element(PlainTextInputElement.builder().actionId(input).multiline(true).maxLength(MAX_SECTION).build())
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
