package consistency.mitl;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import consistency.mitl.Formula.*;

/** Builders with light simplification (constants, flattening, duplicates). */
public final class Formulas {

  public static final Formula TRUE = new Const(true);
  public static final Formula FALSE = new Const(false);

  private Formulas() {}

  public static Formula prop(String name) {
    return new Prop(name);
  }

  public static Formula not(Formula f) {
    if (f instanceof Const c) {
      return c.value() ? FALSE : TRUE;
    }
    if (f instanceof Not n) {
      return n.operand();
    }
    return new Not(f);
  }

  public static Formula and(Formula... fs) {
    return and(List.of(fs));
  }

  public static Formula and(Collection<? extends Formula> fs) {
    Set<Formula> ops = new LinkedHashSet<>();
    for (Formula f : fs) {
      if (f instanceof Const c) {
        if (!c.value()) {
          return FALSE;
        }
      } else if (f instanceof And a) {
        ops.addAll(a.operands());
      } else {
        ops.add(f);
      }
    }
    if (ops.isEmpty()) {
      return TRUE;
    }
    return ops.size() == 1 ? ops.iterator().next() : new And(new ArrayList<>(ops));
  }

  public static Formula or(Formula... fs) {
    return or(List.of(fs));
  }

  public static Formula or(Collection<? extends Formula> fs) {
    Set<Formula> ops = new LinkedHashSet<>();
    for (Formula f : fs) {
      if (f instanceof Const c) {
        if (c.value()) {
          return TRUE;
        }
      } else if (f instanceof Or o) {
        ops.addAll(o.operands());
      } else {
        ops.add(f);
      }
    }
    if (ops.isEmpty()) {
      return FALSE;
    }
    return ops.size() == 1 ? ops.iterator().next() : new Or(new ArrayList<>(ops));
  }

  public static Formula implies(Formula left, Formula right) {
    if (left instanceof Const c) {
      return c.value() ? right : TRUE;
    }
    if (right instanceof Const c) {
      return c.value() ? TRUE : not(left);
    }
    return new Implies(left, right);
  }

  public static Formula next(Interval i, Formula f) {
    return f.equals(FALSE) ? FALSE : new Next(i, f);
  }

  public static Formula prev(Interval i, Formula f) {
    return f.equals(FALSE) ? FALSE : new Prev(i, f);
  }

  public static Formula until(Interval i, Formula left, Formula right) {
    if (right.equals(FALSE)) {
      return FALSE;
    }
    return left.equals(TRUE) ? eventually(i, right) : new Until(i, left, right);
  }

  public static Formula since(Interval i, Formula left, Formula right) {
    if (right.equals(FALSE)) {
      return FALSE;
    }
    return left.equals(TRUE) ? once(i, right) : new Since(i, left, right);
  }

  public static Formula eventually(Interval i, Formula f) {
    return f.equals(FALSE) ? FALSE : new Eventually(i, f);
  }

  public static Formula globally(Interval i, Formula f) {
    return f.equals(TRUE) ? TRUE : new Globally(i, f);
  }

  public static Formula once(Interval i, Formula f) {
    return f.equals(FALSE) ? FALSE : new Once(i, f);
  }

  public static Formula historically(Interval i, Formula f) {
    return f.equals(TRUE) ? TRUE : new Historically(i, f);
  }

  /** True exactly at the first position: {@code !Y true}. */
  public static Formula first() {
    return not(prev(Interval.ALL, TRUE));
  }

  /**
   * True at position i iff {@code τi - τ0 ∈ I}, i.e. the current event starts at absolute time I
   * (time 0 is the first event): {@code (first & 0∈I) | O_I first}.
   */
  public static Formula atAbsoluteTime(Interval i) {
    if (i.isAll()) {
      return TRUE;
    }
    return or(i.containsZero() ? first() : FALSE, once(i, first()));
  }

  /** All intervals occurring in a formula (used e.g. to warn about punctual ones). */
  public static List<Interval> intervals(Formula f) {
    List<Interval> result = new ArrayList<>();
    collectIntervals(f, result);
    return result;
  }

  private static void collectIntervals(Formula f, List<Interval> out) {
    switch (f) {
      case Const c -> {}
      case Prop p -> {}
      case Not n -> collectIntervals(n.operand(), out);
      case And a -> a.operands().forEach(o -> collectIntervals(o, out));
      case Or o -> o.operands().forEach(x -> collectIntervals(x, out));
      case Implies im -> {
        collectIntervals(im.left(), out);
        collectIntervals(im.right(), out);
      }
      case Next n -> {
        out.add(n.interval());
        collectIntervals(n.operand(), out);
      }
      case Prev p -> {
        out.add(p.interval());
        collectIntervals(p.operand(), out);
      }
      case Until u -> {
        out.add(u.interval());
        collectIntervals(u.left(), out);
        collectIntervals(u.right(), out);
      }
      case Since s -> {
        out.add(s.interval());
        collectIntervals(s.left(), out);
        collectIntervals(s.right(), out);
      }
      case Eventually e -> {
        out.add(e.interval());
        collectIntervals(e.operand(), out);
      }
      case Globally g -> {
        out.add(g.interval());
        collectIntervals(g.operand(), out);
      }
      case Once o -> {
        out.add(o.interval());
        collectIntervals(o.operand(), out);
      }
      case Historically h -> {
        out.add(h.interval());
        collectIntervals(h.operand(), out);
      }
    }
  }
}
