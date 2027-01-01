package com.orgask.app;

import com.orgask.orchestration.charters.ReviewStopped;
import com.orgask.persistence.TenantTransactions;
import com.orgask.setup.CharterHistory;
import com.orgask.setup.Erasure;
import com.orgask.setup.OrgFileException;
import com.orgask.setup.OrgSetup;
import com.orgask.setup.Words;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.springframework.boot.Banner;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.TransactionException;

/**
 * {@code org preview} and {@code org apply <code>}, with the org file on standard input (ADR-0027 §2), and its history before
 * it if there is one (ADR-0035). {@code org erase <words>} shows which old charters say them, and with the code it empties those in the
 * database (ADR-0036). It uses the app's database settings and starts nothing else: no server, no workers, no Slack.
 */
final class OrgCommand {

    /** What {@code deploy/org.sh} looks for. */
    static final String CODE = "Code: ";
    /** It also looks for this: the history has to get what was edited by hand, before the file is applied. */
    static final String EDITED = "Edited: yes";

    private static final String USAGE = """
            Usage: org preview < org.yaml, then org apply <code> < org.yaml. ./deploy/org.sh does both.
                   org erase <words in base64> < org.yaml, then org erase <the same> <code> < org.yaml
                   org --history <its size in bytes> <one of these> < the history, and right after it org.yaml""";

    private OrgCommand() {}

    static boolean isMeant(String[] args) {
        return args.length > 0 && args[0].equals("org");
    }

    /**
     * @param args     may begin with the size of the history, which then comes before the file
     * @param settings Spring settings such as {@code --spring.datasource.url=…}, on top of the usual ones
     * @return the exit code: 0 done, 1 refused, 2 not understood
     */
    static int run(List<String> args, InputStream file, PrintStream out, String... settings) {
        try {
            if (args.size() < 4 || !args.get(1).equals("--history")) {
                return run(args, Optional.empty(), file, out, settings);
            }
            CharterHistory history = HistoryFile.read(args.get(2), file).history();
            return run(Stream.concat(Stream.of("org"), args.stream().skip(3)).toList(), Optional.of(history), file, out, settings);
        } catch (IllegalArgumentException e) {
            out.println(USAGE);
            return 2;
        } catch (ReviewStopped e) {
            out.println("Nothing was changed.\n" + e.getMessage());
            return 1;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static int run(List<String> args, Optional<CharterHistory> history, InputStream file, PrintStream out, String... settings) {
        boolean preview = args.equals(List.of("org", "preview"));
        boolean erase = (args.size() == 3 || args.size() == 4) && args.get(1).equals("erase");
        if (!preview && !erase && !(args.size() == 3 && args.subList(0, 2).equals(List.of("org", "apply")))) {
            out.println(USAGE);
            return 2;
        }
        Words words = erase ? ChartersCommand.words(args.get(2)) : null;
        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(Database.class)
                .web(WebApplicationType.NONE).bannerMode(Banner.Mode.OFF).logStartupInfo(false)
                .properties("logging.level.root=error").run(settings)) {
            TenantTransactions transactions = new TenantTransactions(context.getBean(DataSource.class));
            OrgSetup setup = new OrgSetup(transactions);
            String yaml = new String(file.readAllBytes(), StandardCharsets.UTF_8);
            if (erase && args.size() == 3) {
                Erasure.Preview result = new Erasure(transactions).preview(yaml, words, history.orElse(CharterHistory.EMPTY));
                out.println(result.text());
                if (!result.code().isEmpty()) {
                    out.println(CODE + result.code());
                }
            } else if (erase) {
                out.println(new Erasure(transactions).erase(yaml, words, args.get(3), history.orElse(CharterHistory.EMPTY)));
            } else if (preview) {
                OrgSetup.Preview result = setup.preview(yaml, history);
                out.println(result.text());
                if (!result.code().isEmpty()) {
                    out.println(CODE + result.code());
                }
                if (result.editedByHand()) {
                    out.println(EDITED);
                }
            } else {
                out.println(setup.apply(yaml, args.get(2), history.orElse(CharterHistory.EMPTY)));
            }
            return 0;
        } catch (OrgFileException e) {
            out.println("Nothing was changed.");
            e.mistakes().forEach(mistake -> out.println("  " + mistake));
        } catch (DataAccessException | TransactionException e) {
            out.println("Nothing was changed. The database refused it, or it isn't ready: OrgAsk creates its tables on its "
                    + "first start.\n  " + e.getMostSpecificCause().getMessage());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return 1;
    }

    /** Not a {@code @Configuration}, so that the application itself never picks it up. */
    @ImportAutoConfiguration(DataSourceAutoConfiguration.class)
    static class Database {}
}
