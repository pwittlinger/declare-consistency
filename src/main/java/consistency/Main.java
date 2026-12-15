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
import consistency.check.TimedWord;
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
import consistency.mitl.ControlFlow;
import consistency.mitl.Formulas;
import consistency.mitl.Interval;
import consistency.mitl.MitlPrinter;
import consistency.mitl.NamedFormula;
import consistency.mitl.Specification;
import consistency.mitl.export.MightyPplWriter;
import consistency.petrinet.NetAutomaton;
import consistency.petrinet.PetriNet;
import consistency.petrinet.PnmlParser;
import consistency.petrinet.ReachabilityGraph;
import consistency.structure.Letter;
import consistency.structure.StructuralAnalysis;
import consistency.structure.StructuralChecker;
import consistency.translation.MitlTranslator;

/**
 * Command line: checks whether a timed DECLARE model has at least one feasible execution given the
 * resource-dependent durations, and with a Petri net also whether one of them is a complete run of
 * the net.
 *
 * <p>Exit codes: 0 consistent, 1 inconsistent / no trace found within the bound / unknown,
 * 2 input error, 3 the back-ends contradict each other. With a Petri net: 0 if both checks find the
 * model consistent, 1 if the model alone is not, 4 if only the model with the net is not.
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
    options.addOption(Option.builder("p").longOpt("petri-net").hasArg().argName("file")
        .desc("Petri net (.pnml): also check the DECLARE model together with it").build());
    options.addOption(Option.builder("s").longOpt("structural")
        .desc("only check structural consistency: untimed, without windows, durations and resources").build());
    options.addOption(Option.builder().longOpt("max-nodes").hasArg().argName("n")
        .desc("BDD nodes a search of the structural check may use before it gives up (default "
            + StructuralChecker.DEFAULT_MAX_NODES + ")").build());
    options.addOption(Option.builder("k").longOpt("max-length").hasArg().argName("n")
        .desc("longest trace the bounded checker tries (default " + DEFAULT_MAX_LENGTH
            + "; with a Petri net, a gap counts as one event)").build());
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
        .desc("write the formula given to MightyPPL to a file (with a Petri net, the formula with the net"
            + " goes to the same name with -net before the extension)").build());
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
      Path netFile = cmd.hasOption("petri-net") ? path(cmd.getOptionValue("petri-net")) : null;
      PetriNet petriNet = null;
      if (netFile != null) {
        petriNet = PnmlParser.parse(netFile);
        petriNet.warnings().forEach(w -> err.println("warning: Petri net: " + w));
      }

      // 2. validate the assignment against the model (and the net)
      Path assignmentFile = null;
      ResourceAssignment assignment = null;
      if (!structuralOnly) {
        assignmentFile = path(cmd.getOptionValue("assignment"));
        assignment = ResourceAssignment.parse(assignmentFile);
        AssignmentValidator.Report report = AssignmentValidator.validate(model,
            petriNet == null ? List.of() : petriNet.activities(), assignment);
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
      MitlTranslator.Options translation = new MitlTranslator.Options(ignoreActivationWindows);
      Specification spec = structuralOnly ? null : MitlTranslator.translate(rules, assignment, translation);

      NetAutomaton net = null;
      StructuralAnalysis netStructure = null;
      Specification netSpec = null;
      if (petriNet != null) {
        net = NetAutomaton.of(ReachabilityGraph.of(petriNet, ReachabilityGraph.DEFAULT_MAX_MARKINGS),
            rules.activities(), model.activitiesInOrder(), assignment);
        if (!net.hasCompleteRun()) {
          err.println("warning: no run of the Petri net reaches a final marking");
        }
        netStructure = StructuralAnalysis.of(rules, net, nonEmpty, ignoreActivationWindows, maxNodes);
        netSpec = structuralOnly ? null : MitlTranslator.translate(rules, assignment, translation, net);
      }
      List<String> netActivities = net == null ? List.of() : net.netActivities();
      List<String> outsideNet = rules.unconstrainedActivities().stream().filter(a -> !netActivities.contains(a)).toList();

      if (!quiet) {
        out.println("DECLARE model: " + declFile + " (" + model.activities().size() + " activities, "
            + model.constraints().size() + " constraints)");
        if (assignmentFile != null) {
          out.println("Assignment:    " + assignmentFile);
        }
        if (netFile != null) {
          out.println("Petri net:     " + netFile + " (" + petriNet.places().size() + " places, "
              + petriNet.transitions().size() + " transitions)");
        }
        out.println();
        printRules(rules, out);
        printAnalysis(analysis, out);
        printStructure("Structural check", structure, rules.unconstrainedActivities(), false, out);
        if (spec != null) {
          printSpecification("MITL specification", spec, executable(rules.unconstrainedActivities(), assignment), out);
        }
        if (net != null) {
          printNet(net, assignment != null, netSpec == null, out);
          printStructure("Structural check with the Petri net", netStructure, outsideNet, true, out);
          if (netSpec != null) {
            printSpecification("MITL specification with the Petri net", netSpec, executable(outsideNet, assignment), out);
          }
        }
      }
      for (ActivationAnalysis.Chain c : analysis.unsatisfiableDemands()) {
        err.println("warning: the model is inconsistent: " + c.sourceLabel() + " demands " + c.demandedLabel()
            + ", which always activates " + c.group().label()
            + ", and no finite trace can contain such an activation (see the chain analysis)");
      }
      if (structuralOnly) {
        if (net == null) {
          return structuralResult("Result", structure.untimed(), false, nonEmpty, out);
        }
        return combine(structuralResult("Result (DECLARE model)", structure.untimed(), false, nonEmpty, out),
            structuralResult("Result (with the Petri net)", netStructure.untimed(), true, nonEmpty, out));
      }
      warnPunctual(spec, err);

      if (cmd.hasOption("emit-mitl")) {
        Path target = Path.of(cmd.getOptionValue("emit-mitl"));
        String text = specificationText("MITL specification", spec, executable(rules.unconstrainedActivities(), assignment));
        if (netSpec != null) {
          text += "\n" + specificationText("MITL specification with the Petri net", netSpec, executable(outsideNet, assignment));
        }
        Files.writeString(target, text, StandardCharsets.UTF_8);
        if (!quiet) {
          out.println("MITL specification written to " + target);
          out.println();
        }
      }
      Path mightyFile = cmd.hasOption("emit-mightyppl") ? Path.of(cmd.getOptionValue("emit-mightyppl")) : null;
      Path mightyNetFile = mightyFile == null || netSpec == null ? null : withSuffix(mightyFile, "-net");
      if (mightyFile != null) {
        // Written here too, so that they exist when no back-end runs.
        Files.writeString(mightyFile, MightyPplWriter.write(spec), StandardCharsets.UTF_8);
        if (mightyNetFile != null) {
          Files.writeString(mightyNetFile, MightyPplWriter.write(netSpec), StandardCharsets.UTF_8);
        }
      }

      // 4. check
      Backends backends = new Backends(backend, maxLength, timeout,
          cmd.getOptionValue("mightyppl-cmd", System.getenv().getOrDefault("MIGHTYPPL_CMD", "mitppl")),
          Long.parseLong(cmd.getOptionValue("mightyppl-timeout", "0")), quiet);
      boolean emptyTrace = !nonEmpty && rules.satisfiedByEmptyTrace();
      if (net == null) {
        return decide("Result", spec, structure, emptyTrace, false, backends, mightyFile, out, err);
      }
      int declare = decide("Result (DECLARE model)", spec, structure, emptyTrace, false, backends, mightyFile, out, err);
      if (!quiet) {
        out.println();
      }
      int withNet = decide("Result (with the Petri net)", netSpec, netStructure, emptyTrace && net.accepting(0), true,
          backends, mightyNetFile, out, err);
      return combine(declare, withNet);
    } catch (DeclParseException | UnsupportedFeatureException | IllegalArgumentException e) {
      err.println("error: " + e.getMessage());
      return 2;
    } catch (IOException e) {
      err.println("error: cannot read " + e.getMessage());
      return 2;
    }
  }

  /** What runs the timed check. */
  private record Backends(String backend, int maxLength, int timeoutMillis, String mightyCommand, long mightyTimeout,
      boolean quiet) {}

  /**
   * The timed result of one specification: from the structural check if that proves it
   * inconsistent, from the empty trace if that is allowed, otherwise from the back-ends.
   *
   * @param label e.g. {@code Result} or {@code Result (with the Petri net)}
   */
  private static int decide(String label, Specification spec, StructuralAnalysis structure, boolean emptyTrace,
      boolean withNet, Backends backends, Path mightyFile, PrintStream out, PrintStream err) {
    if (structure.provesTimedInconsistency()) {
      List<DeclareConstraint> conflict = structure.timedConflict().conflict();
      out.println(label + ": INCONSISTENT (" + (conflict.isEmpty()
          ? "no run of the Petri net reaches a final marking" + (spec.controlFlow() != null
              && spec.controlFlow().shortestAccepted() == 0 ? " with at least one event" : "")
          : "structural conflict" + (withNet ? " with the Petri net, " : ", ") + lines(conflict) + ": no "
              + (withNet ? "run of the net" : "trace") + " satisfies these constraints, even without their time windows")
          + ")");
      return 1;
    }
    if (emptyTrace) {
      out.println(label + ": CONSISTENT (the empty trace satisfies every constraint"
          + (withNet ? " and is a complete run of the net" : "") + "; use --non-empty to require events)");
      return 0;
    }
    CheckResult z3 = null;
    CheckResult mighty = null;
    if (!backends.backend().equals("mightyppl")) {
      z3 = runChecker(new Z3BoundedChecker(backends.maxLength(), backends.timeoutMillis()), spec, backends.quiet(), out);
    }
    if (!backends.backend().equals("z3")) {
      mighty = runChecker(new MightyPplChecker(backends.mightyCommand(), backends.mightyTimeout(), mightyFile), spec,
          backends.quiet(), out);
    }
    return report(label, spec, z3, mighty, out, err);
  }

  /**
   * The exit code of the two checks with a Petri net: 3 if back-ends contradict each other in
   * either, 1 if the DECLARE model alone is not shown consistent, 4 if only the combination is not,
   * 0 if both are consistent.
   */
  private static int combine(int declare, int withNet) {
    if (declare == 3 || withNet == 3) {
      return 3;
    }
    return declare != 0 ? 1 : withNet != 0 ? 4 : 0;
  }

  /** {@code dir/f.mitl -> dir/f-net.mitl}. */
  private static Path withSuffix(Path file, String suffix) {
    String name = file.getFileName().toString();
    int dot = name.lastIndexOf('.');
    String changed = dot > 0 ? name.substring(0, dot) + suffix + name.substring(dot) : name + suffix;
    return file.resolveSibling(changed);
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
  private static int report(String label, Specification spec, CheckResult z3, CheckResult mighty, PrintStream out,
      PrintStream err) {
    if (z3 != null && mighty != null) {
      boolean z3Found = z3.status() == CheckResult.Status.CONSISTENT;
      if (z3Found && mighty.status() == CheckResult.Status.INCONSISTENT) {
        err.println("error: back-ends disagree: Z3 found a (verified) witness, MightyPPL reports unsatisfiable");
        out.print(z3.witness().toTable());
        return 3;
      }
      if (z3Found) {
        printResult(label, z3, spec, out);
        if (mighty.status() == CheckResult.Status.CONSISTENT) {
          out.println("(confirmed by " + mighty.detail() + ")");
        }
        return 0;
      }
      if (mighty.status() == CheckResult.Status.UNKNOWN) {
        err.println("warning: " + mighty.detail());
        return printResult(label, z3, spec, out);
      }
      int code = printResult(label, mighty, spec, out);
      if (mighty.status() == CheckResult.Status.CONSISTENT) {
        out.println("(no witness: Z3 found none with up to " + z3.bound() + " events; increase --max-length to get one)");
      }
      return code;
    }
    return printResult(label, z3 != null ? z3 : mighty, spec, out);
  }

  /** With a Petri net, the witness is shown with each gap spelled out. */
  private static int printResult(String label, CheckResult result, Specification spec, PrintStream out) {
    switch (result.status()) {
      case CONSISTENT -> {
        TimedWord witness = result.witness();
        String detail = result.detail();
        if (witness != null && spec.controlFlow() != null) {
          TimedWord expanded = witness.expand(spec.controlFlow());
          if (expanded.length() != witness.length()) {
            detail += "; " + expanded.length() + " events once each gap is spelled out";
          }
          witness = expanded;
        }
        out.println(label + ": CONSISTENT (" + detail + ")");
        if (witness != null) {
          out.println("Witness trace:");
          out.print(witness.toTable());
        }
        return 0;
      }
      case INCONSISTENT -> {
        out.println(label + ": INCONSISTENT (" + result.detail() + ")");
        return 1;
      }
      case NO_TRACE_WITHIN_BOUND -> {
        out.println(label + ": NO FEASIBLE TRACE FOUND (" + result.detail()
            + "; longer traces were not checked, increase --max-length or use --backend mightyppl for a proof)");
        return 1;
      }
      default -> {
        out.println(label + ": UNKNOWN (" + result.detail() + ")");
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
   * @param heading e.g. {@code Structural check}
   * @param unconstrained the activities that no constraint mentions (outside the net); one letter
   *     stands for them
   * @param withNet whether the check includes the Petri net
   */
  static void printStructure(String heading, StructuralAnalysis s, List<String> unconstrained, boolean withNet,
      PrintStream out) {
    out.println(heading + " (untimed: windows, durations and resources dropped):");
    StructuralChecker.Result r = s.untimed();
    switch (r.status()) {
      case CONSISTENT -> {
        out.println(r.witness().isEmpty()
            ? "  consistent: the empty trace satisfies every constraint" + (withNet ? " and is a complete run of the net" : "")
                + " (use --non-empty to require events)"
            : "  consistent, a shortest " + (withNet ? "run" : "trace") + ": " + String.join(", ", r.trace()));
        r.witness().stream().map(Letter::activity).filter(unconstrained::contains).findFirst()
            .ifPresent(a -> out.println("  (" + otherActivityNote(a, unconstrained) + ")"));
      }
      case UNKNOWN -> out.println("  unknown: the search needed more BDD nodes than allowed (raise --max-nodes)");
      case INCONSISTENT -> {
        if (r.conflict().isEmpty()) {
          out.println("  inconsistent: no complete run of the Petri net exists (with at least one event, if --non-empty)");
          break;
        }
        out.println("  inconsistent, no " + (withNet ? "run of the Petri net" : "trace") + " satisfies these constraints ("
            + (r.minimal() ? "minimal: without any one of them the rest is consistent" + (withNet ? " with the net" : "")
                : "not shown to be minimal") + "):");
        printConstraints(r.conflict(), out);
        String model = withNet ? "the timed model with the net" : "the timed model";
        if (s.stricter().isEmpty()) {
          out.println(r.conflict().stream().anyMatch(c -> c.activationWindow() != null || c.targetWindow() != null)
              ? "  Their windows only add requirements, so " + model + " is inconsistent as well."
              : "  None of them has a window, so " + model + " is inconsistent as well.");
          break;
        }
        out.println("  Dropping the windows makes " + String.join(" and ", s.stricter().stream()
            .map(c -> c.label() + " (line " + c.lineNumber() + ")").toList()) + " stricter, so this conflict"
            + " does not carry over to " + model + ".");
        StructuralChecker.Result w = s.withoutStricter();
        switch (w.status()) {
          case CONSISTENT -> out.println("  Without every constraint that is stricter without its windows, the rest is"
              + " structurally consistent: only the temporal check can decide.");
          case UNKNOWN -> out.println("  Without every constraint that is stricter without its windows, the search"
              + " needed more BDD nodes than allowed (raise --max-nodes).");
          case INCONSISTENT -> {
            out.println("  Without every constraint that is stricter without its windows, these still conflict, and their"
                + " windows only add requirements, so " + model + " is inconsistent as well:");
            printConstraints(w.conflict(), out);
          }
        }
      }
    }
    out.println();
  }

  private static int structuralResult(String label, StructuralChecker.Result r, boolean withNet, boolean nonEmpty,
      PrintStream out) {
    switch (r.status()) {
      case CONSISTENT -> {
        out.println(label + ": STRUCTURALLY CONSISTENT (" + (r.witness().isEmpty()
            ? "the empty trace satisfies every constraint; use --non-empty to require events"
            : "e.g. " + String.join(", ", r.trace())) + ")");
        return 0;
      }
      case INCONSISTENT -> {
        out.println(label + ": STRUCTURALLY INCONSISTENT (" + (r.conflict().isEmpty()
            ? "no complete run of the Petri net" + (nonEmpty ? " with at least one event" : "")
            : "conflict: " + lines(r.conflict()) + (withNet ? " with the Petri net" : "")) + ")");
        return 1;
      }
      default -> {
        out.println(label + ": UNKNOWN (the structural check needed more BDD nodes than allowed; raise --max-nodes)");
        return 1;
      }
    }
  }

  private static void printConstraints(List<DeclareConstraint> constraints, PrintStream out) {
    for (DeclareConstraint c : constraints) {
      out.println("    line " + c.lineNumber() + ": " + c.text().strip());
    }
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

  /** Of the activities that no constraint mentions, those that have a duration, so they can occur. */
  private static List<String> executable(List<String> unconstrained, ResourceAssignment assignment) {
    return unconstrained.stream().filter(a -> !assignment.optionsFor(a).isEmpty()).toList();
  }

  /**
   * The net as an automaton: what it contains and, with {@code withSteps}, its steps ({@code timed}:
   * with the durations of the gaps).
   */
  private static void printNet(NetAutomaton net, boolean timed, boolean withSteps, PrintStream out) {
    out.println("Petri net " + net.netName() + " as an automaton (states are markings; a gap is a stretch of activities"
        + " that no constraint mentions):");
    out.println("  " + net.reachableMarkings() + " reachable markings, " + net.states() + " on a complete run"
        + (net.hasCompleteRun() ? "" : " (no run reaches a final marking)"));
    if (!net.hiddenActivities().isEmpty()) {
      out.println("  only in gaps: " + String.join(", ", net.hiddenActivities()));
    }
    if (!net.freeActivities().isEmpty()) {
      out.println("  not in the net, so they may occur anywhere: " + String.join(", ", net.freeActivities()));
    }
    List<String> finals = new java.util.ArrayList<>();
    for (int s = 0; s < net.states(); s++) {
      if (net.accepting(s)) {
        finals.add(net.stateLabel(s));
      }
    }
    out.println("  initial " + net.stateLabel(0) + ", final " + String.join(", ", finals));
    if (!withSteps) {
      out.println("  (its steps are listed with the MITL specification below)");
      out.println();
      return;
    }
    for (NetAutomaton.Step step : net.steps()) {
      String what = step.isGap()
          ? "gap" + (timed ? " " + step.gap().duration() + "h" : "") + " (" + String.join(", ",
              step.gap().firings().stream().map(NetAutomaton.Firing::activity).toList()) + ")"
          : step.activity();
      out.println("    " + net.stateLabel(step.from()) + " --" + what + "--> " + net.stateLabel(step.to()));
    }
    out.println();
  }

  /** E.g. {@code C stands for every activity that no constraint mentions (C, D)}. */
  private static String otherActivityNote(String name, List<String> unconstrained) {
    return unconstrained.size() == 1
        ? "no constraint mentions " + unconstrained.get(0) + ", so it may occur anywhere"
        : name + " stands for every activity that no constraint mentions (" + String.join(", ", unconstrained)
            + "), as no rule tells them apart";
  }

  private static void printSpecification(String heading, Specification spec, List<String> unconstrained,
      PrintStream out) {
    out.print(specificationText(heading, spec, unconstrained));
    out.println();
  }

  /**
   * @param heading e.g. {@code MITL specification}
   * @param unconstrained the activities that no constraint mentions (outside the net) and that have
   *     a duration; one event stands for them
   */
  static String specificationText(String heading, Specification spec, List<String> unconstrained) {
    StringBuilder sb = new StringBuilder();
    sb.append(heading).append(" (point-based, finite words, strict operators; time in hours)\n");
    sb.append("  alphabet (exactly one event per position):\n    ");
    sb.append(String.join(", ", spec.alphabet().stream().map(Object::toString).toList())).append('\n');
    spec.alphabet().stream().filter(e -> unconstrained.contains(e.activity())).findFirst()
        .ifPresent(e -> sb.append("    (").append(otherActivityNote(e.name(), unconstrained))
            .append(unconstrained.size() > 1 ? "; this one has the shortest duration" : "").append(")\n"));
    if (spec.alphabet().stream().anyMatch(e -> e.activity().equals(MitlTranslator.GAP))) {
      sb.append("    (gap_<d>h: a stretch of the net's activities that no constraint mentions, at least d hours long)\n");
    }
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
    ControlFlow cf = spec.controlFlow();
    if (cf != null) {
      List<String> finals = new java.util.ArrayList<>();
      for (int state = 0; state < cf.states(); state++) {
        if (cf.accepting()[state]) {
          finals.add(cf.stateLabels().get(state));
        }
      }
      sb.append("  Petri net (an automaton the events follow; states are markings, initial ").append(cf.stateLabels().get(0))
          .append(", final ").append(String.join(", ", finals)).append("):\n");
      for (ControlFlow.Edge e : cf.edges()) {
        sb.append("    ").append(cf.stateLabels().get(e.from())).append(" --").append(e.label()).append("--> ")
            .append(cf.stateLabels().get(e.to())).append("\n");
      }
      if (!cf.freeEvents().isEmpty()) {
        sb.append("    in every state: ").append(String.join(", ", cf.freeEvents())).append("\n");
      }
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
