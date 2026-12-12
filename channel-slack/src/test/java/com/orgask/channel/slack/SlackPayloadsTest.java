package com.orgask.channel.slack;

import static org.assertj.core.api.Assertions.assertThat;

import com.slack.api.app_backend.interactive_components.payload.BlockActionPayload;
import com.slack.api.app_backend.slash_commands.payload.SlashCommandPayload;
import com.slack.api.app_backend.views.payload.ViewSubmissionPayload;
import com.slack.api.util.json.GsonFactory;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Where Slack puts each field. The JSON follows Slack's documented payload shapes for Socket Mode (slash command,
 * block_actions, view_submission), trimmed to the fields OrgAsk reads.
 */
class SlackPayloadsTest {

    @Test
    void aSlashCommand() {
        SlashCommandPayload payload = parse("""
                {"command": "/orgask", "text": "Is the checkout ready?", "team_id": "T0ACME", "user_id": "U1",
                 "channel_id": "C0GENERAL", "trigger_id": "13345224609.738474920.8088930838d88f008e0"}""",
                SlashCommandPayload.class);

        assertThat(SlackPayloads.ask(payload)).isEqualTo(new SlackInputs.AskCommand("T0ACME", "U1", "C0GENERAL",
                "Is the checkout ready?", "13345224609.738474920.8088930838d88f008e0"));
    }

    @Test
    void aButtonOnAQuestionDm() {
        BlockActionPayload payload = parse("""
                {"type": "block_actions", "team": {"id": "T0ACME", "domain": "acme"}, "user": {"id": "U1"},
                 "trigger_id": "trigger-2",
                 "container": {"type": "message", "message_ts": "1700000000.000100", "channel_id": "D0DM", "is_ephemeral": false},
                 "channel": {"id": "D0DM", "name": "directmessage"},
                 "actions": [{"type": "button", "action_id": "orgask_answer", "block_id": "b1",
                              "value": "01a2644c-35de-7736-840d-b54b8b526038", "action_ts": "1700000001.1"}]}""",
                BlockActionPayload.class);

        assertThat(SlackPayloads.button(payload)).isEqualTo(new SlackInputs.ButtonPress("T0ACME", "U1",
                "01a2644c-35de-7736-840d-b54b8b526038", "trigger-2", "D0DM", "1700000000.000100"));
    }

    @Test
    void aSubmittedModalWithATextInputAndASelect() {
        ViewSubmissionPayload payload = parse("""
                {"type": "view_submission", "team": {"id": "T0ACME"}, "user": {"id": "U1"},
                 "view": {"id": "V1", "type": "modal", "callback_id": "orgask_ask", "private_metadata": "meta",
                          "state": {"values": {
                              "node": {"node": {"type": "static_select",
                                                "selected_option": {"text": {"type": "plain_text", "text": "CEO"},
                                                                    "value": "01900000-0000-7000-8000-0000000000c1"}}},
                              "question": {"question": {"type": "plain_text_input", "value": "Ready?"}},
                              "unused": {"unused": {"type": "plain_text_input", "value": null}}}}}}""",
                ViewSubmissionPayload.class);

        assertThat(SlackPayloads.submission(payload)).isEqualTo(new SlackInputs.ModalSubmission("T0ACME", "U1",
                "orgask_ask", "meta", Map.of("node", "01900000-0000-7000-8000-0000000000c1", "question", "Ready?")));
    }

    private static <T> T parse(String json, Class<T> type) {
        return GsonFactory.createSnakeCase().fromJson(json, type);
    }
}
