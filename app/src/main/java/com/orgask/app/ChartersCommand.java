package com.orgask.app;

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
import com.orgask.orchestration.workflow.CaseLimits;
import com.orgask.setup.OrgFile;
import com.orgask.setup.OrgFileException;
import com.orgask.setup.OrgFileReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.function.Function;
import java.util.function.UnaryOperator;

/**
 * {@code charters estimate} and {@code charters review}, with the org file on standard input (ADR-0028). It needs only the
 * file and the model's key: no database, no server, and nothing is changed.
 */
final class ChartersCommand {

    private ChartersCommand() {}

    static boolean isMeant(String[] args) {
        return args.length > 0 && args[0].equals("charters");
    }

    /**
     * @param environment where {@code env:NAME} is looked up
     * @param clients     makes the client for the file's model
     * @return the exit code: 0 done, 1 refused or stopped, 2 not understood
     */
    static int run(List<String> args, InputStream file, PrintStream out, UnaryOperator<String> environment,
            Function<LlmEndpoint, LlmClient> clients) {
        boolean estimate = args.equals(List.of("charters", "estimate"));
        if (!estimate && !args.equals(List.of("charters", "review"))) {
            out.println("Usage: charters estimate < org.yaml, then charters review < org.yaml. ./deploy/charters.sh does both.");
            return 2;
        }
        try {
            OrgFile org = OrgFileReader.read(new String(file.readAllBytes(), StandardCharsets.UTF_8));
            OrgFile.Model model = org.model().filter(m -> m.routing().isPresent()).orElseThrow(() -> new ReviewStopped(
                    "The file names no model that chooses whom to ask, so OrgAsk asks everyone and charters don't matter for that. "
                            + "Add  routing:  under  model:  first."));
            String routing = model.routing().orElseThrow();
            CaseLimits limits = CaseLimits.defaults();
            LlmEndpoint endpoint = new LlmEndpoint(model.url(), key(model, environment));
            LlmClient client = estimate ? null : clients.apply(endpoint);
            CharterReview review = new CharterReview(client, routing, position(org.top()), limits.maxDepth(), limits.maxFanOut());
            out.println(estimate ? ReviewText.of(review.estimate(), routing, URI.create(model.url()).getHost())
                    : "\n" + ReviewText.of(review.run(step -> out.println(step + " ...")), routing));
            return 0;
        } catch (OrgFileException e) {
            out.println("The file has mistakes.");
            e.mistakes().forEach(mistake -> out.println("  " + mistake));
        } catch (ReviewStopped e) {
            out.println(e.getMessage());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return 1;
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
        return new Position(position.title(), position.charter().summary(), switch (position.answeredBy()) {
            case PERSON -> BindingKind.HUMAN;
            case AGENT -> BindingKind.AGENT;
            case AGENT_AND_PERSON -> BindingKind.HYBRID;
        }, position.holder().isPresent(), position.reports().stream().map(ChartersCommand::position).toList());
    }
}
