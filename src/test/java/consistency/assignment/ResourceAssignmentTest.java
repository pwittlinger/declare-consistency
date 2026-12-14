package consistency.assignment;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;

import consistency.declare.DeclParser;
import consistency.declare.DeclareModel;

class ResourceAssignmentTest {

  @Test
  void parsesSampleAssignment() throws Exception {
    ResourceAssignment a = ResourceAssignment.parse(Path.of("input/assignments/a20g6_resource_3.json"));
    assertEquals(List.of(new ResourceOption("R0", 2), new ResourceOption("R2", 1), new ResourceOption("R1", 4)),
        a.optionsFor("ActivityA"));
    assertTrue(a.optionsFor("ActivityZ").isEmpty());
  }

  @Test
  void rejectsDuplicatesAndBadDurations() {
    assertThrows(IllegalArgumentException.class, () -> ResourceAssignment.parse(
        "[{\"task\":\"A\",\"resource\":\"R0\",\"duration\":1},{\"task\":\"A\",\"resource\":\"R0\",\"duration\":2}]", "t"));
    assertThrows(IllegalArgumentException.class, () -> ResourceAssignment.parse(
        "[{\"task\":\"A\",\"resource\":\"R0\",\"duration\":1.5}]", "t"));
    assertThrows(IllegalArgumentException.class, () -> ResourceAssignment.parse(
        "[{\"task\":\"A\",\"resource\":\"R0\"}]", "t"));
  }

  @Test
  void validatorReportsMissingDurations() {
    DeclareModel model = DeclParser.parse(List.of("activity A", "activity B", "activity C", "Response[A, B] | | | 2,5,h"));
    ResourceAssignment a = ResourceAssignment.parse(
        "[{\"task\":\"A\",\"resource\":\"R0\",\"duration\":1},{\"task\":\"X\",\"resource\":\"R0\",\"duration\":1}]", "t");
    AssignmentValidator.Report report = AssignmentValidator.validate(model, a);
    assertFalse(report.ok());
    assertEquals(1, report.errors().size());   // B is constrained but has no duration
    assertTrue(report.errors().get(0).startsWith("Activity B "));
    assertEquals(1, report.warnings().size()); // C is unconstrained
    assertEquals(1, report.infos().size());    // X is not in the model
  }
}
