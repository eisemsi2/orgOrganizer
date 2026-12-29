package com.orgask.app;

import com.orgask.core.Charter;
import com.orgask.graph.BindingKind;
import com.orgask.llm.ApiKey;
import com.orgask.llm.EnvSecretResolver;
import com.orgask.llm.LlmClient;
import com.orgask.llm.LlmEndpoint;
import com.orgask.llm.LlmException;
import com.orgask.orchestration.charters.CharterReview;
import com.orgask.orchestration.charters.Position;
import com.orgask.orchestration.charters.ReviewStopped;
import com.orgask.orchestration.charters.ReviewText;
import com.orgask.orchestration.charters.Suggestion;
import com.orgask.orchestration.charters.SuggestionText;
import com.orgask.orchestration.charters.Suggestions;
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
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * The charters of an org file, which comes on standard input: {@code review} finds what is unclear (ADR-0028), {@code suggest}
 * also tests changes for it, and {@code apply} prints the file with the changes a person picked (ADR-0029). It needs only the
 * file and the model's key: no database and no server.
 */
final class ChartersCommand {

    private static final String USAGE = """
            Usage: charters estimate | review | suggest < org.yaml
                   charters apply <code> <all, or numbers such as "1 3"> < org.yaml
            ./deploy/charters.sh does all of it.""";

    private ChartersCommand() {}

    static boolean isMeant(String[] args) {
        return args.length > 0 && args[0].equals("charters");
    }

    /**
     * @param out         the result
     * @param messages    what {@code apply} has to say, because its result is the file itself
     * @param environment where {@code env:NAME} is looked up
     * @param clients     makes the client for the file's model
     * @return the exit code: 0 done, 1 refused or stopped, 2 not understood
     */
    static int run(List<String> args, InputStream file, PrintStream out, PrintStream messages, UnaryOperator<String> environment,
            Function<LlmEndpoint, LlmClient> clients) {
        boolean apply = args.size() == 4 && args.get(1).equals("apply");
        if (!apply && !(args.size() == 2 && List.of("estimate", "review", "suggest").contains(args.get(1)))) {
            out.println(USAGE);
            return 2;
        }
        PrintStream problems = apply ? messages : out;
        try {
            if (apply) {
                return apply(args.get(2), args.get(3), file.readAllBytes(), out, messages);
            }
            review(args.get(1), OrgFileReader.read(new String(file.readAllBytes(), StandardCharsets.UTF_8)), out, environment, clients);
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

    private static void review(String what, OrgFile org, PrintStream out, UnaryOperator<String> environment,
            Function<LlmEndpoint, LlmClient> clients) {
        OrgFile.Model model = org.model().filter(m -> m.routing().isPresent()).orElseThrow(() -> new ReviewStopped(
                "The file names no model that chooses whom to ask, so OrgAsk asks everyone and charters don't matter for that. "
                        + "Add  routing:  under  model:  first."));
        String routing = model.routing().orElseThrow();
        CaseLimits limits = CaseLimits.defaults();
        LlmEndpoint endpoint = new LlmEndpoint(model.url(), key(model, environment));
        LlmClient client = what.equals("estimate") ? null : clients.apply(endpoint);
        CharterReview review = new CharterReview(client, routing, position(org.top()), limits.maxDepth(), limits.maxFanOut());
        Consumer<String> progress = step -> out.println(step + " ...");
        switch (what) {
            case "estimate" -> out.println(ReviewText.of(review.estimate(), routing, URI.create(model.url()).getHost()));
            case "review" -> out.println("\n" + ReviewText.of(review.run(progress), routing));
            default -> {
                Suggestions suggestions = review.suggest(progress, done -> out.println("\n" + ReviewText.of(done, routing) + "\n"));
                out.println("\n" + SuggestionText.of(suggestions, routing));
                List<Suggestion> offered = SuggestionText.offered(suggestions);
                if (!offered.isEmpty()) {
                    out.println("Code: " + SuggestionCode.of(offered));
                }
            }
        }
    }

    private static int apply(String code, String picked, byte[] file, PrintStream out, PrintStream messages) {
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
        String yaml = new String(file, StandardCharsets.UTF_8);
        if (!Arrays.equals(yaml.getBytes(StandardCharsets.UTF_8), file)) {
            throw new ReviewStopped("The file isn't in UTF-8, so changing it could damage other text in it. Save it as UTF-8 first.");
        }
        Position top = position(OrgFileReader.read(yaml).top());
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

    private static ApiKey key(OrgFile.Model model, UnaryOperator<String> environment) {
        try {
            return new EnvSecretResolver(environment).resolve(model.key());
        } catch (LlmException e) {
            throw new ReviewStopped("%s isn't set. Add it to .env, or change  key:  in the file."
                    .formatted(model.key().substring("env:".length())));
        }
    }

    private static Position position(OrgFile.Position position) {
        return new Position(position.title(), position.charter(), switch (position.answeredBy()) {
            case PERSON -> BindingKind.HUMAN;
            case AGENT -> BindingKind.AGENT;
            case AGENT_AND_PERSON -> BindingKind.HYBRID;
        }, position.holder().isPresent(), position.reports().stream().map(ChartersCommand::position).toList());
    }
}
