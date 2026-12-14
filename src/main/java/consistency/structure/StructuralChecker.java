package consistency.structure;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import consistency.data.DataCondition;
import consistency.declare.DeclareConstraint;
import consistency.grouping.ActivationGroup;
import consistency.grouping.DataClasses;
import consistency.grouping.DataClasses.DataClass;
import consistency.grouping.RuleSet;
import consistency.grouping.TimedRule;
import consistency.grouping.UnaryRule;

/**
 * Structural (untimed) consistency: is there a finite trace that satisfies every constraint once all
 * time windows, durations and resources are dropped?
 *
 * <p>A trace is a sequence of {@link Letter}s, one per event: an activity and the data class of the
 * event's values (see {@link DataClasses}). Data conditions are kept, so {@code Absence[A] | A.x > 10}
 * and {@code Existence[A] | A.x < 10} are consistent (an A with x = 0), while
 * {@code Absence[A] | A.x > 5} and {@code Existence[A] | A.x > 10} are not. One more letter stands for
 * the declared activities that no constraint mentions (named after the first of them): no rule
 * tells them apart. Between A and B such an activity satisfies {@code Not Chain Response[A, B]}.
 *
 * <p>Each rule is a two-state automaton ({@link RuleAutomaton}); a state of all rules together is a
 * bit vector. The checker computes the reachable bit vectors breadth-first, as sets represented by
 * {@link Bdd}s, so that many rules with independent states (pending responses, satisfied
 * existences, ...) stay small. A witness is a shortest trace. A search that needs more than
 * {@code maxNodes} BDD nodes gives up (UNKNOWN).
 *
 * <p>If there is no trace, the checker reports a minimal conflict: removing any one of its
 * constraints makes the rest consistent. It first tries every single constraint and every pair
 * (cheap, and small conflicts are the easiest to read). Otherwise it leaves out halves of the
 * constraints, then quarters, and so on, as long as the rest stays inconsistent; the last round
 * tries every remaining constraint on its own.
 */
public final class StructuralChecker {

  public static final int DEFAULT_MAX_NODES = 4_000_000;

  public enum Status { CONSISTENT, INCONSISTENT, UNKNOWN }

  /**
   * @param witness CONSISTENT: a shortest trace that satisfies the constraints (empty if the empty
   *     trace does); empty otherwise
   * @param conflict INCONSISTENT: constraints that no trace satisfies together; empty otherwise
   * @param minimal whether the conflict is minimal (false if a check on the way gave up)
   */
  public record Result(Status status, List<Letter> witness, List<DeclareConstraint> conflict, boolean minimal) {
    public Result {
      witness = List.copyOf(witness);
      conflict = List.copyOf(conflict);
    }
  }

  private final RuleSet rules;
  private final int maxNodes;
  private final List<Letter> letters = new ArrayList<>();
  /** The automata of each constraint (two for succession templates), in line order. */
  private final Map<DeclareConstraint, List<RuleAutomaton>> automata = new LinkedHashMap<>();

  public StructuralChecker(RuleSet rules) {
    this(rules, DEFAULT_MAX_NODES);
  }

  public StructuralChecker(RuleSet rules, int maxNodes) {
    this.rules = rules;
    this.maxNodes = maxNodes;
    for (String activity : rules.activities()) {
      List<DataClass> classes = rules.dataClasses(activity).classes();
      for (DataClass k : classes) {
        letters.add(new Letter(letters.size(), activity, k, classes.size() > 1));
      }
    }
    if (!rules.unconstrainedActivities().isEmpty()) {
      letters.add(new Letter(letters.size(), rules.unconstrainedActivities().get(0), new DataClass(0, Map.of()), false));
    }
    for (DeclareConstraint c : rules.constraints()) {
      automata.put(c, new ArrayList<>());
    }
    for (UnaryRule u : rules.unaryRules()) {
      automata.get(u.source()).add(RuleAutomaton.of(u, select(u.activity(), u.condition())));
    }
    for (ActivationGroup g : rules.groups()) {
      for (TimedRule r : g.rules()) {
        automata.get(r.source()).add(RuleAutomaton.of(r, select(r.activation(), r.activationCondition()),
            select(r.target(), r.targetCondition())));
      }
    }
  }

  /**
   * The letters (activity and data class), in the order of {@link RuleSet#activities()}, then the
   * one for the activities that no constraint mentions, if there are any.
   */
  public List<Letter> letters() {
    return List.copyOf(letters);
  }

  /** All constraints, in line order. */
  public List<DeclareConstraint> constraints() {
    return List.copyOf(automata.keySet());
  }

  /** Checks all constraints. */
  public Result check(boolean nonEmpty) {
    return check(automata.keySet(), nonEmpty);
  }

  /**
   * Checks some of the constraints; if they are inconsistent, also finds a minimal conflict.
   *
   * @param nonEmpty whether the trace needs at least one event
   */
  public Result check(Collection<DeclareConstraint> constraints, boolean nonEmpty) {
    List<DeclareConstraint> ordered = ordered(constraints);
    if (ordered.size() > 2) {
      Result small = smallConflict(ordered, nonEmpty);
      if (small != null) {
        return small;
      }
    }
    Outcome outcome = search(ordered, nonEmpty);
    if (outcome.status() != Status.INCONSISTENT) {
      return new Result(outcome.status(), outcome.witness(), List.of(), false);
    }
    // Leave out halves, then quarters, ... and finally single constraints while the rest stays
    // inconsistent; the last round tries every constraint on its own, so the result is minimal.
    List<DeclareConstraint> core = new ArrayList<>(ordered);
    boolean minimal = true;
    for (int chunk = Math.max(1, core.size() / 2); ; chunk = Math.max(1, chunk / 2)) {
      int i = 0;
      while (i < core.size()) {
        List<DeclareConstraint> without = new ArrayList<>(core.subList(0, i));
        without.addAll(core.subList(Math.min(core.size(), i + chunk), core.size()));
        Status status = search(without, nonEmpty).status();
        if (status == Status.INCONSISTENT) {
          core = without;
        } else {
          minimal &= chunk > 1 || status == Status.CONSISTENT;
          i += chunk;
        }
      }
      if (chunk == 1) {
        break;
      }
    }
    return new Result(Status.INCONSISTENT, List.of(), core, minimal);
  }

  /** A conflict of one constraint or of two, or null if there is none. */
  private Result smallConflict(List<DeclareConstraint> ordered, boolean nonEmpty) {
    boolean singlesDecided = true;
    for (DeclareConstraint c : ordered) {
      Status status = search(List.of(c), nonEmpty).status();
      if (status == Status.INCONSISTENT) {
        return new Result(Status.INCONSISTENT, List.of(), List.of(c), true);
      }
      singlesDecided &= status == Status.CONSISTENT;
    }
    for (int i = 0; i < ordered.size(); i++) {
      for (int j = i + 1; j < ordered.size(); j++) {
        List<DeclareConstraint> pair = List.of(ordered.get(i), ordered.get(j));
        if (search(pair, nonEmpty).status() == Status.INCONSISTENT) {
          return new Result(Status.INCONSISTENT, List.of(), pair, singlesDecided);
        }
      }
    }
    return null;
  }

  /** Whether the trace satisfies every given constraint. */
  public boolean accepts(List<Letter> word, Collection<DeclareConstraint> constraints) {
    for (DeclareConstraint c : ordered(constraints)) {
      for (RuleAutomaton a : automata.get(c)) {
        int s = 0;
        for (Letter l : word) {
          s = a.delta[s][l.index()];
          if (s == RuleAutomaton.DEAD) {
            return false;
          }
        }
        if (!a.accepting[s]) {
          return false;
        }
      }
    }
    return true;
  }

  private List<DeclareConstraint> ordered(Collection<DeclareConstraint> constraints) {
    for (DeclareConstraint c : constraints) {
      if (!automata.containsKey(c)) {
        throw new IllegalArgumentException("not a constraint of the model: " + c);
      }
    }
    return automata.keySet().stream().filter(constraints::contains).toList();
  }

  /** The letters of the activity whose data class satisfies the condition (all of them for null). */
  private boolean[] select(String activity, DataCondition condition) {
    DataClasses classes = rules.dataClasses(activity);
    boolean[] result = new boolean[letters.size()];
    for (Letter l : letters) {
      result[l.index()] = l.activity().equals(activity) && classes.holds(condition, l.dataClass());
    }
    return result;
  }

  // --- search --------------------------------------------------------------------------------

  private record Outcome(Status status, List<Letter> witness) {}

  private Outcome search(List<DeclareConstraint> constraints, boolean nonEmpty) {
    List<RuleAutomaton> all = new ArrayList<>();
    constraints.forEach(c -> all.addAll(automata.get(c)));

    // A letter that some automaton rejects in both states can never occur.
    List<Integer> usable = new ArrayList<>();
    for (Letter l : letters) {
      if (all.stream().noneMatch(a -> a.delta[0][l.index()] == RuleAutomaton.DEAD
          && a.delta[1][l.index()] == RuleAutomaton.DEAD)) {
        usable.add(l.index());
      }
    }
    // Automata that accept every word over the usable letters do not matter.
    List<RuleAutomaton> autos = all.stream().filter(a -> !acceptsEverything(a, usable))
        .sorted(java.util.Comparator.comparingInt(a -> a.firstLetter)).toList();
    // Letters that act the same on every automaton are interchangeable; keep the first.
    Map<List<Integer>, Integer> bySignature = new LinkedHashMap<>();
    for (int l : usable) {
      List<Integer> signature = new ArrayList<>();
      for (RuleAutomaton a : autos) {
        signature.add(a.delta[0][l]);
        signature.add(a.delta[1][l]);
      }
      bySignature.putIfAbsent(signature, l);
    }
    int[] alphabet = bySignature.values().stream().mapToInt(Integer::intValue).toArray();

    // Variable i of the BDDs is the state of automaton i. What each letter does to each variable:
    int n = autos.size();
    int[][] to0 = new int[alphabet.length][n];
    int[][] to1 = new int[alphabet.length][n];
    int[][] nextChanged = new int[alphabet.length][n + 1];
    for (int k = 0; k < alphabet.length; k++) {
      nextChanged[k][n] = n;
      for (int i = n - 1; i >= 0; i--) {
        to0[k][i] = autos.get(i).delta[0][alphabet[k]];
        to1[k][i] = autos.get(i).delta[1][alphabet[k]];
        nextChanged[k][i] = to0[k][i] != 0 || to1[k][i] != 1 ? i : nextChanged[k][i + 1];
      }
    }

    Bdd bdd = new Bdd(n, maxNodes);
    try {
      int start = Bdd.TRUE;
      int accepting = Bdd.TRUE;
      for (int i = n - 1; i >= 0; i--) {
        start = bdd.mk(i, start, Bdd.FALSE);
        boolean[] acc = autos.get(i).accepting;
        if (!acc[0] || !acc[1]) {
          accepting = bdd.mk(i, acc[0] ? accepting : Bdd.FALSE, acc[1] ? accepting : Bdd.FALSE);
        }
      }
      if (!nonEmpty && bdd.and(start, accepting) != Bdd.FALSE) {
        return new Outcome(Status.CONSISTENT, List.of());
      }
      // layers.get(d): the states first reached after d letters
      List<Integer> layers = new ArrayList<>(List.of(start));
      int reached = start;
      int frontier = start;
      while (frontier != Bdd.FALSE) {
        int next = Bdd.FALSE;
        for (int k = 0; k < alphabet.length; k++) {
          next = bdd.or(next, bdd.map(frontier, to0[k], to1[k], nextChanged[k], k));
        }
        int hit = bdd.and(next, accepting);
        if (hit != Bdd.FALSE) {
          return new Outcome(Status.CONSISTENT, witness(bdd, layers, hit, autos, alphabet));
        }
        frontier = bdd.and(next, bdd.not(reached));
        reached = bdd.or(reached, frontier);
        layers.add(frontier);
        if (bdd.nodes() > maxNodes / 2) {
          // Keep only the nodes still in use.
          int[] roots = new int[layers.size() + 3];
          for (int d = 0; d < layers.size(); d++) {
            roots[d] = layers.get(d);
          }
          roots[layers.size()] = accepting;
          roots[layers.size() + 1] = reached;
          roots[layers.size() + 2] = frontier;
          bdd = bdd.compact(roots);
          for (int d = 0; d < layers.size(); d++) {
            layers.set(d, roots[d]);
          }
          accepting = roots[layers.size()];
          reached = roots[layers.size() + 1];
          frontier = roots[layers.size() + 2];
        }
      }
      return new Outcome(Status.INCONSISTENT, List.of());
    } catch (Bdd.TooLarge e) {
      return new Outcome(Status.UNKNOWN, List.of());
    }
  }

  /**
   * A shortest trace to one of the states in {@code hit}, which the letters lead to from the last
   * layer: walks back through the layers, each time to a state the previous layer contains.
   */
  private List<Letter> witness(Bdd bdd, List<Integer> layers, int hit, List<RuleAutomaton> autos, int[] alphabet) {
    int[] target = bdd.anySat(hit);
    List<Letter> word = new ArrayList<>();
    for (int depth = layers.size() - 1; depth >= 0; depth--) {
      int k = 0;
      int from = Bdd.FALSE;
      for (; k < alphabet.length; k++) {
        from = bdd.and(layers.get(depth), preimage(bdd, target, autos, alphabet[k]));
        if (from != Bdd.FALSE) {
          break;
        }
      }
      if (from == Bdd.FALSE) {
        throw new IllegalStateException("no predecessor in layer " + depth);
      }
      word.add(letters.get(alphabet[k]));
      target = bdd.anySat(from);
    }
    Collections.reverse(word);
    return word;
  }

  /** The states from which the letter leads to the given state, as a conjunction of literals. */
  private static int preimage(Bdd bdd, int[] state, List<RuleAutomaton> autos, int letter) {
    int cube = Bdd.TRUE;
    for (int i = autos.size() - 1; i >= 0; i--) {
      boolean from0 = autos.get(i).delta[0][letter] == state[i];
      boolean from1 = autos.get(i).delta[1][letter] == state[i];
      if (!from0 && !from1) {
        return Bdd.FALSE;
      }
      if (!from0 || !from1) {
        cube = bdd.mk(i, from0 ? cube : Bdd.FALSE, from1 ? cube : Bdd.FALSE);
      }
    }
    return cube;
  }

  /** Whether every state the automaton can reach is accepting and no usable letter rejects. */
  private static boolean acceptsEverything(RuleAutomaton a, List<Integer> usable) {
    boolean[] reached = {true, false};
    for (int round = 0; round < 2; round++) {
      for (int s = 0; s < 2; s++) {
        if (!reached[s]) {
          continue;
        }
        if (!a.accepting[s]) {
          return false;
        }
        for (int l : usable) {
          int t = a.delta[s][l];
          if (t == RuleAutomaton.DEAD) {
            return false;
          }
          reached[t] = true;
        }
      }
    }
    return true;
  }

  @Override
  public String toString() {
    return "StructuralChecker(" + letters.size() + " letters, " + automata.size() + " constraints)";
  }
}
