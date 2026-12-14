package consistency.grouping;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import consistency.declare.DeclParser;
import consistency.grouping.ActivationAnalysis.Chain;
import consistency.grouping.ActivationAnalysis.Direction;
import consistency.grouping.ActivationAnalysis.Relation;

class ActivationAnalysisTest {

  private static ActivationAnalysis analyse(String... constraints) {
    List<String> lines = new ArrayList<>(List.of("activity A", "bind A: x, cat", "activity B", "bind B: x",
        "activity C", "activity D", "x: integer between 0 and 100", "cat: c1, c2, c3"));
    lines.addAll(List.of(constraints));
    return ActivationAnalysis.of(RuleSet.of(DeclParser.parse(lines)));
  }

  private static List<String> chains(ActivationAnalysis a) {
    return a.chains().stream().map(c -> c.sourceLabel() + " " + c.demandedLabel() + " -> " + c.group().label()
        + " " + c.strength()).toList();
  }

  @Test
  void relationsBetweenActivationConditionsOfOneActivity() {
    ActivationAnalysis a = analyse(
        "Response[A, B] |A.x > 50 | |",
        "Not Response[A, C] |A.x <= 50 | |",
        "Response[A, D] |A.x > 70 | |",
        "Chain Response[A, D] |A.cat is c1 | |",
        "Response[A, C] | | |");
    assertEquals(1, a.sharedActivations().size());
    ActivationAnalysis.SharedActivation s = a.sharedActivations().get(0);
    assertEquals("A", s.activity());
    assertEquals(5, s.groups().size());
    List<String> pairs = s.pairs().stream()
        .map(p -> p.first().conditionText() + " / " + p.second().conditionText() + ": " + p.relation()).toList();
    assertEquals(List.of(
        "x > 50 / x <= 50: " + Relation.EXCLUSIVE,
        "x > 50 / x > 70: " + Relation.SECOND_IMPLIES_FIRST,
        "x > 50 / cat is c1: " + Relation.OVERLAPPING,
        "x <= 50 / x > 70: " + Relation.EXCLUSIVE,
        "x <= 50 / cat is c1: " + Relation.OVERLAPPING,
        "x > 70 / cat is c1: " + Relation.OVERLAPPING), pairs);
    // [any] fires on every event, and x <= 50 or x > 50 always holds: 6 combinations, none empty
    assertEquals(6, s.combinations().size());
    assertTrue(s.combinations().stream().allMatch(c -> c.groups().size() >= 2), s.combinations().toString());
  }

  @Test
  void chainStrengthComparesTheDemandedConditionWithTheActivationCondition() {
    ActivationAnalysis a = analyse(
        "Response[A, B] | |T.x > 50 |",
        "Response[B, C] |A.x > 10 | |",        // x > 50 implies x > 10
        "Response[B, D] |A.x > 60 | |",        // depends on the value
        "Not Response[B, C] |A.x < 20 | |",    // excluded by x > 50
        "Existence[A] |A.cat is c1 |",
        "Precedence[C, A] |A.cat in (c1, c2) | |");
    assertEquals(List.of(
        "Existence[A] A [cat is c1] -> A [any] ALWAYS",
        "Existence[A] A [cat is c1] -> A [cat in (c1, c2)] ALWAYS",
        "Response[A, B] B [x > 50] -> B [x > 10] ALWAYS",
        "Response[A, B] B [x > 50] -> B [x > 60] POSSIBLY",
        "Response[A, B] B [x > 50] -> B [x < 20] NEVER"), chains(a));
    assertEquals(Direction.ANY, a.chains().get(0).direction());
    assertEquals(Direction.FUTURE, a.chains().get(2).direction());
    assertTrue(a.endlessChains().isEmpty());
  }

  @Test
  void negativeRulesDemandNothing() {
    ActivationAnalysis a = analyse("Not Response[A, B] | | |", "Response[B, C] | | |");
    assertTrue(a.chains().isEmpty(), chains(a).toString());
  }

  @Test
  void endlessChainsInOneDirection() {
    ActivationAnalysis a = analyse(
        "Response[A, B] | |T.x > 5 |",
        "Chain Response[B, A] |A.x > 3 | |",
        "Response[C, A] | | |",
        "Existence[C] | |");
    assertEquals(1, a.endlessChains().size());
    assertEquals(List.of("A [any]", "B [x > 3]"),
        a.endlessChains().get(0).groups().stream().map(ActivationGroup::label).toList());
    assertEquals(Direction.FUTURE, a.endlessChains().get(0).direction());
    assertEquals(List.of("C [any]"), a.blockedGroups().stream().map(ActivationGroup::label).toList());
    List<Chain> unsatisfiable = a.unsatisfiableDemands();
    assertEquals(1, unsatisfiable.size());
    assertEquals("Existence[C]", unsatisfiable.get(0).sourceLabel());

    // The target may avoid the activation condition: no endless chain.
    assertTrue(analyse("Response[A, B] | |T.x > 5 |", "Chain Response[B, A] |A.x < 3 | |").endlessChains().isEmpty());
    // An activation window limits the activations that demand anything.
    assertTrue(analyse("Response[A, B] | | |0,100,h/1,2,h", "Response[B, A] | | |").endlessChains().isEmpty());
    // Self loop in the past.
    ActivationAnalysis past = analyse("Precedence[A, A] | | |");
    assertEquals(Direction.PAST, past.endlessChains().get(0).direction());
    // Mixed directions can share events (A then B satisfies both).
    assertTrue(analyse("Response[A, B] | | |", "Precedence[A, B] | | |").endlessChains().isEmpty());
  }

  @Test
  void groupDemandingAnImpossibleTargetIsBlocked() {
    ActivationAnalysis a = analyse("Response[A, B] | |T.x > 100 |");
    assertEquals(List.of("A [any]"), a.blockedGroups().stream().map(ActivationGroup::label).toList());
  }
}
