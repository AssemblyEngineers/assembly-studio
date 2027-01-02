package org.assemblyengine.studio.workspace.review;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.assemblyengine.studio.checkpoint.FileChange;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.findings.Findings;
import org.assemblyengine.studio.findings.Findings.Finding;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic;
import org.assemblyengine.studio.proposal.Proposal.FileDecision;
import org.assemblyengine.studio.proposal.Review;
import org.jspecify.annotations.Nullable;

/// One assessment for the decision, the findings list and the spatial comparison. A successful
/// compile can describe older inputs or an open buffer instead of the files on disk.
record ProposedFileCheck(
    Standing standing, String message, @Nullable String action, boolean cellsPending) {
  /// Which files the findings describe.
  enum Standing {
    /// The check is of the proposed files as they are.
    CURRENT,
    /// A check is running, stopped, or of other text: what it last found may not hold now.
    STALE,
    /// A reopened review shows saved changes, outside the scope of the live check.
    HELD
  }

  record EngineState(
      boolean running,
      boolean chosenInputs,
      boolean current,
      LanguageServer.@Nullable CheckStop stop) {}

  enum SavedText {
    MATCHES,
    CHANGED_FILE_DIFFERS,
    OTHER_FILE_DIFFERS
  }

  /// Even an unchanged file can supply names the changed files depend on. Every design buffer must
  /// agree with its saved input before a live check can describe the saved comparison.
  static SavedText savedText(
      Review review,
      Map<String, FileDecision> decisions,
      List<Path> dirtyDesign,
      Function<Path, Optional<String>> buffer) {
    return savedText(review, decisions, dirtyDesign, buffer, file -> true);
  }

  private static SavedText savedText(
      Review review,
      Map<String, FileDecision> decisions,
      List<Path> dirtyDesign,
      Function<Path, Optional<String>> buffer,
      Predicate<Review.FileDiff> changedFile) {
    // Retained files can change the check's inputs even when their edits are outside this decision.
    var reviewed = new HashSet<Path>();
    boolean otherDiffers = false;
    for (var file : review.files()) {
      if (decisions.get(file.path()) == FileDecision.UNDONE) continue;
      var path = Path.of(file.path());
      if (buffer.apply(path).filter(text -> !text.equals(file.after())).isPresent()) {
        if (changedFile.test(file)) return SavedText.CHANGED_FILE_DIFFERS;
        otherDiffers = true;
      }
      reviewed.add(path);
    }
    return !otherDiffers && reviewed.containsAll(dirtyDesign)
        ? SavedText.MATCHES
        : SavedText.OTHER_FILE_DIFFERS;
  }

  /// One observation supplies both the findings and the binding against which cells are judged.
  record Publication(@Nullable CheckStamp stamp, List<Finding> findings) {
    EngineState engine() {
      return stamp == null ? new EngineState(true, false, false, null) : stamp.engine();
    }

    ProposedFileCheck assessFiles(
        Review review,
        Map<String, FileDecision> decisions,
        List<Path> dirtyDesign,
        Function<Path, Optional<String>> buffer,
        ReviewFindings reviewed) {
      return switch (savedText(
          review,
          decisions,
          dirtyDesign,
          buffer,
          file -> ReviewDecisions.isPending(file, decisions))) {
        case MATCHES ->
            evaluate(
                engine(),
                reviewed,
                stamp == null ? null : unplaced(stamp.context()),
                stamp != null && stamp.failedSource());
        case CHANGED_FILE_DIFFERS -> openEdits();
        case OTHER_FILE_DIFFERS -> mixedInputs();
      };
    }

    ProposedFileCheck assess(List<Finding> changedFiles) {
      var solves =
          changedFiles.stream().filter(f -> Findings.NEEDS_SOLVE.equals(f.severity())).count();
      return evaluate(
          engine(), changedFiles.size(), solves, stamp == null ? null : unplaced(stamp.context()));
    }

    ReviewFindings forReview(Review review) {
      var paths =
          review.files().stream()
              .filter(file -> file.kind() != FileChange.Kind.DELETED)
              .map(Review.FileDiff::path)
              .collect(Collectors.toSet());
      return reviewFindings(paths, findings);
    }

    boolean earlierCells(Optional<ReviewCompile> cells) {
      return cells.isPresent() && (stamp == null || !cells.equals(stamp.compile()));
    }

    boolean sameCheck(@Nullable Publication previous) {
      return stamp != null && previous != null && stamp.equals(previous.stamp);
    }

    boolean stillCurrent(LanguageServer server) {
      return stamp != null && stamp.equals(CheckStamp.read(server));
    }

    boolean hasCurrentBinding() {
      var engine = engine();
      return engine.current() && engine.chosenInputs();
    }

    boolean matchesCurrentBinding(LanguageServer server, Optional<String> snapshot) {
      return snapshot.isPresent()
          && hasCurrentBinding()
          && stillCurrent(server)
          // A stamp that is still current is there.
          && snapshot.equals(Objects.requireNonNull(stamp).retained());
    }

    Review caution(Review review, Optional<ReviewCompile> cells, boolean reopened) {
      if (reopened || review.after().isEmpty() || !review.designNote().isBlank()) return review;
      if (earlierCells(cells))
        return review.withDesign(
            review.design(), "These cells are from an earlier design check.", review.after());
      if (engine().current()) return review;
      return review.withDesign(
          review.design(), "These cells may not include your latest edits.", review.after());
    }
  }

  private record CheckStamp(
      long connection,
      long revision,
      long source,
      Optional<LanguageServer.DesignCheck> completed,
      Optional<String> retained,
      Optional<LanguageContext> context,
      LanguageServer.State state,
      EngineState engine,
      List<Diagnostic> diagnostics) {
    static CheckStamp read(LanguageServer server) {
      return new CheckStamp(
          server.connectionGeneration(),
          server.elementsRevision(),
          server.designSourceRevision(),
          server.completedDesignCheck(),
          server.elementsSnapshot(),
          server.context(),
          server.state(),
          new EngineState(
              server.checkingDesign(),
              server.checkedWithChosenInputs(),
              server.designCurrent(),
              server.checkStop().orElse(null)),
          server.diagnostics());
    }

    Optional<ReviewCompile> compile() {
      return retained.map(snapshot -> new ReviewCompile(connection, snapshot));
    }

    boolean failedSource() {
      return (state == LanguageServer.State.READY || state == LanguageServer.State.PAUSED)
          && completed.filter(check -> !check.bound()).isPresent();
    }
  }

  static ProposedFileCheck held() {
    return new ProposedFileCheck(Standing.HELD, "", null, false);
  }

  static ProposedFileCheck adopting() {
    return stale("Opening the proposed files…");
  }

  static ProposedFileCheck openEdits() {
    return stale("Open files differ from the proposed files on disk. The check is not current.");
  }

  static ProposedFileCheck mixedInputs() {
    return stale("Other design files have unsaved edits. Save them to check the proposed files.");
  }

  private static ProposedFileCheck stale(String message) {
    return new ProposedFileCheck(Standing.STALE, message, null, false);
  }

  static Publication observe(LanguageServer server, Supplier<List<Finding>> readFindings) {
    var stamp = CheckStamp.read(server);
    var findings = List.copyOf(readFindings.get());
    // Findings and the retained binding can be published on the reader thread during this read.
    // Wait for the next publication when we cannot attribute this observation to one check.
    return new Publication(stamp.equals(CheckStamp.read(server)) ? stamp : null, findings);
  }

  static ProposedFileCheck evaluate(
      EngineState engine,
      ReviewFindings reviewed,
      @Nullable String unplaced,
      boolean failedSource) {
    var files = reviewed.inFiles();
    var solves = files.stream().filter(f -> Findings.NEEDS_SOLVE.equals(f.severity())).count();
    return evaluate(
        engine, files.size(), solves, unplaced, failedSource && reviewed.outsideOnly() > 0);
  }

  static ProposedFileCheck evaluate(
      EngineState engine, int findings, long solves, @Nullable String unplaced) {
    return evaluate(engine, findings, solves, unplaced, false);
  }

  private static ProposedFileCheck evaluate(
      EngineState engine,
      int findings,
      long solves,
      @Nullable String unplaced,
      boolean failedOutside) {
    if (engine.running()) return stale("Checking the proposed files…");
    if (!engine.chosenInputs()) {
      var stop = engine.stop();
      if (stop == null)
        return stale("The proposed files have not been checked with the selected inputs.");
      return new ProposedFileCheck(
          Standing.STALE,
          "The proposed files are not checked with the world snapshot and block list chosen now. "
              + stop.sentence(),
          stop.retry() ? "language.retry-design-checks" : "language.restart",
          false);
    }
    if (findings == 0 && !engine.current()) {
      if (!failedOutside || engine.stop() != null)
        return stale("The engine has not checked the proposed files.");
      // A deleted declaration can break a reference in a file the agent never changed. The failed
      // check settles that finding, but the retained cells still belong to the earlier binding.
      return new ProposedFileCheck(
          Standing.CURRENT,
          "No findings in the changed files. Their cells were not checked.",
          null,
          false);
    }
    return new ProposedFileCheck(
        Standing.CURRENT, changedFilesCheck(findings, solves, unplaced), null, solves > 0);
  }

  Review comparison(Review review, boolean conflict) {
    if (conflict)
      return review.withDesign(
          Optional.empty(),
          "Cells show once your open edits match the agent’s saved file.",
          Optional.empty());
    // An unread file has its own reason, details and Retry. A cached drawing can still be useful,
    // but must never report a completed cell count for files that have not been checked.
    if (review.after().isEmpty() || standing == Standing.CURRENT) return review;
    var caution = standing == Standing.HELD ? "" : message;
    return review.withDesign(review.design(), caution, review.after());
  }

  /// A finding can span changed and untouched files. Count it once in the list and record that it
  /// also affects another file. Only stops outside the list add to the total.
  record ReviewFindings(List<Finding> inFiles, long outsideOnly, long sharedStopping) {
    ReviewFindings {
      inFiles = List.copyOf(inFiles);
    }
  }

  static ReviewFindings reviewFindings(Set<String> paths, List<Finding> all) {
    var inFiles = new ArrayList<Finding>();
    long outsideOnly = 0;
    long sharedStopping = 0;
    for (var finding : all) {
      var diagnostic = finding.diagnostic();
      boolean inside = diagnostic != null && paths.contains(diagnostic.file());
      boolean outside = !inside;
      if (diagnostic != null) {
        for (var place : diagnostic.related()) {
          if (!place.confirmed()) continue;
          if (paths.contains(SitePath.slashed(place.file()))) inside = true;
          else outside = true;
        }
      }
      if (inside) inFiles.add(finding);
      if (outside && finding.stopsPlan()) {
        if (inside) sharedStopping++;
        else outsideOnly++;
      }
    }
    return new ReviewFindings(inFiles, outsideOnly, sharedStopping);
  }

  /// What the check found in the changed files. A pending solve is a step, not a finding.
  ///
  /// @param unplaced why the engine placed no cells, or null when it could: the findings about
  ///   cells, such as blocks left floating, come only from placed cells, so a clean check without
  ///   them must not read as a pass
  static String changedFilesCheck(int findings, long solves, @Nullable String unplaced) {
    int found = (int) (findings - solves);
    var parts = new ArrayList<String>(2);
    if (found > 0) parts.add(found + (found == 1 ? " finding" : " findings"));
    if (solves > 0)
      parts.add(solves + (solves == 1 ? " element needs a solve" : " elements need a solve"));
    if (parts.isEmpty() && unplaced != null)
      return "No findings in the changed files, but their cells were not checked: "
          + unplaced
          + ".";
    if (parts.isEmpty()) return "Checked as proposed. No findings in the changed files.";
    var said = String.join(", ", parts) + " in the changed files.";
    return unplaced == null ? said : said + " Their cells were not checked: " + unplaced + ".";
  }

  /// Why the engine places no cells with these inputs, or null when it can: placing cells needs
  /// both a world snapshot and a block list.
  static @Nullable String unplaced(Optional<LanguageContext> context) {
    if (context.isEmpty()) return null;
    if (context.get().snapshot() == null) return "no world snapshot is chosen";
    if (context.get().registry() == null) return "no block list is chosen";
    return null;
  }
}
