package consistency.grouping;

/** The input uses something this version cannot check yet (rather than silently ignoring it). */
public class UnsupportedFeatureException extends RuntimeException {

  public UnsupportedFeatureException(String message) {
    super(message);
  }
}
