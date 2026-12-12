package com.orgask.channel.slack;

import com.orgask.channel.slack.SlackInputs.AskCommand;
import com.orgask.channel.slack.SlackInputs.ButtonPress;
import com.orgask.channel.slack.SlackInputs.ModalSubmission;
import com.slack.api.app_backend.interactive_components.payload.BlockActionPayload;
import com.slack.api.app_backend.slash_commands.payload.SlashCommandPayload;
import com.slack.api.app_backend.views.payload.ViewSubmissionPayload;
import com.slack.api.model.view.ViewState;
import java.util.HashMap;
import java.util.Map;

/** Bolt's payloads to our inputs: the only place that knows where Slack puts each field. */
final class SlackPayloads {

    private SlackPayloads() {}

    static AskCommand ask(SlashCommandPayload payload) {
        return new AskCommand(payload.getTeamId(), payload.getUserId(), payload.getChannelId(), payload.getText(),
                payload.getTriggerId());
    }

    static ButtonPress button(BlockActionPayload payload) {
        BlockActionPayload.Action action = payload.getActions().getFirst();
        BlockActionPayload.Container container = payload.getContainer();
        return new ButtonPress(payload.getTeam().getId(), payload.getUser().getId(), action.getValue(),
                payload.getTriggerId(), container.getChannelId(), container.getMessageTs());
    }

    /** Each input block's value: the text typed, or the value of the selected option. Empty inputs are left out. */
    static ModalSubmission submission(ViewSubmissionPayload payload) {
        Map<String, String> values = new HashMap<>();
        Map<String, Map<String, ViewState.Value>> state = payload.getView().getState().getValues();
        state.forEach((blockId, actions) -> actions.values().stream().findFirst().ifPresent(value -> {
            if (value.getValue() != null) {
                values.put(blockId, value.getValue());
            } else if (value.getSelectedOption() != null && value.getSelectedOption().getValue() != null) {
                values.put(blockId, value.getSelectedOption().getValue());
            }
        }));
        return new ModalSubmission(payload.getTeam().getId(), payload.getUser().getId(),
                payload.getView().getCallbackId(), payload.getView().getPrivateMetadata(), values);
    }
}
