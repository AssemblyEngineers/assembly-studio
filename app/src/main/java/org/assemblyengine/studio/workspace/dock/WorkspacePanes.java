package org.assemblyengine.studio.workspace.dock;

import javax.swing.JComponent;
import org.jspecify.annotations.Nullable;

/// The rail switches the left task slot among Site, Inspector, Plan, Review, Agent and Annotations,
/// in that order. Run and Findings share the drawer below the editor and preview. The right starts
/// empty so it is available for a pane the user pins or an extension contributes.
public final class WorkspacePanes {
  /// The id of the profile panel, a drawer pane that a site has only while something supplies a
  /// profile.
  public static final String PROFILE = "profile";

  private WorkspacePanes() {}

  /// The profile panel, which shares the drawer with Run and Findings.
  public static PaneSpec profile(JComponent component) {
    return new PaneSpec(
        PROFILE,
        "Profile",
        "elevation",
        PaneRegion.BOTTOM,
        2,
        true,
        true,
        "view.profile-panel",
        component);
  }

  public static void register(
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
      @Nullable JComponent findings) {
    panes.register(
        new PaneSpec(
            "site",
            "World".equals(tree.getName()) ? "World" : "Site",
            "tree",
            PaneRegion.LEFT,
            0,
            true,
            true,
            "view.site",
            tree));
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
