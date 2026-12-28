package com.orgask.orchestration.agents;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.orgask.core.SensitivityLabel;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** ADR-0025 §2 and §3: which tools the model is offered, which calls may run, and how output is capped. */
class ToolPolicyTest {

    private static final List<Map<String, String>> PAYMENTS_AND_WEB = List.of(
            Map.of("owner", "acme", "repo", "payments-api"),
            Map.of("owner", "acme", "repo", "web"));

    private static final ToolSpec LIST_ISSUES = tool("list_issues", "owner", "repo", "state");
    private static final ToolSpec ISSUE_READ = tool("issue_read", "owner", "repo", "issue_number", "method");
    private static final ToolSpec SEARCH_CODE = tool("search_code", "query");
    private static final ToolSpec LIST_ISSUE_TYPES = tool("list_issue_types", "owner");
    private static final ToolSpec CREATE_ISSUE = tool("create_issue", "owner", "repo", "title");

    private static final List<ToolSpec> SERVER = List.of(LIST_ISSUES, ISSUE_READ, SEARCH_CODE, LIST_ISSUE_TYPES,
            CREATE_ISSUE);

    // --- What the model is offered (AC2) ---

    @Test
    void offersOnlyAllowedToolsThatTheServerHas() {
        ToolPolicy policy = policy(Set.of("list_issues", "issue_read", "get_commit"), PAYMENTS_AND_WEB);

        assertThat(policy.offered(SERVER)).containsExactly(LIST_ISSUES, ISSUE_READ);
    }

    @Test
    void neverOffersAToolLackingAScopedArgumentEvenIfAllowed() {
        ToolPolicy policy = policy(Set.of("list_issues", "search_code", "list_issue_types"), PAYMENTS_AND_WEB);

        assertThat(policy.offered(SERVER)).as("search_code has no owner/repo, list_issue_types no repo")
                .containsExactly(LIST_ISSUES);
    }

    @Test
    void withoutScopesEveryAllowedToolTheServerHasIsOffered() {
        ToolPolicy policy = policy(Set.of("search_code", "list_issue_types"), List.of());

        assertThat(policy.offered(SERVER)).containsExactly(SEARCH_CODE, LIST_ISSUE_TYPES);
    }

    @Test
    void aSchemaWithoutPropertiesHasNoScopedArguments() {
        ToolSpec bare = new ToolSpec("ping", "", Map.of("type", "object"));
        ToolPolicy policy = policy(Set.of("ping"), PAYMENTS_AND_WEB);

        assertThat(policy.offered(List.of(bare))).isEmpty();
    }

    // --- Which calls may run (AC3) ---

    @Test
    void allowsACallMatchingOneScopeExactly() {
        ToolPolicy policy = policy(Set.of("list_issues"), PAYMENTS_AND_WEB);

        ToolPolicy.Verdict verdict = policy.check(SERVER, "list_issues",
                Map.of("owner", "acme", "repo", "web", "state", "open"));

        assertThat(verdict.allowed()).isTrue();
        assertThat(verdict.scope()).as("the scope it ran under (ADR-0025 §8a)")
                .isEqualTo(Map.of("owner", "acme", "repo", "web"));
    }

    @Test
    void refusesARepositoryOutsideTheScopes() {
        ToolPolicy policy = policy(Set.of("list_issues"), PAYMENTS_AND_WEB);

        ToolPolicy.Verdict verdict = policy.check(SERVER, "list_issues", Map.of("owner", "acme", "repo", "other"));

        assertThat(verdict.allowed()).isFalse();
        assertThat(verdict.reason()).contains("not in this node's scopes");
    }

    @Test
    void refusesMixingTheValuesOfTwoScopes() {
        ToolPolicy policy = policy(Set.of("list_issues"), List.of(
                Map.of("owner", "acme", "repo", "payments-api"),
                Map.of("owner", "globex", "repo", "web")));

        assertThat(policy.check(SERVER, "list_issues", Map.of("owner", "acme", "repo", "web")).allowed())
                .as("acme/web is neither acme/payments-api nor globex/web").isFalse();
    }

    @Test
    void refusesACallMissingAScopedArgument() {
        ToolPolicy policy = policy(Set.of("list_issues"), PAYMENTS_AND_WEB);

        assertThat(policy.check(SERVER, "list_issues", Map.of("owner", "acme")).allowed()).isFalse();
    }

    @Test
    void refusesAScopedArgumentThatIsNotAString() {
        ToolPolicy policy = policy(Set.of("list_issues"), List.of(Map.of("owner", "acme", "repo", "7")));

        assertThat(policy.check(SERVER, "list_issues", Map.of("owner", "acme", "repo", 7)).allowed())
                .as("no coercion: the scope says \"7\", the call says 7").isFalse();
    }

    @Test
    void comparesScopeValuesExactly() {
        ToolPolicy policy = policy(Set.of("list_issues"), PAYMENTS_AND_WEB);

        assertThat(policy.check(SERVER, "list_issues", Map.of("owner", "ACME", "repo", "web")).allowed()).isFalse();
        assertThat(policy.check(SERVER, "list_issues", Map.of("owner", "acme ", "repo", "web")).allowed()).isFalse();
    }

    @Test
    void refusesAToolThatIsNotOffered() {
        ToolPolicy policy = policy(Set.of("list_issues", "search_code"), PAYMENTS_AND_WEB);

        assertThat(policy.check(SERVER, "create_issue", Map.of("owner", "acme", "repo", "web")).allowed())
                .as("not allowed").isFalse();
        assertThat(policy.check(SERVER, "search_code", Map.of("query", "repo:acme/web")).allowed())
                .as("allowed, but lacks the scoped arguments, so never offered").isFalse();
        assertThat(policy.check(SERVER, "get_secrets", Map.of()).allowed()).as("the server has no such tool").isFalse();
    }

    @Test
    void withoutScopesAnOfferedToolMayBeCalledWithAnyArguments() {
        ToolPolicy policy = policy(Set.of("search_code"), List.of());

        assertThat(policy.check(SERVER, "search_code", Map.of("query", "anything")).allowed()).isTrue();
        assertThat(policy.check(SERVER, "search_code", Map.of("query", "anything")).scope()).isEmpty();
    }

    // --- Output cap and limits (AC7) ---

    @Test
    void keepsOutputWithinTheCapAsIs() {
        ToolPolicy.Output output = ToolPolicy.cap("x".repeat(ToolPolicy.MAX_OUTPUT_CHARS));

        assertThat(output.text()).hasSize(ToolPolicy.MAX_OUTPUT_CHARS);
        assertThat(output.fullChars()).isEqualTo(ToolPolicy.MAX_OUTPUT_CHARS);
        assertThat(output.truncated()).isFalse();
    }

    @Test
    void cutsLongOutputAndRemembersItsFullSize() {
        ToolPolicy.Output output = ToolPolicy.cap("x".repeat(62_482));

        assertThat(output.text()).hasSize(ToolPolicy.MAX_OUTPUT_CHARS);
        assertThat(output.fullChars()).isEqualTo(62_482);
        assertThat(output.truncated()).isTrue();
    }

    @Test
    void countsCharactersAsPostgresDoesSoAnEmojiIsOne() {   // review finding: char_length counts code points
        ToolPolicy.Output short_ = ToolPolicy.cap("a😀b");
        ToolPolicy.Output full = ToolPolicy.cap("😀".repeat(ToolPolicy.MAX_OUTPUT_CHARS));

        assertThat(short_.fullChars()).isEqualTo(3);
        assertThat(short_.truncated()).isFalse();
        assertThat(full.fullChars()).isEqualTo(ToolPolicy.MAX_OUTPUT_CHARS);
        assertThat(full.truncated()).as("16000 emoji fit the column").isFalse();
    }

    @Test
    void removesTheZeroCharactersThatPostgresCannotStore() {   // #52: a UTF-16 file arrives as text full of them
        ToolPolicy.Output output = ToolPolicy.cap("h\0i\0");

        assertThat(output.text()).as("readable, so it can be quoted").isEqualTo("hi");
        assertThat(output.fullChars()).isEqualTo(2);
    }

    @Test
    void zeroCharactersDoNotUseUpTheCap() {   // #52, review finding
        ToolPolicy.Output output = ToolPolicy.cap("x\0".repeat(ToolPolicy.MAX_OUTPUT_CHARS));

        assertThat(output.text()).hasSize(ToolPolicy.MAX_OUTPUT_CHARS);
        assertThat(output.truncated()).isFalse();
    }

    @Test
    void cutsAtTheCapInCharactersNeverInsideOne() {
        String text = "x".repeat(ToolPolicy.MAX_OUTPUT_CHARS - 1) + "😀" + "tail";

        ToolPolicy.Output output = ToolPolicy.cap(text);

        assertThat(output.text()).isEqualTo("x".repeat(ToolPolicy.MAX_OUTPUT_CHARS - 1) + "😀");
        assertThat(output.fullChars()).isEqualTo(ToolPolicy.MAX_OUTPUT_CHARS + 4);
        assertThat(output.truncated()).isTrue();
    }

    @Test
    void theLimitsAreTheOnesTheAdrNames() {
        assertThat(ToolPolicy.MAX_ROUNDS).isEqualTo(5);
        assertThat(ToolPolicy.MAX_CALLS).isEqualTo(8);
        assertThat(ToolPolicy.CALL_TIMEOUT).hasSeconds(30);
        assertThat(ToolPolicy.MAX_OUTPUT_CHARS).isEqualTo(16_000);
    }

    // --- A grant is well formed ---

    @Test
    void rejectsAGrantWithoutTools() {
        assertThatThrownBy(() -> grant(Set.of(), List.of())).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsScopesNamingDifferentArguments() {
        assertThatThrownBy(() -> grant(Set.of("list_issues"), List.of(
                Map.of("owner", "acme", "repo", "web"), Map.of("owner", "acme"))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsAnEmptyScope() {
        assertThatThrownBy(() -> grant(Set.of("list_issues"), List.of(Map.of())))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static ToolPolicy policy(Set<String> tools, List<Map<String, String>> scopes) {
        return new ToolPolicy(grant(tools, scopes));
    }

    private static ToolGrant grant(Set<String> tools, List<Map<String, String>> scopes) {
        return new ToolGrant(UUID.randomUUID(), "GitHub", tools, scopes, SensitivityLabel.CONFIDENTIAL);
    }

    private static ToolSpec tool(String name, String... properties) {
        Map<String, Object> props = new java.util.LinkedHashMap<>();
        for (String p : properties) {
            props.put(p, Map.of("type", "string"));
        }
        return new ToolSpec(name, name + " description", Map.of("type", "object", "properties", props));
    }
}
