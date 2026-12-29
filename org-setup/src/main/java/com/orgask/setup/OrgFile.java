package com.orgask.setup;

import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** What an org file says (ADR-0027). {@code line} is where something starts, for messages about it. */
public record OrgFile(String company, List<Person> people, Optional<Model> model, Position top) {

    /** @param formerly the email this person had until now */
    public record Person(String name, String email, boolean admin, Optional<String> formerly, int line) {}

    /**
     * @param key     a reference such as {@code env:MODEL_API_KEY}, never the key
     * @param agents  the model that answers as the agents
     * @param routing the model that chooses whom to ask and merges answers; without one, rules do that
     */
    public record Model(String url, String key, Optional<String> agents, Optional<String> routing) {}

    /**
     * @param formerly the title this position had until now
     * @param holder   the holder's email; empty for a vacant position, or an agent without a holder
     */
    public record Position(String title, Optional<String> formerly, Optional<String> holder, AnsweredBy answeredBy,
            Charter charter, List<Position> reports, int line) {}

    public enum AnsweredBy {
        PERSON("person"), AGENT("agent"), AGENT_AND_PERSON("agent and person");

        private final String words;

        AnsweredBy(String words) {
            this.words = words;
        }

        @Override
        public String toString() {
            return words;
        }
    }

    public record Charter(String answers, Optional<String> leavesToOthers, Optional<String> knows) {

        /** What routers and agents read. */
        public String summary() {
            return Stream.of(Optional.of(answers), leavesToOthers.map("Leaves to others: "::concat),
                    knows.map("Knows: "::concat)).flatMap(Optional::stream).collect(Collectors.joining("\n"));
        }
    }
}
