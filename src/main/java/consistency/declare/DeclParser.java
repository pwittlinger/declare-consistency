package consistency.declare;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import consistency.data.Condition;
import consistency.data.Condition.Comparison;
import consistency.data.ConditionParseException;
import consistency.data.DataCondition;

/**
 * Parser for .decl files (line patterns follow the provided java/translations/IOManager).
 *
 * <pre>
 * activity ActivityA
 * bind ActivityA: integer
 * integer: integer between 0 and 100
 * categorical: c1, c2, c3
 * Response[ActivityG, ActivityP] | | | ActivityG,0,100,h/ActivityP,2,5,h   (activation / target window)
 * Response[ActivityG, ActivityP] | | | 2,5,h                               (target window only)
 * Existence[ActivityB] | | ActivityB,0,100,h                                (window of the unary constraint)
 * Response[ActivityG, ActivityP] |A.integer > 50 |T.categorical in (c1, c2) |2,5,h   (data conditions)
 * Existence[ActivityB] |A.categorical is c3 |                               (condition of a unary constraint)
 * </pre>
 *
 * Data conditions are parsed with {@link consistency.data.ConditionParser} and checked against the
 * bindings and attribute declarations. Blank lines and lines starting with {@code #} or {@code //}
 * are skipped. Unlike the original code, unknown templates, unknown activities, unrecognised lines
 * and conditions that do not fit the activity's attributes are errors instead of being dropped.
 */
public final class DeclParser {

  private static final String NAME = "[A-Za-z_][A-Za-z\\d_]*";
  private static final String NAME_LIST = NAME + "(?:\\s*,\\s*" + NAME + ")*";
  private static final String NUMBER = "-?\\d+(?:\\.\\d+)?";

  private static final Pattern ACTIVITY = Pattern.compile("^activity\\s+(" + NAME + ")$");
  private static final Pattern BINDING = Pattern.compile("^bind\\s+(" + NAME_LIST + ")\\s*:\\s*(" + NAME_LIST + ")$");
  private static final Pattern INTEGER_ATTR = Pattern.compile(
      "^(" + NAME_LIST + ")\\s*:\\s*integer\\s+between\\s+(-?\\d+)\\s+and\\s+(-?\\d+)$");
  private static final Pattern FLOAT_ATTR = Pattern.compile(
      "^(" + NAME_LIST + ")\\s*:\\s*float\\s+between\\s+(" + NUMBER + ")\\s+and\\s+(" + NUMBER + ")$");
  private static final Pattern ENUM_ATTR = Pattern.compile("^(" + NAME_LIST + ")\\s*:\\s*(" + NAME_LIST + ")$");
  private static final Pattern CONSTRAINT = Pattern.compile("^([A-Za-z][A-Za-z\\d -]*?)\\s*\\[([^\\]]*)]\\s*(.*)$");

  private DeclParser() {}

  public static DeclareModel parse(Path file) throws IOException {
    return parse(Files.readAllLines(file, StandardCharsets.UTF_8));
  }

  public static DeclareModel parse(List<String> lines) {
    Set<String> activities = new LinkedHashSet<>();
    Map<String, List<String>> bindings = new LinkedHashMap<>();
    Map<String, Attribute> attributes = new LinkedHashMap<>();
    List<String[]> constraintLines = new ArrayList<>(); // {line number, text}; parsed once all activities are known
    List<String> warnings = new ArrayList<>();

    for (int i = 0; i < lines.size(); i++) {
      int lineNumber = i + 1;
      String line = lines.get(i).strip();
      if (line.isEmpty() || line.startsWith("#") || line.startsWith("//")) {
        continue;
      }
      Matcher m;
      if ((m = ACTIVITY.matcher(line)).matches()) {
        if (!activities.add(m.group(1))) {
          warnings.add("line " + lineNumber + ": activity " + m.group(1) + " declared twice");
        }
      } else if ((m = BINDING.matcher(line)).matches()) {
        for (String activity : splitList(m.group(1))) {
          List<String> bound = bindings.computeIfAbsent(activity, k -> new ArrayList<>());
          for (String attribute : splitList(m.group(2))) {
            if (!bound.contains(attribute)) {
              bound.add(attribute);
            }
          }
        }
      } else if ((m = INTEGER_ATTR.matcher(line)).matches()) {
        numericAttributes(m, Attribute.Type.INTEGER, lineNumber, attributes);
      } else if ((m = FLOAT_ATTR.matcher(line)).matches()) {
        numericAttributes(m, Attribute.Type.FLOAT, lineNumber, attributes);
      } else if (CONSTRAINT.matcher(line).matches()) {
        constraintLines.add(new String[] {String.valueOf(lineNumber), line});
      } else if ((m = ENUM_ATTR.matcher(line)).matches()) {
        for (String name : splitList(m.group(1))) {
          attributes.put(name, Attribute.enumeration(name, splitList(m.group(2))));
        }
      } else {
        throw new DeclParseException(lineNumber, "Unrecognised line: " + line);
      }
    }

    for (Map.Entry<String, List<String>> binding : bindings.entrySet()) {
      if (!activities.contains(binding.getKey())) {
        throw new DeclParseException(0, "bind refers to undeclared activity " + binding.getKey());
      }
      for (String attribute : binding.getValue()) {
        if (!attributes.containsKey(attribute)) {
          warnings.add("attribute " + attribute + " bound to " + binding.getKey() + " has no type definition");
        }
      }
    }

    List<DeclareConstraint> constraints = new ArrayList<>();
    for (String[] entry : constraintLines) {
      constraints.add(parseConstraint(entry[1], Integer.parseInt(entry[0]), activities, bindings, attributes));
    }
    return new DeclareModel(activities, bindings, attributes, constraints, warnings);
  }

  static DeclareConstraint parseConstraint(String line, int lineNumber, Set<String> activities,
      Map<String, List<String>> bindings, Map<String, Attribute> attributes) {
    Matcher m = CONSTRAINT.matcher(line);
    if (!m.matches()) {
      throw new DeclParseException(lineNumber, "Not a constraint: " + line);
    }
    DeclareTemplate template = DeclareTemplate.byName(m.group(1));
    if (template == null) {
      throw new DeclParseException(lineNumber, "Unknown DECLARE template '" + m.group(1).trim() + "'");
    }

    List<String> arguments = splitList(m.group(2));
    if (arguments.size() != template.arity()) {
      throw new DeclParseException(lineNumber, template + " expects " + template.arity()
          + " activit" + (template.arity() == 1 ? "y" : "ies") + ", found " + arguments.size());
    }
    for (String activity : arguments) {
      if (!activities.contains(activity)) {
        throw new DeclParseException(lineNumber, "Activity " + activity + " is used in " + template
            + " but not declared");
      }
    }

    // Fields after the bracket: binary "| actCond | tgtCond | time", unary "| cond | time".
    String rest = m.group(3).strip();
    int expectedFields = template.isUnary() ? 2 : 3;
    String[] fields = new String[expectedFields];
    Arrays.fill(fields, "");
    if (!rest.isEmpty()) {
      if (!rest.startsWith("|")) {
        throw new DeclParseException(lineNumber, "Expected '|' after " + template + "[...]");
      }
      String[] parts = rest.substring(1).split("\\|", -1);
      if (parts.length > expectedFields) {
        throw new DeclParseException(lineNumber, template + " expects at most " + expectedFields
            + " '|'-separated fields, found " + parts.length);
      }
      for (int i = 0; i < parts.length; i++) {
        fields[i] = parts[i].strip();
      }
    }

    String activation = DeclareConstraint.activation(template, arguments);
    DataCondition activationCondition = condition(fields[0], "A", activation, lineNumber, bindings, attributes);
    DataCondition targetCondition = template.isUnary() ? null
        : condition(fields[1], "T", template.reverseActivationTarget() ? arguments.get(0) : arguments.get(1),
            lineNumber, bindings, attributes);
    String time = fields[expectedFields - 1];

    TimeWindow activationWindow = null;
    TimeWindow targetWindow = null;
    if (!time.isEmpty()) {
      String[] segments = time.split("/");
      if (template.isUnary()) {
        if (segments.length != 1) {
          throw new DeclParseException(lineNumber, "A unary constraint takes one time window, found " + segments.length);
        }
        activationWindow = TimeWindow.parse(segments[0], lineNumber);
      } else if (segments.length == 1) {
        targetWindow = TimeWindow.parse(segments[0], lineNumber);
      } else if (segments.length == 2) {
        activationWindow = TimeWindow.parse(segments[0], lineNumber);
        targetWindow = TimeWindow.parse(segments[1], lineNumber);
      } else {
        throw new DeclParseException(lineNumber, "Expected at most two '/'-separated time windows, found " + segments.length);
      }
    }

    return new DeclareConstraint(template, arguments, activationCondition, targetCondition,
        activationWindow, targetWindow, lineNumber, line);
  }

  private static void numericAttributes(Matcher m, Attribute.Type type, int lineNumber, Map<String, Attribute> attributes) {
    double min = Double.parseDouble(m.group(2));
    double max = Double.parseDouble(m.group(3));
    if (min > max) {
      throw new DeclParseException(lineNumber, "empty range: " + m.group(2) + " is greater than " + m.group(3));
    }
    for (String name : splitList(m.group(1))) {
      attributes.put(name, Attribute.numeric(name, type, min, max));
    }
  }

  /**
   * Parses a data condition on the events of {@code activity} and checks it against the model: every
   * attribute must be bound to the activity and declared, numbers go with integer/float attributes,
   * declared values (with = and != only) with enumerations.
   *
   * @return null for a blank field
   */
  private static DataCondition condition(String field, String scope, String activity, int lineNumber,
      Map<String, List<String>> bindings, Map<String, Attribute> attributes) {
    String text = blankToNull(field);
    if (text == null) {
      return null;
    }
    DataCondition condition;
    try {
      condition = DataCondition.parse(text, scope);
    } catch (ConditionParseException e) {
      throw new DeclParseException(lineNumber, "data condition: " + e.getMessage());
    }
    List<String> bound = bindings.getOrDefault(activity, List.of());
    for (Comparison c : Condition.comparisons(condition.formula())) {
      String prefix = "data condition '" + text + "': ";
      if (!bound.contains(c.attribute())) {
        throw new DeclParseException(lineNumber, prefix + "attribute " + c.attribute() + " is not bound to " + activity
            + (bound.isEmpty() ? " (no attributes are bound to it)" : " (bound: " + String.join(", ", bound) + ")"));
      }
      Attribute attribute = attributes.get(c.attribute());
      if (attribute == null) {
        throw new DeclParseException(lineNumber, prefix + "attribute " + c.attribute() + " has no type definition");
      }
      boolean numeric = attribute.type() != Attribute.Type.ENUM;
      if (numeric && !c.value().isNumber()) {
        throw new DeclParseException(lineNumber, prefix + c.attribute() + " is a number (" + attribute
            + "), it cannot be compared with " + c.value());
      }
      if (!numeric) {
        if (c.value().isNumber() || !attribute.values().contains(c.value().symbol())) {
          throw new DeclParseException(lineNumber, prefix + c.value() + " is not a value of " + attribute);
        }
        if (!c.operator().isEquality()) {
          throw new DeclParseException(lineNumber, prefix + c.attribute() + " is an enumeration, only =, !=, is, "
              + "is not, in and not in apply to it");
        }
      }
    }
    return condition;
  }

  private static List<String> splitList(String list) {
    List<String> result = new ArrayList<>();
    for (String part : list.split(",")) {
      String trimmed = part.strip();
      if (!trimmed.isEmpty()) {
        result.add(trimmed);
      }
    }
    return result;
  }

  private static String blankToNull(String s) {
    return s == null || s.isBlank() ? null : s.strip();
  }
}
