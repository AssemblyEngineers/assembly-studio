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
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.workspace.dock.DockHost;
import org.assemblyengine.studio.workspace.dock.PaneRegistry;
import org.assemblyengine.studio.workspace.drawing.ExtensionCommand;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.extension.ExtensionJobs;
import org.assemblyengine.studio.workspace.inspector.ElementInspector;
import org.assemblyengine.studio.workspace.review.ProposalController;
import org.assemblyengine.studio.workspace.run.RunLog;

/// What a window offers the extension modules it hosts. The extensions reach the window only
/// through this: the places their contributions appear, the review and editor their work goes
/// through, and the decisions the window keeps. Every method runs on the event thread.
interface ExtensionHost {
  /// The window's commands, status line and command availability.
  ActionContext commands();

  /// What an extension's prompt opens over.
  Component window();

  /// Where an extension's toolbar group appears.
  WorkspaceToolbar toolbar();

  /// Where an extension's Inspector sections appear.
  ElementInspector inspector();

  /// Where an extension's overlays, profiles and element picks appear.
  View3dPane view();

  /// Where an extension's panes are listed, and the dock that shows them.
  PaneRegistry panes();

  DockHost dock();

  /// The kit files an extension's formats open.
  KitPanes kits();

  /// The design an extension's edits and solves change.
  EditorPanel editor();

  /// The review an extension's solves and checkpoints go through.
  ProposalController review();

  /// Where an extension's jobs are listed with the window's other runs.
  RunLog runLog();

  /// Asks every surface that offers an extension's commands to say again whether they can run.
  void refreshAvailability();

  /// Shows what went wrong with the extensions above the workspace, or nothing for an empty list.
  void showNotices(List<? extends JComponent> notices);

  /// Reports a failure the person can retry, as the window reports its own.
  void showProblem(String key, String title, String headline, Throwable failure, Runnable retry);

  /// The drawing tool `id` as the toolbar shows it, or null when no tool has that id.
  ExtensionCommand toolCommand(String id);

  /// Starts an extension's solve, which supersedes the window's own pending solves.
  Jobs.OwnedJob startJob(ExtensionJobs jobs, Jobs.Request request);

  /// Whether the engine can take a solve now.
  ExtensionWorkspace.SolveEngine solveEngine();

  /// Whether the selected element's settings are still being read.
  boolean solveElementLoading();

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

  /// What to do with a kit file that changed on disk under unsaved painting.
  int decideConflict(Path path);

  /// Whether to save a kit's unsaved painting before its extension turns off: 0 saves.
  int askUnsavedKit(String message);
}
