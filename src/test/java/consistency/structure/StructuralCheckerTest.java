package consistency.structure;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;

import consistency.assignment.ResourceAssignment;
import consistency.check.Evaluator;
import consistency.check.TimedWord;
import consistency.declare.DeclParser;
import consistency.declare.DeclareConstraint;
import consistency.grouping.RuleSet;
import consistency.mitl.Rational;
import consistency.mitl.Specification;
import consistency.petrinet.NetAutomaton;
import consistency.petrinet.PetriNet;
import consistency.petrinet.ReachabilityGraph;
import consistency.petrinet.TestNets;
import consistency.structure.StructuralChecker.Result;
import consistency.structure.StructuralChecker.Status;
import consistency.translation.MitlTranslator;

class StructuralCheckerTest {

  private static final Path FIXTURES = Path.of("src/test/resources/fixtures");
  private static final List<String> HEADER = List.of("activity A", "bind A: x", "activity B", "bind B: x",
      "activity C", "x: integer between 0 and 100");

  private static RuleSet rules(String... constraints) {
    List<String> lines = new ArrayList<>(HEADER);
    lines.addAll(List.of(constraints));
    return RuleSet.of(DeclParser.parse(lines));
  }

  private static Result check(String... constraints) {
    return new StructuralChecker(rules(constraints)).check(false);
  }

  /** Line numbers of the conflict (the constraints start at line 7). */
  private static List<Integer> conflictLines(Result r) {
    return r.conflict().stream().map(DeclareConstraint::lineNumber).toList();
  }

  private static String trace(Result r) {
    return String.join(", ", r.witness().stream().map(Letter::label).toList());
  }

  @Test
  void absenceContradictsExistence() {
    Result r = check("Existence[A] | |", "Absence[A] | |");
    assertEquals(Status.INCONSISTENT, r.status());
    assertEquals(List.of(7, 8), conflictLines(r));
    assertTrue(r.minimal());
  }

  @Test
  void dataConditionsCanSeparateAbsenceFromExistence() {
    Result r = check("Absence[A] |A.x > 10 |", "Existence[A] |A.x < 10 |");
    assertEquals(Status.CONSISTENT, r.status());
    assertEquals(1, r.witness().size());
    assertTrue(r.witness().get(0).dataClass().example().get("x").number().compareTo(BigDecimal.TEN) < 0, trace(r));

    // Every A with x > 10 also has x > 5.
    Result conflict = check("Absence[A] |A.x > 5 |", "Existence[A] |A.x > 10 |");
    assertEquals(Status.INCONSISTENT, conflict.status());
    assertEquals(List.of(7, 8), conflictLines(conflict));
  }

  @Test
  void targetConditionChainsIntoAnotherRule() {
    // The B that Response[A, B] demands has x > 5, so it activates Response[B, C]; C is absent.
    Result r = check("Existence[A] | |", "Response[A, B] | |T.x > 5 |", "Response[B, C] |A.x > 3 | |",
        "Absence[C] | |");
    assertEquals(Status.INCONSISTENT, r.status());
    assertEquals(List.of(7, 8, 9, 10), conflictLines(r));
    assertTrue(r.minimal());

    Result ok = check("Existence[A] | |", "Response[A, B] | |T.x > 5 |", "Response[B, C] |A.x < 3 | |",
        "Absence[C] | |");
    assertEquals(Status.CONSISTENT, ok.status());
    assertEquals("A, B (x=6)", trace(ok));
  }

  @Test
  void responseCycleNeverEnds() {
    Result r = check("Existence[A] | |", "Response[A, B] | |", "Response[B, A] | |", "Existence[C] | |");
    assertEquals(Status.INCONSISTENT, r.status());
    assertEquals(List.of(7, 8, 9), conflictLines(r));
  }

  @Test
  void witnessIsAShortestTrace() {
    Result r = check("Existence[A] | |", "Response[A, B] | |", "Precedence[C, A] | |");
    assertEquals(Status.CONSISTENT, r.status());
    assertEquals("C, A, B", trace(r));
  }

  @Test
  void emptyTraceCountsUnlessEventsAreRequired() {
    StructuralChecker checker = new StructuralChecker(rules("Response[A, B] | |", "Absence[C] | |"));
    Result empty = checker.check(false);
    assertEquals(Status.CONSISTENT, empty.status());
    assertEquals(List.of(), empty.witness());

    // A alone needs a later B, C is absent: B alone is the shortest non-empty trace.
    Result nonEmpty = checker.check(true);
    assertEquals(Status.CONSISTENT, nonEmpty.status());
    assertEquals("B", trace(nonEmpty));

    // A and B are absent, but C, which no constraint mentions, may occur.
    StructuralChecker other = new StructuralChecker(rules("Absence[A] | |", "Absence[B] | |"));
    assertEquals(Status.CONSISTENT, other.check(false).status());
    assertEquals("C", trace(other.check(true)));

    // Every activity is absent.
    StructuralChecker none = new StructuralChecker(rules("Absence[A] | |", "Absence[B] | |", "Absence[C] | |"));
    assertEquals(Status.CONSISTENT, none.check(false).status());
    assertEquals(Status.INCONSISTENT, none.check(true).status());
  }

  @Test
  void activityNoConstraintMentionsCanSeparateTwoEvents() {
    // A needs a B later, but not right after it: C, which no constraint mentions, goes in between.
    Result r = check("Existence[A] | |", "Response[A, B] | |", "Not Chain Response[A, B] | |");
    assertEquals(Status.CONSISTENT, r.status());
    assertEquals("A, C, B", trace(r));

    // Once C is constrained too, it is no longer free to go anywhere.
    Result constrained = check("Existence[A] | |", "Response[A, B] | |", "Not Chain Response[A, B] | |",
        "Absence[C] | |");
    assertEquals(Status.INCONSISTENT, constrained.status());
    assertEquals(List.of(7, 8, 9, 10), conflictLines(constrained));
  }

  @Test
  void initContradictsPrecedenceAlsoWithWindows() throws Exception {
    RuleSet rules = RuleSet.of(DeclParser.parse(FIXTURES.resolve("init_vs_precedence.decl")));
    StructuralAnalysis analysis = StructuralAnalysis.of(rules, false, false, StructuralChecker.DEFAULT_MAX_NODES);
    assertEquals(Status.INCONSISTENT, analysis.untimed().status());
    assertEquals(List.of(), analysis.stricter());
    assertTrue(analysis.provesTimedInconsistency());
    assertEquals(List.of(3, 4), conflictLines(analysis.timedConflict()));
  }

  @Test
  void windowOfANegativeConstraintDoesNotCarryOver() throws Exception {
    // Not Response[A, B] with window [0,10] forbids every later B once the window is dropped.
    RuleSet rules = RuleSet.of(DeclParser.parse(FIXTURES.resolve("chain_vs_not_response.decl")));
    StructuralAnalysis analysis = StructuralAnalysis.of(rules, false, false, StructuralChecker.DEFAULT_MAX_NODES);
    assertEquals(Status.INCONSISTENT, analysis.untimed().status());
    assertEquals(List.of(5), analysis.stricter().stream().map(DeclareConstraint::lineNumber).toList());
    assertEquals(Status.CONSISTENT, analysis.withoutStricter().status());
    assertFalse(analysis.provesTimedInconsistency());
  }

  @Test
  void activationWindowDoesNotCarryOverUnlessIgnored() throws Exception {
    RuleSet rules = RuleSet.of(DeclParser.parse(FIXTURES.resolve("activation_window.decl")));
    StructuralAnalysis timed = StructuralAnalysis.of(rules, false, false, StructuralChecker.DEFAULT_MAX_NODES);
    assertEquals(List.of(6, 8, 9), conflictLines(timed.untimed()));
    assertEquals(List.of(9), timed.stricter().stream().map(DeclareConstraint::lineNumber).toList());
    assertFalse(timed.provesTimedInconsistency());

    // The timed check with --ignore-activation-windows finds no trace either (see ConsistencyCheckTest).
    StructuralAnalysis ignored = StructuralAnalysis.of(rules, false, true, StructuralChecker.DEFAULT_MAX_NODES);
    assertTrue(ignored.provesTimedInconsistency());
  }

  @Test
  void conflictWithoutStricterConstraintsStillCarriesOver() {
    // The first conflict found involves Not Response (stricter without its window), but Response and
    // Absence conflict without it as well.
    RuleSet rules = rules("Existence[A] | |", "Response[A, B] | |", "Absence[B] | |",
        "Not Response[A, B] | | |0,5,h");
    StructuralAnalysis analysis = StructuralAnalysis.of(rules, false, false, StructuralChecker.DEFAULT_MAX_NODES);
    assertEquals(List.of(7, 8, 10), conflictLines(analysis.untimed()));
    assertEquals(List.of(10), analysis.stricter().stream().map(DeclareConstraint::lineNumber).toList());
    assertEquals(Status.INCONSISTENT, analysis.withoutStricter().status());
    assertTrue(analysis.provesTimedInconsistency());
    assertEquals(List.of(7, 8, 9), conflictLines(analysis.timedConflict()));
  }

  @Test
  void givesUpWhenTheNodeLimitIsTooSmall() {
    RuleSet rules = rules("Existence[A] | |", "Response[A, B] | |", "Response[B, C] | |", "Precedence[C, A] | |");
    assertEquals(Status.UNKNOWN, new StructuralChecker(rules, 3).check(false).status());
    Result r = new StructuralChecker(rules).check(false);
    assertEquals(Status.CONSISTENT, r.status());
    assertEquals("C, A, B, C", trace(r));
  }

  // --- randomized cross-checks ---------------------------------------------------------------

  private static final String[] UNARY = {"Existence", "Absence", "Init"};
  private static final String[] BINARY = {"Response", "Chain Response", "Alternate Response", "Not Response",
      "Not Chain Response", "Precedence", "Chain Precedence", "Alternate Precedence", "Not Precedence",
      "Not Chain Precedence", "Succession", "Chain Succession", "Alternate Succession", "Not Succession",
      "Not Chain Succession"};
  private static final String[] ACTIVITIES = {"A", "B", "C"};

  /** A random model over A, B (with x) and C (without data), no windows. */
  private static RuleSet randomModel(Random random, int size) {
    List<String> lines = new ArrayList<>(HEADER);
    for (int i = 0; i < size; i++) {
      if (random.nextInt(4) == 0) {
        String a = ACTIVITIES[random.nextInt(3)];
        lines.add(UNARY[random.nextInt(UNARY.length)] + "[" + a + "] |" + condition(random, a, "A") + " |");
      } else {
        String template = BINARY[random.nextInt(BINARY.length)];
        String a = ACTIVITIES[random.nextInt(3)];
        String b = ACTIVITIES[random.nextInt(3)];
        // The first field is the condition on the activation: the second argument for the precedence family.
        boolean reversed = template.contains("Precedence");
        lines.add(template + "[" + a + ", " + b + "] |" + condition(random, reversed ? b : a, "A") + " |"
            + condition(random, reversed ? a : b, "T") + " |");
      }
    }
    return RuleSet.of(DeclParser.parse(lines));
  }

  private static String condition(Random random, String activity, String scope) {
    if (activity.equals("C") || random.nextBoolean()) {
      return "";
    }
    int k = random.nextInt(101);
    return switch (random.nextInt(3)) {
      case 0 -> scope + ".x > " + k;
      case 1 -> scope + ".x <= " + k;
      default -> scope + ".x = " + k;
    };
  }

  private static List<Letter> randomWord(Random random, List<Letter> letters, int maxLength) {
    List<Letter> word = new ArrayList<>();
    int length = random.nextInt(maxLength + 1);
    for (int i = 0; i < length; i++) {
      word.add(letters.get(random.nextInt(letters.size())));
    }
    return word;
  }

  /** The MITL encoding (durations 0, one resource) decides the same words as the automata. */
  @Test
  void automataAgreeWithTheMitlEncoding() {
    Random random = new Random(42);
    for (int model = 0; model < 300; model++) {
      RuleSet rules = randomModel(random, 1 + random.nextInt(4));
      StructuralChecker checker = new StructuralChecker(rules);
      List<String> tasks = Arrays.stream(ACTIVITIES)
          .map(a -> "{\"task\":\"" + a + "\",\"resource\":\"R\",\"duration\":0}").toList();
      Specification spec = MitlTranslator.translate(rules,
          ResourceAssignment.parse("[" + String.join(",", tasks) + "]", "test"), MitlTranslator.Options.DEFAULT);
      List<Letter> letters = checker.letters();
      assertEquals(letters.size(), spec.alphabet().size());
      for (int w = 0; w < 40; w++) {
        List<Letter> word = randomWord(random, letters, 6);
        boolean mitl;
        if (word.isEmpty()) {
          mitl = rules.satisfiedByEmptyTrace();
        } else {
          List<TimedWord.Entry> entries = new ArrayList<>();
          for (int i = 0; i < word.size(); i++) {
            entries.add(new TimedWord.Entry(spec.alphabet().get(word.get(i).index()), Rational.of(i)));
          }
          mitl = Evaluator.firstViolation(spec, new TimedWord(entries)) == null;
        }
        assertEquals(mitl, checker.accepts(word, checker.constraints()),
            () -> rules.constraints() + "\non " + word);
      }
    }
  }

  /** The symbolic search agrees with trying every short word, and conflicts are minimal. */
  @Test
  void searchAgreesWithBruteForce() {
    Random random = new Random(7);
    int inconsistent = 0;
    for (int model = 0; model < 150; model++) {
      RuleSet rules = randomModel(random, 2 + random.nextInt(5));
      StructuralChecker checker = new StructuralChecker(rules);
      List<DeclareConstraint> all = checker.constraints();
      boolean nonEmpty = random.nextBoolean();
      Result r = checker.check(nonEmpty);
      int shortest = shortestAccepted(checker, all, nonEmpty, 4);
      String context = rules.constraints() + (nonEmpty ? " (non-empty)" : "");
      switch (r.status()) {
        case CONSISTENT -> {
          assertTrue(checker.accepts(r.witness(), all), context);
          assertTrue(!nonEmpty || !r.witness().isEmpty(), context);
          if (shortest >= 0) {
            assertEquals(shortest, r.witness().size(), context);
          } else {
            assertTrue(r.witness().size() > 4, context);
          }
        }
        case INCONSISTENT -> {
          inconsistent++;
          assertEquals(-1, shortest, context);
          assertTrue(r.minimal(), context);
          assertEquals(Status.INCONSISTENT, checker.check(r.conflict(), nonEmpty).status(), context);
          for (DeclareConstraint c : r.conflict()) {
            List<DeclareConstraint> rest = new ArrayList<>(r.conflict());
            rest.remove(c);
            assertEquals(Status.CONSISTENT, checker.check(rest, nonEmpty).status(), context + " without " + c);
          }
        }
        case UNKNOWN -> fail(context);
      }
    }
    assertTrue(inconsistent > 10, "too few inconsistent models: " + inconsistent);
  }

  /** With a small node limit the search compacts its BDDs often; when it finishes, the result is the same. */
  @Test
  void compactingKeepsTheResult() {
    Random random = new Random(3);
    int compared = 0;
    for (int model = 0; model < 60; model++) {
      RuleSet rules = randomModel(random, 6 + random.nextInt(6));
      Result full = new StructuralChecker(rules).check(true);
      Result small = new StructuralChecker(rules, 400).check(true);
      if (small.status() == Status.UNKNOWN || (small.status() == Status.INCONSISTENT && !small.minimal())) {
        continue;
      }
      compared++;
      assertEquals(full.status(), small.status(), rules.constraints().toString());
      assertEquals(full.witness().size(), small.witness().size(), rules.constraints().toString());
      assertEquals(full.conflict().size(), small.conflict().size(), rules.constraints().toString());
    }
    assertTrue(compared > 20, "too few comparisons: " + compared);
  }

  // --- with a Petri net ----------------------------------------------------------------------

  private static NetAutomaton automaton(RuleSet rules, PetriNet net) {
    List<String> declared = new ArrayList<>(rules.activities());
    declared.addAll(rules.unconstrainedActivities());
    return NetAutomaton.of(ReachabilityGraph.of(net, 1000), rules.activities(), declared, null);
  }

  @Test
  void theNetCanForceAConflict() {
    // The net runs H between A and C: Chain Response[A, C] cannot hold.
    PetriNet net = TestNets.net("p0", "p3", "A: p0 -> p1", "H: p1 -> p2", "C: p2 -> p3");
    RuleSet rules = rules("Existence[A] | |", "Chain Response[A, C] | | |", "Response[B, A] | | |");
    Result r = new StructuralChecker(rules, automaton(rules, net), StructuralChecker.DEFAULT_MAX_NODES).check(false);
    assertEquals(Status.INCONSISTENT, r.status());
    assertEquals(List.of(8), conflictLines(r));
    assertTrue(r.minimal());

    // Not Chain Response is fine: H is shown where the gap is.
    rules = rules("Not Chain Response[A, C] | | |");
    r = new StructuralChecker(rules, automaton(rules, net), StructuralChecker.DEFAULT_MAX_NODES).check(false);
    assertEquals(Status.CONSISTENT, r.status());
    assertEquals(List.of("A", "H", "C"), r.trace());
    assertEquals(List.of("A", StructuralChecker.GAP, "C"), r.witness().stream().map(Letter::activity).toList());

    // Without a complete run, the net alone is the conflict.
    PetriNet stuck = TestNets.net("p0", "p9", "A: p0 -> p1");
    Result none = new StructuralChecker(rules, automaton(rules, stuck), StructuralChecker.DEFAULT_MAX_NODES).check(false);
    assertEquals(Status.INCONSISTENT, none.status());
    assertEquals(List.of(), none.conflict());
  }

  @Test
  void activitiesOutsideTheNetAreFree() {
    // B is not in the net and may occur anywhere; the net's own A must happen.
    PetriNet net = TestNets.net("p0", "p1", "A: p0 -> p1");
    RuleSet rules = rules("Response[A, B] | | |", "Precedence[B, A] | | |");
    Result r = new StructuralChecker(rules, automaton(rules, net), StructuralChecker.DEFAULT_MAX_NODES).check(false);
    assertEquals(Status.CONSISTENT, r.status());
    assertEquals(List.of("B", "A", "B"), r.trace());
  }

  /** With random nets (cycles allowed): the search agrees with trying every short word, and conflicts are minimal. */
  @Test
  void searchWithANetAgreesWithBruteForce() {
    Random random = new Random(17);
    int inconsistent = 0;
    int consistent = 0;
    for (int model = 0; model < 120; model++) {
      PetriNet net = TestNets.random(random, 3 + random.nextInt(3), 3 + random.nextInt(4), List.of("A", "B", "C", "D"),
          random.nextBoolean());
      RuleSet rules = randomModel(random, 1 + random.nextInt(4));
      StructuralChecker checker = new StructuralChecker(rules, automaton(rules, net), StructuralChecker.DEFAULT_MAX_NODES);
      List<DeclareConstraint> all = checker.constraints();
      boolean nonEmpty = random.nextBoolean();
      Result r = checker.check(nonEmpty);
      int shortest = shortestAccepted(checker, all, nonEmpty, 4);
      String context = rules.constraints() + (nonEmpty ? " (non-empty)" : "");
      switch (r.status()) {
        case CONSISTENT -> {
          consistent++;
          assertTrue(checker.accepts(r.witness(), all), context);
          if (shortest >= 0) {
            assertEquals(shortest, r.witness().size(), context);
          } else {
            assertTrue(r.witness().size() > 4, context);
          }
        }
        case INCONSISTENT -> {
          inconsistent++;
          assertEquals(-1, shortest, context);
          assertTrue(r.minimal(), context);
          for (DeclareConstraint c : r.conflict()) {
            List<DeclareConstraint> rest = new ArrayList<>(r.conflict());
            rest.remove(c);
            assertEquals(Status.CONSISTENT, checker.check(rest, nonEmpty).status(), context + " without " + c);
          }
        }
        case UNKNOWN -> fail(context);
      }
    }
    assertTrue(inconsistent > 10 && consistent > 10, consistent + " consistent, " + inconsistent + " inconsistent");
  }

  /**
   * Gaps change nothing: the same model where every activity of the net is mentioned (by a
   * constraint whose condition no value meets), so that each firing is its own letter, is
   * structurally consistent exactly when the model with gaps is.
   */
  @Test
  void gapsAgreeWithSingleLetters() {
    Random random = new Random(19);
    List<String> activities = List.of("A", "B", "C", "D");
    List<String> header = new ArrayList<>();
    for (String a : activities) {
      header.add("activity " + a);
      header.add("bind " + a + ": x");
    }
    header.add("x: integer between 0 and 100");
    int inconsistent = 0;
    for (int model = 0; model < 150; model++) {
      PetriNet net = TestNets.random(random, 3 + random.nextInt(3), 3 + random.nextInt(5), activities, random.nextBoolean());
      List<String> lines = new ArrayList<>(header);
      for (int i = 1 + random.nextInt(3); i > 0; i--) {
        String template = BINARY[random.nextInt(BINARY.length)];
        lines.add(random.nextInt(4) == 0
            ? UNARY[random.nextInt(UNARY.length)] + "[" + ACTIVITIES[random.nextInt(3)] + "] | |"
            : template + "[" + ACTIVITIES[random.nextInt(3)] + ", " + ACTIVITIES[random.nextInt(3)] + "] | | |");
      }
      RuleSet gaps = RuleSet.of(DeclParser.parse(lines));
      for (String a : activities) {
        if (!gaps.activities().contains(a)) {
          lines.add("Absence[" + a + "] |A.x > 100 |");
        }
      }
      RuleSet single = RuleSet.of(DeclParser.parse(lines));
      boolean nonEmpty = random.nextBoolean();
      Result r1 = new StructuralChecker(gaps, automaton(gaps, net), StructuralChecker.DEFAULT_MAX_NODES).check(nonEmpty);
      Result r2 = new StructuralChecker(single, automaton(single, net), StructuralChecker.DEFAULT_MAX_NODES).check(nonEmpty);
      assertEquals(r2.status(), r1.status(), lines.subList(header.size(), lines.size()).toString());
      if (r1.status() == Status.CONSISTENT) {
        // The witness with its gaps spelled out is a witness of the other model.
        List<Letter> word = r1.trace().stream().map(a -> new StructuralChecker(single, automaton(single, net),
            StructuralChecker.DEFAULT_MAX_NODES).letters().stream().filter(l -> l.label().equals(a)).findFirst().orElseThrow())
            .toList();
        StructuralChecker other = new StructuralChecker(single, automaton(single, net), StructuralChecker.DEFAULT_MAX_NODES);
        assertTrue(other.accepts(word, other.constraints()), r1.trace().toString());
      } else {
        inconsistent++;
      }
    }
    assertTrue(inconsistent > 10, "too few inconsistent models: " + inconsistent);
  }

  /** The length of a shortest accepted word up to {@code maxLength}, or -1. */
  private static int shortestAccepted(StructuralChecker checker, List<DeclareConstraint> all, boolean nonEmpty,
      int maxLength) {
    List<Letter> letters = checker.letters();
    List<List<Letter>> words = new ArrayList<>(List.of(List.of()));
    for (int length = 0; length <= maxLength; length++) {
      for (List<Letter> w : words) {
        if ((length > 0 || !nonEmpty) && checker.accepts(w, all)) {
          return length;
        }
      }
      List<List<Letter>> longer = new ArrayList<>();
      for (List<Letter> w : words) {
        for (Letter l : letters) {
          List<Letter> v = new ArrayList<>(w);
          v.add(l);
          longer.add(v);
        }
      }
      words = longer;
    }
    return -1;
  }
}
