package consistency.check;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;

import org.junit.jupiter.api.Test;

class MightyPplCheckerTest {

  @Test
  void readsVerdicts() {
    assertEquals(CheckResult.Status.CONSISTENT, MightyPplChecker.verdict(
        "...\n\n\u001B[32mSATISFIABLE (by a \u001B[1mfinite\u001B[22m timed word)\u001B[0m\n\nFixpoint took = 3[ms]", 0).status());
    assertEquals(CheckResult.Status.INCONSISTENT, MightyPplChecker.verdict(
        "\u001B[31mNOT SATISFIABLE (by \u001B[1mfinite\u001B[22m timed words)\u001B[0m", 0).status());
    assertEquals(CheckResult.Status.UNKNOWN, MightyPplChecker.verdict("line 1:3 mismatched input", 1).status());
  }

  @Test
  void translatesWindowsPathsForWsl() {
    assertEquals("/mnt/c/Users/x/f.mitl", MightyPplChecker.toWslPath(Path.of("C:\\Users\\x\\f.mitl")));
  }
}
