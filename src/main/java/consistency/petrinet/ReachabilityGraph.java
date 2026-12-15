package consistency.petrinet;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The markings a net can reach from its initial marking, and the firings between them.
 *
 * @param markings the reachable markings; index 0 is the initial marking
 * @param edges one per enabled transition of each marking
 * @param finals the indices of the markings in which a run is complete
 */
public record ReachabilityGraph(PetriNet net, List<int[]> markings, List<Edge> edges, Set<Integer> finals) {

  public static final int DEFAULT_MAX_MARKINGS = 100_000;

  /** Firing {@code transition} (an index into the net's transitions) leads from one marking to another. */
  public record Edge(int from, int transition, int to) {}

  public ReachabilityGraph {
    markings = List.copyOf(markings);
    edges = List.copyOf(edges);
    finals = Set.copyOf(finals);
  }

  /**
   * Explores the net breadth-first.
   *
   * @throws IllegalArgumentException if there are more than {@code maxMarkings} reachable markings
   *     (for example because the net is unbounded)
   */
  public static ReachabilityGraph of(PetriNet net, int maxMarkings) {
    List<int[]> markings = new ArrayList<>();
    Map<Key, Integer> index = new HashMap<>();
    List<Edge> edges = new ArrayList<>();
    markings.add(net.initialMarking().clone());
    index.put(new Key(net.initialMarking()), 0);
    for (int m = 0; m < markings.size(); m++) {
      int[] marking = markings.get(m);
      for (int t = 0; t < net.transitions().size(); t++) {
        if (!enabled(net, marking, t)) {
          continue;
        }
        int[] next = fire(net, marking, t);
        Integer to = index.get(new Key(next));
        if (to == null) {
          if (markings.size() >= maxMarkings) {
            throw new IllegalArgumentException("the Petri net " + net.name() + " has more than " + maxMarkings
                + " reachable markings (is it unbounded?)");
          }
          to = markings.size();
          markings.add(next);
          index.put(new Key(next), to);
        }
        edges.add(new Edge(m, t, to));
      }
    }

    Set<Integer> finals = new LinkedHashSet<>();
    if (net.finalMarkings().isEmpty()) {
      boolean[] hasEdge = new boolean[markings.size()];
      edges.forEach(e -> hasEdge[e.from()] = true);
      for (int m = 0; m < markings.size(); m++) {
        if (!hasEdge[m]) {
          finals.add(m);
        }
      }
    } else {
      for (int[] f : net.finalMarkings()) {
        Integer m = index.get(new Key(f));
        if (m != null) {
          finals.add(m);
        }
      }
    }
    return new ReachabilityGraph(net, markings, edges, finals);
  }

  public String label(int marking) {
    return net.markingLabel(markings.get(marking));
  }

  static boolean enabled(PetriNet net, int[] marking, int t) {
    int[] pre = net.pre()[t];
    for (int p = 0; p < pre.length; p++) {
      if (marking[p] < pre[p]) {
        return false;
      }
    }
    return true;
  }

  static int[] fire(PetriNet net, int[] marking, int t) {
    int[] next = marking.clone();
    for (int p = 0; p < next.length; p++) {
      next[p] += net.post()[t][p] - net.pre()[t][p];
    }
    return next;
  }

  /** A marking as a hash key. */
  private record Key(int[] tokens) {
    @Override
    public boolean equals(Object o) {
      return o instanceof Key k && Arrays.equals(tokens, k.tokens);
    }

    @Override
    public int hashCode() {
      return Arrays.hashCode(tokens);
    }
  }
}
