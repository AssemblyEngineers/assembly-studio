package org.assemblyengine.studio.lsp;

import java.util.List;
import java.util.Optional;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Jobs.StopAge;
import org.jspecify.annotations.Nullable;

/// What is true of a design right now, worked out once, and the one place every sentence about it
/// is made. The preview's notice, the Inspector's state line, the run widget, the status bar, the
/// Site tree's marks and the server status all read this, so no two surfaces can disagree about
/// whether a design has shapes, whether it needs a solve, or whether anything stopped it.
///
/// The facts come from the engine and the editor; [Standing] and the sentences are derived and
/// never stored.
public final class DesignState {
  public static final String SLOW_ENGINE_START = "Engine is starting slowly";

  private final Facts facts;
  private final Standing standing;
  private final boolean hasOwnSolve;
  private final boolean elementSelected;

  /// Whether the engine can be asked about the design at all.
  public enum Engine {
    OFF,
    CHECKING,
    READY
  }

  /// Where the solved cells are, for the layer the builder is looking at.
  public enum Cells {
    HERE,
    ELSEWHERE,
    NONE
  }

  /// What a slice can draw from declarations when it has no compiled cell source.
  public enum OutlinePreview {
    NONE,
    HERE,
    ELSEWHERE,
    HIDDEN
  }

  /// The solve standing, which is one thing for a design. An error that refuses a solve outranks
  /// every other standing, because nothing can be solved until it is fixed.
  public enum Standing {
    BROKEN_SOURCE,
    NEVER_SOLVED,
    NEEDS_SOLVE,
    STOPPED,
    STOPPED_THEN_EDITED,
    SOLVING,
    SOLVED;

    /// Whether solving is the step that is next, so a sentence may ask for it.
    public boolean wantsSolve() {
      return this == NEVER_SOLVED || this == NEEDS_SOLVE || this == STOPPED_THEN_EDITED;
    }
  }

  /// The raw facts. `needSolve` counts what the engine says still has to be solved, and
  /// `changedSinceSolve` says some of it was solved once and has been edited since. `planErrors`
  /// counts those of the `errors` that judge only the finished plan, and `blockingFile` is the file
  /// of an error that refuses a solve.
  public record Facts(
      Engine engine,
      int shapes,
      int errors,
      int planErrors,
      int warnings,
      int needSolve,
      boolean changedSinceSolve,
      boolean solving,
      Optional<StopAge> stop,
      Cells cells,
      boolean reviewOpen,
      @Nullable String blockingFile,
      boolean drawingTools) {
    public Facts {
      stop = stop == null ? Optional.empty() : stop;
    }

    /// Whether an error keeps a solve from starting, see [SolveStanding#refusesSolve].
    public boolean refusesSolve() {
      return errors > planErrors;
    }

    /// Says whether the preview has drawing tools beside it. They come from extensions, so a site
    /// with none has only the Select tool there and nothing to draw with.
    public Facts withDrawingTools(boolean offered) {
      return new Facts(
          engine,
          shapes,
          errors,
          planErrors,
          warnings,
          needSolve,
          changedSinceSolve,
          solving,
          stop,
          cells,
          reviewOpen,
          blockingFile,
          offered);
    }

    public Facts withCells(Cells next) {
      return new Facts(
          engine,
          shapes,
          errors,
          planErrors,
          warnings,
          needSolve,
          changedSinceSolve,
          solving,
          stop,
          next,
          reviewOpen,
          blockingFile,
          drawingTools);
    }

    public Facts withReview(boolean open) {
      return new Facts(
          engine,
          shapes,
          errors,
          planErrors,
          warnings,
          needSolve,
          changedSinceSolve,
          solving,
          stop,
          cells,
          open,
          blockingFile,
          drawingTools);
    }

    public Facts withShapes(int count) {
      return new Facts(
          engine,
          count,
          errors,
          planErrors,
          warnings,
          needSolve,
          changedSinceSolve,
          solving,
          stop,
          cells,
          reviewOpen,
          blockingFile,
          drawingTools);
    }

    public Facts withEngine(Engine next) {
      return new Facts(
          next,
          shapes,
          errors,
          planErrors,
          warnings,
          needSolve,
          changedSinceSolve,
          solving,
          stop,
          cells,
          reviewOpen,
          blockingFile,
          drawingTools);
    }

    public Facts withErrors(int count, @Nullable String file) {
      return new Facts(
          engine,
          shapes,
          count,
          planErrors,
          warnings,
          needSolve,
          changedSinceSolve,
          solving,
          stop,
          cells,
          reviewOpen,
          file,
          drawingTools);
    }

    /// The facts of a design nothing is yet known about, which a surface may build on.
    public static Facts empty() {
      return new Facts(
          Engine.READY,
          0,
          0,
          0,
          0,
          0,
          false,
          false,
          Optional.empty(),
          Cells.NONE,
          false,
          null,
          false);
    }

    public Facts withStop(Optional<StopAge> latest) {
      return new Facts(
          engine,
          shapes,
          errors,
          planErrors,
          warnings,
          needSolve,
          changedSinceSolve,
          solving,
          latest,
          cells,
          reviewOpen,
          blockingFile,
          drawingTools);
    }
  }

  /// The counts a list of findings gives, the same way wherever they are shown: an out-of-date or
  /// missing solve is a step to take and never a finding.
  public record Tally(int errors, int warnings, int solves, boolean changed) {
    static Tally of(List<LanguageServer.Diagnostic> findings, boolean solveIsDirect) {
      int errors = 0, warnings = 0, solves = 0;
      boolean changed = false;
      for (var finding : findings) {
        var standing = SolveStanding.of(finding);
        if (solveIsDirect ? standing.direct() : standing.needed()) solves++;
        if (standing == SolveStanding.STALE) changed = true;
        if (standing.needed()) continue;
        // A kit's own error stops nothing, so it is added only where findings are counted.
        if (!finding.error()) warnings++;
        else if (!SolveStanding.inKit(finding)) errors++;
      }
      return new Tally(errors, warnings, solves, changed);
    }

    public int findings() {
      return errors + warnings;
    }
  }

  public DesignState(Facts facts) {
    this(facts, true);
  }

  public DesignState(Facts facts, boolean hasOwnSolve) {
    this(facts, hasOwnSolve, true);
  }

  /// @param elementSelected whether an element is selected; the preview draws the cells of a solve
  ///   only for the selected element, so with none selected the sentence says how to see them
  public DesignState(Facts facts, boolean hasOwnSolve, boolean elementSelected) {
    this.facts = java.util.Objects.requireNonNull(facts);
    this.standing = standingOf(facts);
    this.hasOwnSolve = hasOwnSolve;
    this.elementSelected = elementSelected;
  }

  public Facts facts() {
    return facts;
  }

  public Standing standing() {
    return standing;
  }

  private static Standing standingOf(Facts facts) {
    if (facts.refusesSolve()) return Standing.BROKEN_SOURCE;
    if (facts.solving()) return Standing.SOLVING;
    if (facts.stop().orElse(null) == StopAge.CURRENT) return Standing.STOPPED;
    if (facts.stop().orElse(null) == StopAge.EARLIER) return Standing.STOPPED_THEN_EDITED;
    if (facts.needSolve() > 0)
      return facts.changedSinceSolve() || facts.cells() != Cells.NONE
          ? Standing.NEEDS_SOLVE
          : Standing.NEVER_SOLVED;
    return Standing.SOLVED;
  }

  public boolean hasCells() {
    return facts.cells() != Cells.NONE;
  }

  /// The sentence under the preview, or empty when there is nothing to add. Inside a Review it says
  /// nothing, because the Review speaks for what is drawn.
  public Optional<String> preview() {
    return preview(OutlinePreview.NONE);
  }

  /// An outline can be drawn without a reading of compiled cells. Its presence cannot establish
  /// whether the design compiled to an empty result.
  public Optional<String> preview(OutlinePreview outlines) {
    if (facts.reviewOpen()) return Optional.empty();
    if (facts.engine() == Engine.OFF) return Optional.of("Start the engine to preview the design.");
    if (facts.engine() == Engine.CHECKING) return Optional.empty();
    if (standing == Standing.BROKEN_SOURCE)
      return hasCells() ? Optional.empty() : Optional.of(blocked(facts.blockingFile()));
    if (!hasCells())
      return Optional.of(
          switch (outlines) {
            case HERE -> "Showing design outlines. No compiled cells are shown.";
            case ELSEWHERE -> "No design outlines here. No compiled cells are shown.";
            case HIDDEN -> "Design outlines are hidden. No compiled cells are shown.";
            case NONE -> noCells();
          });
    if (facts.cells() == Cells.ELSEWHERE)
      return Optional.of(
          switch (standing) {
            case NEEDS_SOLVE, STOPPED_THEN_EDITED, NEVER_SOLVED ->
                hasOwnSolve
                    ? "No cells on this layer in the last solve; solve to update."
                    : "No cells on this layer in the last solve.";
            case STOPPED -> "No cells on this layer in the last solve; the latest attempt stopped.";
            default -> LAYER;
          });
    return Optional.ofNullable(cellsAreOld());
  }

  public static final String LAYER = "No cells on this layer.";

  /// What the preview says of a design with nothing drawn when the site has no drawing tools: the
  /// only way to make cells is then to write an element.
  public static final String ADD_ELEMENT = "Add an element to a design file to see its cells.";

  /// Whether the next step is to write the first element, so a surface can put New design file
  /// beside the sentence. A site with drawing tools is told to draw.
  public boolean wantsFirstElement() {
    return preview().filter(ADD_ELEMENT::equals).isPresent();
  }

  /// The sentence for a design with no cells to show anywhere.
  private String noCells() {
    // The tools are an extension's. Naming them on a site that has none sends the builder to look
    // for something that is not there.
    if (facts.shapes() == 0)
      return facts.drawingTools() ? "Draw with the tools on the left." : ADD_ELEMENT;
    // The shapes drawn are every element's, and a solve's cells show for the element selected.
    if (!elementSelected)
      return switch (standing) {
        case SOLVING -> "Solving. The cells appear when it finishes.";
        case NEVER_SOLVED -> "Select an element to solve it.";
        default -> "Select an element to see its cells.";
      };
    if (!hasOwnSolve) return "The shapes make no cells.";
    return switch (standing) {
      case STOPPED -> "The last attempt stopped, so there are no cells.";
      case STOPPED_THEN_EDITED -> "The last attempt stopped. Solve to make cells.";
      case NEVER_SOLVED, NEEDS_SOLVE -> "Solve to make cells.";
      case SOLVING -> "Solving. The cells appear when it finishes.";
      default -> "The shapes make no cells.";
    };
  }

  private @Nullable String cellsAreOld() {
    return switch (standing) {
      case NEEDS_SOLVE, STOPPED_THEN_EDITED, NEVER_SOLVED ->
          hasOwnSolve
              ? "Cells are from the last solve; solve to update them."
              : "Cells are from the last solve.";
      case STOPPED -> "Cells are from the last solve; the latest attempt stopped.";
      default -> null;
    };
  }

  private static String blocked(@Nullable String file) {
    if (file == null || file.isBlank()) return "A finding blocks the design preview.";
    return "A finding in " + file.substring(file.lastIndexOf('/') + 1) + " blocks the preview.";
  }

  /// Why cells drawn from before the last change will not update yet, for their caption's tooltip.
  public String olderTooltip(String subject) {
    return switch (standing) {
      case BROKEN_SOURCE -> subject + " update when you fix the finding.";
      case NEVER_SOLVED, NEEDS_SOLVE, STOPPED_THEN_EDITED, STOPPED ->
          hasOwnSolve
              ? subject + " update when you solve the element."
              : subject + " update after the next solve.";
      default -> subject + " update when the check finishes.";
    };
  }

  /// The standing as the run widget and the solve menu show it.
  public Contributions.SolveStanding runStanding() {
    return switch (standing) {
      case BROKEN_SOURCE -> Contributions.SolveStanding.UNAVAILABLE;
      case NEVER_SOLVED, NEEDS_SOLVE, STOPPED_THEN_EDITED ->
          Contributions.SolveStanding.NEEDS_SOLVE;
      case STOPPED -> Contributions.SolveStanding.STOPPED;
      case SOLVING -> Contributions.SolveStanding.SOLVING;
      case SOLVED -> Contributions.SolveStanding.SOLVED;
    };
  }

  /// Why Solve cannot run, when an error of the design refuses it, or empty. It names the file when
  /// the engine does, so the run widget's tooltip and accessible name say what to fix.
  public Optional<String> runReason() {
    if (standing != Standing.BROKEN_SOURCE) return Optional.empty();
    var file = facts.blockingFile();
    if (file == null || file.isBlank()) return Optional.of("Fix the error to solve");
    return Optional.of(
        "Fix the error in " + file.substring(file.lastIndexOf('/') + 1) + " to solve");
  }

  /// The Inspector's state line for the selected element, or empty while the engine cannot say.
  public Optional<String> stateLine() {
    if (facts.engine() == Engine.OFF) return Optional.empty();
    var label = runStanding().label();
    return Optional.of(
        standing == Standing.STOPPED_THEN_EDITED ? label + ". The last attempt stopped." : label);
  }

  /// The status bar's count of what is wrong and what is waiting for a solve, or empty when neither
  /// is true.
  public Optional<String> status() {
    var parts = new java.util.ArrayList<String>(3);
    if (facts.errors() > 0) parts.add(words(facts.errors(), "error"));
    if (facts.warnings() > 0) parts.add(words(facts.warnings(), "warning"));
    if (facts.needSolve() > 0) parts.add(solveWords(facts.needSolve()));
    return parts.isEmpty() ? Optional.empty() : Optional.of(String.join(" · ", parts));
  }

  /// "3 findings, 1 element to solve", for the parts that are not zero, or empty when both are.
  public Optional<String> summary() {
    var parts = new java.util.ArrayList<String>(2);
    int findings = facts.errors() + facts.warnings();
    if (findings > 0) parts.add(findings + (findings == 1 ? " finding" : " findings"));
    if (facts.needSolve() > 0) parts.add(solveWords(facts.needSolve()));
    return parts.isEmpty() ? Optional.empty() : Optional.of(String.join(", ", parts));
  }

  /// What the Site tree adds to a file or element's description, which starts with a comma, or an
  /// empty string.
  public String treeMark() {
    int findings = facts.errors() + facts.warnings();
    return (findings == 0 ? "" : ", " + findings + (findings == 1 ? " finding" : " findings"))
        + (facts.needSolve() == 0 ? "" : ", needs solve");
  }

  /// The server status line for the last design check.
  public String lastCheck(int elements, boolean current) {
    var found = summary();
    if (!current) return found.orElse("No check reported");
    return elements + (elements == 1 ? " element, " : " elements, ") + found.orElse("no findings");
  }

  public static String words(int count, String noun) {
    return count + " " + noun + (count == 1 ? "" : "s");
  }

  public static String solveWords(int count) {
    return count + (count == 1 ? " element to solve" : " elements to solve");
  }

  /// The facts of the whole site that its language service gives, before the preview, the selection
  /// and the jobs add theirs. A count the engine reports stands in for the findings'.
  public static Facts site(LanguageServer lsp, boolean engineUpdating) {
    var tally = Tally.of(lsp.diagnostics(), true);
    return facts(
        lsp,
        lsp.diagnostics(),
        tally,
        lsp.pendingSolveCount().orElse(tally.solves()),
        engineUpdating);
  }

  /// The facts of the findings in one file or element, which counts every step a finding names.
  public static Facts of(LanguageServer lsp, List<LanguageServer.Diagnostic> findings) {
    var tally = Tally.of(findings, false);
    return facts(lsp, findings, tally, tally.solves(), false);
  }

  /// `facts` with the errors in kits added, for a surface that counts what the findings list shows.
  /// A standing is never read from the result.
  public static Facts withKitErrors(Facts facts, List<LanguageServer.Diagnostic> findings) {
    int kits =
        (int)
            findings.stream()
                .filter(f -> SolveStanding.sourceError(f) && SolveStanding.inKit(f))
                .count();
    return facts.withErrors(facts.errors() + kits, facts.blockingFile());
  }

  private static Facts facts(
      LanguageServer lsp,
      List<LanguageServer.Diagnostic> findings,
      Tally tally,
      int solves,
      boolean engineUpdating) {
    var engine =
        switch (lsp.state()) {
          case STOPPED, UNAVAILABLE -> Engine.OFF;
          case RELOADING -> Engine.CHECKING;
          case READY, PAUSED -> engineUpdating ? Engine.CHECKING : Engine.READY;
        };
    String file = null;
    for (var finding : findings) {
      if (SolveStanding.refusesSolve(finding) && finding.positioned()) {
        file = finding.file();
        break;
      }
    }
    return new Facts(
        engine,
        0,
        tally.errors(),
        (int) findings.stream().filter(SolveStanding::stopsOnlyThePlan).count(),
        tally.warnings(),
        solves,
        tally.changed(),
        false,
        Optional.empty(),
        Cells.NONE,
        false,
        file,
        false);
  }
}
