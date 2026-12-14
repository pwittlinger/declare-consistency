package consistency.structure;

import consistency.grouping.DataClasses.DataClass;

/**
 * A letter of the untimed alphabet: an event of an activity whose values are in one data class.
 *
 * @param showData whether the activity has more than one data class (then the label shows values)
 */
public record Letter(int index, String activity, DataClass dataClass, boolean showData) {

  /** E.g. {@code ActivityA} or {@code ActivityA (x=6, cat=c1)}. */
  public String label() {
    return activity + (showData ? " (" + dataClass.exampleText() + ")" : "");
  }

  @Override
  public String toString() {
    return label();
  }
}
