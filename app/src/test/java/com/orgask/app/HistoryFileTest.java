package com.orgask.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.orgask.core.Charter;
import com.orgask.orchestration.charters.ReviewStopped;
import com.orgask.setup.CharterChange.Share;
import com.orgask.setup.CharterChange.Tests;
import com.orgask.setup.CharterHistory;
import com.orgask.setup.CharterHistory.Run;
import com.orgask.setup.Words;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import org.junit.jupiter.api.Test;

/** ADR-0034: the history as lines of JSON. */
class HistoryFileTest {

    private static final Run RUN = new Run(OffsetDateTime.parse("2026-12-30T16:40:05+05:30"), "Zoë \"Z\" O'Neil");
    private static final Charter SALES = new Charter("prices\nand \"orders\"", Optional.of("launches (Zoë)"), Optional.empty());
    private static final Charter BILLING = new Charter("invoices", Optional.empty(), Optional.of("As of today:\n14 days"));

    @Test
    void aChangeIsOneLine() {
        assertThat(new HistoryFile("").with(history()).lines()).isEqualTo("""
                {"change":1,"at":"2026-12-30T16:40:05+05:30","who":"Zoë \\"Z\\" O'Neil","how":"hand","why":["first version"],"charters":{"Sales":{"answers":"prices\\nand \\"orders\\"","leaves to others":"launches (Zoë)"},"Lab":{"answers":"tests"}}}
                {"change":2,"at":"2026-12-30T16:40:05+05:30","who":"Zoë \\"Z\\" O'Neil","how":"assistant","why":["refunds: Billing answers"],"charters":{"Billing":{"answers":"invoices","knows":"As of today:\\n14 days"},"Lab":null},"tests":[{"about":"refunds","model":"small","questions":9,"right":{"before":0.5,"after":1.0},"only":{"after":0.75},"answered":{"before":0.0,"after":1.0},"verdict":"better"}]}
                """);
    }

    @Test
    void whatIsWrittenIsReadAgain() {
        String lines = new HistoryFile("").with(history()).lines();

        assertThat(new HistoryFile(lines).history()).isEqualTo(history());
        assertThat(new HistoryFile(lines.stripTrailing()).with(history()).lines()).as("an editor may take the last line break away").isEqualTo(lines);
        assertThat(new HistoryFile("").history()).isEqualTo(CharterHistory.EMPTY);
    }

    @Test
    void anErasedCharterIsAnEmptyOne() {
        HistoryFile file = new HistoryFile(new HistoryFile("").with(history()).lines());

        HistoryFile erased = file.with(file.history().without(new Words("14 days")));

        assertThat(erased.lines().lines().findFirst()).isEqualTo(file.lines().lines().findFirst());
        assertThat(erased.lines()).contains("\"charters\":{\"Billing\":{\"answers\":\"\"},\"Lab\":null}").doesNotContain("14 days");
        assertThat(new HistoryFile(erased.lines()).history()).isEqualTo(erased.history());
        assertThat(new HistoryFile(file.with(file.history().without(new Words("refunds"))).lines()).history().changes().get(1).why()).isEmpty();
    }

    @Test
    void oldLinesStayExactlyAsTheyAre() {
        String old = "{ \"change\": 1,  \"who\":\"Maya\", \"at\":\"2026-12-30T16:40:05Z\", \"how\":\"hand\", \"later\": {\"a\":1}, \"why\":[], "
                + "\"charters\":{\"Lab\":{\"answers\":\"tests\", \"mood\":\"good\"}} }";
        HistoryFile file = new HistoryFile(old + "\n");

        String lines = file.with(file.history().withEdits(Map.of("Lab", BILLING), RUN)).lines();

        assertThat(lines).startsWith(old + "\n{\"change\":2,").hasLineCount(2);
    }

    @Test
    void theLineOfTheNewestChangeGrows() {
        CharterHistory history = CharterHistory.EMPTY.withEdits(Map.of("Lab", BILLING), RUN);
        HistoryFile file = new HistoryFile(new HistoryFile("").with(history).lines());

        String lines = file.with(history.withReview(new Tests("review", "small", 3, new Share(OptionalDouble.empty(), 1), new Share(OptionalDouble.empty(), 1),
                Optional.empty(), Optional.empty()))).lines();

        assertThat(lines).hasLineCount(1).contains("\"about\":\"review\"");
    }

    @Test
    void whatCannotBeReadIsNamedWithItsLine() {
        String good = new HistoryFile("").with(history()).lines();
        String first = good.lines().findFirst().orElseThrow();
        for (String bad : List.of("<<<<<<< HEAD", "{}", "[]", "null", first.replace("\"change\":1", "\"change\":\"x\""), first.replace("2026-12-30T", "someday "),
                first.replace("\"hand\"", "\"magic\""), first.replace("\"answers\"", "\"anwsers\""), first.replace("\"charters\"", "\"charter\""),
                first.substring(0, 60))) {
            assertThatThrownBy(() -> new HistoryFile(first + "\n" + bad + "\n")).as(bad).isInstanceOf(ReviewStopped.class)
                    .hasMessageStartingWith("The history can't be read.\n  line 2: ");
        }
        String second = good.lines().skip(1).findFirst().orElseThrow();
        for (String bad : List.of(second.replace("\"after\":0.75", "\"after\":\"much\""), second.replace("\"before\":0.5", "\"before\":true"),
                second.replace("\"questions\":9", "\"questions\":\"9\""), second.replace("\"model\":\"small\"", "\"model\":7"))) {
            assertThat(bad).isNotEqualTo(second);
            assertThatThrownBy(() -> new HistoryFile(first + "\n" + bad + "\n")).as(bad).isInstanceOf(ReviewStopped.class).hasMessageContaining("line 2: ");
        }
        assertThatThrownBy(() -> new HistoryFile(first + "\n" + first + "\n")).isInstanceOf(ReviewStopped.class).hasMessageContaining("line 2: change 2 is expected here, but it says 1");
    }

    private static CharterHistory history() {
        Map<String, Charter> then = new LinkedHashMap<>();
        then.put("Sales", SALES);
        then.put("Lab", new Charter("tests", Optional.empty(), Optional.empty()));
        Map<String, Charter> now = new LinkedHashMap<>();
        now.put("Sales", SALES);
        now.put("Billing", BILLING);
        return CharterHistory.EMPTY.withEdits(then, RUN).withAssistant(now, RUN, List.of("refunds: Billing answers"),
                List.of(new Tests("refunds", "small", 9, new Share(OptionalDouble.of(0.5), 1), new Share(OptionalDouble.empty(), 0.75),
                        Optional.of(new Share(OptionalDouble.of(0), 1)), Optional.of("better"))));
    }
}
