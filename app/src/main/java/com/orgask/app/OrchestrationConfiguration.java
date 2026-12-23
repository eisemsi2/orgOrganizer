package com.orgask.app;

import com.orgask.authz.Authorizer;
import com.orgask.orchestration.CaseService;
import com.orgask.orchestration.HoldPolicyService;
import com.orgask.orchestration.ToolSetupService;
import com.orgask.orchestration.HumanTaskService;
import com.orgask.orchestration.TenantSettingsService;
import com.orgask.orchestration.agents.AgentAnswerer;
import com.orgask.orchestration.agents.LlmAgentAnswerer;
import com.orgask.orchestration.aggregation.Aggregator;
import com.orgask.orchestration.notify.CaseResultNotifier;
import com.orgask.orchestration.notify.HumanTaskNotifier;
import com.orgask.orchestration.notify.LoggingCaseResultNotifier;
import com.orgask.orchestration.notify.LoggingHumanTaskNotifier;
import com.orgask.llm.EnvSecretResolver;
import com.orgask.llm.OpenAiCompatibleLlmClient;
import com.orgask.llm.SecretResolver;
import com.orgask.orchestration.agents.ToolGateway;
import com.orgask.tools.mcp.McpToolGateway;
import com.orgask.orchestration.models.Aggregators;
import com.orgask.orchestration.models.ModelClients;
import com.orgask.orchestration.models.Routers;
import com.orgask.orchestration.routing.RuleBasedRouter;
import com.orgask.orchestration.workflow.CaseActivitiesImpl;
import com.orgask.orchestration.workflow.OrchestrationWorker;
import com.orgask.persistence.TenantTransactions;
import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowClientOptions;
import io.temporal.serviceclient.WorkflowServiceStubs;
import io.temporal.serviceclient.WorkflowServiceStubsOptions;
import io.temporal.worker.WorkerFactory;
import java.time.Clock;
import java.util.concurrent.TimeUnit;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class OrchestrationConfiguration {

    @Bean(destroyMethod = "shutdown")
    WorkflowServiceStubs workflowServiceStubs(TemporalProperties properties) {
        return WorkflowServiceStubs.newServiceStubs(WorkflowServiceStubsOptions.newBuilder()
                .setTarget(properties.target())
                .build());
    }

    @Bean
    WorkflowClient workflowClient(WorkflowServiceStubs stubs, TemporalProperties properties) {
        return WorkflowClient.newInstance(stubs, WorkflowClientOptions.newBuilder()
                .setNamespace(properties.namespace())
                .build());
    }

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    SecretResolver secretResolver() {
        return EnvSecretResolver.system();
    }

    @Bean
    ModelClients modelClients(SecretResolver secrets, LlmProperties properties) {
        return new ModelClients(secrets,
                endpoint -> new OpenAiCompatibleLlmClient(endpoint, properties.timeout(), properties.maxRetries()));
    }

    @Bean
    Routers routers(ModelClients clients) {
        return new Routers(clients, new RuleBasedRouter());
    }

    /** Reaches MCP tool servers for agents (ADR-0025); only the tools-mcp module touches the MCP SDK. */
    @Bean
    ToolGateway toolGateway() {
        return new McpToolGateway();
    }

    @Bean
    AgentAnswerer agentAnswerer(ModelClients clients, ToolGateway tools) {
        return new LlmAgentAnswerer(clients::client, tools);
    }

    /** Without a chat channel, notices go to the log and people use the inbox API. */
    @Bean
    @ConditionalOnBooleanProperty(name = "orgask.slack.enabled", havingValue = false, matchIfMissing = true)
    HumanTaskNotifier humanTaskNotifier() {
        return new LoggingHumanTaskNotifier();
    }

    @Bean
    @ConditionalOnBooleanProperty(name = "orgask.slack.enabled", havingValue = false, matchIfMissing = true)
    CaseResultNotifier caseResultNotifier() {
        return new LoggingCaseResultNotifier();
    }

    @Bean
    CaseActivitiesImpl caseActivities(TenantTransactions transactions, Authorizer authorizer, Routers routers,
            ModelClients modelClients, AgentAnswerer agents, SecretResolver secrets, HumanTaskNotifier notifier,
            CaseResultNotifier results) {
        return new CaseActivitiesImpl(transactions, authorizer, routers,
                new Aggregators(modelClients, new Aggregator()), agents, secrets, notifier, results);
    }

    @Bean
    CaseService caseService(TenantTransactions transactions, Authorizer authorizer, WorkflowClient workflows, Clock clock) {
        return new CaseService(transactions, authorizer, workflows, clock);
    }

    @Bean
    HoldPolicyService holdPolicyService(TenantTransactions transactions, Authorizer authorizer) {
        return new HoldPolicyService(transactions, authorizer);
    }

    @Bean
    ToolSetupService toolSetupService(TenantTransactions transactions, Authorizer authorizer) {
        return new ToolSetupService(transactions, authorizer);
    }

    @Bean
    TenantSettingsService tenantSettingsService(TenantTransactions transactions, Authorizer authorizer) {
        return new TenantSettingsService(transactions, authorizer);
    }

    @Bean
    HumanTaskService humanTaskService(TenantTransactions transactions, Authorizer authorizer, WorkflowClient workflows) {
        return new HumanTaskService(transactions, authorizer, workflows);
    }

    @Bean
    WorkerLifecycle temporalWorkers(WorkflowClient client, CaseActivitiesImpl activities, TemporalProperties properties) {
        WorkerFactory factory = WorkerFactory.newInstance(client);
        OrchestrationWorker.register(factory, activities);
        return new WorkerLifecycle(factory, properties.workerEnabled());
    }

    /** Starts polling once the application context is ready; drains in-flight tasks on shutdown. */
    static final class WorkerLifecycle implements SmartLifecycle {

        private final WorkerFactory factory;
        private final boolean enabled;
        private volatile boolean running;

        WorkerLifecycle(WorkerFactory factory, boolean enabled) {
            this.factory = factory;
            this.enabled = enabled;
        }

        @Override
        public void start() {
            if (enabled) {
                factory.start();
            }
            running = true;
        }

        @Override
        public void stop() {
            if (enabled) {
                factory.shutdown();
                factory.awaitTermination(10, TimeUnit.SECONDS);
            }
            running = false;
        }

        @Override
        public boolean isRunning() {
            return running;
        }
    }
}
