package com.orgask.app;

import com.orgask.core.Charter;
import com.orgask.graph.BindingKind;
import com.orgask.llm.EnvSecretResolver;
import com.orgask.llm.LlmClient;
import com.orgask.llm.LlmEndpoint;
import com.orgask.llm.LlmException;
import com.orgask.orchestration.charters.CharterReview;
import com.orgask.orchestration.charters.DecisionText;
import com.orgask.orchestration.charters.Draft;
import com.orgask.orchestration.charters.DraftText;
import com.orgask.orchestration.charters.Drafter;
import com.orgask.orchestration.charters.Facts;
import com.orgask.orchestration.charters.FactsText;
import com.orgask.orchestration.charters.Position;
import com.orgask.orchestration.charters.PreviewText;
import com.orgask.orchestration.charters.ReviewStopped;
import com.orgask.orchestration.charters.ReviewText;
import com.orgask.orchestration.charters.Step;
import com.orgask.orchestration.charters.RoutePreview;
import com.orgask.orchestration.charters.Suggestion;
import com.orgask.orchestration.charters.SuggestionText;
import com.orgask.orchestration.charters.Suggestions;
import com.orgask.orchestration.charters.Undecided;
import com.orgask.orchestration.workflow.CaseLimits;
import com.orgask.setup.OrgFile;
import com.orgask.setup.OrgFileEditor;
import com.orgask.setup.OrgFileException;
import com.orgask.setup.OrgFileReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * The charters of an org file, which comes on standard input: {@code org} and {@code emails} write a new one from a list of people
 * (ADR-0033), {@code draft} writes the missing ones from a person's words and
 * prints the file with them (ADR-0030), {@code review} finds what is unclear (ADR-0028), {@code suggest} also tests changes for
 * it, and stops if a person has to decide who answers (ADR-0032), {@code apply} prints the file with the changes a person picked (ADR-0029), and {@code know} prints it with the facts that
 * an agent lacked (ADR-0031). It needs only the file and the model's key: no database and no server.
 */
final class ChartersCommand {

    private static final String USAGE = """
            Usage: charters missing | estimate | review | suggest | emails < org.yaml
                   charters where <a question in base64> < org.yaml
                   charters org < a file with only the company and the model
                   charters org <a list of people, and what is wrong with each result so far, in base64> < the same file
                   charters emails <an address in base64 for each person on the list of  emails; empty if it's still missing> < org.yaml
                   charters suggest <state> <who answers, in base64, for each decision; empty to leave it> < org.yaml
                   charters draft <what people come for, in base64, for each position on the list of  missing> < org.yaml
                   charters apply <code> <all, or numbers such as "1 3"> < org.yaml
                   charters know <position, question and answer, each in base64, as often as needed> < org.yaml
            ./deploy/charters.sh does all of it.""";

    private static final String FILE = "The file isn't in UTF-8, so changing it could damage other text in it. Save it as UTF-8 first.";
    private static final String LINES = "Your lines aren't in UTF-8. Set your terminal to UTF-8 first.";

    private ChartersCommand() {}

    static boolean isMeant(String[] args) {
        return args.length > 0 && args[0].equals("charters");
    }

    /**
     * @param out         the result
     * @param messages    what {@code org}, {@code emails}, {@code draft}, {@code apply} and {@code know} have to say, because their result is the file itself
     * @param environment where {@code env:NAME} is looked up
     * @param clients     makes the client for the file's model
     * @return the exit code: 0 done, 1 refused or stopped, 2 not understood
     */
    static int run(List<String> args, InputStream file, PrintStream out, PrintStream messages, UnaryOperator<String> environment,
            Function<LlmEndpoint, LlmClient> clients) {
        boolean apply = args.size() == 4 && args.get(1).equals("apply");
        boolean draft = args.size() > 2 && args.get(1).equals("draft");
        boolean know = args.size() > 2 && args.size() % 3 == 2 && args.get(1).equals("know");
        boolean decided = args.size() > 3 && args.get(1).equals("suggest");
        boolean list = args.size() > 2 && args.get(1).equals("org");
        boolean emails = args.size() > 2 && args.get(1).equals("emails");
        boolean where = args.size() == 3 && args.get(1).equals("where");
        boolean words = draft || know || decided || list || emails || where;
        if (!apply && !words && !(args.size() == 2 && List.of("missing", "estimate", "review", "suggest", "org", "emails").contains(args.get(1)))) {
            out.println(USAGE);
            return 2;
        }
        PrintStream problems = apply || words && !decided && !where ? messages : out;
        try {
            if (apply) {
                return apply(args.get(2), args.get(3), text(file.readAllBytes(), FILE), out, messages);
            }
            if (words) {
                // Base64, because Java reads arguments in the terminal's character set, which can lose letters such as ü.
                List<String> lines = new ArrayList<>();
                Undecided open = null;
                try {
                    open = decided ? UndecidedCode.read(args.get(2)) : null;
                    for (String line : args.subList(decided ? 3 : 2, args.size())) {
                        lines.add(text(Base64.getDecoder().decode(line), LINES));
                    }
                } catch (IllegalArgumentException e) {
                    out.println(USAGE);
                    return 2;
                }
                if (decided) {
                    if (lines.size() != open.decisions().size()) {
                        out.println(USAGE);
                        return 2;
                    }
                    decided(open, lines, OrgFileReader.readForCharters(new String(file.readAllBytes(), StandardCharsets.UTF_8)), out, environment, clients);
                    return 0;
                }
                String yaml = text(file.readAllBytes(), FILE);
                if (list) {
                    OrgFromList.org(lines, yaml, out, messages, environment, clients);
                    return 0;
                }
                if (where) {
                    where(lines.getFirst(), OrgFileReader.readForCharters(yaml), out, environment, clients);
                    return 0;
                }
                if (emails) {
                    OrgFromList.emails(lines, yaml, out);
                    return 0;
                }
                return draft ? draft(lines, yaml, out, messages, environment, clients) : know(lines, yaml, out, messages, environment, clients);
            }
            String yaml = new String(file.readAllBytes(), StandardCharsets.UTF_8);
            switch (args.get(1)) {
                case "missing" -> missing(OrgFileReader.readUnfinished(yaml), out);
                case "estimate" -> estimate(OrgFileReader.readUnfinished(yaml), out, environment);
                case "org" -> OrgFromList.before(yaml, out, environment);
                case "emails" -> OrgFromList.withoutEmail(yaml, out);
                default -> review(args.get(1), OrgFileReader.readForCharters(yaml), out, environment, clients);
            }
            return 0;
        } catch (OrgFileException e) {
            problems.println("The file has mistakes.");
            e.mistakes().forEach(mistake -> problems.println("  " + mistake));
        } catch (ReviewStopped e) {
            problems.println(e.getMessage());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return 1;
    }

    /** @param otherwise what to say if it isn't UTF-8, because then writing it would damage it */
    private static String text(byte[] bytes, String otherwise) {
        String text = new String(bytes, StandardCharsets.UTF_8);
        if (!Arrays.equals(text.getBytes(StandardCharsets.UTF_8), bytes)) {
            throw new ReviewStopped(otherwise);
        }
        return text;
    }

    // ------------------------------------------------------------------ first charters

    /** One line for each position without a charter, with who answers there. */
    private static void missing(OrgFile org, PrintStream out) {
        Map<String, OrgFile.Position> positions = new HashMap<>();
        byTitle(org.top(), positions);
        for (Position position : Drafter.withoutCharter(position(org.top()))) {
            OrgFile.Position found = positions.get(position.title());
            Optional<String> holder = found.holder().map(email -> org.people().stream()
                    .filter(person -> person.email().equals(email)).findFirst().map(OrgFile.Person::name).orElse(email));
            String who = switch (found.answeredBy()) {
                case PERSON -> holder.orElse("nobody yet");
                case AGENT -> "agent";
                case AGENT_AND_PERSON -> "agent, checked by " + holder.orElse("nobody yet");
            };
            out.println(oneLine("%s (%s)".formatted(position.title(), who)));
        }
    }

    private static void byTitle(OrgFile.Position position, Map<String, OrgFile.Position> positions) {
        positions.put(position.title(), position);
        position.reports().forEach(report -> byTitle(report, positions));
    }

    private static int draft(List<String> lines, String yaml, PrintStream out, PrintStream messages, UnaryOperator<String> environment,
            Function<LlmEndpoint, LlmClient> clients) {
        OrgFile org = OrgFileReader.readUnfinished(yaml);
        Position top = position(org.top());
        List<Position> missing = Drafter.withoutCharter(top);
        if (missing.size() != lines.size()) {
            throw new ReviewStopped("The file has changed: %d of its positions have no charter, but there are %d lines.".formatted(missing.size(), lines.size()));
        }
        Map<String, String> said = new HashMap<>();
        for (int i = 0; i < lines.size(); i++) {
            said.put(missing.get(i).title(), lines.get(i));
        }
        OrgFile.Model model = model(org);
        String routing = model.routing().orElseThrow();
        Draft draft = new Drafter(clients.apply(endpoint(model, environment)), routing, top)
                .draft(said, LocalDate.now(), step -> messages.println(step + " ...\n"));
        messages.println(DraftText.of(draft, routing));
        if (draft.changes().isEmpty()) {
            return 1;
        }
        out.print(OrgFileEditor.withCharters(yaml, draft.charters()));
        out.flush();
        return 0;
    }

    // ------------------------------------------------------------------ facts that an agent lacks

    private static int know(List<String> words, String yaml, PrintStream out, PrintStream messages, UnaryOperator<String> environment,
            Function<LlmEndpoint, LlmClient> clients) {
        List<Facts.Told> told = IntStream.range(0, words.size() / 3)
                .mapToObj(i -> new Facts.Told(words.get(3 * i), words.get(3 * i + 1), words.get(3 * i + 2))).toList();
        if (told.stream().allMatch(one -> one.answer().isEmpty())) {
            messages.println("There is no answer to write down.");
            return 1;
        }
        OrgFile org = OrgFileReader.readForCharters(yaml);
        OrgFile.Model model = model(org);
        String routing = model.routing().orElseThrow();
        Facts.Added added = new Facts(clients.apply(endpoint(model, environment)), routing, position(org.top()))
                .add(told, LocalDate.now(), step -> messages.println(step + " ...\n"));
        messages.println(FactsText.of(added, routing));
        out.print(OrgFileEditor.withCharters(yaml, added.charters()));
        out.flush();
        return 0;
    }

    // ------------------------------------------------------------------ the review

    private static OrgFile.Model model(OrgFile org) {
        return model(org.model());
    }

    static OrgFile.Model model(Optional<OrgFile.Model> found) {
        return found.filter(model -> model.routing().isPresent()).orElseThrow(() -> new ReviewStopped(
                "The file names no model that chooses whom to ask, so OrgAsk asks everyone and charters don't matter for that. "
                        + "Add  routing:  under  model:  first."));
    }

    /** Where one question would go (FR-B11). It costs next to nothing, so it doesn't ask first. */
    private static void where(String question, OrgFile org, PrintStream out, UnaryOperator<String> environment, Function<LlmEndpoint, LlmClient> clients) {
        OrgFile.Model model = model(org);
        String routing = model.routing().orElseThrow();
        CaseLimits limits = CaseLimits.defaults();
        RoutePreview preview = new RoutePreview(clients.apply(endpoint(model, environment)), routing, position(org.top()), limits.maxDepth(), limits.maxFanOut());
        out.println("Your question and the charters go to your model provider, %s. Nobody in your company is asked.\n".formatted(URI.create(model.url()).getHost()));
        out.println(PreviewText.of(preview.run(question, step -> out.println(step + " ...\n")), routing));
    }

    private static CharterReview review(LlmClient client, OrgFile org) {
        CaseLimits limits = CaseLimits.defaults();
        return new CharterReview(client, model(org).routing().orElseThrow(), position(org.top()), limits.maxDepth(), limits.maxFanOut());
    }

    private static void estimate(OrgFile org, PrintStream out, UnaryOperator<String> environment) {
        OrgFile.Model model = model(org);
        endpoint(model, environment);   // a missing key is better known now
        out.println(ReviewText.of(review(null, org).estimate(), model.routing().orElseThrow(), URI.create(model.url()).getHost()));
        int missing = Drafter.withoutCharter(position(org.top())).size();
        if (missing > 0) {
            out.println("\n%s no charter yet. You'll be asked for one line about each, and it writes the charters."
                    .formatted(missing == 1 ? "1 position has" : missing + " positions have"));
        }
    }

    private static void review(String what, OrgFile org, PrintStream out, UnaryOperator<String> environment,
            Function<LlmEndpoint, LlmClient> clients) {
        OrgFile.Model model = model(org);
        String routing = model.routing().orElseThrow();
        CharterReview review = review(clients.apply(endpoint(model, environment)), org);
        Consumer<String> progress = step -> out.println(step + " ...");
        if (what.equals("review")) {
            out.println("\n" + ReviewText.of(review.run(progress), routing));
            return;
        }
        List<Facts.Told> missing = new ArrayList<>();
        Step step = review.suggest(progress, done -> {
            out.println("\n" + ReviewText.of(done, routing) + "\n");
            missing.addAll(Facts.missing(done));
        });
        switch (step) {
            case Suggestions suggestions -> suggestions(suggestions, routing, out);
            case Undecided open -> decisions(open, out);
        }
        missing.forEach(one -> out.println("Ask: " + one.title() + "\t" + one.question()));
    }

    /** The words after "Decide: " are for the person, everything else is for the script that asks them. */
    static void decisions(Undecided open, PrintStream out) {
        int all = open.decisions().size();
        for (int i = 0; i < all; i++) {
            Undecided.Decision decision = open.decisions().get(i);
            DecisionText.of(decision, i + 1, all).lines().forEach(line -> out.println("Decide: " + line));
            out.println("Others: " + titles(decision.anyoneElse()));
            out.println("Choose: " + titles(decision.candidates().stream().map(Undecided.Candidate::title).toList()));
        }
        if (open.more() > 0) {
            out.println("Decide: %d more to decide. They come up when you run this again.".formatted(open.more()));
        }
        out.println("State: " + UndecidedCode.of(open));
    }

    private static String titles(List<String> titles) {
        return titles.stream().map(ChartersCommand::oneLine).collect(Collectors.joining("\t"));
    }

    static String oneLine(String text) {
        return text.replaceAll("[\\p{Cntrl}\\s]+", " ");
    }

    private static void decided(Undecided open, List<String> owners, OrgFile org, PrintStream out, UnaryOperator<String> environment,
            Function<LlmEndpoint, LlmClient> clients) {
        OrgFile.Model model = model(org);
        Map<String, OrgFile.Position> positions = new HashMap<>();
        byTitle(org.top(), positions);
        List<String> titles = owners.stream().map(owner -> positions.keySet().stream()   // as they were printed
                .filter(title -> oneLine(title).equals(owner)).findFirst().orElse(owner)).toList();
        suggestions(review(clients.apply(endpoint(model, environment)), org).suggest(open, titles, step -> out.println(step + " ...")),
                model.routing().orElseThrow(), out);
    }

    private static void suggestions(Suggestions suggestions, String routing, PrintStream out) {
        out.println("\n" + SuggestionText.of(suggestions, routing));
        List<Suggestion> offered = SuggestionText.offered(suggestions);
        if (!offered.isEmpty()) {
            out.println("Code: " + SuggestionCode.of(offered));
        }
    }

    private static int apply(String code, String picked, String yaml, PrintStream out, PrintStream messages) {
        List<Suggestion> offered;
        List<Integer> numbers;
        boolean all = picked.strip().equalsIgnoreCase("all");
        try {
            offered = SuggestionCode.read(code);
            int last = offered.size();
            numbers = all ? IntStream.rangeClosed(1, last).boxed().toList()
                    : Arrays.stream(picked.strip().split("[,\\s]+")).map(Integer::valueOf).distinct().sorted().toList();
            if (numbers.stream().anyMatch(number -> number < 1 || number > last)) {
                throw new IllegalArgumentException(picked);
            }
        } catch (IllegalArgumentException e) {
            messages.println("Pick  all  or numbers from the list, such as  1 3");
            return 2;
        }
        Position top = position(OrgFileReader.readForCharters(yaml).top());
        List<Suggestion> chosen = numbers.stream().map(number -> offered.get(number - 1)).toList();
        List<Suggestion> fitting = Suggestion.fitting(top, chosen);
        if (fitting.isEmpty() || !all && fitting.size() < chosen.size()) {
            throw new ReviewStopped((chosen.size() == 1 ? "This change doesn't fit any more: the file has changed since. Review it again."
                    : "%s don't fit together, or the file has changed since. Pick fewer, or review it again.").formatted(picked.strip()));
        }
        Map<String, Charter> charters = Suggestion.charters(top, fitting).orElseThrow();
        out.print(OrgFileEditor.withCharters(yaml, charters));
        out.flush();
        messages.println("Changed the charter" + (charters.size() == 1 ? "" : "s") + " of "
                + charters.keySet().stream().sorted().collect(Collectors.joining(", ")) + ".");
        for (int number : numbers) {
            if (!fitting.contains(offered.get(number - 1))) {
                messages.println("Left out %d: it changes the same words as one before it.".formatted(number));
            }
        }
        if (!all && numbers.size() > 1 && numbers.size() < offered.size()) {
            messages.println("These changes were tested one by one, but not together. Review the file again to be sure.");
        }
        return 0;
    }

    static LlmEndpoint endpoint(OrgFile.Model model, UnaryOperator<String> environment) {
        try {
            return new LlmEndpoint(model.url(), new EnvSecretResolver(environment).resolve(model.key()));
        } catch (LlmException e) {
            throw new ReviewStopped("%s isn't set. Add it to .env, or change  key:  in the file."
                    .formatted(model.key().substring("env:".length())));
        }
    }

    static Position position(OrgFile.Position position) {
        return new Position(position.title(), position.charter(), switch (position.answeredBy()) {
            case PERSON -> BindingKind.HUMAN;
            case AGENT -> BindingKind.AGENT;
            case AGENT_AND_PERSON -> BindingKind.HYBRID;
        }, position.holder().isPresent(), position.reports().stream().map(ChartersCommand::position).toList());
    }
}
