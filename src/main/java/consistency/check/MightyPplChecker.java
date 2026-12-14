package consistency.check;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import consistency.mitl.Specification;
import consistency.mitl.export.MightyPplWriter;

/**
 * Complete satisfiability check with MightyPPL (MITL with past to timed automata, then its built-in
 * backward fixpoint emptiness check on finite timed words, {@code --fin}).
 *
 * <p>The command is given as a prefix, e.g. {@code mitppl} on Linux or
 * {@code wsl.exe -d Ubuntu-24.04 -- /home/me/mitl/MightyPPL/build/mitppl} on Windows. If the first
 * token is {@code wsl}/{@code wsl.exe}, the formula file path is translated to {@code /mnt/<drive>/...}.
 * If the command contains the token {@code {stdin}}, the formula is sent on standard input instead
 * and nothing is appended (for the Docker image in {@code tools/mightyppl}, e.g.
 * {@code docker run --rm -i declare-consistency/mightyppl {stdin}}).
 * MightyPPL gives a verdict but no witness trace.
 */
public final class MightyPplChecker implements ConsistencyChecker {

  static final String STDIN_TOKEN = "{stdin}";

  private final List<String> command;
  private final long timeoutSeconds;
  private final Path keepFormulaAt;

  /**
   * @param command command prefix (split on whitespace)
   * @param timeoutSeconds process timeout, 0 for none
   * @param keepFormulaAt where to write the formula file (kept), or null for a temporary file
   */
  public MightyPplChecker(String command, long timeoutSeconds, Path keepFormulaAt) {
    this.command = List.of(command.trim().split("\\s+"));
    this.timeoutSeconds = timeoutSeconds;
    this.keepFormulaAt = keepFormulaAt;
  }

  @Override
  public String name() {
    return "MightyPPL (complete, finite timed words)";
  }

  @Override
  public CheckResult check(Specification spec) {
    Path file = null;
    try {
      file = keepFormulaAt != null ? keepFormulaAt : Files.createTempFile("declare-consistency-", ".mitl");
      Files.writeString(file, MightyPplWriter.write(spec), StandardCharsets.UTF_8);

      List<String> cmd = new ArrayList<>(command);
      boolean stdinMode = cmd.remove(STDIN_TOKEN);
      if (!stdinMode) {
        cmd.add(viaWsl() ? toWslPath(file.toAbsolutePath()) : file.toAbsolutePath().toString());
        cmd.add("--fin");
      }

      Process process = new ProcessBuilder(cmd).redirectErrorStream(true).start();
      try (var stdin = process.getOutputStream()) {
        if (stdinMode) {
          stdin.write(Files.readAllBytes(file));
        }
      }
      CompletableFuture<String> output = CompletableFuture.supplyAsync(() -> readAll(process.getInputStream()));
      boolean finished = timeoutSeconds > 0 ? process.waitFor(timeoutSeconds, TimeUnit.SECONDS) : process.waitFor() >= 0;
      if (!finished) {
        process.destroyForcibly();
        return new CheckResult(CheckResult.Status.UNKNOWN, null, 0, "MightyPPL timed out after " + timeoutSeconds + " s");
      }
      return verdict(output.join(), process.exitValue());
    } catch (IOException e) {
      return new CheckResult(CheckResult.Status.UNKNOWN, null, 0, "cannot run MightyPPL (" + String.join(" ", command) + "): " + e.getMessage());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return new CheckResult(CheckResult.Status.UNKNOWN, null, 0, "interrupted");
    } finally {
      if (file != null && keepFormulaAt == null) {
        try {
          Files.deleteIfExists(file);
        } catch (IOException ignored) {
          // temporary file, best effort
        }
      }
    }
  }

  /** Reads the verdict line MightyPPL prints after its fixpoint computation (ANSI colours removed). */
  static CheckResult verdict(String rawOutput, int exitCode) {
    String out = rawOutput.replaceAll("\u001B\\[[0-9;]*m", "");
    if (out.contains("NOT SATISFIABLE (by finite timed words)")) {
      return new CheckResult(CheckResult.Status.INCONSISTENT, null, 0, "MightyPPL: not satisfiable by finite timed words");
    }
    if (out.contains("SATISFIABLE (by a finite timed word)")) {
      return new CheckResult(CheckResult.Status.CONSISTENT, null, 0, "MightyPPL: satisfiable by a finite timed word");
    }
    String tail = out.length() > 2000 ? out.substring(out.length() - 2000) : out;
    return new CheckResult(CheckResult.Status.UNKNOWN, null, 0,
        "MightyPPL gave no verdict (exit code " + exitCode + "):\n" + tail.strip());
  }

  private boolean viaWsl() {
    String exe = Path.of(command.get(0)).getFileName().toString().toLowerCase();
    return exe.equals("wsl") || exe.equals("wsl.exe");
  }

  /** {@code C:\Users\x\f.mitl -> /mnt/c/Users/x/f.mitl}. */
  static String toWslPath(Path windowsPath) {
    String p = windowsPath.toString().replace('\\', '/');
    if (p.length() >= 2 && p.charAt(1) == ':') {
      return "/mnt/" + Character.toLowerCase(p.charAt(0)) + p.substring(2);
    }
    return p;
  }

  private static String readAll(InputStream in) {
    try (in) {
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException e) {
      return "";
    }
  }
}
