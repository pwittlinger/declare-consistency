package consistency.structure;

import java.util.ArrayList;
import java.util.Arrays;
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
import consistency.petrinet.NetAutomaton;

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
 *
 * <p>With a Petri net ({@link NetAutomaton}), a trace must also be a complete run of the net. The
 * search then keeps one set of rule states per state of the net. A visible step of the net reads
 * the letters of its activity, a gap step reads the gap letter (a stretch of activities that no
 * constraint mentions), and the letters of activities outside the net can occur in every state.
 * The stand-in letter then only stands for activities outside the net. A conflict is one with the
 * net: it can be empty if the net alone has no complete run.
 */
public final class StructuralChecker {

  public static final int DEFAULT_MAX_NODES = 4_000_000;

  public enum Status { CONSISTENT, INCONSISTENT, UNKNOWN }

  /** The activity of the gap letter. */
  public static final String GAP = "(gap)";

  /**
   * @param witness CONSISTENT: a shortest trace that satisfies the constraints (empty if the empty
   *     trace does); empty otherwise
   * @param trace the witness for showing: the labels of its letters, with each gap letter replaced
   *     by the activities of the net it stands for
   * @param conflict INCONSISTENT: constraints that no trace satisfies together (with the net, if
   *     there is one); empty otherwise
   * @param minimal whether the conflict is minimal (false if a check on the way gave up)
   */
  public record Result(Status status, List<Letter> witness, List<String> trace, List<DeclareConstraint> conflict,
      boolean minimal) {
    public Result {
      witness = List.copyOf(witness);
      trace = List.copyOf(trace);
      conflict = List.copyOf(conflict);
    }
  }

  private final RuleSet rules;
  private final NetAutomaton net;
  private final int maxNodes;
  private final List<Letter> letters = new ArrayList<>();
  /** The automata of each constraint (two for succession templates), in line order. */
  private final Map<DeclareConstraint, List<RuleAutomaton>> automata = new LinkedHashMap<>();
  /** The control automaton (the net, or one state that reads every letter): its states ... */
  private final boolean[] controlAccepting;
  /** ... and for each state and letter, the states it leads to. */
  private final int[][][] control;
  /** Letters with the same class move alike in the control automaton. */
  private final String[] controlClass;

  public StructuralChecker(RuleSet rules) {
    this(rules, DEFAULT_MAX_NODES);
  }

  public StructuralChecker(RuleSet rules, int maxNodes) {
    this(rules, null, maxNodes);
  }

  /** @param net the Petri net a trace must also be a complete run of, or null */
  public StructuralChecker(RuleSet rules, NetAutomaton net, int maxNodes) {
    this.rules = rules;
    this.net = net;
    this.maxNodes = maxNodes;
    for (String activity : rules.activities()) {
      List<DataClass> classes = rules.dataClasses(activity).classes();
      for (DataClass k : classes) {
        letters.add(new Letter(letters.size(), activity, k, classes.size() > 1));
      }
    }
    List<String> others = rules.unconstrainedActivities().stream()
        .filter(a -> net == null || !net.netActivities().contains(a)).toList();
    Letter standIn = null;
    if (!others.isEmpty()) {
      standIn = new Letter(letters.size(), others.get(0), new DataClass(0, Map.of()), false);
      letters.add(standIn);
    }
    Letter gap = null;
    if (net != null && net.steps().stream().anyMatch(NetAutomaton.Step::isGap)) {
      gap = new Letter(letters.size(), GAP, new DataClass(0, Map.of()), false);
      letters.add(gap);
    }

    int states = net == null ? 1 : net.states();
    controlAccepting = new boolean[states];
    List<List<List<Integer>>> targets = new ArrayList<>();
    for (int s = 0; s < states; s++) {
      controlAccepting[s] = net == null || net.accepting(s);
      List<List<Integer>> perLetter = new ArrayList<>();
      for (int l = 0; l < letters.size(); l++) {
        perLetter.add(new ArrayList<>());
      }
      targets.add(perLetter);
    }
    controlClass = new String[letters.size()];
    for (Letter l : letters) {
      boolean free = net == null || l == standIn || net.freeActivities().contains(l.activity());
      controlClass[l.index()] = free ? "" : l == gap ? GAP : l.activity();
      if (free) {
        for (int s = 0; s < states; s++) {
          targets.get(s).get(l.index()).add(s);
        }
      }
    }
    if (net != null) {
      for (NetAutomaton.Step step : net.steps()) {
        for (Letter l : letters) {
          if (step.isGap() ? l == gap : l.activity().equals(step.activity())) {
            List<Integer> to = targets.get(step.from()).get(l.index());
            if (!to.contains(step.to())) {
              to.add(step.to());
            }
          }
        }
      }
    }
    control = new int[states][letters.size()][];
    for (int s = 0; s < states; s++) {
      for (int l = 0; l < letters.size(); l++) {
        control[s][l] = targets.get(s).get(l).stream().mapToInt(Integer::intValue).toArray();
      }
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
   * one for the activities that no constraint mentions, if there are any, then the gap letter if
   * the net has gaps.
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
    if (net != null && search(List.of(), nonEmpty).status() == Status.INCONSISTENT) {
      return new Result(Status.INCONSISTENT, List.of(), List.of(), List.of(), true); // the net alone
    }
    if (ordered.size() > 2) {
      Result small = smallConflict(ordered, nonEmpty);
      if (small != null) {
        return small;
      }
    }
    Outcome outcome = search(ordered, nonEmpty);
    if (outcome.status() != Status.INCONSISTENT) {
      return new Result(outcome.status(), outcome.witness(), trace(outcome), List.of(), false);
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
    return new Result(Status.INCONSISTENT, List.of(), List.of(), core, minimal);
  }

  /** A conflict of one constraint or of two, or null if there is none. */
  private Result smallConflict(List<DeclareConstraint> ordered, boolean nonEmpty) {
    boolean singlesDecided = true;
    for (DeclareConstraint c : ordered) {
      Status status = search(List.of(c), nonEmpty).status();
      if (status == Status.INCONSISTENT) {
        return new Result(Status.INCONSISTENT, List.of(), List.of(), List.of(c), true);
      }
      singlesDecided &= status == Status.CONSISTENT;
    }
    for (int i = 0; i < ordered.size(); i++) {
      for (int j = i + 1; j < ordered.size(); j++) {
        List<DeclareConstraint> pair = List.of(ordered.get(i), ordered.get(j));
        if (search(pair, nonEmpty).status() == Status.INCONSISTENT) {
          return new Result(Status.INCONSISTENT, List.of(), List.of(), pair, singlesDecided);
        }
      }
    }
    return null;
  }

  /** Whether the trace satisfies every given constraint (and is a complete run of the net). */
  public boolean accepts(List<Letter> word, Collection<DeclareConstraint> constraints) {
    boolean[] states = new boolean[controlAccepting.length];
    states[0] = true;
    for (Letter l : word) {
      boolean[] next = new boolean[states.length];
      for (int s = 0; s < states.length; s++) {
        if (states[s]) {
          for (int t : control[s][l.index()]) {
            next[t] = true;
          }
        }
      }
      states = next;
    }
    boolean end = false;
    for (int s = 0; s < states.length; s++) {
      end |= states[s] && controlAccepting[s];
    }
    if (!end) {
      return false;
    }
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

  /** @param states with a witness, the control states along it (one more than letters) */
  private record Outcome(Status status, List<Letter> witness, int[] states) {}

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
    // Letters that act the same on every automaton (and in the net) are interchangeable; keep the first.
    Map<List<Object>, Integer> bySignature = new LinkedHashMap<>();
    for (int l : usable) {
      List<Object> signature = new ArrayList<>();
      signature.add(controlClass[l]);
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

    int states = controlAccepting.length;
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
      if (!nonEmpty && controlAccepting[0] && bdd.and(start, accepting) != Bdd.FALSE) {
        return new Outcome(Status.CONSISTENT, List.of(), new int[] {0});
      }
      // layers.get(d)[s]: the rule states first reached in control state s after d letters
      int[] reached = new int[states];
      int[] frontier = new int[states];
      reached[0] = start;
      frontier[0] = start;
      List<int[]> layers = new ArrayList<>();
      layers.add(frontier.clone());
      while (Arrays.stream(frontier).anyMatch(f -> f != Bdd.FALSE)) {
        int[] next = new int[states];
        for (int s = 0; s < states; s++) {
          if (frontier[s] == Bdd.FALSE) {
            continue;
          }
          for (int k = 0; k < alphabet.length; k++) {
            int[] to = control[s][alphabet[k]];
            if (to.length == 0) {
              continue;
            }
            int image = bdd.map(frontier[s], to0[k], to1[k], nextChanged[k], k);
            for (int t : to) {
              next[t] = bdd.or(next[t], image);
            }
          }
        }
        for (int t = 0; t < states; t++) {
          int hit = controlAccepting[t] ? bdd.and(next[t], accepting) : Bdd.FALSE;
          if (hit != Bdd.FALSE) {
            return witness(bdd, layers, hit, t, autos, alphabet);
          }
        }
        for (int t = 0; t < states; t++) {
          frontier[t] = bdd.and(next[t], bdd.not(reached[t]));
          reached[t] = bdd.or(reached[t], frontier[t]);
        }
        layers.add(frontier.clone());
        if (bdd.nodes() > maxNodes / 2) {
          // Keep only the nodes still in use.
          int[] roots = new int[(layers.size() + 2) * states + 1];
          int r = 0;
          for (int[] layer : layers) {
            for (int s = 0; s < states; s++) {
              roots[r++] = layer[s];
            }
          }
          for (int s = 0; s < states; s++) {
            roots[r++] = reached[s];
            roots[r++] = frontier[s];
          }
          roots[r] = accepting;
          bdd = bdd.compact(roots);
          r = 0;
          for (int[] layer : layers) {
            for (int s = 0; s < states; s++) {
              layer[s] = roots[r++];
            }
          }
          for (int s = 0; s < states; s++) {
            reached[s] = roots[r++];
            frontier[s] = roots[r++];
          }
          accepting = roots[r];
        }
      }
      return new Outcome(Status.INCONSISTENT, List.of(), null);
    } catch (Bdd.TooLarge e) {
      return new Outcome(Status.UNKNOWN, List.of(), null);
    }
  }

  /**
   * A shortest trace to one of the rule states in {@code hit} in control state {@code state}, which
   * the letters lead to from the last layer: walks back through the layers, each time to a state the
   * previous layer contains.
   */
  private Outcome witness(Bdd bdd, List<int[]> layers, int hit, int state, List<RuleAutomaton> autos, int[] alphabet) {
    int[] target = bdd.anySat(hit);
    List<Letter> word = new ArrayList<>();
    int[] path = new int[layers.size() + 1];
    path[layers.size()] = state;
    for (int depth = layers.size() - 1; depth >= 0; depth--) {
      int from = Bdd.FALSE;
      int letter = -1;
      int source = -1;
      search:
      for (int s = 0; s < controlAccepting.length; s++) {
        if (layers.get(depth)[s] == Bdd.FALSE) {
          continue;
        }
        for (int k = 0; k < alphabet.length; k++) {
          if (!contains(control[s][alphabet[k]], state)) {
            continue;
          }
          from = bdd.and(layers.get(depth)[s], preimage(bdd, target, autos, alphabet[k]));
          if (from != Bdd.FALSE) {
            letter = alphabet[k];
            source = s;
            break search;
          }
        }
      }
      if (from == Bdd.FALSE) {
        throw new IllegalStateException("no predecessor in layer " + depth);
      }
      word.add(letters.get(letter));
      target = bdd.anySat(from);
      state = source;
      path[depth] = state;
    }
    Collections.reverse(word);
    return new Outcome(Status.CONSISTENT, word, path);
  }

  private static boolean contains(int[] values, int value) {
    for (int v : values) {
      if (v == value) {
        return true;
      }
    }
    return false;
  }

  /** The witness for showing, each gap letter replaced by the activities of its stretch of the net. */
  private List<String> trace(Outcome outcome) {
    List<String> result = new ArrayList<>();
    for (int i = 0; i < outcome.witness().size(); i++) {
      Letter l = outcome.witness().get(i);
      NetAutomaton.Gap gap = l.activity().equals(GAP) && net != null
          ? net.gap(outcome.states()[i], outcome.states()[i + 1]) : null;
      if (gap == null) {
        result.add(l.label());
      } else {
        gap.firings().forEach(f -> result.add(f.activity()));
      }
    }
    return result;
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
