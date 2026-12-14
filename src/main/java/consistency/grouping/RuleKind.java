package consistency.grouping;

/**
 * What an activation requires of its target. Future kinds look after the activation, past kinds
 * look before it.
 *
 * <p>Timing (dense time, sequential execution): the target window [l, u] bounds the gap between the
 * end of the earlier of the two executions and the start of the later one. For future kinds that is
 * end of activation to start of target; for past kinds (precedence family, where the target comes
 * first) it is end of target to start of activation.
 */
public enum RuleKind {
  /** Some target starts within the window after the activation. */
  RESPONSE(true, "eventually"),
  /** The next event is the target and starts within the window. */
  CHAIN_RESPONSE(true, "next"),
  /** Some target starts within the window, with no other activation before it. */
  ALTERNATE_RESPONSE(true, "eventually, no activation in between"),
  /** No target starts within the window after the activation. */
  NOT_RESPONSE(true, "never"),
  /** The next event is not a target starting within the window. */
  NOT_CHAIN_RESPONSE(true, "not next"),

  /** Some target occurred before, ending within the window before the activation. */
  PRECEDENCE(false, "previously"),
  /** The previous event is the target, ending within the window before the activation. */
  CHAIN_PRECEDENCE(false, "immediately before"),
  /** Some target occurred before within the window, with no other activation in between. */
  ALTERNATE_PRECEDENCE(false, "previously, no activation in between"),
  /** No target occurred before within the window. */
  NOT_PRECEDENCE(false, "never before"),
  /** The previous event is not a target within the window. */
  NOT_CHAIN_PRECEDENCE(false, "not immediately before");

  private final boolean future;
  private final String description;

  RuleKind(boolean future, String description) {
    this.future = future;
    this.description = description;
  }

  public boolean isFuture() {
    return future;
  }

  /** Whether an activation needs a target event (true for all but the negative kinds). */
  public boolean demandsTarget() {
    return switch (this) {
      case NOT_RESPONSE, NOT_CHAIN_RESPONSE, NOT_PRECEDENCE, NOT_CHAIN_PRECEDENCE -> false;
      default -> true;
    };
  }

  public String description() {
    return description;
  }
}
