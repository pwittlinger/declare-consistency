package consistency.mitl;

/** A formula with a human-readable origin, e.g. the DECLARE constraint(s) it encodes. */
public record NamedFormula(String label, Formula formula) {

  @Override
  public String toString() {
    return label + ": " + MitlPrinter.print(formula);
  }
}
