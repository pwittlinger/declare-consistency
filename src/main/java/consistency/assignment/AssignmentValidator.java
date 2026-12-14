package consistency.assignment;

import java.util.ArrayList;
import java.util.List;

import consistency.declare.DeclareModel;

/**
 * Checks that the assignment covers the DECLARE model.
 *
 * <ul>
 *   <li>error: an activity used in a constraint has no resource (no duration known)</li>
 *   <li>warning: a declared activity that no constraint uses has no resource (it is left out)</li>
 *   <li>info: the assignment lists activities the model does not declare (ignored)</li>
 * </ul>
 */
public final class AssignmentValidator {

  public record Report(List<String> errors, List<String> warnings, List<String> infos) {
    public boolean ok() {
      return errors.isEmpty();
    }
  }

  private AssignmentValidator() {}

  public static Report validate(DeclareModel model, ResourceAssignment assignment) {
    List<String> errors = new ArrayList<>();
    List<String> warnings = new ArrayList<>();
    List<String> infos = new ArrayList<>();
    List<String> constrained = model.constrainedActivities();

    for (String activity : model.activitiesInOrder()) {
      if (!assignment.optionsFor(activity).isEmpty()) {
        continue;
      }
      if (constrained.contains(activity)) {
        errors.add("Activity " + activity + " is used in a constraint but has no resource/duration in the assignment");
      } else {
        warnings.add("Activity " + activity + " has no resource/duration in the assignment (unconstrained, left out)");
      }
    }

    List<String> extra = new ArrayList<>();
    for (String task : assignment.activities()) {
      if (!model.activities().contains(task)) {
        extra.add(task);
      }
    }
    if (!extra.isEmpty()) {
      infos.add("Assignment lists activities not declared in the model (ignored): " + String.join(", ", extra));
    }
    return new Report(errors, warnings, infos);
  }
}
