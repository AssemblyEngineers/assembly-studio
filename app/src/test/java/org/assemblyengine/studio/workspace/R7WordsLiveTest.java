package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.event.MouseEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JTree;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.TreePath;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.lsp.SolveStanding;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Tabs;
import org.assemblyengine.studio.view3d.ViewMode;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// Round 7, words that know the state: the real workspace against the real engine says the same
/// thing on every surface as the design goes from solved to needing a solve to a Review to a source
/// that does not compile and back.
class R7WordsLiveTest {
  private static final Dimension WINDOW = new Dimension(1440, 900);
  private static final Path ROOT = Path.of(System.getProperty("studio.root", "."));
  @TempDir Path temporary;

  private interface Condition {
    boolean ready() throws Exception;
  }

  private interface Message {
    String text() throws Exception;
  }

  private static void await(Condition condition, Message message) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
    while (!condition.ready()) {
      if (System.nanoTime() >= deadline) fail(message.text());
      Thread.sleep(20);
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void everySurfaceSaysWhatIsTrueOfTheDesign(Theme theme) throws Exception {
    var runtime = TestEngine.earthworksRuntime();
    var fixture =
        Path.of(
            System.getenv()
                .getOrDefault(
                    "AE_EARTHWORKS_FIXTURE",
                    ROOT.resolve("../assembly-earthworks/build/fixture").toString()));
    var ae = runtime.resolve("ae").toAbsolutePath().normalize();
    assumeTrue(
        Files.isExecutable(ae) && Files.isRegularFile(fixture.resolve("ae.lock")),
        "Build the Earthworks fixture using its pinned engine to read the real workspace");
    var site = temporary.resolve("site");
    try (var files = Files.walk(fixture)) {
      for (var file : files.toList()) {
        var relative = fixture.relativize(file);
        if (relative.startsWith(".ae/jobs") || relative.startsWith(".ae/plans")) continue;
        var target = site.resolve(relative);
        if (Files.isDirectory(file)) Files.createDirectories(target);
        else Files.copy(file, target);
      }
    }
    site = site.toRealPath();
    var pins = Json.object(Json.object(Json.read(site.resolve("ae.lock"))).get("components"));
    var model = DemoSite.openLocal(site);
    var engine = (LanguageServerSession) model.lsp();
    var state = Files.createDirectories(temporary.resolve("state"));
    var consent = Files.createDirectories(state.resolve("extension-consent"));
    Files.writeString(
        consent.resolve(((String) pins.get("earthworks")).substring(7) + ".decision"), "allowed\n");
    var preferences = new StudioPreferences(state.resolve("preferences.properties"));
    preferences.setSiteTrust(site, true);
    preferences.setEnginePath(ae);
    var view =
        edt(() -> {
          StudioTheme.install(theme);
          return new WorkspaceView(model, path -> {}, t -> {}, null, preferences);
        });
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      edt(view::extensionSession).ready().get(15, TimeUnit.SECONDS);
      SwingUtilities.invokeAndWait(() -> view.editorPanel().open(Path.of("grade.ae"), 1, 1));
      await(
          () ->
              engine.state() == LanguageServer.State.READY
                  || engine.state() == LanguageServer.State.PAUSED,
          () -> "The engine did not start: " + engine.state());
      engine
          .setContext(
              LanguageContext.Change.select(selector(site.resolve(".ae/snapshots"))),
              LanguageContext.Change.select(selector(site.resolve(".ae/registry"))))
          .get(60, TimeUnit.SECONDS);
      await(
          () -> engine.elements().stream().anyMatch(e -> e.name().equals("grade")),
          () -> "The engine did not publish grade: " + engine.diagnostics());
      SwingUtilities.invokeAndWait(() -> {
        view.reveal("grade");
        view.view3dPane().setMode(ViewMode.PLAN);
      });
      await(
          () -> edt(() -> "Solved".equals(text(view, "earthworks-solve-state"))),
          () -> "Inspector: " + edt(() -> text(view, "earthworks-solve-state")));
      SwingUtilities.invokeAndWait(() -> view.view3dPane().sliceView().setLayerY(-60));
      settle(view);

      // Solved and current: the preview has nothing to add, and no surface asks for a solve.
      var solved = edt(() -> surfaces(view, engine));
      assertEquals(List.of(), solved.preview(), solved.toString());
      assertEquals("Solved", solved.inspector(), solved.toString());
      assertNull(solved.statusBar(), solved.toString());
      assertEquals("grade.ae", solved.tree().replace(", unsaved changes", ""), solved.toString());
      assertTrue(solved.run().startsWith("Solved"), solved.toString());
      assertTrue(solved.lastCheck().endsWith("no findings"), solved.toString());
      ReviewScreenshotTest.shoot("r7-words-solved", theme, view, WINDOW);
      int editorWidth = edt(() -> DockAreaTest.boundsIn(view.editorPanel(), view).width);
      int[] range = edt(() -> view.view3dPane().sliceView().yRange());
      SwingUtilities.invokeAndWait(() -> {
        view.view3dPane().sliceView().setLayerY(range[1]);
        Tabs.focusUnderline(view.view3dPane().paneHeader(), true);
      });
      settle(view);
      assertEquals(
          List.of("No design cells at Y " + range[1] + "."),
          edt(() -> previewSentences(view.view3dPane())));
      var recovery = (JButton) edt(() -> button(view.view3dPane(), "Show nearest design layer"));
      assertNotNull(recovery, "The empty layer offers a jump to occupied cells");
      assertEquals("view.nearest-design-layer", recovery.getClientProperty("studio.actionId"));
      ReviewScreenshotTest.shoot("r9-current-empty-layer-preview-focus", theme, view, WINDOW);
      SwingUtilities.invokeAndWait(() -> {
        Tabs.focusUnderline(view.view3dPane().paneHeader(), false);
        view.view3dPane().sliceView().setLayerY(-60);
      });

      // An edit leaves the cells of the last solve on screen, and every surface says one thing.
      var original = Files.readString(site.resolve("grade.ae"));
      // Matching the ground removes the fill from Y -60 but leaves Top at Y -62 unchanged.
      edit(view, "level = -60", "level = -61");
      var solvedFile = site.resolve("data/solved/grade.solved");
      byte[] lastSolve = Files.readAllBytes(solvedFile);
      await(
          () -> engine.diagnostics().stream().anyMatch(d -> SolveStanding.of(d).needed()),
          () -> "The engine did not report the edit: " + engine.diagnostics());
      await(
          () -> edt(() -> "Needs solve".equals(text(view, "earthworks-solve-state"))),
          () -> "Inspector: " + edt(() -> text(view, "earthworks-solve-state")));
      settle(view);
      var stale = edt(() -> surfaces(view, engine));
      assertTrue(
          stale.preview().contains("Cells are from the last solve; solve to update them."),
          stale.toString());
      assertFalse(stale.preview().contains("Draw with the tools on the left."), stale.toString());
      assertEquals("Needs solve", stale.inspector(), stale.toString());
      assertEquals("1 element to solve", stale.statusBar(), stale.toString());
      assertTrue(stale.tree().endsWith("needs solve"), stale.toString());
      assertTrue(stale.run().startsWith("Needs solve"), stale.toString());
      assertTrue(stale.lastCheck().endsWith("1 element to solve"), stale.toString());
      for (var line : stale.everything())
        assertFalse(
            line.toLowerCase().contains("finding") && !line.toLowerCase().contains("no finding"),
            "a pending solve is not a finding: " + line + " in " + stale);
      ReviewScreenshotTest.shoot("r7-words-needs-solve", theme, view, WINDOW);

      // A layer with no cells while the others have them says so, and offers the way to them.
      SwingUtilities.invokeAndWait(() -> view.view3dPane().sliceView().setLayerY(range[1]));
      settle(view);
      var empty = edt(() -> surfaces(view, engine));
      assertEquals(
          List.of("No design cells at Y " + range[1] + " in the last solve. Solve to update."),
          empty.preview(),
          "layer " + range[1]);
      assertTrue(edt(() -> button(view.view3dPane(), "Show nearest design layer")) != null);
      ReviewScreenshotTest.shoot("r7-words-empty-layer", theme, view, WINDOW);
      var preview = view.view3dPane();
      SwingUtilities.invokeAndWait(() -> {
        preview.sliceView().setLayerY(-62);
        preview.sliceView().setSectionZ(4);
      });

      clickSolveWhenReady(view);
      await(
          () -> edt(() -> view.proposals().isOpen()),
          () ->
              "The Review did not open: "
                  + edt(() -> view.statusBar().message())
                  + "; "
                  + engine.diagnostics()
                  + "; "
                  + engine.fileVersions()
                  + "; "
                  + engine.elementVersions());
      settle(view);
      assertEquals(-62, edt(() -> preview.sliceView().layerY()));
      assertEquals(4, edt(() -> preview.sliceView().sectionZ()));
      String nearest = "Show nearest changed layer";
      String action = "view.nearest-changed-layer";
      var jump = (JButton) edt(() -> button(preview, nearest));
      assertNotNull(jump, "an unchanged layer offers the nearest changed layer");
      assertEquals(action, jump.getClientProperty("studio.actionId"));
      assertTrue(jump.isEnabled() && jump.isFocusable());
      assertNull(edt(() -> view.unavailableReason(action)));
      assertEquals(List.of("No change on this layer."), edt(() -> previewSentences(preview)));
      ReviewScreenshotTest.shoot("r9-review-keeps-layer", theme, view, WINDOW);
      var before = (javax.swing.JToggleButton) edt(() -> named(view, "solvePreviewBefore"));
      SwingUtilities.invokeAndWait(before::doClick);
      assertTrue(edt(before::isSelected));
      assertEquals(-62, edt(() -> preview.sliceView().layerY()));
      assertEquals(List.of("No change on this layer."), edt(() -> previewSentences(preview)));
      ReviewScreenshotTest.shoot("r8-review-unchanged-layer", theme, view, WINDOW);
      SwingUtilities.invokeAndWait(jump::doClick);
      assertEquals(-60, edt(() -> preview.sliceView().layerY()));
      assertNotNull(edt(() -> view.unavailableReason(action)));
      var proposed = (javax.swing.JToggleButton) edt(() -> named(view, "solvePreviewProposed"));
      SwingUtilities.invokeAndWait(proposed::doClick);
      assertTrue(edt(proposed::isSelected));
      assertEquals(-60, edt(() -> preview.sliceView().layerY()));
      var reviewing = edt(() -> surfaces(view, engine));
      assertEquals(List.of(), reviewing.preview(), "inside a Review: " + reviewing);
      var summary = edt(() -> text(view, "solvePreviewSummary"));
      assertEquals("Fill 20 → 0 · Cut 0 unchanged", summary);
      ReviewScreenshotTest.shoot("r7-words-review", theme, view, WINDOW);
      edt(() -> {
        var result = DockAreaTest.boundsIn(named(view, "solvePreviewSummary"), view);
        var job = DockAreaTest.boundsIn(named(view, "reviewJob"), view);
        var files = DockAreaTest.boundsIn(named(view, "solveFilePath"), view);
        assertTrue(result.height > 0 && result.getMaxY() <= job.y && job.y < files.y);
        return null;
      });
      SwingUtilities.invokeAndWait(() -> preview.setMode(ViewMode.ELEVATION));
      settle(view);
      assertEquals(List.of("No change in this section."), edt(() -> previewSentences(preview)));
      ReviewScreenshotTest.shoot("r9-review-keeps-section", theme, view, WINDOW);
      var sectionJump = (JButton) edt(() -> button(preview, nearest));
      assertNotNull(sectionJump);
      SwingUtilities.invokeAndWait(sectionJump::doClick);
      assertNotEquals(4, edt(() -> preview.sliceView().sectionZ()));
      assertNull(edt(() -> button(preview, nearest)));
      SwingUtilities.invokeAndWait(() -> preview.setMode(ViewMode.PLAN));
      assertEquals(-60, edt(() -> preview.sliceView().layerY()));
      var accept = (JButton) edt(() -> named(view, "reviewSolveAccept"));
      SwingUtilities.invokeAndWait(accept::doClick);
      await(
          () ->
              edt(() -> !view.proposals().isOpen() && !view.proposals().busy())
                  && !Arrays.equals(lastSolve, Files.readAllBytes(solvedFile)),
          () -> "The reviewed solve was not saved");
      assertEquals(-60, edt(() -> preview.sliceView().layerY()));
      SwingUtilities.invokeAndWait(() -> {
        preview.sliceView().setLayerY(-61);
        preview.sliceView().setSectionZ(4);
      });
      SwingUtilities.invokeAndWait(() -> view.run(ProposalController.UNDO_ACCEPT));
      await(
          () ->
              edt(() -> !view.proposals().busy())
                  && Arrays.equals(lastSolve, Files.readAllBytes(solvedFile)),
          () -> "Undo did not restore the last solve");
      assertEquals(-61, edt(() -> preview.sliceView().layerY()));
      assertEquals(4, edt(() -> preview.sliceView().sectionZ()));

      // A source that does not compile keeps the element, and mending it brings everything back.
      var broken = original.stripTrailing() + "\n}}\n";
      SwingUtilities.invokeAndWait(() -> {
        var source = ExtensionUiFixture.currentEditor(view.editorPanel());
        source.setText(broken);
        source.setCaretPosition(source.getText().length());
      });
      await(
          () -> engine.diagnostics().stream().anyMatch(SolveStanding::designError),
          () -> "The engine did not refuse the source: " + engine.diagnostics());
      settle(view);
      var refused = edt(() -> surfaces(view, engine));
      assertEquals("grade", edt(() -> view.elementInspector().shownElement()), refused.toString());
      assertTrue(edt(() -> !view.shapesForTest().shapes().isEmpty()), refused.toString());
      assertTrue(refused.statusBar().contains("error"), refused.toString());
      assertFalse(refused.statusBar().contains("to solve"), refused.toString());
      var widget = edt(() -> named(view, "workspaceSolve"));
      assertTrue(widget instanceof JButton, "the run widget stays while the source is broken");
      var solveButton = (JButton) widget;
      assertEquals("Fix the error in grade.ae to solve", edt(solveButton::getToolTipText));
      assertEquals(
          "Fix the error in grade.ae to solve",
          edt(() -> solveButton.getAccessibleContext().getAccessibleName()));
      assertFalse(edt(solveButton::isEnabled));
      assertTrue(edt(solveButton::isVisible));
      ReviewScreenshotTest.shoot("r7-words-source-error", theme, view, WINDOW);
      SwingUtilities.invokeAndWait(() -> {
        var source = ExtensionUiFixture.currentEditor(view.editorPanel());
        source.setText(original);
        source.setCaretPosition(1);
      });
      await(
          () ->
              engine.diagnostics().stream().noneMatch(SolveStanding::designError)
                  && !engine.checkingDesign(),
          () -> "The engine kept refusing: " + engine.diagnostics());
      settle(view);
      var mended = edt(() -> surfaces(view, engine));
      assertEquals("grade", edt(() -> view.elementInspector().shownElement()), mended.toString());
      assertTrue(edt(() -> !view.shapesForTest().shapes().isEmpty()), mended.toString());
      assertTrue(
          edt(() ->
              named(view.elementInspector(), "earthworks-solve") instanceof JButton solve
                  && solve.isVisible()),
          "Solve is back: " + mended);
      assertTrue(edt(() -> named(view, "workspaceSolve") != null), mended.toString());
      int after = edt(() -> DockAreaTest.boundsIn(view.editorPanel(), view).width);
      assertEquals(
          editorWidth, after, 2, "the editor and preview split returns after the error clears");
      ReviewScreenshotTest.shoot("r7-words-mended", theme, view, WINDOW);
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  /// What each surface says right now.
  private record Surfaces(
      List<String> preview,
      String inspector,
      String statusBar,
      String tree,
      String run,
      String lastCheck) {
    List<String> everything() {
      var all = new ArrayList<>(preview);
      all.add(inspector);
      if (statusBar != null) all.add(statusBar);
      all.add(tree);
      all.add(run);
      all.add(lastCheck);
      return all;
    }
  }

  private static Surfaces surfaces(WorkspaceView view, LanguageServerSession engine) {
    var bar = FindingCount.item(engine, null);
    var tree = WorkspaceTestSupport.component(view, JTree.class);
    String file = null;
    var nodes = ((DefaultMutableTreeNode) tree.getModel().getRoot()).preorderEnumeration();
    while (nodes.hasMoreElements()) {
      var item =
          SiteTreeTest.item(new TreePath(((DefaultMutableTreeNode) nodes.nextElement()).getPath()));
      if ("design-file".equals(item.icon()) && Path.of("grade.ae").equals(item.file()))
        file = item.description();
    }
    var solve = named(view, "workspaceSolve");
    return new Surfaces(
        previewSentences(view.view3dPane()),
        text(view, "earthworks-solve-state"),
        bar == null ? null : bar.getText(),
        file,
        solve instanceof JButton button ? String.valueOf(button.getToolTipText()) : "",
        ServerStatus.lastCheck(engine));
  }

  /// The sentences the preview shows under the drawing, apart from its fixed legend and controls.
  private static List<String> previewSentences(Component preview) {
    var found = new ArrayList<String>();
    collect(preview, found);
    return found;
  }

  /// Whether the component and everything above it up to the workspace is visible; the test window
  /// is never on a screen, so showing would always be false.
  private static boolean visible(Component component) {
    for (var node = component; node != null; node = node.getParent())
      if (!node.isVisible()) return false;
    return true;
  }

  private static void collect(Component component, List<String> into) {
    if (component instanceof JLabel label
        && visible(label)
        && label.getText() != null
        && (label.getText().startsWith("Cells are from")
            || label.getText().startsWith("No design cells at")
            || label.getText().startsWith("No cells on")
            || label.getText().startsWith("No change on")
            || label.getText().startsWith("No change in")
            || label.getText().startsWith("Solve to make")
            || label.getText().startsWith("Draw with")
            || label.getText().startsWith("Add an element")
            || label.getText().startsWith("The last attempt")
            || label.getText().startsWith("The shapes make"))) into.add(label.getText());
    if (component instanceof Container container)
      for (var child : container.getComponents()) collect(child, into);
  }

  private static Component button(Container root, String text) {
    if (root instanceof JButton button && visible(button) && text.equals(button.getText()))
      return button;
    for (var child : root.getComponents())
      if (child instanceof Container container) {
        var found = button(container, text);
        if (found != null) return found;
      }
    return null;
  }

  private static void edit(WorkspaceView view, String from, String to) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var source = ExtensionUiFixture.currentEditor(view.editorPanel());
      int at = source.getText().indexOf(from);
      assertTrue(at >= 0, from);
      source.replaceRange(to, at, at + from.length());
      view.reveal("grade");
    });
  }

  private static void settle(WorkspaceView view) throws Exception {
    Thread.sleep(1500);
    SwingUtilities.invokeAndWait(() -> {
      // At this width the task slot shows one pane, Site first; these checks work in Inspector.
      view.dockHost().showPane("inspector");
      view.setSize(WINDOW);
      for (int pass = 0; pass < 4; pass++) layout(view);
    });
  }

  private static void layout(Container root) {
    root.doLayout();
    for (var child : root.getComponents()) if (child instanceof Container nested) layout(nested);
  }

  private static void clickSolveWhenReady(WorkspaceView view) throws Exception {
    await(
        () ->
            edt(() -> {
              layout(view);
              var button = named(view.elementInspector(), "earthworks-solve");
              if (!(button instanceof JButton solve) || !solve.isEnabled()) return false;
              var point =
                  SwingUtilities.convertPoint(
                      solve, solve.getWidth() / 2, solve.getHeight() / 2, view);
              var hit = SwingUtilities.getDeepestComponentAt(view, point.x, point.y);
              if (hit != solve && (hit == null || !SwingUtilities.isDescendingFrom(hit, solve)))
                return false;
              var local = SwingUtilities.convertPoint(view, point, hit);
              for (int id :
                  List.of(
                      MouseEvent.MOUSE_PRESSED,
                      MouseEvent.MOUSE_RELEASED,
                      MouseEvent.MOUSE_CLICKED))
                hit.dispatchEvent(new MouseEvent(hit, id, 1, 0, local.x, local.y, 1, false, 1));
              return true;
            }),
        () -> "Solve did not become clickable");
  }

  private static String text(Component view, String name) {
    return switch (named(view, name)) {
      case JTextComponent text -> text.getText();
      case JLabel label -> label.getText();
      case null, default -> "";
    };
  }

  private static String selector(Path directory) throws Exception {
    try (var entries = Files.list(directory)) {
      return entries
          .map(path -> path.getFileName().toString())
          .filter(name -> name.endsWith(".json"))
          .findFirst()
          .orElseThrow()
          .substring(0, 12);
    }
  }
}
