package consistency.translation;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;

import org.junit.jupiter.api.Test;

import consistency.assignment.ResourceAssignment;
import consistency.declare.DeclParser;
import consistency.grouping.RuleSet;
import consistency.mitl.MitlPrinter;
import consistency.mitl.NamedFormula;
import consistency.mitl.Specification;

class MitlTranslatorTest {

  private static Specification translate(List<String> decl, String json) {
    return MitlTranslator.translate(RuleSet.of(DeclParser.parse(decl)), ResourceAssignment.parse(json, "test"),
        MitlTranslator.Options.DEFAULT);
  }

  private static List<String> invariants(Specification spec) {
    return spec.invariants().stream().map(NamedFormula::formula).map(MitlPrinter::print).toList();
  }

  private static final String JSON = """
      [ {"task":"A","resource":"R0","duration":2}, {"task":"A","resource":"R1","duration":4},
        {"task":"B","resource":"R0","duration":3} ]""";

  @Test
  void responseWindowIsShiftedByActivationDuration() {
    Specification spec = translate(List.of("activity A", "activity B", "Response[A, B] | | | 2,5,h"), JSON);
    assertEquals(List.of("A_R0", "A_R1", "B_R0"), spec.alphabet().stream().map(e -> e.name()).toList());
    List<String> inv = invariants(spec);
    assertTrue(inv.contains("A_R0 -> !F[0,2) true"), inv.toString());
    assertTrue(inv.contains("A_R0 -> F[4,7] B_R0"), inv.toString());
    assertTrue(inv.contains("A_R1 -> F[6,9] B_R0"), inv.toString());
  }

  @Test
  void precedenceWindowIsShiftedByTargetDuration() {
    Specification spec = translate(List.of("activity A", "activity B", "Precedence[A, B] | | | 2,5,h"), JSON);
    assertTrue(invariants(spec).contains("B_R0 -> (O[4,7] A_R0 | O[6,9] A_R1)"), invariants(spec).toString());
  }

  @Test
  void sharedActivationIsOneConjunction() {
    Specification spec = translate(List.of("activity A", "activity B",
        "Response[A, B] | | | 2,5,h", "Not Chain Response[A, B] | | |"), "[{\"task\":\"A\",\"resource\":\"R0\",\"duration\":1},"
        + "{\"task\":\"B\",\"resource\":\"R0\",\"duration\":1}]");
    assertTrue(invariants(spec).contains("A_R0 -> (F[3,6] B_R0 & !X B_R0)"), invariants(spec).toString());
  }

  @Test
  void dataConditionsSelectActivationsAndTargets() {
    Specification spec = translate(List.of("activity A", "bind A: x", "activity B", "bind B: x",
        "x: integer between 0 and 10",
        "Response[A, B] |A.x > 5 |T.x < 3 |1,2,h",
        "Existence[A] |A.x <= 5 |"),
        "[{\"task\":\"A\",\"resource\":\"R0\",\"duration\":1}, {\"task\":\"B\",\"resource\":\"R0\",\"duration\":1}]");
    // A: x <= 5 (v1) or x > 5 (v2); B: x < 3 (v1) or x >= 3 (v2)
    assertEquals(List.of("A_R0_v1", "A_R0_v2", "B_R0_v1", "B_R0_v2"), spec.alphabet().stream().map(e -> e.name()).toList());
    assertEquals("x=6", spec.event("A_R0_v2").data());
    assertTrue(invariants(spec).contains("A_R0_v2 -> F[2,3] B_R0_v1"), invariants(spec).toString());
    assertEquals("A_R0_v1 | F A_R0_v1", MitlPrinter.print(spec.initial().get(0).formula()));
  }

  @Test
  void oneEventStandsForTheActivitiesNoConstraintMentions() {
    // C, D and E are in no constraint: the shortest option of C and D stands for all three (E has none).
    Specification spec = translate(List.of("activity A", "activity B", "activity C", "activity D", "activity E",
        "Response[A, B] | | |"), """
        [ {"task":"A","resource":"R0","duration":1}, {"task":"B","resource":"R0","duration":1},
          {"task":"C","resource":"R0","duration":3}, {"task":"C","resource":"R1","duration":2},
          {"task":"D","resource":"R0","duration":5} ]""");
    assertEquals(List.of("A_R0", "B_R0", "C_R1"), spec.alphabet().stream().map(e -> e.name()).toList());
    assertTrue(invariants(spec).contains("C_R1 -> !F[0,2) true"), invariants(spec).toString());

    // Without a duration, none of them can occur.
    Specification none = translate(List.of("activity A", "activity B", "activity C", "Response[A, B] | | |"),
        "[{\"task\":\"A\",\"resource\":\"R0\",\"duration\":1}, {\"task\":\"B\",\"resource\":\"R0\",\"duration\":1}]");
    assertEquals(List.of("A_R0", "B_R0"), none.alphabet().stream().map(e -> e.name()).toList());
  }

  @Test
  void untimedAndUnary() {
    Specification spec = translate(List.of("activity A", "activity B",
        "Response[A, B]", "Existence[A] | | 0,10,h", "Absence[B] | |"), JSON);
    assertTrue(invariants(spec).contains("(A_R0 | A_R1) -> F B_R0"), invariants(spec).toString());
    assertTrue(invariants(spec).contains("!B_R0"), invariants(spec).toString());
    assertEquals("A_R0 | A_R1 | F[0,10] (A_R0 | A_R1)", MitlPrinter.print(spec.initial().get(0).formula()));
  }
}
