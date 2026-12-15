package consistency.check;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.microsoft.z3.ArithExpr;
import com.microsoft.z3.BoolExpr;
import com.microsoft.z3.Context;
import com.microsoft.z3.IntExpr;
import com.microsoft.z3.IntNum;
import com.microsoft.z3.Model;
import com.microsoft.z3.Params;
import com.microsoft.z3.RatNum;
import com.microsoft.z3.RealExpr;
import com.microsoft.z3.RealSort;
import com.microsoft.z3.Solver;
import com.microsoft.z3.Status;

import consistency.mitl.ControlFlow;
import consistency.mitl.EventProposition;
import consistency.mitl.Formula;
import consistency.mitl.Formula.*;
import consistency.mitl.Interval;
import consistency.mitl.NamedFormula;
import consistency.mitl.Rational;
import consistency.mitl.Specification;

/**
 * Bounded satisfiability check of an MITL {@link Specification} with Z3 (linear real arithmetic).
 *
 * <p>For n = 1..bound, the word length is fixed to n: position i gets an event variable
 * {@code ev_i ∈ [0, |alphabet|)} (exactly one event per position) and a real timestamp
 * {@code t_i} with {@code t_0 = 0 ≤ t_1 ≤ ...}. Every formula is unrolled over the n positions
 * following the semantics in {@link Formula}. A finite word of length n is a complete model, so a
 * SAT answer is a real witness (and is re-checked with {@link Evaluator}). UNSAT for all n ≤ bound
 * only means there is no witness of that length.
 *
 * <p>A control flow (Petri net) is encoded as an automaton, not as formulas: position i gets a
 * state variable {@code q_i} (the state before its event, {@code q_0 = 0}), each event follows an
 * edge from {@code q_i} to {@code q_{i+1}} or is free and keeps the state, and {@code q_n} is
 * accepting. Lengths below the automaton's shortest accepted word are skipped.
 */
public final class Z3BoundedChecker implements ConsistencyChecker {

  private final int bound;
  private final int timeoutMillis;

  /**
   * @param bound longest trace to try
   * @param timeoutMillis per-length solver timeout, 0 for none
   */
  public Z3BoundedChecker(int bound, int timeoutMillis) {
    if (bound < 1) {
      throw new IllegalArgumentException("bound must be at least 1");
    }
    this.bound = bound;
    this.timeoutMillis = timeoutMillis;
  }

  @Override
  public String name() {
    return "Z3 bounded (traces up to " + bound + " events)";
  }

  @Override
  public CheckResult check(Specification spec) {
    if (spec.alphabet().isEmpty()) {
      return new CheckResult(CheckResult.Status.NO_TRACE_WITHIN_BOUND, null, bound, "empty alphabet: no non-empty trace exists");
    }
    int shortest = 1;
    if (spec.controlFlow() != null) {
      int run = spec.controlFlow().shortestAccepted();
      if (run < 0) {
        return new CheckResult(CheckResult.Status.INCONSISTENT, null, 0, "no run of the Petri net reaches a final marking");
      }
      if (run > bound) {
        return new CheckResult(CheckResult.Status.NO_TRACE_WITHIN_BOUND, null, bound, "the shortest complete run of the"
            + " Petri net has " + run + " steps (a gap counts as one), more than " + bound);
      }
      shortest = Math.max(1, run);
    }
    for (int n = shortest; n <= bound; n++) {
      try (Context ctx = new Context()) {
        Status status;
        TimedWord witness = null;
        Encoding enc = new Encoding(ctx, spec, n);
        Solver solver = ctx.mkSolver();
        if (timeoutMillis > 0) {
          Params params = ctx.mkParams();
          params.add("timeout", timeoutMillis);
          solver.setParameters(params);
        }
        solver.add(enc.constraints());
        status = solver.check();
        if (status == Status.SATISFIABLE) {
          witness = enc.decode(solver.getModel());
          String violation = Evaluator.firstViolation(spec, witness);
          if (violation != null) {
            throw new IllegalStateException("Internal error: Z3 witness violates " + violation + "\n" + witness.toTable());
          }
          return new CheckResult(CheckResult.Status.CONSISTENT, witness, n, "witness of length " + n);
        }
        if (status == Status.UNKNOWN) {
          return new CheckResult(CheckResult.Status.UNKNOWN, null, n,
              "Z3 returned unknown at length " + n + ": " + solver.getReasonUnknown());
        }
      }
    }
    return new CheckResult(CheckResult.Status.NO_TRACE_WITHIN_BOUND, null, bound,
        "no satisfying trace with 1.." + bound + " events");
  }

  /** The unrolling of a specification for words of exactly n positions. */
  private static final class Encoding {
    private final Context ctx;
    private final Specification spec;
    private final int n;
    private final IntExpr[] ev;
    private final RealExpr[] t;
    private final Map<String, Integer> eventIndex = new HashMap<>();
    private final Map<Formula, BoolExpr[]> memo = new HashMap<>();

    Encoding(Context ctx, Specification spec, int n) {
      this.ctx = ctx;
      this.spec = spec;
      this.n = n;
      this.ev = new IntExpr[n];
      this.t = new RealExpr[n];
      for (int k = 0; k < spec.alphabet().size(); k++) {
        eventIndex.put(spec.alphabet().get(k).name(), k);
      }
      for (int i = 0; i < n; i++) {
        ev[i] = ctx.mkIntConst("ev_" + i);
        t[i] = ctx.mkRealConst("t_" + i);
      }
    }

    BoolExpr[] constraints() {
      List<BoolExpr> cs = new ArrayList<>();
      cs.add(ctx.mkEq(t[0], ctx.mkReal(0)));
      for (int i = 0; i < n; i++) {
        cs.add(ctx.mkGe(ev[i], ctx.mkInt(0)));
        cs.add(ctx.mkLt(ev[i], ctx.mkInt(spec.alphabet().size())));
        if (i > 0) {
          cs.add(ctx.mkLe(t[i - 1], t[i]));
        }
      }
      for (NamedFormula f : spec.initial()) {
        cs.add(at(f.formula(), 0));
      }
      for (NamedFormula f : spec.invariants()) {
        for (int i = 0; i < n; i++) {
          cs.add(at(f.formula(), i));
        }
      }
      if (spec.controlFlow() != null) {
        controlFlow(spec.controlFlow(), cs);
      }
      return cs.toArray(new BoolExpr[0]);
    }

    /** The automaton: state variables q_0..q_n, one edge (or a free event) per position. */
    private void controlFlow(ControlFlow cf, List<BoolExpr> cs) {
      IntExpr[] q = new IntExpr[n + 1];
      for (int i = 0; i <= n; i++) {
        q[i] = ctx.mkIntConst("q_" + i);
      }
      cs.add(ctx.mkEq(q[0], ctx.mkInt(0)));
      // The events of all edges between the same two states.
      Map<List<Integer>, Set<String>> byEnds = new LinkedHashMap<>();
      for (ControlFlow.Edge e : cf.edges()) {
        byEnds.computeIfAbsent(List.of(e.from(), e.to()), k -> new LinkedHashSet<>()).addAll(e.events());
      }
      for (int i = 0; i < n; i++) {
        List<BoolExpr> options = new ArrayList<>();
        for (Map.Entry<List<Integer>, Set<String>> e : byEnds.entrySet()) {
          options.add(ctx.mkAnd(ctx.mkEq(q[i], ctx.mkInt(e.getKey().get(0))), ctx.mkEq(q[i + 1], ctx.mkInt(e.getKey().get(1))),
              eventIn(e.getValue(), i)));
        }
        if (!cf.freeEvents().isEmpty()) {
          options.add(ctx.mkAnd(eventIn(cf.freeEvents(), i), ctx.mkEq(q[i + 1], q[i])));
        }
        cs.add(or(options));
      }
      List<BoolExpr> accepting = new ArrayList<>();
      for (int s = 0; s < cf.states(); s++) {
        if (cf.accepting()[s]) {
          accepting.add(ctx.mkEq(q[n], ctx.mkInt(s)));
        }
      }
      cs.add(or(accepting));
    }

    private BoolExpr eventIn(java.util.Collection<String> names, int i) {
      List<BoolExpr> options = new ArrayList<>();
      for (String name : names) {
        Integer index = eventIndex.get(name);
        if (index != null) {
          options.add(ctx.mkEq(ev[i], ctx.mkInt(index)));
        }
      }
      return or(options);
    }

    TimedWord decode(Model model) {
      List<TimedWord.Entry> entries = new ArrayList<>();
      for (int i = 0; i < n; i++) {
        int index = ((IntNum) model.eval(ev[i], true)).getInt();
        RatNum time = (RatNum) model.eval(t[i], true);
        EventProposition e = spec.alphabet().get(index);
        entries.add(new TimedWord.Entry(e, Rational.of(time.getNumerator().getBigInteger(), time.getDenominator().getBigInteger())));
      }
      return new TimedWord(entries);
    }

    BoolExpr at(Formula f, int i) {
      BoolExpr[] values = memo.computeIfAbsent(f, k -> new BoolExpr[n]);
      if (values[i] == null) {
        values[i] = encode(f, i);
      }
      return values[i];
    }

    private BoolExpr encode(Formula f, int i) {
      return switch (f) {
        case Const c -> ctx.mkBool(c.value());
        case Prop p -> {
          Integer index = eventIndex.get(p.name());
          yield index == null ? ctx.mkFalse() : ctx.mkEq(ev[i], ctx.mkInt(index));
        }
        case Not x -> ctx.mkNot(at(x.operand(), i));
        case And a -> ctx.mkAnd(a.operands().stream().map(o -> at(o, i)).toArray(BoolExpr[]::new));
        case Or o -> ctx.mkOr(o.operands().stream().map(x -> at(x, i)).toArray(BoolExpr[]::new));
        case Implies im -> ctx.mkImplies(at(im.left(), i), at(im.right(), i));
        case Next x -> i + 1 < n ? ctx.mkAnd(in(x.interval(), i, i + 1), at(x.operand(), i + 1)) : ctx.mkFalse();
        case Prev y -> i > 0 ? ctx.mkAnd(in(y.interval(), i - 1, i), at(y.operand(), i - 1)) : ctx.mkFalse();
        case Eventually e -> {
          List<BoolExpr> options = new ArrayList<>();
          for (int j = i + 1; j < n; j++) {
            options.add(ctx.mkAnd(in(e.interval(), i, j), at(e.operand(), j)));
          }
          yield or(options);
        }
        case Globally g -> {
          List<BoolExpr> all = new ArrayList<>();
          for (int j = i + 1; j < n; j++) {
            all.add(ctx.mkImplies(in(g.interval(), i, j), at(g.operand(), j)));
          }
          yield and(all);
        }
        case Once o -> {
          List<BoolExpr> options = new ArrayList<>();
          for (int j = i - 1; j >= 0; j--) {
            options.add(ctx.mkAnd(in(o.interval(), j, i), at(o.operand(), j)));
          }
          yield or(options);
        }
        case Historically h -> {
          List<BoolExpr> all = new ArrayList<>();
          for (int j = i - 1; j >= 0; j--) {
            all.add(ctx.mkImplies(in(h.interval(), j, i), at(h.operand(), j)));
          }
          yield and(all);
        }
        case Until u -> {
          List<BoolExpr> options = new ArrayList<>();
          BoolExpr leftSoFar = ctx.mkTrue(); // left holds at all positions strictly between i and j
          for (int j = i + 1; j < n; j++) {
            options.add(ctx.mkAnd(leftSoFar, in(u.interval(), i, j), at(u.right(), j)));
            leftSoFar = ctx.mkAnd(leftSoFar, at(u.left(), j));
          }
          yield or(options);
        }
        case Since s -> {
          List<BoolExpr> options = new ArrayList<>();
          BoolExpr leftSoFar = ctx.mkTrue();
          for (int j = i - 1; j >= 0; j--) {
            options.add(ctx.mkAnd(leftSoFar, in(s.interval(), j, i), at(s.right(), j)));
            leftSoFar = ctx.mkAnd(leftSoFar, at(s.left(), j));
          }
          yield or(options);
        }
      };
    }

    /** t_later - t_earlier ∈ I. */
    private BoolExpr in(Interval interval, int earlier, int later) {
      ArithExpr<RealSort> delta = ctx.mkSub(t[later], t[earlier]);
      List<BoolExpr> parts = new ArrayList<>();
      if (interval.lowerOpen() || interval.lower() > 0) { // [0,... always holds as timestamps are monotone
        parts.add(interval.lowerOpen() ? ctx.mkGt(delta, ctx.mkReal(interval.lower())) : ctx.mkGe(delta, ctx.mkReal(interval.lower())));
      }
      if (interval.upper() != null) {
        parts.add(interval.upperOpen() ? ctx.mkLt(delta, ctx.mkReal(interval.upper())) : ctx.mkLe(delta, ctx.mkReal(interval.upper())));
      }
      return and(parts);
    }

    private BoolExpr or(List<BoolExpr> options) {
      return options.isEmpty() ? ctx.mkFalse() : ctx.mkOr(options.toArray(new BoolExpr[0]));
    }

    private BoolExpr and(List<BoolExpr> parts) {
      return parts.isEmpty() ? ctx.mkTrue() : ctx.mkAnd(parts.toArray(new BoolExpr[0]));
    }
  }
}
