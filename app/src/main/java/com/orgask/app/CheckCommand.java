package com.orgask.app;

import com.orgask.app.api.DevIdentityProperties;
import com.orgask.channel.slack.BoltSlackApi;
import com.orgask.channel.slack.SlackApi;
import com.orgask.channel.slack.SlackSetup;
import com.orgask.channel.slack.SlackToken;
import com.orgask.llm.LlmClient;
import com.orgask.llm.LlmEndpoint;
import com.orgask.llm.OpenAiCompatibleLlmClient;
import com.orgask.orchestration.agents.ToolGateway;
import com.orgask.orchestration.workflow.WorkflowServer;
import com.orgask.tools.mcp.McpToolGateway;
import java.io.PrintStream;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import org.springframework.boot.Banner;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.NestedExceptionUtils;

/**
 * {@code check}: says what this installation is missing, and how to fix it (ADR-0038). It reads the same settings as the app and starts
 * nothing of it. {@code check stopped} is for {@code deploy/check.sh}, which knows that OrgAsk itself isn't running.
 */
final class CheckCommand {

    /** What the check asks Slack before it knows whether the tokens are any good. */
    interface SlackAccess {
        SlackSetup.Bot bot(SlackToken token);

        void connection(SlackToken token);

        SlackApi api(SlackToken token);
    }

    /**
     * Everything that a test replaces.
     *
     * @param questions the state of Temporal, by address and namespace
     */
    record Outside(UnaryOperator<String> environment, Function<LlmEndpoint, LlmClient> models, SlackAccess slack,
            BiFunction<String, String, WorkflowServer.State> questions, ToolGateway tools, Consumer<Duration> pause) {

        static Outside real() {
            return new Outside(System::getenv, endpoint -> new OpenAiCompatibleLlmClient(endpoint, Duration.ofSeconds(45), 1), new RealSlack(new SlackSetup()),
                    WorkflowServer::state, new McpToolGateway(), Outside::sleep);
        }

        private static void sleep(Duration time) {
            try {
                Thread.sleep(time);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted", e);
            }
        }
    }

    private record RealSlack(SlackSetup setup) implements SlackAccess {
        @Override
        public SlackSetup.Bot bot(SlackToken token) {
            return setup.bot(token);
        }

        @Override
        public void connection(SlackToken token) {
            setup.connection(token);
        }

        @Override
        public SlackApi api(SlackToken token) {
            return BoltSlackApi.connect(token);
        }
    }

    /** application.yaml sets this one apart. It would print what a tool server says, which can be anything. */
    private static final String QUIET = "--logging.level.io.modelcontextprotocol=off";

    private CheckCommand() {}

    static boolean isMeant(String[] args) {
        return args.length > 0 && args[0].equals("check");
    }

    /**
     * @param settings Spring settings such as {@code --spring.datasource.url=…}, on top of the usual ones
     * @return the exit code: 0 nothing is missing, 1 something is wrong or couldn't be checked, 2 not understood
     */
    static int run(List<String> args, PrintStream out, Outside outside, String... settings) {
        boolean stopped = args.equals(List.of("check", "stopped"));
        if (!stopped && !args.equals(List.of("check"))) {
            out.println("Usage: check. ./deploy/check.sh does it in the right place.");
            return 2;
        }
        List<Finding> findings = new ArrayList<>();
        Consumer<Finding> tell = finding -> {   // at once, because Slack can take a while
            findings.add(finding);
            out.print(finding.lines());
        };
        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(Settings.class)
                .web(WebApplicationType.NONE).bannerMode(Banner.Mode.OFF).logStartupInfo(false)
                .properties("logging.level.root=off", "spring.datasource.hikari.connection-timeout=5000")
                .run(Stream.concat(Stream.of(settings), Stream.of(QUIET)).toArray(String[]::new))) {
            new InstallationCheck(context, outside, tell).run(stopped);
        } catch (RuntimeException e) {
            tell.accept(Finding.wrong("Settings", unreadable(e), "correct it in .env, then run docker compose up -d"));
        }
        long wrong = findings.stream().filter(finding -> finding.kind() == Finding.Kind.WRONG).count();
        long unknown = findings.stream().filter(finding -> finding.kind() == Finding.Kind.UNKNOWN).count();
        out.println("\n" + summary(wrong, unknown));
        return wrong + unknown == 0 ? 0 : 1;
    }

    private static String summary(long wrong, long unknown) {
        String things = wrong == 1 ? "1 thing is wrong" : wrong + " things are wrong";
        return wrong + unknown == 0 ? "Nothing is missing." : unknown == 0 ? things + "."
                : wrong == 0 ? unknown + " couldn't be checked." : things + ", and " + unknown + " couldn't be checked.";
    }

    /** Never the value, and no message that could repeat it: somebody may have put a token in the wrong place. */
    private static String unreadable(RuntimeException failure) {
        for (Throwable at = failure; at != null; at = at.getCause()) {
            if (at instanceof BindException setting) {
                return setting.getName() + " has to be a " + setting.getTarget().getType().resolve(Object.class).getSimpleName() + ", and isn't";
            }
        }
        return "can't be read, probably ORGASK_DB_URL (" + NestedExceptionUtils.getMostSpecificCause(failure).getClass().getSimpleName() + ")";
    }

    /** Not a {@code @Configuration}, so that the application itself never picks it up. */
    @ImportAutoConfiguration(DataSourceAutoConfiguration.class)
    @EnableConfigurationProperties({SpiceDbProperties.class, TemporalProperties.class, SlackProperties.class, DevIdentityProperties.class})
    static class Settings {}
}
