package consistency.structure;

import consistency.declare.DeclareConstraint;
import consistency.grouping.TimedRule;
import consistency.grouping.UnaryRule;

/**
 * The untimed automaton of one rule over the letters of a {@link StructuralChecker}.
 *
 * <p>Every rule needs only two states; state 0 is the initial one, and {@link #DEAD} marks a
 * violation that no continuation repairs. The semantics is the one of the MITL encoding (finite
 * words, strict operators) with every window dropped:
 *
 * <pre>
 *   Response            1 = an activation still waits for a later target
 *   Chain Response      1 = the next letter must be a target
 *   Alternate Response  1 = waiting for a target, and no activation may come first
 *   Not Response        1 = an activation happened, targets are forbidden from now on
 *   Not Chain Response  1 = the next letter must not be a target
 *   Precedence          1 = a target happened, activations are allowed from now on
 *   Chain Precedence    1 = the previous letter was a target
 *   Alternate Prec.     1 = a target happened since the last activation
 *   Not Precedence      1 = a target happened, activations are forbidden from now on
 *   Not Chain Prec.     1 = the previous letter was a target
 *   Existence / Init    1 = satisfied;  Absence: one state
 * </pre>
 *
 * A letter can be both activation and target (e.g. {@code Response[A, A]}): it first answers what
 * earlier activations wait for and then is an activation itself.
 */
final class RuleAutomaton {

  static final int DEAD = -1;

  final DeclareConstraint source;
  /** {@code delta[state][letter]}: next state, or {@link #DEAD}. */
  final int[][] delta;
  final boolean[] accepting;
  /** The first letter the rule mentions (activation, target, counted); orders the search variables. */
  final int firstLetter;

  private RuleAutomaton(DeclareConstraint source, int[][] delta, boolean[] accepting, boolean[]... mentioned) {
    this.source = source;
    this.delta = delta;
    this.accepting = accepting;
    int first = delta[0].length;
    for (boolean[] letters : mentioned) {
      for (int l = 0; l < letters.length && l < first; l++) {
        if (letters[l]) {
          first = l;
        }
      }
    }
    this.firstLetter = first;
  }

  /**
   * @param activation which letters activate the rule
   * @param target which letters are targets of the rule
   */
  static RuleAutomaton of(TimedRule rule, boolean[] activation, boolean[] target) {
    int n = activation.length;
    int[][] d = new int[2][n];
    for (int l = 0; l < n; l++) {
      boolean a = activation[l];
      boolean t = target[l];
      switch (rule.kind()) {
        case RESPONSE -> {
          d[0][l] = a ? 1 : 0;
          d[1][l] = a ? 1 : t ? 0 : 1;
        }
        case CHAIN_RESPONSE -> {
          d[0][l] = a ? 1 : 0;
          d[1][l] = !t ? DEAD : a ? 1 : 0;
        }
        case ALTERNATE_RESPONSE -> {
          d[0][l] = a ? 1 : 0;
          d[1][l] = t ? (a ? 1 : 0) : (a ? DEAD : 1);
        }
        case NOT_RESPONSE -> {
          d[0][l] = a ? 1 : 0;
          d[1][l] = t ? DEAD : 1;
        }
        case NOT_CHAIN_RESPONSE -> {
          d[0][l] = a ? 1 : 0;
          d[1][l] = t ? DEAD : a ? 1 : 0;
        }
        case PRECEDENCE -> {
          d[0][l] = a ? DEAD : t ? 1 : 0;
          d[1][l] = 1;
        }
        case CHAIN_PRECEDENCE -> {
          d[0][l] = a ? DEAD : t ? 1 : 0;
          d[1][l] = t ? 1 : 0;
        }
        case ALTERNATE_PRECEDENCE -> {
          d[0][l] = a ? DEAD : t ? 1 : 0;
          d[1][l] = a ? (t ? 1 : 0) : 1;
        }
        case NOT_PRECEDENCE -> {
          d[0][l] = t ? 1 : 0;
          d[1][l] = a ? DEAD : 1;
        }
        case NOT_CHAIN_PRECEDENCE -> {
          d[0][l] = t ? 1 : 0;
          d[1][l] = a ? DEAD : t ? 1 : 0;
        }
      }
    }
    boolean waits = switch (rule.kind()) {
      case RESPONSE, CHAIN_RESPONSE, ALTERNATE_RESPONSE -> true;
      default -> false;
    };
    return new RuleAutomaton(rule.source(), d, new boolean[] {true, !waits}, activation, target);
  }

  /** @param counted which letters the unary constraint counts (activity and condition) */
  static RuleAutomaton of(UnaryRule rule, boolean[] counted) {
    int n = counted.length;
    int[][] d = new int[2][n];
    for (int l = 0; l < n; l++) {
      boolean c = counted[l];
      switch (rule.kind()) {
        case EXISTENCE -> {
          d[0][l] = c ? 1 : 0;
          d[1][l] = 1;
        }
        case ABSENCE -> {
          d[0][l] = c ? DEAD : 0;
          d[1][l] = c ? DEAD : 1; // unreachable
        }
        case INIT -> {
          d[0][l] = c ? 1 : DEAD;
          d[1][l] = 1;
        }
      }
    }
    boolean[] accepting = switch (rule.kind()) {
      case EXISTENCE, INIT -> new boolean[] {false, true};
      case ABSENCE -> new boolean[] {true, true};
    };
    return new RuleAutomaton(rule.source(), d, accepting, counted);
  }
}
