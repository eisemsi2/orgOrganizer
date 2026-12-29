package com.orgask.app;

import com.orgask.persistence.TenantTransactions;
import com.orgask.setup.OrgFileException;
import com.orgask.setup.OrgSetup;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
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
 * {@code org preview} and {@code org apply <code>}, with the org file on standard input (ADR-0027 §2). It uses the app's
 * database settings and starts nothing else: no server, no workers, no Slack.
 */
final class OrgCommand {

    /** What {@code deploy/org.sh} looks for. */
    static final String CODE = "Code: ";

    private OrgCommand() {}

    static boolean isMeant(String[] args) {
        return args.length > 0 && args[0].equals("org");
    }

    /** @param settings Spring settings such as {@code --spring.datasource.url=…}, on top of the usual ones
     *  @return the exit code: 0 done, 1 refused, 2 not understood */
    static int run(List<String> args, InputStream file, PrintStream out, String... settings) {
        boolean preview = args.equals(List.of("org", "preview"));
        if (!preview && !(args.size() == 3 && args.subList(0, 2).equals(List.of("org", "apply")))) {
            out.println("Usage: org preview < org.yaml, then org apply <code> < org.yaml. ./deploy/org.sh does both.");
            return 2;
        }
        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(Database.class)
                .web(WebApplicationType.NONE).bannerMode(Banner.Mode.OFF).logStartupInfo(false)
                .properties("logging.level.root=error").run(settings)) {
            OrgSetup setup = new OrgSetup(new TenantTransactions(context.getBean(DataSource.class)));
            String yaml = new String(file.readAllBytes(), StandardCharsets.UTF_8);
            if (preview) {
                OrgSetup.Preview result = setup.preview(yaml);
                out.println(result.text());
                if (!result.code().isEmpty()) {
                    out.println(CODE + result.code());
                }
            } else {
                out.println(setup.apply(yaml, args.get(2)));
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
