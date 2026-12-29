package com.orgask.setup;

import com.orgask.core.TenantId;
import com.orgask.persistence.TenantTransactions;
import com.orgask.setup.OrgFileException.Mistake;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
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
     * @param code what {@link #apply} needs, so that nothing is applied that nobody saw; empty if nothing would change
     */
    public record Preview(String text, String code) {}

    record Company(TenantId id, String name) {}

    /** @throws OrgFileException if the file can't be applied */
    public Preview preview(String yaml) {
        OrgFile file = OrgFileReader.read(yaml);
        return preview(file, companyFor(file.company(), companies()));
    }

    Preview preview(OrgFile file, Optional<TenantId> company) {
        OrgPlan plan = company
                .map(id -> transactions.inTenant(id, tx -> OrgPlan.of(file, new OrgStore(tx, id).read())))
                .orElseGet(() -> OrgPlan.of(file, CurrentOrg.NONE));
        String notes = plan.notes().stream().map("\n\n"::concat).collect(Collectors.joining());
        if (plan.changes().isEmpty()) {
            return new Preview("Nothing to change: the database already says what the file says." + notes, "");
        }
        return new Preview("%s: %s%n%n%s%s%n%nNothing has changed yet.".formatted(file.company(), count(plan), shown(plan), notes),
                code(plan));
    }

    /**
     * @param code the preview's code
     * @return what to tell whoever ran it
     * @throws OrgFileException if the file can't be applied, or would now change something else than the preview said
     */
    public String apply(String yaml, String code) {
        OrgFile file = OrgFileReader.read(yaml);
        return apply(file, code, companyFor(file.company(), companies()));
    }

    String apply(OrgFile file, String code, Optional<TenantId> company) {
        TenantId tenant = company.orElseGet(TenantId::generate);
        return transactions.inTenant(tenant, tx -> {
            tx.sql("select pg_advisory_xact_lock(hashtextextended('org-setup', 0))").query((rs, row) -> row).list();
            // While this waited for the lock, somebody else may have created the company.
            if (!companyFor(file.company(), companies(tx)).equals(company)) {
                throw somethingElse();
            }
            OrgStore store = new OrgStore(tx, tenant);
            OrgPlan plan = OrgPlan.of(file, company.isEmpty() ? CurrentOrg.NONE : store.read());
            if (plan.changes().isEmpty()) {
                return "Nothing to change.";
            }
            if (!code(plan).equals(code)) {
                throw somethingElse();
            }
            plan.changes().forEach(store::apply);
            return "Applied %s to %s.".formatted(count(plan), file.company()) + (company.isPresent() ? ""
                    : "%nFor Slack, add this to .env: ORGASK_SLACK_TENANT_ID=%s".formatted(tenant));
        });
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

    /** Stands for exactly the changes that were shown. */
    private static String code(OrgPlan plan) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(shown(plan).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash, 0, 4);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);   // every Java platform has SHA-256
        }
    }
}
