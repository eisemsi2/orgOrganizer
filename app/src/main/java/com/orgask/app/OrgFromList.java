package com.orgask.app;

import com.orgask.core.Charter;
import com.orgask.llm.LlmClient;
import com.orgask.llm.LlmEndpoint;
import com.orgask.orchestration.charters.Draft;
import com.orgask.orchestration.charters.DraftText;
import com.orgask.orchestration.charters.Drafter;
import com.orgask.orchestration.charters.PeopleList;
import com.orgask.orchestration.charters.PeopleListText;
import com.orgask.orchestration.charters.ReviewStopped;
import com.orgask.setup.OrgFile;
import com.orgask.setup.OrgFileEditor;
import com.orgask.setup.OrgFileReader;
import com.orgask.setup.OrgFileWriter;
import java.io.PrintStream;
import java.net.URI;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.UnaryOperator;

/** The first org file, from a list of people (ADR-0033): {@code charters org} and {@code charters emails}. */
final class OrgFromList {

    private OrgFromList() {}

    /** What will be sent where, before anybody pastes anything. */
    static void before(String yaml, PrintStream out, UnaryOperator<String> environment) {
        OrgFile.Model model = ChartersCommand.model(OrgFileReader.readStart(yaml).model());
        ChartersCommand.endpoint(model, environment);   // a missing key is better known now
        out.println(PeopleListText.before(model.routing().orElseThrow(), URI.create(model.url()).getHost()));
    }

    /** @param said the list, and then what the person said about each result so far */
    static void org(List<String> said, String yaml, PrintStream out, PrintStream messages, UnaryOperator<String> environment,
            Function<LlmEndpoint, LlmClient> clients) {
        OrgFile.Start start = OrgFileReader.readStart(yaml);
        OrgFile.Model model = ChartersCommand.model(start.model());
        String routing = model.routing().orElseThrow();
        LlmClient client = clients.apply(ChartersCommand.endpoint(model, environment));
        Consumer<String> progress = step -> messages.println(step + " ...\n");
        PeopleList.Read read = new PeopleList(client, routing).read(said.getFirst(), said.subList(1, said.size()), progress);
        messages.println(PeopleListText.of(read, routing));

        OrgFile org = new OrgFile(start.company(), read.people().stream().map(OrgFromList::person).toList(), start.model(), position(read.top()));
        String file = OrgFileWriter.write(org);
        Map<String, String> about = new HashMap<>();
        about(read.top(), about);
        if (!about.isEmpty()) {
            messages.println();
            Draft draft = new Drafter(client, routing, ChartersCommand.position(org.top())).draft(about, LocalDate.now(), progress);
            // Everybody else is asked next. A manager who already had the topics below them in a charter wouldn't be.
            draft = new Draft(draft.changes().stream().filter(change -> about.containsKey(change.title())).toList(), draft.leftOut(), draft.asSaid(),
                    List.of(), draft.blocked().stream().filter(some -> about.containsKey(some.manager())).toList(), draft.used());
            messages.println(DraftText.of(draft, routing));
            file = OrgFileEditor.withCharters(file, draft.charters());
        }
        out.print(file);
        out.flush();
    }

    private static OrgFile.Person person(PeopleList.Person person) {
        return new OrgFile.Person(person.name(), person.email().orElse(""), false, Optional.empty(), 0);
    }

    private static OrgFile.Position position(PeopleList.Member member) {
        return new OrgFile.Position(member.title(), Optional.empty(), member.holder().map(holder -> holder.email().orElse(holder.name())),
                switch (member.answeredBy()) {
                    case AGENT -> OrgFile.AnsweredBy.AGENT;
                    case HYBRID -> OrgFile.AnsweredBy.AGENT_AND_PERSON;
                    default -> OrgFile.AnsweredBy.PERSON;
                }, new Charter("", Optional.empty(), Optional.empty()), member.reports().stream().map(OrgFromList::position).toList(), 0);
    }

    private static void about(PeopleList.Member member, Map<String, String> about) {
        if (!member.about().isEmpty()) {
            about.put(member.title(), member.about());
        }
        member.reports().forEach(report -> about(report, about));
    }

    /** Everybody without an address, one name on each line. */
    static void withoutEmail(String yaml, PrintStream out) {
        missing(yaml).forEach(person -> out.println(ChartersCommand.oneLine(person.name())));
    }

    static void emails(List<String> emails, String yaml, PrintStream out) {
        int missing = missing(yaml).size();
        if (missing != emails.size()) {
            throw new ReviewStopped("The file has changed: %d of its people have no address, but there are %d.".formatted(missing, emails.size()));
        }
        out.print(OrgFileEditor.withEmails(yaml, emails));
        out.flush();
    }

    private static List<OrgFile.Person> missing(String yaml) {
        return OrgFileReader.readUnfinished(yaml).people().stream().filter(person -> person.email().isEmpty()).toList();
    }
}
