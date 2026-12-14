package consistency.mitl;

import java.util.stream.Collectors;

import consistency.mitl.Formula.*;

/**
 * Generic ASCII rendering: {@code ! & | -> X Y U S F G O H}, intervals such as {@code F[2,5]};
 * the interval is omitted when it is {@code [0,inf)}.
 */
public final class MitlPrinter {

  private MitlPrinter() {}

  public static String print(Formula f) {
    return switch (f) {
      case Const c -> c.value() ? "true" : "false";
      case Prop p -> p.name();
      case Not n -> "!" + atom(n.operand());
      case And a -> a.operands().stream().map(MitlPrinter::atom).collect(Collectors.joining(" & "));
      case Or o -> o.operands().stream().map(MitlPrinter::atom).collect(Collectors.joining(" | "));
      case Implies im -> atom(im.left()) + " -> " + atom(im.right());
      case Next n -> "X" + interval(n.interval()) + " " + atom(n.operand());
      case Prev p -> "Y" + interval(p.interval()) + " " + atom(p.operand());
      case Until u -> atom(u.left()) + " U" + interval(u.interval()) + " " + atom(u.right());
      case Since s -> atom(s.left()) + " S" + interval(s.interval()) + " " + atom(s.right());
      case Eventually e -> "F" + interval(e.interval()) + " " + atom(e.operand());
      case Globally g -> "G" + interval(g.interval()) + " " + atom(g.operand());
      case Once o -> "O" + interval(o.interval()) + " " + atom(o.operand());
      case Historically h -> "H" + interval(h.interval()) + " " + atom(h.operand());
    };
  }

  private static String atom(Formula f) {
    boolean needsParens = f instanceof And || f instanceof Or || f instanceof Implies
        || f instanceof Until || f instanceof Since;
    return needsParens ? "(" + print(f) + ")" : print(f);
  }

  private static String interval(Interval i) {
    return i.isAll() ? "" : i.toString();
  }
}
