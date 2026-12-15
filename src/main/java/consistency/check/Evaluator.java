package consistency.check;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import consistency.mitl.Formula;
import consistency.mitl.Formula.*;
import consistency.mitl.Interval;
import consistency.mitl.NamedFormula;
import consistency.mitl.Rational;
import consistency.mitl.Specification;

/**
 * Direct evaluation of MITL formulas on a concrete {@link TimedWord} (semantics as documented in
 * {@link Formula}). Independent of any solver; used to verify witnesses and in tests.
 */
public final class Evaluator {

  private final TimedWord word;
  private final Map<String, boolean[]> auxiliary;
  private final Map<Formula, Boolean[]> memo = new HashMap<>();

  public Evaluator(TimedWord word) {
    this(word, Map.of());
  }

  /**
   * @param auxiliary values of propositions that are not events (such as the state bits of a
   *     control flow) at each position
   */
  public Evaluator(TimedWord word, Map<String, boolean[]> auxiliary) {
    this.word = word;
    this.auxiliary = auxiliary;
  }

  /** Name of the first part of the specification the word violates, or null if it satisfies all. */
  public static String firstViolation(Specification spec, TimedWord word) {
    if (word.length() == 0) {
      return "empty word";
    }
    for (int i = 1; i < word.length(); i++) {
      if (word.get(i).start().compareTo(word.get(i - 1).start()) < 0) {
        return "timestamps decrease at position " + i;
      }
    }
    for (TimedWord.Entry e : word.entries()) {
      if (!spec.alphabet().contains(e.event())) {
        return "event " + e.event().name() + " not in alphabet";
      }
    }
    if (spec.controlFlow() != null && !spec.controlFlow().accepts(word.entries().stream().map(e -> e.event().name()).toList())) {
      return "Petri net (the events are not a complete run of the net)";
    }
    Evaluator ev = new Evaluator(word);
    for (NamedFormula n : spec.initial()) {
      if (!ev.holds(n.formula(), 0)) {
        return n.label();
      }
    }
    for (NamedFormula n : spec.invariants()) {
      for (int i = 0; i < word.length(); i++) {
        if (!ev.holds(n.formula(), i)) {
          return n.label() + " (at position " + i + ")";
        }
      }
    }
    return null;
  }

  public boolean holds(Formula f, int i) {
    Boolean[] values = memo.computeIfAbsent(f, k -> new Boolean[word.length()]);
    if (values[i] == null) {
      values[i] = compute(f, i);
    }
    return values[i];
  }

  private boolean compute(Formula f, int i) {
    int n = word.length();
    return switch (f) {
      case Const c -> c.value();
      case Prop p -> auxiliary.containsKey(p.name()) ? auxiliary.get(p.name())[i] : word.get(i).event().name().equals(p.name());
      case Not x -> !holds(x.operand(), i);
      case And a -> allHold(a.operands(), i);
      case Or o -> anyHolds(o.operands(), i);
      case Implies im -> !holds(im.left(), i) || holds(im.right(), i);
      case Next x -> i + 1 < n && in(x.interval(), i, i + 1) && holds(x.operand(), i + 1);
      case Prev y -> i > 0 && in(y.interval(), i - 1, i) && holds(y.operand(), i - 1);
      case Eventually e -> {
        for (int j = i + 1; j < n; j++) {
          if (in(e.interval(), i, j) && holds(e.operand(), j)) {
            yield true;
          }
        }
        yield false;
      }
      case Globally g -> {
        for (int j = i + 1; j < n; j++) {
          if (in(g.interval(), i, j) && !holds(g.operand(), j)) {
            yield false;
          }
        }
        yield true;
      }
      case Once o -> {
        for (int j = i - 1; j >= 0; j--) {
          if (in(o.interval(), j, i) && holds(o.operand(), j)) {
            yield true;
          }
        }
        yield false;
      }
      case Historically h -> {
        for (int j = i - 1; j >= 0; j--) {
          if (in(h.interval(), j, i) && !holds(h.operand(), j)) {
            yield false;
          }
        }
        yield true;
      }
      case Until u -> {
        for (int j = i + 1; j < n; j++) {
          if (in(u.interval(), i, j) && holds(u.right(), j)) {
            yield true;
          }
          if (!holds(u.left(), j)) {
            yield false;
          }
        }
        yield false;
      }
      case Since s -> {
        for (int j = i - 1; j >= 0; j--) {
          if (in(s.interval(), j, i) && holds(s.right(), j)) {
            yield true;
          }
          if (!holds(s.left(), j)) {
            yield false;
          }
        }
        yield false;
      }
    };
  }

  private boolean allHold(List<Formula> fs, int i) {
    for (Formula f : fs) {
      if (!holds(f, i)) {
        return false;
      }
    }
    return true;
  }

  private boolean anyHolds(List<Formula> fs, int i) {
    for (Formula f : fs) {
      if (holds(f, i)) {
        return true;
      }
    }
    return false;
  }

  /** τ_later - τ_earlier ∈ I. */
  private boolean in(Interval interval, int earlier, int later) {
    Rational delta = word.get(later).start().subtract(word.get(earlier).start());
    return interval.contains(delta);
  }
}
