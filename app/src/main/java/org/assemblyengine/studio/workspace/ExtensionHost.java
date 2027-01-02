package org.assemblyengine.studio.workspace;

import java.awt.Component;
import java.nio.file.Path;
import java.util.List;
import java.util.OptionalLong;
import java.util.function.Consumer;
import javax.swing.JComponent;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.SiteFiles;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.extensions.LoadChoice;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.workspace.editor.ExtensionEditing;
import org.assemblyengine.studio.workspace.extension.ExtensionJobs;
import org.assemblyengine.studio.workspace.inspector.ElementInspector;
import org.assemblyengine.studio.workspace.review.ReviewIntake;
import org.assemblyengine.studio.workspace.run.RunLog;
import org.jspecify.annotations.Nullable;

/// What a window offers the extension modules it hosts, besides the places their contributions
/// appear: the review and editor their work goes through, and the decisions the window keeps. Every
/// method runs on the event thread.
interface ExtensionHost {
  /// The window's commands, status line and command availability.
  ActionContext commands();

  /// What an extension's prompt opens over.
  Component window();

  /// Asks whether to load the Studio module `name` with this `fingerprint`, and waits until the
  /// question is off the screen, as [org.assemblyengine.studio.extensions.LoadPrompt#ask] says.
  LoadChoice loadsModule(String name, String fingerprint, Consumer<LoadChoice> reply);

  /// Opens a module's question over the window, without blocking it.
  void showQuestion(DialogScaffold question);

  /// Where an extension's Inspector sections appear.
  ElementInspector inspector();

  /// The window's kit commands for a kit an extension names.
  NamedKits namedKits();

  /// The design an extension's edits and solves change.
  ExtensionEditing editor();

  /// The review an extension's solves and checkpoints go through.
  ReviewIntake review();

  /// Where an extension's jobs are listed with the window's other runs.
  RunLog runLog();

  /// Shows what went wrong with the extensions above the workspace, or nothing for an empty list.
  void showNotices(List<? extends JComponent> notices);

  /// Starts an extension's solve, which supersedes the window's own pending solves.
  Jobs.OwnedJob startJob(ExtensionJobs jobs, Jobs.Request request);

  /// Starts an extension's survey, which supersedes them as a solve does.
  Jobs.OwnedJob startSurvey(ExtensionJobs jobs, Jobs.SurveyRequest request);

  /// Stops showing where a survey stopped, if the view shows one.
  void clearSurveyStop();

  /// What shows an extension's solve before it starts, and starts the window's own.
  ExtensionJobs.Window solveWindow();

  /// Whether the engine can take a solve now.
  ExtensionWorkspace.SolveEngine solveEngine();

  /// Whether the selected element's settings are still being read.
  boolean solveElementLoading();

  /// Why [#startShapeTool] would refuse `member` now, or null when it would start drawing.
  @Nullable String shapeToolRefusal(String member);

  /// Starts drawing a new shape for the selected element's member `member`.
  void startShapeTool(String member);

  Viewport.ToolRegistration registerAuthoringTool(String componentId, Viewport.Tool tool);

  /// Which drawing of the tool `toolId` is in progress, or empty when none is.
  OptionalLong activeToolOwnership(String componentId, String toolId);

  SiteFiles.AppliedReceipt appliedReceipt(Path root, String element);

  /// Shows the receipt `id`, and says whether the window knows it.
  boolean openReceipt(String id);

  /// Applies an extension's edit to the design as one undoable step.
  void applyDesignEdit(WorkspaceEdit edit, Consumer<WorkspaceEditApplier.Outcome> done);
}
