package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.assemblyengine.studio.workspace.review.ReviewTestHooks.proposals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.event.MouseEvent;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JToggleButton;
import javax.swing.JTree;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.TreePath;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.demo.DemoSiteFixture;
import org.assemblyengine.studio.lsp.EngineWaits;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.lsp.SolveStanding;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Tabs;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.engine.ServerStatus;
import org.assemblyengine.studio.workspace.findings.FindingCount;
import org.assemblyengine.studio.workspace.inspector.InspectorTestHooks;
import org.assemblyengine.studio.workspace.review.ReviewTestHooks;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// With Engine running, workspace surfaces report consistent design status through a solve, a new
/// edit, Review, a failed design check and recovery.
class WorkspaceDesignStatusLiveTest {
  private static final Dimension WINDOW = new Dimension(1440, 900);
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
    var fixture = EarthworksWorkspaceFixture.copy(temporary);
    var model = DemoSite.openLocal(fixture.site());
    var view =
        edt(() -> {
          StudioTheme.install(theme);
          return WorkspaceView.of(model)
              .changeTheme(t -> {})
              .preferences(fixture.preferences())
              .build();
        });
    var scenario =
        new DesignWords(theme, fixture.site(), view, (LanguageServerSession) model.lsp());
    try {
      scenario.openSolvedDesign(fixture.savedInputs());
      int editorWidth = scenario.checkSolvedDesign();
      int highestLayer = scenario.checkCurrentEmptyLayer();
      var saved = scenario.changePadLevel();
      scenario.checkStaleEmptyLayer(highestLayer);
      scenario.checkReviewLayers();
      scenario.checkReviewSection();
      scenario.acceptAndUndo(saved);
      scenario.checkBrokenSource(saved.original());
      scenario.restoreSource(saved.original(), editorWidth);
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @ParameterizedTest
  @EnumSource(CatalogOutcome.class)
  void checkedStandingSurvivesUnavailableReruns(CatalogOutcome outcome) throws Exception {
    var fixture = EarthworksWorkspaceFixture.copy(temporary);
    var model = DemoSite.openLocal(fixture.site());
    try (var engine = (LanguageServerSession) model.lsp()) {
      engine.connect(List.of(fixture.executable().toString(), "serve"), fixture.site());
      var catalog = new CompletableFuture<Object>();
      var view = fixture.open(Theme.DARK, withHeldCatalog(model, catalog));
      try {
        // The test transport supplies the connection, so start the already trusted module here.
        SwingUtilities.invokeAndWait(((ExtensionWorkspace) view.extensions())::startNowForTest);
        var scenario = new DesignWords(Theme.DARK, fixture.site(), view, engine);
        scenario.openSolvedDesign(fixture.savedInputs());
        assertRerun(view, "Solved. Loading solve options for grade.", null);
        edit(view, "level = -60", "level = -61");
        scenario.awaitInspector("Needs solve");
        assertRerun(view, "Needs solve. Loading solve options for grade.", null);
        outcome.answer(catalog, engine);
        assertRerun(view, outcome.hint, outcome.action);
      } finally {
        SwingUtilities.invokeAndWait(view::dispose);
      }
    }
  }

  private static DemoSite withHeldCatalog(DemoSite model, CompletableFuture<Object> catalog) {
    var language =
        (LanguageServer)
            Proxy.newProxyInstance(
                LanguageServer.class.getClassLoader(),
                new Class<?>[] {LanguageServer.class},
                (proxy, method, args) -> {
                  if (method.getName().equals("request") && "ae/job/list".equals(args[0]))
                    return catalog;
                  try {
                    return method.invoke(model.lsp(), args);
                  } catch (InvocationTargetException failure) {
                    throw failure.getCause();
                  }
                });
    return DemoSiteFixture.localWithFakeLanguage(model.root(), language, model.designFiles());
  }

  private static void assertRerun(WorkspaceView view, String hint, String action) throws Exception {
    SwingTestSignals.awaitState(
        () ->
            named(view, "workspaceSolve") instanceof JButton solve
                && hint.equals(solve.getToolTipText()),
        hint,
        20);
    SwingUtilities.invokeAndWait(() -> {
      var solve = (JButton) named(view, "workspaceSolve");
      assertEquals(action, solve.getClientProperty("studio.actionId"));
      assertEquals(action != null, solve.isEnabled());
      assertEquals(action != null, view.unavailableReason("solve.options") == null);
      assertEquals("Solve grade. " + hint, solve.getAccessibleContext().getAccessibleName());
    });
  }

  private enum CatalogOutcome {
    FAILED("Needs solve. Studio couldn’t load solve options for grade.", null),
    NO_SOLVER("Needs solve. The engine offers no solver for grade.", null),
    CURRENT("Needs solve", "extension.earthworks.action.solve");

    private final String hint;
    private final String action;

    CatalogOutcome(String hint, String action) {
      this.hint = hint;
      this.action = action;
    }

    void answer(CompletableFuture<Object> catalog, LanguageServerSession engine) throws Exception {
      switch (this) {
        case FAILED -> catalog.completeExceptionally(new IOException("Solve catalog unavailable"));
        case NO_SOLVER ->
            catalog.complete(
                Map.of(
                    "jobs",
                    List.of(
                        Map.of(
                            "component",
                            "other",
                            "name",
                            "grade",
                            "kinds",
                            List.of("earthwork")))));
        case CURRENT ->
            catalog.complete(engine.request("ae/job/list", null).get(20, TimeUnit.SECONDS));
      }
    }
  }

  private record LastSolve(String original, Path solvedFile, byte[] bytes) {}

  private record DesignWords(
      Theme theme, Path site, WorkspaceView view, LanguageServerSession engine) {
    private static final String NEAREST_CHANGE = "Show nearest changed layer";
    private static final String LAST_SOLVE_NOTICE =
        "Cells are from the last solve; solve to update them.";

    void openSolvedDesign(EarthworksWorkspaceFixture.Inputs inputs) throws Exception {
      WorkspaceTestSupport.awaitLoaded(view);
      edt(view::extensionSession).ready().get(15, TimeUnit.SECONDS);
      SwingUtilities.invokeAndWait(
          () -> view.editorPanel().open(EarthworksWorkspaceFixture.DESIGN, 1, 1));
      EngineWaits.awaitResponsive(engine, 60);
      inputs.select(engine);
      EarthworksWorkspaceFixture.awaitGrade(engine, 60);
      SwingUtilities.invokeAndWait(() -> {
        view.reveal("grade");
        view.view3dPane().setMode(ViewMode.PLAN);
        view.setSize(WINDOW);
      });
      awaitInspector("Solved");
      SwingUtilities.invokeAndWait(() -> view.view3dPane().sliceView().setLayerY(-60));
      SwingTestSignals.awaitState(
          () ->
              view.view3dPane().sliceView().layerY() == -60
                  && view.view3dPane().sliceView().visible().stream()
                      .anyMatch(mark -> "grade".equals(mark.element())),
          "grade's solved cells on layer Y -60",
          60);
      layoutWorkspace();
    }

    int checkSolvedDesign() throws Exception {
      // Solved and current: the preview has nothing to add, and no surface asks for a solve.
      var solved = edt(() -> surfaces(view, engine));
      assertEquals(List.of(), solved.preview(), solved.toString());
      assertEquals("Solved", solved.inspector(), solved.toString());
      assertNull(solved.statusBar(), solved.toString());
      assertEquals("grade.ae", solved.tree().replace(", unsaved changes", ""), solved.toString());
      assertTrue(solved.run().startsWith("Solved"), solved.toString());
      assertTrue(solved.lastCheck().endsWith("no findings"), solved.toString());
      ReviewScreenshotTest.shoot("design-status-solved", theme, view, WINDOW);
      return edt(() -> DockAreaTest.boundsIn(view.editorPanel(), view).width);
    }

    int checkCurrentEmptyLayer() throws Exception {
      int highestLayer = edt(() -> view.view3dPane().sliceView().yRange()[1]);
      SwingUtilities.invokeAndWait(() -> {
        view.view3dPane().sliceView().setLayerY(highestLayer);
        Tabs.focusUnderline(view.view3dPane().paneHeader(), true);
      });
      awaitPreview(List.of("No design cells at Y " + highestLayer + "."));
      assertEquals(
          List.of("No design cells at Y " + highestLayer + "."),
          edt(() -> previewSentences(view.view3dPane())));
      var recovery = (JButton) edt(() -> button(view.view3dPane(), "Show nearest design layer"));
      assertNotNull(recovery, "The empty layer offers a jump to occupied cells");
      assertEquals("view.nearest-design-layer", recovery.getClientProperty("studio.actionId"));
      ReviewScreenshotTest.shoot("current-empty-layer-preview-focus", theme, view, WINDOW);
      SwingUtilities.invokeAndWait(() -> {
        Tabs.focusUnderline(view.view3dPane().paneHeader(), false);
        view.view3dPane().sliceView().setLayerY(-60);
      });
      return highestLayer;
    }

    LastSolve changePadLevel() throws Exception {
      // An edit leaves the cells of the last solve on screen, and every surface says one thing.
      var original = Files.readString(site.resolve(EarthworksWorkspaceFixture.DESIGN));
      // Matching the ground removes the fill from Y -60 but leaves Top at Y -62 unchanged.
      edit(view, "level = -60", "level = -61");
      var solvedFile = site.resolve("data/solved/grade.solved");
      byte[] lastSolve = Files.readAllBytes(solvedFile);
      EngineWaits.await(
          engine,
          () -> engine.diagnostics().stream().anyMatch(d -> SolveStanding.of(d).needed()),
          Duration.ofSeconds(60),
          () -> "The engine did not report the edit: " + engine.diagnostics());
      awaitInspector("Needs solve");
      await(
          () -> edt(() -> previewSentences(view.view3dPane()).contains(LAST_SOLVE_NOTICE)),
          () -> "Preview: " + edt(() -> previewSentences(view.view3dPane())));
      layoutWorkspace();
      var stale = edt(() -> surfaces(view, engine));
      assertTrue(stale.preview().contains(LAST_SOLVE_NOTICE), stale.toString());
      assertFalse(stale.preview().contains("Draw with the tools on the left."), stale.toString());
      assertEquals("Needs solve", stale.inspector(), stale.toString());
      assertEquals("1 element to solve", stale.statusBar(), stale.toString());
      assertTrue(stale.tree().endsWith("needs solve"), stale.toString());
      assertTrue(stale.run().startsWith("Needs solve"), stale.toString());
      assertTrue(stale.lastCheck().endsWith("1 element to solve"), stale.toString());
      for (var line : stale.everything())
        assertFalse(
            line.toLowerCase(Locale.ROOT).contains("finding")
                && !line.toLowerCase(Locale.ROOT).contains("no finding"),
            "a pending solve is not a finding: " + line + " in " + stale);
      ReviewScreenshotTest.shoot("design-status-needs-solve", theme, view, WINDOW);
      return new LastSolve(original, solvedFile, lastSolve);
    }

    void checkStaleEmptyLayer(int highestLayer) throws Exception {
      // A layer with no cells while the others have them says so, and offers the way to them.
      SwingUtilities.invokeAndWait(() -> view.view3dPane().sliceView().setLayerY(highestLayer));
      var expected =
          List.of("No design cells at Y " + highestLayer + " in the last solve. Solve to update.");
      awaitPreview(expected);
      var empty = edt(() -> surfaces(view, engine));
      assertEquals(expected, empty.preview(), "layer " + highestLayer);
      assertTrue(edt(() -> button(view.view3dPane(), "Show nearest design layer")) != null);
      ReviewScreenshotTest.shoot("design-status-empty-layer", theme, view, WINDOW);
      var preview = view.view3dPane();
      SwingUtilities.invokeAndWait(() -> {
        preview.sliceView().setLayerY(-62);
        preview.sliceView().setSectionZ(4);
      });
    }

    void checkReviewLayers() throws Exception {
      var preview = view.view3dPane();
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
      awaitPreview(List.of("No change on this layer."));
      assertEquals(-62, edt(() -> preview.sliceView().layerY()));
      assertEquals(4, edt(() -> preview.sliceView().sectionZ()));
      String action = "view.nearest-changed-layer";
      var jump = (JButton) edt(() -> button(preview, NEAREST_CHANGE));
      assertNotNull(jump, "an unchanged layer offers the nearest changed layer");
      assertEquals(action, jump.getClientProperty("studio.actionId"));
      assertTrue(jump.isEnabled() && jump.isFocusable());
      assertNull(edt(() -> view.unavailableReason(action)));
      assertEquals(List.of("No change on this layer."), edt(() -> previewSentences(preview)));
      ReviewScreenshotTest.shoot("review-keeps-layer", theme, view, WINDOW);
      var before = (JToggleButton) edt(() -> named(view, "solvePreviewBefore"));
      SwingUtilities.invokeAndWait(before::doClick);
      assertTrue(edt(before::isSelected));
      assertEquals(-62, edt(() -> preview.sliceView().layerY()));
      assertEquals(List.of("No change on this layer."), edt(() -> previewSentences(preview)));
      ReviewScreenshotTest.shoot("review-unchanged-layer", theme, view, WINDOW);
      SwingUtilities.invokeAndWait(jump::doClick);
      assertEquals(-60, edt(() -> preview.sliceView().layerY()));
      assertNotNull(edt(() -> view.unavailableReason(action)));
      var proposed = (JToggleButton) edt(() -> named(view, "solvePreviewProposed"));
      SwingUtilities.invokeAndWait(proposed::doClick);
      assertTrue(edt(proposed::isSelected));
      assertEquals(-60, edt(() -> preview.sliceView().layerY()));
      var reviewing = edt(() -> surfaces(view, engine));
      assertEquals(List.of(), reviewing.preview(), "inside a Review: " + reviewing);
      var summary = edt(() -> text(view, "solvePreviewSummary"));
      assertEquals("Fill 20 → 0 · Cut 0 unchanged", summary);
      ReviewScreenshotTest.shoot("design-status-review", theme, view, WINDOW);
      edt(() -> {
        var result = DockAreaTest.boundsIn(named(view, "solvePreviewSummary"), view);
        var job = DockAreaTest.boundsIn(named(view, "reviewJob"), view);
        var files = DockAreaTest.boundsIn(named(view, "solveFilePath"), view);
        assertTrue(result.height > 0 && result.getMaxY() <= job.y && job.y < files.y);
        return null;
      });
    }

    void checkReviewSection() throws Exception {
      var preview = view.view3dPane();
      SwingUtilities.invokeAndWait(() -> preview.setMode(ViewMode.ELEVATION));
      awaitPreview(List.of("No change in this section."));
      assertEquals(List.of("No change in this section."), edt(() -> previewSentences(preview)));
      ReviewScreenshotTest.shoot("review-keeps-section", theme, view, WINDOW);
      var sectionJump = (JButton) edt(() -> button(preview, NEAREST_CHANGE));
      assertNotNull(sectionJump);
      SwingUtilities.invokeAndWait(sectionJump::doClick);
      assertNotEquals(4, edt(() -> preview.sliceView().sectionZ()));
      assertNull(edt(() -> button(preview, NEAREST_CHANGE)));
      SwingUtilities.invokeAndWait(() -> preview.setMode(ViewMode.PLAN));
      assertEquals(-60, edt(() -> preview.sliceView().layerY()));
    }

    void acceptAndUndo(LastSolve saved) throws Exception {
      var preview = view.view3dPane();
      var accept = (JButton) edt(() -> named(view, "reviewSolveAccept"));
      SwingUtilities.invokeAndWait(accept::doClick);
      await(
          () ->
              edt(() -> !view.proposals().isOpen() && !proposals(view.proposals()).busy())
                  && !Arrays.equals(saved.bytes(), Files.readAllBytes(saved.solvedFile())),
          () -> "The reviewed solve was not saved");
      assertEquals(-60, edt(() -> preview.sliceView().layerY()));
      SwingUtilities.invokeAndWait(() -> {
        preview.sliceView().setLayerY(-61);
        preview.sliceView().setSectionZ(4);
      });
      SwingUtilities.invokeAndWait(() -> view.run(ReviewTestHooks.UNDO_ACCEPT));
      await(
          () ->
              edt(() -> !proposals(view.proposals()).busy())
                  && Arrays.equals(saved.bytes(), Files.readAllBytes(saved.solvedFile())),
          () -> "Undo did not restore the last solve");
      assertEquals(-61, edt(() -> preview.sliceView().layerY()));
      assertEquals(4, edt(() -> preview.sliceView().sectionZ()));
    }

    void checkBrokenSource(String original) throws Exception {
      // A source that does not compile keeps the element, and mending it brings everything back.
      var broken = original.stripTrailing() + "\n}}\n";
      SwingUtilities.invokeAndWait(() -> {
        var source = ExtensionUiFixture.currentEditor(view.editorPanel());
        source.setText(broken);
        source.setCaretPosition(source.getText().length());
      });
      EngineWaits.await(
          engine,
          () -> engine.diagnostics().stream().anyMatch(SolveStanding::designError),
          Duration.ofSeconds(60),
          () -> "The engine did not refuse the source: " + engine.diagnostics());
      SwingTestSignals.awaitState(
          () -> {
            var widget = named(view, "workspaceSolve");
            return widget instanceof JButton solve
                && "Fix the error in grade.ae to solve".equals(solve.getToolTipText());
          },
          "Solve to report the error in grade.ae",
          60);
      layoutWorkspace();
      var refused = edt(() -> surfaces(view, engine));
      assertEquals(
          "grade",
          edt(() -> InspectorTestHooks.shownElement(view.elementInspector())),
          refused.toString());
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
      ReviewScreenshotTest.shoot("design-status-source-error", theme, view, WINDOW);
    }

    void restoreSource(String original, int editorWidth) throws Exception {
      SwingUtilities.invokeAndWait(() -> {
        var source = ExtensionUiFixture.currentEditor(view.editorPanel());
        source.setText(original);
        source.setCaretPosition(1);
      });
      EngineWaits.await(
          engine,
          () ->
              engine.diagnostics().stream().noneMatch(SolveStanding::designError)
                  && !engine.checkingDesign(),
          Duration.ofSeconds(60),
          () -> "The engine kept refusing: " + engine.diagnostics());
      SwingTestSignals.awaitState(
          () ->
              named(view.elementInspector(), "earthworks-solve") instanceof JButton solve
                  && solve.isVisible(),
          "the Inspector to offer Solve again",
          60);
      layoutWorkspace();
      var mended = edt(() -> surfaces(view, engine));
      assertEquals(
          "grade",
          edt(() -> InspectorTestHooks.shownElement(view.elementInspector())),
          mended.toString());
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
      ReviewScreenshotTest.shoot("design-status-source-repaired", theme, view, WINDOW);
    }

    private void awaitInspector(String expected) throws Exception {
      await(
          () -> edt(() -> expected.equals(text(view, "earthworks-solve-state"))),
          () ->
              "Expected Inspector to say "
                  + expected
                  + ". Found: "
                  + edt(() -> text(view, "earthworks-solve-state")));
    }

    private void awaitPreview(List<String> expected) throws Exception {
      await(
          () -> edt(() -> expected.equals(previewSentences(view.view3dPane()))),
          () ->
              "Expected preview "
                  + expected
                  + ". Found: "
                  + edt(() -> previewSentences(view.view3dPane())));
      layoutWorkspace();
    }

    private void layoutWorkspace() throws Exception {
      SwingUtilities.invokeAndWait(() -> {
        // Keep Inspector selected so the capture can show its words alongside the preview.
        view.dockHost().showPane("inspector");
        for (int pass = 0; pass < 4; pass++) layout(view);
      });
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

  private static final List<String> PREVIEW_SENTENCE_STARTS =
      List.of(
          "Cells are from",
          "No design cells at",
          "No cells on",
          "No change on",
          "No change in",
          "Solve to make",
          "Draw with",
          "Add an element",
          "The last attempt",
          "The shapes make");

  private static void collect(Component component, List<String> into) {
    if (!visible(component)) return;
    if (component instanceof JLabel label) {
      var text = label.getText();
      if (text != null && PREVIEW_SENTENCE_STARTS.stream().anyMatch(text::startsWith))
        into.add(text);
    }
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
    SolvePreviewSteps.start(view);
  }

  private static String text(Component view, String name) {
    return switch (named(view, name)) {
      case JTextComponent text -> text.getText();
      case JLabel label -> label.getText();
      case null, default -> "";
    };
  }
}
