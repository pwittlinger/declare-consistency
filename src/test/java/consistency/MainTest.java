package consistency;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;

/** The command line (with the in-process Z3 back-end where a test needs one). */
class MainTest {

  private static final String FIXTURES = "src/test/resources/fixtures/";

  private record Run(int exitCode, String out, String err) {}

  private static Run run(String... args) {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    ByteArrayOutputStream err = new ByteArrayOutputStream();
    int code = Main.run(args, new PrintStream(out, true, StandardCharsets.UTF_8),
        new PrintStream(err, true, StandardCharsets.UTF_8));
    return new Run(code, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
  }

  @Test
  void structuralCheckNeedsNoAssignment() {
    Run consistent = run("-d", FIXTURES + "precedence_window.decl", "--structural");
    assertEquals(0, consistent.exitCode(), consistent.err());
    assertTrue(consistent.out().contains("Structural check (untimed"), consistent.out());
    assertTrue(consistent.out().contains("Result: STRUCTURALLY CONSISTENT (e.g. A, B)"), consistent.out());

    Run inconsistent = run("-d", FIXTURES + "init_vs_precedence.decl", "--structural", "-q");
    assertEquals(1, inconsistent.exitCode());
    assertEquals("Result: STRUCTURALLY INCONSISTENT (conflict: lines 3, 4)", inconsistent.out().strip());
  }

  @Test
  void assignmentIsRequiredForTheTimedCheck() {
    Run r = run("-d", FIXTURES + "init_vs_precedence.decl");
    assertEquals(2, r.exitCode());
    assertTrue(r.err().contains("missing option -a/--assignment"), r.err());
  }

  @Test
  void structuralConflictDecidesTheTimedCheck() {
    Run r = run("-d", FIXTURES + "init_vs_precedence.decl", "-a", FIXTURES + "ab.json");
    assertEquals(1, r.exitCode(), r.err());
    assertTrue(r.out().contains("Their windows only add requirements"), r.out());
    assertTrue(r.out().contains("Result: INCONSISTENT (structural conflict, lines 3, 4"), r.out());
    assertFalse(r.out().contains("Checking with"), r.out());
  }

  @Test
  void activitiesNoConstraintMentionsAreExplained() {
    Run r = run("-d", FIXTURES + "other_activity.decl", "-a", FIXTURES + "other_activity.json", "-k", "4");
    assertEquals(0, r.exitCode(), r.err());
    assertTrue(r.out().contains("consistent, a shortest trace: A, C, B"), r.out());
    assertTrue(r.out().contains("(C stands for every activity that no constraint mentions (C, D), as no rule tells "
        + "them apart)"), r.out());
    assertTrue(r.out().contains("(D_R1 stands for every activity that no constraint mentions (C, D), as no rule "
        + "tells them apart; this one has the shortest duration)"), r.out());
    assertTrue(r.out().contains("Result: CONSISTENT (witness of length 3)"), r.out());
  }

  @Test
  void structuralConflictThatDoesNotCarryOverIsReported() {
    Run r = run("-d", FIXTURES + "activation_window.decl", "--structural");
    assertEquals(1, r.exitCode(), r.err());
    assertTrue(r.out().contains("Dropping the windows makes Response[A, B] (line 9) stricter"), r.out());
    assertTrue(r.out().contains("only the temporal check can decide"), r.out());
  }
}
