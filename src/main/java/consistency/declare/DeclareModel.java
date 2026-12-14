package consistency.declare;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** A parsed .decl file: activities (in declaration order), their bound attributes, and constraints. */
public final class DeclareModel {

  private final Set<String> activities;
  private final Map<String, List<String>> bindings;
  private final Map<String, Attribute> attributes;
  private final List<DeclareConstraint> constraints;
  private final List<String> warnings;

  public DeclareModel(Set<String> activities, Map<String, List<String>> bindings,
      Map<String, Attribute> attributes, List<DeclareConstraint> constraints, List<String> warnings) {
    this.activities = new LinkedHashSet<>(activities);
    this.bindings = new LinkedHashMap<>(bindings);
    this.attributes = new LinkedHashMap<>(attributes);
    this.constraints = List.copyOf(constraints);
    this.warnings = List.copyOf(warnings);
  }

  public Set<String> activities() {
    return Set.copyOf(activities);
  }

  /** Activities in declaration order. */
  public List<String> activitiesInOrder() {
    return new ArrayList<>(activities);
  }

  /** Attribute names bound to each activity. */
  public Map<String, List<String>> bindings() {
    return bindings;
  }

  public Map<String, Attribute> attributes() {
    return attributes;
  }

  public List<DeclareConstraint> constraints() {
    return constraints;
  }

  /** Activities that occur in at least one constraint, in declaration order. */
  public List<String> constrainedActivities() {
    Set<String> used = new LinkedHashSet<>();
    for (String activity : activities) {
      for (DeclareConstraint c : constraints) {
        if (c.arguments().contains(activity)) {
          used.add(activity);
          break;
        }
      }
    }
    return new ArrayList<>(used);
  }

  public List<String> warnings() {
    return warnings;
  }
}
