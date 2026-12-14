package consistency.grouping;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import consistency.data.DataCondition;

/**
 * What the data conditions mean for the activation groups of a {@link RuleSet}.
 *
 * <ul>
 *   <li><b>Shared activation activity.</b> For each activity with a conditional group: which groups a
 *       single event can activate together. Groups with exclusive conditions never fire on the same
 *       event, so their rules never have to be met together.</li>
 *   <li><b>Chains.</b> A rule demands an event (its target; for Existence/Init the event itself) of an
 *       activity that also has activation groups. Whether the demanded event activates a group depends
 *       on its data: always (the demanded condition implies the activation condition), possibly, or
 *       never (they exclude each other).</li>
 *   <li><b>Endless chains.</b> Groups that always demand, in the same direction of time, an event that
 *       always activates the next group, around a cycle. No finite trace contains an event activating
 *       one of them, nor an event activating a group that always demands such an event.</li>
 * </ul>
 *
 * The consistency check does not need this analysis: the MITL encoding gives every event a data
 * class, so the checker already takes all of it into account. It is reported to explain the model.
 */
public record ActivationAnalysis(List<SharedActivation> sharedActivations, List<Chain> chains,
    List<EndlessChain> endlessChains, List<ActivationGroup> blockedGroups) {

  public ActivationAnalysis {
    sharedActivations = List.copyOf(sharedActivations);
    chains = List.copyOf(chains);
    endlessChains = List.copyOf(endlessChains);
    blockedGroups = List.copyOf(blockedGroups);
  }

  public enum Relation {
    /** No event activates both groups. */
    EXCLUSIVE,
    /** Every event that activates the first group also activates the second. */
    FIRST_IMPLIES_SECOND,
    /** Every event that activates the second group also activates the first. */
    SECOND_IMPLIES_FIRST,
    /** An event can activate either group alone or both. */
    OVERLAPPING
  }

  public record GroupPair(ActivationGroup first, ActivationGroup second, Relation relation) {}

  /** An event of the activity can activate exactly these groups, for example with the class's values. */
  public record Combination(List<ActivationGroup> groups, DataClasses.DataClass example) {}

  /** An activity with at least one conditional activation group. */
  public record SharedActivation(String activity, List<ActivationGroup> groups, List<GroupPair> pairs,
      List<Combination> combinations) {}

  public enum Strength {
    /** Every event that meets the demand activates the group. */
    ALWAYS,
    /** Depends on the values of the event that meets the demand. */
    POSSIBLY,
    /** No event that meets the demand activates the group. */
    NEVER
  }

  public enum Direction {
    /** The demanded event comes later (response family). */
    FUTURE,
    /** The demanded event comes earlier (precedence family). */
    PAST,
    /** Existence/Init: anywhere. */
    ANY
  }

  /**
   * A rule (or a unary constraint) demands an event of {@code demandedActivity} satisfying
   * {@code demandedCondition}, and that activity has the activation group {@code group}.
   *
   * @param from the group of the demanding rule, or null for Existence/Init
   * @param rule the demanding rule, or null for Existence/Init
   * @param unary the demanding unary constraint, or null for a rule
   */
  public record Chain(ActivationGroup from, TimedRule rule, UnaryRule unary, String demandedActivity,
      DataCondition demandedCondition, ActivationGroup group, Strength strength, Direction direction) {

    public String sourceLabel() {
      return rule != null ? rule.source().label() : unary.source().label();
    }

    /** The demanded event, e.g. {@code ActivityB [x > 5]}. */
    public String demandedLabel() {
      return demandedActivity + " [" + (demandedCondition == null ? "any" : demandedCondition.display()) + "]";
    }
  }

  /** A cycle of chains that always fire in one direction of time. */
  public record EndlessChain(List<ActivationGroup> groups, Direction direction) {}

  /** Groups that no finite trace can activate: those on endless chains and the blocked ones. */
  public Set<ActivationGroup> deadGroups() {
    Set<ActivationGroup> dead = new LinkedHashSet<>();
    endlessChains.forEach(e -> dead.addAll(e.groups()));
    dead.addAll(blockedGroups);
    return dead;
  }

  /**
   * Existence/Init constraints whose demanded event always activates a dead group: no finite trace
   * satisfies them, so the model is inconsistent.
   */
  public List<Chain> unsatisfiableDemands() {
    Set<ActivationGroup> dead = deadGroups();
    return chains.stream()
        .filter(c -> c.unary() != null && c.strength() == Strength.ALWAYS && dead.contains(c.group()))
        .toList();
  }

  public static ActivationAnalysis of(RuleSet rules) {
    List<SharedActivation> shared = new ArrayList<>();
    for (String activity : rules.dataClasses().keySet()) {
      List<ActivationGroup> groups = rules.groupsOf(activity);
      if (groups.stream().anyMatch(g -> g.condition() != null)) {
        shared.add(sharedActivation(activity, groups, rules.dataClasses(activity)));
      }
    }

    List<Chain> chains = new ArrayList<>();
    for (UnaryRule u : rules.unaryRules()) {
      if (u.demandsEvent()) {
        for (ActivationGroup h : rules.groupsOf(u.activity())) {
          chains.add(new Chain(null, null, u, u.activity(), u.condition(), h,
              strength(rules.dataClasses(u.activity()), u.condition(), h), Direction.ANY));
        }
      }
    }
    for (ActivationGroup g : rules.groups()) {
      for (TimedRule r : g.rules()) {
        if (!r.kind().demandsTarget()) {
          continue;
        }
        for (ActivationGroup h : rules.groupsOf(r.target())) {
          chains.add(new Chain(g, r, null, r.target(), r.targetCondition(), h,
              strength(rules.dataClasses(r.target()), r.targetCondition(), h),
              r.kind().isFuture() ? Direction.FUTURE : Direction.PAST));
        }
      }
    }

    List<EndlessChain> endless = new ArrayList<>();
    Set<ActivationGroup> dead = new LinkedHashSet<>();
    for (Direction d : List.of(Direction.FUTURE, Direction.PAST)) {
      for (List<ActivationGroup> cycle : cycles(rules.groups(), forcedEdges(rules.groups(), chains, d))) {
        endless.add(new EndlessChain(cycle, d));
        dead.addAll(cycle);
      }
    }
    // So is a group that always demands an event no data can provide, and one that always demands an
    // event activating a dead group.
    List<ActivationGroup> blocked = new ArrayList<>();
    for (ActivationGroup g : rules.groups()) {
      boolean impossible = g.rules().stream().anyMatch(r -> r.kind().demandsTarget() && r.activationWindow() == null
          && rules.dataClasses(r.target()).where(r.targetCondition()).isEmpty());
      if (impossible && dead.add(g)) {
        blocked.add(g);
      }
    }
    Map<ActivationGroup, Set<ActivationGroup>> anyDirection = forcedEdges(rules.groups(), chains, null);
    boolean changed = !dead.isEmpty();
    while (changed) {
      changed = false;
      for (ActivationGroup g : rules.groups()) {
        if (!dead.contains(g) && anyDirection.get(g).stream().anyMatch(dead::contains)) {
          dead.add(g);
          blocked.add(g);
          changed = true;
        }
      }
    }
    return new ActivationAnalysis(shared, chains, endless, blocked);
  }

  private static SharedActivation sharedActivation(String activity, List<ActivationGroup> groups, DataClasses classes) {
    List<BitSet> activating = groups.stream().map(g -> classes.where(g.condition())).toList();

    List<GroupPair> pairs = new ArrayList<>();
    for (int i = 0; i < groups.size(); i++) {
      for (int j = i + 1; j < groups.size(); j++) {
        if (groups.get(i).condition() == null || groups.get(j).condition() == null) {
          continue; // the group without condition fires on every event, nothing to compare
        }
        pairs.add(new GroupPair(groups.get(i), groups.get(j), relation(activating.get(i), activating.get(j))));
      }
    }

    Map<List<ActivationGroup>, DataClasses.DataClass> combinations = new LinkedHashMap<>();
    for (DataClasses.DataClass k : classes.classes()) {
      List<ActivationGroup> fired = new ArrayList<>();
      for (int i = 0; i < groups.size(); i++) {
        if (activating.get(i).get(k.index())) {
          fired.add(groups.get(i));
        }
      }
      combinations.putIfAbsent(fired, k);
    }
    List<Combination> list = new ArrayList<>();
    combinations.forEach((fired, k) -> list.add(new Combination(fired, k)));
    return new SharedActivation(activity, groups, pairs, list);
  }

  private static Relation relation(BitSet first, BitSet second) {
    if (!first.intersects(second)) {
      return Relation.EXCLUSIVE;
    }
    if (subset(first, second)) {
      return Relation.FIRST_IMPLIES_SECOND;
    }
    if (subset(second, first)) {
      return Relation.SECOND_IMPLIES_FIRST;
    }
    return Relation.OVERLAPPING;
  }

  private static Strength strength(DataClasses classes, DataCondition demanded, ActivationGroup group) {
    BitSet meeting = classes.where(demanded);
    BitSet activating = classes.where(group.condition());
    if (!meeting.intersects(activating)) {
      return Strength.NEVER;
    }
    return subset(meeting, activating) ? Strength.ALWAYS : Strength.POSSIBLY;
  }

  private static boolean subset(BitSet a, BitSet b) {
    BitSet rest = (BitSet) a.clone();
    rest.andNot(b);
    return rest.isEmpty();
  }

  /**
   * g -> h when a rule of g that applies to every activation of g (no activation window) demands an
   * event that always activates h. With a direction, only rules of that direction count.
   */
  private static Map<ActivationGroup, Set<ActivationGroup>> forcedEdges(List<ActivationGroup> groups,
      List<Chain> chains, Direction direction) {
    Map<ActivationGroup, Set<ActivationGroup>> edges = new LinkedHashMap<>();
    groups.forEach(g -> edges.put(g, new LinkedHashSet<>()));
    for (Chain c : chains) {
      if (c.rule() != null && c.strength() == Strength.ALWAYS && c.rule().activationWindow() == null
          && (direction == null || c.direction() == direction)) {
        edges.get(c.from()).add(c.group());
      }
    }
    return edges;
  }

  /** The strongly connected components that contain a cycle (Tarjan), each in group order. */
  private static List<List<ActivationGroup>> cycles(List<ActivationGroup> groups,
      Map<ActivationGroup, Set<ActivationGroup>> edges) {
    Tarjan t = new Tarjan(edges);
    for (ActivationGroup g : groups) {
      if (!t.index.containsKey(g)) {
        t.visit(g);
      }
    }
    List<List<ActivationGroup>> result = new ArrayList<>();
    for (Set<ActivationGroup> component : t.components) {
      ActivationGroup any = component.iterator().next();
      if (component.size() > 1 || edges.get(any).contains(any)) {
        result.add(groups.stream().filter(component::contains).toList());
      }
    }
    return result;
  }

  private static final class Tarjan {
    final Map<ActivationGroup, Set<ActivationGroup>> edges;
    final Map<ActivationGroup, Integer> index = new LinkedHashMap<>();
    final Map<ActivationGroup, Integer> low = new LinkedHashMap<>();
    final List<ActivationGroup> stack = new ArrayList<>();
    final Set<ActivationGroup> onStack = new LinkedHashSet<>();
    final List<Set<ActivationGroup>> components = new ArrayList<>();

    Tarjan(Map<ActivationGroup, Set<ActivationGroup>> edges) {
      this.edges = edges;
    }

    void visit(ActivationGroup v) {
      index.put(v, index.size());
      low.put(v, index.get(v));
      stack.add(v);
      onStack.add(v);
      for (ActivationGroup w : edges.get(v)) {
        if (!index.containsKey(w)) {
          visit(w);
          low.put(v, Math.min(low.get(v), low.get(w)));
        } else if (onStack.contains(w)) {
          low.put(v, Math.min(low.get(v), index.get(w)));
        }
      }
      if (low.get(v).equals(index.get(v))) {
        Set<ActivationGroup> component = new LinkedHashSet<>();
        ActivationGroup w;
        do {
          w = stack.remove(stack.size() - 1);
          onStack.remove(w);
          component.add(w);
        } while (w != v);
        components.add(component);
      }
    }
  }
}
