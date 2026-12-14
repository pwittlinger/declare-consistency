package consistency.grouping;

import java.util.List;

import consistency.data.DataCondition;

/**
 * All rules that share the same activation condition: the same activation activity and, up to
 * equivalence within the declared attribute domains, the same activation data condition.
 *
 * @param activity the activation activity
 * @param condition the activation data condition, or null if every event of the activity activates
 *     the group (no condition, or one that holds for all values)
 */
public record ActivationGroup(String activity, DataCondition condition, List<TimedRule> rules) {

  public ActivationGroup {
    rules = List.copyOf(rules);
  }

  public List<String> targets() {
    return rules.stream().map(TimedRule::target).distinct().toList();
  }

  /** E.g. {@code ActivityA [x > 5]}, or {@code ActivityA [any]} without a condition. */
  public String label() {
    return activity + " [" + conditionText() + "]";
  }

  /** The condition without the A./T. prefixes, or {@code any}. */
  public String conditionText() {
    return condition == null ? "any" : condition.display();
  }

  @Override
  public String toString() {
    return label();
  }
}
