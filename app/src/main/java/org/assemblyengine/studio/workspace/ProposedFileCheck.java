package org.assemblyengine.studio.workspace;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.studio.findings.Findings;
import org.assemblyengine.studio.findings.Findings.Finding;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.proposal.Review;

/// One assessment for the decision, the findings list and the spatial comparison. A successful
/// compile can describe older inputs or an open buffer instead of the files on disk.
record ProposedFileCheck(Standing standing, String message, String action, boolean cellsPending) {
  /// Which files the findings describe.
  enum Standing {
    /// The check is of the proposed files as they are.
    CURRENT,
    /// A check is running, stopped, or of other text: what it last found may not hold now.
    STALE,
    /// The changes are held and not in the files, so the check says nothing of them.
    HELD
  }

  record EngineState(
      boolean running, boolean chosenInputs, boolean current, LanguageServer.CheckStop stop) {}

  static ProposedFileCheck held() {
    return new ProposedFileCheck(
        Standing.HELD,
        "These changes are held for you. Your files are as they were before them.",
        null,
        false);
  }

  static ProposedFileCheck adopting() {
    return stale("Opening the proposed files…");
  }

  static ProposedFileCheck openEdits() {
    return stale("Open files differ from the proposed files on disk. The check is not current.");
  }

  private static ProposedFileCheck stale(String message) {
    return new ProposedFileCheck(Standing.STALE, message, null, false);
  }

  static ProposedFileCheck of(LanguageServer server, List<Finding> findings) {
    var engine =
        new EngineState(
            server.checkingDesign(),
            server.checkedWithChosenInputs(),
            server.designCurrent(),
            server.checkStop().orElse(null));
    var solves = findings.stream().filter(f -> Findings.NEEDS_SOLVE.equals(f.severity())).count();
    return evaluate(engine, findings.size(), solves, unplaced(server.context()));
  }

  static ProposedFileCheck evaluate(
      EngineState engine, int findings, long solves, String unplaced) {
    if (engine.running()) return stale("Checking the proposed files…");
    if (!engine.chosenInputs()) {
      var stop = engine.stop();
      if (stop == null)
        return stale("The proposed files have not been checked with the selected inputs.");
      return new ProposedFileCheck(
          Standing.STALE,
          stop.sentence()
              + " The proposed files are not checked with the world snapshot and block list chosen now. "
              + nextCheck(stop),
          stop.retry() ? "language.retry-design-checks" : "language.restart",
          false);
    }
    if (findings == 0 && !engine.current())
      return stale("The engine has not checked the proposed files.");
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

  private static String nextCheck(LanguageServer.CheckStop stopped) {
    if (stopped.retry()) return "Choose Retry design checks.";
    return switch (String.valueOf(stopped.reason())) {
      // A restart gives the same inputs the same time limit.
      case "time_limit" ->
          "The engine checks them again once the design, the world snapshot or the block list"
              + " changes. Restarting the engine checks the same files again, and may stop the"
              + " same way.";
      // An overflow normally triggers a new check automatically.
      case "overflow" ->
          "The engine checks them again by itself. Restart the engine if no check follows.";
      case "resource" ->
          "Restart the engine to check them. It may stop the same way while it is short of"
              + " resources.";
      default -> "Restart the engine to check them.";
    };
  }

  /// How many findings that stop a plan are not in the files the review lists: in design files the
  /// agent did not change, or of the site as a whole with no place in any file. The agent may have
  /// caused them all the same: a name it removed in one file is still read in another.
  static long stoppingElsewhere(List<Finding> all, List<Finding> inChangedFiles) {
    return all.stream()
        .filter(Finding::isError)
        .filter(finding -> !inChangedFiles.contains(finding))
        .count();
  }

  /// What the check found in the changed files. A pending solve is a step, not a finding.
  ///
  /// @param unplaced why the engine placed no cells, or null when it could: the findings about
  ///   cells, such as blocks left floating, come only from placed cells, so a clean check without
  ///   them must not read as a pass
  static String changedFilesCheck(int findings, long solves, String unplaced) {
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
  static String unplaced(Optional<LanguageContext> context) {
    if (context.isEmpty()) return null;
    if (context.get().snapshot() == null) return "no world snapshot is chosen";
    if (context.get().registry() == null) return "no block list is chosen";
    return null;
  }
}
