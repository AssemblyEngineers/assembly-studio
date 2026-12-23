package org.assemblyengine.studio.workspace;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.studio.actions.SiteActions;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.workspace.drawing.ExtensionCommand;
import org.assemblyengine.studio.workspace.worldchange.MutationPanel;

/// Reaches the panes of an open workspace for the capture run, which lives in its own package.
public final class WorkspaceParts {
  private WorkspaceParts() {}

  public static View3dPane preview(WorkspaceView view) {
    return view.view3dPane();
  }

  public static void maximize(WorkspaceView view, String pane) {
    view.dockHost().maximizePane(pane);
  }

  public static void close(WorkspaceView view, String pane) {
    view.dockHost().closePane(pane);
  }

  public static void openText(WorkspaceView view, Path file) {
    view.editorPanel().open(file, 1, 1);
  }

  /// An element that waits for a solve, as the engine's finding says it: `cause` is `stale`,
  /// `absent`, or `dependency` for one that waits on another.
  public record Waiting(String element, String cause) {}

  /// Connects a review to the window as opening Apply does, so that its buttons reach the view.
  public static void connectReview(WorkspaceView view, MutationPanel panel) {
    view.mutationFormForTest(panel);
  }

  /// Shows the solve preview over the window as a local site with these findings would. The capture
  /// run's site is a recording, which solves nothing, and starting the solve does nothing here.
  ///
  /// @param element the one element of a single solve, or null for everything out of date
  public static void solvePreview(
      WorkspaceView view, String element, List<Waiting> waiting, String command) {
    var findings =
        waiting.stream()
            .map(item ->
                new LanguageServer.Diagnostic(
                    "site.ae",
                    0,
                    0,
                    1,
                    3,
                    item.cause().equals("dependency") ? "AE3003" : "AE3005",
                    "",
                    item.cause(),
                    "The solved data for " + item.element() + " is out of date.",
                    null,
                    "",
                    "",
                    item.element(),
                    true,
                    "pending"))
            .toList();
    var engine =
        (LanguageServer)
            Proxy.newProxyInstance(
                LanguageServer.class.getClassLoader(),
                new Class<?>[] {LanguageServer.class},
                (proxy, method, args) ->
                    method.getName().equals("state") ? LanguageServer.State.READY : findings);
    var content =
        element == null
            ? SolveContent.outOfDate(engine, command, null)
            : SolveContent.element(engine, element, command, null);
    for (var child : view.getComponents())
      if (child instanceof SolvePreview preview) preview.ask(() -> content, () -> {}, () -> {});
  }

  /// A canvas tool as an extension declares it.
  ///
  /// @param reason why the tool cannot start, or null when it can
  public record Tool(String title, String icon, String reason) {}

  /// Puts tools beside the preview the way a loaded extension's toolbar group does, with the first
  /// one in use. No extension runs, so pressing a tool does nothing.
  public static void extensionTools(WorkspaceView view, String extension, List<Tool> tools) {
    var commands = new ArrayList<ExtensionCommand>();
    for (var tool : tools) {
      var id =
          "extension."
              + extension.toLowerCase(java.util.Locale.ROOT)
              + ".action."
              + tool.title().toLowerCase(java.util.Locale.ROOT).replace(' ', '-');
      boolean inUse = commands.isEmpty();
      view.siteActions()
          .register(
              SiteActions.SiteAction.of(id, tool.title(), () -> {}).availableWhen(tool::reason));
      commands.add(
          new ExtensionCommand(id, tool.title(), tool.title(), tool.icon(), null, () -> inUse));
    }
    view.workspaceToolbar()
        .extensionGroups(
            List.of(new WorkspaceToolbar.ExtensionGroup("sample", extension, commands)));
  }
}
