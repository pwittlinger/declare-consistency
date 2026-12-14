package consistency.declare;

import java.util.List;

import consistency.data.DataCondition;

/**
 * One constraint line of a .decl file.
 *
 * <p>Time windows are assigned by position. For binary templates a single window segment is the
 * target window and two segments are activation window then target window. For unary templates the
 * single segment is the window in which the activity's occurrences count (stored as activation
 * window).
 *
 * <p>Data conditions: the first field restricts the activation event ({@code A.<attribute>}; for
 * unary templates the constrained event), the second the target event ({@code T.<attribute>}). For
 * the precedence family the activation is the second argument.
 *
 * @param arguments activities in bracket order, e.g. {@code [ActivityF, ActivityO]} for
 *     {@code Precedence[ActivityF, ActivityO]}
 * @param activationCondition condition on the activation event, or null
 * @param targetCondition condition on the target event, or null (always null for unary templates)
 * @param activationWindow absolute window (hours from trace start), or null
 * @param targetWindow window relative to the activation (end of activation to start of target), or null
 */
public record DeclareConstraint(
    DeclareTemplate template,
    List<String> arguments,
    DataCondition activationCondition,
    DataCondition targetCondition,
    TimeWindow activationWindow,
    TimeWindow targetWindow,
    int lineNumber,
    String text) {

  public DeclareConstraint {
    arguments = List.copyOf(arguments);
  }

  /** The activity whose occurrences trigger the constraint. */
  public String activation() {
    return activation(template, arguments);
  }

  /** The activity the constraint looks for, or null for unary templates. */
  public String target() {
    if (template.isUnary()) {
      return null;
    }
    return template.reverseActivationTarget() ? arguments.get(0) : arguments.get(1);
  }

  static String activation(DeclareTemplate template, List<String> arguments) {
    if (template.isUnary()) {
      return arguments.get(0);
    }
    return template.reverseActivationTarget() ? arguments.get(1) : arguments.get(0);
  }

  public boolean hasDataConditions() {
    return activationCondition != null || targetCondition != null;
  }

  /** Short label such as {@code Response[ActivityG, ActivityP]}. */
  public String label() {
    return template.templateName() + "[" + String.join(", ", arguments) + "]";
  }

  @Override
  public String toString() {
    return text;
  }
}
