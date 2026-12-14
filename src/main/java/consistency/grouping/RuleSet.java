package consistency.grouping;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import consistency.data.Condition;
import consistency.data.DataCondition;
import consistency.declare.DeclareConstraint;
import consistency.declare.DeclareModel;
import consistency.declare.DeclareTemplate;

/**
 * The constraints of a model, split into rules and grouped by activation condition (step 3).
 *
 * <p>Binary constraints become {@link TimedRule}s. Rules with the same activation activity and the
 * same activation data condition form an {@link ActivationGroup}: every event that activates one of
 * them activates all of them. Conditions are compared by meaning, within the declared attribute
 * domains (see {@link DataClasses}): {@code A.x > 5} and {@code A.x >= 6} on an integer attribute
 * are the same condition, and a condition that every value satisfies is no condition. Target
 * conditions do not affect the grouping. Unary constraints stay {@link UnaryRule}s.
 *
 * @param dataClasses the data classes of every activity that occurs in a rule
 * @param unconstrainedActivities declared activities that no constraint mentions, in declaration
 *     order: they may occur anywhere in a trace, and no rule tells them apart
 * @param warnings conditions that always or never hold, so the constraint is vacuous or cannot be met
 */
public record RuleSet(List<ActivationGroup> groups, List<UnaryRule> unaryRules,
    Map<String, DataClasses> dataClasses, List<String> unconstrainedActivities, List<String> warnings) {

  public RuleSet {
    groups = List.copyOf(groups);
    unaryRules = List.copyOf(unaryRules);
    dataClasses = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(dataClasses));
    unconstrainedActivities = List.copyOf(unconstrainedActivities);
    warnings = List.copyOf(warnings);
  }

  /**
   * Extracts the rules of a model.
   *
   * @throws UnsupportedFeatureException for templates not handled yet
   */
  public static RuleSet of(DeclareModel model) {
    List<TimedRule> rules = new ArrayList<>();
    List<UnaryRule> unary = new ArrayList<>();
    for (DeclareConstraint c : model.constraints()) {
      addRules(c, rules, unary);
    }

    // The data classes of every activity, from all conditions on its events.
    Map<String, List<Condition>> conditions = new LinkedHashMap<>();
    for (UnaryRule u : unary) {
      collect(conditions, u.activity(), u.condition());
    }
    for (TimedRule r : rules) {
      collect(conditions, r.activation(), r.activationCondition());
      collect(conditions, r.target(), r.targetCondition());
    }
    Map<String, DataClasses> classes = new LinkedHashMap<>();
    conditions.forEach((activity, list) -> classes.put(activity,
        DataClasses.of(activity, list, model.bindings().getOrDefault(activity, List.of()), model.attributes())));

    // Group by activation activity and the classes of events that activate the rule, in first-appearance order.
    record Key(String activity, BitSet activatingClasses) {}
    Map<Key, List<TimedRule>> byKey = new LinkedHashMap<>();
    Map<Key, DataCondition> conditionOf = new HashMap<>();
    Set<String> warnings = new LinkedHashSet<>();
    for (TimedRule rule : rules) {
      DataClasses dc = classes.get(rule.activation());
      BitSet activating = dc.where(rule.activationCondition());
      Key key = new Key(rule.activation(), activating);
      byKey.computeIfAbsent(key, k -> new ArrayList<>()).add(rule);
      if (activating.cardinality() < dc.size()) {
        conditionOf.putIfAbsent(key, rule.activationCondition());
      }
      checkConditions(rule, dc, classes.get(rule.target()), warnings);
    }
    for (UnaryRule u : unary) {
      if (u.condition() != null && classes.get(u.activity()).where(u.condition()).isEmpty()) {
        warnings.add(where(u.source()) + "no " + u.activity() + " event can satisfy '" + u.condition().text()
            + "' within the declared domains: " + u.source().label()
            + (u.demandsEvent() ? " can never be satisfied" : " always holds"));
      }
    }

    List<ActivationGroup> groups = new ArrayList<>();
    byKey.forEach((key, list) -> groups.add(new ActivationGroup(key.activity(), conditionOf.get(key), list)));
    List<String> constrained = model.constrainedActivities();
    List<String> unconstrained = model.activitiesInOrder().stream().filter(a -> !constrained.contains(a)).toList();
    return new RuleSet(groups, unary, classes, unconstrained, new ArrayList<>(warnings));
  }

  private static void collect(Map<String, List<Condition>> conditions, String activity, DataCondition condition) {
    List<Condition> list = conditions.computeIfAbsent(activity, k -> new ArrayList<>());
    if (condition != null) {
      list.add(condition.formula());
    }
  }

  private static void checkConditions(TimedRule rule, DataClasses activationClasses, DataClasses targetClasses,
      Set<String> warnings) {
    DeclareConstraint c = rule.source();
    DataCondition activation = rule.activationCondition();
    if (activation != null) {
      BitSet activating = activationClasses.where(activation);
      if (activating.isEmpty()) {
        warnings.add(where(c) + "no " + rule.activation() + " event can satisfy '" + activation.text()
            + "' within the declared domains: " + c.label() + " is never activated");
      } else if (activating.cardinality() == activationClasses.size()) {
        warnings.add(where(c) + "every " + rule.activation() + " event satisfies '" + activation.text()
            + "' within the declared domains: it is treated as no condition");
      }
    }
    DataCondition target = rule.targetCondition();
    if (target != null && targetClasses.where(target).isEmpty()) {
      warnings.add(where(c) + "no " + rule.target() + " event can satisfy '" + target.text()
          + "' within the declared domains: " + (rule.kind().demandsTarget()
              ? "every activation of " + c.label() + " violates it"
              : c.label() + " can never be violated"));
    }
  }

  private static String where(DeclareConstraint c) {
    return "line " + c.lineNumber() + ": ";
  }

  private static void addRules(DeclareConstraint c, List<TimedRule> rules, List<UnaryRule> unary) {
    DeclareTemplate t = c.template();
    String a = c.arguments().get(0);
    switch (t) {
      case EXISTENCE -> unary.add(new UnaryRule(c, UnaryRule.Kind.EXISTENCE, a, c.activationCondition(), c.activationWindow()));
      case ABSENCE -> unary.add(new UnaryRule(c, UnaryRule.Kind.ABSENCE, a, c.activationCondition(), c.activationWindow()));
      case INIT -> unary.add(new UnaryRule(c, UnaryRule.Kind.INIT, a, c.activationCondition(), c.activationWindow()));

      case RESPONSE -> rules.add(rule(c, RuleKind.RESPONSE));
      case CHAIN_RESPONSE -> rules.add(rule(c, RuleKind.CHAIN_RESPONSE));
      case ALTERNATE_RESPONSE -> rules.add(rule(c, RuleKind.ALTERNATE_RESPONSE));
      case NOT_RESPONSE -> rules.add(rule(c, RuleKind.NOT_RESPONSE));
      case NOT_CHAIN_RESPONSE -> rules.add(rule(c, RuleKind.NOT_CHAIN_RESPONSE));

      case PRECEDENCE -> rules.add(rule(c, RuleKind.PRECEDENCE));
      case CHAIN_PRECEDENCE -> rules.add(rule(c, RuleKind.CHAIN_PRECEDENCE));
      case ALTERNATE_PRECEDENCE -> rules.add(rule(c, RuleKind.ALTERNATE_PRECEDENCE));
      case NOT_PRECEDENCE -> rules.add(rule(c, RuleKind.NOT_PRECEDENCE));
      case NOT_CHAIN_PRECEDENCE -> rules.add(rule(c, RuleKind.NOT_CHAIN_PRECEDENCE));

      // Succession[A, B] = Response[A, B] and Precedence[A, B]; the windows apply to both directions.
      case SUCCESSION -> successionPair(c, RuleKind.RESPONSE, RuleKind.PRECEDENCE, rules);
      case ALTERNATE_SUCCESSION -> successionPair(c, RuleKind.ALTERNATE_RESPONSE, RuleKind.ALTERNATE_PRECEDENCE, rules);
      case CHAIN_SUCCESSION -> successionPair(c, RuleKind.CHAIN_RESPONSE, RuleKind.CHAIN_PRECEDENCE, rules);
      case NOT_SUCCESSION -> successionPair(c, RuleKind.NOT_RESPONSE, RuleKind.NOT_PRECEDENCE, rules);
      case NOT_CHAIN_SUCCESSION -> successionPair(c, RuleKind.NOT_CHAIN_RESPONSE, RuleKind.NOT_CHAIN_PRECEDENCE, rules);

      default -> throw new UnsupportedFeatureException("line " + c.lineNumber() + ": template " + t
          + " is not supported yet: " + c.text());
    }
  }

  private static TimedRule rule(DeclareConstraint c, RuleKind kind) {
    return new TimedRule(c, kind, c.activation(), c.activationCondition(), c.target(), c.targetCondition(),
        c.activationWindow(), c.targetWindow());
  }

  /**
   * The data conditions stay with their activity: the first condition is on A, the second on B. So in
   * the precedence direction B (activation) gets the second condition and A (target) the first.
   */
  private static void successionPair(DeclareConstraint c, RuleKind forward, RuleKind backward, List<TimedRule> rules) {
    String a = c.arguments().get(0);
    String b = c.arguments().get(1);
    rules.add(new TimedRule(c, forward, a, c.activationCondition(), b, c.targetCondition(),
        c.activationWindow(), c.targetWindow()));
    rules.add(new TimedRule(c, backward, b, c.targetCondition(), a, c.activationCondition(),
        c.activationWindow(), c.targetWindow()));
  }

  /** The data classes of an activity that occurs in some rule. */
  public DataClasses dataClasses(String activity) {
    DataClasses result = dataClasses.get(activity);
    if (result == null) {
      throw new IllegalArgumentException(activity + " occurs in no rule");
    }
    return result;
  }

  /** The activation groups of one activity, in order. */
  public List<ActivationGroup> groupsOf(String activity) {
    return groups.stream().filter(g -> g.activity().equals(activity)).toList();
  }

  /** Whether the empty trace satisfies every constraint (binary rules are vacuously satisfied). */
  public boolean satisfiedByEmptyTrace() {
    return unaryRules.stream().allMatch(UnaryRule::satisfiedByEmptyTrace);
  }

  /** The constraints the rules come from, in line order. */
  public List<DeclareConstraint> constraints() {
    Set<DeclareConstraint> result = new LinkedHashSet<>();
    unaryRules.forEach(u -> result.add(u.source()));
    groups.forEach(g -> g.rules().forEach(r -> result.add(r.source())));
    return result.stream().sorted(java.util.Comparator.comparingInt(DeclareConstraint::lineNumber)).toList();
  }

  /** Activities that occur in some rule, in first-appearance order. */
  public List<String> activities() {
    Set<String> result = new LinkedHashSet<>();
    for (UnaryRule u : unaryRules) {
      result.add(u.activity());
    }
    for (ActivationGroup g : groups) {
      result.add(g.activity());
      g.rules().forEach(r -> result.add(Objects.requireNonNull(r.target())));
    }
    return new ArrayList<>(result);
  }
}
