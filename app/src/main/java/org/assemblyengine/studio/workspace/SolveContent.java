package org.assemblyengine.studio.workspace;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.contracts.EngineFinding;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic;
import org.assemblyengine.studio.lsp.SolveStanding;
import org.assemblyengine.studio.serve.JobClient.Pending;
import org.assemblyengine.studio.serve.JobClient.PendingSolve;
import org.assemblyengine.studio.workspace.command.SavedInputFailure;
import org.assemblyengine.studio.workspace.extension.ExtensionJobs;
import org.assemblyengine.studio.workspace.inspector.FindingCopy;
import org.assemblyengine.studio.workspace.site.EngineReadiness;
import org.jspecify.annotations.Nullable;

/// What the solve preview says about one solve, read from the engine as it stands.
///
/// @param title the heading, such as "Solve grade"
/// @param note what starting the solve does
/// @param rows the elements, in the order shown
/// @param findings what the engine would refuse the solve with, shown after the elements
/// @param empty what stands in for the elements when there are none and no findings
/// @param command the command line form of the solve, blank when the element has no name yet, or
///   null for a job the command line can't start
/// @param unavailable why the solve can't start now, or null
/// @param run what the button that starts it says
record SolveContent(
    String title,
    String note,
    List<Row> rows,
    List<EngineFinding> findings,
    String empty,
    @Nullable String command,
    @Nullable String unavailable,
    String run) {
  private static final String SOLVE = "Solve";

  /// One element and why it waits for a solve.
  ///
  /// @param element the element's name
  /// @param reason why it waits, or null when the engine gives no reason
  /// @param detail the engine's own message, or null
  /// @param waiting whether it waits only because another element does
  /// @param problem what keeps a run from solving it, or null
  record Row(
      String element,
      @Nullable String reason,
      @Nullable String detail,
      boolean waiting,
      @Nullable String problem,
      boolean field) {
    Row(
        String element,
        @Nullable String reason,
        @Nullable String detail,
        boolean waiting,
        @Nullable String problem) {
      this(element, reason, detail, waiting, problem, false);
    }

    /// A label and what was given for it, as a survey's lines are. In a field the label stays and
    /// the value gives way, where in any other line the element's name does.
    static Row field(String label, String value) {
      return new Row(label, value, null, false, null, true);
    }

    /// A late explanation of why an element needs solving leaves the run unchanged. A survey field
    /// uses the same slot for an input to the run.
    boolean sameRunAs(Row other) {
      return element.equals(other.element)
          && waiting == other.waiting
          && Objects.equals(problem, other.problem)
          && field == other.field
          && (!field || Objects.equals(reason, other.reason));
    }
  }

  private static final String EVERYTHING = "Solve everything out of date";
  private static final String REVIEW =
      "Nothing in the site changes until you accept the results in Review.";
  private static final String NONE_PENDING = "The engine names no element that needs a solve.";
  private static final String REFUSED = "The engine would refuse this solve.";
  private static final String ERRORS = "The design has errors to fix.";
  private static final String UNCHECKED = "The design could not be checked.";

  SolveContent {
    rows = List.copyOf(rows);
    findings = List.copyOf(findings);
  }

  boolean sameRunAs(SolveContent other) {
    if (!title.equals(other.title)
        || !findings.equals(other.findings)
        || !Objects.equals(command, other.command)
        || !run.equals(other.run)
        || !Objects.equals(unavailable, other.unavailable)
        || rows.size() != other.rows.size()) return false;
    for (int i = 0; i < rows.size(); i++) {
      if (!rows.get(i).sameRunAs(other.rows.get(i))) return false;
    }
    return true;
  }

  /// A solve's content.
  SolveContent(
      String title,
      String note,
      List<Row> rows,
      List<EngineFinding> findings,
      String empty,
      @Nullable String command,
      @Nullable String unavailable) {
    this(title, note, rows, findings, empty, command, unavailable, SOLVE);
  }

  /// A module's survey: the box it reads, what it is given and where its elements go. The command
  /// line has no survey, so there is no command to show.
  static SolveContent survey(ExtensionJobs.Survey survey) {
    var rows = new ArrayList<Row>();
    var min = survey.box().min();
    var max = survey.box().max();
    rows.add(
        Row.field(
            "Box",
            size(min.x(), max.x())
                + " × "
                + size(min.y(), max.y())
                + " × "
                + size(min.z(), max.z())
                + " blocks"));
    rows.add(Row.field("From", at(min)));
    rows.add(Row.field("To", at(max)));
    survey.settings().forEach((setting, value) -> rows.add(Row.field(setting, value)));
    rows.add(Row.field("New elements", survey.path()));
    return new SolveContent(
        "Run " + survey.name(),
        "Studio saves changed design files first. Nothing else changes until you accept what the"
            + " survey proposes.",
        rows,
        List.of(),
        "",
        null,
        survey.unavailable(),
        "Run survey");
  }

  /// The blocks from one corner to the other on an axis, both counted.
  private static long size(long min, long max) {
    return max - min + 1;
  }

  private static String at(Jobs.Cell cell) {
    return "X " + cell.x() + ", Y " + cell.y() + ", Z " + cell.z();
  }

  /// The solve of everything out of date. The elements are the ones the engine says a run would
  /// solve, in its order. An engine too old to say so leaves the order of its findings. Without a
  /// connected engine there is nothing to ask, and the solve waits. It waits too for a design the
  /// engine could not bind, which shows the errors instead of any elements, and for a world
  /// snapshot or block list the engine named as one it can't use. A stopped check shows no elements
  /// and blocks nothing, since the command line sets the check no time limit.
  ///
  /// @param order the engine's answer, read only while it is connected
  static SolveContent outOfDate(
      LanguageServer lsp,
      Supplier<SolveOrder.Answer> order,
      String command,
      @Nullable String unavailable) {
    if (!EngineReadiness.accepts(lsp.state()))
      return unlisted(
          "Studio can’t list the elements until the engine is connected.",
          command,
          "The engine isn’t connected.");
    var rejected = lsp.savedInputFailure().map(SavedInputFailure::decode);
    // A run can't load an input the engine named. The same field also holds a timeout, after which
    // it may.
    var blocked =
        unavailable != null
            ? unavailable
            : rejected
                .filter(failure -> failure.input() != null)
                .map(SavedInputFailure::savedHeadline)
                .orElse(null);
    return switch (order.get()) {
      case SolveOrder.Answer.Checking() ->
          unlisted("Waiting for the engine to check the design…", command, blocked);
      case SolveOrder.Answer.Asking() ->
          unlisted("Asking the engine for the solve order…", command, blocked);
      case SolveOrder.Answer.NotCurrent() -> notCurrent(lsp, command, blocked);
      case SolveOrder.Answer.Stopped(var why) ->
          unlisted(why + " Studio can’t list the elements until then.", command, blocked);
      case SolveOrder.Answer.Failed(var why) -> unlisted(why, command, blocked);
      case SolveOrder.Answer.Unsupported() -> fromFindings(lsp, command, blocked);
      case SolveOrder.Answer.Listed(var pending) ->
          listed(pending, rejected.map(SavedInputFailure::savedHeadline), command, blocked);
    };
  }

  /// The errors that keep the design from being bound, shown where the elements would be.
  private static SolveContent notCurrent(
      LanguageServer lsp, String command, @Nullable String unavailable) {
    var errors =
        lsp.diagnostics().stream()
            .filter(SolveStanding::refusesSolve)
            .map(SolveContent::finding)
            .toList();
    var why = errors.isEmpty() ? UNCHECKED : ERRORS;
    return new SolveContent(
        EVERYTHING,
        REVIEW,
        List.of(),
        errors,
        "Studio can’t list the elements until the design is checked.",
        command,
        unavailable == null ? why : unavailable);
  }

  private static EngineFinding finding(Diagnostic diagnostic) {
    return new EngineFinding(
        diagnostic.code(),
        diagnostic.cause() == null ? "" : diagnostic.cause(),
        diagnostic.message(),
        diagnostic.file(),
        diagnostic.positioned() ? diagnostic.line() + 1L : null,
        diagnostic.positioned() ? diagnostic.start() + 1L : null,
        diagnostic.namedPart());
  }

  private static SolveContent unlisted(String why, String command, @Nullable String unavailable) {
    return new SolveContent(EVERYTHING, REVIEW, List.of(), List.of(), why, command, unavailable);
  }

  /// A run refuses before its first job, so anything refused blocks Solve. A missing solver is
  /// about one element, so the list stays to show which; any other refusal is about the whole run,
  /// and its findings stand where the list would.
  ///
  /// @param rejected why the engine does not have the chosen world snapshot or block list, which
  ///   leaves it unable to list elements that need them. It is not repeated when it is also why
  ///   Solve is blocked.
  private static SolveContent listed(
      Pending pending, Optional<String> rejected, String command, @Nullable String unavailable) {
    var refused = pending.refused();
    var solves = pending.solves().orElse(List.of());
    boolean perElement = !solves.isEmpty() && refused.stream().allMatch(SolveContent::noSolver);
    var why = unavailable == null && !refused.isEmpty() ? REFUSED : unavailable;
    return new SolveContent(
        EVERYTHING,
        REVIEW,
        refused.isEmpty() || perElement ? rows(solves, refused) : List.of(),
        refused,
        pending.solves().isPresent()
            ? NONE_PENDING
            : rejected
                .filter(headline -> !headline.equals(why))
                .orElse("The engine can’t list the elements for this design."),
        command,
        why);
  }

  private static boolean noSolver(EngineFinding finding) {
    return finding.code().equals("AE8029") && finding.cause().equals("no_solver");
  }

  /// @param refused empty, or the findings that name an element with no solver
  private static List<Row> rows(List<PendingSolve> solves, List<EngineFinding> refused) {
    var named = refused.stream().map(EngineFinding::name).collect(Collectors.toSet());
    // The engine names only the first element it stops at. One of the same kind has no solver
    // either, while one of another kind may have none or several.
    Set<String> without =
        solves.stream()
            .filter(solve -> named.contains(solve.element()))
            .map(PendingSolve::kind)
            .collect(Collectors.toSet());
    var rows = new ArrayList<Row>();
    for (var solve : solves) {
      var finding = solve.finding();
      var standing = SolveStanding.of(finding.code(), finding.cause());
      if (!standing.needed()) standing = SolveStanding.DEPENDENCY;
      String problem = null;
      if (!refused.isEmpty() && solve.solver().isEmpty())
        problem =
            without.contains(solve.kind())
                ? "No solver for this kind"
                : "No single solver for this kind";
      rows.add(
          new Row(
              solve.element(),
              FindingCopy.solveTitle(standing),
              finding.message(),
              standing == SolveStanding.DEPENDENCY,
              problem));
    }
    return rows;
  }

  /// The list for an engine that cannot say what a run would solve: the elements its findings say
  /// wait for a solve. It blocks nothing, since a run refuses what it cannot solve.
  private static SolveContent fromFindings(
      LanguageServer lsp, String command, @Nullable String unavailable) {
    var rows = pending(lsp);
    var note = "The engine decides the solve order. " + REVIEW;
    if (rows.stream().anyMatch(Row::waiting))
      note += " Waiting elements run only if the engine has a solver for them.";
    return new SolveContent(EVERYTHING, note, rows, List.of(), NONE_PENDING, command, unavailable);
  }

  /// The solve of one element.
  ///
  /// @param element the element's name, or null when the engine has not named it
  /// @param unavailable why the solve can't start now, or null
  static SolveContent element(
      LanguageServer lsp, @Nullable String element, String command, @Nullable String unavailable) {
    var rows = new ArrayList<Row>();
    if (element != null)
      rows.add(
          pending(lsp).stream()
              .filter(row -> row.element().equals(element))
              .findFirst()
              .orElse(new Row(element, null, null, false, null)));
    return new SolveContent(
        element == null ? "Solve" : "Solve " + element,
        "Studio saves changed design files first. Nothing else changes until you accept the"
            + " result.",
        rows,
        List.of(),
        "The engine hasn’t named the element yet.",
        command,
        unavailable);
  }

  /// The elements whose findings say they wait for a solve, each once. A finding of the element's
  /// own outranks one that says it waits for another.
  private static List<Row> pending(LanguageServer lsp) {
    var rows = new LinkedHashMap<String, Row>();
    for (var finding : lsp.diagnostics()) {
      var standing = SolveStanding.of(finding);
      var name = finding.namedPart();
      if (!standing.needed() || name == null) continue;
      var row =
          new Row(
              name,
              FindingCopy.solveTitle(standing),
              finding.message(),
              standing == SolveStanding.DEPENDENCY,
              null);
      rows.merge(name, row, (first, next) -> first.waiting() && !next.waiting() ? next : first);
    }
    return List.copyOf(rows.values());
  }

  /// The selected world snapshot's digest, or null.
  static @Nullable String snapshot(@Nullable LanguageContext context) {
    return context == null || context.snapshot() == null ? null : context.snapshot().selector();
  }

  /// The selected block list's digest, or null.
  static @Nullable String registry(@Nullable LanguageContext context) {
    return context == null || context.registry() == null ? null : context.registry().selector();
  }
}
