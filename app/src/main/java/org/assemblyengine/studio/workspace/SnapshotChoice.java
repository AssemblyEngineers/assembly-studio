package org.assemblyengine.studio.workspace;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.workspace.command.ArtifactDate;
import org.assemblyengine.studio.workspace.command.CommandFlowFacts;
import org.assemblyengine.studio.workspace.command.StoredInputs;
import org.assemblyengine.studio.workspace.engine.LanguageStartup;
import org.assemblyengine.studio.workspace.engine.ServerStatus;
import org.assemblyengine.studio.workspace.engine.SiteInputs;
import org.assemblyengine.studio.workspace.engine.WorkspaceEngineIssues;
import org.assemblyengine.studio.workspace.plan.SavedArtifactCatalog;
import org.assemblyengine.studio.workspace.site.CommandBindings;
import org.assemblyengine.studio.workspace.site.WorkspaceProblems;
import org.jspecify.annotations.Nullable;

/// The world snapshot chip in the toolbar: which snapshot the site uses, choosing another, and its
/// details.
///
/// A choice is sent to the engine through the startup, which remembers it for the site, and is
/// answered later. [WorkspaceEngineIssues] holds the one choice in flight for its connection, so a
/// choice cannot start while another waits, and an answer for a replaced connection is dropped. An
/// answer that arrives after the window closes is dropped here.
final class SnapshotChoice {
  /// The toolbar's chip, which the window builds after the commands are bound.
  interface Chip {
    /// Shows `selector` on the chip, with its saved file when the site has it.
    ///
    /// @param hasSaved whether the site has any saved snapshot to choose from
    /// @param loading whether the engine is still choosing the snapshot it starts with
    void show(
        @Nullable String selector,
        StoredInputs.@Nullable Stored file,
        boolean hasSaved,
        boolean loading);

    /// Opens the chip's menu of `files`, with `selector` marked as the one in use.
    void offer(
        List<StoredInputs.Stored> files,
        @Nullable String selector,
        Consumer<StoredInputs.Stored> use);
  }

  private final LanguageServer language;
  private final @Nullable LanguageStartup startup;
  private final WorkspaceEngineIssues issues;
  private final SavedArtifactCatalog saved;
  private final SiteInputs inputs;
  private final Chip chip;
  private final WorkspaceProblems problems;
  private final ActionContext actions;
  private final Runnable settled;
  private boolean closed;

  /// Each part is one thing the chip shows or a choice goes through.
  ///
  /// @param startup remembers the choice for the site, or null for a site that keeps none
  /// @param issues holds the choice in flight and turns a refusal into the engine's problem
  /// @param saved the site's saved snapshots, which the chip offers
  /// @param inputs the snapshot the engine reports the site uses
  /// @param problems shows the snapshot's details
  /// @param actions runs Change world snapshot from the details, and says why it can't run
  /// @param settled runs once the engine has answered a choice
  SnapshotChoice(
      LanguageServer language,
      @Nullable LanguageStartup startup,
      WorkspaceEngineIssues issues,
      SavedArtifactCatalog saved,
      SiteInputs inputs,
      Chip chip,
      WorkspaceProblems problems,
      ActionContext actions,
      Runnable settled) {
    this.language = language;
    this.startup = startup;
    this.issues = issues;
    this.saved = saved;
    this.inputs = inputs;
    this.chip = chip;
    this.problems = problems;
    this.actions = actions;
    this.settled = settled;
  }

  void bind(CommandBindings commands) {
    commands.bind(
        "site.snapshots",
        this::offer,
        () ->
            saved.facts().snapshots().isEmpty() && issues.acceptedSnapshotSelector() == null
                ? "Fetch a world snapshot first."
                : null);
    commands.bind(
        "site.snapshot-details",
        this::showDetails,
        () -> issues.acceptedSnapshotSelector() == null ? "No world snapshot selected." : null);
  }

  /// Uses a snapshot the builder picked.
  void choose(StoredInputs.Stored file) {
    if (!(language instanceof LanguageServerSession session)) return;
    var request = issues.beginSnapshot(file);
    if (request == null) return;
    var snapshot = LanguageContext.Change.select(request.file().digest());
    var registry = LanguageContext.Change.KEEP;
    // Through the startup, which remembers the choice for the site, also when the file is the one
    // already in use.
    CompletableFuture<LanguageContext> answer;
    try {
      answer =
          startup == null
              ? session.setContext(snapshot, registry)
              : startup.choose(snapshot, registry);
    } catch (RuntimeException failure) {
      answer = CompletableFuture.failedFuture(failure);
    }
    answer.whenComplete(
        (accepted, failure) -> SwingUtilities.invokeLater(() -> finish(request, failure)));
  }

  private void finish(WorkspaceEngineIssues.SnapshotRequest request, Throwable failure) {
    if (closed || !issues.finishSnapshot(request, failure)) return;
    settled.run();
  }

  /// While the engine starts the chip keeps the snapshot chosen for this site, which the engine
  /// selects again once it is ready, so the choice never reads as lost.
  void show() {
    var selector = issues.acceptedSnapshotSelector();
    // A restarted engine that refused the chosen file uses none, and the chip still names the
    // choice beside the message that says so.
    var used = inputs.selectors().snapshot();
    var shown =
        selector != null
            ? selector
            : used != null
                ? used
                : language
                    .chosenContext()
                    .map(value -> ServerStatus.selector(value.snapshot()))
                    .orElse(null);
    boolean loading =
        shown == null
            && (language.state() == LanguageServer.State.RELOADING
                || startup != null && startup.choosingSnapshot());
    chip.show(shown, savedFile(shown), !saved.facts().snapshots().isEmpty(), loading);
  }

  /// Drops an answer still on its way.
  void close() {
    closed = true;
  }

  private void offer() {
    var selector = issues.acceptedSnapshotSelector();
    chip.offer(
        StoredInputs.choices(
            saved.facts().snapshots(),
            SiteArtifacts.digest(selector),
            startup == null ? null : startup.rememberedSnapshot()),
        selector,
        this::choose);
  }

  private void showDetails() {
    var selector = issues.acceptedSnapshotSelector();
    if (selector == null) return;
    var file = savedFile(selector);
    boolean canChange = file == null && actions.unavailableReason("engine.change-snapshot") == null;
    problems.details(
        "World snapshot details",
        file == null
            ? "The selected world snapshot’s file is unavailable."
            : ArtifactDate.fileTime(file.modified())
                + " · "
                + (file.kind().equals("manifest")
                    ? (actions.worldWorkspace() ? "Full fetch" : "Whole site")
                    : "Tile"),
        selector,
        "engine.change-snapshot",
        Actions.get("engine.change-snapshot").name(),
        canChange ? () -> actions.run("engine.change-snapshot") : null);
  }

  private StoredInputs.@Nullable Stored savedFile(@Nullable String selector) {
    return CommandFlowFacts.acceptedSnapshot(saved.facts().snapshots(), selector);
  }
}
