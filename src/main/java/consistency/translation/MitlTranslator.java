package consistency.translation;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

import consistency.assignment.ResourceAssignment;
import consistency.assignment.ResourceOption;
import consistency.data.DataCondition;
import consistency.declare.TimeWindow;
import consistency.grouping.ActivationGroup;
import consistency.grouping.DataClasses;
import consistency.grouping.DataClasses.DataClass;
import consistency.grouping.RuleSet;
import consistency.grouping.TimedRule;
import consistency.grouping.UnaryRule;
import consistency.mitl.ControlFlow;
import consistency.mitl.EventProposition;
import consistency.mitl.Formula;
import consistency.mitl.Formulas;
import consistency.mitl.Interval;
import consistency.mitl.NamedFormula;
import consistency.mitl.Specification;
import consistency.petrinet.NetAutomaton;

import static consistency.mitl.Formulas.*;

/**
 * Translates timed DECLARE rules plus resource durations into an MITL {@link Specification}.
 *
 * <h2>Encoding (dense time, sequential execution)</h2>
 *
 * <ul>
 *   <li>One event proposition per (activity, resource, data class): the activity starts on that
 *       resource with attribute values of that class (see {@link DataClasses}; one class when the
 *       activity has no data conditions). Every position of the word is exactly one such start.</li>
 *   <li>Data conditions select events: a rule is activated by the events whose class satisfies its
 *       activation condition, and only events whose class satisfies the target condition count as
 *       targets. Unary conditions select the events Existence/Absence/Init count.</li>
 *   <li>Durations: after {@code e} with duration d &gt; 0 nothing starts within {@code [0,d)}:
 *       {@code e -> !F[0,d) true}. So activities never overlap, and an activation that ends at
 *       {@code τ+d} is followed by its target at {@code τ+d+[l,u]}.</li>
 *   <li>Future rules (activation A with duration d, target window [l,u]):
 *       the window becomes {@code [l+d, u+d]} measured from the start of A, e.g.
 *       {@code Response: A_r -> F[l+d,u+d] T}. Without a window it is {@code [0,inf)}.</li>
 *   <li>Past rules (precedence family): measured from the end of the target T (duration d_T) to the
 *       start of the activation, i.e. {@code O[l+d_T,u+d_T] T_s}, one disjunct per target duration.</li>
 *   <li>Activation windows are absolute (time 0 = first event): the rule only applies when the
 *       activation starts within the window, see {@link Formulas#atAbsoluteTime}.</li>
 *   <li>Activities that no constraint mentions can occur too: between A and B such an activity
 *       satisfies Not Chain Response[A, B], and as the first event it starts the clock for
 *       absolute windows. No rule tells them apart and idle time is allowed, so one event stands
 *       for all of them: the activity and resource with the shortest duration. Those without a
 *       duration in the assignment are left out.</li>
 * </ul>
 *
 * Rules of the same activation group are conjoined into one invariant per activation duration class.
 *
 * <h2>With a Petri net</h2>
 *
 * The net becomes the {@link ControlFlow} of the specification, from its {@link NetAutomaton}: a
 * visible step reads any event of its activity, and a gap step reads one gap event, which has the
 * gap's duration (one gap event per distinct duration). Activities that the model declares but the
 * net does not contain are free events. The stand-in for activities that no constraint mentions
 * only stands for those outside the net: the net decides where its own activities occur.
 */
public final class MitlTranslator {

  public record Options(boolean ignoreActivationWindows) {
    public static final Options DEFAULT = new Options(false);
  }

  /** The activity of gap events. */
  public static final String GAP = "(gap)";

  private final RuleSet rules;
  private final Options options;
  private final NetAutomaton net;
  private final Set<String> usedNames = new LinkedHashSet<>();
  private final Map<Long, EventProposition> gapEvents = new TreeMap<>();
  private EventProposition standIn;
  private final List<EventProposition> alphabet = new ArrayList<>();
  private final Map<String, List<EventProposition>> eventsByActivity = new LinkedHashMap<>();
  private final Map<EventProposition, DataClass> dataClassOf = new HashMap<>();

  private MitlTranslator(RuleSet rules, ResourceAssignment assignment, Options options, NetAutomaton net) {
    this.rules = rules;
    this.options = options;
    this.net = net;
    for (String activity : rules.activities()) {
      List<ResourceOption> resourceOptions = assignment.optionsFor(activity);
      if (resourceOptions.isEmpty()) {
        throw new IllegalArgumentException("No resource/duration for activity " + activity);
      }
      List<DataClass> classes = rules.dataClasses(activity).classes();
      List<EventProposition> events = new ArrayList<>();
      for (ResourceOption option : resourceOptions) {
        for (DataClass k : classes) {
          String base = activity + "_" + option.resource() + (classes.size() > 1 ? "_v" + (k.index() + 1) : "");
          EventProposition e = new EventProposition(uniqueName(sanitize(base), usedNames), activity,
              option.resource(), option.duration(), classes.size() > 1 ? k.exampleText() : "");
          events.add(e);
          alphabet.add(e);
          dataClassOf.put(e, k);
        }
      }
      eventsByActivity.put(activity, events);
    }
    // One event for all activities that no constraint mentions (see the class comment).
    EventProposition other = otherActivity(rules, assignment, net);
    if (other != null) {
      standIn = new EventProposition(uniqueName(other.name(), usedNames), other.activity(), other.resource(),
          other.duration(), "");
      alphabet.add(standIn);
    }
    if (net != null) {
      for (NetAutomaton.Step s : net.steps()) {
        if (s.isGap()) {
          gapEvents.computeIfAbsent(s.gap().duration(), d -> new EventProposition(uniqueName("gap_" + d + "h", usedNames),
              GAP, "-", d, ""));
        }
      }
      alphabet.addAll(gapEvents.values());
    }
  }

  public static Specification translate(RuleSet rules, ResourceAssignment assignment, Options options) {
    return translate(rules, assignment, options, null);
  }

  /**
   * With a Petri net (as an automaton, see {@link NetAutomaton}), whose activities all need a
   * duration in the assignment; null for none.
   */
  public static Specification translate(RuleSet rules, ResourceAssignment assignment, Options options,
      NetAutomaton net) {
    return new MitlTranslator(rules, assignment, options, net).build();
  }

  /**
   * The event that stands for every activity no constraint mentions (and that the net, if there is
   * one, does not contain): of all their resource options, the one with the shortest duration (the
   * first one on a tie), or null if none has a duration.
   */
  private static EventProposition otherActivity(RuleSet rules, ResourceAssignment assignment, NetAutomaton net) {
    String activity = null;
    ResourceOption best = null;
    for (String a : rules.unconstrainedActivities()) {
      if (net != null && net.netActivities().contains(a)) {
        continue;
      }
      for (ResourceOption option : assignment.optionsFor(a)) {
        if (best == null || option.duration() < best.duration()) {
          activity = a;
          best = option;
        }
      }
    }
    return best == null ? null
        : new EventProposition(sanitize(activity + "_" + best.resource()), activity, best.resource(), best.duration(), "");
  }

  private Specification build() {
    List<NamedFormula> initial = new ArrayList<>();
    List<NamedFormula> invariants = new ArrayList<>();

    durationAxioms(invariants);
    for (UnaryRule u : rules.unaryRules()) {
      unary(u, initial, invariants);
    }
    for (ActivationGroup g : rules.groups()) {
      activationGroup(g, invariants);
    }
    // Conditions no value satisfies can leave formulas that always hold.
    initial.removeIf(n -> n.formula().equals(TRUE));
    invariants.removeIf(n -> n.formula().equals(TRUE));
    return new Specification(alphabet, initial, invariants, net == null ? null : controlFlow());
  }

  /** The net's automaton over the events (see the class comment). */
  private ControlFlow controlFlow() {
    List<ControlFlow.Edge> edges = new ArrayList<>();
    for (NetAutomaton.Step s : net.steps()) {
      if (s.isGap()) {
        List<ControlFlow.HiddenEvent> hidden = s.gap().firings().stream()
            .map(f -> new ControlFlow.HiddenEvent(f.activity(), f.resource(), f.duration())).toList();
        edges.add(new ControlFlow.Edge(s.from(), s.to(), List.of(gapEvents.get(s.gap().duration()).name()),
            "gap " + s.gap().duration() + "h (" + String.join(", ", s.gap().firings().stream().map(NetAutomaton.Firing::activity).toList()) + ")",
            hidden));
      } else {
        edges.add(new ControlFlow.Edge(s.from(), s.to(), names(eventsByActivity.get(s.activity())), s.activity(), List.of()));
      }
    }
    List<String> free = new ArrayList<>();
    for (String a : net.freeActivities()) {
      if (eventsByActivity.containsKey(a)) {
        free.addAll(names(eventsByActivity.get(a)));
      }
    }
    if (standIn != null) {
      free.add(standIn.name());
    }
    List<String> bits = new ArrayList<>();
    for (int j = 0; j < ControlFlow.bitsFor(net.states()); j++) {
      bits.add(uniqueName("net_state_" + j, usedNames));
    }
    List<String> labels = new ArrayList<>();
    boolean[] accepting = new boolean[net.states()];
    for (int s = 0; s < net.states(); s++) {
      labels.add(net.stateLabel(s));
      accepting[s] = net.accepting(s);
    }
    return new ControlFlow(labels, accepting, edges, free, bits);
  }

  private static List<String> names(List<EventProposition> events) {
    return events.stream().map(EventProposition::name).toList();
  }

  // --- well-formedness -----------------------------------------------------------------------

  private void durationAxioms(List<NamedFormula> invariants) {
    Map<Long, List<EventProposition>> byDuration = new TreeMap<>();
    for (EventProposition e : alphabet) {
      if (e.duration() > 0) {
        byDuration.computeIfAbsent(e.duration(), k -> new ArrayList<>()).add(e);
      }
    }
    byDuration.forEach((d, events) -> invariants.add(new NamedFormula("duration " + d + "h",
        implies(props(events), not(eventually(Interval.rightOpen(0, d), TRUE))))));
  }

  // --- unary ---------------------------------------------------------------------------------

  private void unary(UnaryRule u, List<NamedFormula> initial, List<NamedFormula> invariants) {
    Formula a = props(events(u.activity(), u.condition()));
    Interval w = options.ignoreActivationWindows() ? null : interval(u.window());
    String label = u.source().label();
    switch (u.kind()) {
      case EXISTENCE -> initial.add(new NamedFormula(label, w == null
          ? or(a, eventually(Interval.ALL, a))
          : or(w.containsZero() ? a : FALSE, eventually(w, a))));
      case ABSENCE -> {
        if (w == null) {
          invariants.add(new NamedFormula(label, not(a)));
        } else {
          initial.add(new NamedFormula(label, and(w.containsZero() ? not(a) : TRUE, not(eventually(w, a)))));
        }
      }
      case INIT -> initial.add(new NamedFormula(label, w == null || w.containsZero() ? a : FALSE));
    }
  }

  // --- binary --------------------------------------------------------------------------------

  /**
   * One invariant per activation duration class: {@code A_d -> (rule1 & rule2 & ...)}. Classes whose
   * conjunction comes out the same (e.g. untimed rules) are merged.
   */
  private void activationGroup(ActivationGroup g, List<NamedFormula> invariants) {
    Map<Formula, List<EventProposition>> eventsByBody = new LinkedHashMap<>();
    Map<Formula, List<Long>> durationsByBody = new LinkedHashMap<>();
    groupByDuration(events(g.activity(), g.condition())).forEach((d, activationEvents) -> {
      List<Formula> parts = new ArrayList<>();
      for (TimedRule rule : g.rules()) {
        parts.add(rule(rule, d));
      }
      Formula body = and(parts);
      eventsByBody.computeIfAbsent(body, k -> new ArrayList<>()).addAll(activationEvents);
      durationsByBody.computeIfAbsent(body, k -> new ArrayList<>()).add(d);
    });

    String sources = g.rules().stream().map(r -> r.source().label()).distinct().collect(Collectors.joining(", "));
    boolean split = eventsByBody.size() > 1;
    eventsByBody.forEach((body, activationEvents) -> {
      String durations = durationsByBody.get(body).stream().map(String::valueOf).collect(Collectors.joining(","));
      String label = "activation " + g.label() + (split ? " (d=" + durations + ")" : "") + " from " + sources;
      invariants.add(new NamedFormula(label, implies(props(activationEvents), body)));
    });
  }

  private Formula rule(TimedRule rule, long activationDuration) {
    Interval window = interval(rule.targetWindow());
    // "Another activation" (alternate templates) also has to satisfy the activation condition.
    Formula activation = props(events(rule.activation(), rule.activationCondition()));
    List<EventProposition> targetEvents = events(rule.target(), rule.targetCondition());
    Formula body;
    if (rule.kind().isFuture()) {
      Interval i = window == null ? Interval.ALL : window.shift(activationDuration);
      Formula target = props(targetEvents);
      body = switch (rule.kind()) {
        case RESPONSE -> eventually(i, target);
        case CHAIN_RESPONSE -> next(i, target);
        case ALTERNATE_RESPONSE -> until(i, not(activation), target);
        case NOT_RESPONSE -> not(eventually(i, target));
        case NOT_CHAIN_RESPONSE -> not(next(i, target));
        default -> throw new IllegalStateException(rule.kind().toString());
      };
    } else {
      // The window is measured from the end of the target, so it depends on the target's duration.
      Map<Interval, Formula> targets = new LinkedHashMap<>();
      if (window == null) {
        targets.put(Interval.ALL, props(targetEvents));
      } else {
        groupByDuration(targetEvents).forEach((d, evs) -> targets.put(window.shift(d), props(evs)));
      }
      List<Formula> parts = new ArrayList<>();
      targets.forEach((i, target) -> parts.add(switch (rule.kind()) {
        case PRECEDENCE -> once(i, target);
        case CHAIN_PRECEDENCE -> prev(i, target);
        case ALTERNATE_PRECEDENCE -> since(i, not(activation), target);
        case NOT_PRECEDENCE -> not(once(i, target));
        case NOT_CHAIN_PRECEDENCE -> not(prev(i, target));
        default -> throw new IllegalStateException(rule.kind().toString());
      }));
      boolean negative = rule.kind() == consistency.grouping.RuleKind.NOT_PRECEDENCE
          || rule.kind() == consistency.grouping.RuleKind.NOT_CHAIN_PRECEDENCE;
      body = negative ? and(parts) : or(parts);
    }

    if (rule.activationWindow() != null && !options.ignoreActivationWindows()) {
      body = implies(atAbsoluteTime(interval(rule.activationWindow())), body);
    }
    return body;
  }

  // --- helpers -------------------------------------------------------------------------------

  /** The events of the activity whose data class satisfies the condition (all of them for null). */
  private List<EventProposition> events(String activity, DataCondition condition) {
    DataClasses classes = rules.dataClasses(activity);
    return eventsByActivity.get(activity).stream().filter(e -> classes.holds(condition, dataClassOf.get(e))).toList();
  }

  private static Formula props(List<EventProposition> events) {
    return or(events.stream().map(e -> prop(e.name())).toList());
  }

  private static Map<Long, List<EventProposition>> groupByDuration(List<EventProposition> events) {
    Map<Long, List<EventProposition>> result = new TreeMap<>();
    for (EventProposition e : events) {
      result.computeIfAbsent(e.duration(), k -> new ArrayList<>()).add(e);
    }
    return result;
  }

  private static Interval interval(TimeWindow w) {
    return w == null ? null : Interval.closed(w.min(), w.max());
  }

  private static String sanitize(String name) {
    return name.replaceAll("[^A-Za-z0-9_]", "_");
  }

  private static String uniqueName(String base, Set<String> used) {
    String name = base;
    for (int i = 2; !used.add(name); i++) {
      name = base + "_" + i;
    }
    return name;
  }
}
