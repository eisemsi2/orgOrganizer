package com.orgask.setup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.orgask.core.Charter;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class OrgFileEditorTest {

    private static final String FILE = """
            # Our org. 🙂 Ask Maya before you change it.
            company: Acme
            people:
              maya: { name: Maya, email: maya@acme.test }

            org:
              title: CEO
              held by: maya
              answers: strategy, funding   # not prices
              reports:
                # The biggest team
                - title: Support
                  held by: maya
                  answers: returns, refunds, broken machines
                  knows: |
                    Returns within 14 days.
                    "Broken" means: it doesn't start.

                - title: Billing
                  held by: maya
                  leaves to others: 'prices (Sales), it''s theirs'
                  answers: >-
                    invoices,
                    refunds
            """;

    @Test
    void replacesOneValueAndNothingElse() {
        assertThat(change(FILE, "Support", charter -> new Charter("returns, broken machines", charter.leavesToOthers(), charter.knows())))
                .isEqualTo(FILE.replace("answers: returns, refunds, broken machines", "answers: returns, broken machines"));
    }

    @Test
    void aCommentBehindTheValueStays() {
        assertThat(change(FILE, "CEO", charter -> new Charter("strategy, budget", charter.leavesToOthers(), charter.knows())))
                .isEqualTo(FILE.replace("strategy, funding   # not prices", "strategy, budget   # not prices"));
    }

    @Test
    void aCommentStaysWhenOneLineBecomesSeveral() {
        String block = "knows: |\n        Returns within 14 days.\n        \"Broken\" means: it doesn't start.\n";
        Map<String, String> firstLines = Map.of(
                "knows: Returns within 14 days.  # ask Tom", "knows: |  # ask Tom",
                "knows: 'Returns within 14 days.' # ask Tom", "knows: | # ask Tom",
                "knows:  # todo", "knows: |  # todo",
                "knows: \"Returns\n          within 14 days.\"  # two lines", "knows: |  # two lines",
                "knows: Returns within 14 days.", "knows: |");
        firstLines.forEach((before, after) -> assertThat(change(FILE.replace(block, before + "\n"), "Support", charter -> new Charter(
                charter.answers(), charter.leavesToOthers(), Optional.of("Returns within 14 days.\nAsk Tom.")))).as(before)
                .isEqualTo(FILE.replace(block, after + "\n        Returns within 14 days.\n        Ask Tom.\n")));
    }

    @Test
    void aCommentBelowTheValueDoesNotBecomePartOfIt() {
        String block = "|\n        Returns within 14 days.\n        \"Broken\" means: it doesn't start.\n";
        String file = FILE.replace(block, "Returns within 14 days.\n\n          # Tom knows more\n");

        assertThat(change(file, "Support", charter -> new Charter(charter.answers(), charter.leavesToOthers(),
                Optional.of("Returns within 14 days.\nAsk Tom."))))
                .isEqualTo(file.replace("knows: Returns within 14 days.\n", "knows: \"Returns within 14 days.\\nAsk Tom.\"\n"));
    }

    @Test
    void addsWhatIsLeftToOthersBelowTheAnswers() {
        assertThat(change(FILE, "Support", charter -> new Charter(charter.answers(), Optional.of("refunds (Billing)"), charter.knows())))
                .isEqualTo(FILE.replace("broken machines\n", "broken machines\n      leaves to others: refunds (Billing)\n"));
        assertThat(change(FILE, "CEO", charter -> new Charter(charter.answers(), Optional.of("prices (Sales)"), charter.knows())))
                .isEqualTo(FILE.replace("# not prices\n", "# not prices\n  leaves to others: prices (Sales)\n"));
    }

    @Test
    void replacesTextInQuotesAndOverSeveralLines() {
        assertThat(change(FILE, "Billing", charter -> new Charter("invoices, all refunds", Optional.of("prices (Sales)"), charter.knows())))
                .isEqualTo(FILE.replace("'prices (Sales), it''s theirs'", "prices (Sales)")
                        .replace(">-\n        invoices,\n        refunds\n", "invoices, all refunds\n"));
    }

    @Test
    void takesALineOutWhenNothingIsLeft() {
        assertThat(change(FILE, "Billing", charter -> new Charter(charter.answers(), Optional.empty(), charter.knows())))
                .isEqualTo(FILE.replace("      leaves to others: 'prices (Sales), it''s theirs'\n", ""));
    }

    @Test
    void severalChartersAtOnce() {
        Charter support = new Charter("returns", Optional.of("refunds (Billing)"), Optional.of("Returns within 14 days.\n\"Broken\" means: it doesn't start."));
        Charter billing = new Charter("all refunds", Optional.of("prices (Sales), it's theirs"), Optional.empty());

        OrgFile changed = OrgFileReader.read(OrgFileEditor.withCharters(FILE, Map.of("Support", support, "Billing", billing)));

        assertThat(changed.top().reports()).extracting(OrgFile.Position::charter).containsExactly(support, billing);
    }

    @Test
    void textThatYamlWouldReadDifferentlyIsQuoted() {
        for (String text : List.of("refunds: all", "refunds #1", "- refunds", "'quoted'", "yes: \"no\"", "{refunds}", "null", "*all", "back\\slash", "äöü 🙂",
                "12", "a, b", "@home", "%", "refunds:", "~", "! now")) {
            String changed = change(FILE, "Support", charter -> new Charter(text, Optional.of(text), charter.knows()));

            assertThat(OrgFileReader.read(changed).top().reports().getFirst().charter())
                    .as(text).isEqualTo(new Charter(text, Optional.of(text), Optional.of("Returns within 14 days.\n\"Broken\" means: it doesn't start.")));
        }
    }

    @Test
    void severalLinesStayReadable() {
        assertThat(change(FILE, "Support", charter -> new Charter("returns\nbroken machines", charter.leavesToOthers(), charter.knows())))
                .isEqualTo(FILE.replace("answers: returns, refunds, broken machines\n",
                        "answers: |\n        returns\n        broken machines\n"));
        assertThat(change(FILE, "Support", charter -> new Charter(charter.answers(), charter.leavesToOthers(), Optional.of("One.\nTwo."))))
                .as("in place of other lines, and the empty line behind them stays")
                .isEqualTo(FILE.replace("        Returns within 14 days.\n        \"Broken\" means: it doesn't start.\n",
                        "        One.\n        Two.\n"));
    }

    @Test
    void windowsLinesAndAFileWithoutALastLineBreak() {
        String windows = FILE.replace("\n", "\r\n");
        String changed = change(windows, "Support", charter -> new Charter("returns", Optional.of("refunds (Billing)"), charter.knows()));
        assertThat(changed).isEqualTo(FILE.replace("answers: returns, refunds, broken machines\n",
                "answers: returns\n      leaves to others: refunds (Billing)\n").replace("\n", "\r\n"));

        String last = "company: A\npeople:\n  m: { name: M, email: m@a.test }\norg:\n  title: CEO\n  held by: m\n  answers: all";
        assertThat(change(last, "CEO", charter -> new Charter("most", Optional.of("prices (Sales)"), Optional.empty())))
                .isEqualTo(last.replace("answers: all", "answers: most\n  leaves to others: prices (Sales)"));
    }

    @Test
    void aFileWithBothKindsOfLineBreaksKeepsItsComments() {
        String mixed = "company: A\r\npeople:\n  m: { name: M, email: m@a.test }\norg:\n  title: CEO\n  held by: m\n  answers: all\n"
                + "  leaves to others: prices\n# Ask Mia before you change this.\n# Really.\n";

        assertThat(change(mixed, "CEO", charter -> new Charter("all", Optional.empty(), Optional.empty())))
                .isEqualTo(mixed.replace("  leaves to others: prices\n", ""));
    }

    @Test
    void theOldTextIsReturnedWhenNothingChanges() {
        assertThat(change(FILE, "Support", charter -> charter)).isEqualTo(FILE);
    }

    @Test
    void aPositionThatFitsOnOneLineStaysOnOneLine() {
        String oneLine = "company: A\npeople:\n  m: { name: M, email: m@a.test }\norg: { title: CEO, held by: m, answers: all }   # me\n";

        assertThat(change(oneLine, "CEO", charter -> new Charter("all", Optional.of("prices (Sales)"), Optional.of("One.\nTwo."))))
                .isEqualTo(oneLine.replace("answers: all", "answers: all, leaves to others: \"prices (Sales)\", knows: \"One.\\nTwo.\""));
    }

    @Test
    void aFirstCharterGoesBelowWhoAnswers() {
        Charter charter = new Charter("outages, on-call", Optional.of("prices (Sales)"), Optional.of("One.\nTwo."));
        String file = """
                company: A
                people:
                  m: { name: M, email: m@a.test }
                org:
                  # first of all
                  held by: m   # for now
                  title: CEO

                  # everybody else
                  reports:
                    - title: Sales
                      answered by: agent
                      answers:
                      held by: m
                    - { title: App, held by: m }
                    - held by: m
                      title: Ops
                      knows: The lift is broken.
                """;

        assertThat(OrgFileEditor.withCharters(file, Map.of("CEO", charter))).isEqualTo(file.replace("  title: CEO\n",
                "  title: CEO\n  answers: outages, on-call\n  leaves to others: prices (Sales)\n  knows: |\n    One.\n    Two.\n"));
        assertThat(OrgFileEditor.withCharters(file, Map.of("Sales", new Charter("prices", Optional.empty(), Optional.empty()))))
                .as("where the word is already").isEqualTo(file.replace("      answers:\n", "      answers: prices\n"));
        assertThat(OrgFileEditor.withCharters(file, Map.of("App", new Charter("the app", Optional.empty(), Optional.empty()))))
                .isEqualTo(file.replace("App, held by: m }", "App, held by: m, answers: \"the app\" }"));
        assertThat(OrgFileEditor.withCharters(file, Map.of("Ops", new Charter("lifts", Optional.empty(), Optional.of("The lift is broken.\nOften.")))))
                .isEqualTo(file.replace("title: Ops\n      knows: The lift is broken.\n",
                        "title: Ops\n      answers: lifts\n      knows: |\n        The lift is broken.\n        Often.\n"));
    }

    @Test
    void whatCannotBeChangedSafelyIsRefused() {
        String shared = "company: A\npeople:\n  m: { name: M, email: m@a.test }\norg:\n  title: CEO\n  held by: m\n  answers: &all everything\n"
                + "  reports:\n    - title: Sales\n      held by: m\n      answers: *all\n";
        assertThatThrownBy(() -> change(shared, "Sales", charter -> new Charter("prices", Optional.empty(), Optional.empty())))
                .as("the same text belongs to two positions").isInstanceOf(OrgFileException.class).hasMessageContaining("Sales");

        assertThatThrownBy(() -> OrgFileEditor.withCharters(FILE, Map.of("Nobody", new Charter("x", Optional.empty(), Optional.empty()))))
                .isInstanceOf(OrgFileException.class).hasMessageContaining("Nobody");
    }

    @Test
    void missingAddressesAreFilledIn() {
        String file = """
                company: A
                people:   # three of them
                  mia: { name: Mia, email: mia@a.test }
                  tom: { name: Tom, email: }   # new here
                  lea: { name: Lea, admin: true }
                  kim:
                    name: Kim
                    email:
                org:
                  title: CEO
                  held by: tom
                """;

        assertThat(OrgFileEditor.withEmails(file, List.of("tom@a.test", "lea,x@a.test", " KIM@a.test "))).isEqualTo(file
                .replace("name: Tom, email: }", "name: Tom, email: tom@a.test }")
                .replace("{ name: Lea, admin: true }", "{ name: Lea, email: \"lea,x@a.test\", admin: true }")
                .replace("    email:\n", "    email: KIM@a.test\n"));
        assertThat(OrgFileEditor.withEmails(file, List.of("", "", ""))).isEqualTo(file);
        assertThatThrownBy(() -> OrgFileEditor.withEmails(file, List.of("tom", "", ""))).isInstanceOf(OrgFileException.class)
                .hasMessageContaining("'tom' isn't an email address");
        assertThatThrownBy(() -> OrgFileEditor.withEmails(file, List.of("", "", "mia@a.test"))).hasMessageContaining("mia@a.test is used twice");
        assertThatThrownBy(() -> OrgFileEditor.withEmails(file, List.of("tom@a.test"))).isInstanceOf(IllegalArgumentException.class);
    }

    private interface Edit {
        Charter of(Charter charter);
    }

    private static String change(String yaml, String title, Edit edit) {
        return OrgFileEditor.withCharters(yaml, Map.of(title, edit.of(find(OrgFileReader.read(yaml).top(), title).orElseThrow().charter())));
    }

    private static Optional<OrgFile.Position> find(OrgFile.Position at, String title) {
        return at.title().equals(title) ? Optional.of(at)
                : at.reports().stream().map(report -> find(report, title)).flatMap(Optional::stream).findFirst();
    }
}
