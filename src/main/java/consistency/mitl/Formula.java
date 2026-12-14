package consistency.mitl;

import java.util.List;

/**
 * MITL formula, independent of any checker. Records give structural equality, so equal subformulas
 * can be shared (memoised) by back-ends.
 *
 * <h2>Semantics (point-based, finite words, strict operators)</h2>
 *
 * A model is a non-empty finite timed word {@code (σ0,τ0)...(σn-1,τn-1)} with non-decreasing
 * timestamps; σi is the set of propositions true at position i. With {@code d(i,j) = τj - τi}:
 *
 * <ul>
 *   <li>{@code X_I φ} at i: i+1 &lt; n, φ at i+1, d(i,i+1) ∈ I (strong next)</li>
 *   <li>{@code Y_I φ} at i: i &gt; 0, φ at i-1, d(i-1,i) ∈ I (strong previous)</li>
 *   <li>{@code φ U_I ψ} at i: some j &gt; i with ψ at j, d(i,j) ∈ I, φ at all i &lt; k &lt; j</li>
 *   <li>{@code φ S_I ψ} at i: some j &lt; i with ψ at j, d(j,i) ∈ I, φ at all j &lt; k &lt; i</li>
 *   <li>{@code F_I φ = true U_I φ}, {@code G_I φ = !F_I !φ}, {@code O_I φ = true S_I φ},
 *       {@code H_I φ = !O_I !φ}</li>
 * </ul>
 *
 * All temporal operators are strict: they never look at the current position. A specification is
 * evaluated at position 0.
 */
public sealed interface Formula {

  record Const(boolean value) implements Formula {}

  record Prop(String name) implements Formula {}

  record Not(Formula operand) implements Formula {}

  record And(List<Formula> operands) implements Formula {
    public And {
      operands = List.copyOf(operands);
    }
  }

  record Or(List<Formula> operands) implements Formula {
    public Or {
      operands = List.copyOf(operands);
    }
  }

  record Implies(Formula left, Formula right) implements Formula {}

  /** Strong next. */
  record Next(Interval interval, Formula operand) implements Formula {}

  /** Strong previous ("yesterday"). */
  record Prev(Interval interval, Formula operand) implements Formula {}

  record Until(Interval interval, Formula left, Formula right) implements Formula {}

  record Since(Interval interval, Formula left, Formula right) implements Formula {}

  record Eventually(Interval interval, Formula operand) implements Formula {}

  record Globally(Interval interval, Formula operand) implements Formula {}

  /** Past eventually. */
  record Once(Interval interval, Formula operand) implements Formula {}

  /** Past globally. */
  record Historically(Interval interval, Formula operand) implements Formula {}
}
