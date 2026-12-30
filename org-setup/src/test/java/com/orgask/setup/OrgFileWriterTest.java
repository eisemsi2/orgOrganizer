package com.orgask.setup;

import static org.assertj.core.api.Assertions.assertThat;

import com.orgask.core.Charter;
import com.orgask.setup.OrgFile.AnsweredBy;
import com.orgask.setup.OrgFile.Model;
import com.orgask.setup.OrgFile.Person;
import com.orgask.setup.OrgFile.Position;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** ADR-0033: a new org file, as a person would write it. */
class OrgFileWriterTest {

    private static final Model MODEL = new Model("https://api.meta.ai/v1", "env:MODEL_API_KEY", Optional.of("muse-spark-1.3"), Optional.of("muse-ember-1.1"));

    @Test
    void itLooksLikeTheExample() {
        OrgFile file = new OrgFile("Coffee machines", List.of(person("Mia Kern", "mia@coffee.test"), person("Tom", "")), Optional.of(MODEL),
                position("Founder", "mia@coffee.test", AnsweredBy.PERSON,
                        position("Head of Customers", "Tom", AnsweredBy.PERSON,
                                position("Support", "Tom", AnsweredBy.AGENT_AND_PERSON),
                                position("Billing", null, AnsweredBy.AGENT)),
                        position("Office", null, AnsweredBy.PERSON)));

        String yaml = OrgFileWriter.write(file);

        assertThat(yaml).isEqualTo("""
                company: Coffee machines

                people:
                  mia-kern: { name: Mia Kern, email: mia@coffee.test }
                  tom: { name: Tom, email: }

                model:
                  url: https://api.meta.ai/v1
                  key: env:MODEL_API_KEY
                  agents: muse-spark-1.3
                  routing: muse-ember-1.1

                org:
                  title: Founder
                  held by: mia-kern
                  reports:
                    - title: Head of Customers
                      held by: tom
                      reports:
                        - title: Support
                          held by: tom
                          answered by: agent and person
                        - title: Billing
                          answered by: agent
                    - title: Office
                      held by: nobody
                """);
        assertThat(withoutLines(OrgFileReader.readUnfinished(yaml))).isEqualTo(file);
    }

    @Test
    void everythingIsReadAsItWasWritten() {
        List<Person> people = List.of(person("Dr. O'Neil, \"Bo\"", "bo@x.test"), person("Frau Größe-Özil", ""), person("null", ""), person("Nobody", ""),
                person("李 雷", ""), person("Ann", "ann@x.test"), person("ann", "ann2@x.test"), person("{ x: y }", ""), person("#1", ""), person("...", ""));
        OrgFile file = new OrgFile("A: B # C", people, Optional.empty(), position("- Chief: \"all\"", "Frau Größe-Özil", AnsweredBy.PERSON,
                position("yes", "null", AnsweredBy.PERSON), position("2027", "ann2@x.test", AnsweredBy.PERSON), position("C:\\new", "...", AnsweredBy.PERSON),
                position("*all & more", "Nobody", AnsweredBy.PERSON), position("'t Hooft", "{ x: y }", AnsweredBy.PERSON)));

        assertThat(withoutLines(OrgFileReader.readUnfinished(OrgFileWriter.write(file)))).isEqualTo(file);
    }

    @Test
    void noShortNameIsThereTwiceOrReserved() {
        String yaml = OrgFileWriter.write(new OrgFile("X", List.of(person("Ann", "1@x.test"), person("ann", "2@x.test"), person("Nobody", "3@x.test"), person("???", "4@x.test")),
                Optional.empty(), position("CEO", "2@x.test", AnsweredBy.PERSON)));

        assertThat(yaml).contains("  ann: {", "  ann-2: {", "  nobody-2: {", "  person: {", "held by: ann-2\n");
    }

    private static Person person(String name, String email) {
        return new Person(name, email, false, Optional.empty(), 0);
    }

    private static Position position(String title, String holder, AnsweredBy answeredBy, Position... reports) {
        return new Position(title, Optional.empty(), Optional.ofNullable(holder), answeredBy, new Charter("", Optional.empty(), Optional.empty()), List.of(reports), 0);
    }

    private static OrgFile withoutLines(OrgFile file) {
        return new OrgFile(file.company(), file.people().stream().map(one -> person(one.name(), one.email())).toList(), file.model(), withoutLines(file.top()));
    }

    private static Position withoutLines(Position position) {
        return new Position(position.title(), position.formerly(), position.holder(), position.answeredBy(), position.charter(),
                position.reports().stream().map(OrgFileWriterTest::withoutLines).toList(), 0);
    }
}
