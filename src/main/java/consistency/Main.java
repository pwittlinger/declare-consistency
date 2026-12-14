package consistency;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.apache.commons.cli.CommandLine;
import org.apache.commons.cli.DefaultParser;
import org.apache.commons.cli.HelpFormatter;
import org.apache.commons.cli.Option;
import org.apache.commons.cli.Options;
import org.apache.commons.cli.ParseException;

import consistency.assignment.AssignmentValidator;
import consistency.assignment.ResourceAssignment;
import consistency.check.CheckResult;
import consistency.check.ConsistencyChecker;
import consistency.check.MightyPplChecker;
import consistency.check.Z3BoundedChecker;
import consistency.declare.DeclParseException;
import consistency.declare.DeclParser;
import consistency.declare.DeclareConstraint;
import consistency.declare.DeclareModel;
import consistency.grouping.ActivationAnalysis;
import consistency.grouping.ActivationGroup;
import consistency.grouping.RuleSet;
import consistency.grouping.TimedRule;
import consistency.grouping.UnaryRule;
import consistency.grouping.UnsupportedFeatureException;
import consistency.mitl.Formulas;
import consistency.mitl.Interval;
import consistency.mitl.MitlPrinter;
import consistency.mitl.NamedFormula;
import consistency.mitl.Specification;
import consistency.mitl.export.MightyPplWriter;
import consistency.structure.Letter;
import consistency.structure.StructuralAnalysis;
import consistency.structure.StructuralChecker;
import consistency.translation.MitlTranslator;

/**
 * Command line: checks whether a timed DECLARE model has at least one feasible execution given the
 * resource-dependent durations.
 *
 * <p>Exit codes: 0 consistent, 1 inconsistent / no trace found within the bound / unknown,
 * 2 input error, 3 the back-ends contradict each other.
 */
public final class Main {

  private static final int DEFAULT_MAX_LENGTH = 15;

  private Main() {}

  public static void main(String[] args) {
    System.exit(run(args, System.out, System.err));
  }

  static int run(String[] args, PrintStream out, PrintStream err) {
    Options options = new Options();
    options.addOption(Option.builder("d").longOpt("declare").hasArg().argName("file").required()
        .desc("DECLARE model (.decl)").build());
    options.addOption(Option.builder("a").longOpt("assignment").hasArg().argName("file")
        .desc("resource assignment (.json); required unless --structural").build());
    options.addOption(Option.builder("s").longOpt("structural")
        .desc("only check structural consistency: untimed, without windows, durations and resources").build());
    options.addOption(Option.builder().longOpt("max-nodes").hasArg().argName("n")
        .desc("BDD nodes a search of the structural check may use before it gives up (default "
            + StructuralChecker.DEFAULT_MAX_NODES + ")").build());
    options.addOption(Option.builder("k").longOpt("max-length").hasArg().argName("n")
        .desc("longest trace the bounded checker tries (default " + DEFAULT_MAX_LENGTH + ")").build());
    options.addOption(Option.builder().longOpt("timeout").hasArg().argName("ms")
        .desc("Z3 timeout per trace length in milliseconds (default none)").build());
    options.addOption(Option.builder("b").longOpt("backend").hasArg().argName("z3|mightyppl|both")
        .desc("checker back-end (default z3)").build());
    options.addOption(Option.builder().longOpt("mightyppl-cmd").hasArg().argName("command")
        .desc("command prefix to run MightyPPL (default: $MIGHTYPPL_CMD, else 'mitppl'), e.g. "
            + "'wsl.exe -d Ubuntu-24.04 -- /home/me/mitl/MightyPPL/build/mitppl'").build());
    options.addOption(Option.builder().longOpt("mightyppl-timeout").hasArg().argName("s")
        .desc("MightyPPL timeout in seconds (default none)").build());
    options.addOption(Option.builder().longOpt("emit-mightyppl").hasArg().argName("file")
        .desc("write the formula given to MightyPPL to a file").build());
    options.addOption(Option.builder().longOpt("ignore-activation-windows")
        .desc("drop absolute activation windows (and unary windows)").build());
    options.addOption(Option.builder().longOpt("non-empty")
        .desc("require at least one event (the empty trace does not count)").build());
    options.addOption(Option.builder().longOpt("emit-mitl").hasArg().argName("file")
        .desc("write the MITL specification to a file").build());
    options.addOption(Option.builder("q").longOpt("quiet")
        .desc("print only warnings and the result").build());
    options.addOption(Option.builder("h").longOpt("help").desc("show this help").build());

    if (List.of(args).contains("-h") || List.of(args).contains("--help")) {
      new HelpFormatter().printHelp("declare-consistency", options, true);
      return 0;
    }

    CommandLine cmd;
    try {
      cmd = new DefaultParser().parse(options, args);
    } catch (ParseException e) {
      err.println(e.getMessage());
      new HelpFormatter().printHelp("declare-consistency", options, true);
      return 2;
    }

    try {
      Path declFile = path(cmd.getOptionValue("declare"));
      boolean structuralOnly = cmd.hasOption("structural");
      if (!structuralOnly && !cmd.hasOption("assignment")) {
        err.println("error: missing option -a/--assignment (not needed with --structural)");
        return 2;
      }
      int maxLength = Integer.parseInt(cmd.getOptionValue("max-length", String.valueOf(DEFAULT_MAX_LENGTH)));
      int timeout = Integer.parseInt(cmd.getOptionValue("timeout", "0"));
      int maxNodes = Integer.parseInt(cmd.getOptionValue("max-nodes", String.valueOf(StructuralChecker.DEFAULT_MAX_NODES)));
      boolean quiet = cmd.hasOption("quiet");
      boolean nonEmpty = cmd.hasOption("non-empty");
      boolean ignoreActivationWindows = cmd.hasOption("ignore-activation-windows");
      String backend = cmd.getOptionValue("backend", "z3").toLowerCase();
      if (!List.of("z3", "mightyppl", "both").contains(backend)) {
        err.println("error: unknown back-end '" + backend + "' (z3, mightyppl or both)");
        return 2;
      }

      // 1. parse
      DeclareModel model = DeclParser.parse(declFile);
      model.warnings().forEach(w -> err.println("warning: " + w));

      // 2. validate the assignment against the model
      Path assignmentFile = null;
      ResourceAssignment assignment = null;
      if (!structuralOnly) {
        assignmentFile = path(cmd.getOptionValue("assignment"));
        assignment = ResourceAssignment.parse(assignmentFile);
        AssignmentValidator.Report report = AssignmentValidator.validate(model, assignment);
        report.warnings().forEach(w -> err.println("warning: " + w));
        if (!quiet) {
          report.infos().forEach(i -> out.println("info: " + i));
        }
        if (!report.ok()) {
          report.errors().forEach(e -> err.println("error: " + e));
          return 2;
        }
      }

      // 3. group by activation (activity and data condition), analyse, check the structure, translate
      RuleSet rules = RuleSet.of(model);
      rules.warnings().forEach(w -> err.println("warning: " + w));
      ActivationAnalysis analysis = ActivationAnalysis.of(rules);
      StructuralAnalysis structure = StructuralAnalysis.of(rules, nonEmpty, ignoreActivationWindows, maxNodes);
      Specification spec = structuralOnly ? null
          : MitlTranslator.translate(rules, assignment, new MitlTranslator.Options(ignoreActivationWindows));

      if (!quiet) {
        out.println("DECLARE model: " + declFile + " (" + model.activities().size() + " activities, "
            + model.constraints().size() + " constraints)");
        if (assignmentFile != null) {
          out.println("Assignment:    " + assignmentFile);
        }
        out.println();
        printRules(rules, out);
        printAnalysis(analysis, out);
        printStructure(structure, rules.unconstrainedActivities(), out);
        if (spec != null) {
          printSpecification(spec, executable(rules, assignment), out);
        }
      }
      for (ActivationAnalysis.Chain c : analysis.unsatisfiableDemands()) {
        err.println("warning: the model is inconsistent: " + c.sourceLabel() + " demands " + c.demandedLabel()
            + ", which always activates " + c.group().label()
            + ", and no finite trace can contain such an activation (see the chain analysis)");
      }
      if (structuralOnly) {
        return structuralResult(structure.untimed(), out);
      }
      warnPunctual(spec, err);

      if (cmd.hasOption("emit-mitl")) {
        Path target = Path.of(cmd.getOptionValue("emit-mitl"));
        Files.writeString(target, specificationText(spec, executable(rules, assignment)), StandardCharsets.UTF_8);
        if (!quiet) {
          out.println("MITL specification written to " + target);
          out.println();
        }
      }
      Path mightyFile = cmd.hasOption("emit-mightyppl") ? Path.of(cmd.getOptionValue("emit-mightyppl")) : null;
      if (mightyFile != null) {
        // Written here too, so that it exists when no back-end runs.
        Files.writeString(mightyFile, MightyPplWriter.write(spec), StandardCharsets.UTF_8);
      }

      // 4. check
      if (structure.provesTimedInconsistency()) {
        out.println("Result: INCONSISTENT (structural conflict, " + lines(structure.timedConflict().conflict())
            + ": no trace satisfies these constraints, even without their time windows)");
        return 1;
      }
      if (!nonEmpty && rules.satisfiedByEmptyTrace()) {
        out.println("Result: CONSISTENT (the empty trace satisfies every constraint; use --non-empty to require events)");
        return 0;
      }
      String mightyCmd = cmd.getOptionValue("mightyppl-cmd",
          System.getenv().getOrDefault("MIGHTYPPL_CMD", "mitppl"));
      long mightyTimeout = Long.parseLong(cmd.getOptionValue("mightyppl-timeout", "0"));

      CheckResult z3 = null;
      CheckResult mighty = null;
      if (!backend.equals("mightyppl")) {
        z3 = runChecker(new Z3BoundedChecker(maxLength, timeout), spec, quiet, out);
      }
      if (!backend.equals("z3")) {
        mighty = runChecker(new MightyPplChecker(mightyCmd, mightyTimeout, mightyFile), spec, quiet, out);
      }
      return report(z3, mighty, out, err);
    } catch (DeclParseException | UnsupportedFeatureException | IllegalArgumentException e) {
      err.println("error: " + e.getMessage());
      return 2;
    } catch (IOException e) {
      err.println("error: cannot read " + e.getMessage());
      return 2;
    }
  }

  private static CheckResult runChecker(ConsistencyChecker checker, Specification spec, boolean quiet, PrintStream out) {
    if (!quiet) {
      out.println("Checking with " + checker.name() + " ...");
    }
    long start = System.nanoTime();
    CheckResult result = checker.check(spec);
    if (!quiet) {
      out.printf("  %s: %s (%d ms)%n", checker.name(), result.status(), (System.nanoTime() - start) / 1_000_000);
    }
    return result;
  }

  /**
   * Combines the back-end results. Exit code 0 consistent, 1 inconsistent / not found / unknown,
   * 3 the back-ends contradict each other.
   */
  private static int report(CheckResult z3, CheckResult mighty, PrintStream out, PrintStream err) {
    if (z3 != null && mighty != null) {
      boolean z3Found = z3.status() == CheckResult.Status.CONSISTENT;
      if (z3Found && mighty.status() == CheckResult.Status.INCONSISTENT) {
        err.println("error: back-ends disagree: Z3 found a (verified) witness, MightyPPL reports unsatisfiable");
        out.print(z3.witness().toTable());
        return 3;
      }
      if (z3Found) {
        printResult(z3, out);
        if (mighty.status() == CheckResult.Status.CONSISTENT) {
          out.println("(confirmed by " + mighty.detail() + ")");
        }
        return 0;
      }
      if (mighty.status() == CheckResult.Status.UNKNOWN) {
        err.println("warning: " + mighty.detail());
        return printResult(z3, out);
      }
      int code = printResult(mighty, out);
      if (mighty.status() == CheckResult.Status.CONSISTENT) {
        out.println("(no witness: Z3 found none with up to " + z3.bound() + " events; increase --max-length to get one)");
      }
      return code;
    }
    return printResult(z3 != null ? z3 : mighty, out);
  }

  private static int printResult(CheckResult result, PrintStream out) {
    switch (result.status()) {
      case CONSISTENT -> {
        out.println("Result: CONSISTENT (" + result.detail() + ")");
        if (result.witness() != null) {
          out.println("Witness trace:");
          out.print(result.witness().toTable());
        }
        return 0;
      }
      case INCONSISTENT -> {
        out.println("Result: INCONSISTENT (" + result.detail() + ")");
        return 1;
      }
      case NO_TRACE_WITHIN_BOUND -> {
        out.println("Result: NO FEASIBLE TRACE FOUND (" + result.detail()
            + "; longer traces were not checked, increase --max-length or use --backend mightyppl for a proof)");
        return 1;
      }
      default -> {
        out.println("Result: UNKNOWN (" + result.detail() + ")");
        return 1;
      }
    }
  }

  /** Accepts the {@code @path} form used in chat-style references. */
  private static Path path(String value) {
    Path p = Path.of(value);
    if (value.startsWith("@") && !Files.exists(p)) {
      p = Path.of(value.substring(1));
    }
    return p;
  }

  private static void printRules(RuleSet rules, PrintStream out) {
    out.println("Activation groups (activation activity [activation condition]):");
    if (rules.groups().isEmpty()) {
      out.println("  (none)");
    }
    for (ActivationGroup g : rules.groups()) {
      out.println("  " + g.label() + "  -> targets " + g.targets());
      for (TimedRule r : g.rules()) {
        out.println("      " + r);
      }
    }
    out.println("Unary constraints:");
    if (rules.unaryRules().isEmpty()) {
      out.println("  (none)");
    }
    for (UnaryRule u : rules.unaryRules()) {
      out.println("  " + u);
    }
    out.println();
  }

  static void printAnalysis(ActivationAnalysis analysis, PrintStream out) {
    if (!analysis.sharedActivations().isEmpty()) {
      out.println("Activities with activation conditions:");
      for (ActivationAnalysis.SharedActivation s : analysis.sharedActivations()) {
        out.println("  " + s.activity() + ": " + s.groups().size() + " activation group" + (s.groups().size() == 1 ? "" : "s"));
        for (ActivationAnalysis.GroupPair p : s.pairs()) {
          String a = "[" + p.first().conditionText() + "]";
          String b = "[" + p.second().conditionText() + "]";
          out.println("    " + switch (p.relation()) {
            case EXCLUSIVE -> a + " and " + b + " exclude each other: no " + s.activity() + " event activates both";
            case FIRST_IMPLIES_SECOND -> a + " implies " + b + ": every event activating the first also activates the second";
            case SECOND_IMPLIES_FIRST -> b + " implies " + a + ": every event activating the first also activates the second";
            case OVERLAPPING -> a + " and " + b + " overlap: an event can activate either one or both";
          });
        }
        out.println("    one " + s.activity() + " event activates (example values):");
        int width = s.combinations().stream().mapToInt(c -> combinationText(c).length()).max().orElse(0);
        for (ActivationAnalysis.Combination c : s.combinations()) {
          out.printf("      %-" + width + "s   %s%n", combinationText(c), c.example().exampleText());
        }
      }
      out.println();
    }

    out.println("Chained constraints (an event a constraint demands is an activation of a group):");
    if (analysis.chains().isEmpty()) {
      out.println("  (none)");
    }
    List<String> left = analysis.chains().stream().map(c -> c.sourceLabel() + " demands " + c.demandedLabel()
        + switch (c.direction()) {
          case FUTURE -> " later";
          case PAST -> " earlier";
          case ANY -> "";
        }).toList();
    int width = left.stream().mapToInt(String::length).max().orElse(0);
    for (int i = 0; i < left.size(); i++) {
      ActivationAnalysis.Chain c = analysis.chains().get(i);
      out.printf("  %-" + width + "s : %s%n", left.get(i), switch (c.strength()) {
        case ALWAYS -> "always activates " + c.group().label();
        case POSSIBLY -> "possibly activates " + c.group().label() + " (depends on its values)";
        case NEVER -> "never activates " + c.group().label() + " (the conditions exclude each other)";
      });
    }
    for (ActivationAnalysis.EndlessChain e : analysis.endlessChains()) {
      out.println("  endless chain: " + String.join(" -> ", e.groups().stream().map(ActivationGroup::label).toList())
          + " -> ... (each demands " + (e.direction() == ActivationAnalysis.Direction.FUTURE ? "a later" : "an earlier")
          + " event that activates the next): no finite trace contains such an activation");
    }
    for (ActivationGroup g : analysis.blockedGroups()) {
      out.println("  blocked: " + g.label() + " always demands an event that no finite trace can contain,"
          + " so no finite trace contains such an activation either");
    }
    out.println();
  }

  /**
   * @param unconstrained the activities that no constraint mentions; one letter stands for them
   */
  static void printStructure(StructuralAnalysis s, List<String> unconstrained, PrintStream out) {
    out.println("Structural check (untimed: windows, durations and resources dropped):");
    StructuralChecker.Result r = s.untimed();
    switch (r.status()) {
      case CONSISTENT -> {
        out.println(r.witness().isEmpty()
            ? "  consistent: the empty trace satisfies every constraint (use --non-empty to require events)"
            : "  consistent, a shortest trace: " + trace(r.witness()));
        r.witness().stream().map(Letter::activity).filter(unconstrained::contains).findFirst()
            .ifPresent(a -> out.println("  (" + otherActivityNote(a, unconstrained) + ")"));
      }
      case UNKNOWN -> out.println("  unknown: the search needed more BDD nodes than allowed (raise --max-nodes)");
      case INCONSISTENT -> {
        out.println("  inconsistent, no trace satisfies these constraints together ("
            + (r.minimal() ? "minimal: without any one of them the rest is consistent" : "not shown to be minimal") + "):");
        printConstraints(r.conflict(), out);
        if (s.stricter().isEmpty()) {
          out.println(r.conflict().stream().anyMatch(c -> c.activationWindow() != null || c.targetWindow() != null)
              ? "  Their windows only add requirements, so the timed model is inconsistent as well."
              : "  None of them has a window, so the timed model is inconsistent as well.");
          break;
        }
        out.println("  Dropping the windows makes " + String.join(" and ", s.stricter().stream()
            .map(c -> c.label() + " (line " + c.lineNumber() + ")").toList()) + " stricter, so this conflict"
            + " does not carry over to the timed model.");
        StructuralChecker.Result w = s.withoutStricter();
        switch (w.status()) {
          case CONSISTENT -> out.println("  Without every constraint that is stricter without its windows, the rest is"
              + " structurally consistent: only the temporal check can decide.");
          case UNKNOWN -> out.println("  Without every constraint that is stricter without its windows, the search"
              + " needed more BDD nodes than allowed (raise --max-nodes).");
          case INCONSISTENT -> {
            out.println("  Without every constraint that is stricter without its windows, these still conflict, and their"
                + " windows only add requirements, so the timed model is inconsistent as well:");
            printConstraints(w.conflict(), out);
          }
        }
      }
    }
    out.println();
  }

  private static int structuralResult(StructuralChecker.Result r, PrintStream out) {
    switch (r.status()) {
      case CONSISTENT -> {
        out.println("Result: STRUCTURALLY CONSISTENT (" + (r.witness().isEmpty()
            ? "the empty trace satisfies every constraint; use --non-empty to require events"
            : "e.g. " + trace(r.witness())) + ")");
        return 0;
      }
      case INCONSISTENT -> {
        out.println("Result: STRUCTURALLY INCONSISTENT (conflict: " + lines(r.conflict()) + ")");
        return 1;
      }
      default -> {
        out.println("Result: UNKNOWN (the structural check needed more BDD nodes than allowed; raise --max-nodes)");
        return 1;
      }
    }
  }

  private static void printConstraints(List<DeclareConstraint> constraints, PrintStream out) {
    for (DeclareConstraint c : constraints) {
      out.println("    line " + c.lineNumber() + ": " + c.text().strip());
    }
  }

  private static String trace(List<Letter> word) {
    return String.join(", ", word.stream().map(Letter::label).toList());
  }

  /** E.g. {@code line 3} or {@code lines 3, 4}. */
  private static String lines(List<DeclareConstraint> constraints) {
    return (constraints.size() == 1 ? "line " : "lines ")
        + String.join(", ", constraints.stream().map(c -> String.valueOf(c.lineNumber())).toList());
  }

  private static String combinationText(ActivationAnalysis.Combination c) {
    return c.groups().isEmpty() ? "no group"
        : String.join(" ", c.groups().stream().map(g -> "[" + g.conditionText() + "]").toList());
  }

  /** The activities that no constraint mentions and that have a duration, so they can occur. */
  private static List<String> executable(RuleSet rules, ResourceAssignment assignment) {
    return rules.unconstrainedActivities().stream().filter(a -> !assignment.optionsFor(a).isEmpty()).toList();
  }

  /** E.g. {@code C stands for every activity that no constraint mentions (C, D)}. */
  private static String otherActivityNote(String name, List<String> unconstrained) {
    return unconstrained.size() == 1
        ? "no constraint mentions " + unconstrained.get(0) + ", so it may occur anywhere"
        : name + " stands for every activity that no constraint mentions (" + String.join(", ", unconstrained)
            + "), as no rule tells them apart";
  }

  private static void printSpecification(Specification spec, List<String> unconstrained, PrintStream out) {
    out.print(specificationText(spec, unconstrained));
    out.println();
  }

  /**
   * @param unconstrained the activities that no constraint mentions and that have a duration; one
   *     event stands for them
   */
  static String specificationText(Specification spec, List<String> unconstrained) {
    StringBuilder sb = new StringBuilder();
    sb.append("MITL specification (point-based, finite words, strict operators; time in hours)\n");
    sb.append("  alphabet (exactly one event per position):\n    ");
    sb.append(String.join(", ", spec.alphabet().stream().map(Object::toString).toList())).append('\n');
    spec.alphabet().stream().filter(e -> unconstrained.contains(e.activity())).findFirst()
        .ifPresent(e -> sb.append("    (").append(otherActivityNote(e.name(), unconstrained))
            .append(unconstrained.size() > 1 ? "; this one has the shortest duration" : "").append(")\n"));
    sb.append("  initially (at position 0):\n");
    if (spec.initial().isEmpty()) {
      sb.append("    (none)\n");
    }
    for (NamedFormula f : spec.initial()) {
      sb.append("    ").append(f.label()).append(":\n      ").append(MitlPrinter.print(f.formula())).append('\n');
    }
    sb.append("  always (at every position):\n");
    for (NamedFormula f : spec.invariants()) {
      sb.append("    ").append(f.label()).append(":\n      ").append(MitlPrinter.print(f.formula())).append('\n');
    }
    return sb.toString();
  }

  private static void warnPunctual(Specification spec, PrintStream err) {
    List<NamedFormula> all = new java.util.ArrayList<>(spec.initial());
    all.addAll(spec.invariants());
    for (NamedFormula f : all) {
      for (Interval i : Formulas.intervals(f.formula())) {
        if (i.isPunctual()) {
          err.println("warning: punctual interval " + i + " in '" + f.label()
              + "' is outside MITL (fine for the Z3 back-end, not for MITL-only tools)");
          break;
        }
      }
    }
  }
}
