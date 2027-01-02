package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.EarthworksSite.selector;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.formdev.flatlaf.util.UIScale;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.GraphicsEnvironment;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JToggleButton;
import javax.swing.JTree;
import javax.swing.SwingUtilities;
import javax.swing.text.BadLocationException;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.EarthworksSite;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.StudioModule;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.lsp.SolveStanding;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.tools.DrawingPrompt;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.kit.DescribedMenu;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.dock.DockingHost;
import org.assemblyengine.studio.workspace.dock.WorkspaceFit;
import org.assemblyengine.studio.workspace.findings.FindingsTestHooks;
import org.assemblyengine.studio.workspace.inspector.FindingCopy;
import org.assemblyengine.studio.workspace.inspector.InspectorTestHooks;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

/// The whole workspace distinguishes a pending solve from an invalid source file or module.
class NeedsSolveScreenshotTest {
  private static final Dimension WINDOW = new Dimension(1440, 900);
  private static final Path GRADE = EarthworksWorkspaceFixture.WORLD_DESIGN;
  @TempDir Path temporary;

  @ParameterizedTest
  @EnumSource(Theme.class)
  void firstSelectionSettlesFromEitherSurface(Theme theme) throws Exception {
    for (var surface : SelectionSurface.values()) {
      var failure = new AtomicReference<Throwable>();
      var previous =
          edt(() -> {
            var thread = Thread.currentThread();
            var handler = thread.getUncaughtExceptionHandler();
            thread.setUncaughtExceptionHandler((_, error) -> failure.compareAndSet(null, error));
            return handler;
          });
      try {
        firstSelection(theme, surface, failure);
      } finally {
        SwingUtilities.invokeAndWait(
            () -> Thread.currentThread().setUncaughtExceptionHandler(previous));
      }
      failOnEventException(failure);
    }
  }

  private enum SelectionSurface {
    SITE("site"),
    PREVIEW("preview");

    final String screenshotSuffix;

    SelectionSurface(String screenshotSuffix) {
      this.screenshotSuffix = screenshotSuffix;
    }
  }

  private void firstSelection(
      Theme theme, SelectionSurface surface, AtomicReference<Throwable> failure) throws Exception {
    var screenshot = "first-selection-" + surface.screenshotSuffix;
    var fixture = openEarthwork(theme, screenshot);
    var view = fixture.view();
    var engine = fixture.engine();
    var frame = prepareFirstSelectionWindow(view);
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      edt(view::extensionSession).ready().get(15, TimeUnit.SECONDS);
      await(
          () -> {
            failOnEventException(failure);
            return engine.elements().stream()
                .anyMatch(element -> element.name().equals("bay.grade"));
          },
          () -> "The engine did not publish grade on startup: " + engine.diagnostics());
      SwingUtilities.invokeAndWait(() -> {
        assertNull(
            InspectorTestHooks.shownElement(view.elementInspector()),
            "This must be the first selection.");
        view.dockHost().showPane(surface == SelectionSurface.SITE ? "site" : "inspector");
        view.view3dPane().setMode(ViewMode.PLAN);
        view.view3dPane().sliceView().setLayerY(-60);
        layout(view);
      });
      selectGrade(fixture, surface, failure);
      // Inspect the selected element in the visible pane. The Site tree and Inspector share a
      // dock, and the native dock does not accept a pane selection before the window is packed.
      SwingUtilities.invokeAndWait(() -> view.dockHost().showPane("inspector"));
      var captured = new AtomicReference<BufferedImage>();
      await(
          () -> {
            failOnEventException(failure);
            return edt(() -> {
              if (!engine.designCurrent() || !firstSelectionReady(view)) return false;
              captured.set(
                  ReviewScreenshotTest.capture(
                      view, WINDOW, () -> assertFirstSelectionInspector(view)));
              return true;
            });
          },
          () -> firstSelectionFailure(view, theme, screenshot, surface, engine));
      ReviewScreenshotTest.writeCapture(screenshot, theme, captured.get());
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        view.dispose();
        if (frame != null) frame.dispose();
      });
    }
  }

  private static JFrame prepareFirstSelectionWindow(WorkspaceView view) throws Exception {
    return edt(() -> {
      view.setSize(WINDOW);
      if (GraphicsEnvironment.isHeadless()) return null;
      var window = new JFrame("First selection test");
      window.setContentPane(view);
      view.setPreferredSize(WINDOW);
      window.pack();
      assertInstanceOf(DockingHost.class, view.dockHost());
      return window;
    });
  }

  private static boolean firstSelectionReady(WorkspaceView view) {
    var inspector = view.elementInspector();
    return "inspector".equals(view.dockHost().selectedTaskPane())
        && "bay.grade".equals(InspectorTestHooks.shownElement(inspector))
        && new ShapeId("areas", 0, "box").equals(inspector.currentAddress())
        && named(inspector, "earthworks-solve-state") instanceof JTextComponent state
        && state.isVisible()
        && "Solved".equals(state.getText())
        && named(inspector, "earthworks-solve") instanceof JButton solve
        && solve.isEnabled()
        && named(view, "workspaceSolve") instanceof JButton run
        && run.isVisible()
        && run.getParent().isVisible()
        && run.isEnabled()
        && "Solve bay.grade".equals(run.getText())
        && state.getText().equals(run.getToolTipText());
  }

  private static String firstSelectionFailure(
      WorkspaceView view,
      Theme theme,
      String screenshot,
      SelectionSurface surface,
      LanguageServer engine)
      throws Exception {
    ReviewScreenshotTest.shoot(screenshot + "-unsettled", theme, view, WINDOW);
    return edt(() -> {
      var run = (JButton) named(view, "workspaceSolve");
      return "First selection did not settle from "
          + surface
          + ". Pane: "
          + view.dockHost().selectedTaskPane()
          + ". Inspector: "
          + text(view.elementInspector(), "earthworks-solve-state")
          + ". Toolbar: "
          + run.getToolTipText()
          + ". Findings: "
          + engine.diagnostics();
    });
  }

  private static void selectGrade(
      Earthwork fixture, SelectionSurface surface, AtomicReference<Throwable> failure)
      throws Exception {
    var view = fixture.view();
    if (surface == SelectionSurface.SITE) {
      // The engine lists grade before it tells its listeners, and the Site tree reads the list
      // only when told, so the row comes a moment after grade is listed.
      await(
          () -> {
            failOnEventException(failure);
            return edt(() -> selectFromSite(view));
          },
          () -> "Grade did not appear in the real Site tree.");
      return;
    }
    await(
        () -> {
          failOnEventException(failure);
          return edt(() -> selectFromPreview(view));
        },
        () ->
            edt(() -> {
              var slice = view.view3dPane().sliceView();
              return "Grade was not pickable in Top at Y "
                  + slice.layerY()
                  + " in "
                  + Arrays.toString(slice.yRange())
                  + ": "
                  + slice.drawingBounds()
                  + ", "
                  + slice.visible()
                  + ", context "
                  + fixture.engine().context();
            }));
  }

  private static void assertFirstSelectionInspector(WorkspaceView view) {
    var inspector = view.elementInspector();
    var fixed = named(inspector, "inspectorFixedRegion");
    var name = (JLabel) named(fixed, "inspectorElementName");
    var source = (JLabel) named(fixed, "inspectorElementSource");
    var state = assertInstanceOf(JTextComponent.class, named(fixed, "earthworks-solve-state"));
    var solve = named(fixed, "earthworks-solve");
    assertTrue(name.isVisible() && !name.getText().isBlank());
    assertTrue(source.isVisible() && source.getText().contains("grade.ae:"));
    assertTrue(state.isVisible());
    assertEquals("Solved", state.getText());
    assertTrue(SwingUtilities.isDescendingFrom(solve, fixed));
    assertTrue(fixed.isVisible() && solve.getWidth() > 0);
    var run = assertInstanceOf(JButton.class, named(view, "workspaceSolve"));
    assertEquals(state.getText(), run.getToolTipText());
    assertTrue(Buttons.acts(run) && run.getWidth() > 0);
    assertEquals("bay/grade.ae:1", view.caretPlace());
  }

  private static void failOnEventException(AtomicReference<Throwable> failure) {
    if (failure.get() != null)
      fail("The event thread threw during first selection.", failure.get());
  }

  private static boolean selectFromSite(WorkspaceView view) {
    var tree = WorkspaceTestSupport.component(view, JTree.class);
    for (int row = 0; row < tree.getRowCount(); row++) {
      var path = tree.getPathForRow(row);
      var item = SiteTreeTest.item(path);
      if (item.declaration() != null && item.declaration().name().equals("bay.grade")) {
        if (GraphicsEnvironment.isHeadless()) {
          tree.setSelectionPath(path);
        } else {
          var bounds = tree.getRowBounds(row);
          clickAt(tree, bounds.x + bounds.width / 2, bounds.y + bounds.height / 2);
        }
        return true;
      }
      if (EarthworksWorkspaceFixture.WORLD_DESIGN.equals(item.file())) tree.expandPath(path);
    }
    return false;
  }

  private static boolean selectFromPreview(WorkspaceView view) {
    var preview = view.view3dPane().sliceView();
    var range = preview.yRange();
    if (range[0] > -60 || range[1] < -60) return false;
    if (preview.layerY() != -60) preview.setLayerY(-60);
    var mark = preview.visible().stream().filter(m -> m.element().equals("bay.grade")).findFirst();
    if (mark.isEmpty()) return false;
    layout(view);
    preview.fit();
    var run = mark.get().run();
    var pixel = preview.placementPixel(run.x(), run.y(), run.z());
    var x = (int) pixel[0];
    var y = (int) pixel[1];
    if (!preview.drawingBounds().contains(x, y)) return false;
    clickAt(preview, x, y);
    return true;
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void incompatibleApiStaysVisibleAboveTheWorkspace(Theme theme) throws Exception {
    var site = temporary.resolve("site").toAbsolutePath();
    var components = Files.createDirectories(site.resolve(".ae/components"));
    Files.writeString(site.resolve("site.ae"), "site scratch { language = 1 }\n");
    var jar = site.resolve("component.jar");
    try (var zipped = new ZipOutputStream(Files.newOutputStream(jar))) {
      zipped.putNextEntry(new ZipEntry("component.json"));
      zipped.write(
          Json.encode(
                  Map.of(
                      "id",
                      "earthworks",
                      "api",
                      "0.5.16",
                      "requires",
                      List.of(),
                      "exports",
                      List.of(),
                      "entry",
                      "ew.Engine",
                      "studio",
                      Map.of("api", "9.0.0", "entry", "ew.Studio")))
              .getBytes(StandardCharsets.UTF_8));
      zipped.closeEntry();
    }
    var digest = digest(jar);
    Files.move(jar, components.resolve(digest + ".jar"));
    Files.writeString(
        site.resolve("ae.lock"),
        Json.encode(
            Map.of("components", Map.of("earthworks", "sha256:" + digest), "libraries", Map.of())));
    var model = DemoSite.openLocal(site);
    var view = openTrustedWithoutEngine(model, theme);
    try {
      edt(view::extensionSession).ready().get(15, TimeUnit.SECONDS);
      assertEquals(LanguageServer.State.UNAVAILABLE, model.lsp().state());
      ReviewScreenshotTest.shoot("unsupported-extension", theme, view, WINDOW);
      edt(() -> {
        var notice = assertInstanceOf(JTextComponent.class, named(view, "extensionLoadNotice"));
        assertTrue(notice.isVisible() && notice.getWidth() > 0);
        assertTrue(notice.getText().contains("earthworks"));
        assertFalse(notice.getText().contains("9.0.0"));
        var details =
            assertInstanceOf(JToggleButton.class, named(view, "extensionLoadNoticeDetails"));
        var output =
            assertInstanceOf(JTextComponent.class, named(view, "extensionLoadNoticeDetailsOutput"));
        assertTrue(output.getText().contains("9.0.0"));
        assertTrue(output.getText().contains(StudioModule.API_VERSION));
        details.doClick();
        view.status("Another status message.");
        assertTrue(notice.isVisible());
        return null;
      });
      ReviewScreenshotTest.shoot("unsupported-extension-details", theme, view, WINDOW);
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private WorkspaceView openTrustedWithoutEngine(DemoSite site, Theme theme) throws Exception {
    var preferences = new StudioPreferences(temporary.resolve("state/preferences.properties"));
    preferences.setSiteTrust(site.root(), true);
    return edt(() -> {
      StudioTheme.install(theme);
      var runs = new MutationRuns();
      return WorkspaceView.of(site)
          .changeTheme(t -> {})
          .preferences(preferences)
          .mutationRuns(runs)
          .engine(WorkspaceEngine.none())
          .build();
    });
  }

  static Stream<Theme> stopRepairThemes() {
    int repeats = Integer.parseInt(System.getenv().getOrDefault("STUDIO_STOP_REPAIR_REPEATS", "1"));
    return IntStream.range(0, repeats).boxed().flatMap(pass -> Arrays.stream(Theme.values()));
  }

  @ParameterizedTest
  @MethodSource("stopRepairThemes")
  void editedEarthworkShowsOnePendingSolveAndKeepsItsTopOutlines(Theme theme) throws Exception {
    var fixture = openEarthwork(theme, "earthworks");
    var view = fixture.view();
    try {
      var original = showSolvedGrade(fixture);
      captureLayoutWidths(view, theme, "solved");
      editGradeAndCapturePendingSolve(fixture, original, theme);
      captureDrawingAndSelection(fixture.view(), theme);
      captureRepairs(fixture, theme);
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static String showSolvedGrade(Earthwork fixture) throws Exception {
    var view = fixture.view();
    var engine = fixture.engine();
    var site = fixture.root();
    edt(view::extensionSession).ready().get(15, TimeUnit.SECONDS);
    assertEquals(1, edt(() -> view.extensionSession().loadedModules().size()));
    String original = Files.readString(site.resolve(GRADE));
    WorkspaceTestSupport.awaitLoaded(view);
    SwingUtilities.invokeAndWait(() -> view.editorPanel().open(GRADE, 1, 1));
    await(() ->
        engine.state() == LanguageServer.State.READY
            || engine.state() == LanguageServer.State.PAUSED);
    engine
        .setContext(
            LanguageContext.Change.select(selector(site.resolve(".ae-world/snapshots"))),
            LanguageContext.Change.select(selector(site.resolve(".ae-world/registry"))))
        .get(60, TimeUnit.SECONDS);
    await(
        () -> engine.elements().stream().anyMatch(e -> e.name().equals("bay.grade")),
        () ->
            "The pinned engine did not publish grade: "
                + engine.state()
                + " "
                + engine.context()
                + " "
                + engine.diagnostics()
                + " "
                + engine.exit());
    SwingUtilities.invokeAndWait(() -> {
      view.reveal("bay.grade");
      view.view3dPane().setMode(ViewMode.PLAN);
    });
    await(() -> edt(() -> "Solved".equals(text(view, "earthworks-solve-state"))));
    await(() ->
        edt(() ->
            named(view, "workspaceSolve") instanceof JButton solve
                && solve.getText().equals("Solve bay.grade")
                && solve.getToolTipText().startsWith("Solved")
                && solve
                    .getAccessibleContext()
                    .getAccessibleName()
                    .equals("Solve bay.grade. Solved")));
    SwingUtilities.invokeAndWait(() -> view.view3dPane().sliceView().setLayerY(-60));
    // The solve state can arrive before the preview has adopted its cells. Let Top show
    // the solved cut before editing so the pending-solve capture starts with that cut.
    SwingTestSignals.awaitState(
        () ->
            view.view3dPane().sliceView().visible().stream()
                .anyMatch(mark -> mark.element().equals("bay.grade")),
        "the solved grade cells in Top at Y -60",
        30);
    return original;
  }

  private static void editGradeAndCapturePendingSolve(
      Earthwork fixture, String original, Theme theme) throws Exception {
    var view = fixture.view();
    var engine = fixture.engine();
    SwingUtilities.invokeAndWait(() -> {
      var source = ExtensionUiFixture.currentEditor(view.editorPanel());
      int at = original.indexOf("[10, -56, 10]");
      assertTrue(at >= 0);
      source.replaceRange("11", at + 1, at + 3);
      view.reveal("bay.grade");
    });
    await(
        () -> engine.diagnostics().stream().anyMatch(d -> SolveStanding.of(d).needed()),
        () -> "Engine did not report the edit: " + engine.state() + " " + engine.diagnostics());
    await(
        () -> edt(() -> "Needs solve".equals(text(view, "earthworks-solve-state"))),
        () -> "Inspector solve state: " + edt(() -> text(view, "earthworks-solve-state")));
    await(
        () -> edt(() -> "1 element to solve".equals(text(view, "findingCounts"))),
        () -> "Status count: " + edt(() -> text(view, "findingCounts")));
    await(
        () ->
            edt(() ->
                named(view.elementInspector(), "earthworks-solve") instanceof JButton solve
                    && solve.isVisible()
                    && solve.isEnabled()),
        () -> edt(() -> view.unavailableReason("extension.earthworks.action.solve")));
    assertTrue(engine.diagnostics().stream().allMatch(d -> SolveStanding.of(d).needed()));
    SwingUtilities.invokeAndWait(() -> {
      view.view3dPane().sliceView().setLayerY(-60);
      var finding = FindingsTestHooks.live(view.allFindings()).getFirst();
      assertEquals(
          "The design or the ground changed since the last solve", FindingCopy.title(finding));
      assertTrue(FindingCopy.details(finding).startsWith("AE3005\n"));
      MenuBars.dispatch(view, "plan.again");
      assertEquals("Solve bay.grade first.", text(view, "statusMessage"));
      var recovery = assertInstanceOf(JButton.class, named(view, "statusRecovery"));
      assertTrue(recovery.isVisible());
      assertEquals("Solve", recovery.getText());
    });
    ReviewScreenshotTest.shoot("needs-solve-workspace", theme, view, WINDOW);
    captureLayoutWidths(view, theme, "needs-solve");
  }

  private static void captureDrawingAndSelection(WorkspaceView view, Theme theme) throws Exception {
    await(() -> edt(() -> view.unavailableReason("inspector.redraw") == null));
    SwingUtilities.invokeAndWait(() -> view.run("inspector.redraw"));
    captureLayoutWidths(view, theme, "drawing");
    SwingUtilities.invokeAndWait(() -> {
      view.run("tools.cancel");
      view.reveal("bay.berm");
    });
    await(() ->
        edt(() ->
            view.elementInspector().currentMembers() != null
                && view.elementInspector()
                    .currentMembers()
                    .members()
                    .element()
                    .name()
                    .equals("bay.berm")));
    SwingUtilities.invokeAndWait(() -> {
      var slice = view.view3dPane().sliceView();
      assertEquals(-60, slice.layerY(), "Selecting the landform must not move the layer.");
      slice.setLayerY(0);
    });
    captureLayoutWidths(view, theme, "plain");
    await(() -> edt(() -> view.unavailableReason("inspector.addPoint") == null));
    SwingUtilities.invokeAndWait(() -> view.run("inspector.addPoint"));
    captureLayoutWidths(view, theme, "drawing-points");
    SwingUtilities.invokeAndWait(() -> {
      var preview = view.view3dPane();
      var hint = assertInstanceOf(JTextComponent.class, named(preview, "previewGripHint"));
      assertFalse(hint.isVisible());
      view.run("tools.cancel");
      assertTrue(hint.isVisible(), "Cancelling restores the hint on the selected points.");
      view.reveal("bay.grade");
      view.view3dPane().sliceView().setLayerY(-60);
    });
    await(() ->
        edt(() ->
            view.elementInspector().currentMembers() != null
                && view.elementInspector()
                    .currentMembers()
                    .members()
                    .element()
                    .name()
                    .equals("bay.grade")));
    SwingUtilities.invokeAndWait(() -> {
      var solve =
          assertInstanceOf(JButton.class, named(view.elementInspector(), "earthworks-solve"));
      assertTrue(solve.isVisible() && solve.getWidth() > 0);
      assertTrue(view.editorPanel().selectedEditor().hasFindingAt(0));
      assertTrue(view.view3dPane().sliceView().hasOutlineInSlice());
      assertFalse(
          ExtensionUiFixture.currentEditor(view.editorPanel()).getParserNotices().stream()
              .anyMatch(notice -> notice.getMessage().contains("AE3005")));
    });
  }

  private static void captureRepairs(Earthwork fixture, Theme theme) throws Exception {
    var view = fixture.view();
    var engine = fixture.engine();
    captureFinding(view, engine, theme);
    // The layout checks above include a fitted landform. The repair checks edit pad levels
    // repeatedly, so use the surveyed area and no stale landform candidate for that sequence.
    changeText(view, "  fits = [berm]\n", "");
    captureLegacyStop(view, theme);
    captureAddressedStop(view, theme);
    captureAreaFloorStop(view, theme);
    if (theme == Theme.DARK) {
      changeText(view, "level = -61", "level = -59");
      // Exercise the broken listener without racing the source save and check.
      SwingUtilities.invokeAndWait(() -> view.run("file.save"));
      await(() ->
          Files.readString(fixture.root().resolve(GRADE)).contains("level = -59")
              && !engine.checkingDesign()
              && engine.diagnostics().stream().noneMatch(SolveStanding::designError)
              && edt(() -> text(view.elementInspector(), "field-pads-0-level").endsWith("-59")));
      aBrokenSolveObserverFallsBackToStudio(view);
    }
  }

  private record Earthwork(Path root, WorkspaceView view, LanguageServerSession engine) {}

  private Earthwork openEarthwork(Theme theme, String name) throws Exception {
    var fixture = EarthworksSite.copyTo(temporary.resolve(name));
    var model = EarthworksWorkspaceFixture.world(fixture);
    return new Earthwork(
        fixture.site(),
        open(model, theme, fixture.studioModuleDigest(), fixture.engine()),
        (LanguageServerSession) model.lsp());
  }

  private static void captureLayoutWidths(WorkspaceView view, Theme theme, String state)
      throws Exception {
    // These widths are about the Inspector, which shares the task slot with Site.
    SwingUtilities.invokeAndWait(() -> view.dockHost().showPane("inspector"));
    for (var size : List.of(WINDOW, new Dimension(1280, 800), new Dimension(1100, 760))) {
      ReviewScreenshotTest.shoot("workspace-layout-" + state + "-" + size.width, theme, view, size);
      edt(() -> {
        var preview = view.view3dPane();
        var editor = view.editorPanel();
        var inspector = view.elementInspector();
        var drawing = DockAreaTest.boundsIn(preview, view);
        var source = DockAreaTest.boundsIn(editor, view);
        var properties = DockAreaTest.boundsIn(inspector, view);
        int previewMin = StudioTheme.px("dock-preview-min-width");
        int editorMin = StudioTheme.px("dock-editor-min-width");
        int inspectorMin = StudioTheme.px("dock-properties-min-width");
        assertTrue(drawing.width >= previewMin, drawing.toString());
        assertTrue(source.width >= editorMin, source.toString());
        assertTrue(properties.width >= inspectorMin, properties.toString());
        // Inspector is a task pane in the left slot, so it comes before the editor and the
        // preview. Below the roomy width the slot folds over the editor instead.
        boolean roomy = size.width >= UIScale.scale(WorkspaceFit.ROOMY);
        if (roomy) assertTrue(properties.getMaxX() <= source.x, properties + " " + source);
        assertTrue(
            drawing.x >= source.getMaxX() || drawing.y >= source.getMaxY(), drawing + " " + source);
        assertTrue(properties.height >= size.height - 120, properties.toString());
        if (state.startsWith("drawing")) {
          var hint = assertInstanceOf(JTextComponent.class, named(preview, "previewGripHint"));
          assertFalse(hint.isVisible(), "Only the drawing prompt uses the floating spot.");
          var title = assertInstanceOf(JTextComponent.class, named(preview, "drawingStepTitle"));
          var finish = assertInstanceOf(JButton.class, named(preview, "drawingFinish"));
          assertTrue(title.isVisible());
          assertTrue(
              title.getWidth()
                  >= title.getFontMetrics(title.getFont()).stringWidth(title.getText()),
              () -> "Full drawing step title at " + size + ": " + title.getText());
          assertTrue(finish.isVisible());
          var buttonInsets = finish.getInsets();
          int buttonLabel = finish.getFontMetrics(finish.getFont()).stringWidth(finish.getText());
          assertTrue(
              finish.getWidth() >= buttonLabel + buttonInsets.left + buttonInsets.right,
              () -> "Full drawing finish label at " + size + ": " + finish.getText());
        }
        return null;
      });
    }
    // The steps after these pictures work at the usual window, where the task slot is docked.
    SwingUtilities.invokeAndWait(() -> {
      view.setSize(WINDOW);
      for (int pass = 0; pass < 6; pass++) layout(view);
    });
  }

  private static void captureFinding(WorkspaceView view, LanguageServerSession engine, Theme theme)
      throws Exception {
    changeText(view, "replant = none", "replant = large");
    await(
        () ->
            engine.diagnostics().stream().anyMatch(SolveStanding::designError)
                && edt(
                    () -> readyMessages(view, "Go to setting") && choiceRepairPicker(view) != null),
        () ->
            "The choice repair was not visible in both slots: "
                + engine.diagnostics()
                + " / messages: "
                + edt(() -> readyMessages(view, "Go to setting"))
                + " / picker: "
                + edt(() -> choiceRepairStatus(view)));
    var finding =
        engine.diagnostics().stream()
            .filter(diagnostic -> "AE2500".equals(diagnostic.code()))
            .findFirst()
            .orElseThrow();
    ReviewScreenshotTest.shoot("design-finding-workspace", theme, view, WINDOW);
    SwingUtilities.invokeAndWait(() -> {
      var inInspector = view.elementInspector();
      var inView = view.view3dPane();
      assertEquals(text(inInspector, "designMessageText"), text(inView, "designMessageText"));
      assertEquals(
          "Replanting: This choice is not available", text(inInspector, "designMessageText"));
      assertEquals(new ShapeId("replant", -1, null), inInspector.currentAddress());
      var message = named(inInspector, "inspectorElementMessage");
      assertTrue(message.isVisible());
      assertTrue(
          SwingUtilities.isDescendingFrom(message, named(inInspector, "inspectorFixedRegion")));
      var rowError = assertInstanceOf(JTextComponent.class, named(inInspector, "refusal-replant"));
      assertTrue(rowError.isVisible());
      assertEquals("This choice is not available", rowError.getText());
      assertTrue(
          SwingUtilities.isDescendingFrom(
              named(inInspector, "designMessageText"),
              named(inInspector, "inspectorElementMessage")));
      var details = assertInstanceOf(JToggleButton.class, named(inView, "designMessageDetails"));
      var raw = assertInstanceOf(JTextComponent.class, named(inView, "designMessageRaw"));
      assertFalse(raw.isVisible());
      click(view, details);
      assertTrue(raw.isVisible());
      assertEquals("AE2500\n" + finding.message() + "\n" + finding.cause(), raw.getText());
    });
    ReviewScreenshotTest.shoot("design-finding-details", theme, view, WINDOW);
    repairChoiceAndUndo(view, engine);
    assertDeletedChoiceKeyFallsBackToSource(view);
    changeText(view, " ".repeat("replant = ".length()) + "large", "replant = none");
    await(() -> engine.diagnostics().stream().noneMatch(SolveStanding::designError));
  }

  private static void repairChoiceAndUndo(WorkspaceView view, LanguageServerSession engine)
      throws Exception {
    String invalid = edt(() -> view.editorPanel().currentText());
    SwingUtilities.invokeAndWait(() -> {
      var picker = choiceRepairPicker(view);
      assertNotNull(picker);
      var combo = picker.combo();
      assertTrue(combo.isEnabled());
      selectChoice(picker, "match");
    });
    await(
        () ->
            engine.diagnostics().stream().noneMatch(SolveStanding::designError)
                && edt(() ->
                    invalid
                            .replace("replant = large", "replant = match")
                            .equals(view.editorPanel().currentText())
                        && view.statusBar()
                            .message()
                            .equals("Replanting set to Match. " + Actions.designUndoHint())),
        () ->
            "The choice edit did not finish: "
                + engine.diagnostics()
                + " / "
                + edt(() -> view.statusBar().message()));
    SwingUtilities.invokeAndWait(() -> {
      var source = ExtensionUiFixture.currentEditor(view.editorPanel());
      assertEquals("Undo Set Replanting", view.historyActionName(false, source));
      try (var focus = new DesignEditUndoTest.Focus()) {
        focus.press(source, "edit.undo");
      }
    });
    await(() ->
        edt(() ->
            invalid.equals(view.editorPanel().currentText())
                && readyMessages(view, "Go to setting")
                && choiceRepairPicker(view) != null));
  }

  private static DescribedMenu<?> choiceRepairPicker(WorkspaceView view) {
    var component = named(view.elementInspector(), "field-replant");
    return component instanceof DescribedMenu<?> menu
            && menu.isVisible()
            && menu.combo().isVisible()
        ? menu
        : null;
  }

  private static String choiceRepairStatus(WorkspaceView view) {
    var component = named(view.elementInspector(), "field-replant");
    return component == null
        ? "missing"
        : component.getClass().getSimpleName()
            + " / visible "
            + component.isVisible()
            + " / description "
            + (component instanceof DescribedMenu<?> menu
                ? menu.combo().getAccessibleContext().getAccessibleDescription()
                : component.getAccessibleContext().getAccessibleDescription());
  }

  private static void selectChoice(DescribedMenu<?> menu, String value) {
    var combo = menu.combo();
    for (int index = 0; index < combo.getItemCount(); index++)
      if (value.equals(combo.getItemAt(index).value())) {
        combo.setSelectedIndex(index);
        return;
      }
    throw new AssertionError("Choice is not offered: " + value);
  }

  private static void assertDeletedChoiceKeyFallsBackToSource(WorkspaceView view) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var source = ExtensionUiFixture.currentEditor(view.editorPanel());
      var action =
          assertInstanceOf(JButton.class, named(view.elementInspector(), "designMessageAction"));
      var picker = choiceRepairPicker(view);
      assertNotNull(picker);
      int from = source.getText().indexOf("replant = ");
      int until = from + "replant = ".length();
      var before = source.getText();
      source.replaceRange(" ".repeat(until - from), from, until);
      String orphan =
          before.substring(0, from) + " ".repeat(until - from) + before.substring(until);
      source.setCaretPosition(0);
      action.doClick(0);
      assertTrue(source.getCaretPosition() >= until, "The stale action returns to source.");
      selectChoice(picker, "match");
      assertEquals(
          orphan, source.getText(), "The stale picker must not replace the orphan literal.");
    });
  }

  private static void captureLegacyStop(WorkspaceView view, Theme theme) throws Exception {
    changeText(view, "[11, -56, 10]", "[10, -56, 10]");
    changeText(view, "level = -60", "level = -59");
    clickSolveWhenReady(view);
    // Earthworks shows the stop before it has read the last solve's counts, which its state's
    // tooltip then names, so wait for both.
    await(
        () ->
            edt(() ->
                readyMessages(view, "Pick pad level")
                    && solveStateTip(view).contains("Last solve, before your changes")),
        () ->
            "The solve stop did not name the pad and the last solve: "
                + edt(() -> text(view.elementInspector(), "designMessageText"))
                + " / "
                + edt(() -> solveStateTip(view)));
    SwingUtilities.invokeAndWait(() -> {
      var inspector = view.elementInspector();
      var preview = view.view3dPane();
      var state =
          assertInstanceOf(JTextComponent.class, named(inspector, "earthworks-solve-state"));
      assertEquals("Solve stopped", state.getText());
      assertEquals(StudioTheme.color("warning-text"), state.getForeground());
      String headline = text(inspector, "designMessageText");
      assertEquals(
          "Pad 1's level of -59 is above what Area 1's slopes can reach (highest -60)."
              + " At 4, -61, 6.",
          headline);
      assertEquals(headline, text(preview, "designMessageText"));
      assertTrue(
          SwingUtilities.isDescendingFrom(
              named(inspector, "designMessageText"), named(inspector, "inspectorMessage")));
      layout(view);
      layout(view);
      var show = assertInstanceOf(JButton.class, named(inspector, "designMessageSecondary"));
      assertEquals("Show in view", show.getText());
      assertEquals(show.getSize(), show.getVisibleRect().getSize(), "Show in view is clipped");
      assertTrue(show.getWidth() >= show.getPreferredSize().width);
      var details = assertInstanceOf(JToggleButton.class, named(inspector, "designMessageDetails"));
      var raw = assertInstanceOf(JTextComponent.class, named(inspector, "designMessageRaw"));
      assertFalse(raw.isVisible());
      click(view, details);
      assertEquals(details.getSize(), details.getVisibleRect().getSize(), "Details is clipped");
      assertTrue(raw.isVisible());
      assertTrue(raw.getText().contains("-59") && raw.getText().contains("-61"));
      // Show in view frames the stop and the pad, but only moves the active cut.
      preview.setMode(ViewMode.PLAN);
      int z = preview.sliceView().sectionZ();
      click(view, named(preview, "designMessageSecondary"));
      assertEquals(z, preview.sliceView().sectionZ(), "Top cannot move Side's section");
      int layer = preview.sliceView().layerY();
      assertTrue(layer >= -64 && layer <= -56, "The layer goes through Pad 1, not " + layer);
      preview.setMode(ViewMode.ELEVATION);
      click(view, named(preview, "designMessageSecondary"));
      z = preview.sliceView().sectionZ();
      assertTrue(z >= 6 && z <= 7, "The section goes through Pad 1, not " + z);
      assertEquals(layer, preview.sliceView().layerY(), "Side cannot move Top's layer");
    });
    ReviewScreenshotTest.shoot("solve-stop-workspace", theme, view, WINDOW);

    changeText(view, "level = -59", "level = -58");
    await(() ->
        edt(() ->
            "Needs solve".equals(text(view.elementInspector(), "earthworks-solve-state"))
                && text(view.elementInspector(), "designMessageText")
                    .startsWith("Last attempt: ")));
    SwingUtilities.invokeAndWait(() -> {
      var inspector = view.elementInspector();
      var previous = assertInstanceOf(JTextComponent.class, named(inspector, "designMessageText"));
      assertEquals(StudioTheme.color("text-secondary"), previous.getForeground());
      assertTrue(text(inspector, "designMessageRaw").contains("-59"));
      assertEquals(previous.getText(), text(view.view3dPane(), "designMessageText"));
    });
    await(() -> edt(() -> text(view.elementInspector(), "field-pads-0-level").endsWith("-58")));
    ReviewScreenshotTest.shoot("solve-stop-previous-attempt-workspace", theme, view, WINDOW);
    assertCancelledSolveKeepsTheAttempt(view);
    changeText(view, "level = -58", "level = -59");
    await(() ->
        edt(() ->
            text(view.elementInspector(), "field-pads-0-level").endsWith("-59")
                && view.unavailableReason("inspector.pickLevel") == null));
    capturePickRefusal(view, theme);
  }

  /// The stop named Pad 1's level, and the engine's own solve says what it can reach. Picking the
  /// level again says so in the prompt, refuses a click outside it where it is made, and takes one
  /// inside it.
  private static void capturePickRefusal(WorkspaceView view, Theme theme) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      view.view3dPane().setMode(ViewMode.ELEVATION);
      click(view, named(view.elementInspector(), "designMessageAction"));
    });
    String reach = "Reachable levels: -62 to -60";
    await(
        () ->
            edt(() ->
                prompt(view).getAccessibleContext().getAccessibleDescription().contains(reach)),
        () -> edt(() -> prompt(view).getAccessibleContext().getAccessibleDescription()));
    ReviewScreenshotTest.shoot("pick-level-reach-workspace", theme, view, WINDOW);
    SwingUtilities.invokeAndWait(() -> {
      var slice = view.view3dPane().sliceView();
      var pixel = slice.placementPixel(5, -58, slice.sectionZ());
      assertTrue(slice.drawingBounds().contains((int) pixel[0], (int) pixel[1]));
      clickAt(slice, (int) pixel[0], (int) pixel[1]);
    });
    await(
        () ->
            edt(() ->
                prompt(view)
                    .getAccessibleContext()
                    .getAccessibleDescription()
                    .contains("Level -58 can’t be reached. " + reach + ".")),
        () -> edt(() -> prompt(view).getAccessibleContext().getAccessibleDescription()));
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(
          text(view.elementInspector(), "field-pads-0-level").endsWith("-59"),
          "A refused click writes nothing.");
      assertTrue(prompt(view).isVisible(), "The pick stays open.");
    });
    ReviewScreenshotTest.shoot("pick-level-reach-refused-workspace", theme, view, WINDOW);
    SwingUtilities.invokeAndWait(() -> {
      var slice = view.view3dPane().sliceView();
      var pixel = slice.placementPixel(5, -60, slice.sectionZ());
      clickAt(slice, (int) pixel[0], (int) pixel[1]);
    });
    await(
        () -> edt(() -> text(view.elementInspector(), "field-pads-0-level").endsWith("-60")),
        () ->
            edt(() ->
                text(view.elementInspector(), "field-pads-0-level")
                    + " / prompt "
                    + (prompt(view) == null
                        ? "gone"
                        : prompt(view).isVisible()
                            + " "
                            + prompt(view).getAccessibleContext().getAccessibleDescription())
                    + " / status "
                    + view.statusBar().message()));
    assertStopCleared(view, "is above what Area 1's slopes can reach");
  }

  private static DrawingPrompt prompt(Container root) {
    return find(root, DrawingPrompt.class);
  }

  private static <T extends Component> T find(Container root, Class<T> type) {
    for (var child : root.getComponents()) {
      if (type.isInstance(child)) return type.cast(child);
      if (child instanceof Container container) {
        var found = find(container, type);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static void clickSolveWhenReady(WorkspaceView view) throws Exception {
    // Solve is a button in the Inspector, which shares the task slot with Site.
    SwingUtilities.invokeAndWait(() -> view.dockHost().showPane("inspector"));
    await(
        () ->
            edt(() -> {
              layout(view);
              layout(view);
              var button = named(view.elementInspector(), "earthworks-solve");
              if (!(button instanceof JButton solve) || !solve.isEnabled()) return false;
              return clickIfReady(view, solve);
            }),
        () ->
            "The live Earthworks Solve action did not become clickable: "
                + edt(() ->
                    view.unavailableReason("extension.earthworks.action.solve")
                        + " / "
                        + whyNotClickable(view, named(view.elementInspector(), "earthworks-solve"))
                        + " / state "
                        + text(view.elementInspector(), "earthworks-solve-state")
                        + " / status "
                        + view.statusBar().message()));
    SolvePreviewSteps.start(view);
  }

  /// Asking for a solve and then cancelling it runs nothing, so the last attempt still stands.
  private static void assertCancelledSolveKeepsTheAttempt(WorkspaceView view) throws Exception {
    // A design check can start between a look at Solve and the run, and Solve then only explains
    // why it cannot run. Run it in the event that finds it available.
    String solve = "extension.earthworks.action.solve";
    await(
        () ->
            edt(() -> {
              if (view.unavailableReason(solve) != null) return false;
              view.run(solve);
              return true;
            }),
        () -> edt(() -> view.unavailableReason(solve)));
    SolvePreviewSteps.close(view);
    SwingUtilities.invokeAndWait(() ->
        assertTrue(
            text(view.elementInspector(), "designMessageText").startsWith("Last attempt: "),
            "A cancelled solve keeps the previous attempt."));
  }

  private static void captureAddressedStop(WorkspaceView view, Theme theme) throws Exception {
    changeText(view, "[6, -64, 6]", "[4, -64, 6]");
    // The previous pick left the pad at -60; moving it to the edge makes that same level fail.
    var pad = new ShapeId("pads", 0, "level");
    var headline =
        "Pad 1's level -60 would move ground at the edge of Area 1, which must stay at Y -61."
            + " At 4, -60, 6.";
    await(() -> edt(() -> text(view.elementInspector(), "field-pads-0-level").endsWith("-60")));
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(view.elementInspector().revealAddress(new ShapeId("areas", 0, "box")));
      view.view3dPane().setMode(ViewMode.ELEVATION);
    });
    String solveAction = "extension.earthworks.action.solve";
    // A design check can start between a look at Solve and the run, and Solve then only explains
    // why it cannot run. Run it in the event that finds it available.
    await(
        () ->
            edt(() -> {
              if (view.unavailableReason(solveAction) != null) return false;
              view.run(solveAction);
              assertFalse(
                  text(view.elementInspector(), "designMessageText").startsWith("Last attempt: "),
                  "A new solve clears the previous attempt.");
              return true;
            }),
        () -> edt(() -> view.unavailableReason(solveAction)));
    SolvePreviewSteps.start(view);
    await(
        () ->
            edt(() ->
                readyMessages(view, "Pick pad level")
                    && "Solve stopped"
                        .equals(text(view.elementInspector(), "earthworks-solve-state"))),
        () -> "The real pad stop was not addressed: " + edt(() -> text(view, "designMessageText")));
    SwingUtilities.invokeAndWait(() -> {
      var inspector = view.elementInspector();
      assertEquals("Solve stopped", text(inspector, "earthworks-solve-state"));
      assertEquals(pad, inspector.currentAddress());
      assertEquals(headline, text(inspector, "designMessageText"));
      var notice =
          assertInstanceOf(JTextComponent.class, named(view.view3dPane(), "designMessageText"));
      assertEquals(headline, notice.getText());
      assertTrue(notice.getToolTipText().contains("Pad 1"));
      assertTrue(
          SwingUtilities.isDescendingFrom(
              named(inspector, "designMessageText"), named(inspector, "inspectorMessage")));
    });
    ReviewScreenshotTest.shoot("solve-stop-addressed", theme, view, WINDOW);
    SwingUtilities.invokeAndWait(
        () -> click(view, named(view.elementInspector(), "designMessageAction")));
    ReviewScreenshotTest.shoot("solve-stop-addressed-repair", theme, view, WINDOW);
    pickAddressedPadLevel(view, pad);
    assertStopCleared(view, headline);
    await(
        () ->
            edt(() ->
                "Needs solve".equals(text(view.elementInspector(), "earthworks-solve-state"))
                    && named(view, "workspaceSolve") instanceof JButton solve
                    && solve.getParent().isVisible()
                    && solve.getToolTipText().startsWith("Needs solve")
                    && text(view.elementInspector(), "field-pads-0-level").endsWith("-61")),
        () ->
            edt(() ->
                text(view.elementInspector(), "earthworks-solve-state")
                    + " / "
                    + text(view.elementInspector(), "field-pads-0-level")
                    + " / "
                    + text(view.elementInspector(), "designMessageText")
                    + " / toolbar: "
                    + ((JButton) named(view, "workspaceSolve")).getToolTipText()
                    + " / pick: "
                    + LiveSelectionTest.drawingPrompt(view.view3dPane())
                        .getAccessibleContext()
                        .getAccessibleDescription()));
    SwingUtilities.invokeAndWait(() -> {
      var inspector = view.elementInspector();
      assertEquals(pad, inspector.currentAddress());
    });
    ReviewScreenshotTest.shoot("solve-stop-repaired", theme, view, WINDOW);
  }

  private static void pickAddressedPadLevel(WorkspaceView view, ShapeId pad) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var inspector = view.elementInspector();
      assertEquals(pad, inspector.currentAddress());
      var reason = assertInstanceOf(JTextComponent.class, named(inspector, "designMessageText"));
      var message = named(inspector, "inspectorMessage");
      var selectedRegion = named(inspector, "inspectorSelectedRegion");
      assertTrue(selectedRegion.isVisible());
      assertTrue(message.isVisible());
      assertTrue(SwingUtilities.isDescendingFrom(message, selectedRegion));
      try {
        var end = reason.modelToView2D(reason.getDocument().getLength() - 1);
        assertTrue(
            reason.getVisibleRect().contains(end),
            () -> "The target Y must not clip: " + end + " in " + reason.getVisibleRect());
      } catch (BadLocationException failure) {
        throw new AssertionError(failure);
      }
      var slice = view.view3dPane().sliceView();
      var pixel = slice.placementPixel(5, -61, slice.sectionZ());
      int x = (int) pixel[0];
      int y = (int) pixel[1];
      assertTrue(slice.drawingBounds().contains(x, y));
      var prompt = LiveSelectionTest.drawingPrompt(view.view3dPane());
      assertTrue(
          prompt != null && prompt.isVisible(),
          () ->
              "The stop did not start Pick pad level: "
                  + view.unavailableReason("inspector.pickLevel")
                  + " / "
                  + view.unavailableReason("tools.cancel"));
      slice.dispatchEvent(
          new MouseEvent(slice, MouseEvent.MOUSE_MOVED, 1, 0, x, y, 0, false, MouseEvent.NOBUTTON));
      var readout = prompt.getAccessibleContext().getAccessibleDescription();
      assertTrue(
          readout.contains(". Y -61."),
          () -> "Expected Side Y -61 at (" + x + ", " + y + "), read " + readout);
      clickAt(slice, x, y);
      // The write returns asynchronously; wait for the actual persisted level below.
    });
    await(() ->
        edt(() ->
            ExtensionUiFixture.currentEditor(view.editorPanel()).getText().contains("level = -61")
                && !LiveSelectionTest.drawingPrompt(view.view3dPane()).isVisible()));
  }

  /// The centered, raised pad needs a write at Y -63 on this snapshot, which still holds the
  /// original ground. Raising Area 1's floor makes that write stop at the area's box.
  private static void captureAreaFloorStop(WorkspaceView view, Theme theme) throws Exception {
    var box = new ShapeId("areas", 0, "box");
    var headline =
        "The terrain change at Y -63 is below Area 1, which starts at Y -61. At 5, -63, 5.";
    changeText(view, "[4, -64, 6]", "[6, -64, 6]");
    changeText(view, "level = -61", "level = -60");
    changeText(view, "[4, -64, 4]", "[4, -61, 4]");
    String solveAction = "extension.earthworks.action.solve";
    await(
        () ->
            edt(() -> {
              if (view.unavailableReason(solveAction) != null) return false;
              view.run(solveAction);
              return true;
            }),
        () -> edt(() -> view.unavailableReason(solveAction)));
    SolvePreviewSteps.start(view);
    await(
        () ->
            edt(() ->
                readyMessages(view, "Go to setting")
                    && "Solve stopped"
                        .equals(text(view.elementInspector(), "earthworks-solve-state"))),
        () ->
            "The real Area floor stop was not addressed: "
                + edt(() -> {
                  var inspector = view.elementInspector();
                  var action = named(inspector, "designMessageAction");
                  var preview = named(view.view3dPane(), "designMessageAction");
                  return "state="
                      + text(inspector, "earthworks-solve-state")
                      + ", address="
                      + inspector.currentAddress()
                      + ", message="
                      + text(inspector, "designMessageText")
                      + ", Inspector action="
                      + (action instanceof JButton button
                          ? button.getText() + " (" + button.isVisible() + ")"
                          : action)
                      + ", Preview action="
                      + (preview instanceof JButton button
                          ? button.getText() + " (" + button.isVisible() + ")"
                          : preview);
                }));
    SwingUtilities.invokeAndWait(() -> {
      var inspector = view.elementInspector();
      assertEquals("Solve stopped", text(inspector, "earthworks-solve-state"));
      assertEquals(box, inspector.currentAddress());
      assertEquals(headline, text(inspector, "designMessageText"));
      assertTrue(text(inspector, "designMessageRaw").endsWith("(cells 5, -63, 5 to 5, -63, 5)"));
      var notice =
          assertInstanceOf(JTextComponent.class, named(view.view3dPane(), "designMessageText"));
      assertEquals(headline, notice.getText());
      assertTrue(notice.getToolTipText().contains("Area 1"));
    });
    ReviewScreenshotTest.shoot("solve-stop-area-floor", theme, view, WINDOW);
    SwingUtilities.invokeAndWait(
        () -> click(view, named(view.elementInspector(), "designMessageAction")));
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(box, view.elementInspector().currentAddress());
      assertNotNull(named(view.elementInspector(), "shape-areas-0-box"));
    });
    changeText(view, "[4, -61, 4]", "[4, -64, 4]");
    changeText(view, "[6, -64, 6]", "[4, -64, 6]");
    changeText(view, "level = -60", "level = -61");
    await(() ->
        edt(() -> {
          var design = ExtensionUiFixture.currentEditor(view.editorPanel()).getText();
          return design.contains("[4, -64, 4]")
              && design.contains("[4, -64, 6]")
              && text(view.elementInspector(), "field-pads-0-level").endsWith("-61");
        }));
  }

  private static void assertStopCleared(WorkspaceView view, String oldMessage) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      for (var root : List.of(view.elementInspector(), view.view3dPane())) {
        assertFalse(text(root, "designMessageText").contains(oldMessage));
        assertFalse(
            named(root, "designMessageAction") instanceof JButton button
                && button.isVisible()
                && button.getText().equals("Pick pad level"));
      }
    });
  }

  private static void aBrokenSolveObserverFallsBackToStudio(WorkspaceView view) throws Exception {
    var inspector = view.elementInspector();
    var released = new AtomicReference<Jobs.OwnedJob>();
    var last = new AtomicReference<Jobs.Update>();
    SwingUtilities.invokeAndWait(() -> {
      var context = view.extensionSession().loadedModules().getFirst().context();
      var staleLabel = new JLabel("Solving");
      staleLabel.setName("brokenSolveState");
      context.inspector(
          new Contributions.InspectorSection(
              "broken-status", "Solve status", () -> staleLabel, true));
      context.publishSolveStatus(
          Optional.of(
              new Contributions.SolveStatus(
                  "grade",
                  Contributions.SolveStanding.SOLVING,
                  Optional.of("solve"),
                  Optional.empty(),
                  Optional.empty())));
      context.refreshActionAvailability();
      assertEquals("Solving", text(inspector, "brokenSolveState"));
      var handle = context.jobs().start(Jobs.Request.forElement("earthwork", "grade", true));
      released.set(handle);
      handle.follow(update -> {
        last.set(update);
        if ("stopped".equals(update.state()))
          throw new NoSuchMethodError("solve state provider is incompatible");
      });
    });
    SolvePreviewSteps.start(view);
    try {
      var hint = "Solve stopped. The extension’s solve controls are unavailable.";
      await(
          () ->
              edt(() ->
                  "Solve stopped".equals(text(inspector, "inspectorFallbackSolveState"))
                      && named(view, "workspaceSolve") instanceof JButton solve
                      && hint.equals(solve.getToolTipText())),
          () -> last.get() + " / " + edt(() -> view.statusBar().message()));
      SwingUtilities.invokeAndWait(() -> {
        assertNull(named(inspector, "brokenSolveState"));
        assertFalse(view.extensions().busy());
        assertEquals("earthworks couldn’t show the solve update.", text(view, "extensionProblem"));
        var details =
            assertInstanceOf(JTextComponent.class, named(view, "extensionProblemDetailsOutput"));
        assertTrue(details.getText().contains("solve state provider is incompatible"));
        var solve = assertInstanceOf(JButton.class, named(view, "workspaceSolve"));
        assertEquals(hint, solve.getToolTipText());
        assertEquals("Solve bay.grade. " + hint, solve.getAccessibleContext().getAccessibleName());
        assertTrue(solve.isVisible());
        assertFalse(solve.isEnabled());
        assertNull(solve.getClientProperty("studio.actionId"));
      });
    } finally {
      SwingUtilities.invokeAndWait(() -> released.get().close());
    }
  }

  private static boolean readyMessages(WorkspaceView view, String label) {
    for (var root : List.of(view.elementInspector(), view.view3dPane())) {
      if (!(named(root, "designMessageAction") instanceof JButton button)
          || !button.isVisible()
          || !label.equals(button.getText())) return false;
    }
    return true;
  }

  private static String solveStateTip(WorkspaceView view) {
    return named(view.elementInspector(), "earthworks-solve-state") instanceof JTextComponent state
            && state.getToolTipText() != null
        ? state.getToolTipText()
        : "";
  }

  private static void changeText(WorkspaceView view, String from, String to) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var source = ExtensionUiFixture.currentEditor(view.editorPanel());
      int at = source.getText().indexOf(from);
      assertTrue(at >= 0, from);
      source.replaceRange(to, at, at + from.length());
      view.reveal("bay.grade");
    });
  }

  private static void click(Container root, Component button) {
    assertNotNull(button);
    layout(root);
    layout(root);
    assertTrue(clickIfReady(root, button), () -> button.getName() + " is not clickable");
  }

  private static boolean clickIfReady(Container root, Component button) {
    if (!button.isVisible() || button.getWidth() <= 0 || button.getHeight() <= 0) return false;
    var point =
        SwingUtilities.convertPoint(button, button.getWidth() / 2, button.getHeight() / 2, root);
    var hit = SwingUtilities.getDeepestComponentAt(root, point.x, point.y);
    if (hit == null || (hit != button && !SwingUtilities.isDescendingFrom(hit, button)))
      return false;
    var local = SwingUtilities.convertPoint(root, point, hit);
    clickAt(hit, local.x, local.y);
    return true;
  }

  /// What a failed wait for a click saw, since a disabled, a covered and a scrolled away button
  /// have different causes.
  private static String whyNotClickable(Container root, Component button) {
    if (button == null) return "no button";
    var point =
        SwingUtilities.convertPoint(button, button.getWidth() / 2, button.getHeight() / 2, root);
    var hit = SwingUtilities.getDeepestComponentAt(root, point.x, point.y);
    return "showing %s, enabled %s, size %s, visible part %s, center %s, covered by %s, tooltip %s"
            .formatted(
                button.isVisible(),
                button.isEnabled(),
                button.getSize(),
                ((JComponent) button).getVisibleRect(),
                point,
                hit == button
                    ? "nothing"
                    : hit == null ? "no part" : hit.getClass() + hit.getName(),
                ((JComponent) button).getToolTipText())
        + around(button);
  }

  /// The parts that hold a component, from the inside out.
  private static String around(Component part) {
    var said = new StringBuilder();
    for (Component at = part; at != null; at = at.getParent()) {
      said.append("\n  ")
          .append(at.getClass().getSimpleName())
          .append(" ")
          .append(at.getName())
          .append(" ")
          .append(at.getBounds())
          .append(" wants ")
          .append(at.getPreferredSize())
          .append(" least ")
          .append(at.getMinimumSize())
          .append(at.isValid() ? " valid" : " invalid")
          .append(at.isVisible() ? "" : " hidden");
      if (at instanceof Container container && container.getLayout() != null) {
        said.append(" ").append(container.getLayout().getClass().getSimpleName());
      }
    }
    return said.toString().replace("java.awt.", "");
  }

  private static void clickAt(Component hit, int x, int y) {
    for (int id :
        List.of(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED, MouseEvent.MOUSE_CLICKED)) {
      hit.dispatchEvent(new MouseEvent(hit, id, 1, 0, x, y, 1, false, MouseEvent.BUTTON1));
    }
  }

  /// Lays the view out as a window would after every component asked for it. Without a window
  /// nothing becomes valid, so a component that appears deep inside a panel tells no panel above
  /// it, and a box layout there keeps the size it took while the component was hidden.
  private static void layout(Container root) {
    invalidate(root);
    place(root);
  }

  private static void invalidate(Container root) {
    root.invalidate();
    for (var child : root.getComponents())
      if (child instanceof Container nested) invalidate(nested);
  }

  private static void place(Container root) {
    root.doLayout();
    for (var child : root.getComponents()) if (child instanceof Container nested) place(nested);
  }

  private WorkspaceView open(DemoSite site, Theme theme, String allowed, Path engine)
      throws Exception {
    var state = temporary.resolve(site.root().getFileName() + "-state");
    var preferences = EarthworksSite.preferences(state, site.root(), allowed, engine);
    return edt(() -> {
      StudioTheme.install(theme);
      return WorkspaceView.of(site).changeTheme(t -> {}).preferences(preferences).build();
    });
  }

  private static String digest(Path file) throws Exception {
    return HexFormat.of()
        .formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
  }

  private static String text(Component view, String name) {
    return switch (named(view, name)) {
      case JTextComponent text -> text.getText();
      case JLabel label -> label.getText();
      case null, default -> "";
    };
  }

  private interface Condition {
    boolean ready() throws Exception;
  }

  private static void await(Condition condition) throws Exception {
    await(condition, () -> "The workspace did not show the expected state.");
  }

  private interface Message {
    String text() throws Exception;
  }

  private static void await(Condition condition, Message message) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
    while (!condition.ready()) {
      if (System.nanoTime() >= deadline) fail(message.text());
      Thread.sleep(20);
    }
  }
}
