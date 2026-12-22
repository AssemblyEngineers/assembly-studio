package org.assemblyengine.studio.capture;

import java.awt.Container;
import java.awt.Dimension;
import java.awt.Point;
import java.util.ArrayList;
import java.util.List;
import javax.swing.JLabel;
import javax.swing.JTextArea;
import org.assemblyengine.studio.capture.CaptureScenario.SiteKind;
import org.assemblyengine.studio.capture.CaptureScenario.Steps;
import org.assemblyengine.studio.view3d.PreviewPoints;
import org.assemblyengine.studio.workspace.WorkspaceParts;
import org.assemblyengine.studio.workspace.editor.FileTabs;

/// Every scenario the capture run knows. Add one here when a surface gains a state that a reader
/// would want to see before and after a visual change.
final class CaptureScenarios {
  private static final Dimension SMALL = new Dimension(1280, 800);
  private static final Dimension LAPTOP = new Dimension(1440, 900);
  private static final Dimension LARGE_LAPTOP = new Dimension(1728, 1117);
  private static final Dimension DESKTOP = new Dimension(1920, 1080);
  private static final List<Dimension> EVERY_SIZE = List.of(SMALL, LAPTOP, LARGE_LAPTOP, DESKTOP);

  private static final String DECK = "platform_deck";

  private final List<CaptureScenario> scenarios = new ArrayList<>();

  private CaptureScenarios() {
    workspaces();
    extensions();
    tasks();
    plans();
    preview();
    overlays();
    otherSites();
  }

  static List<CaptureScenario> all() {
    return List.copyOf(new CaptureScenarios().scenarios);
  }

  private void add(String name, String shows, List<Dimension> sizes, Steps steps) {
    add(name, shows, SiteKind.RAILWAY, sizes, steps);
  }

  private void add(String name, String shows, SiteKind site, List<Dimension> sizes, Steps steps) {
    scenarios.add(new CaptureScenario(name, shows, site, sizes, steps));
  }

  private void workspaces() {
    add("workspace", "The window as a site first opens", EVERY_SIZE, stage -> {});
    add(
        "selected",
        "One element selected in the source, the site tree and the 3D view",
        EVERY_SIZE,
        stage -> select(stage, DECK));
    add(
        "source",
        "Source filling the work area",
        List.of(LAPTOP),
        stage -> {
          select(stage, DECK);
          stage.run("studio.source");
        });
    add(
        "no-sidebar",
        "The task sidebar closed, leaving source and preview",
        List.of(SMALL, LAPTOP),
        stage -> {
          select(stage, DECK);
          stage.edt(() -> WorkspaceParts.close(stage.workspace(), "site"));
        });
  }

  private void extensions() {
    add(
        "extension-tools",
        "An extension's drawing tools beside the 3D view, with one in use",
        List.of(SMALL, LAPTOP),
        this::addTerrainTools);
    add(
        "extension-tools-short",
        "The same tools when Findings leaves the 3D view short",
        List.of(SMALL),
        stage -> {
          addTerrainTools(stage);
          stage.run("view.findings");
        });
    add(
        "palette-fit",
        "The site after Fit to site, framed in the room beside the drawing tools",
        List.of(SMALL, LAPTOP),
        stage -> {
          addTerrainTools(stage);
          stage.run("view.zoom-reset");
        });
    add(
        "palette-frame",
        "The selected element after Frame selection, framed beside the drawing tools",
        List.of(SMALL, LAPTOP),
        stage -> {
          addTerrainTools(stage);
          frameSelection(stage);
        });
  }

  /// The titles, icons and order that Earthworks declares, so the strip is as full as it gets.
  private void addTerrainTools(CaptureStage stage) throws Exception {
    select(stage, DECK);
    var unsolved = "Solve the selected earthwork to draw a section through its surface.";
    var tools =
        List.of(
            new WorkspaceParts.Tool("Area", "area", null),
            new WorkspaceParts.Tool("Pad", "area", null),
            new WorkspaceParts.Tool("Terrace", "terrace", null),
            new WorkspaceParts.Tool("Landform", "landform", null),
            new WorkspaceParts.Tool("Water body", "water", null),
            new WorkspaceParts.Tool("Smoothing area", "smooth", null),
            new WorkspaceParts.Tool("Keep area", "keep", null),
            new WorkspaceParts.Tool("Section", "section", unsolved),
            new WorkspaceParts.Tool("Solve", "solve", null));
    stage.edt(() -> WorkspaceParts.extensionTools(stage.workspace(), "Earthworks", tools));
  }

  private void plans() {
    add(
        "plans",
        "The plan and what it would change",
        List.of(LAPTOP),
        stage -> stage.run("view.plan"));
    add(
        "plan-changes",
        "The first change of the open plan, in the 3D view",
        List.of(LAPTOP),
        stage -> {
          stage.run("view.plan");
          stage.run("plan.show-in-preview");
          stage.await(
              "the plan's changes",
              () -> stage.workspace().unavailableReason("scene.next-change") == null);
          stage.run("scene.next-change");
          stage.run("scene.show-split");
        });
    add(
        "plan-history",
        "What was applied to the world",
        List.of(LAPTOP),
        stage -> stage.run("plan.show-history"));
    add(
        "material",
        "The current design's plan materials",
        List.of(LAPTOP),
        stage -> {
          stage.run("view.material");
          // The count runs off the event thread, and the pane says nothing of it until it starts,
          // so wait for a total rather than for the progress line to go.
          stage.await(
              "the material count", () -> CaptureStage.mentions(stage.frame(), "Cells to write"));
        });
  }

  private void tasks() {
    add(
        "agent",
        "A finished agent conversation",
        List.of(SMALL, LAPTOP, DESKTOP),
        stage -> stage.run("view.agent"));
    add(
        "agent-working",
        "An agent partway through a step",
        SiteKind.AGENT_WORKING,
        List.of(SMALL, LAPTOP),
        stage -> {
          startAgentTurn(stage);
          stage.await("the agent to name its step", () -> namesStep(stage));
        });
    add(
        "agent-asking",
        "An agent waiting for permission to run a command",
        SiteKind.AGENT_ASKING,
        List.of(SMALL, LAPTOP),
        stage -> {
          startAgentTurn(stage);
          stage.await("the permission card", () -> available(stage, "agent.allow"));
        });
    add(
        "notes",
        "Notes placed in the world",
        List.of(LAPTOP),
        stage -> stage.run("view.annotations"));
    add(
        "review",
        "Review with no proposal waiting",
        List.of(LAPTOP, DESKTOP),
        stage -> stage.run("view.review"));
    add("explore", "Tools and extensions", List.of(LAPTOP), stage -> stage.run("studio.explore"));
    add(
        "inspector",
        "The selected element's fields",
        List.of(SMALL, LAPTOP, DESKTOP),
        stage -> {
          select(stage, DECK);
          stage.run("view.inspector");
        });
    add(
        "findings",
        "The findings drawer below the work",
        List.of(SMALL, LAPTOP, DESKTOP),
        stage -> stage.run("view.findings"));
    add(
        "run",
        "Recorded command output",
        List.of(LAPTOP, DESKTOP),
        stage -> stage.run("view.runs"));
  }

  private void preview() {
    add(
        "view-top",
        "The Top view at the platform's layer",
        List.of(LAPTOP),
        stage -> {
          select(stage, DECK);
          stage.run("scene.mode-plan");
          stage.run("view.show-selection");
        });
    add(
        "view-side",
        "The Side view through the platform",
        List.of(LAPTOP),
        stage -> {
          select(stage, DECK);
          stage.run("scene.mode-elevation");
        });
    add(
        "view-profile",
        "Ground, road and tunnel heights",
        List.of(LAPTOP),
        stage -> stage.run("scene.mode-profile"));
    add(
        "view-render",
        "Rendered images of a plan",
        List.of(LAPTOP),
        stage -> {
          stage.run("scene.mode-render");
          stage.await(
              "the renders to load", () -> !CaptureStage.says(stage.frame(), "Loading renders"));
        });
    add(
        "view-expanded",
        "The 3D view filling the work area",
        List.of(LAPTOP, DESKTOP),
        stage -> {
          select(stage, DECK);
          stage.edt(() -> WorkspaceParts.maximize(stage.workspace(), "view3d"));
        });
    add(
        "view-hover",
        "The pointer over the platform",
        List.of(LAPTOP),
        stage -> {
          var pane = WorkspaceParts.preview(stage.workspace());
          stage.capture(1);
          // The middle of the platform's box, wherever the opening camera has put it.
          var over = new Point[1];
          stage.edt(() -> over[0] = PreviewPoints.over(pane, 128, 65, -36));
          stage.hover(pane, over[0]);
        });
  }

  private void overlays() {
    add("palette", "The command palette", List.of(LAPTOP), stage -> stage.open("app.palette"));
    add("settings", "Settings", List.of(LAPTOP), stage -> stage.open("app.settings"));
    add(
        "site-menu",
        "The context menu of a design file",
        List.of(LAPTOP),
        stage -> {
          var tree = stage.siteTree();
          stage.secondaryClick(tree, new Point(tree.getWidth() / 3, tree.getHeight() / 6));
        });
    add(
        "element-menu",
        "The context menu of an element",
        List.of(LAPTOP),
        stage -> {
          var tree = stage.siteTree();
          var at = new Point[1];
          stage.edt(() -> {
            for (int row = 0; row < tree.getRowCount(); row++) tree.expandRow(row);
            // Elements are the deepest rows, under their design file.
            int deepest = -1;
            for (int row = 0; row < tree.getRowCount(); row++) {
              int depth = tree.getPathForRow(row).getPathCount();
              if (deepest < 0 || depth > tree.getPathForRow(deepest).getPathCount()) deepest = row;
            }
            var bounds = tree.getRowBounds(deepest);
            at[0] = new Point(bounds.x + bounds.width / 2, bounds.y + bounds.height / 2);
          });
          stage.secondaryClick(tree, at[0]);
        });
    add(
        "tab-menu",
        "The context menu of an editor tab",
        List.of(LAPTOP),
        stage -> {
          var tree = stage.siteTree();
          stage.edt(() ->
              tree.setSelectionPath(
                  tree.getClosestPathForLocation(tree.getWidth() / 3, tree.getHeight() / 6)));
          stage.run("file.open-design");
          var tabs = new FileTabs[1];
          stage.await(
              "an open file's tab",
              () -> {
                tabs[0] = fileTabs(stage.frame().getContentPane());
                return tabs[0] != null && tabs[0].getTabCount() > 0;
              });
          var at = new Point[1];
          stage.edt(() -> {
            var bounds = tabs[0].getBoundsAt(0);
            at[0] = new Point(bounds.x + bounds.width / 2, bounds.y + bounds.height / 2);
          });
          stage.secondaryClick(tabs[0], at[0]);
        });
    add("layout-menu", "The layout menu", List.of(LAPTOP), stage -> stage.run("studio.layouts"));
    add(
        "canvas-menu",
        "The 3D view's menu on an element, led by the element's name",
        SiteKind.PAVILION,
        List.of(LAPTOP),
        stage -> {
          select(stage, "ridge");
          frameSelection(stage);
          // Frame selection centers the ridge in the view, so the middle of the canvas is on it.
          rightClickCanvas(stage, 0.5, 0.5);
        });
    add(
        "canvas-menu-empty",
        "The 3D view's menu on empty space, with the view's commands alone",
        SiteKind.PAVILION,
        List.of(LAPTOP),
        // Sky near the top of the canvas, clear of the controls and of the pavilion.
        stage -> rightClickCanvas(stage, 0.55, 0.12));
  }

  /// Slides the selection out of the 3D view and brings it back with Frame selection, which the app
  /// offers only while the selection is out of view or covered.
  private static void frameSelection(CaptureStage stage) throws Exception {
    var pane = WorkspaceParts.preview(stage.workspace());
    stage.edt(() -> pane.pan(2.0 * pane.getWidth(), 0));
    stage.run("view.show-selection");
  }

  /// Right-clicks the 3D view at a fraction of its width and height, once its frame is current, so
  /// the click picks what the builder would see there.
  private static void rightClickCanvas(CaptureStage stage, double across, double down)
      throws Exception {
    stage.capture(1);
    var pane = WorkspaceParts.preview(stage.workspace());
    var at = new Point[1];
    stage.edt(
        () -> at[0] = new Point((int) (pane.getWidth() * across), (int) (pane.getHeight() * down)));
    stage.secondaryClick(pane, at[0]);
  }

  private static FileTabs fileTabs(Container root) {
    for (var child : root.getComponents()) {
      if (child instanceof FileTabs tabs && tabs.isShowing()) return tabs;
      var match = child instanceof Container nested ? fileTabs(nested) : null;
      if (match != null) return match;
    }
    return null;
  }

  private void otherSites() {
    add("pavilion", "The sample as Welcome opens it", SiteKind.PAVILION, EVERY_SIZE, stage -> {});
    add(
        "pavilion-selected",
        "The sample's roof ridge selected",
        SiteKind.PAVILION,
        List.of(LAPTOP, DESKTOP),
        stage -> select(stage, "ridge"));
    add(
        "empty-site",
        "A new site with no design and no engine",
        SiteKind.EMPTY,
        List.of(SMALL, LAPTOP),
        CaptureStage::dismissDialog);
    add(
        "deep-site",
        "Long names and deep folders",
        SiteKind.DEEP,
        List.of(SMALL, LAPTOP),
        CaptureStage::dismissDialog);
    add(
        "trust",
        "The question a new site asks before its engine runs",
        SiteKind.DEEP,
        List.of(LAPTOP),
        stage -> {});
    add(
        "welcome",
        "The window shown with no site open",
        SiteKind.WELCOME,
        List.of(SMALL, LAPTOP),
        stage -> {});
  }

  /// Connects the site's stand-in agent, asks it for a change and waits until its turn has begun.
  private static void startAgentTurn(CaptureStage stage) throws Exception {
    stage.dismissDialog();
    stage.run("view.agent");
    stage.await("the agent to be found", () -> available(stage, "agent.start"));
    stage.run("agent.start");
    stage.await("the agent to connect", () -> available(stage, "agent.new-conversation"));
    stage.edt(() ->
        stage
            .named(JTextArea.class, "agentComposer")
            .setText("Raise the roof one block. The headroom under the eaves looks tight."));
    stage.run("agent.send");
    stage.await("the agent's turn to begin", () -> available(stage, "agent.cancel"));
  }

  private static boolean namesStep(CaptureStage stage) {
    var step = stage.named(JLabel.class, "agentTurnCommand");
    return step != null && !step.getText().isBlank();
  }

  private static boolean available(CaptureStage stage, String action) {
    return stage.workspace().unavailableReason(action) == null;
  }

  private static void select(CaptureStage stage, String element) throws Exception {
    stage.edt(() -> stage.workspace().reveal(element));
  }
}
