package consistency.petrinet;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.PriorityQueue;
import java.util.Set;

import consistency.assignment.ResourceAssignment;
import consistency.assignment.ResourceOption;

/**
 * A Petri net as a finite automaton over what the DECLARE constraints can tell apart.
 *
 * <p>The states are reachable markings. A <em>visible</em> step fires a transition whose activity
 * some constraint mentions. Activities that no constraint mentions are told apart by nothing but
 * their durations, and only by whether at least one of them occurs between two events (for
 * {@code Chain Response} and the like). So a stretch of the net that fires only such transitions
 * is one <em>gap</em> step: from a marking to every marking such a stretch can reach, taking the
 * shortest duration of all these stretches (idle time makes up any longer one). Silent transitions
 * take no time and leave no event; they are folded into the steps around them.
 *
 * <p>Two gaps in a row do no more than one gap, so without free activities (see below) a gap only
 * starts at the initial marking or after a visible step, and only leads to markings where a visible
 * step or the end of the run follows. Activities that the model declares but the net does not
 * contain are free: the net does not restrict them, so they may occur in every state; then a gap
 * may end in every marking, and another gap may follow it.
 *
 * <p>Only states on some complete run are kept; state 0 is the initial marking.
 */
public final class NetAutomaton {

  /** One firing of a transition no constraint mentions, on its fastest resource. */
  public record Firing(String activity, String resource, long duration) {
    @Override
    public String toString() {
      return activity;
    }
  }

  /** A stretch of firings no constraint mentions; {@code duration} is their total. */
  public record Gap(long duration, List<Firing> firings) {
    public Gap {
      firings = List.copyOf(firings);
    }
  }

  /**
   * @param activity the activity of a visible step; null for a gap
   * @param gap the stretch of a gap step; null for a visible step
   */
  public record Step(int from, int to, String activity, Gap gap) {
    public boolean isGap() {
      return gap != null;
    }
  }

  private final String netName;
  private final int reachableMarkings;
  private final List<String> stateLabels;
  private final boolean[] accepting;
  private final List<Step> steps;
  private final boolean completeRun;
  private final List<String> netActivities;
  private final List<String> hiddenActivities;
  private final List<String> freeActivities;

  private NetAutomaton(String netName, int reachableMarkings, List<String> stateLabels, boolean[] accepting,
      List<Step> steps, boolean completeRun, List<String> netActivities, List<String> hiddenActivities,
      List<String> freeActivities) {
    this.netName = netName;
    this.reachableMarkings = reachableMarkings;
    this.stateLabels = List.copyOf(stateLabels);
    this.accepting = accepting;
    this.steps = List.copyOf(steps);
    this.completeRun = completeRun;
    this.netActivities = List.copyOf(netActivities);
    this.hiddenActivities = List.copyOf(hiddenActivities);
    this.freeActivities = List.copyOf(freeActivities);
  }

  /**
   * @param mentioned the activities some constraint mentions
   * @param declared all activities of the DECLARE model
   * @param assignment durations of the activities, or null to take every duration as 0 (for the
   *     untimed check)
   */
  public static NetAutomaton of(ReachabilityGraph graph, Collection<String> mentioned, Collection<String> declared,
      ResourceAssignment assignment) {
    PetriNet net = graph.net();
    int n = graph.markings().size();
    List<String> netActivities = net.activities();
    List<String> free = declared.stream().filter(a -> !netActivities.contains(a)).toList();
    List<String> hidden = netActivities.stream().filter(a -> !mentioned.contains(a)).toList();

    List<List<ReachabilityGraph.Edge>> out = new ArrayList<>();
    for (int m = 0; m < n; m++) {
      out.add(new ArrayList<>());
    }
    graph.edges().forEach(e -> out.get(e.from()).add(e));

    // Silent closure: the markings each marking reaches by silent transitions alone.
    List<int[]> closure = new ArrayList<>();
    for (int m = 0; m < n; m++) {
      boolean[] seen = new boolean[n];
      Deque<Integer> todo = new ArrayDeque<>(List.of(m));
      seen[m] = true;
      while (!todo.isEmpty()) {
        for (ReachabilityGraph.Edge e : out.get(todo.pop())) {
          if (net.transitions().get(e.transition()).silent() && !seen[e.to()]) {
            seen[e.to()] = true;
            todo.push(e.to());
          }
        }
      }
      closure.add(indices(seen));
    }

    boolean[] accepting = new boolean[n];
    List<Step> steps = new ArrayList<>();
    Set<List<Object>> seenSteps = new LinkedHashSet<>();
    for (int m = 0; m < n; m++) {
      for (int c : closure.get(m)) {
        accepting[m] |= graph.finals().contains(c);
        for (ReachabilityGraph.Edge e : out.get(c)) {
          String activity = net.transitions().get(e.transition()).activity();
          if (activity != null && mentioned.contains(activity) && seenSteps.add(List.of(m, e.to(), activity))) {
            steps.add(new Step(m, e.to(), activity, null));
          }
        }
      }
    }
    boolean[] useful = accepting.clone();
    steps.forEach(s -> useful[s.from()] = true);
    // A gap starts at the initial marking or after a visible step (after another gap only if a free
    // event can come in between).
    boolean[] source = new boolean[n];
    Deque<Integer> sources = new ArrayDeque<>();
    source[0] = true;
    sources.add(0);
    for (Step s : steps) {
      if (!source[s.to()]) {
        source[s.to()] = true;
        sources.add(s.to());
      }
    }
    while (!sources.isEmpty()) {
      for (Step gap : gaps(graph, out, sources.poll(), mentioned, assignment)) {
        if (!free.isEmpty() || useful[gap.to()]) {
          steps.add(gap);
          if (!free.isEmpty() && !source[gap.to()]) {
            source[gap.to()] = true;
            sources.add(gap.to());
          }
        }
      }
    }
    return trimmed(graph, accepting, steps, netActivities, hidden, free);
  }

  /** The gap steps from marking m: the shortest stretch to each marking reachable through at least one hidden firing. */
  private static List<Step> gaps(ReachabilityGraph graph, List<List<ReachabilityGraph.Edge>> out, int m,
      Collection<String> mentioned, ResourceAssignment assignment) {
    PetriNet net = graph.net();
    int n = graph.markings().size();
    // Node 2*k + h: marking k, h = 1 once a hidden transition has fired. Cost: (duration, firings).
    long[][] cost = new long[2 * n][];
    int[] previous = new int[2 * n];
    ReachabilityGraph.Edge[] via = new ReachabilityGraph.Edge[2 * n];
    boolean[] done = new boolean[2 * n];
    PriorityQueue<long[]> queue = new PriorityQueue<>((a, b) -> a[0] != b[0] ? Long.compare(a[0], b[0])
        : a[1] != b[1] ? Long.compare(a[1], b[1]) : Long.compare(a[2], b[2]));
    cost[2 * m] = new long[] {0, 0};
    queue.add(new long[] {0, 0, 2 * m});
    while (!queue.isEmpty()) {
      long[] top = queue.poll();
      int node = (int) top[2];
      if (done[node]) {
        continue;
      }
      done[node] = true;
      for (ReachabilityGraph.Edge e : out.get(node / 2)) {
        String activity = net.transitions().get(e.transition()).activity();
        if (activity != null && mentioned.contains(activity)) {
          continue;
        }
        boolean silent = activity == null;
        int target = 2 * e.to() + (silent ? node % 2 : 1);
        long[] c = {cost[node][0] + (silent ? 0 : fastest(activity, assignment).duration()), cost[node][1] + (silent ? 0 : 1)};
        if (cost[target] == null || c[0] < cost[target][0] || (c[0] == cost[target][0] && c[1] < cost[target][1])) {
          cost[target] = c;
          previous[target] = node;
          via[target] = e;
          queue.add(new long[] {c[0], c[1], target});
        }
      }
    }
    List<Step> result = new ArrayList<>();
    for (int k = 0; k < n; k++) {
      int node = 2 * k + 1;
      if (cost[node] == null) {
        continue;
      }
      List<Firing> firings = new ArrayList<>();
      for (int x = node; x != 2 * m; x = previous[x]) {
        String activity = net.transitions().get(via[x].transition()).activity();
        if (activity != null) {
          firings.add(0, fastest(activity, assignment));
        }
      }
      result.add(new Step(m, k, null, new Gap(cost[node][0], firings)));
    }
    return result;
  }

  /** The option with the shortest duration (the first one on a tie); duration 0 without an assignment. */
  private static Firing fastest(String activity, ResourceAssignment assignment) {
    ResourceOption best = null;
    if (assignment != null) {
      for (ResourceOption o : assignment.optionsFor(activity)) {
        if (best == null || o.duration() < best.duration()) {
          best = o;
        }
      }
    }
    return best == null ? new Firing(activity, null, 0) : new Firing(activity, best.resource(), best.duration());
  }

  /** Keeps the states on some complete run (and the initial one), renumbered with the initial state as 0. */
  private static NetAutomaton trimmed(ReachabilityGraph graph, boolean[] accepting, List<Step> steps,
      List<String> netActivities, List<String> hidden, List<String> free) {
    int n = accepting.length;
    boolean[] forward = new boolean[n];
    forward[0] = true;
    boolean[] backward = accepting.clone();
    for (boolean changed = true; changed; ) {
      changed = false;
      for (Step s : steps) {
        if (forward[s.from()] && !forward[s.to()]) {
          forward[s.to()] = changed = true;
        }
        if (backward[s.to()] && !backward[s.from()]) {
          backward[s.from()] = changed = true;
        }
      }
    }
    int[] renumber = new int[n];
    Arrays.fill(renumber, -1);
    List<String> labels = new ArrayList<>();
    List<Boolean> acc = new ArrayList<>();
    renumber[0] = 0;
    labels.add(graph.label(0));
    acc.add(accepting[0]);
    for (int m = 1; m < n; m++) {
      if (forward[m] && backward[m]) {
        renumber[m] = labels.size();
        labels.add(graph.label(m));
        acc.add(accepting[m]);
      }
    }
    boolean completeRun = backward[0];
    List<Step> kept = new ArrayList<>();
    if (completeRun) {
      for (Step s : steps) {
        if (renumber[s.from()] >= 0 && renumber[s.to()] >= 0 && forward[s.from()]) {
          kept.add(new Step(renumber[s.from()], renumber[s.to()], s.activity(), s.gap()));
        }
      }
    }
    boolean[] accArray = new boolean[labels.size()];
    for (int i = 0; i < accArray.length; i++) {
      accArray[i] = acc.get(i);
    }
    return new NetAutomaton(graph.net().name(), graph.markings().size(), labels, accArray, kept, completeRun,
        netActivities, hidden, free);
  }

  private static int[] indices(boolean[] set) {
    int[] result = new int[set.length];
    int k = 0;
    for (int i = 0; i < set.length; i++) {
      if (set[i]) {
        result[k++] = i;
      }
    }
    return Arrays.copyOf(result, k);
  }

  public String netName() {
    return netName;
  }

  /** Reachable markings of the net, before keeping only those on complete runs. */
  public int reachableMarkings() {
    return reachableMarkings;
  }

  public int states() {
    return stateLabels.size();
  }

  /** The marking of a state, e.g. {@code [p1, p2]}. */
  public String stateLabel(int state) {
    return stateLabels.get(state);
  }

  public boolean accepting(int state) {
    return accepting[state];
  }

  public List<Step> steps() {
    return steps;
  }

  /** Whether some run of the net reaches a final marking. */
  public boolean hasCompleteRun() {
    return completeRun;
  }

  /** The activities of the net's visible transitions. */
  public List<String> netActivities() {
    return netActivities;
  }

  /** The activities of the net that no constraint mentions: they only occur within gaps. */
  public List<String> hiddenActivities() {
    return hiddenActivities;
  }

  /** The activities of the DECLARE model that the net does not contain: they may occur anywhere. */
  public List<String> freeActivities() {
    return freeActivities;
  }

  /** The gap step between two states, or null. */
  public Gap gap(int from, int to) {
    for (Step s : steps) {
      if (s.isGap() && s.from() == from && s.to() == to) {
        return s.gap();
      }
    }
    return null;
  }
}
