package consistency.mitl;

/**
 * A time interval over the non-negative reals with integer bounds, e.g. {@code [2,5]}, {@code [0,4)},
 * {@code [3,inf)}.
 *
 * @param upper upper bound, or null for infinity (then {@code upperOpen} is ignored)
 */
public record Interval(long lower, boolean lowerOpen, Long upper, boolean upperOpen) {

  /** {@code [0, inf)}: no timing restriction. */
  public static final Interval ALL = new Interval(0, false, null, true);

  public Interval {
    if (lower < 0) {
      throw new IllegalArgumentException("negative lower bound " + lower);
    }
    if (upper != null && (upper < lower || (upper == lower && (lowerOpen || upperOpen)))) {
      throw new IllegalArgumentException("empty interval " + render(lower, lowerOpen, upper, upperOpen));
    }
    if (upper == null) {
      upperOpen = true;
    }
  }

  public static Interval closed(long lower, long upper) {
    return new Interval(lower, false, upper, false);
  }

  /** {@code [lower, upper)}. */
  public static Interval rightOpen(long lower, long upper) {
    return new Interval(lower, false, upper, true);
  }

  /** {@code [lower, inf)}. */
  public static Interval atLeast(long lower) {
    return new Interval(lower, false, null, true);
  }

  public boolean isAll() {
    return lower == 0 && !lowerOpen && upper == null;
  }

  public boolean isBounded() {
    return upper != null;
  }

  /** {@code [a,a]}: not allowed in MITL proper (only in MTL). */
  public boolean isPunctual() {
    return upper != null && upper == lower;
  }

  public boolean containsZero() {
    return lower == 0 && !lowerOpen;
  }

  /** The interval moved right by {@code d}. */
  public Interval shift(long d) {
    return new Interval(lower + d, lowerOpen, upper == null ? null : upper + d, upperOpen);
  }

  public boolean contains(Rational x) {
    int lo = x.compareTo(lower);
    if (lo < 0 || (lo == 0 && lowerOpen)) {
      return false;
    }
    if (upper == null) {
      return true;
    }
    int hi = x.compareTo(upper);
    return hi < 0 || (hi == 0 && !upperOpen);
  }

  @Override
  public String toString() {
    return render(lower, lowerOpen, upper, upperOpen);
  }

  private static String render(long lower, boolean lowerOpen, Long upper, boolean upperOpen) {
    return (lowerOpen ? "(" : "[") + lower + "," + (upper == null ? "inf)" : upper + (upperOpen ? ")" : "]"));
  }
}
