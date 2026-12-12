package com.orgask.channel.slack;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** What OrgAsk needs from Slack's payloads, independent of Bolt's types (the Bolt glue fills these in). */
public final class SlackInputs {

    private SlackInputs() {}

    /** {@code /orgask <text>}, typed in {@code channelId}. */
    public record AskCommand(String teamId, String userId, String channelId, String text, String triggerId) {
        public AskCommand {
            Objects.requireNonNull(teamId, "teamId");
            Objects.requireNonNull(userId, "userId");
            text = text == null ? "" : text;
        }
    }

    /** An Answer or Decline button on a question DM; {@code value} is the request id. */
    public record ButtonPress(String teamId, String userId, String value, String triggerId, String channelId,
            String messageTs) {
        public ButtonPress {
            Objects.requireNonNull(teamId, "teamId");
            Objects.requireNonNull(userId, "userId");
        }
    }

    /** A submitted modal: its callback id, private metadata, and the value of each input block by block id. */
    public record ModalSubmission(String teamId, String userId, String callbackId, String privateMetadata,
            Map<String, String> values) {
        public ModalSubmission {
            Objects.requireNonNull(teamId, "teamId");
            Objects.requireNonNull(userId, "userId");
            values = Map.copyOf(values);
        }

        public Optional<String> value(String blockId) {
            return Optional.ofNullable(values.get(blockId)).map(String::strip).filter(v -> !v.isEmpty());
        }
    }
}
