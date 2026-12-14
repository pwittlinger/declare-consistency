package consistency.data;

/** A data condition that cannot be parsed or does not fit the attributes of its activity. */
public class ConditionParseException extends RuntimeException {

  public ConditionParseException(String message) {
    super(message);
  }
}
