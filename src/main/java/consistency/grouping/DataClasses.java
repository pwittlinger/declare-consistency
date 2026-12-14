package consistency.grouping;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import consistency.data.Condition;
import consistency.data.Condition.Comparison;
import consistency.data.DataCondition;
import consistency.data.Value;
import consistency.declare.Attribute;

/**
 * The data classes of one activity.
 *
 * <p>Every event carries its own values for the activity's attributes, anywhere in their declared
 * domains. Two value combinations are in the same class when every data condition on the activity
 * (activation, target and unary conditions of the whole model) gives the same result for both. So
 * which constraints an event activates or fulfils depends only on its class, and checking
 * consistency only needs to choose a class per event.
 *
 * <p>The classes are found exactly: each numeric domain is split at the constants the conditions
 * compare the attribute with. Every comparison has the same result on each piece, so one value per
 * piece (an integer, for integer attributes) plus every enumeration value covers all cases.
 */
public final class DataClasses {

  /** Above this many value combinations the classes are not computed. */
  static final long MAX_COMBINATIONS = 1_000_000;

  private static final BigDecimal TWO = BigDecimal.valueOf(2);

  /**
   * One class of values.
   *
   * @param index position in {@link #classes()}
   * @param example values in the class (one per attribute the conditions use)
   */
  public record DataClass(int index, Map<String, Value> example) {
    public DataClass {
      example = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(example));
    }

    /** E.g. {@code x=6, category=c1}; empty when the activity has no conditions. */
    public String exampleText() {
      return example.entrySet().stream().map(e -> e.getKey() + "=" + e.getValue()).collect(Collectors.joining(", "));
    }
  }

  private final String activity;
  private final List<DataClass> classes;

  private DataClasses(String activity, List<DataClass> classes) {
    this.activity = activity;
    this.classes = List.copyOf(classes);
  }

  /**
   * Computes the classes of an activity.
   *
   * @param conditions every condition on the activity's events in the model
   * @param boundAttributes the attributes bound to the activity, in declaration order
   * @param declarations the attribute declarations of the model
   * @throws IllegalArgumentException if there are more than {@value #MAX_COMBINATIONS} combinations
   */
  public static DataClasses of(String activity, List<Condition> conditions, List<String> boundAttributes,
      Map<String, Attribute> declarations) {
    Set<String> used = new LinkedHashSet<>();
    Map<String, Set<BigDecimal>> constants = new LinkedHashMap<>();
    for (Condition c : conditions) {
      for (Comparison comparison : Condition.comparisons(c)) {
        used.add(comparison.attribute());
        if (comparison.value().isNumber()) {
          constants.computeIfAbsent(comparison.attribute(), k -> new TreeSet<>()).add(comparison.value().number());
        }
      }
    }
    List<String> attributes = new ArrayList<>(boundAttributes.stream().filter(used::contains).toList());
    used.stream().filter(a -> !attributes.contains(a)).forEach(attributes::add);

    List<List<Value>> candidates = new ArrayList<>();
    long combinations = 1;
    for (String name : attributes) {
      Attribute declaration = declarations.get(name);
      if (declaration == null) {
        throw new IllegalArgumentException("attribute " + name + " of " + activity + " has no type definition");
      }
      List<Value> values = representatives(declaration, constants.getOrDefault(name, Set.of()));
      candidates.add(values);
      combinations *= values.size();
      if (combinations > MAX_COMBINATIONS) {
        throw new IllegalArgumentException(activity + ": the data conditions split the values of "
            + String.join(", ", attributes) + " into more than " + MAX_COMBINATIONS + " combinations");
      }
    }

    // Odometer over all combinations; the first combination with a new outcome represents its class.
    Map<List<Boolean>, DataClass> byOutcome = new LinkedHashMap<>();
    int[] digit = new int[attributes.size()];
    while (true) {
      Map<String, Value> sample = new LinkedHashMap<>();
      for (int i = 0; i < attributes.size(); i++) {
        sample.put(attributes.get(i), candidates.get(i).get(digit[i]));
      }
      List<Boolean> outcome = conditions.stream().map(c -> c.holds(sample)).toList();
      byOutcome.computeIfAbsent(outcome, k -> new DataClass(byOutcome.size(), sample));

      int i = attributes.size() - 1;
      while (i >= 0 && ++digit[i] == candidates.get(i).size()) {
        digit[i] = 0;
        i--;
      }
      if (i < 0) {
        break;
      }
    }
    return new DataClasses(activity, new ArrayList<>(byOutcome.values()));
  }

  /**
   * One value per piece of the domain: the domain bounds and the constants inside it (if they are
   * values of the attribute), plus a value strictly between each two consecutive ones, if any.
   */
  static List<Value> representatives(Attribute attribute, Set<BigDecimal> constants) {
    if (attribute.type() == Attribute.Type.ENUM) {
      return attribute.values().stream().map(Value::of).toList();
    }
    boolean integer = attribute.type() == Attribute.Type.INTEGER;
    BigDecimal min = BigDecimal.valueOf(attribute.min());
    BigDecimal max = BigDecimal.valueOf(attribute.max());
    TreeSet<BigDecimal> cuts = new TreeSet<>(List.of(min, max));
    for (BigDecimal c : constants) {
      if (c.compareTo(min) >= 0 && c.compareTo(max) <= 0) {
        cuts.add(c);
      }
    }
    List<Value> values = new ArrayList<>();
    BigDecimal previous = null;
    for (BigDecimal cut : cuts) {
      if (previous != null) {
        BigDecimal between = strictlyBetween(previous, cut, integer);
        if (between != null) {
          values.add(Value.of(between));
        }
      }
      if (!integer || isIntegral(cut)) {
        values.add(Value.of(cut));
      }
      previous = cut;
    }
    return values;
  }

  /** A value in (low, high): the next integer if it is below high, else (floats only) the middle. */
  private static BigDecimal strictlyBetween(BigDecimal low, BigDecimal high, boolean integer) {
    BigDecimal next = low.setScale(0, RoundingMode.FLOOR).add(BigDecimal.ONE);
    if (next.compareTo(high) < 0) {
      return next;
    }
    return integer ? null : low.add(high).divide(TWO);
  }

  private static boolean isIntegral(BigDecimal x) {
    return x.signum() == 0 || x.stripTrailingZeros().scale() <= 0;
  }

  public String activity() {
    return activity;
  }

  public List<DataClass> classes() {
    return classes;
  }

  public int size() {
    return classes.size();
  }

  /** Whether the values of class {@code k} satisfy the condition (null: no condition, always). */
  public boolean holds(DataCondition condition, DataClass k) {
    return condition == null || condition.formula().holds(k.example());
  }

  /** The classes whose values satisfy the condition (all of them for null). */
  public BitSet where(DataCondition condition) {
    BitSet result = new BitSet();
    for (DataClass k : classes) {
      if (holds(condition, k)) {
        result.set(k.index());
      }
    }
    return result;
  }

  /** Whether every value combination satisfies the condition. */
  public boolean alwaysHolds(DataCondition condition) {
    return where(condition).cardinality() == classes.size();
  }

  @Override
  public String toString() {
    return activity + ": " + classes.size() + " data class" + (classes.size() == 1 ? "" : "es");
  }
}
