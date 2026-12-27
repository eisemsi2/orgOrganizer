package com.orgask.orchestration.hold;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.orgask.orchestration.hold.ToolReview.Choice;
import com.orgask.orchestration.hold.ToolReview.Group;
import com.orgask.orchestration.hold.ToolReview.HeldClaim;
import com.orgask.orchestration.hold.ToolReview.Source;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** ADR-0025 §8a: held tool claims grouped by source, and group decisions resolved into per-claim ones. */
class ToolReviewTest {

    private static final Source PAYMENTS = new Source("GitHub", Map.of("repo", "payments-api", "owner", "acme"));
    private static final Source WEB = new Source("GitHub", Map.of("owner", "acme", "repo", "web"));
    private static final Source JIRA = new Source("Jira", Map.of());

    private static final UUID C1 = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID C2 = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final UUID C3 = UUID.fromString("00000000-0000-0000-0000-000000000003");
    private static final UUID C4 = UUID.fromString("00000000-0000-0000-0000-000000000004");

    private final ToolReview review = new ToolReview(List.of(
            new HeldClaim(C1, List.of(PAYMENTS), Optional.of("One security issue is open.")),
            new HeldClaim(C2, List.of(WEB), Optional.empty()),
            new HeldClaim(C3, List.of(PAYMENTS, PAYMENTS), Optional.empty()),
            new HeldClaim(C4, List.of(WEB, PAYMENTS), Optional.of("Both repositories have open work."))));

    // ------------------------------------------------------------------ AC18: groups

    @Test
    void claimsWithTheSameSourcesFormAGroupInTheOrderOfTheirFirstClaim() {
        assertThat(review.groups()).extracting(Group::id, Group::label, Group::claimIds).containsExactly(
                org.assertj.core.groups.Tuple.tuple("g1", "GitHub · acme/payments-api", List.of(C1, C3)),
                org.assertj.core.groups.Tuple.tuple("g2", "GitHub · acme/web", List.of(C2)),
                org.assertj.core.groups.Tuple.tuple("g3", "GitHub · acme/payments-api + GitHub · acme/web", List.of(C4)));
    }

    @Test
    void aGroupSaysHowManyOfItsClaimsHaveASummary() {
        assertThat(review.groups()).extracting(Group::withSummary).containsExactly(1, 0, 1);
    }

    @Test
    void claimsCitingNothingFormTheirOwnGroupSayingSo() {   // Q18: held after tool data, cited or not
        ToolReview mixed = new ToolReview(List.of(new HeldClaim(C1, List.of(), Optional.empty()),
                new HeldClaim(C2, List.of(PAYMENTS), Optional.empty()), new HeldClaim(C3, List.of(), Optional.empty())));

        assertThat(mixed.groups()).extracting(Group::id, Group::label, Group::claimIds).containsExactly(
                org.assertj.core.groups.Tuple.tuple("g1", ToolReview.NO_SOURCE, List.of(C1, C3)),
                org.assertj.core.groups.Tuple.tuple("g2", "GitHub · acme/payments-api", List.of(C2)));
        assertThat(ToolReview.NO_SOURCE).isEqualTo("No source cited");
    }

    @Test
    void aSourceWithoutScopeIsNamedByItsServer() {
        ToolReview jira = new ToolReview(List.of(new HeldClaim(C1, List.of(JIRA), Optional.empty())));

        assertThat(jira.groups()).singleElement().extracting(Group::label).isEqualTo("Jira");
    }

    @Test
    void scopeValuesAreShownInKeyOrderWhateverOrderTheyCameIn() {
        assertThat(PAYMENTS.label()).isEqualTo("GitHub · acme/payments-api");
    }

    // ------------------------------------------------------------------ AC19-20: resolving decisions

    @Test
    void aClaimsOwnActionOverridesItsGroups() {
        List<Choice> choices = review.resolve(Map.of("g1", "withhold"),
                List.of(new Choice(C3, "approve", null)));

        assertThat(choices).containsExactlyInAnyOrder(new Choice(C1, "withhold", null), new Choice(C3, "approve", null));
    }

    @Test
    void sendingAGroupsSummariesRewritesEachClaimThatHasOneAndWithholdsTheRest() {
        ToolReview payments = new ToolReview(List.of(
                new HeldClaim(C1, List.of(PAYMENTS), Optional.of("One security issue is open.")),
                new HeldClaim(C3, List.of(PAYMENTS), Optional.empty())));

        assertThat(payments.resolve(Map.of("g1", "summary"), List.of())).containsExactlyInAnyOrder(
                new Choice(C1, "rewrite", "One security issue is open."), new Choice(C3, "withhold", null));
    }

    @Test
    void aClaimsSummaryActionSendsItsSummary() {
        assertThat(review.resolve(Map.of(), List.of(new Choice(C4, "summary", null))))
                .containsExactly(new Choice(C4, "rewrite", "Both repositories have open work."));
    }

    @Test
    void claimsWithNeitherAnActionNorAGroupActionAreLeftOutAndSoWithheld() {
        assertThat(review.resolve(Map.of("g2", "approve"), List.of()))
                .containsExactly(new Choice(C2, "approve", null));
    }

    @Test
    void rewritesAndWithholdsPassThroughWithTheirText() {
        assertThat(review.resolve(Map.of(), List.of(new Choice(C1, "rewrite", "Not ready yet."),
                new Choice(C2, "withhold", null)))).containsExactlyInAnyOrder(
                new Choice(C1, "rewrite", "Not ready yet."), new Choice(C2, "withhold", null));
    }

    // ------------------------------------------------------------------ AC21: what is refused

    @Test
    void refusesWhatCannotBeResolved() {
        record Bad(String why, Map<String, String> groups, List<Choice> claims) {}
        for (Bad bad : List.of(
                new Bad("nothing decided", Map.of(), List.of()),
                new Bad("an unknown group", Map.of("g9", "approve"), List.of()),
                new Bad("a group rewrite: one text can't replace several statements", Map.of("g1", "rewrite"),
                        List.of()),
                new Bad("an unknown group action", Map.of("g1", "publish"), List.of()),
                new Bad("a summary the claim doesn't have", Map.of(), List.of(new Choice(C2, "summary", null))),
                new Bad("text on a summary", Map.of(), List.of(new Choice(C1, "summary", "Mine."))),
                new Bad("a claim that isn't held", Map.of(), List.of(new Choice(UUID.randomUUID(), "approve", null))),
                new Bad("a claim decided twice", Map.of(),
                        List.of(new Choice(C1, "approve", null), new Choice(C1, "withhold", null))))) {
            assertThatThrownBy(() -> review.resolve(bad.groups(), bad.claims())).as(bad.why())
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }
}
