package consistency.grouping;

import consistency.data.DataCondition;
import consistency.declare.DeclareConstraint;
import consistency.declare.TimeWindow;

/**
 * One activation-to-target obligation derived from a binary constraint. Succession-style templates
 * yield two rules (one per direction).
 *
 * @param activationCondition data condition the activation event must satisfy for the rule to apply, or null
 * @param targetCondition data condition an event of the target activity must satisfy to count as target, or null
 * @param activationWindow absolute window in which the activation must start for the rule to apply, or null
 * @param targetWindow gap window between the two executions (see {@link RuleKind}), or null for untimed
 */
public record TimedRule(DeclareConstraint source, RuleKind kind, String activation, DataCondition activationCondition,
    String target, DataCondition targetCondition, TimeWindow activationWindow, TimeWindow targetWindow) {

  /** The target with its condition, e.g. {@code ActivityB [x > 5]}. */
  public String targetLabel() {
    return target + (targetCondition == null ? "" : " [" + targetCondition.display() + "]");
  }

  @Override
  public String toString() {
    StringBuilder sb = new StringBuilder();
    sb.append(kind).append(" -> ").append(targetLabel()).append(" (").append(kind.description()).append(")");
    if (targetWindow != null) {
      sb.append(", gap ").append(targetWindow);
    }
    if (activationWindow != null) {
      sb.append(", only if activation starts in ").append(activationWindow).append(" (absolute)");
    }
    sb.append("   from ").append(source.label());
    return sb.toString();
  }
}
