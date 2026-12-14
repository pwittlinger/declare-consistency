package consistency.mitl.export;

import static consistency.mitl.Formulas.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.List;

import org.junit.jupiter.api.Test;

import consistency.assignment.ResourceAssignment;
import consistency.declare.DeclParser;
import consistency.grouping.RuleSet;
import consistency.mitl.EventProposition;
import consistency.mitl.Interval;
import consistency.mitl.NamedFormula;
import consistency.mitl.Specification;
import consistency.translation.MitlTranslator;

class MightyPplWriterTest {

  private static final EventProposition A = new EventProposition("ActivityA_R0", "ActivityA", "R0", 2);
  private static final EventProposition B = new EventProposition("ActivityB_R0", "ActivityB", "R0", 3);

  private static String write(NamedFormula... invariants) {
    return MightyPplWriter.write(new Specification(List.of(A, B), List.of(), List.of(invariants))).strip();
  }

  @Test
  void writesAlphabetAxiomsAndInvariantWithStrictGlobally() {
    String s = write(new NamedFormula("r", implies(prop("ActivityA_R0"), eventually(Interval.closed(4, 7), prop("ActivityB_R0")))));
    String inv = "(activityA_R0 || activityB_R0) && (!(activityA_R0 && activityB_R0))"
        + " && (activityA_R0 -> (F[4, 7] activityB_R0))";
    assertEquals("(" + inv + " && (G[0, infty) (" + inv + ")))", s);
  }

  @Test
  void nextAndPreviousBecomeFalseUntilSince() {
    String s = write(new NamedFormula("r", and(
        next(Interval.closed(1, 2), prop("ActivityB_R0")),
        prev(Interval.rightOpen(0, 3), prop("ActivityA_R0")),
        not(eventually(Interval.rightOpen(0, 2), TRUE)),
        atAbsoluteTime(Interval.closed(0, 100)))));
    assertTrue(s.contains("(false U[1, 2] activityB_R0)"), s);
    assertTrue(s.contains("(false S[0, 3) activityA_R0)"), s);
    assertTrue(s.contains("!(F[0, 2) true)"), s);
    assertTrue(s.contains("(!(false S[0, infty) true)) || (O[0, 100] (!(false S[0, infty) true)))"), s);
  }

  @Test
  void identifiersMatchMightyPplGrammar() throws Exception {
    Specification spec = MitlTranslator.translate(
        RuleSet.of(DeclParser.parse(java.nio.file.Path.of("input/declare/a20g6_7_timed_parsed.decl"))),
        ResourceAssignment.parse(java.nio.file.Path.of("input/assignments/a20g6_resource_3.json")),
        MitlTranslator.Options.DEFAULT);
    String s = MightyPplWriter.write(spec);
    // Every identifier starts with a lower-case letter; operators are single upper-case letters.
    for (String token : s.split("[^A-Za-z0-9_]+")) {
      if (token.isEmpty() || token.chars().allMatch(Character::isDigit)) {
        continue;
      }
      assertTrue(token.matches("[a-z][A-Za-z0-9_]*|[FGOHUS]"), "bad token " + token);
    }
    // Intervals only appear right after an operator letter; without them, parentheses balance exactly.
    String withoutIntervals = s.replaceAll("([FGOHUS])[\\[(]\\d+, (\\d+|infty)[\\])]", "$1");
    assertFalse(withoutIntervals.contains("[") || withoutIntervals.contains("]"), withoutIntervals);
    int depth = 0;
    for (char c : withoutIntervals.toCharArray()) {
      if (c == '(') depth++;
      if (c == ')') depth--;
      assertTrue(depth >= 0, "unbalanced parenthesis");
    }
    assertEquals(0, depth, "unclosed parenthesis");
  }
}
