package org.assemblyengine.studio.capture;

import static java.nio.file.StandardOpenOption.APPEND;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.EventQueue;
import java.awt.Point;
import java.awt.Window;
import java.awt.event.ActionEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.IntStream;
import javax.swing.AbstractButton;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.MenuSelectionManager;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.capture.CaptureScenario.SiteKind;
import org.assemblyengine.studio.capture.CaptureScenario.Steps;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.extensions.ModuleContext;
import org.assemblyengine.studio.kits.KitEditor;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.ServeRefusal;
import org.assemblyengine.studio.schematic.SchematicView;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.QuickPicker;
import org.assemblyengine.studio.view3d.Camera;
import org.assemblyengine.studio.view3d.KitPreviewFixtures;
import org.assemblyengine.studio.view3d.PreviewPoints;
import org.assemblyengine.studio.view3d.PreviewReadiness;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.workspace.WorkspaceParts;
import org.assemblyengine.studio.workspace.editor.FileTabs;
import org.assemblyengine.studio.workspace.plan.CaptureCheckForm;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.assemblyengine.studio.workspace.worldchange.MutationPanel;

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
    extensionOverlays();
    stations();
    kitSettings();
    seeThrough();
    profilePanel();
    proposedEdits();
    surveys();
    kits();
    solves();
    refusedApplies();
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

  /// The test extension's two overlays over the pavilion: a dashed clearance line with its height,
  /// the box of an opening, a support to pick, and a switch in the key for each layer.
  private void extensionOverlays() {
    // The site's cells and its extension need the pinned Engine, which not every checkout has.
    if (System.getenv("AE_TEST_RUNTIME") == null) return;
    add(
        "overlay-3d",
        "An extension's dashed line, label, box and marker in 3D, with its layers in the key",
        SiteKind.EXTENSION,
        List.of(SMALL, LAPTOP),
        CaptureScenarios::showOverlays);
    add(
        "overlay-top",
        "The same geometry where it crosses layer 5 in Top",
        SiteKind.EXTENSION,
        List.of(SMALL, LAPTOP),
        stage -> {
          frameOverlays(stage);
          stage.run("scene.mode-plan");
          var pane = WorkspaceParts.preview(stage.workspace());
          stage.edt(() -> {
            pane.sliceView().setLayerY(5);
            pane.sliceView().fit();
          });
        });
    add(
        "overlay-side",
        "The same geometry where it crosses section 6 in Side",
        SiteKind.EXTENSION,
        List.of(SMALL, LAPTOP),
        stage -> {
          frameOverlays(stage);
          stage.run("scene.mode-elevation");
          var pane = WorkspaceParts.preview(stage.workspace());
          stage.edt(() -> {
            // The marker for Top's layer stays clear of the dashed line at height 5.5.
            pane.sliceView().setLayerY(2);
            pane.sliceView().setSectionZ(6);
            pane.sliceView().fit();
          });
        });
    add(
        "overlay-layer-off",
        "One layer switched off, its row still in the key",
        SiteKind.EXTENSION,
        List.of(SMALL, LAPTOP),
        stage -> {
          showOverlays(stage);
          var pane = WorkspaceParts.preview(stage.workspace());
          stage.edt(() -> pane.restoreHiddenOverlays(Set.of("fixture.test/guide")));
        });
    add(
        "overlay-layers-menu",
        "The layer switches as the command opens them",
        SiteKind.EXTENSION,
        List.of(SMALL, LAPTOP),
        stage -> {
          // At 1280 wide the source is in front, so the command has to bring the preview up.
          frameOverlays(stage);
          stage.run("view.overlay-layers");
        });
    add(
        "overlay-items",
        "The picker that reaches a pickable overlay item from the keyboard",
        SiteKind.EXTENSION,
        List.of(SMALL, LAPTOP),
        stage -> {
          showOverlays(stage);
          // The picker lists what the view has painted.
          stage.paintNow();
          stage.open("view.pick-overlay-item");
        });
  }

  /// A setting that names a kit, in each of its states. The list is opened by its button, as the
  /// Inspector opens it.
  private void kitSettings() {
    if (System.getenv("AE_TEST_RUNTIME") == null) return;
    kitSetting(
        "kit-setting-default",
        "An unset kit setting, with the default it will take",
        "plain_deck",
        "Default kit plain");
    kitSetting(
        "kit-setting", "A kit setting that names a kit of the site", "yard_deck", "Kit yard");
    add(
        "kit-setting-finding",
        "A kit setting whose kit another program has left with a finding",
        SiteKind.KIT_SETTINGS,
        List.of(SMALL, LAPTOP),
        stage -> {
          selectDeck(stage, "broken_deck");
          // Another program writes a legend that names a role the kit lacks.
          var kit = stage.folder().resolve("sites/test-extension/bay/data/kits/broken.aekit");
          Files.writeString(kit, Files.readString(kit).replace("e = edge }", "e = edge q = rim }"));
          awaitSaid(stage, "broken_deck", "finding");
        });
    add(
        "kit-setting-missing",
        "A kit setting whose file another program has deleted",
        SiteKind.KIT_SETTINGS,
        List.of(SMALL, LAPTOP),
        stage -> {
          selectDeck(stage, "gone_deck");
          // Another program deletes it.
          Files.delete(stage.folder().resolve("sites/test-extension/bay/data/kits/gone.aekit"));
          awaitSaid(stage, "gone_deck", "No file");
        });
    add(
        "kit-setting-used",
        "A kit opened from the setting that names it, its title saying how many elements use it",
        SiteKind.KIT_SETTINGS,
        List.of(SMALL, LAPTOP),
        stage -> {
          selectDeck(stage, "yard_deck");
          stage.await("the button that opens the kit", () -> opensKit(stage.frame()));
          stage.edt(() -> stage.named(AbstractButton.class, "open-field-kit").doClick(0));
          stage.await(
              "the title's count",
              () -> CaptureStage.says(stage.frame().getRootPane(), "Kit yard.aekit · 1 element"));
        });
    add(
        "kit-library",
        "A locked library's kit, which opens read-only and says why",
        SiteKind.KIT_SETTINGS,
        List.of(SMALL, LAPTOP),
        CaptureScenarios::openLibraryKit);
    typedKit(
        "kit-setting-typed-kind",
        "A kit setting with a typed file that is no kit, which is not written",
        "tables/rows.csv",
        "takes only a .aekit file");
    typedKit(
        "kit-setting-typed-missing",
        "A kit setting with a typed path where there is no file, which is not written",
        "kits/nowhere.aekit",
        "No file at this path");
    add(
        "kit-setting-list",
        "The list of kits a kit setting can name, the site's and a locked library's",
        SiteKind.KIT_SETTINGS,
        List.of(SMALL, LAPTOP),
        stage -> {
          selectDeck(stage, "yard_deck");
          stage.await("the list button", () -> stage.named(AbstractButton.class, BUTTON) != null);
          stage.open(
              "the list of kits", () -> stage.named(AbstractButton.class, BUTTON).doClick(0));
          // The names come from the engine after the files are listed, and until each has come
          // its row is titled with the file's name.
          stage.await(
              "the kits' names",
              () ->
                  Arrays.stream(Window.getWindows())
                      .filter(Window::isShowing)
                      .map(window -> CaptureStage.named(window, JList.class, "dataFileList"))
                      .filter(Objects::nonNull)
                      .anyMatch(CaptureScenarios::named));
        });
  }

  private static final String BUTTON = "choose-field-kit";

  /// Opens the default kit of the unset setting, which the component's locked library holds.
  private static void openLibraryKit(CaptureStage stage) throws Exception {
    selectDeck(stage, "plain_deck");
    stage.await("the button that opens the kit", () -> opensKit(stage.frame()));
    stage.edt(() -> stage.named(AbstractButton.class, "open-field-kit").doClick(0));
    stage.await(
        "why the kit is read-only",
        () -> CaptureStage.named(stage.frame(), JComponent.class, "kitReadOnly") != null);
  }

  /// Whether the `kit` setting's button would open its kit. It is there from the start, disabled,
  /// and pressing it does nothing until the engine has said what the value names.
  static boolean opensKit(Container root) {
    var open = CaptureStage.named(root, AbstractButton.class, "open-field-kit");
    return open != null && open.isEnabled();
  }

  /// Whether the list holds rows, and the engine has named the kit of every file among them.
  private static boolean named(JList<?> list) {
    var model = list.getModel();
    return model.getSize() > 1
        && IntStream.range(0, model.getSize())
            .mapToObj(index -> model.getElementAt(index).toString())
            .noneMatch(row -> row.contains("kit=Optional.empty"));
  }

  private void typedKit(String name, String shows, String path, String words) {
    add(
        name,
        shows,
        SiteKind.KIT_SETTINGS,
        List.of(SMALL, LAPTOP),
        stage -> {
          selectDeck(stage, "yard_deck");
          awaitSaid(stage, "yard_deck", "Kit yard");
          stage.edt(() -> {
            var field = stage.named(JTextField.class, "field-kit");
            field.setText(path);
            field.postActionEvent();
          });
          awaitSaid(stage, "yard_deck", words);
        });
  }

  private void kitSetting(String name, String shows, String deck, String words) {
    add(
        name,
        shows,
        SiteKind.KIT_SETTINGS,
        List.of(SMALL, LAPTOP),
        stage -> {
          selectDeck(stage, deck);
          awaitSaid(stage, deck, words);
        });
  }

  /// What the setting says about its kit comes back from the engine. A build from before the
  /// setting had a control has nothing to wait for.
  private static void awaitSaid(CaptureStage stage, String deck, String words) throws Exception {
    stage.await(
        "what the setting says of " + deck,
        () ->
            stage.named(AbstractButton.class, "open-field-kit") == null
                || CaptureStage.mentions(stage.frame().getRootPane(), words));
  }

  private static void selectDeck(CaptureStage stage, String deck) throws Exception {
    // The elements come with the first design check, so the deck is selected until it is shown.
    stage.run("view.inspector");
    stage.await(
        "the settings of " + deck,
        () -> {
          stage.workspace().reveal("bay." + deck);
          return stage.named(JComponent.class, "field-kit") != null
              || stage.named(AbstractButton.class, "addSetting") != null;
        });
  }

  /// The test extension's `span` tool: a road picked in the view, then two stations along its walk.
  private void stations() {
    // The extension needs the pinned Engine, which not every checkout has.
    if (System.getenv("AE_TEST_RUNTIME") == null) return;
    add(
        "station-pick",
        "A tool that asks for a road and two stations, just started",
        SiteKind.SPAN,
        List.of(LAPTOP),
        CaptureScenarios::startSpan);
    add(
        "station-span",
        "From set and the span to the pointer marked on a curved walk, in 3D",
        SiteKind.SPAN,
        List.of(SMALL, LAPTOP),
        stage -> {
          startSpan(stage);
          var pane = WorkspaceParts.preview(stage.workspace());
          // The road is picked by clicking the cells the sample clears.
          stage.click(pane, scenePoint(stage, pane, 4.5, 3, 5.5));
          awaitStations(stage, "From station");
          stage.click(pane, scenePoint(stage, pane, 5.5, 4.5, 6.5));
          awaitStations(stage, "To station");
          stage.hover(pane, scenePoint(stage, pane, 13.5, 4.5, 9.5));
        });
    add(
        "station-span-top",
        "The same span in Top",
        SiteKind.SPAN,
        List.of(SMALL, LAPTOP),
        stage -> {
          startSpan(stage);
          // Top draws no cells for the sample, which only clears, so it is picked from Site.
          pickSample(stage);
          stage.run("scene.mode-plan");
          var pane = WorkspaceParts.preview(stage.workspace());
          stage.edt(() -> {
            pane.sliceView().setLayerY(3);
            pane.sliceView().fit();
          });
          var top = CaptureStage.ask(pane::sliceView);
          stage.click(top, planPoint(top, 5, 6));
          awaitStations(stage, "To station");
          stage.hover(top, planPoint(top, 13, 9));
        });
    add(
        "station-span-side",
        "The same span in Side",
        SiteKind.SPAN,
        List.of(SMALL, LAPTOP),
        stage -> {
          startSpan(stage);
          pickSample(stage);
          stage.run("scene.mode-elevation");
          var pane = WorkspaceParts.preview(stage.workspace());
          stage.edt(() -> {
            pane.sliceView().setSectionZ(6);
            pane.sliceView().fit();
          });
          var side = CaptureStage.ask(pane::sliceView);
          stage.click(side, sidePoint(side, 5, 4, 6));
          awaitStations(stage, "To station");
          stage.hover(side, sidePoint(side, 13, 4, 9));
        });
    add(
        "station-range-dialog",
        "The range dialog of the same tool, the path that types the numbers",
        SiteKind.SPAN,
        List.of(LAPTOP),
        stage -> {
          startSpan(stage);
          pickSample(stage);
          stage.await("the range command", () -> canRun(stage, "tools.range"));
          stage.open("tools.range");
        });
  }

  /// Picks the sample through the pick editor, as a person who selects it in Site would.
  private static void pickSample(CaptureStage stage) throws Exception {
    stage.edt(() -> stage.workspace().reveal("bay.sample"));
    stage.await("the pick command", () -> canRun(stage, "tools.pick"));
    stage.run("tools.pick");
    stage.await("the selected road", () -> canRun(stage, "tools.pick-selected"));
    stage.run("tools.pick-selected");
    // With the pick editor open, the pick command previews the selection.
    stage.run("tools.pick");
    awaitStations(stage, "From station");
  }

  private static boolean canRun(CaptureStage stage, String action) {
    return stage.workspace().unavailableReason(action) == null;
  }

  private static void startSpan(CaptureStage stage) throws Exception {
    var pane = WorkspaceParts.preview(stage.workspace());
    stage.await("the design's outlines", () -> pane.outlinesExtent() != null);
    stage.edt(() -> {
      WorkspaceParts.maximize(stage.workspace(), "view3d");
      pane.moveTo(new Camera(8, 4, 9, Math.toRadians(195), Math.toRadians(55), 24));
    });
    stage.edt(() -> stage.workspace().reveal("bay.crossing"));
    var actions = stage.workspace().siteActions();
    stage.await(
        "the span tool",
        () ->
            actions.actions().stream()
                .anyMatch(action -> action.name().equals("Span") && canRun(stage, action.id())));
    var span =
        CaptureStage.ask(() ->
            actions.actions().stream()
                .filter(action -> action.name().equals("Span"))
                .findFirst()
                .orElseThrow()
                .id());
    stage.run(span);
    stage.await("the tool's session", () -> canRun(stage, "tools.cancel"));
  }

  private static void awaitStations(CaptureStage stage, String heading) throws Exception {
    stage.await(heading, () -> CaptureStage.mentions(stage.frame().getRootPane(), heading));
  }

  /// Where the 3D view draws a point of the world.
  private static Point scenePoint(CaptureStage stage, View3dPane pane, double x, double y, double z)
      throws Exception {
    // The pixel is read from the projection of the frame on screen.
    stage.capture(1);
    return CaptureStage.ask(() -> {
      var m = pane.viewProjection();
      double w = m[3] * x + m[7] * y + m[11] * z + m[15];
      double across = (m[0] * x + m[4] * y + m[8] * z + m[12]) / w;
      double up = (m[1] * x + m[5] * y + m[9] * z + m[13]) / w;
      return new Point(
          (int) Math.round((across + 1) * pane.getWidth() / 2),
          (int) Math.round((1 - up) * pane.getHeight() / 2));
    });
  }

  /// The middle of a cell as Top draws it.
  private static Point planPoint(SchematicView top, long x, long z) throws Exception {
    return CaptureStage.ask(() -> {
      var middle = top.placementPixel(x, 3, z);
      return new Point((int) middle[0], (int) middle[1]);
    });
  }

  /// The middle of a cell as Side draws it.
  private static Point sidePoint(SchematicView side, long x, long y, long z) throws Exception {
    return CaptureStage.ask(() -> {
      var middle = side.placementPixel(x, y, z);
      return new Point((int) middle[0], (int) middle[1]);
    });
  }

  /// See-through to a run of cells 200 blocks long buried 25 blocks under flat ground.
  private void seeThrough() {
    // The site's cells need the pinned Engine, which not every checkout has.
    if (System.getenv("AE_TEST_RUNTIME") == null) return;
    add(
        "see-through-element",
        "A buried run seen end to end through the ground in front of it",
        SiteKind.TUNNEL,
        List.of(SMALL, LAPTOP),
        CaptureScenarios::seeThroughRun);
    add(
        "see-through-menu",
        "The view options with see-through to the selection checked",
        SiteKind.TUNNEL,
        List.of(SMALL, LAPTOP),
        stage -> {
          seeThroughRun(stage);
          stage.capture(1);
          var more = stage.named(AbstractButton.class, "previewOptions");
          stage.edt(() -> {
            more.doClick();
            alignRight(more);
          });
        });
  }

  // The options open rightward from a button at the window's edge. A screen with room beyond the
  // window would leave them there, outside the capture.
  private static void alignRight(AbstractButton under) {
    var open = MenuSelectionManager.defaultManager().getSelectedPath();
    var popup = (JPopupMenu) open[0];
    var at = under.getLocationOnScreen();
    popup.setLocation(at.x + under.getWidth() - popup.getWidth(), at.y + under.getHeight());
  }

  private static void seeThroughRun(CaptureStage stage) throws Exception {
    var pane = WorkspaceParts.preview(stage.workspace());
    stage.await("the design's outlines", () -> pane.outlinesExtent() != null);
    select(stage, "bay.rail_tunnel");
    stage.edt(() -> WorkspaceParts.maximize(stage.workspace(), "view3d"));
    stage.run("scene.mode-3d");
    stage.edt(
        () -> pane.moveTo(new Camera(128, 40, 31, Math.toRadians(20), Math.toRadians(32), 190)));
    stage.await("the run to check", () -> pane.seeThroughSelectionUnavailable() == null);
    // Finish the terrain upload before asking the renderer for a second view through it.
    stage.await("the world to load", () -> !available(stage, "scene.cancel-loading"));
    stage.awaitScene("the terrain before see-through", pane);
    stage.run("scene.see-through-selection");
    stage.await("the element's cells", () -> PreviewReadiness.seesElement(pane));
  }

  /// The review of a solve that edits the design.
  private void proposedEdits() {
    // The same extension site as the overlays, so it needs the same pinned Engine.
    if (System.getenv("AE_TEST_RUNTIME") == null) return;
    add(
        "review-proposed-protection",
        "A solve's proposed protection in Review: its text in the pane and its box in 3D",
        SiteKind.LINK,
        List.of(SMALL, LAPTOP),
        CaptureScenarios::showProposedProtection);
  }

  private static void showProposedProtection(CaptureStage stage) throws Exception {
    var pane = WorkspaceParts.preview(stage.workspace());
    stage.await("the design's outlines", () -> pane.outlinesExtent() != null);
    stage.await("the link to be out of date", () -> available(stage, "solve.out-of-date"));
    stage.run("solve.out-of-date");
    stage.await(
        "the solve preview to take a solve",
        () -> {
          var start = stage.named(JButton.class, "solvePreviewStart");
          return start != null && start.isEnabled();
        });
    stage.edt(() -> stage.named(JButton.class, "solvePreviewStart").doClick());
    stage.await("the proposal to review", () -> available(stage, "proposal.accept"));
    stage.run("scene.mode-3d");
    stage.edt(
        () -> pane.moveTo(new Camera(11, 5, 3.5, Math.toRadians(205), Math.toRadians(30), 34)));
  }

  /// The test extension's `copy_style` survey: its box being drawn, the job it starts and what it
  /// proposes.
  private void surveys() {
    // The same extension site as the overlays, so it needs the same pinned Engine.
    if (System.getenv("AE_TEST_RUNTIME") == null) return;
    var sizes = List.of(SMALL, LAPTOP);
    add(
        "survey-draw",
        "A survey's box being drawn, with two of its sides set and the third being typed",
        SiteKind.EXTENSION,
        sizes,
        stage -> {
          startSurveyBox(stage);
          typeSide(stage, "4", false);
        });
    add(
        "survey-running",
        "A survey that has started and not yet ended",
        SiteKind.EXTENSION_HELD,
        sizes,
        stage -> {
          runSurvey(stage);
          stage.await(
              "the survey to run",
              () -> CaptureStage.mentions(stage.frame().getRootPane(), "Running Copy Style."));
        });
    // Narrower than this, the tools and the extension's panel leave too little of the 3D view to
    // judge the outline by.
    var stopSizes = List.of(LARGE_LAPTOP, DESKTOP);
    add(
        "survey-stopped",
        "A survey that stopped, with the second of its places outlined in 3D",
        SiteKind.EXTENSION_STOPPED,
        stopSizes,
        stage -> {
          runSurvey(stage);
          showStop(stage, "extensionSolveNoticeClose", 1);
        });
    add(
        "survey-stopped-runs",
        "A stopped survey's report in Runs, with its one-cell place outlined in 3D",
        SiteKind.EXTENSION_STOPPED,
        stopSizes,
        stage -> {
          runSurvey(stage);
          // A running survey's notice has an action too, to stop it. Only a stopped one has Close.
          stage.await(
              "the survey to stop",
              () -> stage.named(JButton.class, "extensionSolveNoticeClose") != null);
          stage.edt(() -> stage.named(JButton.class, "extensionSolveNoticeAction").doClick());
          stage.await(
              "the report in Runs", () -> stage.named(JComponent.class, "runEvents") != null);
          // The notice's buttons go with it, which leaves the report's own.
          stage.edt(() -> stage.named(JButton.class, "extensionSolveNoticeClose").doClick());
          showStop(stage, "runEvents", 0);
        });
    add(
        "module-question",
        "A module's question while it can't be confirmed",
        SiteKind.EXTENSION,
        sizes,
        stage -> askModuleQuestion(stage, ""));
    add(
        "module-question-ready",
        "A module's question that can be confirmed",
        SiteKind.EXTENSION,
        sizes,
        stage -> askModuleQuestion(stage, "gatehouse"));
    add(
        "survey-review",
        "What a survey proposes, in Review and as a box in 3D",
        SiteKind.EXTENSION,
        sizes,
        stage -> {
          runSurvey(stage);
          stage.await("the proposal to review", () -> available(stage, "proposal.accept"));
          stage.run("scene.mode-3d");
          frameSurvey(stage);
        });
  }

  /// Starts the survey of a drawn box, sets its first corner and two of its sides, and leaves the
  /// drawing waiting for the third.
  private static void startSurveyBox(CaptureStage stage) throws Exception {
    var pane = WorkspaceParts.preview(stage.workspace());
    stage.await("the design's outlines", () -> pane.outlinesExtent() != null);
    var survey = ModuleContext.actionId("fixture.test", "survey-box");
    stage.await(
        "the survey command",
        () ->
            stage.workspace().siteActions().actions().stream()
                    .anyMatch(action -> action.id().equals(survey))
                && available(stage, survey));
    stage.run(survey);
    stage.run("scene.mode-3d");
    frameSurvey(stage);
    stage.await("the box drawing", () -> available(stage, "tools.draw"));
    stage.run("tools.draw");
    stage.edt(() -> {
      var point = drawingPoint(stage.frame().getRootPane());
      point.setText("2, 4, 4");
      point.postActionEvent();
    });
    typeSide(stage, "7", true);
    typeSide(stage, "5", true);
  }

  /// Draws the whole box and starts the survey from its preview.
  private static void runSurvey(CaptureStage stage) throws Exception {
    startSurveyBox(stage);
    typeSide(stage, "4", true);
    stage.await(
        "the survey preview",
        () -> {
          var start = stage.named(JButton.class, "solvePreviewStart");
          return start != null && start.isEnabled();
        });
    stage.edt(() -> stage.named(JButton.class, "solvePreviewStart").doClick());
  }

  /// Presses the Show button at `index` under the component named `under`, once it is there.
  private static void showStop(CaptureStage stage, String under, int index) throws Exception {
    var pane = WorkspaceParts.preview(stage.workspace());
    stage.await(
        "the survey to stop",
        () ->
            stage.named(JComponent.class, under) != null
                && stage.named(JButton.class, "stopShow") != null);
    stage.edt(() -> {
      var buttons = new ArrayList<JButton>();
      collect(stage.frame(), "stopShow", buttons);
      buttons.get(index).doClick(0);
    });
    stage.await("the place to be outlined", () -> pane.surveyStopForTest() != null);
  }

  private static void collect(Container root, String name, List<JButton> into) {
    for (var child : root.getComponents()) {
      if (!child.isVisible()) continue;
      if (child instanceof JButton button && name.equals(child.getName())) into.add(button);
      if (child instanceof Container nested) collect(nested, name, into);
    }
  }

  /// Asks a question as the test extension's module would, with `typed` in its first field.
  private static void askModuleQuestion(CaptureStage stage, String typed) throws Exception {
    var pane = WorkspaceParts.preview(stage.workspace());
    // The dialog leaves the window in sight, so the capture waits for the site behind it.
    stage.await(
        "the site to be drawn",
        () ->
            pane.outlinesExtent() != null
                && !available(stage, "scene.cancel-loading")
                && PreviewReadiness.current(pane));
    stage.await(
        "the extension to load", () -> WorkspaceParts.module(stage.workspace()).isPresent());
    stage.edt(() -> {
      var module = WorkspaceParts.module(stage.workspace()).orElseThrow();
      var name = module.controls().text("Name", typed);
      var rows = module.controls().number("Rows", 2, "");
      var form = new JPanel();
      form.setLayout(new BoxLayout(form, BoxLayout.Y_AXIS));
      form.add(module.controls().row("Name", name.component()).component());
      form.add(module.controls().row("Rows", rows.component()).component());
      module.ask(
          new Contributions.Question(
              "Copy the style of the selected structure",
              form,
              "Copy style",
              () -> name.value().isBlank() ? Optional.of("Enter a name.") : Optional.empty(),
              () -> {}));
    });
    stage.await("the question", () -> inDialog(stage, JButton.class, "dialogClose") != null);
  }

  private static void frameSurvey(CaptureStage stage) throws Exception {
    var pane = WorkspaceParts.preview(stage.workspace());
    stage.edt(
        () -> pane.moveTo(new Camera(5.5, 5, 6, Math.toRadians(205), Math.toRadians(32), 28)));
  }

  /// Types a side of the box with the canvas's own keys, then Enter when it is `set`.
  private static void typeSide(CaptureStage stage, String digits, boolean set) throws Exception {
    var pane = WorkspaceParts.preview(stage.workspace());
    stage.edt(() -> {
      for (char digit : digits.toCharArray()) measure(pane, "measurement.type." + (int) digit);
      if (set) measure(pane, "measurement.accept");
    });
  }

  private static void measure(JComponent canvas, String key) {
    canvas
        .getActionMap()
        .get(key)
        .actionPerformed(new ActionEvent(canvas, ActionEvent.ACTION_PERFORMED, key));
  }

  /// The field that takes a drawing's point as numbers, or null.
  private static JTextField drawingPoint(Container root) {
    for (var child : root.getComponents()) {
      if (child instanceof JTextField field) {
        var name = field.getAccessibleContext().getAccessibleName();
        if (name != null && name.startsWith("Drawing point")) return field;
      }
      var match = child instanceof Container nested ? drawingPoint(nested) : null;
      if (match != null) return match;
    }
    return null;
  }

  /// The test extension's bridge profile: a deck over a ground band with a support in each marker
  /// state.
  private void profilePanel() {
    // The same site as the overlays, so it needs the same pinned Engine.
    if (System.getenv("AE_TEST_RUNTIME") == null) return;
    var sizes = List.of(SMALL, LAPTOP);
    add(
        "profile-panel",
        "An extension's profile docked below the 3D view",
        SiteKind.EXTENSION,
        sizes,
        CaptureScenarios::showProfilePanel);
    add(
        "profile-picked",
        "A support picked from the keyboard, framed in 3D and marked on the profile",
        SiteKind.EXTENSION,
        sizes,
        stage -> {
          showProfilePanel(stage);
          pickProfileMarker(stage, "P4");
        });
    add(
        "profile-hover",
        "The pointer over the profile, with its station and height",
        SiteKind.EXTENSION,
        sizes,
        stage -> {
          showProfilePanel(stage);
          stage.paintNow();
          var chart = stage.named(Component.class, "profileChart");
          stage.hover(chart, new Point(chart.getWidth() / 3, chart.getHeight() / 3));
        });
    add(
        "profile-picker",
        "The picker that reaches a profile marker from the keyboard",
        SiteKind.EXTENSION,
        sizes,
        stage -> {
          showProfilePanel(stage);
          stage.open("view.pick-profile-marker");
        });
    add(
        "profile-mode",
        "The same profile as the preview's view",
        SiteKind.EXTENSION,
        sizes,
        stage -> {
          var pane = WorkspaceParts.preview(stage.workspace());
          stage.await("the extension's profile", pane::hasProfiles);
          stage.await("the design's outlines", () -> pane.outlinesExtent() != null);
          stage.run("scene.mode-profile");
        });
  }

  private static void showProfilePanel(CaptureStage stage) throws Exception {
    var pane = WorkspaceParts.preview(stage.workspace());
    stage.await("the extension's profile", pane::hasProfiles);
    stage.await("the design's outlines", () -> pane.outlinesExtent() != null);
    stage.await("the extension's layers", () -> pane.overlayLayersUnavailableReason() == null);
    stage.run("view.profile-panel");
    stage.run("scene.mode-3d");
    stage.edt(
        () -> pane.moveTo(new Camera(6, 4.5, 6, Math.toRadians(205), Math.toRadians(24), 17)));
  }

  private static void pickProfileMarker(CaptureStage stage, String label) throws Exception {
    stage.open("view.pick-profile-marker");
    stage.edt(() -> {
      for (var window : stage.frame().getOwnedWindows()) {
        if (!window.isShowing()) continue;
        var search = CaptureStage.named(window, JTextField.class, "profileMarkerSearch");
        if (search == null) continue;
        search.setText(label);
        ((QuickPicker<?>) SwingUtilities.getAncestorOfClass(QuickPicker.class, search))
            .chooseSelected();
      }
    });
  }

  // A narrow window holds the preview behind the source until a view command asks for it.
  private static void showOverlays(CaptureStage stage) throws Exception {
    frameOverlays(stage);
    stage.run("scene.mode-3d");
  }

  private static void frameOverlays(CaptureStage stage) throws Exception {
    var pane = WorkspaceParts.preview(stage.workspace());
    stage.await("the design's outlines", () -> pane.outlinesExtent() != null);
    stage.edt(() -> WorkspaceParts.maximize(stage.workspace(), "view3d"));
    stage.await("the extension's layers", () -> pane.overlayLayersUnavailableReason() == null);
    stage.edt(
        () -> pane.moveTo(new Camera(6, 4.5, 6, Math.toRadians(205), Math.toRadians(24), 17)));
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

  private void kits() {
    add(
        "kit-picker",
        "The site's kits, then a locked library's",
        SiteKind.KITS,
        List.of(LAPTOP),
        stage -> stage.open("file.open-kit"));
    add(
        "kit-grid",
        "A kit open on its grid, with one cell painted",
        SiteKind.KITS,
        List.of(SMALL, LAPTOP),
        stage -> {
          openKit(stage, "wall");
          awaitKit(stage, "kitGrid");
          stage.edt(() -> {
            var palette = stage.named(JList.class, "kitPalette");
            palette.setSelectedIndex(2);
            press(stage.named(JComponent.class, "kitGrid"), "SPACE");
          });
        });
    add(
        "kit-finding",
        "A kit that does not read, with its findings in place of a grid",
        SiteKind.KITS,
        List.of(SMALL, LAPTOP),
        stage -> {
          openKit(stage, "arch");
          awaitKit(stage, "kitFinding");
        });
    kitText();
    kitChanges();
    add(
        "kit-read-only",
        "A locked library's kit, open with no way to paint it",
        SiteKind.KITS,
        List.of(LAPTOP),
        stage -> {
          openKit(stage, "deck");
          awaitKit(stage, "kitGrid");
        });
    add(
        "kit-long-bay",
        "A section with a longer bay than the preview draws, which says so",
        SiteKind.KITS,
        List.of(SMALL, LAPTOP),
        stage -> {
          openKit(stage, "wall");
          awaitKit(stage, "kitGrid");
          stage.edt(() -> stage.named(JList.class, "kitSections").setSelectedIndex(1));
        });
    add(
        "kit-library-text",
        "A locked library's kit as text beside its grid, both read-only",
        SiteKind.KITS,
        List.of(SMALL, LAPTOP),
        stage -> {
          openKit(stage, "deck");
          awaitKit(stage, "kitGrid");
          stage.edt(() -> WorkspaceParts.openText(stage.workspace(), CaptureSites.libraryKit()));
          awaitKit(stage, "editorReadOnly");
        });
    kitPaints();
    kitPreview();
    kitDisk();
    add(
        "kit-engine-off",
        "A kit opened while the engine is not running",
        SiteKind.KITS,
        List.of(SMALL, LAPTOP),
        stage -> {
          stage.await("the engine", () -> available(stage, "language.disconnect"));
          stage.run("language.disconnect");
          openKit(stage, "wall");
          awaitKit(stage, "kitState");
        });
  }

  private void kitChanges() {
    add(
        "kit-new",
        "New kit, refusing a name a kit already has",
        SiteKind.KITS,
        List.of(SMALL, LAPTOP),
        stage -> {
          stage.await("New kit", () -> available(stage, "kit.new"));
          stage.open("kit.new");
          stage.edt(() -> {
            inDialog(stage, JTextField.class, "kitName").setText("wall");
            create(stage);
          });
          stage.await("the refusal", () -> inDialog(stage, JComponent.class, "kitProblem") != null);
        });
    add(
        "kit-empty",
        "A kit with no section yet, offering its first",
        SiteKind.KITS,
        List.of(SMALL, LAPTOP),
        CaptureScenarios::openEmptyKit);
    add(
        "kit-empty-unsaved",
        "A kit with a role and no section, not yet saved",
        SiteKind.KITS,
        List.of(SMALL, LAPTOP),
        stage -> {
          openEmptyKit(stage);
          stage.await("Add role", () -> available(stage, "kit.add-role"));
          stage.open("kit.add-role");
          stage.edt(() -> create(stage));
          awaitKit(stage, "kitSave");
        });
    kitSectionChanges();
  }

  private void kitSectionChanges() {
    add(
        "kit-section-new",
        "New section on a kit's grid",
        SiteKind.KITS,
        List.of(SMALL, LAPTOP),
        stage -> askOfWall(stage, "kit.new-section"));
    add(
        "kit-section-duplicate",
        "Duplicate section, which asks for the copy's name and size",
        SiteKind.KITS,
        List.of(SMALL, LAPTOP),
        stage -> askOfWall(stage, "kit.duplicate-section"));
    add(
        "kit-section-duplicate-smaller",
        "Duplicate section at a smaller size, saying how many painted cells it leaves out",
        SiteKind.KITS,
        List.of(SMALL, LAPTOP),
        stage -> {
          askOfWall(stage, "kit.duplicate-section");
          stage.edt(() -> inDialog(stage, JTextField.class, "kitHeight").setText("3"));
        });
    add(
        "kit-section-rename",
        "Rename section, with the element that names it",
        SiteKind.KITS,
        List.of(SMALL, LAPTOP),
        stage -> askOfNamedWall(stage, "kit.rename-section"));
    add(
        "kit-section-delete",
        "Delete section, warning of the element that names it",
        SiteKind.KITS,
        List.of(SMALL, LAPTOP),
        stage -> askOfNamedWall(stage, "kit.delete-section"));
    add(
        "kit-section-menu",
        "The section list's menu",
        SiteKind.KITS,
        List.of(SMALL, LAPTOP),
        stage -> {
          openKit(stage, "wall");
          awaitKit(stage, "kitGrid");
          stage.edt(() -> {
            var sections = stage.named(JList.class, "kitSections");
            sections.requestFocusInWindow();
            press(sections, "shift F10");
          });
        });
    add(
        "kit-role-add",
        "Add role, with its block picked from a block list",
        SiteKind.KITS,
        List.of(SMALL, LAPTOP),
        stage -> {
          openKit(stage, "wall");
          awaitKit(stage, "kitGrid");
          EventQueue.invokeLater(() -> WorkspaceParts.askForRole(stage.workspace()));
          stage.await("the dialog", () -> inDialog(stage, JList.class, "kitBlocks") != null);
        });
  }

  private static void openEmptyKit(CaptureStage stage) throws Exception {
    var root = CaptureStage.ask(() -> WorkspaceParts.root(stage.workspace()));
    Files.writeString(
        root.resolve("bay/data/kits/blank.aekit"),
        "kit blank {\n  version = 1\n  roles = {}\n  legend = {}\n}\n");
    stage.run("file.refresh-site");
    openKit(stage, "blank");
    awaitKit(stage, "kit.new-section");
  }

  private static void askOfWall(CaptureStage stage, String command) throws Exception {
    openKit(stage, "wall");
    awaitKit(stage, "kitGrid");
    stage.open(command);
  }

  /// Asks with a design file in the site that names the section on the grid.
  private static void askOfNamedWall(CaptureStage stage, String command) throws Exception {
    openKit(stage, "wall");
    awaitKit(stage, "kitGrid");
    var root = CaptureStage.ask(() -> WorkspaceParts.root(stage.workspace()));
    Files.writeString(
        root.resolve("bay/bridges.ae"),
        """
        structure main_span {
          kit = "kits/wall.aekit"
          section = wall
        }
        """);
    stage.run("file.refresh-site");
    stage.open(command);
    // The file is listed a moment after it is written, so a dialog opened before that is asked
    // again.
    for (int attempt = 0; attempt < 20; attempt++) {
      stage.await("the design files to be read", () -> usesRead(stage).isPresent());
      if (CaptureStage.ask(() -> usesRead(stage).orElse("").contains("main_span"))) return;
      stage.dismissDialog();
      Thread.sleep(200);
      stage.open(command);
    }
    throw new IllegalStateException("No dialog named the element.");
  }

  /// What the open dialog says of the elements that name the section, once it has read them.
  private static Optional<String> usesRead(CaptureStage stage) {
    var panel = inDialog(stage, JComponent.class, "kitUses");
    if (panel == null) return Optional.empty();
    var said = new StringBuilder();
    collectText(panel, said);
    return said.indexOf("Looking for") >= 0 ? Optional.empty() : Optional.of(said.toString());
  }

  private static void collectText(Component component, StringBuilder into) {
    if (component instanceof JTextComponent text) into.append(text.getText()).append('\n');
    if (component instanceof Container container)
      for (var child : container.getComponents()) collectText(child, into);
  }

  /// The visible component of this name in an open dialog, or null.
  private static <T extends Component> T inDialog(CaptureStage stage, Class<T> type, String name) {
    for (var window : stage.frame().getOwnedWindows()) {
      if (!window.isShowing()) continue;
      var found = CaptureStage.named(window, type, name);
      if (found != null) return found;
    }
    return null;
  }

  /// Presses the primary button of the open dialog.
  private static void create(CaptureStage stage) {
    for (var window : stage.frame().getOwnedWindows())
      if (window.isShowing()) ((JDialog) window).getRootPane().getDefaultButton().doClick(0);
  }

  private void kitText() {
    add(
        "kit-text",
        "A kit open as text, with the engine's finding marked at its word",
        SiteKind.KITS,
        List.of(SMALL, LAPTOP),
        stage -> {
          openKit(stage, "arch");
          awaitKit(stage, "kitFinding");
          var file = Path.of("bay/data/kits/arch.aekit");
          stage.edt(() -> WorkspaceParts.openText(stage.workspace(), file));
          stage.await("the tab's mark", () -> saysErrors(stage.frame()));
        });
    add(
        "kit-text-painted",
        "A kit's text beside its grid, holding the cell just painted and not yet saved",
        SiteKind.KITS,
        List.of(SMALL, LAPTOP),
        CaptureScenarios::openPaintedText);
    add(
        "kit-text-unreadable",
        "A kit typed into a text that can't be read, with its findings in the grid's place",
        SiteKind.KITS,
        List.of(SMALL, LAPTOP),
        stage -> {
          openKit(stage, "wall");
          awaitKit(stage, "kitGrid");
          openWallText(stage);
          stage.edt(() -> WorkspaceParts.typeOver(stage.workspace(), "....l....", "....z...."));
          awaitKit(stage, "kitFinding");
          stage.await("the tab's mark", () -> saysErrors(stage.frame()));
        });
    add(
        "kit-conflict",
        "A kit's text with unsaved painting whose file another program has written since",
        SiteKind.KITS,
        List.of(SMALL, LAPTOP),
        stage -> {
          openPaintedText(stage);
          var editor = shownKit(stage);
          Files.writeString(editor.file(), "\n# Written by another program.\n", APPEND);
          awaitKit(stage, "editorDiskChanged");
          awaitKitStatus(stage, "changed on disk");
        });
  }

  /// Paints a cell of the wall kit and opens its text beside the grid.
  private static void openPaintedText(CaptureStage stage) throws Exception {
    var editor = paintWall(stage);
    var saved = Files.readString(editor.file());
    stage.await("the cell in the text", () -> !editor.text().equals(saved));
    openWallText(stage);
  }

  private static void openWallText(CaptureStage stage) throws Exception {
    var file = Path.of("bay/data/kits/wall.aekit");
    stage.edt(() -> WorkspaceParts.openText(stage.workspace(), file));
    stage.await("the kit's text", () -> WorkspaceParts.showsText(stage.workspace(), file));
  }

  private void kitPreview() {
    add(
        "kit-preview",
        "A bay with block textures, its parapets joined as the engine says they connect",
        SiteKind.KIT_PAINTS,
        List.of(SMALL, LAPTOP, DESKTOP),
        stage -> preview(stage, true));
    add(
        "kit-preview-written",
        "The same bay from an engine that can't say how blocks connect, as the kit writes them",
        SiteKind.KIT_PAINTS,
        List.of(SMALL, LAPTOP),
        stage -> preview(stage, false));
    add(
        "kit-preview-old-list",
        "The same bay with a block list that lacks the wall, which the note names",
        SiteKind.KIT_PAINTS,
        List.of(SMALL, LAPTOP),
        stage -> preview(stage, writtenWalls(), KitPreviewFixtures::blockListWithoutWall));
  }

  /// Opens the lamps kit and gives its preview the textures of a small archive, with an engine that
  /// answers how its footway connects or one that doesn't know the question.
  private static void preview(CaptureStage stage, boolean connected) throws Exception {
    preview(stage, connected ? footwayAnswer() : unknownMethod(), KitPreviewFixtures::blockList);
  }

  private static void preview(CaptureStage stage, LanguageServer engine, Function<Path, Path> list)
      throws Exception {
    openKit(stage, "lamps");
    awaitKit(stage, "kitGrid");
    var folder = Files.createTempDirectory("studio-kit-preview");
    var scene = new KitPreviewFixtures.Scene(KitPreviewFixtures.archive(folder));
    var blockList = list.apply(folder);
    var editor = shownKit(stage);
    stage.edt(() -> editor.previewWith(scene, () -> blockList, engine));
    stage.await(
        "the blocks",
        () -> KitPreviewFixtures.settled(stage.named(JComponent.class, "kitPreviewCanvas")));
  }

  /// What the engine answers for the footway of the lamps kit, which runs east: two courses of
  /// parapet wall joined along the bay, on a deck.
  private static LanguageServer footwayAnswer() {
    var deck = block("minecraft:smooth_stone", Map.of());
    var rows = new ArrayList<List<Map<String, Object>>>();
    for (var height : List.of("low", "tall")) {
      var wall =
          block(
              "minecraft:stone_brick_wall",
              Map.of(
                  "up", "false", "north", "none", "south", "none", "east", height, "west", height));
      rows.add(Arrays.asList(wall, null, null, null, wall));
    }
    rows.add(Collections.nCopies(5, deck));
    return KitPreviewFixtures.answering(rows);
  }

  /// What the engine answers for the same footway when its block list has no wall: each wall as the
  /// kit writes it, with no properties.
  private static LanguageServer writtenWalls() {
    var wall = block("minecraft:stone_brick_wall", Map.of());
    var course = Arrays.asList(wall, null, null, null, wall);
    var deck = block("minecraft:smooth_stone", Map.of());
    return KitPreviewFixtures.answering(List.of(course, course, Collections.nCopies(5, deck)));
  }

  private static Map<String, Object> block(String id, Map<String, String> properties) {
    return Map.of("block", id, "properties", properties);
  }

  private static LanguageServer unknownMethod() {
    return KitPreviewFixtures.refusing(new ServeRefusal(-32601, "Method not found", Map.of()));
  }

  /// Waits until the head of the shown grid says `words`.
  private static void awaitKitStatus(CaptureStage stage, String words) throws Exception {
    stage.await(
        "the grid to say " + words,
        () -> stage.named(JLabel.class, "kitStatus").getText().contains(words));
  }

  private void kitDisk() {
    add(
        "kit-changed-on-disk",
        "A kit with unsaved painting whose file another program has written since",
        SiteKind.KITS,
        List.of(SMALL, LAPTOP),
        stage -> {
          var editor = paintWall(stage);
          Files.writeString(editor.file(), "\n# Written by another program.\n", APPEND);
          awaitKitStatus(stage, "changed on disk");
        });
    add(
        "kit-unreadable",
        "A kit with unsaved painting whose file can't be read, its grid kept",
        SiteKind.KITS,
        List.of(SMALL, LAPTOP),
        stage -> {
          var editor = paintWall(stage);
          // No UTF-8 text starts with these bytes.
          Files.write(editor.file(), new byte[] {(byte) 0xff, (byte) 0xfe});
          awaitKitStatus(stage, "can’t be read");
        });
    add(
        "kit-deleted",
        "A kit whose file has been deleted, its grid kept",
        SiteKind.KITS,
        List.of(SMALL, LAPTOP),
        stage -> {
          openKit(stage, "wall");
          awaitKit(stage, "kitGrid");
          var editor = shownKit(stage);
          Files.delete(editor.file());
          awaitKitStatus(stage, "was deleted");
        });
    add(
        "kit-painting-without-engine",
        "A kit's grid after the engine is disconnected, saying that painting waits for it",
        SiteKind.KITS,
        List.of(SMALL, LAPTOP),
        stage -> {
          openKit(stage, "wall");
          awaitKit(stage, "kitGrid");
          stage.await("the engine", () -> available(stage, "language.disconnect"));
          stage.run("language.disconnect");
          awaitKitStatus(stage, "Painting waits");
        });
  }

  /// Opens the wall kit and paints one cell of it.
  private static KitEditor paintWall(CaptureStage stage) throws Exception {
    openKit(stage, "wall");
    awaitKit(stage, "kitGrid");
    stage.edt(() -> {
      stage.named(JList.class, "kitPalette").setSelectedIndex(2);
      press(stage.named(JComponent.class, "kitGrid"), "SPACE");
    });
    return shownKit(stage);
  }

  private static KitEditor shownKit(CaptureStage stage) throws Exception {
    return CaptureStage.ask(() -> stage.named(KitEditor.class, "kitEditor"));
  }

  private void kitPaints() {
    add(
        "kit-26-paints",
        "A kit with 26 roles, the grid holding one cell of each and the palette as it opens",
        SiteKind.KIT_PAINTS,
        List.of(SMALL, LAPTOP),
        stage -> {
          openKit(stage, "many");
          awaitKit(stage, "kitGrid");
        });
    add(
        "kit-new-letter",
        "A role with no letter in use, with the letter a save adds",
        SiteKind.KIT_PAINTS,
        List.of(SMALL, LAPTOP),
        stage -> paintNewLetters(stage, 2));
    add(
        "kit-braces",
        "Braces below the roles, one in use, and their blocks",
        SiteKind.KIT_PAINTS,
        List.of(SMALL, LAPTOP),
        stage -> paintNewLetters(stage, 4));
    add(
        "kit-no-letter-left",
        "A paint the legend has no letter left for, which was not painted and says why",
        SiteKind.KIT_PAINTS,
        List.of(SMALL, LAPTOP),
        stage -> {
          openKit(stage, "full");
          awaitKit(stage, "kitGrid");
          stage.edt(() -> {
            var palette = stage.named(JList.class, "kitPalette");
            var grid = stage.named(JComponent.class, "kitGrid");
            palette.setSelectedIndex(2);
            press(grid, "SPACE");
            palette.setSelectedIndex(3);
            press(grid, "RIGHT");
            press(grid, "SPACE");
            palette.ensureIndexIsVisible(3);
          });
          stage.await("the letter", () -> rowSays(stage, 2, "new letter z on save"));
        });
  }

  /// Paints the lamp post and the web, then shows the palette from the row given down.
  private static void paintNewLetters(CaptureStage stage, int row) throws Exception {
    openKit(stage, "lamps");
    awaitKit(stage, "kitGrid");
    stage.edt(() -> {
      var palette = stage.named(JList.class, "kitPalette");
      var grid = stage.named(JComponent.class, "kitGrid");
      palette.setSelectedIndex(2);
      press(grid, "RIGHT");
      press(grid, "RIGHT");
      press(grid, "SPACE");
      palette.setSelectedIndex(4);
      press(grid, "DOWN");
      press(grid, "SPACE");
      palette.setSelectedIndex(row);
    });
    // The unused brace is asked about last, so its letter is the last to arrive.
    stage.await("the letters", () -> rowSays(stage, 5, "new letter t if painted"));
    stage.edt(() -> {
      var palette = stage.named(JList.class, "kitPalette");
      palette.ensureIndexIsVisible(5);
      palette.ensureIndexIsVisible(row);
    });
  }

  private static boolean rowSays(CaptureStage stage, int row, String words) {
    var palette = stage.named(JList.class, "kitPalette");
    var name =
        palette
            .getAccessibleContext()
            .getAccessibleChild(row)
            .getAccessibleContext()
            .getAccessibleName();
    return name.contains(words);
  }

  private static void openKit(CaptureStage stage, String name) throws Exception {
    stage.open("file.open-kit");
    stage.edt(() -> {
      for (var window : stage.frame().getOwnedWindows()) {
        if (!window.isShowing()) continue;
        var search = CaptureStage.named(window, JTextField.class, "kitPickerSearch");
        if (search == null) continue;
        search.setText(name);
        ((QuickPicker<?>) SwingUtilities.getAncestorOfClass(QuickPicker.class, search))
            .chooseSelected();
      }
    });
  }

  private static void awaitKit(CaptureStage stage, String name) throws Exception {
    stage.await("the kit's pane", () -> stage.named(JComponent.class, name) != null);
  }

  /// Whether a tab's title says its file has errors, which it does once they are marked.
  private static boolean saysErrors(Container root) {
    for (var child : root.getComponents()) {
      var context = child.getAccessibleContext();
      var said = context == null ? null : context.getAccessibleDescription();
      if ("Has errors".equals(said) || "Unsaved, has errors".equals(said)) return true;
      if (child instanceof Container nested && saysErrors(nested)) return true;
    }
    return false;
  }

  private static void press(JComponent component, String key) {
    var binding = component.getInputMap().get(KeyStroke.getKeyStroke(key));
    component.getActionMap().get(binding).actionPerformed(new ActionEvent(component, 0, key));
  }

  private void solves() {
    var digests =
        " --snapshot 6eb8a0c9f7f49cb351c994728667e83eb0ec3fa7ae64f79f6b62aed43e21df27"
            + " --registry 20ced67f5287ecf35f03f5d281ac188daf997b3ad0d44ba37c5bc0a31aba90f8";
    add(
        "solve-preview",
        "What a solve of everything out of date will run, before it runs",
        List.of(SMALL, LAPTOP),
        stage -> {
          stage.edt(() ->
              WorkspaceParts.solveOrder(
                  stage.workspace(),
                  List.of(
                      new WorkspaceParts.Listed("grade", "stale", true),
                      new WorkspaceParts.Listed("upper_bench", "dependency", true),
                      new WorkspaceParts.Listed("spur", "absent", true)),
                  List.of(),
                  "ae --json solve --stale" + digests));
        });
    add(
        "solve-preview-no-solver",
        "A solve of everything out of date that one element with no solver stops",
        List.of(SMALL, LAPTOP),
        stage -> {
          stage.edt(() ->
              WorkspaceParts.solveOrder(
                  stage.workspace(),
                  List.of(
                      new WorkspaceParts.Listed("grade", "stale", true),
                      new WorkspaceParts.Listed("upper_bench", "dependency", false),
                      new WorkspaceParts.Listed("spur", "absent", true)),
                  List.of("no_solver", "upper_bench"),
                  "ae --json solve --stale" + digests));
        });
    add(
        "solve-preview-cycle",
        "A solve of everything out of date that elements waiting for one another stop",
        List.of(SMALL, LAPTOP),
        stage -> {
          stage.edt(() ->
              WorkspaceParts.solveOrder(
                  stage.workspace(),
                  List.of(),
                  List.of("cycle", "grade, upper_bench"),
                  "ae --json solve --stale" + digests));
        });
    add(
        "solve-preview-older-engine",
        "A solve of everything out of date on an engine that cannot list the solve order",
        List.of(SMALL, LAPTOP),
        stage -> {
          stage.edt(() ->
              WorkspaceParts.solvePreview(
                  stage.workspace(),
                  null,
                  List.of(
                      new WorkspaceParts.Waiting("grade", "stale"),
                      new WorkspaceParts.Waiting("upper_bench", "dependency"),
                      new WorkspaceParts.Waiting("spur", "absent")),
                  "ae --json solve --stale" + digests));
        });
    add(
        "solve-preview-one",
        "What the solve of one element will run, before it runs",
        List.of(SMALL, LAPTOP),
        stage -> {
          select(stage, DECK);
          stage.edt(() ->
              WorkspaceParts.solvePreview(
                  stage.workspace(),
                  "grade",
                  List.of(new WorkspaceParts.Waiting("grade", "stale")),
                  "ae solve grade --component earthworks --solver earthwork" + digests));
        });
    brokenAndLongSolves(digests);
  }

  /// The preview of a design with errors, and of a name too long for its line.
  private void brokenAndLongSolves(String digests) {
    add(
        "solve-preview-errors",
        "A solve of everything out of date that errors in the design stop",
        List.of(SMALL, LAPTOP),
        stage -> {
          stage.edt(() ->
              WorkspaceParts.solveErrors(
                  stage.workspace(),
                  List.of(
                      new WorkspaceParts.Broken(
                          "site.ae",
                          12,
                          "AE2005",
                          "More than one block is named `grade`. Element names are shared by all"
                              + " design files, so a reference to `grade` would be ambiguous."),
                      new WorkspaceParts.Broken(
                          "districts/north_harbour/waterfront/retaining_walls/upper_terrace/"
                              + "segments/second/the_long_retaining_wall.ae",
                          204,
                          "AE1001",
                          "The file ends too soon.")),
                  "ae --json solve --stale" + digests));
        });
    add(
        "solve-preview-long-name",
        "A solve preview row whose element name is longer than the card",
        List.of(SMALL, LAPTOP),
        stage -> {
          stage.edt(() ->
              WorkspaceParts.solveOrder(
                  stage.workspace(),
                  List.of(
                      new WorkspaceParts.Listed("grade", "stale", true),
                      new WorkspaceParts.Listed(
                          "north_harbour_retaining_wall_upper_terrace_segment_two_of_the_basin",
                          "dependency",
                          false)),
                  List.of(
                      "no_solver",
                      "north_harbour_retaining_wall_upper_terrace_segment_two_of_the_basin"),
                  "ae --json solve --stale" + digests));
        });
  }

  private void refusedApplies() {
    // Fifteen cells along the east approach and one beside them, with four the engine left out.
    var cells = new StringBuilder("[");
    for (int x = 98; x < 113; x++) cells.append('[').append(x).append(",64,-38],");
    cells.append("[98,64,-37]],\"cells_omitted\":4");
    add(
        "apply-cells-left",
        "A failed Apply that could not put all of its cells back",
        SiteKind.EMPTY,
        List.of(SMALL, LAPTOP),
        stage -> {
          stage.dismissDialog();
          refusedApply(stage, "apply-failed-not-put-back-json", cells.toString());
        });
    add(
        "apply-cells-left-shown",
        "The cells a failed Apply left, after Show in view",
        List.of(LAPTOP),
        stage -> {
          var dialog = refusedApply(stage, "apply-failed-not-put-back-json", cells.toString());
          stage.edt(() ->
              CaptureStage.named(dialog, AbstractButton.class, "mutationShowInView").doClick(0));
          stage.await("the dialog to close", () -> !dialog.isShowing());
          CaptureStage.settle();
        });
    add(
        "apply-earlier-cells-left",
        "An Apply that stopped at the cells an earlier change could not put back",
        SiteKind.EMPTY,
        List.of(SMALL, LAPTOP),
        stage -> {
          stage.dismissDialog();
          refusedApply(stage, "apply-reconciled-not-put-back-json", "[[98,64,-38],[99,64,-38]]");
        });
    add(
        "apply-warned-refused",
        "A sandbox Apply that warned as it started and then failed",
        SiteKind.EMPTY,
        List.of(LAPTOP),
        stage -> {
          stage.dismissDialog();
          refusedApply(stage, "apply-warned-then-refused-made-up", "[[98,64,-38],[99,64,-38]]");
        });
    add(
        "check-cells-left",
        "A check that could not judge an applied change because cells were left",
        SiteKind.EMPTY,
        List.of(LAPTOP),
        CaptureScenarios::uncheckedChange);
  }

  private static void uncheckedChange(CaptureStage stage) throws Exception {
    stage.dismissDialog();
    var root = Path.of(System.getProperty("studio.capture.root", ".")).toAbsolutePath().normalize();
    var folder = Files.createTempDirectory("studio-capture-unchecked");
    var fixture = CaptureSites.unchecked(root, folder);
    var panel =
        CaptureStage.ask(() ->
            CaptureCheckForm.open(
                stage.workspace(),
                fixture.site(),
                WorkspaceEngine.fixed(new Engine(fixture.ae()))));
    var receipt = held(panel, JTextField.class, "checkEvidenceReceipt");
    var run = held(panel, AbstractButton.class, "checkEvidenceRun");
    // The form reads the site's choices as it opens, which would undo anything typed before.
    stage.await("the site's applied change", () -> !receipt.getText().isEmpty());
    stage.edt(() -> held(panel, JTextField.class, "checkEvidenceSnapshot").setText("3490"));
    stage.await("a check that can run", () -> Buttons.acts(run));
    stage.edt(() -> run.doClick(0));
    stage.await(
        "the check's answer",
        () ->
            CaptureStage.mentions(panel, "This applied change could not be checked.")
                || CaptureStage.mentions(panel, "The check failed."));
    CaptureStage.settle();
  }

  /// Runs the stand-in's apply and opens Apply on its result.
  private static Container refusedApply(CaptureStage stage, String recording, String cells)
      throws Exception {
    var root = Path.of(System.getProperty("studio.capture.root", ".")).toAbsolutePath().normalize();
    var folder = Files.createTempDirectory("studio-capture-refusal");
    var refusal = CaptureSites.refusal(root, folder, recording, cells);
    var engine = new Engine(refusal.ae());
    var runs = new MutationRuns();
    var run =
        runs.submit(
            MutationReview.capture(
                MutationReview.Mode.APPLY,
                engine,
                refusal.site(),
                refusal.servers(),
                "sandbox",
                refusal.plan()));
    run.completion().toCompletableFuture().get(30, TimeUnit.SECONDS);
    var panel =
        CaptureStage.ask(() -> {
          var opened =
              new MutationPanel(
                  refusal.site(),
                  runs,
                  MutationReview.Mode.APPLY,
                  WorkspaceEngine.fixed(engine),
                  MutationReview::capture);
          WorkspaceParts.connectReview(stage.workspace(), opened);
          opened.show(stage.workspace(), "Apply plan");
          return opened;
        });
    var history = held(panel, JComboBox.class, "mutationHistory");
    stage.await("the finished run", () -> history.getItemCount() == 1);
    stage.edt(() -> history.setSelectedItem(run));
    CaptureStage.settle();
    return panel;
  }

  /// As [CaptureStage#named], but also finds what a closed disclosure or another picker hides.
  private static <T extends Component> T held(Container root, Class<T> type, String name) {
    for (var child : root.getComponents()) {
      if (type.isInstance(child) && name.equals(child.getName())) return type.cast(child);
      var match = child instanceof Container nested ? held(nested, type, name) : null;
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
