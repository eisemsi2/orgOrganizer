package com.orgask.app;

import static com.orgask.app.InstallationCheck.PEOPLE;
import static com.orgask.app.InstallationCheck.SLACK;

import com.orgask.channel.slack.ServedCompany;
import com.orgask.channel.slack.SlackException;
import com.orgask.channel.slack.SlackPeople;
import com.orgask.channel.slack.SlackPeople.Unreachable;
import com.orgask.channel.slack.SlackSetup;
import com.orgask.channel.slack.SlackToken;
import com.orgask.core.TenantId;
import com.orgask.llm.EnvSecretResolver;
import com.orgask.persistence.TenantTransactions;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

/** Both tokens of the Slack app, and whether everybody who holds a position gets its messages (ADR-0038). */
final class SlackCheck {

    private static final Duration UNTIL_SLACK_LISTENS = Duration.ofSeconds(10);
    private static final String RESTART = ". Put it into .env, then run docker compose up -d";
    private static final String BOT = "in your Slack app, under \"OAuth & Permissions\", copy the \"Bot User OAuth Token\"" + RESTART;
    private static final String APP = "in your Slack app, under \"Basic Information\", create an \"App-Level Token\" with the scope connections:write" + RESTART;

    private final SlackProperties settings;
    private final CheckCommand.Outside outside;
    private final Consumer<Finding> tell;
    /** Set as soon as people can be looked up with it. */
    private Optional<SlackToken> usable = Optional.empty();
    private String workspace;

    SlackCheck(SlackProperties settings, CheckCommand.Outside outside, Consumer<Finding> tell) {
        this.settings = settings;
        this.outside = outside;
        this.tell = tell;
    }

    boolean off() {
        return !settings.enabled();
    }

    void tokens() {
        if (off()) {
            tell.accept(Finding.note(SLACK, "is off, so nobody gets a message about a question", "docs/try-it/slack.md says how to turn it on"));
            return;
        }
        Optional<String> name = Optional.empty();
        Optional<SlackToken> bot = token("orgask.slack.bot-token-ref", settings.botTokenRef(), "SLACK_BOT_TOKEN", "xoxb-", BOT);
        if (bot.isPresent()) {
            try {
                name = bot(bot.get());
            } catch (SlackException e) {
                tell.accept(refused(e, settings.botTokenRef(), BOT));
            }
        }
        Optional<SlackToken> app = token("orgask.slack.app-token-ref", settings.appTokenRef(), "SLACK_APP_TOKEN", "xapp-", APP);
        if (app.isPresent()) {
            try {
                outside.slack().connection(app.get());
                name.ifPresent(known -> tell.accept(Finding.ok(SLACK, "the workspace " + known + ", and both tokens may do what they have to")));
            } catch (SlackException e) {
                tell.accept(refused(e, settings.appTokenRef(), APP));
            }
        }
    }

    /** @return the workspace's name if nothing is wrong */
    private Optional<String> bot(SlackToken token) {
        SlackSetup.Bot bot = outside.slack().bot(token);
        if (!bot.missingScopes().isEmpty()) {
            List<String> missing = bot.missingScopes();
            tell.accept(Finding.wrong(SLACK, "your Slack app lacks the " + (missing.size() == 1 ? "scope " : "scopes ") + InstallationCheck.list(missing), "add what's missing under \"OAuth & Permissions\", and install the app again"));
            return Optional.empty();
        }
        try {
            workspace = SlackConfiguration.workspaceId(settings, bot::workspace);
        } catch (IllegalStateException e) {
            tell.accept(Finding.wrong(SLACK, e.getMessage(), ""));
            return Optional.empty();
        }
        usable = Optional.of(token);
        return Optional.of(bot.workspace().name());
    }

    private Optional<SlackToken> token(String setting, String reference, String usually, String prefix, String fix) {
        if (EnvSecretResolver.name(reference).isEmpty()) {
            tell.accept(Finding.wrong(SLACK, setting + " has to look like env:" + usually, "leave this setting out, and put the token into .env as " + usually));
            return Optional.empty();
        }
        String value = outside.environment().apply(variable(reference));
        if (value == null || value.isBlank()) {
            tell.accept(Finding.wrong(SLACK, variable(reference) + " isn't set", fix));
        } else if (!value.strip().startsWith(prefix)) {
            tell.accept(Finding.wrong(SLACK, variable(reference) + " has to begin with " + prefix, "the two tokens are easy to mix up. For this one: " + fix));
        } else {
            return Optional.of(new SlackToken(value.strip()));
        }
        return Optional.empty();
    }

    private static Finding refused(SlackException e, String reference, String fix) {
        return e.retryable() ? Finding.wrong(SLACK, "can't be reached, or has a problem (" + e.getMessage() + ")", "try again in a minute. May this machine reach slack.com?")
                : Finding.wrong(SLACK, "refuses the token in " + variable(reference) + " (" + e.getMessage() + ")", fix);
    }

    private static String variable(String reference) {
        return EnvSecretResolver.name(reference).orElseThrow();
    }

    /** @param missing what has to be there first, or empty */
    void people(TenantTransactions transactions, String missing) {
        if (!missing.isEmpty() || usable.isEmpty()) {
            tell.accept(Finding.unknown(PEOPLE, missing.isEmpty() ? "can't be checked without Slack" : missing));
            return;
        }
        TenantId company;
        try {
            company = new ServedCompany(transactions, Optional.ofNullable(settings.tenantId()).map(TenantId::new)).get().orElseThrow();
        } catch (IllegalStateException e) {
            tell.accept(Finding.wrong(PEOPLE, e.getMessage(), ""));
            return;
        }
        SlackPeople.Result result;
        try {
            result = new SlackPeople(transactions, outside.slack().api(usable.get()), workspace, () -> outside.pause().accept(UNTIL_SLACK_LISTENS)).look(company);
        } catch (SlackException e) {
            tell.accept(Finding.unknown(PEOPLE, "Slack stopped answering (" + e.getMessage() + "). Try again in a few minutes"));
            return;
        }
        result.unreachable().forEach(one -> tell.accept(unreachable(one)));
        if (result.unreachable().isEmpty()) {
            tell.accept(switch (result.people()) {
                case 0 -> Finding.note(PEOPLE, "nobody holds a position, so only agents answer", "");
                case 1 -> Finding.ok(PEOPLE, "Slack knows the one person who holds a position");
                case 2 -> Finding.ok(PEOPLE, "Slack knows both people who hold a position");
                default -> Finding.ok(PEOPLE, "Slack knows all " + result.people() + " people who hold a position");
            });
        }
    }

    private static Finding unreachable(Unreachable one) {
        String load = " in org.yaml and load it with ./deploy/org.sh";
        String who = one.name() + " (" + String.join(", ", one.positions()) + ") never hears about a question: ";
        String account = "the Slack account with " + one.email();
        return switch (one.problem()) {
            case NOBODY -> Finding.wrong(PEOPLE, who + "nobody in Slack has the address " + one.email(),
                    "correct the address" + load + ", or invite " + one.name() + " to Slack");
            case NOT_A_FULL_MEMBER -> Finding.wrong(PEOPLE, who + account + " is a guest, a bot or deactivated",
                    "make it a full member, or give the position to somebody else" + load);
            case OTHER_WORKSPACE -> Finding.wrong(PEOPLE, who + account + " belongs to another workspace", "invite " + one.name() + " to this one");
            case LINKED_TO_SOMEBODY_ELSE -> Finding.wrong(PEOPLE, who + account + " still belongs to " + one.link().orElseThrow().person() + " in OrgAsk",
                    "if that's out of date, docker compose exec postgres psql -U postgres orgask -c \"delete from chat_identities where external_user_id = '"
                            + one.link().orElseThrow().account() + "'\". OrgAsk then links it to " + one.name());
            case DEACTIVATED -> Finding.wrong(PEOPLE, who + "this person is deactivated in OrgAsk", "give the position to somebody else" + load);
        };
    }
}
