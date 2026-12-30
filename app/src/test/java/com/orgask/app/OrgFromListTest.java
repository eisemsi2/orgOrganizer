package com.orgask.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.orgask.llm.LlmClient;
import com.orgask.llm.LlmRequest;
import com.orgask.llm.LlmResult;
import com.orgask.llm.TokenUsage;
import com.orgask.setup.OrgFileReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** ADR-0033: from a list to a file, through the command that charters.sh calls. */
class OrgFromListTest {

    private static final String START = """
            company: Käse & Co
            model:
              url: https://llm.acme.test/v1
              key: env:MODEL_API_KEY
              agents: big
              routing: muse-ember-1.1
            """;
    private static final Map<String, String> KEY = Map.of("MODEL_API_KEY", "k");

    private final List<LlmRequest> requests = new ArrayList<>();
    private List<Map<String, Object>> positions = List.of(
            Map.of("number", 1, "title", "Chefin", "holder", "Ute Größe", "email", "EMAIL-1", "answeredBy", "person", "reportsTo", 0,
                    "reportsToIsSaid", true, "about", List.of()),
            Map.of("number", 2, "title", "Laden", "holder", "Jan", "email", "", "answeredBy", "person", "reportsTo", 1, "reportsToIsSaid", false,
                    "about", List.of()),
            Map.of("number", 3, "title", "Kasse", "holder", "", "email", "", "answeredBy", "agent", "reportsTo", 2, "reportsToIsSaid", true,
                    "about", List.of("Preise")));
    private String printed;
    private String messages;

    @Test
    void itSaysWhatWillBeSentBeforeAnythingIs() {
        assertThat(run(START, KEY, "charters", "org")).isZero();

        assertThat(printed).isEqualTo("Everything you paste goes to your model provider, llm.acme.test, except email addresses. "
                + "Leave out what it shouldn't get, such as phone numbers or birthdays. It costs less than 1 cent.\n");
        assertThat(requests).isEmpty();

        assertThat(run(START, Map.of(), "charters", "org")).isEqualTo(1);
        assertThat(printed).as("a missing key is better known before somebody pastes a list").contains("MODEL_API_KEY isn't set");
    }

    @Test
    void theListBecomesAFile() {
        assertThat(run(START, KEY, "charters", "org", base64("Ute Größe ute@kaese.test Chefin, Jan Laden, darunter Kasse: Agent, Preise"), base64("stimmt so"))).isZero();

        assertThat(printed).isEqualTo("""
                company: Käse & Co

                people:
                  ute-größe: { name: Ute Größe, email: ute@kaese.test }
                  jan: { name: Jan, email: }

                model:
                  url: https://llm.acme.test/v1
                  key: env:MODEL_API_KEY
                  agents: big
                  routing: muse-ember-1.1

                org:
                  title: Chefin
                  held by: ute-größe
                  reports:
                    - title: Laden
                      held by: jan
                      reports:
                        - title: Kasse
                          answered by: agent
                          answers: Preise
                """);
        assertThat(messages).startsWith("Reading your list ...\n").contains("3 positions, 2 people\n", "Laden      Jan", "From your words:\n", "+ Preise\n")
                .as("Chefin and Laden are asked for next").doesNotContain("Still without a charter", "Preise (Kasse)");
        assertThat(requests.getFirst().input()).contains("<correction>stimmt so</correction>").doesNotContain("@");
    }

    @Test
    void withoutWordsAboutTheWorkNoCharterIsWritten() {
        positions = List.of(positions.getFirst());

        assertThat(run(START, KEY, "charters", "org", base64("Ute Größe ute@kaese.test Chefin"))).isZero();

        assertThat(requests).hasSize(1);
        assertThat(messages).doesNotContain("From your words");
        assertThat(OrgFileReader.readUnfinished(printed).top().hasCharter()).isFalse();
    }

    @Test
    void whatWasNotReadIsNotAFile() {
        positions = List.of();

        assertThat(run(START, KEY, "charters", "org", base64("hello"))).isEqualTo(1);
        assertThat(printed).isEmpty();
        assertThat(messages).contains("There is no position in this list.");

        assertThat(run(START.replace("  routing: muse-ember-1.1\n", ""), KEY, "charters", "org", base64("x"))).isEqualTo(1);
        assertThat(messages).contains("names no model that chooses whom to ask");
        assertThat(run("company: X\n", KEY, "charters", "org", base64("x"))).isEqualTo(1);
        assertThat(run(START, KEY, "charters", "org", "not base64!")).isEqualTo(2);
        assertThat(run(START, KEY, "charters", "org", Base64.getEncoder().encodeToString("Käse".getBytes(StandardCharsets.ISO_8859_1)))).isEqualTo(1);
        assertThat(messages).contains("aren't in UTF-8");
    }

    @Test
    void missingAddressesAreListedAndAdded() {
        run(START, KEY, "charters", "org", base64("Ute Größe ute@kaese.test Chefin, Jan Laden, darunter Kasse: Agent, Preise"));
        String file = printed;

        assertThat(run(file, Map.of(), "charters", "emails")).isZero();
        assertThat(printed).isEqualTo("Jan\n");
        assertThat(run(file, Map.of(), "charters", "emails", base64("jan@kaese.test"))).isZero();
        assertThat(printed).isEqualTo(file.replace("name: Jan, email: }", "name: Jan, email: jan@kaese.test }"));
        assertThat(messages).isEmpty();

        assertThat(run(file, Map.of(), "charters", "emails", base64("jan"))).isEqualTo(1);
        assertThat(messages).contains("'jan' isn't an email address");
        assertThat(run(file, Map.of(), "charters", "emails", base64("a@x.test"), base64("b@x.test"))).isEqualTo(1);
        assertThat(messages).contains("The file has changed");
    }

    @Test
    void whoeverOnlyLeadsOthersGetsACharterWithoutAWord() {
        run(START, KEY, "charters", "org", base64("Ute Größe ute@kaese.test Chefin, Jan Laden, darunter Kasse: Agent, Preise"));
        String file = printed;
        requests.clear();

        assertThat(run(file, KEY, "charters", "draft", "", "")).isZero();

        assertThat(printed).isEqualTo(file.replace("      held by: jan\n", "      held by: jan\n      answers: Preise (Kasse)\n"));
        assertThat(messages).as("the top has to say something itself").contains("Still without a charter, because nobody said what they answer: Chefin.");
        assertThat(requests).as("there is nothing to sort").isEmpty();
    }

    @Test
    void chartersAreReviewedWithoutAddresses() {
        run(START, KEY, "charters", "org", base64("Ute Größe ute@kaese.test Chefin, Jan Laden, darunter Kasse: Agent, Preise"));
        String file = printed;

        assertThat(run(file, KEY, "charters", "estimate")).isZero();
        assertThat(printed).contains("2 positions have no charter yet.");
        assertThat(run(file, Map.of(), "charters", "missing")).isZero();
        assertThat(printed).as("by name, as long as there is no address").isEqualTo("Chefin (Ute Größe)\nLaden (Jan)\n");
        assertThat(run(file, KEY, "charters", "draft", base64("alles"), base64("Käse"))).isZero();
        assertThat(printed).as("then a manager also names what is below").contains("answers: alles\n", "answers: Käse, Preise (Kasse)\n");
        assertThat(run(printed, KEY, "charters", "review")).isZero();
    }

    private int run(String yaml, Map<String, String> environment, String... args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream said = new ByteArrayOutputStream();
        int exit = ChartersCommand.run(List.of(args), new ByteArrayInputStream(yaml.getBytes(StandardCharsets.UTF_8)),
                new PrintStream(out, true, StandardCharsets.UTF_8), new PrintStream(said, true, StandardCharsets.UTF_8), environment::get,
                endpoint -> (LlmClient) this::answer);
        printed = out.toString(StandardCharsets.UTF_8);
        messages = said.toString(StandardCharsets.UTF_8);
        return exit;
    }

    private synchronized LlmResult answer(LlmRequest request) {
        requests.add(request);
        String input = request.input();
        return new LlmResult(switch (request.output().name()) {
            case "org_positions" -> Map.of("positions", positions);
            case "charter_parts" -> Map.of("topics", List.of(input.replaceAll("(?s).*<said>|</said>.*", "")), "facts", List.of(), "leavesToOthers", List.of());
            case "test_questions" -> Map.of("questions", List.of("Was kostet das?"));
            case "routing_decision" -> Stream.of("Kasse", "Laden").filter(title -> input.contains("title=\"" + title + "\"")).findFirst()
                    .<Map<String, Object>>map(title -> Map.of("action", "decline", "targets", List.of(), "reason", "r", "notAsked", List.of())).orElseThrow();
            case "has_answer" -> Map.of("hasAnswer", true);
            case "contradictions" -> Map.of("contradictions", List.of());
            default -> throw new AssertionError(request.output().name());
        }, request.model(), new TokenUsage(10, 1, 0));
    }

    private static String base64(String text) {
        return Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }
}
