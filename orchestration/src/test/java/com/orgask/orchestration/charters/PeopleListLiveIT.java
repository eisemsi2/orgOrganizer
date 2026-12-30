package com.orgask.orchestration.charters;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.orgask.graph.BindingKind;
import com.orgask.llm.ApiKey;
import com.orgask.llm.LlmEndpoint;
import com.orgask.llm.OpenAiCompatibleLlmClient;
import com.orgask.orchestration.charters.PeopleList.Member;
import com.orgask.orchestration.charters.PeopleList.Person;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * ADR-0033 with a real model. Opt-in like {@code LlmLiveIT}, less than a cent: runs when {@code ORGASK_LIVE_LLM=true} and
 * {@code MODEL_API_KEY} is set, and is <b>skipped</b> otherwise.
 */
@Timeout(120)
class PeopleListLiveIT {

    private static final String LIST = """
            Uma Stone - runs the workshop (uma@workshop.test)
            Rob - head of production, rob@workshop.test
            \tKim - assembly: machines, night shifts. On holiday until Monday.
            \tSales rep: Ann
            \tSales rep: Lou
            \tRepairs: an AI agent
            Office - Pat, invoices and holidays""";

    @Test
    void aRealListBecomesAnOrg() {
        String key = System.getenv("MODEL_API_KEY");
        assumeTrue("true".equals(System.getenv("ORGASK_LIVE_LLM")), "set ORGASK_LIVE_LLM=true to call a real model");
        assumeTrue(key != null && !key.isBlank(), "set MODEL_API_KEY");
        String model = System.getenv().getOrDefault("ORGASK_LIVE_LLM_ROUTER_MODEL", "muse-ember-1.1");
        String url = System.getenv().getOrDefault("ORGASK_LIVE_LLM_BASE_URL", "https://api.meta.ai/v1");
        PeopleList.Read read;
        PeopleList.Read corrected;
        try (OpenAiCompatibleLlmClient client = new OpenAiCompatibleLlmClient(new LlmEndpoint(url, new ApiKey(key)), Duration.ofMinutes(1), 4)) {
            read = new PeopleList(client, model).read(LIST, List.of(), System.out::println);
            corrected = new PeopleList(client, model).read(LIST, List.of("The sales reps report to Pat, and Rob is called Rob Hill"), System.out::println);
        }
        System.out.println(PeopleListText.of(read, model) + "\n\n" + PeopleListText.of(corrected, model));

        assertThat(holders(read.top().reports())).containsExactly("Rob", "Pat");
        assertThat(read.top().reports()).allMatch(Member::guessed);
        Member rob = read.top().reports().getFirst();
        assertThat(holders(rob.reports())).containsExactly("Kim", "Ann", "Lou", "-");
        assertThat(rob.reports().getLast().answeredBy()).isEqualTo(BindingKind.AGENT);
        assertThat(rob.reports()).extracting(Member::title).contains("Sales rep - Ann", "Sales rep - Lou");
        assertThat(rob.reports().getFirst().about()).contains("machines", "night shifts");
        assertThat(read.people()).contains(new Person("Uma Stone", Optional.of("uma@workshop.test")));
        assertThat(String.join(" ", read.notUsed())).contains("holiday until Monday");

        assertThat(holders(corrected.top().reports().getLast().reports())).containsExactly("Ann", "Lou");
        assertThat(corrected.people()).contains(new Person("Rob Hill", Optional.of("rob@workshop.test")));
    }

    private static List<String> holders(List<Member> members) {
        return members.stream().map(member -> member.holder().map(Person::name).orElse("-")).toList();
    }
}
