package org.assemblyengine.studio.workspace;

import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.studio.actions.SiteActions;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.workspace.drawing.ExtensionCommand;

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
