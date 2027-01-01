package com.orgask.app;

import static com.orgask.app.InstallationCheck.MODEL;

import com.orgask.llm.EnvSecretResolver;
import com.orgask.llm.LlmClient;
import com.orgask.llm.LlmException;
import com.orgask.llm.LlmRequest;
import com.orgask.llm.LlmResult;
import com.orgask.llm.OutputSchema;
import com.orgask.llm.ReasoningEffort;
import com.orgask.orchestration.models.LlmProviderQueries;
import com.orgask.orchestration.models.ModelClients;
import com.orgask.orchestration.models.ProviderConfig;
import com.orgask.persistence.TenantTransactions;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

/** Asks every model that a company uses one tiny question, in the way OrgAsk asks (ADR-0038, 4). The question says nothing about the company. */
final class ModelCheck {

    private static final String NEW_KEY = "put it into .env, then run docker compose up -d";
    private static final String ORG_FILE = " in org.yaml, and load it with ./deploy/org.sh";

    private final TenantTransactions transactions;
    private final CheckCommand.Outside outside;
    private final Consumer<Finding> tell;

    ModelCheck(TenantTransactions transactions, CheckCommand.Outside outside, Consumer<Finding> tell) {
        this.transactions = transactions;
        this.outside = outside;
        this.tell = tell;
    }

    /** @param several whether the company has to be named */
    void run(InstallationCheck.Company company, boolean several) {
        String of = InstallationCheck.of(company, several);
        Map<ProviderConfig, Set<String>> used = transactions.inTenant(company.id(), new LlmProviderQueries()::modelsInUse);
        if (used.isEmpty()) {
            tell.accept(Finding.note(MODEL, of + "there is none, so OrgAsk chooses whom to ask by simple rules, and no agent can answer",
                    "add \"model\" to org.yaml as in deploy/org.example.yaml"));
        }
        used.forEach((provider, models) -> ask(of, provider, models));
    }

    private void ask(String of, ProviderConfig provider, Set<String> models) {
        Optional<String> name = EnvSecretResolver.name(provider.secretRef());
        if (name.isEmpty()) {
            tell.accept(Finding.wrong(MODEL, of + "key in org.yaml has to look like env:MODEL_API_KEY", "the key itself goes into .env. Write its name" + ORG_FILE));
            return;
        }
        String key = name.get();
        String host = provider.baseUrl().map(ModelCheck::host).orElse(provider.name());
        LlmClient client;
        try {
            client = new ModelClients(new EnvSecretResolver(outside.environment()), outside.models()).client(provider);
        } catch (LlmException e) {
            String value = outside.environment().apply(key);
            tell.accept(value == null || value.isBlank() ? Finding.wrong(MODEL, of + "the key is missing: " + key + " isn't set", NEW_KEY)
                    : Finding.wrong(MODEL, of + e.getMessage(), "correct it" + ORG_FILE));
            return;
        }
        List<String> answered = new ArrayList<>();
        for (String model : models) {
            Optional<LlmException> failure = failure(client, model);
            if (failure.isEmpty()) {
                answered.add(model);
                continue;
            }
            int status = failure.get().status().orElse(0);
            boolean form = failure.get().kind() == LlmException.Kind.INVALID_OUTPUT;
            tell.accept(wrong(of, model, host, key, status, form));
            if (!form && status != 400 && status != 404 && status != 422) {
                return;   // the key or the server: with another model it would be the same
            }
        }
        if (answered.size() == models.size()) {
            tell.accept(Finding.ok(MODEL, of + InstallationCheck.list(answered) + (answered.size() == 1 ? " answers at " : " answer at ") + host));
        }
    }

    private static Finding wrong(String of, String model, String host, String key, int status, boolean form) {
        String code = " (HTTP " + status + ")";
        if (form) {
            return Finding.wrong(MODEL, of + model + " answers, but not in the form that OrgAsk asks for",
                    "choose a model that can give answers as JSON with a schema" + ORG_FILE);
        }
        return switch (status) {
            case 0 -> Finding.wrong(MODEL, of + host + " can't be reached", "is the address in org.yaml right, and may this machine reach it?");
            case 401, 403 -> Finding.wrong(MODEL, of + host + " refuses the key in " + key + code, "get a new one from your provider and " + NEW_KEY);
            case 402, 429 -> Finding.wrong(MODEL, of + host + " says it's too much, or your credit is used up" + code, "look into your account there, or try again in a minute");
            case 404 -> Finding.wrong(MODEL, of + host + " doesn't know " + model + code, "correct the name or the address" + ORG_FILE);
            case 400, 422 -> Finding.wrong(MODEL, of + host + " refuses what OrgAsk asks " + model + code,
                    "either there's no such model, or it can't give answers as JSON with a schema. Choose another one" + ORG_FILE);
            default -> Finding.wrong(MODEL, of + host + " has a problem of its own" + code, "try again later");
        };
    }

    private static Optional<LlmException> failure(LlmClient client, String model) {
        try {
            LlmResult answer = client.complete(new LlmRequest(model, ReasoningEffort.LOW, "This is a test of the connection. Set working to true.", "Are you there?",
                    new OutputSchema("connection_test", OutputSchema.strictObject(Map.of("working", Map.of("type", "boolean")))), 2_000));
            return answer.json().get("working") instanceof Boolean ? Optional.empty()   // some servers take a schema and ignore it
                    : Optional.of(new LlmException(LlmException.Kind.INVALID_OUTPUT, "not what the schema says"));
        } catch (LlmException e) {
            return Optional.of(e);
        }
    }

    private static String host(String url) {
        try {
            return Optional.ofNullable(URI.create(url).getHost()).orElse(url);
        } catch (IllegalArgumentException e) {
            return url;
        }
    }
}
