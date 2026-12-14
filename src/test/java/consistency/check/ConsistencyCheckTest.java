package consistency.check;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import consistency.assignment.ResourceAssignment;
import consistency.declare.DeclParser;
import consistency.grouping.RuleSet;
import consistency.mitl.Specification;
import consistency.translation.MitlTranslator;

/** End-to-end: .decl + assignment -> MITL -> Z3 bounded check. */
class ConsistencyCheckTest {

  private static final Path FIXTURES = Path.of("src/test/resources/fixtures");
  private static final int BOUND = 6;

  private static CheckResult check(String decl, ResourceAssignment assignment, boolean ignoreActivationWindows) throws Exception {
    RuleSet rules = RuleSet.of(DeclParser.parse(FIXTURES.resolve(decl)));
    Specification spec = MitlTranslator.translate(rules, assignment, new MitlTranslator.Options(ignoreActivationWindows));
    return new Z3BoundedChecker(BOUND, 0).check(spec);
  }

  private static CheckResult check(String decl, String json) throws Exception {
    return check(decl, ResourceAssignment.parse(FIXTURES.resolve(json)), false);
  }

  private static boolean uses(TimedWord w, String activity, String resource) {
    return w.entries().stream().anyMatch(e -> e.event().activity().equals(activity) && e.event().resource().equals(resource));
  }

  @Test
  void durationsMakeTwoResponsesIncompatible() throws Exception {
    assertEquals(CheckResult.Status.NO_TRACE_WITHIN_BOUND, check("duration_conflict.decl", "duration_conflict.json").status());
  }

  @Test
  void alternativeResourceWithShorterDurationRestoresConsistency() throws Exception {
    CheckResult r = check("duration_conflict.decl", "duration_conflict_alt_resource.json");
    assertEquals(CheckResult.Status.CONSISTENT, r.status());
    assertTrue(uses(r.witness(), "C", "R1"), r.witness().toTable());
  }

  @Test
  void chainResponseContradictsNotResponse() throws Exception {
    assertEquals(CheckResult.Status.NO_TRACE_WITHIN_BOUND, check("chain_vs_not_response.decl", "ab.json").status());
  }

  @Test
  void initContradictsPrecedence() throws Exception {
    assertEquals(CheckResult.Status.NO_TRACE_WITHIN_BOUND, check("init_vs_precedence.decl", "ab.json").status());
  }

  @Test
  void precedenceWindowDependsOnTargetDuration() throws Exception {
    CheckResult r = check("precedence_window.decl", "precedence_window.json");
    assertEquals(CheckResult.Status.CONSISTENT, r.status());
    assertTrue(uses(r.witness(), "A", "R0"), r.witness().toTable());

    ResourceAssignment slowOnly = ResourceAssignment.parse("""
        [ {"task":"A","resource":"R1","duration":6}, {"task":"B","resource":"R0","duration":3} ]""", "test");
    assertEquals(CheckResult.Status.NO_TRACE_WITHIN_BOUND, check("precedence_window.decl", slowOnly, false).status());
  }

  @Test
  void activationWindowIsAbsolute() throws Exception {
    ResourceAssignment a = ResourceAssignment.parse(FIXTURES.resolve("activation_window.json"));
    CheckResult r = check("activation_window.decl", a, false);
    assertEquals(CheckResult.Status.CONSISTENT, r.status());
    TimedWord w = r.witness();
    TimedWord.Entry activation = w.entries().stream().filter(e -> e.event().activity().equals("A")).findFirst().orElseThrow();
    assertTrue(activation.start().compareTo(100) > 0, w.toTable());

    assertEquals(CheckResult.Status.NO_TRACE_WITHIN_BOUND, check("activation_window.decl", a, true).status());
  }

  // --- data conditions ---------------------------------------------------------------------------

  private static final List<String> DATA_HEADER = List.of("activity A", "bind A: x", "activity B", "bind B: x",
      "activity C", "x: integer between 0 and 100");
  private static final String DATA_JSON = """
      [ {"task":"A","resource":"R0","duration":2}, {"task":"B","resource":"R0","duration":1},
        {"task":"C","resource":"R0","duration":1} ]""";

  private static CheckResult checkWithData(String json, String... constraints) {
    List<String> lines = new ArrayList<>(DATA_HEADER);
    lines.addAll(List.of(constraints));
    Specification spec = MitlTranslator.translate(RuleSet.of(DeclParser.parse(lines)),
        ResourceAssignment.parse(json, "test"), MitlTranslator.Options.DEFAULT);
    return new Z3BoundedChecker(BOUND, 0).check(spec);
  }

  @Test
  void activationConditionLetsAnEventAvoidARule() {
    CheckResult r = checkWithData(DATA_JSON, "Existence[A] | |", "Response[A, B] |A.x > 50 | |", "Absence[B] | |");
    assertEquals(CheckResult.Status.CONSISTENT, r.status());
    assertEquals("x=0", r.witness().get(0).event().data(), r.witness().toTable());

    // The A that Existence requires always activates the Response (x > 60 implies x > 50).
    assertEquals(CheckResult.Status.NO_TRACE_WITHIN_BOUND, checkWithData(DATA_JSON,
        "Existence[A] |A.x > 60 |", "Response[A, B] |A.x > 50 | |", "Absence[B] | |").status());
  }

  @Test
  void targetConditionDecidesWhatANegativeRuleForbids() {
    assertEquals(CheckResult.Status.CONSISTENT, checkWithData(DATA_JSON,
        "Existence[A] | |", "Response[A, B] | |T.x > 5 |0,10,h", "Not Response[A, B] | |T.x <= 5 |").status());
    assertEquals(CheckResult.Status.NO_TRACE_WITHIN_BOUND, checkWithData(DATA_JSON,
        "Existence[A] | |", "Response[A, B] | |T.x > 5 |0,10,h", "Not Response[A, B] | |T.x > 3 |").status());
  }

  @Test
  void chainedTargetActivatesAnotherRule() {
    // The B that Response[A, B] demands has x > 5, so it activates Response[B, C]; C is absent.
    assertEquals(CheckResult.Status.NO_TRACE_WITHIN_BOUND, checkWithData(DATA_JSON,
        "Existence[A] | |", "Response[A, B] | |T.x > 5 |", "Response[B, C] |A.x > 3 | |", "Absence[C] | |").status());
    assertEquals(CheckResult.Status.CONSISTENT, checkWithData(DATA_JSON,
        "Existence[A] | |", "Response[A, B] | |T.x > 5 |", "Response[B, C] |A.x < 3 | |", "Absence[C] | |").status());
  }

  @Test
  void excludingTargetConditionsNeedTwoTargetEvents() {
    String[] model = {"Existence[A] | |", "Response[A, B] | |T.x > 5 |0,3,h", "Response[A, B] | |T.x < 2 |0,3,h"};
    // B takes 1h: B (x > 5) at 2 and B (x < 2) at 3 both start within [0,3] after A ends at 2.
    CheckResult r = checkWithData(DATA_JSON, model);
    assertEquals(CheckResult.Status.CONSISTENT, r.status());
    assertEquals(2, r.witness().entries().stream().filter(e -> e.event().activity().equals("B")).count(), r.witness().toTable());
    // B takes 4h: the second B cannot start in time.
    assertEquals(CheckResult.Status.NO_TRACE_WITHIN_BOUND, checkWithData("""
        [ {"task":"A","resource":"R0","duration":2}, {"task":"B","resource":"R0","duration":4} ]""", model).status());
  }

  // --- activities that no constraint mentions ----------------------------------------------------

  private static List<String> activities(TimedWord w) {
    return w.entries().stream().map(e -> e.event().activity()).toList();
  }

  @Test
  void activityNoConstraintMentionsCanSeparateActivationAndTarget() throws Exception {
    // A needs a later B, but not right after it: the event that stands for C and D goes in between.
    CheckResult r = check("other_activity.decl", "other_activity.json");
    assertEquals(CheckResult.Status.CONSISTENT, r.status());
    assertEquals(List.of("A", "D", "B"), activities(r.witness()), r.witness().toTable());

    // Without a duration for C or D, neither can occur.
    ResourceAssignment ab = ResourceAssignment.parse("""
        [ {"task":"A","resource":"R0","duration":2}, {"task":"B","resource":"R0","duration":1} ]""", "test");
    assertEquals(CheckResult.Status.NO_TRACE_WITHIN_BOUND, check("other_activity.decl", ab, false).status());
  }

  @Test
  void activityNoConstraintMentionsCanStartTheClock() {
    // Time 0 is the start of the first event, and A may not occur within [0,10]: another event comes first.
    String[] model = {"Existence[A] | |", "Absence[A] | | 0,10,h", "Absence[B] | |"};
    CheckResult r = checkWithData(DATA_JSON, model);
    assertEquals(CheckResult.Status.CONSISTENT, r.status());
    assertEquals(List.of("C", "A"), activities(r.witness()), r.witness().toTable());
    assertTrue(r.witness().get(1).start().compareTo(10) > 0, r.witness().toTable());

    assertEquals(CheckResult.Status.NO_TRACE_WITHIN_BOUND, checkWithData("""
        [ {"task":"A","resource":"R0","duration":2}, {"task":"B","resource":"R0","duration":1} ]""", model).status());
  }

  @Test
  void dataConditionsFixture() throws Exception {
    CheckResult r = check("data_conditions.decl", "data_conditions.json");
    assertEquals(CheckResult.Status.CONSISTENT, r.status());
  }

  @Test
  void sampleModelsAreConsistent() throws Exception {
    String[][] samples = {
        {"a20g6_7_timed_parsed.decl", "a20g6_resource_3.json"},
        {"a27g7XOR_7_timed_parsed.decl", "a27g7XOR_resource_5.json"},
        {"a29g9AND_7_timed_parsed.decl", "a29g9AND_resource_7.json"}};
    for (String[] s : samples) {
      RuleSet rules = RuleSet.of(DeclParser.parse(Path.of("input/declare", s[0])));
      Specification spec = MitlTranslator.translate(rules, ResourceAssignment.parse(Path.of("input/assignments", s[1])),
          MitlTranslator.Options.DEFAULT);
      assertEquals(CheckResult.Status.CONSISTENT, new Z3BoundedChecker(BOUND, 0).check(spec).status(), s[0]);
    }
  }
}
