package com.orgask.setup;

import com.orgask.core.TenantId;
import com.orgask.persistence.TenantTransactions;
import com.orgask.setup.OrgFileException.Mistake;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Shows and applies an org file (ADR-0027). */
public final class OrgSetup {

    private final TenantTransactions transactions;

    public OrgSetup(TenantTransactions transactions) {
        this.transactions = Objects.requireNonNull(transactions, "transactions");
    }

    /**
     * What applying a file would change.
     *
     * @param code         what {@link #apply} needs, so that nothing is applied that nobody saw; empty if nothing would change
     * @param editedByHand whether the file has charters that aren't in its history yet
     */
    public record Preview(String text, String code, boolean editedByHand) {}

    record Company(TenantId id, String name) {}

    /** @throws OrgFileException if the file can't be applied */
    public Preview preview(String yaml) {
        return preview(yaml, Optional.empty());
    }

    /**
     * @param history of the file's charters (ADR-0034); without one, the preview doesn't mention it
     * @throws OrgFileException if the file can't be applied
     */
    public Preview preview(String yaml, Optional<CharterHistory> history) {
        OrgFile file = OrgFileReader.read(yaml);
        return preview(file, companyFor(file.company(), companies()), history);
    }

    Preview preview(OrgFile file, Optional<TenantId> company) {
        return preview(file, company, Optional.empty());
    }

    private Preview preview(OrgFile file, Optional<TenantId> company, Optional<CharterHistory> history) {
        OrgPlan plan = company
                .map(id -> transactions.inTenant(id, tx -> OrgPlan.of(file, new OrgStore(tx, id, CharterHistory.EMPTY).read())))
                .orElseGet(() -> OrgPlan.of(file, CurrentOrg.NONE));
        String notes = plan.notes().stream().map("\n\n"::concat).collect(Collectors.joining());
        String origins = history.map(some -> origins(plan, file, some)).orElse("");
        boolean edited = history.filter(some -> !editedByHand(file, some).isEmpty()).isPresent();
        if (plan.changes().isEmpty()) {
            return new Preview("Nothing to change: the database already says what the file says." + notes + origins, "", edited);
        }
        return new Preview("%s: %s%n%n%s%s%n%nNothing has changed yet.".formatted(file.company(), count(plan), shown(plan), notes) + origins,
                code(plan), edited);
    }

    /** Which changes the new charters come from, and what no change has yet. */
    private static String origins(OrgPlan plan, OrgFile file, CharterHistory history) {
        if (history.changes().isEmpty()) {   // so everything in the file is new to it
            return "\n\nThere is no history of changes yet." + (plan.changes().isEmpty() ? "" : " If you apply this, it begins with the charters as they are now.");
        }
        Map<CharterChange, List<String>> titles = new TreeMap<>(Comparator.comparingInt(CharterChange::number));
        plan.changes().stream().flatMap(change -> switch (change) {
            case Change.NewPosition c -> Stream.of(c.position().title());
            case Change.CharterChanged c -> Stream.of(c.title());
            default -> Stream.<String>empty();
        }).forEach(title -> history.origin(title, file.charters().get(title))
                .ifPresent(change -> titles.computeIfAbsent(change, c -> new ArrayList<>()).add(title)));
        List<String> edited = editedByHand(file, history);
        return (titles.isEmpty() ? "" : "\n\nFrom the history:" + titles.entrySet().stream().map(entry -> "\n  change %d by %s, %s (%s)".formatted(
                entry.getKey().number(), CharterHistoryText.who(entry.getKey()),
                CharterHistoryText.why(entry.getKey()), few(entry.getValue()))).collect(Collectors.joining()))
                + (edited.isEmpty() ? "" : "\n\nEdited by hand, and in no change yet: " + String.join(", ", edited) + "."
                        + (plan.changes().isEmpty() ? "" : " If you apply this, that becomes change " + (history.changes().size() + 1) + "."));
    }

    private static String few(List<String> titles) {
        return titles.size() > 3 ? titles.size() + " charters" : String.join(", ", titles);
    }

    private static List<String> editedByHand(OrgFile file, CharterHistory history) {
        CharterHistory after = history.withEdits(file.charters(), new CharterHistory.Run(OffsetDateTime.now(), "somebody"));
        return after.equals(history) ? List.of() : List.copyOf(after.changes().getLast().charters().keySet());
    }

    /**
     * @param code the preview's code
     * @return what to tell whoever ran it
     * @throws OrgFileException if the file can't be applied, or would now change something else than the preview said
     */
    public String apply(String yaml, String code) {
        return apply(yaml, code, CharterHistory.EMPTY);
    }

    /** @param history says which change each new charter comes from (ADR-0035) */
    public String apply(String yaml, String code, CharterHistory history) {
        OrgFile file = OrgFileReader.read(yaml);
        return apply(file, code, companyFor(file.company(), companies()), history);
    }

    String apply(OrgFile file, String code, Optional<TenantId> company) {
        return apply(file, code, company, CharterHistory.EMPTY);
    }

    private String apply(OrgFile file, String code, Optional<TenantId> company, CharterHistory history) {
        TenantId tenant = company.orElseGet(TenantId::generate);
        return transactions.inTenant(tenant, tx -> {
            lock(tx);
            // While this waited for the lock, somebody else may have created the company.
            if (!companyFor(file.company(), companies(tx)).equals(company)) {
                throw somethingElse();
            }
            OrgStore store = new OrgStore(tx, tenant, history);
            OrgPlan plan = OrgPlan.of(file, company.isEmpty() ? CurrentOrg.NONE : store.read());
            if (plan.changes().isEmpty()) {
                return "Nothing to change.";
            }
            if (!code(plan).equals(code)) {
                throw somethingElse();
            }
            plan.changes().forEach(store::apply);
            return "Applied %s to %s.".formatted(count(plan), file.company()) + (company.isPresent() ? ""
                    : "%nIf Slack is on, /orgask works now, without a restart.".formatted());
        });
    }

    /** One at a time, until the transaction ends. */
    static void lock(JdbcClient tx) {
        tx.sql("select pg_advisory_xact_lock(hashtextextended('org-setup', 0))").query((rs, row) -> row).list();
    }

    private static OrgFileException somethingElse() {
        return new OrgFileException(List.of(new Mistake(0, "This would now change something else than the preview said. "
                + "Nothing was applied: look at the preview again.")));
    }

    /** The company a file means (ADR-0027 §11); empty if it's a new one. */
    static Optional<TenantId> companyFor(String name, List<Company> companies) {
        if (companies.size() <= 1) {
            return companies.stream().map(Company::id).findFirst();
        }
        List<Company> called = companies.stream().filter(company -> company.name().equals(name)).toList();
        if (called.size() != 1) {
            throw new OrgFileException(List.of(new Mistake(0, called.isEmpty()
                    ? "there is no company called " + name + ", and the database has several, so it's unclear which one this file is for"
                    : "the database has " + called.size() + " companies called " + name
                            + ", so it's unclear which one this file is for: rename one of them first")));
        }
        return Optional.of(called.getFirst().id());
    }

    /** {@code tenants} has no row-level security (V7), so any tenant's transaction can list them. */
    private List<Company> companies() {
        return companies(transactions);
    }

    static List<Company> companies(TenantTransactions transactions) {
        return transactions.inTenant(TenantId.generate(), OrgSetup::companies);
    }

    private static List<Company> companies(JdbcClient tx) {
        return tx.sql("select id, name from tenants order by id")
                .query((rs, row) -> new Company(new TenantId(rs.getObject("id", UUID.class)), rs.getString("name"))).list();
    }

    private static String count(OrgPlan plan) {
        return plan.changes().size() == 1 ? "1 change" : plan.changes().size() + " changes";
    }

    private static String shown(OrgPlan plan) {
        return plan.changes().stream().map(change -> change.toString().indent(2).stripTrailing())
                .collect(Collectors.joining("\n"));
    }

    private static String code(OrgPlan plan) {
        return code(shown(plan));
    }

    /** Stands for exactly what was shown. */
    static String code(String shown) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(shown.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash, 0, 4);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);   // every Java platform has SHA-256
        }
    }
}
