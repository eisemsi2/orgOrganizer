package com.orgask.channel.slack;

import com.orgask.channel.slack.SlackInputs.ModalSubmission;
import com.slack.api.bolt.App;
import com.slack.api.bolt.AppConfig;
import com.slack.api.bolt.context.builtin.ViewSubmissionContext;
import com.slack.api.bolt.jakarta_socket_mode.SocketModeApp;
import com.slack.api.bolt.response.Response;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;

/**
 * The Socket Mode connection (ADR-0020): OrgAsk connects out to Slack, so no public URL is needed. Bolt hands each
 * interaction to {@link SlackInteractions} and sends its acknowledgement back within Slack's 3 seconds.
 */
public final class SlackChannel implements AutoCloseable {

    /** The slash command in the shipped manifest ({@code slack/manifest.yaml}). */
    public static final String COMMAND = "/orgask";

    private final SlackToken appToken;
    private final SlackToken botToken;
    private final SlackInteractions interactions;
    private SocketModeApp socket;

    public SlackChannel(SlackToken appToken, SlackToken botToken, SlackInteractions interactions) {
        this.appToken = Objects.requireNonNull(appToken, "appToken");
        this.botToken = Objects.requireNonNull(botToken, "botToken");
        this.interactions = Objects.requireNonNull(interactions, "interactions");
    }

    /** Connects to Slack; fails if the tokens are rejected. */
    public synchronized void start() {
        if (socket != null) {
            return;
        }
        App app = new App(AppConfig.builder().singleTeamBotToken(botToken.value()).build());
        app.command(COMMAND, (request, context) -> {
            Optional<String> reply = interactions.onAsk(SlackPayloads.ask(request.getPayload()));
            return reply.map(context::ack).orElseGet(context::ack);
        });
        app.blockAction(SlackMessages.ANSWER_ACTION, (request, context) -> {
            interactions.onButton(SlackPayloads.button(request.getPayload()), false);
            return context.ack();
        });
        app.blockAction(SlackMessages.DECLINE_ACTION, (request, context) -> {
            interactions.onButton(SlackPayloads.button(request.getPayload()), true);
            return context.ack();
        });
        app.blockAction(SlackMessages.REVIEW_ACTION, (request, context) -> {
            interactions.onReviewButton(SlackPayloads.button(request.getPayload()));
            return context.ack();
        });
        app.blockAction(SlackMessages.APPROVE_ACTION, (request, context) -> {
            interactions.onApproveButton(SlackPayloads.button(request.getPayload()));
            return context.ack();
        });
        app.blockAction(SlackMessages.APPROVE_ALL_ACTION, (request, context) -> {
            interactions.onDecideAllButton(SlackPayloads.button(request.getPayload()), "approve");
            return context.ack();
        });
        app.blockAction(SlackMessages.WITHHOLD_ALL_ACTION, (request, context) -> {
            interactions.onDecideAllButton(SlackPayloads.button(request.getPayload()), "withhold");
            return context.ack();
        });
        app.blockAction(SlackMessages.EDIT_ACTION, (request, context) -> {
            interactions.onEditButton(SlackPayloads.button(request.getPayload()));
            return context.ack();
        });
        app.blockAction(SlackMessages.APPROVE_DRAFT_ACTION, (request, context) -> {
            interactions.onApproveDraftButton(SlackPayloads.button(request.getPayload()));
            return context.ack();
        });
        app.viewSubmission(SlackViews.REVIEW_CALLBACK, (request, context) ->
                ack(context, interactions::onReviewSubmitted, SlackPayloads.submission(request.getPayload())));
        app.viewSubmission(SlackViews.TOOL_REVIEW_CALLBACK, (request, context) ->
                ack(context, interactions::onToolReviewSubmitted, SlackPayloads.submission(request.getPayload())));
        app.viewSubmission(SlackViews.ASK_CALLBACK, (request, context) ->
                ack(context, interactions::onAskSubmitted, SlackPayloads.submission(request.getPayload())));
        for (String callback : new String[] {SlackViews.ANSWER_CALLBACK, SlackViews.DECLINE_CALLBACK}) {
            app.viewSubmission(callback, (request, context) ->
                    ack(context, interactions::onReplySubmitted, SlackPayloads.submission(request.getPayload())));
        }
        try {
            socket = new SocketModeApp(appToken.value(), app);
            socket.startAsync();
        } catch (Exception e) {
            socket = null;
            throw new IllegalStateException("could not connect to Slack in Socket Mode: " + e.getClass().getSimpleName(), e);
        }
    }

    /** Closes the modal, or shows field errors in it. */
    private static Response ack(ViewSubmissionContext context, Function<ModalSubmission, Map<String, String>> handler,
            ModalSubmission submission) {
        Map<String, String> errors = handler.apply(submission);
        return errors.isEmpty() ? context.ack() : context.ack(r -> r.responseAction("errors").errors(errors));
    }

    @Override
    public synchronized void close() {
        if (socket == null) {
            return;
        }
        try {
            socket.close();
        } catch (Exception e) {
            // shutting down: nothing useful to do
        } finally {
            socket = null;
        }
    }
}
