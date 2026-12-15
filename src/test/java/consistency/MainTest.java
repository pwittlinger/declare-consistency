package consistency;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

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
  void petriNetIsCheckedAsWell() {
    Run r = run("-d", "input/declare/a20g6_7_timed_parsed.decl", "-a", "input/assignments/a20g6_resource_3.json",
        "-p", "input/petrinet/a20g6.pnml", "-q");
    assertEquals(0, r.exitCode(), r.err());
    assertTrue(r.out().contains("Result (DECLARE model): CONSISTENT (witness of length 1)"), r.out());
    assertTrue(r.out().contains("Result (with the Petri net): CONSISTENT (witness of length 10; 12 events once each gap"
        + " is spelled out)"), r.out());
  }

  @Test
  void theNetCanMakeAConsistentModelInconsistent(@TempDir Path dir) throws Exception {
    Path formula = dir.resolve("f.mitl");
    Run r = run("-d", FIXTURES + "net_chain.decl", "-a", FIXTURES + "net_chain.json", "-p", FIXTURES + "net_chain.pnml",
        "-q", "--emit-mightyppl", formula.toString());
    assertEquals(4, r.exitCode(), r.err());
    assertTrue(r.out().contains("Result (DECLARE model): CONSISTENT"), r.out());
    assertTrue(r.out().contains("Result (with the Petri net): INCONSISTENT (structural conflict with the Petri net,"
        + " line 5"), r.out());
    assertFalse(Files.readString(formula).contains("net_state"));
    assertTrue(Files.readString(dir.resolve("f-net.mitl")).contains("net_state_0"));

    Run structural = run("-d", FIXTURES + "net_chain.decl", "-p", FIXTURES + "net_chain.pnml", "--structural", "-q");
    assertEquals(4, structural.exitCode(), structural.err());
    assertTrue(structural.out().contains("Result (DECLARE model): STRUCTURALLY CONSISTENT (e.g. A, C)"), structural.out());
    assertTrue(structural.out().contains("Result (with the Petri net): STRUCTURALLY INCONSISTENT (conflict: line 5 with"
        + " the Petri net)"), structural.out());
  }

  @Test
  void everyActivityOfTheNetNeedsADuration() {
    Run r = run("-d", FIXTURES + "net_chain.decl", "-a", FIXTURES + "ab.json", "-p", FIXTURES + "net_chain.pnml");
    assertEquals(2, r.exitCode());
    assertTrue(r.err().contains("Activity H of the Petri net has no resource/duration in the assignment"), r.err());
  }

  @Test
  void structuralConflictThatDoesNotCarryOverIsReported() {
    Run r = run("-d", FIXTURES + "activation_window.decl", "--structural");
    assertEquals(1, r.exitCode(), r.err());
    assertTrue(r.out().contains("Dropping the windows makes Response[A, B] (line 9) stricter"), r.out());
    assertTrue(r.out().contains("only the temporal check can decide"), r.out());
  }
}
