package consistency.data;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * A data condition on the attributes of one event, e.g. {@code x > 5 and y = c1}.
 *
 * <p>Only comparisons of an attribute with a constant, {@code and}, {@code or} and {@code not} are
 * kept: {@link ConditionParser} rewrites {@code is}, {@code in}, {@code implies}, {@code xor},
 * {@code nand}, ... into these.
 */
public sealed interface Condition
    permits Condition.Comparison, Condition.Not, Condition.And, Condition.Or, Condition.Const {

  /** Whether the condition holds for these attribute values (every attribute it uses needs one). */
  boolean holds(Map<String, Value> values);

  enum Operator {
    EQ("="), NE("!="), LT("<"), LE("<="), GT(">"), GE(">=");

    private final String symbol;

    Operator(String symbol) {
      this.symbol = symbol;
    }

    public String symbol() {
      return symbol;
    }

    public boolean isEquality() {
      return this == EQ || this == NE;
    }
  }

  /** {@code attribute operator value}, e.g. {@code x >= 10} or {@code category = c2}. */
  record Comparison(String attribute, Operator operator, Value value) implements Condition {
    @Override
    public boolean holds(Map<String, Value> values) {
      Value actual = values.get(attribute);
      if (actual == null) {
        throw new IllegalArgumentException("no value for attribute " + attribute);
      }
      if (actual.isNumber() != value.isNumber()) {
        throw new IllegalArgumentException("cannot compare " + actual + " with " + value);
      }
      if (!value.isNumber()) {
        boolean equal = actual.symbol().equals(value.symbol());
        return switch (operator) {
          case EQ -> equal;
          case NE -> !equal;
          default -> throw new IllegalArgumentException(operator.symbol() + " is not defined on symbols");
        };
      }
      int c = actual.number().compareTo(value.number());
      return switch (operator) {
        case EQ -> c == 0;
        case NE -> c != 0;
        case LT -> c < 0;
        case LE -> c <= 0;
        case GT -> c > 0;
        case GE -> c >= 0;
      };
    }

    @Override
    public String toString() {
      return attribute + " " + operator.symbol() + " " + value;
    }
  }

  record Not(Condition operand) implements Condition {
    @Override
    public boolean holds(Map<String, Value> values) {
      return !operand.holds(values);
    }

    @Override
    public String toString() {
      return "not (" + operand + ")";
    }
  }

  record And(List<Condition> operands) implements Condition {
    public And {
      operands = List.copyOf(operands);
    }

    @Override
    public boolean holds(Map<String, Value> values) {
      return operands.stream().allMatch(o -> o.holds(values));
    }

    @Override
    public String toString() {
      return operands.stream().map(Object::toString).collect(Collectors.joining(" and ", "(", ")"));
    }
  }

  record Or(List<Condition> operands) implements Condition {
    public Or {
      operands = List.copyOf(operands);
    }

    @Override
    public boolean holds(Map<String, Value> values) {
      return operands.stream().anyMatch(o -> o.holds(values));
    }

    @Override
    public String toString() {
      return operands.stream().map(Object::toString).collect(Collectors.joining(" or ", "(", ")"));
    }
  }

  record Const(boolean value) implements Condition {
    @Override
    public boolean holds(Map<String, Value> values) {
      return value;
    }

    @Override
    public String toString() {
      return String.valueOf(value);
    }
  }

  /** All comparisons in the condition, in the order they appear. */
  static List<Comparison> comparisons(Condition c) {
    List<Comparison> result = new ArrayList<>();
    collect(c, result);
    return result;
  }

  private static void collect(Condition c, List<Comparison> out) {
    switch (c) {
      case Comparison comparison -> out.add(comparison);
      case Not not -> collect(not.operand(), out);
      case And and -> and.operands().forEach(o -> collect(o, out));
      case Or or -> or.operands().forEach(o -> collect(o, out));
      case Const ignored -> {}
    }
  }
}
