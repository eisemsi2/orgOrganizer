package com.orgask.setup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.orgask.core.Charter;
import com.orgask.setup.OrgFile.AnsweredBy;
import com.orgask.setup.OrgFile.Position;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class OrgFileReaderTest {

    /** A small correct file; tests change one line of it. */
    static final String SMALL = """
            company: Acme
            people:
              maya: { name: Maya, email: maya@acme.test }
              sam: { name: Sam, email: sam@acme.test }
            model:
              url: https://models.test/v1
              key: env:MODEL_API_KEY
              agents: big
            org:
              title: CEO
              held by: maya
              answers: strategy
              reports:
                - title: Sales
                  held by: sam
                  answers: customers
                - title: Bot
                  answered by: agent
                  answers: outages
            """;

    @Test
    void theExampleThatWeShipIsCorrect() throws Exception {
        OrgFile file = OrgFileReader.read(Files.readString(Path.of("../deploy/org.example.yaml")));

        assertThat(file.company()).isEqualTo("Acme");
        assertThat(file.people()).extracting(OrgFile.Person::email)
                .containsExactly("maya@acme.test", "sam@acme.test", "priya@acme.test", "carol@acme.test");
        assertThat(file.people()).extracting(OrgFile.Person::admin).containsExactly(true, false, false, false);
        assertThat(file.model().orElseThrow().key()).isEqualTo("env:MODEL_API_KEY");
        assertThat(file.model().orElseThrow().routing()).contains("muse-ember-1.1");
        assertThat(file.top().title()).isEqualTo("CEO");
        Position engineering = file.top().reports().get(1);
        assertThat(engineering.holder()).contains("priya@acme.test");
        assertThat(engineering.answeredBy()).isEqualTo(AnsweredBy.PERSON);
        Position bot = engineering.reports().get(1);
        assertThat(bot.holder()).contains("priya@acme.test");
        assertThat(bot.answeredBy()).as("people copy this: a person approves").isEqualTo(AnsweredBy.AGENT_AND_PERSON);
        assertThat(engineering.charter().summary()).isEqualTo("""
                delivery, architecture, on-call, hiring engineers
                Leaves to others: budget (CEO), prices (VP Sales)""");
        assertThat(bot.charter().summary()).startsWith("outages,").contains("\nKnows: Primary this week is Alice")
                .endsWith("took 20 minutes.");
    }

    @Test
    void allMistakesAreListedTogetherWithTheirLines() {
        String file = SMALL.replace("email: sam@acme.test", "email: maya@acme.test")
                .replace("held by: sam", "held by: bob")
                .replace("answers: outages", "anwsers: outages")
                .replace("title: Bot", "title: sales");

        assertThat(mistakes(file)).containsExactly(
                "line 4: maya@acme.test is used twice",
                "line 15: bob isn't one of the people",
                "line 17: the title sales is used twice (line 14)",
                "line 17: sales has no charter: say what it answers",
                "line 19: unknown word 'anwsers'. Did you mean 'answers'?");
    }

    @Test
    void whoAnswersMustBeClear() {
        assertThat(mistakes(SMALL.replace("      held by: sam\n", "")))
                .containsExactly("line 14: nobody answers for Sales: add 'held by', or 'answered by: agent'");
        assertThat(mistakes(SMALL.replace("answered by: agent", "answered by: robot")))
                .containsExactly("line 18: 'answered by' is person, agent, or agent and person");
        assertThat(OrgFileReader.read(SMALL.replace("held by: sam", "held by: nobody")).top().reports().getFirst().holder())
                .isEmpty();
        assertThat(mistakes(SMALL.replace("answered by: agent", "answered by: agent and person")))
                .containsExactly("line 17: nobody answers for Bot: add 'held by', or 'answered by: agent'");
    }

    @ParameterizedTest
    @ValueSource(strings = {"sk-very-secret", "env:ORGASK_DB_PASSWORD", "env:SLACK_BOT_TOKEN", "env:SPICEDB_DB_PASSWORD",
        "env:TEMPORAL_DB_PASSWORD", "env:1KEY", "file:/etc/passwd"})
    void aKeyIsAReferenceToAKeyOfYours(String key) {
        assertThat(mistakes(SMALL.replace("env:MODEL_API_KEY", key))).singleElement().asString()
                .startsWith("line 7: ").contains("env:MODEL_API_KEY").doesNotContain("sk-very-secret");
    }

    @Test
    void theModelNeedsAnAddress() {
        assertThat(mistakes(SMALL.replace("https://models.test/v1", "models.test"))).singleElement().asString()
                .startsWith("line 6: ").contains("https://");
        assertThat(mistakes(SMALL.replace("https://models.test/v1", "https://me:secret@models.test/v1")))
                .singleElement().asString().startsWith("line 6: ").doesNotContain("secret@");
    }

    @Test
    void aWordCanBeThereOnlyOnce() {   // YAML would silently take the last one
        assertThat(mistakes(SMALL.replace("      answers: customers\n", "      answers: customers\n      answers: prices\n")))
                .containsExactly("line 17: 'answers' is there twice");
    }

    @Test
    void whatIsMissingIsNamed() {
        assertThat(mistakes("people:\n  maya: { name: Maya }\n")).containsExactly(
                "the file has no 'company'", "the file has no 'org'", "line 2: maya has no 'email'");
        assertThat(mistakes("")).containsExactly("the file is empty");
        assertThat(mistakes(SMALL.replace("title: Sales", "title:"))).containsExactly("line 14: a position has no 'title'");
    }

    @Test
    void anUnfinishedFileMayLackChartersAndAddressesAndNothingElse() {
        String unfinished = SMALL.replace("      answers: customers\n", "      answers:\n      knows: The shop opens at 9.\n");

        assertThat(mistakes(unfinished)).containsExactly("line 14: Sales has no charter: say what it answers");
        OrgFile file = OrgFileReader.readUnfinished(unfinished);
        assertThat(file.top().hasCharter()).isTrue();
        assertThat(file.top().reports().getFirst().hasCharter()).isFalse();
        assertThat(file.top().reports().getFirst().charter())
                .isEqualTo(new Charter("", Optional.empty(), Optional.of("The shop opens at 9.")));
        assertThatThrownBy(() -> OrgFileReader.readUnfinished(unfinished.replace("title: Sales", "titel: Sales")))
                .isInstanceOf(OrgFileException.class).hasMessageContaining("Did you mean 'title'?").hasMessageNotContaining("charter");
    }

    @Test
    void chartersCanBeReviewedWithoutAddresses() {
        String unfinished = SMALL.replace("name: Sam, email: sam@acme.test", "name: Sam, email: ").replace("name: Maya, email: maya@acme.test", "name: Maya");

        assertThat(mistakes(unfinished)).containsExactly("line 3: maya has no 'email'", "line 4: sam has no 'email'");
        OrgFile file = OrgFileReader.readForCharters(unfinished);
        assertThat(file.people()).extracting(OrgFile.Person::email).containsExactly("", "");
        assertThat(file.top().reports().getFirst().holder()).as("the name, until there is an address").contains("Sam");
        assertThatThrownBy(() -> OrgFileReader.readForCharters(unfinished.replace("      answers: customers\n", "")))
                .hasMessageContaining("Sales has no charter").hasMessageNotContaining("email");
        assertThatThrownBy(() -> OrgFileReader.readForCharters(unfinished.replace("name: Maya", "name: Maya, email: maya")))
                .hasMessageContaining("'maya' isn't an email address");
    }

    @Test
    void aFileStartsWithTheCompanyAndTheModel() {
        OrgFile.Start start = OrgFileReader.readStart(SMALL.substring(0, SMALL.indexOf("org:")).replaceAll("(?s)people:.*model:", "model:"));

        assertThat(start.company()).isEqualTo("Acme");
        assertThat(start.model()).map(OrgFile.Model::key).contains("env:MODEL_API_KEY");
        assertThatThrownBy(() -> OrgFileReader.readStart(SMALL)).hasMessageContaining("unknown word 'org'");
        assertThatThrownBy(() -> OrgFileReader.readStart("company:\nmodel: { url: x, key: sk-1 }")).hasMessageContaining("no 'company'")
                .hasMessageContaining("'key' must name your key in .env").hasMessageNotContaining("sk-1");
    }

    @Test
    void whatYamlCannotReadIsExplained() {
        assertThat(mistakes(SMALL.replace("answers: customers", "answers: customers: all of them"))).singleElement()
                .asString().startsWith("line 16: ").contains("quotes");
    }

    @Test
    void aListWhereATextBelongsIsAMistake() {
        assertThat(mistakes(SMALL.replace("answers: customers", "answers: [customers, prices]")))
                .containsExactly("line 16: 'answers' must be one text");
        assertThat(mistakes(SMALL.replace("company: Acme", "company: Acme\norg: CEO"))).isNotEmpty();
    }

    @Test
    void aFileThatRepeatsItselfByReferenceIsRefused() {
        String loop = SMALL.replace("    - title: Sales\n", "    - &sales\n      title: Sales\n")
                .replace("      answers: customers\n", "      answers: customers\n      reports: [*sales]\n");

        assertThat(mistakes(loop)).singleElement().asString().contains("the same position is there twice");
    }

    @Test
    void numbersAreTextsToo() {
        assertThat(OrgFileReader.read(SMALL.replace("title: Sales", "title: 2027")).top().reports().getFirst().title())
                .isEqualTo("2027");
    }

    static java.util.List<String> mistakes(String yaml) {
        OrgFileException e = catchThrowableOfType(OrgFileException.class, () -> OrgFileReader.read(yaml));
        assertThat(e).as("the file is refused").isNotNull();
        return e.mistakes().stream().map(OrgFileException.Mistake::toString).toList();
    }
}
