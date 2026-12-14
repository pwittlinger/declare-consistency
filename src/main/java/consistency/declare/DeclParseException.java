package consistency.declare;

/** A malformed or inconsistent line in a .decl file. */
public class DeclParseException extends RuntimeException {

  private final int lineNumber;

  public DeclParseException(int lineNumber, String message) {
    super(lineNumber > 0 ? "line " + lineNumber + ": " + message : message);
    this.lineNumber = lineNumber;
  }

  public int lineNumber() {
    return lineNumber;
  }
}
