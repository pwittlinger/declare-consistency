package consistency.mitl;

import java.util.ArrayList;
import java.util.List;

/**
 * An MITL satisfiability problem in a form that back-ends can map to their own input language.
 *
 * <ul>
 *   <li>{@code alphabet}: event propositions; exactly one holds at every position</li>
 *   <li>{@code initial}: formulas that must hold at position 0</li>
 *   <li>{@code invariants}: formulas that must hold at every position (non-strict "always")</li>
 *   <li>{@code controlFlow}: an automaton the word must follow as well (a process model), or null</li>
 * </ul>
 *
 * The question asked is: is there a non-empty finite timed word satisfying all of them?
 * {@link #toFormula(boolean)} gives the same problem as one plain MITL formula.
 */
public record Specification(List<EventProposition> alphabet, List<NamedFormula> initial, List<NamedFormula> invariants,
    ControlFlow controlFlow) {

  public Specification {
    alphabet = List.copyOf(alphabet);
    initial = List.copyOf(initial);
    invariants = List.copyOf(invariants);
  }

  public Specification(List<EventProposition> alphabet, List<NamedFormula> initial, List<NamedFormula> invariants) {
    this(alphabet, initial, invariants, null);
  }

  public EventProposition event(String name) {
    for (EventProposition e : alphabet) {
      if (e.name().equals(name)) {
        return e;
      }
    }
    return null;
  }

  /**
   * The whole problem as one formula, to be evaluated at position 0:
   * {@code init & inv & G inv}, where {@code inv} also contains the "exactly one event" axioms when
   * {@code withAlphabetAxioms} is set (needed by tools whose positions carry sets of propositions),
   * and the control flow as formulas over its state bits (see {@link ControlFlow#formulas()}).
   */
  public Formula toFormula(boolean withAlphabetAxioms) {
    List<Formula> inv = new ArrayList<>();
    if (withAlphabetAxioms) {
      inv.addAll(alphabetAxioms());
    }
    invariants.forEach(n -> inv.add(n.formula()));
    if (controlFlow != null) {
      controlFlow.formulas().forEach(n -> inv.add(n.formula()));
    }
    Formula invariant = Formulas.and(inv);

    List<Formula> parts = new ArrayList<>();
    initial.forEach(n -> parts.add(n.formula()));
    parts.add(invariant);
    parts.add(Formulas.globally(Interval.ALL, invariant));
    return Formulas.and(parts);
  }

  /** Propositions that are not events: the state bits of the control flow. */
  public List<String> auxiliaryPropositions() {
    return controlFlow == null ? List.of() : controlFlow.stateBits();
  }

  /** "At least one event" and pairwise "not two events" at the current position. */
  public List<Formula> alphabetAxioms() {
    List<Formula> axioms = new ArrayList<>();
    axioms.add(Formulas.or(alphabet.stream().map(e -> Formulas.prop(e.name())).toList()));
    for (int i = 0; i < alphabet.size(); i++) {
      for (int j = i + 1; j < alphabet.size(); j++) {
        axioms.add(Formulas.not(Formulas.and(Formulas.prop(alphabet.get(i).name()), Formulas.prop(alphabet.get(j).name()))));
      }
    }
    return axioms;
  }
}
