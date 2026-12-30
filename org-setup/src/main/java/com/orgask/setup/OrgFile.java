package com.orgask.setup;

import com.orgask.core.Charter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** What an org file says (ADR-0027). {@code line} is where something starts, for messages about it. */
public record OrgFile(String company, List<Person> people, Optional<Model> model, Position top) {

    /** The charter of each position by its title, from the top down; empty ones too, which a file can have that isn't finished. */
    public Map<String, Charter> charters() {
        Map<String, Charter> charters = new LinkedHashMap<>();
        collect(top, charters);
        return charters;
    }

    private static void collect(Position position, Map<String, Charter> charters) {
        charters.put(position.title(), position.charter());
        position.reports().forEach(report -> collect(report, charters));
    }

    /** What a file starts with, before anybody is in it (ADR-0033). */
    public record Start(String company, Optional<Model> model) {}

    /**
     * @param email    empty only in a file that isn't finished
     * @param formerly the email this person had until now
     */
    public record Person(String name, String email, boolean admin, Optional<String> formerly, int line) {}

    /**
     * @param key     a reference such as {@code env:MODEL_API_KEY}, never the key
     * @param agents  the model that answers as the agents
     * @param routing the model that chooses whom to ask and merges answers; without one, rules do that
     */
    public record Model(String url, String key, Optional<String> agents, Optional<String> routing) {}

    /**
     * @param formerly the title this position had until now
     * @param charter  never without {@code answers}, except in a file that isn't finished
     * @param holder   the holder's email, or their name in a file where it's still missing; empty for a vacant position, or an
     *                 agent without a holder
     */
    public record Position(String title, Optional<String> formerly, Optional<String> holder, AnsweredBy answeredBy,
            Charter charter, List<Position> reports, int line) {

        /** In a file that isn't finished, a position can still lack one. */
        public boolean hasCharter() {
            return !charter.answers().isEmpty();
        }
    }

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
}
