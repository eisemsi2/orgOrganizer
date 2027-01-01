package com.orgask.app;

import com.orgask.app.api.DevIdentityProperties;
import com.orgask.authz.AuthzSchema;
import com.orgask.authz.spicedb.SpiceDbClient;
import com.orgask.authz.sync.OrgPermissions;
import com.orgask.core.TenantId;
import com.orgask.orchestration.workflow.WorkflowServer;
import com.orgask.persistence.TenantTransactions;
import java.net.URI;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfoService;
import org.flywaydb.core.api.MigrationState;
import org.flywaydb.core.api.output.ValidateOutput;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Looks at one item after the other. What one of them needs from another and doesn't get makes it unknown, not wrong (ADR-0038, 6). */
final class InstallationCheck {

    private static final String DATABASE = "Database";
    private static final String PERMISSIONS = "Permissions";
    private static final String QUESTIONS = "Questions";
    private static final String ORG = "Your org";
    static final String MODEL = "Model";
    static final String SLACK = "Slack";
    static final String PEOPLE = "People";
    /** For what may be true only just now: OrgAsk tells SpiceDB about a change every two seconds. */
    private static final Duration A_MOMENT = Duration.ofSeconds(3);

    record Company(TenantId id, String name, int positions) {}

    private final ApplicationContext settings;
    private final CheckCommand.Outside outside;
    private final Consumer<Finding> tell;
    private final DataSource database;
    private final TenantTransactions transactions;

    InstallationCheck(ApplicationContext settings, CheckCommand.Outside outside, Consumer<Finding> tell) {
        this.settings = settings;
        this.outside = outside;
        this.tell = tell;
        this.database = settings.getBean(DataSource.class);
        this.transactions = new TenantTransactions(database);
    }

    void run(boolean stopped) {
        if (stopped) {
            tell.accept(Finding.wrong("OrgAsk", "isn't running, or isn't ready yet", "first fix what's wrong below, if there is anything. Then docker compose up -d --wait. If that doesn't help, docker compose logs orgask says why"));
        }
        List<Company> companies = new ArrayList<>();
        boolean[] ready = {false};
        carefully(DATABASE, () -> {
            if (database()) {
                companies.addAll(companies());
                ready[0] = true;
            }
        });
        carefully(PERMISSIONS, () -> permissions(companies));
        carefully(QUESTIONS, () -> questions(stopped));
        carefully(ORG, () -> org(ready[0], companies));
        String missing = !ready[0] ? "can't be checked without the database" : companies.isEmpty() ? "can't be checked before there is an org" : "";
        if (missing.isEmpty()) {
            companies.forEach(company -> carefully(MODEL, () -> new ModelCheck(transactions, outside, tell).run(company, companies.size() > 1)));
        } else {
            tell.accept(Finding.unknown(MODEL, missing));
        }
        SlackCheck slack = new SlackCheck(settings.getBean(SlackProperties.class), outside, tell);
        carefully(SLACK, slack::tokens);
        if (!slack.off()) {
            carefully(PEOPLE, () -> slack.people(transactions, missing));
        }
        if (ready[0]) {
            companies.forEach(company -> carefully(ToolCheck.TOOLS, () -> new ToolCheck(transactions, outside, tell).run(company, companies.size() > 1)));
        } else {
            tell.accept(Finding.unknown(ToolCheck.TOOLS, missing));
        }
        carefully("Safety", this::safety);
    }

    /** An item that can't be checked doesn't hide the others. Only the kind of failure is printed: a message could say anything. */
    private void carefully(String item, Runnable look) {
        try {
            look.run();
        } catch (RuntimeException e) {
            tell.accept(Finding.unknown(item, "couldn't be checked (" + e.getClass().getSimpleName() + ")"));
        }
    }

    /** @return whether the other items can use it */
    private boolean database() {
        boolean superuser;
        try {
            superuser = JdbcClient.create(database).sql("select rolsuper or rolbypassrls from pg_roles where rolname = current_user").query(Boolean.class).single();
        } catch (RuntimeException e) {
            tell.accept(unusable(e));
            return false;
        }
        Flyway flyway = Flyway.configure().dataSource(database).locations("classpath:db/migration").ignoreMigrationPatterns("*:pending").load();
        MigrationInfoService tables = flyway.info();
        if (List.of(tables.all()).stream().anyMatch(step -> step.getState() == MigrationState.FUTURE_SUCCESS)) {
            tell.accept(Finding.wrong(DATABASE, "was used by a newer OrgAsk than this one", "use that version again. Going back needs a backup from before the update"));
            return false;
        }
        List<ValidateOutput> changed = flyway.validateWithResult().invalidMigrations;   // OrgAsk does the same when it starts, and then stops
        if (!changed.isEmpty()) {
            tell.accept(Finding.wrong(DATABASE, "was set up by another version than this one: step " + changed.getFirst().version + " is different",
                    "use the version of OrgAsk that it was last used with. docker compose logs orgask says more"));
            return false;
        }
        int missing = tables.pending().length;
        if (missing > 0) {
            tell.accept(Finding.wrong(DATABASE, "isn't up to date: " + (missing == 1 ? "1 step is missing" : missing + " steps are missing"),
                    "OrgAsk does that when it starts: docker compose restart orgask"));
            return false;
        }
        tell.accept(superuser ? Finding.wrong(DATABASE, "OrgAsk's user can bypass the wall between companies (superuser or BYPASSRLS)",
                "give it a user of its own, as in deploy/postgres-init.sh") : Finding.ok(DATABASE, "its tables are complete"));
        return true;
    }

    private Finding unusable(Throwable e) {
        String state = "";
        for (Throwable at = e; at != null; at = at.getCause()) {
            state = at instanceof SQLException sql && sql.getSQLState() != null ? sql.getSQLState() : state;
        }
        String user = settings.getEnvironment().getProperty("spring.datasource.username");
        if (state.startsWith("28")) {
            return Finding.wrong(DATABASE, "refuses the user " + user + " with the password in ORGASK_DB_PASSWORD",
                    "the password has to be the one from the very first start. Is .env a different one than then?");
        }
        if (state.equals("3D000")) {
            return Finding.wrong(DATABASE, "the server is there, but it has no such database", "correct ORGASK_DB_URL, or create the database (README, \"Running the app\")");
        }
        return Finding.wrong(DATABASE, "can't be reached" + address(), "docker compose up -d. If that doesn't help, docker compose logs postgres says why");
    }

    private String address() {
        try {
            URI url = URI.create(settings.getEnvironment().getProperty("spring.datasource.url", "").substring("jdbc:".length()));
            return url.getHost() == null ? "" : " at " + url.getHost() + (url.getPort() < 0 ? "" : ":" + url.getPort());
        } catch (RuntimeException e) {
            return "";
        }
    }

    private List<Company> companies() {
        return transactions.tenantIds().stream().map(id -> transactions.inTenant(id, tx -> tx.sql("""
                        select t.name, (select count(*) from nodes n join graphs g on g.id = n.graph_id
                                        where n.status = 'active' and g.kind = 'canonical') as positions
                        from tenants t where t.id = ?""").param(id.value())
                .query((rs, row) -> new Company(new TenantId(id.value()), rs.getString("name"), rs.getInt("positions"))).single())).toList();
    }

    private void permissions(List<Company> companies) {
        SpiceDbProperties spiceDb = settings.getBean(SpiceDbProperties.class);
        try (SpiceDbClient client = SpiceDbClient.connect(spiceDb.endpoint(), String.valueOf(spiceDb.presharedKey()), spiceDb.plaintext(), spiceDb.timeout())) {
            switch (client.state(AuthzSchema.text())) {
                case UNREACHABLE -> tell.accept(Finding.wrong(PERMISSIONS, "SpiceDB can't be reached at " + spiceDb.endpoint(),
                        "docker compose up -d. If that doesn't help, docker compose logs spicedb says why"));
                case KEY_REFUSED -> tell.accept(Finding.wrong(PERMISSIONS, "SpiceDB refuses the key in ORGASK_SPICEDB_KEY",
                        "OrgAsk and SpiceDB need the same one. Run docker compose up -d, which starts both with the one in .env"));
                case OTHER_SCHEMA -> tell.accept(Finding.wrong(PERMISSIONS, "SpiceDB doesn't have the rules of this version", "OrgAsk writes them when it starts: docker compose restart orgask. If that doesn't help, docker compose logs orgask says why"));
                case READY -> {
                    OrgPermissions permissions = new OrgPermissions(transactions, client);
                    List<Finding> different = companies.stream().map(company -> compare(permissions, company, companies.size() > 1))
                            .filter(finding -> finding.kind() != Finding.Kind.OK).toList();
                    different.forEach(tell);
                    if (different.isEmpty()) {
                        tell.accept(Finding.ok(PERMISSIONS, companies.isEmpty() ? "SpiceDB is ready" : "SpiceDB knows your org"));
                    }
                }
            }
        }
    }

    private Finding compare(OrgPermissions permissions, Company company, boolean several) {
        OrgPermissions.Comparison now = permissions.compare(company.id());
        for (int again = 0; again < 2 && now != OrgPermissions.Comparison.SAME; again++) {   // somebody may have loaded an org file just now
            outside.pause().accept(A_MOMENT);
            now = permissions.compare(company.id());
        }
        return switch (now) {
            case SAME -> Finding.ok(PERMISSIONS, "");
            case ON_ITS_WAY -> Finding.wrong(PERMISSIONS, of(company, several) + "SpiceDB hasn't heard of the latest changes to your org",
                    "OrgAsk tells it every two seconds while it's running. If this stays, docker compose logs orgask says why");
            case DIFFERENT -> Finding.wrong(PERMISSIONS, of(company, several) + "SpiceDB knows something else about your org than the database",
                    "docker compose exec -T postgres psql -U postgres orgask < deploy/refill-permissions.sql. OrgAsk then sends it everything again");
        };
    }

    private void questions(boolean stopped) {
        TemporalProperties temporal = settings.getBean(TemporalProperties.class);
        WorkflowServer.State state = outside.questions().apply(temporal.target(), temporal.namespace());
        for (int again = 0; again < 2 && state != WorkflowServer.State.WORKING && !(stopped && state == WorkflowServer.State.NOBODY_WORKS); again++) {   // it may have just started
            outside.pause().accept(A_MOMENT);
            state = outside.questions().apply(temporal.target(), temporal.namespace());
        }
        if (stopped && (state == WorkflowServer.State.WORKING || state == WorkflowServer.State.NOBODY_WORKS)) {   // Temporal remembers it for a while
            tell.accept(Finding.ok(QUESTIONS, "Temporal keeps them until OrgAsk is running"));
            return;
        }
        tell.accept(switch (state) {
            case WORKING -> Finding.ok(QUESTIONS, "OrgAsk is working on them");
            case NOBODY_WORKS -> Finding.wrong(QUESTIONS, "nobody works on them", "docker compose restart orgask. If that doesn't help, docker compose logs orgask says why");
            case STARTING -> Finding.unknown(QUESTIONS, "Temporal has only just started and can't say. They wait until then. Try again in a minute");
            case NO_NAMESPACE -> Finding.wrong(QUESTIONS, "Temporal has no namespace \"" + temporal.namespace() + "\"",
                    "docker compose up -d creates it. Without Docker: temporal operator namespace create -n " + temporal.namespace());
            case UNREACHABLE -> Finding.wrong(QUESTIONS, "Temporal can't be reached at " + temporal.target(),
                    "docker compose up -d. If that doesn't help, docker compose logs temporal says why");
        });
    }

    private void org(boolean ready, List<Company> companies) {
        if (!ready) {
            tell.accept(Finding.unknown(ORG, "can't be checked without the database"));
        } else if (companies.isEmpty()) {
            tell.accept(Finding.wrong(ORG, "there is none yet", "./deploy/charters.sh org.yaml and then ./deploy/org.sh org.yaml"));
        }
        companies.forEach(company -> tell.accept(Finding.ok(ORG, company.name() + ": " + (company.positions() == 1 ? "1 position" : company.positions() + " positions"))));
    }

    private void safety() {
        if (settings.getBean(DevIdentityProperties.class).enabled()) {
            tell.accept(Finding.wrong("Safety", "whoever reaches OrgAsk's port can act as anybody (ORGASK_DEV_IDENTITY)",
                    "that's only for a trial on your own machine. Start it without compose.dev.yaml: docker compose up -d"));
        }
    }

    /** "a", "a and b", or "a, b and c". */
    static String list(List<String> names) {
        return names.size() < 2 ? String.join("", names) : String.join(", ", names.subList(0, names.size() - 1)) + " and " + names.getLast();
    }

    static String of(Company company, boolean several) {
        return several ? company.name() + ": " : "";
    }
}
