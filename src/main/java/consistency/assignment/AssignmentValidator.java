package consistency.assignment;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import consistency.declare.DeclareModel;

/**
 * Checks that the assignment covers the DECLARE model (and the Petri net, if there is one).
 *
 * <ul>
 *   <li>error: an activity used in a constraint, or an activity of the Petri net, has no resource
 *       (no duration known)</li>
 *   <li>warning: a declared activity that no constraint uses and the net does not contain has no
 *       resource (it is left out)</li>
 *   <li>info: the assignment lists activities that neither the model nor the net contains
 *       (ignored), or the net contains activities the model does not declare</li>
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
    return validate(model, List.of(), assignment);
  }

  /** @param netActivities the activities of the Petri net; empty without one */
  public static Report validate(DeclareModel model, Collection<String> netActivities, ResourceAssignment assignment) {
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
      } else if (netActivities.contains(activity)) {
        errors.add("Activity " + activity + " of the Petri net has no resource/duration in the assignment");
      } else {
        warnings.add("Activity " + activity + " has no resource/duration in the assignment (unconstrained, left out)");
      }
    }
    List<String> undeclared = new ArrayList<>();
    for (String activity : netActivities) {
      if (model.activities().contains(activity)) {
        continue;
      }
      undeclared.add(activity);
      if (assignment.optionsFor(activity).isEmpty()) {
        errors.add("Activity " + activity + " of the Petri net has no resource/duration in the assignment");
      }
    }
    if (!undeclared.isEmpty()) {
      infos.add("The Petri net contains activities the DECLARE model does not declare: " + String.join(", ", undeclared));
    }

    List<String> extra = new ArrayList<>();
    for (String task : assignment.activities()) {
      if (!model.activities().contains(task) && !netActivities.contains(task)) {
        extra.add(task);
      }
    }
    if (!extra.isEmpty()) {
      infos.add("Assignment lists activities " + (netActivities.isEmpty() ? "not declared in the model"
          : "in neither the model nor the Petri net") + " (ignored): " + String.join(", ", extra));
    }
    return new Report(errors, warnings, infos);
  }
}
