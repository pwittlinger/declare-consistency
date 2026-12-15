package consistency.structure;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import consistency.declare.DeclareConstraint;
import consistency.grouping.ActivationGroup;
import consistency.grouping.RuleSet;
import consistency.grouping.TimedRule;
import consistency.grouping.UnaryRule;
import consistency.petrinet.NetAutomaton;
import consistency.structure.StructuralChecker.Result;
import consistency.structure.StructuralChecker.Status;

/**
 * The structural check of a model, and what it says about the timed model.
 *
 * <p>Dropping a window usually makes a constraint weaker: a Response whose target must start within
 * 5h certainly has a later target. If every constraint of a structural conflict is of this kind,
 * the timed model has no trace either, because the events of a timed trace, in order, would satisfy
 * them. Three kinds of windows work the other way: without them the constraint is stricter.
 * <ul>
 *   <li>Activation windows of binary constraints: the rule then applies to every activation.</li>
 *   <li>Target windows of negative constraints: Not Response then forbids every later target.</li>
 *   <li>The window of Absence: then no occurrence is allowed at all.</li>
 * </ul>
 * If the conflict contains such a constraint, the model is checked again without all of them. A
 * conflict among the rest still carries over; otherwise the temporal check has to decide.
 *
 * <p>The same holds with a Petri net: the net has no time, and a timed run of the net, with each
 * stretch of activities that no constraint mentions as one gap, is a run of the untimed check.
 *
 * @param untimed the check of all constraints, without windows
 * @param stricter the constraints of the untimed conflict that are stricter without their windows
 * @param withoutStricter the check of the model without every constraint that is stricter without
 *     its windows; null unless the untimed conflict contains one
 */
public record StructuralAnalysis(Result untimed, List<DeclareConstraint> stricter, Result withoutStricter) {

  public StructuralAnalysis {
    stricter = List.copyOf(stricter);
  }

  /**
   * @param nonEmpty whether a trace needs at least one event
   * @param ignoreActivationWindows whether the timed check drops activation windows (and unary
   *     windows), so that they cannot make a dropped constraint stricter
   */
  public static StructuralAnalysis of(RuleSet rules, boolean nonEmpty, boolean ignoreActivationWindows,
      int maxNodes) {
    return of(rules, null, nonEmpty, ignoreActivationWindows, maxNodes);
  }

  /** @param net the Petri net a trace must also be a complete run of, or null */
  public static StructuralAnalysis of(RuleSet rules, NetAutomaton net, boolean nonEmpty,
      boolean ignoreActivationWindows, int maxNodes) {
    StructuralChecker checker = new StructuralChecker(rules, net, maxNodes);
    Result untimed = checker.check(nonEmpty);
    if (untimed.status() != Status.INCONSISTENT) {
      return new StructuralAnalysis(untimed, List.of(), null);
    }
    Set<DeclareConstraint> stricterAll = stricterWithoutWindows(rules, ignoreActivationWindows);
    List<DeclareConstraint> stricter = untimed.conflict().stream().filter(stricterAll::contains).toList();
    if (stricter.isEmpty()) {
      return new StructuralAnalysis(untimed, List.of(), null);
    }
    List<DeclareConstraint> rest = checker.constraints().stream().filter(c -> !stricterAll.contains(c)).toList();
    return new StructuralAnalysis(untimed, stricter, checker.check(rest, nonEmpty));
  }

  /** The constraints that are stricter without their windows (see the class comment). */
  public static Set<DeclareConstraint> stricterWithoutWindows(RuleSet rules, boolean ignoreActivationWindows) {
    Set<DeclareConstraint> result = new LinkedHashSet<>();
    for (UnaryRule u : rules.unaryRules()) {
      if (u.kind() == UnaryRule.Kind.ABSENCE && u.window() != null && !ignoreActivationWindows) {
        result.add(u.source());
      }
    }
    for (ActivationGroup g : rules.groups()) {
      for (TimedRule r : g.rules()) {
        if ((r.activationWindow() != null && !ignoreActivationWindows)
            || (!r.kind().demandsTarget() && r.targetWindow() != null)) {
          result.add(r.source());
        }
      }
    }
    return result;
  }

  /** Whether a structural conflict proves that the timed model has no trace. */
  public boolean provesTimedInconsistency() {
    return untimed.status() == Status.INCONSISTENT
        && (stricter.isEmpty() || withoutStricter.status() == Status.INCONSISTENT);
  }

  /** The conflict that proves the timed model inconsistent (see {@link #provesTimedInconsistency()}). */
  public Result timedConflict() {
    if (!provesTimedInconsistency()) {
      throw new IllegalStateException("the structural check proves nothing about the timed model");
    }
    return stricter.isEmpty() ? untimed : withoutStricter;
  }
}
