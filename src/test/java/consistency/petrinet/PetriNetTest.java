package consistency.petrinet;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;

import consistency.assignment.ResourceAssignment;

/** Reading PNML, the reachability graph and the automaton with gaps. */
class PetriNetTest {

  private static final Path SAMPLES = Path.of("input/petrinet");

  private static NetAutomaton automaton(PetriNet net, List<String> mentioned, List<String> declared, String json) {
    return NetAutomaton.of(ReachabilityGraph.of(net, 1000), mentioned, declared,
        json == null ? null : ResourceAssignment.parse(json, "test"));
  }

  /** Steps as text, e.g. {@code [p0] A [p1]} or {@code [p1] gap 3 (H, I) [p2]}. */
  private static List<String> steps(NetAutomaton a) {
    return a.steps().stream().map(s -> a.stateLabel(s.from()) + " " + (s.isGap()
        ? "gap " + s.gap().duration() + " (" + String.join(", ", s.gap().firings().stream().map(NetAutomaton.Firing::activity).toList()) + ")"
        : s.activity()) + " " + a.stateLabel(s.to())).toList();
  }

  @Test
  void readsTheSampleNets() throws Exception {
    PetriNet net = PnmlParser.parse(SAMPLES.resolve("a20g6.pnml"));
    assertEquals(18, net.places().size());
    assertEquals(20, net.transitions().size());
    assertEquals("[0]", net.markingLabel(net.initialMarking()));
    assertEquals(1, net.finalMarkings().size());
    assertEquals("[1]", net.markingLabel(net.finalMarkings().get(0)));
    assertEquals(List.of(), net.warnings());
    assertTrue(net.activities().contains("ActivityA"));

    int[] markings = {18, 23, 42};
    String[] names = {"a20g6", "a27g7XOR", "a29g9AND"};
    for (int i = 0; i < names.length; i++) {
      ReachabilityGraph g = ReachabilityGraph.of(PnmlParser.parse(SAMPLES.resolve(names[i] + ".pnml")), 1000);
      assertEquals(markings[i], g.markings().size(), names[i]);
      assertEquals(1, g.finals().size(), names[i]);
    }
  }

  @Test
  void silentTransitionsWeightsAndFinalMarkings() {
    String xml = """
        <pnml><net id="n"><page id="g">
          <place id="a"><initialMarking><text>2</text></initialMarking></place>
          <place id="b"/>
          <transition id="t1"><name><text>A</text></name></transition>
          <transition id="t2"><name><text>tau</text></name><toolspecific tool="ProM" activity="$invisible$"/></transition>
          <transition id="t3"/>
          <arc id="x1" source="a" target="t1"><inscription><text>2</text></inscription></arc>
          <arc id="x2" source="t1" target="b"/>
          <arc id="x3" source="b" target="t2"/>
          <arc id="x4" source="t2" target="a"/>
          <arc id="x5" source="b" target="t3"/>
        </page>
        <finalmarkings><marking><place idref="a"><text>0</text></place><place idref="b"><text>0</text></place></marking></finalmarkings>
        </net></pnml>""";
    PetriNet net = PnmlParser.parse(xml, "test");
    assertEquals("A", net.transitions().get(0).activity());
    assertTrue(net.transitions().get(1).silent());
    assertTrue(net.transitions().get(2).silent(), "a transition without a name is silent");
    assertEquals(2, net.pre()[0][0]);
    assertEquals(List.of("A"), net.activities());
    // The only final marking has no tokens, so it is skipped: runs end where nothing is enabled.
    assertEquals(List.of(), net.finalMarkings());
    assertTrue(net.warnings().get(0).contains("no final marking"), net.warnings().toString());
    ReachabilityGraph g = ReachabilityGraph.of(net, 100);
    assertEquals("[a x2]", g.label(0));
    // [a] (one token, A needs two) and [] (after t3) are dead ends.
    assertEquals(java.util.Set.of("[a]", "[]"), g.finals().stream().map(g::label).collect(java.util.stream.Collectors.toSet()));
  }

  @Test
  void rejectsWhatItCannotRead() {
    String inhibitor = TestNets.pnml("p0", "p1", "A: p0 -> p1").replace("<text>normal</text>", "<text>inhibitor</text>");
    assertTrue(assertThrows(IllegalArgumentException.class, () -> PnmlParser.parse(inhibitor, "test"))
        .getMessage().contains("only normal arcs"));
    String doctype = "<!DOCTYPE pnml [<!ENTITY x SYSTEM \"file:///etc/passwd\">]>"
        + TestNets.pnml("p0", "p1", "A: p0 -> p1").replaceFirst("<\\?xml[^>]*>", "");
    assertTrue(assertThrows(IllegalArgumentException.class, () -> PnmlParser.parse(doctype, "test"))
        .getMessage().contains("DOCTYPE"));
    assertThrows(IllegalArgumentException.class, () -> PnmlParser.parse("<pnml>", "test"));
    // A transition that only produces tokens: the net is unbounded.
    PetriNet unbounded = TestNets.net("p0", "p1", "A: p0 -> p0, p1");
    assertTrue(assertThrows(IllegalArgumentException.class, () -> ReachabilityGraph.of(unbounded, 50))
        .getMessage().contains("unbounded"));
  }

  @Test
  void warnsAboutData() {
    String xml = TestNets.pnml("p0", "p1", "A: p0 -> p1").replace("<transition id=\"t0\">", "<transition id=\"t0\" guard=\"x &gt; 5\">");
    assertTrue(PnmlParser.parse(xml, "test").warnings().stream().anyMatch(w -> w.contains("ignored")));
  }

  private static final String DURATIONS = """
      [ {"task":"A","resource":"R0","duration":1}, {"task":"B","resource":"R0","duration":1},
        {"task":"H","resource":"R0","duration":4}, {"task":"H","resource":"R1","duration":2},
        {"task":"I","resource":"R0","duration":1}, {"task":"J","resource":"R0","duration":5} ]""";

  @Test
  void aStretchOfHiddenActivitiesIsOneGapWithTheShortestDuration() {
    // From p1 to p3 either H then I (2 + 1 hours) or J (5 hours).
    PetriNet net = TestNets.net("p0", "p4", "A: p0 -> p1", "H: p1 -> p2", "I: p2 -> p3", "J: p1 -> p3", "B: p3 -> p4");
    NetAutomaton a = automaton(net, List.of("A", "B"), List.of("A", "B", "H", "I", "J"), DURATIONS);
    // Without free activities, a gap only ends where a visible step or the end follows (p3, not p2).
    assertEquals(List.of("[p0] A [p1]", "[p3] B [p4]", "[p1] gap 3 (H, I) [p3]"), steps(a));
    assertEquals(List.of("H", "I", "J"), a.hiddenActivities());
    assertEquals("R1", a.steps().get(2).gap().firings().get(0).resource());
    assertTrue(a.accepting(a.steps().get(1).to()));

    // Without durations (the untimed check), the stretch with fewer firings.
    NetAutomaton untimed = automaton(net, List.of("A", "B"), List.of("A", "B", "H", "I", "J"), null);
    assertTrue(steps(untimed).contains("[p1] gap 0 (J) [p3]"), steps(untimed).toString());
  }

  @Test
  void freeActivitiesKeepEveryGapTarget() {
    PetriNet net = TestNets.net("p0", "p4", "A: p0 -> p1", "H: p1 -> p2", "I: p2 -> p3", "B: p3 -> p4");
    // C is declared but not in the net: between H and I it may occur, so the gap to p2 matters.
    NetAutomaton a = automaton(net, List.of("A", "B", "C"), List.of("A", "B", "C", "H", "I"), DURATIONS);
    assertEquals(List.of("C"), a.freeActivities());
    assertTrue(steps(a).containsAll(List.of("[p1] gap 2 (H) [p2]", "[p1] gap 3 (H, I) [p3]", "[p2] gap 1 (I) [p3]")),
        steps(a).toString());
  }

  @Test
  void silentTransitionsAreFoldedIntoTheSteps() {
    PetriNet net = TestNets.net("p0", "p3", "A: p0 -> p1", "~: p1 -> p2", "B: p2 -> p3");
    NetAutomaton a = automaton(net, List.of("A", "B"), List.of("A", "B"), DURATIONS);
    assertEquals(List.of("[p0] A [p1]", "[p1] B [p3]"), steps(a));
  }

  @Test
  void onlyStatesOnCompleteRunsAreKept() {
    PetriNet net = TestNets.net("p0", "p2", "A: p0 -> p1", "B: p1 -> p2", "C: p0 -> p9");
    NetAutomaton a = automaton(net, List.of("A", "B", "C"), List.of("A", "B", "C"), DURATIONS);
    assertEquals(3, a.states());
    assertTrue(a.hasCompleteRun());

    NetAutomaton stuck = automaton(TestNets.net("p0", "p2", "A: p0 -> p1"), List.of("A"), List.of("A"), DURATIONS);
    assertFalse(stuck.hasCompleteRun());
    assertEquals(List.of(), stuck.steps());
  }
}
