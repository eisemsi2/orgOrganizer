package com.orgask.app;

import com.orgask.core.Charter;
import com.orgask.orchestration.charters.ReviewStopped;
import com.orgask.setup.CharterChange.Tests;
import com.orgask.setup.CharterHistory;
import com.orgask.setup.CharterHistory.Run;
import com.orgask.setup.CharterHistory.Untested;
import com.orgask.setup.CharterHistoryText;
import com.orgask.setup.OrgFileEditor;
import com.orgask.setup.OrgFileReader;
import com.orgask.setup.Words;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Keeps the history of an org file while a command works on it (ADR-0034). A container sees no files, so the history comes before the
 * org file on the way in, and before the changed one on the way out.
 */
final class Recorder {

    private final HistoryFile file;
    private final Run run;

    private Recorder(HistoryFile file, Run run) {
        this.file = file;
        this.run = run;
    }

    /**
     * @param about how many bytes of the input are the history, when this run started, and who runs it, in base64
     * @throws IllegalArgumentException if that isn't what it is
     * @throws ReviewStopped            if the history can't be read
     */
    static Recorder read(List<String> about, InputStream input) throws IOException {
        OffsetDateTime at;
        try {
            at = OffsetDateTime.parse(about.get(1));
        } catch (DateTimeException e) {
            throw new IllegalArgumentException(e);
        }
        String who = new String(Base64.getDecoder().decode(about.get(2)), StandardCharsets.UTF_8).replaceAll("[\\s\\p{Cntrl}]+", " ").strip();
        return new Recorder(HistoryFile.read(about.get(0), input), new Run(at, who.isEmpty() ? "unknown" : who));
    }

    // ------------------------------------------------------------------ recording

    /** Prints the history with this change, an empty line, and the changed file. */
    void changed(String before, String after, List<String> why, List<Tests> tests, PrintStream out) {
        print(file.history().withEdits(charters(before), run).withAssistant(charters(after), run, why, tests), after, out);
    }

    /** What was edited by hand and never compared with the charters before (ADR-0037). */
    Optional<Untested> untested(String yaml) {
        return file.history().withEdits(charters(yaml), run).untested();
    }

    /**
     * Prints the history with what one run has measured. Its lines are marked, because the rest is for a person.
     *
     * @param edits how the {@link #untested} edits compare with the charters before
     */
    void measured(String yaml, Optional<Tests> review, Optional<Tests> edits, PrintStream out) {
        CharterHistory now = file.history().withEdits(charters(yaml), run);
        CharterHistory reviewed = review.map(now::withReview).orElse(now);
        CharterHistory all = edits.map(tests -> reviewed.withComparison(untested(yaml).orElseThrow().newest(), tests)).orElse(reviewed);
        file.with(all).lines().lines().forEach(line -> out.println("History: " + line));
    }

    /** Prints the history with what was edited by hand, and nothing else. */
    void edits(String yaml, PrintStream out) {
        out.print(file.with(file.history().withEdits(charters(yaml), run)).lines());
        out.flush();
    }

    /** Prints the history without everything that says these words (ADR-0036), and nothing else. */
    void erase(Words words, PrintStream out) {
        out.print(file.with(file.history().without(words)).lines());
        out.flush();
    }

    private void print(CharterHistory history, String yaml, PrintStream out) {
        out.print(file.with(history).lines() + "\n" + yaml);
        out.flush();
    }

    // ------------------------------------------------------------------ showing and going back

    /** @param number of one change; empty for all of them */
    void show(Optional<Integer> number, String yaml, PrintStream out) {
        CharterHistory history = file.history();
        if (number.isPresent()) {
            out.println(CharterHistoryText.of(history, existing(number.get())));
            return;
        }
        if (history.changes().isEmpty()) {
            out.println("There are no changes yet. The next run starts the history with the charters as they are now.");
            return;
        }
        out.println(CharterHistoryText.of(history));
        byHand(yaml).ifPresent(titles -> out.println("\nEdited by hand since then: " + titles + ". The next run makes that a change of its own."));
    }

    private int existing(int number) {
        if (!file.history().has(number)) {
            int last = file.history().changes().size();
            throw new ReviewStopped(last == 0 ? "There are no changes yet." : "There is no change %d. The newest is change %d.".formatted(number, last));
        }
        return number;
    }

    /** Which charters differ from the history, unless there is none yet. */
    Optional<String> byHand(String yaml) {
        CharterHistory now = file.history().withEdits(charters(yaml), run);
        return file.history().changes().isEmpty() || now.equals(file.history()) ? Optional.empty()
                : Optional.of(String.join(", ", now.changes().getLast().charters().keySet()));
    }

    /** Prints like {@link #changed}, and says to a person what that changes. */
    int restore(int number, String yaml, PrintStream out, PrintStream messages) {
        CharterHistory.Restored restored = file.history().restore(existing(number), charters(yaml), run);
        List<String> others = Stream.of(restored.stay().stream().map(title -> title + " had no charter then, so it keeps the one it has."),
                restored.erased().stream().map(title -> "What " + title + " said then was erased, so it keeps the charter it has."),
                restored.gone().stream().map(title -> title + " isn't in the file any more. Only charters are brought back, not positions."))
                .flatMap(lines -> lines).toList();
        if (restored.charters().isEmpty()) {
            others.forEach(messages::println);
            messages.println((others.isEmpty() ? "The" : "All other") + " charters are already as they were after change " + number + ".");
            return 1;
        }
        int last = restored.history().changes().size();
        if (byHand(yaml).isPresent()) {
            messages.println("The file has edits that are in no change yet. They become change %d, so that you can bring them back, too.\n".formatted(last - 1));
        }
        messages.println("Change %d brings back the charters as they were after change %d:\n\n%s".formatted(last, number, CharterHistoryText.difference(
                restored.history().after(last - 1), restored.history().changes().getLast().charters())));
        if (!others.isEmpty()) {
            messages.println();
            others.forEach(messages::println);
        }
        print(restored.history(), OrgFileEditor.withCharters(yaml, restored.charters()), out);
        return 0;
    }

    private static Map<String, Charter> charters(String yaml) {
        return OrgFileReader.readUnfinished(yaml).charters();
    }
}
