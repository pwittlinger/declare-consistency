package consistency.declare;

/**
 * A closed time window {@code [min, max]} in hours, as written in the time-condition suffix of a
 * constraint line, e.g. {@code 2,5,h} or {@code ActivityG,2,5,h}.
 *
 * <p>The activity name in the long form is ignored: in the provided models it is frequently not
 * the activity the window belongs to. Which window is which is decided by position only (see
 * {@link DeclParser}).
 */
public record TimeWindow(long min, long max) {

  public TimeWindow {
    if (min < 0 || max < min) {
      throw new IllegalArgumentException("Invalid time window [" + min + ", " + max + "]");
    }
  }

  /**
   * Parses one window segment: {@code min,max,unit} or {@code name,min,max,unit}.
   *
   * @throws DeclParseException if the segment is malformed
   */
  public static TimeWindow parse(String segment, int lineNumber) {
    String[] parts = segment.trim().split("\\s*,\\s*");
    int offset;
    if (parts.length == 3) {
      offset = 0;
    } else if (parts.length == 4) {
      offset = 1; // leading activity name, ignored
    } else {
      throw new DeclParseException(lineNumber, "Time window '" + segment.trim()
          + "' must look like 'min,max,unit' or 'Activity,min,max,unit'");
    }
    long min = parseBound(parts[offset], segment, lineNumber);
    long max = parseBound(parts[offset + 1], segment, lineNumber);
    String unit = parts[offset + 2];
    if (!unit.equals("h")) {
      throw new DeclParseException(lineNumber, "Time unit '" + unit + "' is not supported yet (only 'h')");
    }
    if (max < min) {
      throw new DeclParseException(lineNumber, "Time window '" + segment.trim() + "' has max < min");
    }
    return new TimeWindow(min, max);
  }

  private static long parseBound(String value, String segment, int lineNumber) {
    try {
      long bound = Long.parseLong(value);
      if (bound < 0) {
        throw new DeclParseException(lineNumber, "Negative bound in time window '" + segment.trim() + "'");
      }
      return bound;
    } catch (NumberFormatException e) {
      throw new DeclParseException(lineNumber, "Bound '" + value + "' in time window '" + segment.trim()
          + "' is not a whole number (only whole hours are supported for now)");
    }
  }

  public boolean contains(long t) {
    return min <= t && t <= max;
  }

  @Override
  public String toString() {
    return "[" + min + "," + max + "] h";
  }
}
