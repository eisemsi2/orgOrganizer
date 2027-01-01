package com.orgask.setup;

import com.orgask.core.TenantId;
import com.orgask.persistence.TenantTransactions;
import com.orgask.setup.OrgFileException.Mistake;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Empties what old charters say, and why and by whom they were changed, for good (ADR-0036). It never touches the charter that a
 * position has now: a question could be routed with it at any moment. {@link CharterHistory#without} does the same with the history.
 */
public final class Erasure {

    private final TenantTransactions transactions;

    public Erasure(TenantTransactions transactions) {
        this.transactions = Objects.requireNonNull(transactions, "transactions");
    }

    /** @param code what {@link #erase} needs, so that nothing goes that nobody saw; empty if nothing says the words */
    public record Preview(String text, String code) {}

    private record Version(UUID id, UUID node, String title, int number, OffsetDateTime at, boolean inUse) {}

    private record Made(UUID id, int number, OffsetDateTime at, boolean author, boolean reasons) {}

    private record Found(List<Version> versions, List<Made> changes) {

        int texts() {
            return versions.size() + (int) changes.stream().filter(Made::author).count() + (int) changes.stream().filter(Made::reasons).count();
        }
    }

    /**
     * @param history of the file's charters; it's only read
     * @throws OrgFileException if a charter still says the words that a position has now
     */
    public Preview preview(String yaml, Words words, CharterHistory history) {
        OrgFile file = OrgFileReader.read(yaml);
        return preview(file, OrgSetup.companyFor(file.company(), OrgSetup.companies(transactions)), words, history);
    }

    Preview preview(OrgFile file, Optional<TenantId> company, Words words, CharterHistory history) {
        return preview(file, company.map(id -> transactions.inTenant(id, tx -> find(tx, words))).orElse(new Found(List.of(), List.of())), words, history);
    }

    private static Preview preview(OrgFile file, Found found, Words words, CharterHistory history) {
        List<String> inFile = file.charters().entrySet().stream().filter(entry -> words.in(entry.getValue())).map(Map.Entry::getKey).toList();
        if (!inFile.isEmpty()) {
            throw inUse(inFile, "in the file. Take it out there, and load the file");
        }
        List<String> inDatabase = found.versions().stream().filter(Version::inUse).map(Version::title).toList();
        if (!inDatabase.isEmpty()) {
            throw inUse(inDatabase, "in the running OrgAsk. Load the file first,");
        }
        List<String> stored = new ArrayList<>(found.versions().stream().map(version -> "%s, version %d of %s".formatted(
                CharterHistoryText.oneLine(version.title()), version.number(), CharterHistoryText.day(version.at()))).toList());
        found.changes().forEach(change -> stored.addAll(CharterHistoryText.whoAndWhy(change.number(), change.at(), change.author(), change.reasons())));
        List<String> recorded = CharterHistoryText.saying(history, words);
        if (stored.isEmpty() && recorded.isEmpty()) {
            return new Preview("Nothing old says this. Type it as it was written: \"0151 234\" doesn't find \"0151-234\".", "");
        }
        String places = places("in the database", stored) + places("in the history next to the file", recorded);
        return new Preview("These say it:\n\n" + places + "\nAll that each of them says goes, not only these words. The numbers and dates stay. "
                + "Nobody can bring it back, and \"restore\" can't either.", OrgSetup.code(places));
    }

    private static OrgFileException inUse(List<String> titles, String where) {
        return new OrgFileException(List.of(new Mistake(0, "%s still %s this %s with ./deploy/org.sh. Then run this again.".formatted(
                String.join(", ", titles), titles.size() == 1 ? "says" : "say", where))));
    }

    private static String places(String where, List<String> places) {
        return places.isEmpty() ? "" : "  " + where + "\n" + places.stream().map(place -> "    " + place + "\n").collect(Collectors.joining());
    }

    /**
     * Empties them in the database, and says so in the audit log.
     *
     * @return what to tell whoever ran it
     * @throws OrgFileException if this would now erase something else than the preview said
     */
    public String erase(String yaml, Words words, String code, CharterHistory history) {
        OrgFile file = OrgFileReader.read(yaml);
        return erase(file, OrgSetup.companyFor(file.company(), OrgSetup.companies(transactions)), words, code, history);
    }

    String erase(OrgFile file, Optional<TenantId> company, Words words, String code, CharterHistory history) {
        if (company.isEmpty()) {
            return erase(file, new Found(List.of(), List.of()), words, code, history, found -> {});
        }
        return transactions.inTenant(company.get(), tx -> {
            OrgSetup.lock(tx);
            return erase(file, find(tx, words), words, code, history, found -> empty(tx, new OrgStore(tx, company.get(), CharterHistory.EMPTY), found));
        });
    }

    private static String erase(OrgFile file, Found found, Words words, String code, CharterHistory history, Consumer<Found> empty) {
        Preview now = preview(file, found, words, history);
        if (now.code().isEmpty() || !now.code().equals(code)) {
            throw new OrgFileException(List.of(new Mistake(0, "This would now erase something else than what was listed. Nothing was erased: look at the list again.")));
        }
        empty.accept(found);
        int texts = found.texts();
        return texts == 0 ? "Nothing in the database said it." : "Erased %d text%s in the database.".formatted(texts, texts == 1 ? "" : "s");
    }

    private static void empty(JdbcClient tx, OrgStore store, Found found) {
        for (Version version : found.versions()) {
            tx.sql("""
                            update charter_versions set spec = '{}', source_text = null, summary = '', embedding = null, embedding_model = null, erased_at = now()
                            where id = ?""").param(version.id()).update();
            store.audit("charter.erased", "node", version.node(), Map.of("version", Integer.toString(version.number())));
        }
        for (Made change : found.changes()) {
            Map<String, String> details = Map.of("change", Integer.toString(change.number()));
            if (change.author()) {
                tx.sql("update charter_changes set made_by = null where id = ?").param(change.id()).update();
                store.audit("charter_change.author_erased", "charter_change", change.id(), details);
            }
            if (change.reasons()) {
                tx.sql("update charter_changes set reasons = '{}' where id = ?").param(change.id()).update();
                store.audit("charter_change.reasons_erased", "charter_change", change.id(), details);
            }
        }
    }

    /** Never in a private graph: nobody but its owner may learn that it exists (ADR-0010). */
    private static Found find(JdbcClient tx, Words words) {
        List<Version> versions = tx.sql("""
                        select v.id, v.node_id, n.title, v.version, v.created_at,
                               n.status = 'active' and v.version = (select max(version) from charter_versions where node_id = n.id) as in_use,
                               array(select value #>> '{}' from jsonb_path_query(v.spec, 'strict $.**') value where jsonb_typeof(value) = 'string')
                                   || v.summary || coalesce(v.source_text, '') as texts
                        from charter_versions v
                        join nodes n on n.id = v.node_id
                        join graphs g on g.id = n.graph_id and g.kind = 'canonical'
                        order by n.title, n.id, v.version""")
                .query((rs, row) -> saysIt(words, rs.getArray("texts").getArray()) ? Stream.of(new Version(rs.getObject("id", UUID.class), rs.getObject("node_id", UUID.class),
                        rs.getString("title"), rs.getInt("version"), rs.getObject("created_at", OffsetDateTime.class), rs.getBoolean("in_use"))) : Stream.<Version>empty())
                .list().stream().flatMap(found -> found).toList();
        List<Made> changes = tx.sql("""
                        select c.id, c.number, c.made_at, coalesce(c.made_by, '') as made_by, c.reasons
                        from charter_changes c join graphs g on g.id = c.graph_id and g.kind = 'canonical'
                        order by c.made_at, c.number""")
                .query((rs, row) -> new Made(rs.getObject("id", UUID.class), rs.getInt("number"), rs.getObject("made_at", OffsetDateTime.class),
                        words.in(rs.getString("made_by")), saysIt(words, rs.getArray("reasons").getArray())))
                .list().stream().filter(change -> change.author() || change.reasons()).toList();
        return new Found(versions, changes);
    }

    private static boolean saysIt(Words words, Object texts) {
        return Stream.of((String[]) texts).anyMatch(words::in);
    }
}
