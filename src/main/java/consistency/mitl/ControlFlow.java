package consistency.mitl;

import static consistency.mitl.Formulas.*;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * A finite automaton that the words of a {@link Specification} must follow besides its formulas:
 * the control flow of a process model (see {@code consistency.petrinet.NetAutomaton}).
 *
 * <p>State 0 is the initial state. An edge reads one event of its set and moves to its target;
 * free events can occur in every state and keep it. A word is accepted if some path of edges reads
 * it from state 0 to an accepting state. Back-ends that take an automaton (Z3) use it as it is;
 * {@link #formulas()} gives the same condition as MITL for those that only take formulas.
 *
 * @param stateLabels a name for each state, e.g. the marking
 * @param edges the edges; several may share their endpoints
 * @param freeEvents events allowed in every state
 * @param stateBits proposition names for the binary state code of {@link #formulas()}; none of them
 *     is an event
 */
public record ControlFlow(List<String> stateLabels, boolean[] accepting, List<Edge> edges, List<String> freeEvents,
    List<String> stateBits) {

  /** An event of a gap, for showing a witness: the activity on its fastest resource. */
  public record HiddenEvent(String activity, String resource, long duration) {}

  /**
   * @param label what the edge does, e.g. an activity name, for printing
   * @param hidden for a gap edge, the events it stands for (shown in witnesses); empty otherwise
   */
  public record Edge(int from, int to, List<String> events, String label, List<HiddenEvent> hidden) {
    public Edge {
      events = List.copyOf(events);
      hidden = List.copyOf(hidden);
    }

    public boolean isGap() {
      return !hidden.isEmpty();
    }
  }

  public ControlFlow {
    stateLabels = List.copyOf(stateLabels);
    accepting = accepting.clone();
    edges = List.copyOf(edges);
    freeEvents = List.copyOf(freeEvents);
    stateBits = List.copyOf(stateBits);
    if (stateBits.size() < bitsFor(stateLabels.size())) {
      throw new IllegalArgumentException("need " + bitsFor(stateLabels.size()) + " state bits");
    }
  }

  /** Bits of a binary code for n states (at least one). */
  public static int bitsFor(int states) {
    int bits = 1;
    while ((1 << bits) < states) {
      bits++;
    }
    return bits;
  }

  public int states() {
    return stateLabels.size();
  }

  public boolean accepts(List<String> events) {
    return run(events) != null;
  }

  /**
   * The states of an accepting path for the events, from state 0 (one more than events), or null if
   * the automaton does not accept them.
   */
  public int[] run(List<String> events) {
    int n = events.size();
    // reach.get(i): the states some path reaches after i events
    List<boolean[]> reach = new ArrayList<>();
    boolean[] start = new boolean[states()];
    start[0] = true;
    reach.add(start);
    for (int i = 0; i < n; i++) {
      boolean[] now = reach.get(i);
      boolean[] next = new boolean[states()];
      String e = events.get(i);
      for (int s = 0; s < states(); s++) {
        if (now[s] && freeEvents.contains(e)) {
          next[s] = true;
        }
      }
      for (Edge edge : edges) {
        if (now[edge.from()] && edge.events().contains(e)) {
          next[edge.to()] = true;
        }
      }
      reach.add(next);
    }
    int[] path = new int[n + 1];
    path[n] = -1;
    for (int s = 0; s < states(); s++) {
      if (reach.get(n)[s] && accepting[s]) {
        path[n] = s;
        break;
      }
    }
    if (path[n] < 0) {
      return null;
    }
    for (int i = n - 1; i >= 0; i--) {
      path[i] = predecessor(reach.get(i), events.get(i), path[i + 1]);
    }
    return path;
  }

  /** A state of {@code from} from which the event leads to {@code to}, preferring a free event. */
  private int predecessor(boolean[] from, String event, int to) {
    if (from[to] && freeEvents.contains(event)) {
      return to;
    }
    for (Edge edge : edges) {
      if (edge.to() == to && from[edge.from()] && edge.events().contains(event)) {
        return edge.from();
      }
    }
    throw new IllegalStateException("no predecessor");
  }

  /** The edge that reads the event from one state to another (a gap edge if there is one), or null. */
  public Edge edge(int from, int to, String event) {
    Edge found = null;
    for (Edge edge : edges) {
      if (edge.from() == from && edge.to() == to && edge.events().contains(event) && (found == null || edge.isGap())) {
        found = edge;
      }
    }
    return found;
  }

  /** The length of a shortest accepted word, or -1 if the automaton accepts none. */
  public int shortestAccepted() {
    int[] distance = new int[states()];
    java.util.Arrays.fill(distance, -1);
    distance[0] = 0;
    Deque<Integer> todo = new ArrayDeque<>(List.of(0));
    while (!todo.isEmpty()) {
      int s = todo.poll();
      if (accepting[s]) {
        return distance[s];
      }
      for (Edge edge : edges) {
        if (edge.from() == s && distance[edge.to()] < 0) {
          distance[edge.to()] = distance[s] + 1;
          todo.add(edge.to());
        }
      }
    }
    return -1;
  }

  /** Every event some edge or the free events can read. */
  public Set<String> events() {
    Set<String> result = new HashSet<>(freeEvents);
    edges.forEach(e -> result.addAll(e.events()));
    return result;
  }

  // --- as MITL -------------------------------------------------------------------------------

  /**
   * The automaton as MITL invariants (to hold at every position), over the events and the state
   * bits: at each position the bits hold the binary code of the state after its event. State 0 has
   * code 0, so at the first position the state before is state 0 ({@code Y b} is false there).
   *
   * <ul>
   *   <li>step: some edge leads from the state before ({@code Y} of the bits) to the state now and
   *       reads the event, or the event is free and the bits stay the same;</li>
   *   <li>end: at the last position ({@code !X true}) the state is accepting.</li>
   * </ul>
   */
  public List<NamedFormula> formulas() {
    int bits = bitsFor(states());
    List<Formula> options = new ArrayList<>();
    for (Edge edge : edges) {
      options.add(and(code(edge.from(), bits, true), code(edge.to(), bits, false), events(edge.events())));
    }
    if (!freeEvents.isEmpty()) {
      List<Formula> same = new ArrayList<>();
      for (int j = 0; j < bits; j++) {
        Formula b = prop(stateBits.get(j));
        Formula before = prev(Interval.ALL, b);
        same.add(or(and(b, before), and(not(b), not(before))));
      }
      options.add(and(events(freeEvents), and(same)));
    }
    List<Formula> finals = new ArrayList<>();
    for (int s = 0; s < states(); s++) {
      if (accepting[s]) {
        finals.add(code(s, bits, false));
      }
    }
    return List.of(new NamedFormula("Petri net: each event moves along the net", or(options)),
        new NamedFormula("Petri net: the run ends in a final marking", implies(not(next(Interval.ALL, TRUE)), or(finals))));
  }

  /** The code of a state, now or (with {@code before}) at the previous position. */
  private Formula code(int state, int bits, boolean before) {
    List<Formula> literals = new ArrayList<>();
    for (int j = 0; j < bits; j++) {
      Formula b = prop(stateBits.get(j));
      Formula value = before ? prev(Interval.ALL, b) : b;
      literals.add((state >> j & 1) == 1 ? value : not(value));
    }
    return and(literals);
  }

  private static Formula events(List<String> names) {
    return or(names.stream().map(Formulas::prop).toList());
  }
}
