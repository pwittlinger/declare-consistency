package consistency.declare;

import java.util.HashMap;
import java.util.Map;

/**
 * DECLARE templates as named in .decl files (taken over from the provided java/model/DeclareTemplate).
 *
 * <p>{@code reverseActivationTarget}: for the precedence family, {@code Precedence[A, B]} is activated
 * by {@code B} and looks back for its target {@code A}.
 */
public enum DeclareTemplate {
  ABSENCE("Absence", false, 1),
  ABSENCE2("Absence2", false, 1),
  ABSENCE3("Absence3", false, 1),
  EXACTLY1("Exactly1", false, 1),
  EXACTLY2("Exactly2", false, 1),
  EXISTENCE("Existence", false, 1),
  EXISTENCE2("Existence2", false, 1),
  EXISTENCE3("Existence3", false, 1),
  INIT("Init", false, 1),
  ALTERNATE_PRECEDENCE("Alternate Precedence", true, 2),
  ALTERNATE_RESPONSE("Alternate Response", false, 2),
  CHAIN_PRECEDENCE("Chain Precedence", true, 2),
  CHAIN_RESPONSE("Chain Response", false, 2),
  PRECEDENCE("Precedence", true, 2),
  RESPONDED_EXISTENCE("Responded Existence", false, 2),
  RESPONSE("Response", false, 2),
  CHOICE("Choice", false, 2),
  EXCLUSIVE_CHOICE("Exclusive Choice", false, 2),
  NOT_CHAIN_PRECEDENCE("Not Chain Precedence", true, 2),
  NOT_CHAIN_RESPONSE("Not Chain Response", false, 2),
  NOT_PRECEDENCE("Not Precedence", true, 2),
  NOT_RESPONDED_EXISTENCE("Not Responded Existence", false, 2),
  NOT_RESPONSE("Not Response", false, 2),
  SUCCESSION("Succession", false, 2),
  ALTERNATE_SUCCESSION("Alternate Succession", false, 2),
  CHAIN_SUCCESSION("Chain Succession", false, 2),
  NOT_SUCCESSION("Not Succession", false, 2),
  NOT_CHAIN_SUCCESSION("Not Chain Succession", false, 2),
  CO_EXISTENCE("Co-Existence", false, 2),
  NOT_CO_EXISTENCE("Not Co-Existence", false, 2);

  private static final Map<String, DeclareTemplate> BY_NAME = new HashMap<>();

  static {
    for (DeclareTemplate t : values()) {
      BY_NAME.put(t.templateName, t);
    }
  }

  private final String templateName;
  private final boolean reverseActivationTarget;
  private final int arity;

  DeclareTemplate(String templateName, boolean reverseActivationTarget, int arity) {
    this.templateName = templateName;
    this.reverseActivationTarget = reverseActivationTarget;
    this.arity = arity;
  }

  public String templateName() {
    return templateName;
  }

  public boolean reverseActivationTarget() {
    return reverseActivationTarget;
  }

  public int arity() {
    return arity;
  }

  public boolean isUnary() {
    return arity == 1;
  }

  /** Lookup by the name used in .decl files; multiple blanks are collapsed. Returns null if unknown. */
  public static DeclareTemplate byName(String name) {
    return BY_NAME.get(name.trim().replaceAll("\\s+", " "));
  }

  @Override
  public String toString() {
    return templateName;
  }
}
