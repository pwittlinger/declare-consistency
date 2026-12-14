package consistency.declare;

import java.util.List;

/**
 * A data attribute declared in a .decl file, e.g. {@code integer: integer between 0 and 100} or
 * {@code categorical: c1, c2, c3}. Parsed now so data conditions can be added later.
 *
 * @param values enum values (empty for numeric attributes)
 */
public record Attribute(String name, Type type, double min, double max, List<String> values) {

  public enum Type { INTEGER, FLOAT, ENUM }

  public Attribute {
    values = List.copyOf(values);
  }

  public static Attribute numeric(String name, Type type, double min, double max) {
    return new Attribute(name, type, min, max, List.of());
  }

  public static Attribute enumeration(String name, List<String> values) {
    return new Attribute(name, Type.ENUM, 0, 0, values);
  }

  @Override
  public String toString() {
    return switch (type) {
      case INTEGER -> name + ": integer between " + (long) min + " and " + (long) max;
      case FLOAT -> name + ": float between " + min + " and " + max;
      case ENUM -> name + ": " + String.join(", ", values);
    };
  }
}
