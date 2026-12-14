package org.assemblyengine.studio.workspace;

import javax.swing.JComponent;

/// The built-in panes in the redesigned regions. The left is one task slot that the rail switches:
/// Site, Inspector, Plan, Review, Agent and Annotations, in the rail's order. Run and Findings
/// share the drawer under the editor and the preview. The right holds only a deliberate pin or an
/// extension's pane, so it starts empty.
final class WorkspacePanes {
  private WorkspacePanes() {}

  static void register(
      PaneRegistry panes,
      JComponent tree,
      JComponent editor,
      JComponent runPane,
      JComponent inspector,
      JComponent agent,
      JComponent view3d,
      JComponent review,
      JComponent planPane,
      JComponent annotations,
      JComponent findings) {
    panes.register(
        new PaneSpec("site", "Site", "tree", PaneRegion.LEFT, 0, true, true, "view.site", tree));
    panes.register(
        new PaneSpec(
            "editor",
            "Editor",
            "design-file",
            PaneRegion.CENTER,
            1,
            false,
            false,
            "view.editor",
            editor));
    panes.register(
        new PaneSpec(
            "run", "Run", "command", PaneRegion.BOTTOM, 0, true, true, "view.runs", runPane));
    if (findings != null)
      panes.register(
          new PaneSpec(
              "findings",
              "Findings",
              "findings",
              PaneRegion.BOTTOM,
              1,
              true,
              true,
              "view.findings",
              findings));
    panes.register(
        new PaneSpec(
            "inspector",
            "Inspector",
            "inspect",
            PaneRegion.LEFT,
            1,
            true,
            true,
            "view.inspector",
            inspector));
    panes.register(
        new PaneSpec(
            "agent", "Agent", "agent", PaneRegion.LEFT, 4, true, true, "view.agent", agent));
    panes.register(
        new PaneSpec(
            "view3d", "Preview", "axes", PaneRegion.CENTER, 1, true, true, "view.3d", view3d));
    panes.register(
        new PaneSpec(
            "review", "Review", "proposal", PaneRegion.LEFT, 3, true, true, "view.review", review));
    panes.register(
        new PaneSpec(
            "plan", "Plan", "plan", PaneRegion.LEFT, 2, true, true, "view.plan", planPane));
    panes.register(
        new PaneSpec(
            "annotations",
            "Annotations",
            "annotation",
            PaneRegion.LEFT,
            5,
            true,
            true,
            "view.annotations",
            annotations));
  }
}
