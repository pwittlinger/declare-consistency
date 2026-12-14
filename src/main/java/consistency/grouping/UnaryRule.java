package consistency.grouping;

import consistency.data.DataCondition;
import consistency.declare.DeclareConstraint;
import consistency.declare.TimeWindow;

/**
 * A unary constraint. The window is absolute (hours from the start of the trace, i.e. the first event).
 * Only events of the activity that satisfy the data condition count.
 *
 * @param condition data condition on the activity's events, or null for all of them
 * @param window window in which occurrences count, or null for the whole trace
 */
public record UnaryRule(DeclareConstraint source, Kind kind, String activity, DataCondition condition, TimeWindow window) {

  public enum Kind {
    /** At least one occurrence starts within the window. */
    EXISTENCE,
    /** No occurrence starts within the window. */
    ABSENCE,
    /** The first event is the activity (and time 0 lies in the window, if one is given). */
    INIT
  }

  /** Whether the empty trace satisfies this rule. */
  public boolean satisfiedByEmptyTrace() {
    return kind == Kind.ABSENCE;
  }

  /** Whether the rule requires an event (Existence, Init). */
  public boolean demandsEvent() {
    return kind != Kind.ABSENCE;
  }

  /** The activity with its condition, e.g. {@code ActivityB [x > 5]}. */
  public String activityLabel() {
    return activity + (condition == null ? "" : " [" + condition.display() + "]");
  }

  @Override
  public String toString() {
    return kind + " " + activityLabel() + (window != null ? " in " + window + " (absolute)" : "")
        + "   from " + source.label();
  }
}
