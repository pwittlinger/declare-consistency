package consistency.grouping;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import consistency.declare.DeclParser;
import consistency.declare.DeclareModel;

class RuleSetTest {

  @Test
  void groupsRulesBySharedActivation() {
    DeclareModel model = DeclParser.parse(List.of("activity A", "activity B", "activity C", "activity D",
        "Response[A, B] | | | 2,5,h",
        "Chain Response[A, C] | | | 0,1,h",
        "Precedence[D, A] | | | 1,2,h",   // activated by A as well
        "Response[B, C] | | |",
        "Existence[A] | |"));
    RuleSet rules = RuleSet.of(model);

    assertEquals(2, rules.groups().size());
    ActivationGroup a = rules.groups().get(0);
    assertEquals("A", a.activity());
    assertEquals(List.of("B", "C", "D"), a.targets());
    assertEquals(List.of(RuleKind.RESPONSE, RuleKind.CHAIN_RESPONSE, RuleKind.PRECEDENCE),
        a.rules().stream().map(TimedRule::kind).toList());
    assertEquals("B", rules.groups().get(1).activity());

    assertEquals(1, rules.unaryRules().size());
    assertFalse(rules.satisfiedByEmptyTrace());
  }

  @Test
  void successionYieldsOneRulePerDirection() {
    RuleSet rules = RuleSet.of(DeclParser.parse(List.of("activity A", "activity B", "Succession[A, B] | | | 1,2,h")));
    assertEquals(2, rules.groups().size());
    assertEquals(RuleKind.RESPONSE, rules.groups().get(0).rules().get(0).kind());
    assertEquals("B", rules.groups().get(1).activity());
    assertEquals(RuleKind.PRECEDENCE, rules.groups().get(1).rules().get(0).kind());
    assertTrue(rules.satisfiedByEmptyTrace());
  }

  @Test
  void rejectsWhatIsNotSupportedYet() {
    assertThrows(UnsupportedFeatureException.class, () -> RuleSet.of(DeclParser.parse(
        List.of("activity A", "activity B", "Co-Existence[A, B] | | |"))));
  }

  private static RuleSet withData(String... constraints) {
    List<String> lines = new ArrayList<>(List.of("activity A", "bind A: x, cat", "activity B", "bind B: x",
        "activity C", "activity D", "activity E", "x: integer between 0 and 100", "cat: c1, c2, c3"));
    lines.addAll(List.of(constraints));
    return RuleSet.of(DeclParser.parse(lines));
  }

  @Test
  void groupsByActivationConditionUpToEquivalence() {
    RuleSet rules = withData(
        "Response[A, B] |A.x > 5 | |",
        "Response[A, C] |A.x >= 6 | |",          // same condition for an integer
        "Not Response[A, D] |A.x <= 5 | |",
        "Response[A, E] | | |",
        "Chain Response[A, E] |A.x >= 0 | |",    // holds for every value: no condition
        "Response[A, B] |A.cat in (c1, c2) | |",
        "Response[A, C] |A.cat is not c3 | |");  // same as in (c1, c2)
    List<String> labels = rules.groups().stream().map(ActivationGroup::label).toList();
    assertEquals(List.of("A [x > 5]", "A [x <= 5]", "A [any]", "A [cat in (c1, c2)]"), labels);
    assertEquals(List.of("B", "C"), rules.groups().get(0).targets());
    assertEquals(2, rules.groups().get(2).rules().size());
    assertEquals(2, rules.groups().get(3).rules().size());
    assertTrue(rules.warnings().stream().anyMatch(w -> w.contains("A.x >= 0") && w.contains("no condition")),
        rules.warnings().toString());
  }

  @Test
  void targetConditionsDoNotSplitGroups() {
    RuleSet rules = withData("Response[A, B] | |T.x > 5 |", "Response[A, B] | |T.x < 2 |");
    assertEquals(1, rules.groups().size());
    assertEquals(3, rules.dataClasses("B").size()); // x < 2, 2 <= x <= 5, x > 5
  }

  @Test
  void successionKeepsEachConditionWithItsActivity() {
    RuleSet rules = withData("Succession[A, B] |A.x > 5 |T.x < 3 |");
    ActivationGroup forward = rules.groups().get(0);
    ActivationGroup backward = rules.groups().get(1);
    assertEquals("A [x > 5]", forward.label());
    assertEquals("B [x < 3]", backward.label());
    assertEquals("x > 5", backward.rules().get(0).targetCondition().display());
  }

  @Test
  void listsTheActivitiesNoConstraintMentions() {
    RuleSet rules = withData("Response[A, B] | | |", "Absence[D] | |");
    assertEquals(List.of("C", "E"), rules.unconstrainedActivities());
  }

  @Test
  void warnsAboutConditionsNoValueSatisfies() {
    RuleSet rules = withData("Response[A, B] |A.x > 100 | |", "Response[A, C] | |", "Existence[B] |A.x < 0 |");
    assertTrue(rules.warnings().stream().anyMatch(w -> w.contains("never activated")), rules.warnings().toString());
    assertTrue(rules.warnings().stream().anyMatch(w -> w.contains("can never be satisfied")), rules.warnings().toString());
  }
}
