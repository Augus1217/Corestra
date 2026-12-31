package dev.nquangit.corestra.scenario;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/** The people a scenario names, and the file version that says so to an older Corestra. */
class PeopleTest {
    private static final Scenario.Who MAKER = Scenario.Who.of("maker"), CHECKER = Scenario.Who.of("checker");

    private static Scenario scenario(Scenario.Block... run) {
        return new Scenario("scenario", 1, "s", "S", "", List.of(new Scenario.Fn("approve", List.of(), List.of(), "")), List.of(), List.of(run), List.of(),
                List.of(new Scenario.Person("maker", "Creates"), new Scenario.Person("checker", "")));
    }
    private static Scenario.Block as(Scenario.Who who) { return Scenario.Block.call("approve", who, Map.of()); }
    private static List<String> problems(Scenario scenario, ScenarioSetup setup) {
        return new ScenarioPlanner(id -> Optional.empty(), id -> Optional.empty()).estimate(scenario, setup).problems();
    }

    @Test void namedPeopleSurviveTheFileAndMakeItVersion2() throws IOException {
        Scenario read = ScenarioFolder.read(ScenarioFolder.write(scenario(as(MAKER), as(CHECKER).withMustAccept(true))));
        assertEquals(2, read.version());
        assertSame(MAKER, read.run().getFirst().as());
        assertTrue(read.run().get(1).mustAccept());
        assertEquals("Creates", read.people().getFirst().about());
    }

    @Test void aScenarioWithoutThemKeepsVersion1SoThatAnOlderCorestraReadsIt() throws IOException {
        String yaml = ScenarioFolder.write(scenario(as(Scenario.Who.ME), as(Scenario.Who.OTHER)).withPeople(List.of()).withVersion(2));
        assertTrue(yaml.contains("version: 1"), yaml);
        assertFalse(yaml.contains("people"), yaml);
        assertSame(Scenario.Who.OTHER, ScenarioFolder.read(yaml).run().get(1).as());
    }

    @Test void theUsedPeopleComeInOneOrder() {
        assertEquals(List.of(MAKER, CHECKER), ScenarioPlanner.people(scenario(as(CHECKER), as(MAKER))));
        assertEquals(List.of(Scenario.Who.ME, CHECKER), ScenarioPlanner.people(scenario(as(CHECKER), as(null))));
        assertEquals(List.of(Scenario.Who.ME), ScenarioPlanner.people(scenario()));
    }

    @Test void aCallThatMustBeAcceptedNeedsItsInputs() {
        Scenario scenario = scenario(Scenario.Block.call("approve", null, Map.of("id", "{{good}}")).withMustAccept(true)).withPeople(List.of()).withInputs(List.of(new Scenario.Input("good", "", "")));
        assertTrue(problems(scenario, ScenarioSetup.empty()).contains("Fill in good: approve must be accepted with it"), problems(scenario, ScenarioSetup.empty()).toString());
        assertTrue(problems(scenario, ScenarioSetup.empty().withInputs(Map.of("good", "7"))).stream().noneMatch(problem -> problem.contains("good")));
    }

    @Test void meAndTheOtherPersonAreComparedOnlyWhereBothSend() {
        Scenario scenario = scenario(Scenario.Block.call("approve", Scenario.Who.of("maker"), Map.of("id", "7")));
        ScenarioSetup same = ScenarioSetup.empty().withPeople("s1", "s1");
        assertTrue(problems(scenario, same).stream().noneMatch(problem -> problem.contains("must be different")), problems(scenario, same).toString());
        assertTrue(problems(scenario(Scenario.Block.call("approve", null, Map.of("id", "7")), Scenario.Block.call("approve", Scenario.Who.OTHER, Map.of("id", "7"))), same).contains("Me and the other person must be different"));
    }

    @Test void aFileSaysWhatAPersonLooksLike() {
        for (String as : List.of("5", "''", "[a]")) {
            String said = org.junit.jupiter.api.Assertions.assertThrows(java.io.IOException.class, () -> ScenarioFolder.read("corestra: scenario\nversion: 2\nid: x\nname: X\nfunctions:\n  - name: go\nrun:\n  - call: go\n    as: " + as + "\n")).getMessage();
            assertTrue(said.contains("write a person here: me, other, or a name from people"), said);
        }
        String said = org.junit.jupiter.api.Assertions.assertThrows(java.io.IOException.class, () -> ScenarioFolder.read("corestra: scenario\nversion: 2\nid: x\nname: X\npeople: [maker]\n")).getMessage();
        assertTrue(said.contains("- name: maker") && !said.contains("nquangit"), said);
    }

    @Test void aPersonHasToBeChosenDeclaredAndDifferent() {
        Scenario both = scenario(as(MAKER), as(CHECKER));
        assertTrue(problems(both, ScenarioSetup.empty()).containsAll(List.of("Choose who maker is", "Choose who checker is")));
        ScenarioSetup same = ScenarioSetup.empty().withPerson(MAKER, "p1").withPerson(CHECKER, "p1");
        assertTrue(problems(both, same).contains("maker and checker must be different"));
        assertTrue(problems(both.withPeople(List.of()), same).contains("“maker” is used, but the scenario has no such person"));
        assertTrue(problems(both.withPeople(List.of(new Scenario.Person("me", ""))), same).contains("A person cannot be called “me”: that name is taken by me"));
    }

    @Test void theChoiceIsStoredByName() throws IOException {
        ObjectMapper json = new ObjectMapper();
        ScenarioSetup stored = json.readValue(json.writeValueAsString(ScenarioSetup.empty().withPeople("a", "b").withPerson(MAKER, "p1")), ScenarioSetup.class);
        assertEquals("p1", stored.person(MAKER)); assertEquals("a", stored.person(Scenario.Who.ME)); assertEquals("b", stored.person(Scenario.Who.OTHER)); assertEquals("", stored.person(CHECKER));
        assertFalse(json.writeValueAsString(ScenarioSetup.empty()).contains("people"));
    }
}
