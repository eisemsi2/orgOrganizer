package com.orgask.setup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class OrgPlanTest {

    private static final String FILE = OrgFileReaderTest.SMALL;
    private static final UUID CEO = UUID.randomUUID();
    private static final UUID SALES = UUID.randomUUID();
    private static final UUID BOT = UUID.randomUUID();
    private static final OrgFile.Model MODEL =
            new OrgFile.Model("https://models.test/v1", "env:MODEL_API_KEY", Optional.of("big"), Optional.empty());

    private final List<CurrentOrg.Person> people = new ArrayList<>(List.of(
            new CurrentOrg.Person(UUID.randomUUID(), "Maya", "maya@acme.test", false, true),
            new CurrentOrg.Person(UUID.randomUUID(), "Sam", "sam@acme.test", false, true)));
    private final List<CurrentOrg.Position> positions = new ArrayList<>(List.of(
            position(CEO, null, "CEO", "maya@acme.test", "person", "strategy"),
            position(SALES, CEO, "Sales", "sam@acme.test", "person", "customers"),
            position(BOT, CEO, "Bot", null, "agent", "outages")));
    private final List<CurrentOrg.Model> models = new ArrayList<>(List.of(new CurrentOrg.Model(UUID.randomUUID(), MODEL, "openai_compatible")));

    @Test
    void whatIsAlreadyThereChangesNothing() {
        assertThat(changes(FILE)).isEmpty();
    }

    @Test
    void anEmptyDatabaseGetsEverythingFromTheTopDown() {
        OrgPlan plan = OrgPlan.of(OrgFileReader.read(FILE), CurrentOrg.NONE);

        assertThat(plan.changes()).extracting(Change::toString).containsExactly(
                "+ the company Acme",
                "+ Maya (maya@acme.test) joins",
                "+ Sam (sam@acme.test) joins",
                "+ the model at https://models.test/v1, with the key env:MODEL_API_KEY, agents: big, routing by rules",
                "+ CEO at the top, answered by person, held by maya@acme.test\n    + strategy",
                "+ Sales under CEO, answered by person, held by sam@acme.test\n    + customers",
                "+ Bot under CEO, answered by agent, held by nobody\n    + outages");
    }

    @Test
    void everyKindOfChangeIsShown() {
        String file = FILE.replace("company: Acme", "company: Acme Inc")
                .replace("name: Maya, email: maya@acme.test", "name: Maya Lee, email: maya@acme.test, admin: true")
                .replace("agents: big", "agents: bigger")
                .replace("held by: sam", "held by: maya")
                .replace("answered by: agent", "answered by: agent and person\n      held by: sam")
                .replace("answers: customers", "answers: customers, prices\n      knows: Prices went up in May.");

        assertThat(changes(file)).containsExactly(
                "~ the company Acme is now called Acme Inc",
                "~ Maya (maya@acme.test) is now called Maya Lee, becomes an admin",
                """
                ~ the model is now at https://models.test/v1, with the key env:MODEL_API_KEY, agents: bigger, routing by rules
                    before: https://models.test/v1, with the key env:MODEL_API_KEY, agents: big, routing by rules""",
                "~ Sales is now held by maya@acme.test (before: sam@acme.test)",
                """
                ~ Sales has a new charter
                    - customers
                    + customers, prices
                    + Knows: Prices went up in May.""",
                "~ Bot is now held by sam@acme.test (before: nobody)",
                "~ Bot is now answered by agent and person (before: agent)");
    }

    @Test
    void whoAndWhatIsMissingFromTheFileIsNamed() {
        String file = FILE.replace("  sam: { name: Sam, email: sam@acme.test }\n", "")
                .replace("    - title: Sales\n      held by: sam\n      answers: customers\n", "");

        assertThat(changes(file)).containsExactly(
                "- Sales is removed; its history stays",
                "- Sam (sam@acme.test) leaves, and can no longer ask or answer");
    }

    @Test
    void someoneWhoReturnsIsTheSamePerson() {
        people.set(1, new CurrentOrg.Person(people.get(1).id(), "Sam", "sam@acme.test", false, false));

        assertThat(changes(FILE)).containsExactly("~ Sam (sam@acme.test) is back");
    }

    @Test
    void someoneWhoLeftLongAgoIsNotNamedAgain() {
        people.add(new CurrentOrg.Person(UUID.randomUUID(), "Old", "old@acme.test", false, false));

        assertThat(changes(FILE)).isEmpty();
    }

    @Test
    void formerlyRenamesAndStaysHarmlessAfterwards() {
        String file = FILE.replace("title: Sales", "title: Revenue\n      formerly: sales")
                .replace("email: sam@acme.test", "email: sam@acme.example, formerly: Sam@acme.test");

        assertThat(changes(file)).containsExactly(
                "~ Sam (sam@acme.test) now has the email sam@acme.example",
                "~ Sales is now called Revenue");

        positions.set(1, position(SALES, CEO, "Revenue", "sam@acme.example", "person", "customers"));
        people.set(1, new CurrentOrg.Person(people.get(1).id(), "Sam", "sam@acme.example", false, true));
        assertThat(changes(file)).as("the same file again").isEmpty();
    }

    @Test
    void formerlyMustNameSomethingThatIsThere() {
        assertThat(mistakes(FILE.replace("title: Sales", "title: Revenue\n      formerly: Marketing")))
                .containsExactly("line 14: there is no position called Marketing. If Revenue is new, leave out 'formerly'");
        assertThat(mistakes(FILE.replace("title: Sales", "title: Revenue\n      formerly: Marketing").replace(
                "      answers: customers\n", "      answers: customers\n      reports:\n        - title: Bot\n"
                        + "          answered by: agent\n          answers: outages\n").replace(
                "    - title: Bot\n      answered by: agent\n      answers: outages\n", "")))
                .as("said once, although it has a report").hasSize(1);
        assertThat(mistakes(FILE.replace("title: Bot", "title: Robot\n      formerly: Sales")))
                .containsExactly("line 17: Sales is still in the file, so Robot can't be its new name");
        assertThat(mistakes(FILE.replace("email: sam@acme.test", "email: s@acme.test, formerly: samuel@acme.test")))
                .containsExactly("line 4: there is nobody with the email samuel@acme.test. If Sam is new, leave out 'formerly'");
    }

    @Test
    void onlyOneCanBeTheNewNameOfSomething() {   // both would be written to the same row, and one of them would be lost
        assertThat(mistakes(FILE.replace("title: Sales", "title: Sales EU\n      formerly: Sales")
                .replace("title: Bot", "title: Sales US\n      formerly: Sales")))
                .containsExactly("line 18: another position already says 'formerly: Sales', and only one can be its new name");
        assertThat(mistakes(FILE.replace("email: maya@acme.test", "email: m@acme.test, formerly: sam@acme.test")
                .replace("email: sam@acme.test }", "email: s@acme.test, formerly: sam@acme.test }")))
                .containsExactly("line 4: someone else already says 'formerly: sam@acme.test', and only one can have had it");
    }

    @Test
    void formerlyIsNotIgnoredWhenTheNewNameIsTaken() {   // else the wrong one would go on, and the right one would go
        people.add(new CurrentOrg.Person(UUID.randomUUID(), "Sam", "sam@acme.example", false, false));
        positions.add(position(UUID.randomUUID(), CEO, "Revenue", null, "person", "x"));

        assertThat(mistakes(FILE.replace("email: sam@acme.test", "email: sam@acme.example, formerly: sam@acme.test")
                .replace("title: Sales", "title: Revenue\n      formerly: Sales"))).containsExactly(
                "line 4: the database has both sam@acme.example and sam@acme.test, so one can't become the other. "
                        + "Leave out 'formerly' to go on with sam@acme.example; sam@acme.test then leaves",
                "line 14: the database has both Revenue and Sales, so one can't become the other. "
                        + "Leave out 'formerly' to go on with Revenue; Sales is then removed");
    }

    @Test
    void someoneElseWhoOnceHadTheOldEmailAndLeftDoesNotMatter() {
        people.set(1, new CurrentOrg.Person(people.get(1).id(), "Sam", "sam@acme.example", false, true));
        people.add(new CurrentOrg.Person(UUID.randomUUID(), "Samira", "sam@acme.test", false, false));
        positions.set(1, position(SALES, CEO, "Sales", "sam@acme.example", "person", "customers"));

        assertThat(changes(FILE.replace("email: sam@acme.test", "email: sam@acme.example, formerly: sam@acme.test"))).isEmpty();
    }

    @Test
    void onAnEmptyServerThereIsNothingToRename() {   // the same file, moved to another machine
        String file = FILE.replace("title: Sales", "title: Sales\n      formerly: Marketing")
                .replace("email: sam@acme.test", "email: sam@acme.test, formerly: samuel@acme.test");

        assertThat(OrgPlan.of(OrgFileReader.read(file), CurrentOrg.NONE).changes()).hasSize(7);
    }

    @Test
    void someoneWhoIsRenamedToAnExistingPersonIsAMistake() {
        assertThat(mistakes(FILE.replace("held by: maya", "held by: new")
                .replace("  maya:", "  new: { name: New, email: new@acme.test, formerly: maya@acme.test }\n  maya:")))
                .containsExactly("line 3: maya@acme.test is still in the file, so New can't have had it");
    }

    @Test
    void theTopPositionCanBeRenamedButNotReplaced() {
        assertThat(changes(FILE.replace("title: CEO", "title: Managing director\n  formerly: CEO")))
                .containsExactly("~ CEO is now called Managing director");
        assertThat(mistakes(FILE.replace("title: CEO", "title: Chair"))).singleElement().asString()
                .startsWith("line 10: the top position is CEO").contains("formerly: CEO");
    }

    @Test
    void positionsThatSwapPlacesMoveFromTheTopDown() {   // the database refuses a loop at every step
        positions.set(2, position(BOT, SALES, "Bot", null, "agent", "outages"));
        String file = FILE.replace("""
                    - title: Sales
                      held by: sam
                      answers: customers
                    - title: Bot
                      answered by: agent
                      answers: outages
                """, """
                    - title: Bot
                      answered by: agent
                      answers: outages
                      reports:
                        - title: Sales
                          held by: sam
                          answers: customers
                """);

        assertThat(changes(file)).containsExactly("~ Bot moves from Sales to CEO", "~ Sales moves from CEO to Bot");
    }

    @Test
    void theOldTopPositionCannotEndUpBelow() {
        String file = FILE.replace("""
                  title: CEO
                  held by: maya
                  answers: strategy
                  reports:
                """, """
                  title: Sales
                  held by: sam
                  answers: customers
                  reports:
                """).replace("""
                    - title: Sales
                      held by: sam
                      answers: customers
                """, """
                    - title: CEO
                      held by: maya
                      answers: strategy
                """);

        assertThat(mistakes(file)).singleElement().asString().startsWith("line 10: the top position is CEO");
    }

    @Test
    void anAgentNeedsAModel() {
        String none = FILE.replace("model:\n  url: https://models.test/v1\n  key: env:MODEL_API_KEY\n  agents: big\n", "");

        assertThat(OrgPlan.of(OrgFileReader.read(none), now()).notes()).as("the one in the database stays")
                .singleElement().asString().contains("https://models.test/v1");
        models.clear();
        assertThat(mistakes(none)).containsExactly("line 13: Bot is answered by an agent, but no model says 'agents'");
        assertThat(mistakes(FILE.replace("  agents: big\n", "")))
                .containsExactly("line 16: Bot is answered by an agent, but no model says 'agents'");
    }

    @Test
    void moreThanOneModelOrTitleInTheDatabaseIsSaid() {
        models.add(new CurrentOrg.Model(UUID.randomUUID(), MODEL, "openai_compatible"));
        positions.add(position(UUID.randomUUID(), CEO, "sales", null, "person", "x"));

        assertThat(mistakes(FILE)).containsExactly(
                "the database has 2 models, and a file describes only one: leave out 'model'",
                "the database has more than one position called Sales: rename one of them first");
    }

    private CurrentOrg now() {
        return new CurrentOrg(Optional.of("Acme"), people, models, positions);
    }

    private List<String> changes(String file) {
        return OrgPlan.of(OrgFileReader.read(file), now()).changes().stream().map(Change::toString).toList();
    }

    private List<String> mistakes(String file) {
        OrgFile read = OrgFileReader.read(file);
        OrgFileException e = catchThrowableOfType(OrgFileException.class, () -> OrgPlan.of(read, now()));
        assertThat(e).as("the file is refused").isNotNull();
        return e.mistakes().stream().map(OrgFileException.Mistake::toString).toList();
    }

    private static CurrentOrg.Position position(UUID id, UUID parent, String title, String holder, String answeredBy,
            String charter) {
        return new CurrentOrg.Position(id, Optional.ofNullable(parent), title, Optional.ofNullable(holder), answeredBy,
                Optional.of(charter), List.of(), List.of());
    }
}
