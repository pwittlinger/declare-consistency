package consistency.check;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import org.junit.jupiter.api.Test;

import consistency.assignment.ResourceAssignment;
import consistency.declare.DeclParser;
import consistency.grouping.RuleSet;
import consistency.mitl.ControlFlow;
import consistency.mitl.EventProposition;
import consistency.mitl.NamedFormula;
import consistency.mitl.Rational;
import consistency.mitl.Specification;
import consistency.petrinet.NetAutomaton;
import consistency.petrinet.PetriNet;
import consistency.petrinet.ReachabilityGraph;
import consistency.petrinet.TestNets;
import consistency.translation.MitlTranslator;

/** The timed check of a DECLARE model together with a Petri net. */
class NetConsistencyTest {

  private static final List<String> HEADER = List.of("activity A", "activity B", "activity C", "activity H",
      "activity I");
  private static final String JSON = """
      [ {"task":"A","resource":"R0","duration":2}, {"task":"B","resource":"R0","duration":1},
        {"task":"C","resource":"R0","duration":1}, {"task":"H","resource":"R0","duration":3},
        {"task":"H","resource":"R1","duration":6}, {"task":"I","resource":"R0","duration":2} ]""";

  private static RuleSet rules(List<String> header, String... constraints) {
    List<String> lines = new ArrayList<>(header);
    lines.addAll(List.of(constraints));
    return RuleSet.of(DeclParser.parse(lines));
  }

  private static Specification withNet(RuleSet rules, PetriNet net, String json) {
    ResourceAssignment assignment = ResourceAssignment.parse(json, "test");
    NetAutomaton automaton = NetAutomaton.of(ReachabilityGraph.of(net, 1000), rules.activities(),
        concat(rules.activities(), rules.unconstrainedActivities()), assignment);
    return MitlTranslator.translate(rules, assignment, MitlTranslator.Options.DEFAULT, automaton);
  }

  private static List<String> concat(List<String> a, List<String> b) {
    List<String> result = new ArrayList<>(a);
    result.addAll(b);
    return result;
  }

  private static List<String> activities(TimedWord w) {
    return w.entries().stream().map(e -> e.event().activity()).toList();
  }

  @Test
  void theNetPutsAnActivityBetweenActivationAndTarget() {
    // A must be followed directly by C, but the net runs H in between.
    PetriNet net = TestNets.net("p0", "p3", "A: p0 -> p1", "H: p1 -> p2", "C: p2 -> p3");
    Specification spec = withNet(rules(HEADER, "Existence[A] | |", "Chain Response[A, C] | | |"), net, JSON);
    assertEquals(CheckResult.Status.NO_TRACE_WITHIN_BOUND, new Z3BoundedChecker(6, 0).check(spec).status());

    // With Not Chain Response instead, H is welcome: one gap event, H on its fastest resource.
    spec = withNet(rules(HEADER, "Existence[A] | |", "Not Chain Response[A, C] | | |"), net, JSON);
    CheckResult r = new Z3BoundedChecker(6, 0).check(spec);
    assertEquals(CheckResult.Status.CONSISTENT, r.status());
    assertEquals(List.of("A", MitlTranslator.GAP, "C"), activities(r.witness()));
    TimedWord expanded = r.witness().expand(spec.controlFlow());
    assertEquals(List.of("A", "H", "C"), activities(expanded), expanded.toTable());
    assertEquals("R0", expanded.get(1).event().resource());
  }

  @Test
  void theDurationOfAGapCounts() {
    // C must start within 2h after A ends; H (at least 3h) runs in between.
    PetriNet net = TestNets.net("p0", "p3", "A: p0 -> p1", "H: p1 -> p2", "C: p2 -> p3");
    Specification late = withNet(rules(HEADER, "Response[A, C] | | |0,2,h"), net, JSON);
    assertEquals(CheckResult.Status.NO_TRACE_WITHIN_BOUND, new Z3BoundedChecker(6, 0).check(late).status());
    Specification inTime = withNet(rules(HEADER, "Response[A, C] | | |0,3,h"), net, JSON);
    assertEquals(CheckResult.Status.CONSISTENT, new Z3BoundedChecker(6, 0).check(inTime).status());
  }

  @Test
  void aChoiceInTheNetAvoidsAConflict() {
    // Either H or I between A and C; Absence[H] leaves I.
    PetriNet net = TestNets.net("p0", "p3", "A: p0 -> p1", "H: p1 -> p2", "I: p1 -> p2", "C: p2 -> p3");
    Specification spec = withNet(rules(HEADER, "Absence[H] | |"), net, JSON);
    CheckResult r = new Z3BoundedChecker(6, 0).check(spec);
    assertEquals(CheckResult.Status.CONSISTENT, r.status());
    assertEquals(List.of("A", "I", "C"), activities(r.witness().expand(spec.controlFlow())));
  }

  @Test
  void activitiesOutsideTheNetMayOccurAnywhere() {
    // B is not in the net; Response[A, B] still has its B.
    PetriNet net = TestNets.net("p0", "p2", "A: p0 -> p1", "C: p1 -> p2");
    Specification spec = withNet(rules(HEADER, "Response[A, B] | | |"), net, JSON);
    CheckResult r = new Z3BoundedChecker(6, 0).check(spec);
    assertEquals(CheckResult.Status.CONSISTENT, r.status());
    TimedWord expanded = r.witness().expand(spec.controlFlow());
    assertEquals(3, expanded.length(), expanded.toTable());
    assertTrue(activities(expanded).containsAll(List.of("A", "B", "C")), expanded.toTable());
  }

  @Test
  void aNetWithoutACompleteRunIsInconsistent() {
    PetriNet net = TestNets.net("p0", "p9", "A: p0 -> p1");
    CheckResult r = new Z3BoundedChecker(6, 0).check(withNet(rules(HEADER, "Existence[A] | |"), net, JSON));
    assertEquals(CheckResult.Status.INCONSISTENT, r.status());
  }

  @Test
  void aBoundBelowTheShortestRunIsReported() {
    PetriNet net = TestNets.net("p0", "p3", "A: p0 -> p1", "B: p1 -> p2", "C: p2 -> p3");
    CheckResult r = new Z3BoundedChecker(2, 0).check(withNet(rules(HEADER, "Existence[A] | |", "Existence[B] | |",
        "Existence[C] | |"), net, JSON));
    assertEquals(CheckResult.Status.NO_TRACE_WITHIN_BOUND, r.status());
    assertTrue(r.detail().contains("shortest complete run"), r.detail());
  }

  // --- randomized cross-checks ---------------------------------------------------------------

  private static final List<String> NET_ACTIVITIES = List.of("A", "B", "C", "D", "E");
  private static final String[] TEMPLATES = {"Response", "Chain Response", "Alternate Response", "Not Response",
      "Not Chain Response", "Precedence", "Chain Precedence", "Not Precedence", "Succession"};

  /** Every activity is declared with an attribute x, so that a constraint can mention it without effect. */
  private static List<String> header() {
    return header(NET_ACTIVITIES);
  }

  private static List<String> header(List<String> activities) {
    List<String> lines = new ArrayList<>();
    for (String a : activities) {
      lines.add("activity " + a);
      lines.add("bind " + a + ": x");
    }
    lines.add("x: integer between 0 and 100");
    return lines;
  }

  private static String randomConstraint(Random random) {
    return randomConstraint(random, List.of("A", "B", "C"));
  }

  private static String randomConstraint(Random random, List<String> activities) {
    List<String> some = activities.subList(0, Math.min(3, activities.size()));
    String window = random.nextInt(3) == 0 ? (random.nextInt(3) + "," + (2 + random.nextInt(4)) + ",h") : "";
    if (random.nextInt(4) == 0) {
      String kind = List.of("Existence", "Absence", "Init").get(random.nextInt(3));
      return kind + "[" + some.get(random.nextInt(some.size())) + "] | |" + (kind.equals("Init") ? "" : window);
    }
    String a = some.get(random.nextInt(some.size()));
    String b = some.get(random.nextInt(some.size()));
    return TEMPLATES[random.nextInt(TEMPLATES.length)] + "[" + a + ", " + b + "] | | |" + window;
  }

  private static String randomDurations(Random random) {
    List<String> entries = new ArrayList<>();
    for (String a : NET_ACTIVITIES) {
      int options = 1 + random.nextInt(2);
      for (int r = 0; r < options; r++) {
        entries.add("{\"task\":\"" + a + "\",\"resource\":\"R" + r + "\",\"duration\":" + random.nextInt(4) + "}");
      }
    }
    return "[" + String.join(",", entries) + "]";
  }

  /**
   * Gaps change nothing: the same model where every activity of the net is mentioned (by a
   * constraint whose condition no value meets), so that each firing is its own event, has a trace
   * exactly when the model with gaps has one. The nets are acyclic and the bound covers every run,
   * so both checks are complete. A witness with its gaps spelled out satisfies the other
   * specification. Only the activities of the net are declared, so there are no free events.
   */
  @Test
  void gapsAgreeWithSingleEvents() {
    Random random = new Random(11);
    int consistent = 0;
    int inconsistent = 0;
    for (int model = 0; model < 60; model++) {
      PetriNet net = TestNets.random(random, 4 + random.nextInt(2), 4 + random.nextInt(4), NET_ACTIVITIES, true);
      List<String> inNet = net.activities();
      List<String> constraints = new ArrayList<>();
      for (int i = 1 + random.nextInt(3); i > 0; i--) {
        constraints.add(randomConstraint(random, inNet));
      }
      String json = randomDurations(random);
      RuleSet gaps = rules(header(inNet), constraints.toArray(new String[0]));
      List<String> explicit = new ArrayList<>(constraints);
      for (String a : inNet) {
        if (!gaps.activities().contains(a)) {
          explicit.add("Absence[" + a + "] |A.x > 100 |");
        }
      }
      RuleSet single = rules(header(inNet), explicit.toArray(new String[0]));
      Specification withGaps = withNet(gaps, net, json);
      Specification singleEvents = withNet(single, net, json);
      CheckResult r1 = new Z3BoundedChecker(8, 0).check(withGaps);
      CheckResult r2 = new Z3BoundedChecker(8, 0).check(singleEvents);
      String context = constraints + " " + json;
      assertEquals(r2.status(), r1.status(), context);
      if (r1.status() == CheckResult.Status.CONSISTENT) {
        consistent++;
        TimedWord expanded = r1.witness().expand(withGaps.controlFlow());
        List<TimedWord.Entry> entries = new ArrayList<>();
        for (TimedWord.Entry e : expanded.entries()) {
          EventProposition event = singleEvents.alphabet().stream().filter(x -> x.activity().equals(e.event().activity())
              && x.resource().equals(e.event().resource())).findFirst().orElse(null);
          assertNotNull(event, e.event().name() + " in " + singleEvents.alphabet());
          entries.add(new TimedWord.Entry(event, e.start()));
        }
        assertNull(Evaluator.firstViolation(singleEvents, new TimedWord(entries)), context + "\n" + expanded.toTable());
      } else {
        inconsistent++;
      }
    }
    assertTrue(consistent > 10 && inconsistent > 10, consistent + " consistent, " + inconsistent + " inconsistent");
  }

  /** The control flow as MITL (for MightyPPL) holds for some value of the state bits exactly when the automaton accepts. */
  @Test
  void formulasOfTheControlFlowAgreeWithTheAutomaton() {
    Random random = new Random(5);
    int accepted = 0;
    for (int model = 0; model < 40; model++) {
      PetriNet net = TestNets.random(random, 3 + random.nextInt(3), 3 + random.nextInt(4), NET_ACTIVITIES, false);
      // F is declared but not in the net: it is a free event.
      List<String> header = new ArrayList<>(header());
      header.add("activity F");
      RuleSet rules = rules(header, randomConstraint(random), "Existence[F] | |");
      Specification spec = withNet(rules, net, randomDurations(random).replace("]",
          ",{\"task\":\"F\",\"resource\":\"R0\",\"duration\":1}]"));
      ControlFlow cf = spec.controlFlow();
      if (ControlFlow.bitsFor(cf.states()) > 3) {
        continue;
      }
      List<NamedFormula> formulas = cf.formulas();
      for (int w = 0; w < 30; w++) {
        List<TimedWord.Entry> entries = new ArrayList<>();
        int length = 1 + random.nextInt(3);
        for (int i = 0; i < length; i++) {
          entries.add(new TimedWord.Entry(spec.alphabet().get(random.nextInt(spec.alphabet().size())), Rational.of(i)));
        }
        TimedWord word = new TimedWord(entries);
        List<String> names = entries.stream().map(e -> e.event().name()).toList();
        boolean automaton = cf.accepts(names);
        accepted += automaton ? 1 : 0;
        assertEquals(automaton, someStatesSatisfy(cf, formulas, word), names + " on " + cf.edges());
      }
    }
    assertTrue(accepted > 20, "too few accepted words: " + accepted);
  }

  /** Whether some value of the state bits at each position makes every formula hold at every position. */
  private static boolean someStatesSatisfy(ControlFlow cf, List<NamedFormula> formulas, TimedWord word) {
    int bits = ControlFlow.bitsFor(cf.states());
    int n = word.length();
    for (long code = 0; code < 1L << (bits * n); code++) {
      Map<String, boolean[]> values = new HashMap<>();
      for (int j = 0; j < bits; j++) {
        boolean[] v = new boolean[n];
        for (int i = 0; i < n; i++) {
          v[i] = (code >> (i * bits + j) & 1) == 1;
        }
        values.put(cf.stateBits().get(j), v);
      }
      Evaluator ev = new Evaluator(word, values);
      boolean all = true;
      for (NamedFormula f : formulas) {
        for (int i = 0; i < n && all; i++) {
          all = ev.holds(f.formula(), i);
        }
      }
      if (all) {
        return true;
      }
    }
    return false;
  }
}
