package consistency.mitl.export;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import consistency.mitl.EventProposition;
import consistency.mitl.Formula;
import consistency.mitl.Formula.*;
import consistency.mitl.Interval;
import consistency.mitl.Specification;

/**
 * Writes a {@link Specification} in the input syntax of MightyPPL
 * (https://github.com/hsimho/MightyPPL, grammar {@code Mitl.g4}).
 *
 * <p>MightyPPL uses the same semantics as {@link Formula}: point-based, strict temporal operators,
 * words starting at time 0, non-decreasing timestamps, evaluation at the first position, finite
 * acceptance with {@code --fin}. Differences handled here:
 *
 * <ul>
 *   <li>positions carry sets of propositions, so the "exactly one event" axioms are added</li>
 *   <li>no next/previous operators: {@code X_I φ = false U_I φ}, {@code Y_I φ = false S_I φ}
 *       (with strict until/since the witness position must be the adjacent one)</li>
 *   <li>propositions must match {@code [a-z][A-Za-z0-9_]*}, so names get a lower-case first letter</li>
 *   <li>negation only applies to atoms, so everything is fully parenthesised</li>
 *   <li>a control flow (Petri net) becomes formulas over state bits, see
 *       {@link consistency.mitl.ControlFlow#formulas()}</li>
 * </ul>
 */
public final class MightyPplWriter {

  private static final Set<String> RESERVED = Set.of("true", "false", "infty");

  private final Map<String, String> names = new LinkedHashMap<>();

  private MightyPplWriter(Specification spec) {
    Set<String> used = new HashSet<>();
    for (EventProposition e : spec.alphabet()) {
      register(e.name(), used);
    }
    for (String p : spec.auxiliaryPropositions()) {
      register(p, used);
    }
  }

  private void register(String proposition, Set<String> used) {
    String base = proposition.replaceAll("[^A-Za-z0-9_]", "_");
    base = base.isEmpty() ? "p" : Character.toLowerCase(base.charAt(0)) + base.substring(1);
    if (!Character.isLetter(base.charAt(0)) || RESERVED.contains(base)) {
      base = "p_" + base;
    }
    String name = base;
    for (int i = 2; !used.add(name); i++) {
      name = base + "_" + i;
    }
    names.put(proposition, name);
  }

  /** The whole specification as one MightyPPL formula. */
  public static String write(Specification spec) {
    MightyPplWriter w = new MightyPplWriter(spec);
    return w.print(spec.toFormula(true)) + "\n";
  }

  /** Our proposition name to the MightyPPL identifier, e.g. {@code ActivityA_R0 -> activityA_R0}. */
  public static Map<String, String> propositionNames(Specification spec) {
    return new HashMap<>(new MightyPplWriter(spec).names);
  }

  private String print(Formula f) {
    return switch (f) {
      case Const c -> c.value() ? "true" : "false";
      case Prop p -> {
        String name = names.get(p.name());
        yield name != null ? name : "false"; // not in the alphabet: never true
      }
      case Not n -> "!" + paren(n.operand());
      case And a -> nary(a.operands(), " && ", "true");
      case Or o -> nary(o.operands(), " || ", "false");
      case Implies im -> "(" + paren(im.left()) + " -> " + paren(im.right()) + ")";
      case Next n -> "(false U" + interval(n.interval()) + " " + paren(n.operand()) + ")";
      case Prev p -> "(false S" + interval(p.interval()) + " " + paren(p.operand()) + ")";
      case Until u -> "(" + paren(u.left()) + " U" + interval(u.interval()) + " " + paren(u.right()) + ")";
      case Since s -> "(" + paren(s.left()) + " S" + interval(s.interval()) + " " + paren(s.right()) + ")";
      case Eventually e -> "(F" + interval(e.interval()) + " " + paren(e.operand()) + ")";
      case Globally g -> "(G" + interval(g.interval()) + " " + paren(g.operand()) + ")";
      case Once o -> "(O" + interval(o.interval()) + " " + paren(o.operand()) + ")";
      case Historically h -> "(H" + interval(h.interval()) + " " + paren(h.operand()) + ")";
    };
  }

  private String nary(java.util.List<Formula> operands, String op, String empty) {
    if (operands.isEmpty()) {
      return empty;
    }
    StringBuilder sb = new StringBuilder("(");
    for (int i = 0; i < operands.size(); i++) {
      if (i > 0) {
        sb.append(op);
      }
      sb.append(paren(operands.get(i)));
    }
    return sb.append(")").toString();
  }

  /** Something MightyPPL accepts as an {@code atom}: already parenthesised, a constant or an identifier. */
  private String paren(Formula f) {
    String s = print(f);
    return s.startsWith("(") || f instanceof Const || f instanceof Prop ? s : "(" + s + ")";
  }

  private static String interval(Interval i) {
    return (i.lowerOpen() ? "(" : "[") + i.lower() + ", "
        + (i.upper() == null ? "infty)" : i.upper() + (i.upperOpen() ? ")" : "]"));
  }
}
