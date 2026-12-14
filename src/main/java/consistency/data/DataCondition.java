package consistency.data;

import java.util.regex.Pattern;

/**
 * A data condition as written in the model (e.g. {@code A.x > 5}) together with its parsed form. It
 * restricts the attribute values of one event: the activation's or the target's.
 */
public record DataCondition(String text, Condition formula) {

  private static final Pattern SCOPE = Pattern.compile("(?<![A-Za-z0-9_.])[AaTt]\\.(?=[A-Za-z_])");

  public DataCondition {
    text = text.strip();
  }

  /**
   * Parses a condition.
   *
   * @param scope {@code A} for activation conditions (and the condition of unary constraints),
   *     {@code T} for target conditions
   * @throws ConditionParseException on syntax errors
   */
  public static DataCondition parse(String text, String scope) {
    return new DataCondition(text, ConditionParser.parse(text, scope));
  }

  /** The text without the {@code A.}/{@code T.} prefixes, e.g. {@code x > 5 and y is c1}. */
  public String display() {
    return SCOPE.matcher(text).replaceAll("");
  }

  @Override
  public String toString() {
    return display();
  }
}
