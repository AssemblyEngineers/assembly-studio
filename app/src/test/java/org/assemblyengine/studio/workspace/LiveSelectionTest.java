package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.DefaultKeyboardFocusManager;
import java.awt.Dimension;
import java.awt.KeyboardFocusManager;
import java.awt.event.FocusEvent;
import java.awt.event.MouseEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.concurrent.TimeUnit;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.api.Contributions.LevelRange;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.ViewMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;

/// The current address and the pad a builder draws, driven through the real workspace and the
/// integration engine, with the pointer events the app receives. A component test alone did not
/// catch the address dropping in the installed app.
class LiveSelectionTest {
  private static final Dimension WINDOW = new Dimension(1440, 900);
  private static final Path ROOT = Path.of(System.getProperty("studio.root", "."));
  private static final String OUTSIDE_PAD_LEVEL =
      "Level -58 can't be reached. Reachable levels: -62 to -60.";
  private static final Jobs.Subject PAD_LEVEL =
      new Jobs.Subject("grade", "pads", OptionalInt.of(0), Optional.of("level"));
  private static final LevelRange PAD_LEVEL_RANGE = new LevelRange(-62, -60);

  @TempDir Path temporary;

  /// Keyboard focus with no window: it tells the form who owns the focus and delivers the focus
  /// events a window would, so the form's own focus handling runs as it does in the app.
  private static final class Focus extends DefaultKeyboardFocusManager {
    private Component owner;

    @Override
    public Component getFocusOwner() {
      return owner;
    }

    @Override
    public Component getPermanentFocusOwner() {
      return owner;
    }

    void grant(Component next) {
      var old = owner;
      owner = next;
      if (old != null)
        for (var listener : old.getFocusListeners())
          listener.focusLost(new FocusEvent(old, FocusEvent.FOCUS_LOST, false, next));
      for (var listener : next.getFocusListeners())
        listener.focusGained(new FocusEvent(next, FocusEvent.FOCUS_GAINED, false, old));
    }
  }

  private record Earthwork(
      Path root, WorkspaceView view, LanguageServerSession engine, Focus window) {
    void close() throws Exception {
      try {
        SwingUtilities.invokeAndWait(view::dispose);
      } finally {
        KeyboardFocusManager.setCurrentKeyboardFocusManager(null);
      }
    }
  }

  private Earthwork open(Theme theme) throws Exception {
    return open(Theme.DARK, java.util.function.UnaryOperator.identity());
  }

  private Earthwork open(Theme theme, java.util.function.UnaryOperator<String> fixtureEdit)
      throws Exception {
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
        "Build the Earthworks fixture using its pinned engine to drive the full workspace");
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
    var design = site.resolve("grade.ae");
    Files.writeString(design, fixtureEdit.apply(Files.readString(design)));
    var pins = Json.object(Json.object(Json.read(site.resolve("ae.lock"))).get("components"));
    var model = DemoSite.openLocal(site);
    var state = Files.createDirectories(temporary.resolve("state"));
    var consent = Files.createDirectories(state.resolve("extension-consent"));
    Files.writeString(
        consent.resolve(((String) pins.get("earthworks")).substring(7) + ".decision"), "allowed\n");
    var preferences = new StudioPreferences(state.resolve("preferences.properties"));
    preferences.setSiteTrust(model.root(), true);
    preferences.setEnginePath(ae);
    var view =
        edt(() -> {
          StudioTheme.install(theme);
          return new WorkspaceView(model, path -> {}, t -> {}, null, preferences);
        });
    var engine = (LanguageServerSession) model.lsp();
    var window = new Focus();
    SwingUtilities.invokeAndWait(() -> {
      KeyboardFocusManager.setCurrentKeyboardFocusManager(window);
      view.elementInspector().focusRequest(window::grant);
    });
    edt(view::extensionSession).ready().get(15, TimeUnit.SECONDS);
    WorkspaceTestSupport.awaitLoaded(view);
    SwingUtilities.invokeAndWait(() -> view.editorPanel().open(Path.of("grade.ae"), 1, 1));
    await(() ->
        engine.state() == LanguageServer.State.READY
            || engine.state() == LanguageServer.State.PAUSED);
    try (var snapshots = Files.list(site.resolve(".ae/snapshots"));
        var registries = Files.list(site.resolve(".ae/registry"))) {
      engine
          .setContext(
              LanguageContext.Change.select(selector(snapshots.toList())),
              LanguageContext.Change.select(selector(registries.toList())))
          .get(60, TimeUnit.SECONDS);
    }
    await(() -> engine.elements().stream().anyMatch(e -> e.name().equals("grade")));
    SwingUtilities.invokeAndWait(() -> {
      view.reveal("grade");
      view.view3dPane().setMode(ViewMode.PLAN);
    });
    await(() -> edt(() -> view.elementInspector().currentAddress() != null));
    SwingUtilities.invokeAndWait(() -> {
      // At this width the task slot shows one pane, Site first; these checks work in Inspector.
      view.dockHost().showPane("inspector");
      view.setSize(WINDOW);
      for (int pass = 0; pass < 6; pass++) layout(view);
    });
    return new Earthwork(site, view, engine, window);
  }

  private static String selector(List<Path> entries) {
    return entries.stream()
        .map(path -> path.getFileName().toString())
        .filter(name -> name.endsWith(".json"))
        .findFirst()
        .orElseThrow()
        .substring(0, 12);
  }

  @Test
  void startingAndCancellingADrawToolKeepsTheCurrentAddress() throws Exception {
    var live = open(Theme.DARK);
    var view = live.view();
    try {
      var area = new ShapeId("areas", 0, "box");
      assertEquals(area, edt(() -> view.elementInspector().currentAddress()));
      // The builder presses the link: the button takes keyboard focus as it does in a window.
      SwingUtilities.invokeAndWait(() -> {
        var add = named(view.elementInspector(), "add-pads");
        live.window().grant((javax.swing.JComponent) add);
        click(view, add);
      });
      settle(view, area, "Add pad");
      ReviewScreenshotTest.shootEveryTheme("select-add-pad-started", view, WINDOW);
      SwingUtilities.invokeAndWait(() -> view.run("tools.cancel"));
      settle(view, area, "Cancel drawing");
      ReviewScreenshotTest.shootEveryTheme("select-add-pad-cancelled", view, WINDOW);
    } finally {
      live.close();
    }
  }

  @Test
  void anInlineBoxEditKeepsTheCurrentAddress() throws Exception {
    // The area edit restores its surveyed edge. With no fitted terrain there is no stale
    // shaped surface to invalidate when we change the pad's footprint.
    var live =
        open(
            Theme.DARK,
            text ->
                text.replace("[10, -56, 10]", "[11, -56, 10]").replace("  fits = [berm]\n", ""));
    var view = live.view();
    try {
      var area = new ShapeId("areas", 0, "box");
      var pickLevel = org.assemblyengine.studio.actions.Actions.get("inspector.pickLevel");
      assertEquals("Pick pad level", edt(() -> view.actionName(pickLevel)));
      assertEquals("Select a pad first.", edt(() -> view.unavailableReason(pickLevel.id())));
      // Typing in a row's field gives that field focus, and the engine's reply to the edit
      // rebuilds the form, which hands the focus back to the field it had.
      SwingUtilities.invokeAndWait(() -> {
        var max = (javax.swing.JTextField) named(view.elementInspector(), "Area 1 Max X");
        live.window().grant(max);
        max.setText("10");
        max.postActionEvent();
      });
      await(
          () ->
              edt(() ->
                  text(named(view.elementInspector(), "shape-areas-0-box")).contains("7×9×7")),
          () -> "The area row summary did not arrive.");
      settle(view, area, "Area 1 Max X");
      ReviewScreenshotTest.shootEveryTheme("select-inline-box-edited", view, WINDOW);
      // The same edit in a pad's row keeps that pad current.
      var pad = new ShapeId("pads", 0, "box");
      SwingUtilities.invokeAndWait(() -> {
        var max = (javax.swing.JTextField) named(view.elementInspector(), "Pad 1 Max Z");
        live.window().grant(max);
        max.setText("8");
        max.postActionEvent();
      });
      await(
          () -> edt(() -> text(named(view.elementInspector(), "shape-pads-0-box")).contains("2×3")),
          () -> "The pad row summary did not arrive.");
      settle(view, pad, "Pad 1 Max Z");
      // The pad's level, the number the journey set: its field holds focus through the rebuild.
      var level = new ShapeId("pads", 0, "level");
      var beforeRefusal = edt(() -> ExtensionUiFixture.currentEditor(view.editorPanel()).getText());
      SwingUtilities.invokeAndWait(() -> {
        var field = (javax.swing.JTextField) named(view.elementInspector(), "field-pads-0-level");
        live.window().grant(field);
        field.setText("-58");
        field.postActionEvent();
        assertEquals(
            OUTSIDE_PAD_LEVEL,
            ((JTextComponent) named(view.elementInspector(), "refusal-pads-0-level")).getText());
        assertEquals("-58", field.getText());
        assertEquals(beforeRefusal, ExtensionUiFixture.currentEditor(view.editorPanel()).getText());
      });
      ReviewScreenshotTest.shootEveryTheme("r8-exact-level-refused", view, WINDOW);
      SwingUtilities.invokeAndWait(() -> {
        var refusal = (JTextComponent) named(view.elementInspector(), "refusal-pads-0-level");
        assertTrue(
            refusal.getHeight() > refusal.getFontMetrics(refusal.getFont()).getHeight(),
            "The reachable range must wrap instead of clipping in the dock");
      });
      SwingUtilities.invokeAndWait(() -> {
        var field = (javax.swing.JTextField) named(view.elementInspector(), "field-pads-0-level");
        live.window().grant(field);
        field.setText("-61");
        field.postActionEvent();
      });
      // The level shows in its field, which already holds the typed number, so the design file is
      // what says the engine's reply arrived.
      await(
          () ->
              edt(() ->
                  ExtensionUiFixture.currentEditor(view.editorPanel())
                      .getText()
                      .contains("level = -61")),
          () -> "The level edit did not arrive.");
      settle(view, level, "Pad level");
      ReviewScreenshotTest.shootEveryTheme("select-pad-level-edited", view, WINDOW);
    } finally {
      live.close();
    }
  }

  @Test
  void compactSourceMarksOffscreenEditsWithoutFollowingThem() throws Exception {
    var live =
        open(
            Theme.DARK,
            text ->
                text.replace(" level = -60", " ".repeat(45) + "level = -60")
                    + "# site notes\n".repeat(100));
    var view = live.view();
    try {
      var source = edt(() -> view.editorPanel().selectedEditor().area());
      var viewport = edt(() -> view.editorPanel().selectedEditor().component().getViewport());
      SwingUtilities.invokeAndWait(() -> source.setCaretPosition(8));
      var position =
          edt(() -> {
            viewport.setViewPosition(new java.awt.Point(0, 700));
            assertTrue(viewport.getViewPosition().y > 250);
            var field =
                (javax.swing.JTextField) named(view.elementInspector(), "field-pads-0-level");
            live.window().grant(field);
            field.setText("-61");
            field.postActionEvent();
            return viewport.getViewPosition();
          });
      await(() -> edt(() -> writtenPadLevel(view) == -61));
      var marker =
          (JButton)
              edt(() ->
                  named(
                      SwingUtilities.getAncestorOfClass(SourceChangeMarks.class, source),
                      "sourceChangeMarker"));
      SwingUtilities.invokeAndWait(() -> {
        layout(view);
        assertEquals(position, viewport.getViewPosition());
        assertEquals(8, source.getCaretPosition());
        assertEquals("Changed ↑", marker.getText());
        assertTrue(marker.isVisible());
      });
      ReviewScreenshotTest.shootEveryTheme("r9-source-change-above", view, WINDOW);
      SwingUtilities.invokeAndWait(() -> {
        viewport.setViewPosition(new java.awt.Point());
        assertTrue(marker.isVisible());
        assertEquals("Changed →", marker.getText());
      });
      ReviewScreenshotTest.shootEveryTheme("r9-source-change-right", view, WINDOW);
      SwingUtilities.invokeAndWait(() -> click(view, marker));
      edt(() -> {
        int value = source.getText().indexOf("level = -61") + "level = -".length();
        assertTrue(viewport.getViewRect().contains(source.modelToView2D(value).getBounds()));
        assertTrue(viewport.getViewRect().contains(source.modelToView2D(value + 2).getBounds()));
        assertEquals(value, source.getCaretPosition(), "Show source change goes to it");
        assertFalse(marker.isVisible());
        assertTrue(
            java.util.Arrays.stream(source.getHighlighter().getHighlights())
                .anyMatch(
                    mark -> mark.getStartOffset() == value && mark.getEndOffset() == value + 2));
        assertTrue(source.getText().contains(" ".repeat(45) + "level = -61 }\n"));
        assertFalse(source.getLineWrap());
        var wrap = org.assemblyengine.studio.actions.Actions.get("view.soft-wrap-source");
        assertNotNull(wrap.keyStroke());
        return null;
      });
      ReviewScreenshotTest.shootEveryTheme("r9-source-change-revealed", view, WINDOW);
      SwingUtilities.invokeAndWait(() -> view.run("view.soft-wrap-source"));
      assertTrue(edt(source::getLineWrap));
      assertTrue(edt(() -> view.isActionSelected("view.soft-wrap-source")));
      StudioPreferences.flushPendingWrites().get(5, TimeUnit.SECONDS);
      assertTrue(
          new StudioPreferences(temporary.resolve("state/preferences.properties"))
              .sourceSoftWrap(live.root().toRealPath()));
      ReviewScreenshotTest.shootEveryTheme("r9-source-soft-wrap", view, WINDOW);
    } finally {
      live.close();
    }
  }

  @Test
  void inlineNumbersWarnWhenTheSurveyCannotCheckAWrite() throws Exception {
    // The second area and pad were added since the retained solve. The real saved survey
    // covers the first area only, so the module can check Pad 1 but cannot check Pad 2 yet.
    var live =
        open(
            Theme.DARK,
            text ->
                text.replace(
                        "} }\n  ]\n  pads",
                        "} },\n    { box = { min = [12, -64, 4] max = [15, -52, 8] } }\n  ]\n  pads")
                    .replace(
                        "level = -60 }\n  ]",
                        "level = -60 },\n"
                            + "    { box = { min = [13, -64, 5] max = [14, -56, 6] } level = -61 }\n"
                            + "  ]"));
    var view = live.view();
    try {
      await(
          () ->
              edt(() ->
                  earthworksContext(view).levelRange(PAD_LEVEL, Optional.empty()).isPresent()),
          () -> "Earthworks did not load the previous solve's ground survey");
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(
            Optional.of(
                new org.assemblyengine.studio.api.Contributions.UncheckedLevel(
                    "Pad 2 needs a ground survey in Area 2. Solve to check its level.")),
            earthworksContext(view)
                .levelRange(
                    new Jobs.Subject("grade", "pads", OptionalInt.of(1), Optional.of("level")),
                    Optional.empty()));
        var field = (javax.swing.JTextField) named(view.elementInspector(), "field-pads-1-level");
        live.window().grant(field);
        field.setText("-54");
        field.postActionEvent();
      });
      await(
          () ->
              edt(() ->
                  ExtensionUiFixture.currentEditor(view.editorPanel())
                          .getText()
                          .contains("level = -54")
                      && view.statusBar()
                          .message()
                          .contains("Reachable levels couldn't be checked")),
          () -> edt(() -> view.statusBar().message()));
      ReviewScreenshotTest.shootEveryTheme("r9-exact-level-unchecked", view, WINDOW);
    } finally {
      live.close();
    }
  }

  @Test
  void cutSlopeSourceTracksInheritedAndOverriddenValues() throws Exception {
    var live = open(Theme.DARK);
    var view = live.view();
    try {
      var inspector = view.elementInspector();
      var tabs = (javax.swing.JTabbedPane) edt(() -> named(inspector, "inspectorTabs"));
      var element = edt(() -> tabs.getComponentAt(0));
      var settings = edt(() -> tabs.getComponentAt(1));
      await(
          () ->
              edt(() ->
                  named(element, "field-cut_slope") instanceof javax.swing.JTextField field
                      && !field.getText().isBlank()
                      && named(element, "source-cut_slope--1-null")
                          instanceof org.assemblyengine.studio.ui.kit.ValueSource source
                      && source.source()
                          == org.assemblyengine.studio.ui.kit.ValueSource.Source.SITE),
          () -> "The Inspector did not show the inherited cut slope");
      SwingUtilities.invokeAndWait(() -> tabs.setSelectedIndex(1));
      await(
          () ->
              edt(() -> tabs.getSelectedIndex() == 1 && named(settings, "field-cut_slope") != null),
          () -> "The site settings tab did not open");
      SwingUtilities.invokeAndWait(() -> {
        var site = (javax.swing.JTextField) named(settings, "field-cut_slope");
        site.setText("1/2");
        site.postActionEvent();
        inspector.showElementTab();
      });
      await(
          () ->
              edt(() ->
                  named(element, "field-cut_slope") instanceof javax.swing.JTextField field
                      && "1/2".equals(field.getText())
                      && named(element, "source-cut_slope--1-null")
                          instanceof org.assemblyengine.studio.ui.kit.ValueSource source
                      && source.source()
                          == org.assemblyengine.studio.ui.kit.ValueSource.Source.SITE),
          () -> "The inherited value did not follow the site edit");
      ReviewScreenshotTest.shootEveryTheme("r9-site-value-inherited", view, WINDOW);
      SwingUtilities.invokeAndWait(() -> {
        var field = (javax.swing.JTextField) named(element, "field-cut_slope");
        field.setText("2/3");
        field.postActionEvent();
      });
      await(
          () ->
              edt(() ->
                  named(element, "source-cut_slope--1-null")
                          instanceof org.assemblyengine.studio.ui.kit.ValueSource source
                      && source.source() == org.assemblyengine.studio.ui.kit.ValueSource.Source.HERE
                      && inspector.currentMembers() != null
                      && inspector.currentMembers().members().members().stream()
                          .anyMatch(member ->
                              member.name().equals("cut_slope") && member.written().isPresent())),
          () -> text(element));
      ReviewScreenshotTest.shootEveryTheme("r9-site-value-overridden", view, WINDOW);
      SwingUtilities.invokeAndWait(() -> {
        var valueSource =
            (org.assemblyengine.studio.ui.kit.ValueSource)
                named(element, "source-cut_slope--1-null");
        var reset =
            java.util.Arrays.stream(valueSource.getComponents())
                .filter(JButton.class::isInstance)
                .map(JButton.class::cast)
                .findFirst()
                .orElseThrow();
        var resetName = reset.getAccessibleContext().getAccessibleName();
        assertTrue(resetName.startsWith("Reset to site value "), resetName);
        assertEquals("inspector.resetToSite", reset.getActionCommand());
        reset.doClick(0);
      });
      await(
          () ->
              edt(() ->
                  named(element, "source-cut_slope--1-null")
                          instanceof org.assemblyengine.studio.ui.kit.ValueSource source
                      && source.source() == org.assemblyengine.studio.ui.kit.ValueSource.Source.SITE
                      && named(element, "field-cut_slope") instanceof javax.swing.JTextField field
                      && "1/2".equals(field.getText())),
          () -> text(element));
    } finally {
      live.close();
    }
  }

  @Test
  void clickingALandformGripKeepsTheLandformCurrent() throws Exception {
    var live = open(Theme.DARK);
    var view = live.view();
    try {
      SwingUtilities.invokeAndWait(() -> {
        view.view3dPane().sliceView().setLayerY(-60);
        view.reveal("berm");
      });
      await(() ->
          edt(() ->
              view.elementInspector().currentMembers() != null
                  && view.elementInspector()
                      .currentMembers()
                      .members()
                      .element()
                      .name()
                      .equals("berm")
                  && view.elementInspector().currentAddress() != null));
      SwingUtilities.invokeAndWait(() -> {
        // At this width the task slot shows one pane, Site first; these checks work in
        // Inspector.
        view.dockHost().showPane("inspector");
        view.setSize(WINDOW);
        for (int pass = 0; pass < 6; pass++) layout(view);
        var slice = view.view3dPane().sliceView();
        assertEquals(-60, slice.layerY(), "Selecting the landform keeps the builder's cut");
        // The landform's points are at Y 0, not on the earthwork's current layer.
        slice.setLayerY(0);
        for (int pass = 0; pass < 4; pass++) layout(view);
        // The third point of the landform, which lies inside the area's outline.
        var pixel = slice.placementPixel(7, 0, 8);
        assertTrue(slice.drawingBounds().contains((int) pixel[0], (int) pixel[1]));
        clickAt(slice, (int) pixel[0], (int) pixel[1]);
      });
      var vertex = new ShapeId("points", 2, null);
      settle(view, vertex, "grip");
      assertEquals(
          "berm", edt(() -> view.elementInspector().currentMembers().members().element().name()));
      ReviewScreenshotTest.shootEveryTheme("select-landform-grip", view, WINDOW);
      await(
          () -> edt(() -> named(view.view3dPane(), "previewGoToSolvingElement") != null),
          () -> "The landform did not name its solving element");
      SwingUtilities.invokeAndWait(() -> {
        var sentence = (JTextComponent) named(view.view3dPane(), "previewSolvingElements");
        assertEquals("Solved with grade.", sentence.getText());
        assertNotEquals(
            "Solve to make cells.", view.view3dPane().designState().preview().orElse(""));
      });
      ReviewScreenshotTest.shootEveryTheme("r8-landform-solving-element", view, WINDOW);
      SwingUtilities.invokeAndWait(
          () -> ((JButton) named(view.view3dPane(), "previewGoToSolvingElement")).doClick(0));
      await(() ->
          edt(() ->
              view.elementInspector().currentMembers() != null
                  && "grade"
                      .equals(
                          view.elementInspector().currentMembers().members().element().name())));
    } finally {
      live.close();
    }
  }

  @Test
  void aSolveStopMakesItsRowCurrentWhileFocusStaysOnAnotherRow() throws Exception {
    var live = open(Theme.DARK);
    var view = live.view();
    try {
      var area = new ShapeId("areas", 0, "box");
      var pad = new ShapeId("pads", 0, "level");
      // A pad on the edge of the area at a level above the ground the area can reach.
      SwingUtilities.invokeAndWait(() -> {
        var x = (javax.swing.JTextField) named(view.elementInspector(), "Pad 1 Min X");
        live.window().grant(x);
        x.setText("4");
        x.postActionEvent();
      });
      await(
          () ->
              edt(() ->
                  "4"
                      .equals(
                          ((javax.swing.JTextField) named(view.elementInspector(), "Pad 1 Min X"))
                              .getText())),
          () -> "The pad edit did not arrive.");
      // The builder goes back to Area 1: they click its row, and it keeps keyboard focus.
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(view.elementInspector().revealAddress(area));
        live.window()
            .grant((javax.swing.JComponent) named(view.elementInspector(), "shape-areas-0-box"));
      });
      settle(view, area, "Area 1 chosen");
      await(
          () ->
              edt(() -> {
                for (int pass = 0; pass < 6; pass++) layout(view);
                return named(view.elementInspector(), "earthworks-solve") instanceof JButton solve
                    && solve.isEnabled()
                    && clickIfReady(view, solve);
              }),
          () ->
              "Solve never became clickable: "
                  + edt(() -> {
                    var solve = named(view.elementInspector(), "earthworks-solve");
                    return view.unavailableReason("extension.earthworks.action.solve")
                        + " / "
                        + (solve == null ? "no button" : chain(solve))
                        + " / "
                        + text(view.elementInspector());
                  }));
      await(
          () -> edt(() -> readyMessages(view, "Pick pad level")),
          () ->
              "The stop never arrived: "
                  + edt(() -> text(named(view.elementInspector(), "earthworks-solve-state"))));
      // The stop's own row is current, and stays so while the form is rebuilt around it.
      settle(view, pad, "the solve stop");
      SwingUtilities.invokeAndWait(() -> {
        // At this width the task slot shows one pane, Site first; these checks work in
        // Inspector.
        view.dockHost().showPane("inspector");
        view.setSize(WINDOW);
        for (int pass = 0; pass < 6; pass++) layout(view);
        var header = (javax.swing.JLabel) named(view.elementInspector(), "inspectorElementName");
        var selectedRegion =
            (javax.swing.JComponent) named(view.elementInspector(), "inspectorSelectedRegion");
        var message = (javax.swing.JComponent) named(view.elementInspector(), "inspectorMessage");
        assertEquals("grade", header.getText());
        assertTrue(selectedRegion.isVisible());
        assertTrue(message.isVisible());
        assertTrue(SwingUtilities.isDescendingFrom(message, selectedRegion));
      });
      ReviewScreenshotTest.shootEveryTheme("select-solve-stop-row", view, WINDOW);
    } finally {
      live.close();
    }
  }

  @Test
  void aPadDrawnInTopTakesTheHeightsOfThePadsBeforeIt() throws Exception {
    var live = open(Theme.DARK);
    var view = live.view();
    try {
      SwingUtilities.invokeAndWait(() -> {
        view.view3dPane().setMode(ViewMode.PLAN);
        click(view, named(view.elementInspector(), "add-pads"));
      });
      await(() -> edt(() -> view.unavailableReason("tools.cancel") == null));
      SwingUtilities.invokeAndWait(() -> {
        var slice = view.view3dPane().sliceView();
        // The displayed layer is above the loaded ground at Y -61.
        slice.setLayerY(-56);
        for (int[] cell : new int[][] {{9, 9}, {10, 10}}) {
          var pixel = slice.placementPixel(cell[0], -56, cell[1]);
          assertTrue(slice.drawingBounds().contains((int) pixel[0], (int) pixel[1]));
          clickAt(slice, (int) pixel[0], (int) pixel[1]);
        }
      });
      await(
          () ->
              edt(() -> {
                var slice = view.view3dPane().sliceView();
                var pixel = slice.placementPixel(9, -56, 9);
                var surface = slice.levelCell((int) pixel[0], (int) pixel[1], null);
                return surface != null && surface.y() == -61;
              }),
          () -> "Top did not load the fixture's ground surface");
      SwingUtilities.invokeAndWait(() -> {
        var slice = view.view3dPane().sliceView();
        var pixel = slice.placementPixel(9, -56, 9);
        clickAt(slice, (int) pixel[0], (int) pixel[1]);
        var finish = (JButton) named(view.view3dPane(), "drawingFinish");
        assertEquals("Add pad at level -61", finish.getText());
        assertFalse(view.view3dPane().readoutText().contains("Only loaded ground can be picked"));
      });
      ReviewScreenshotTest.shootEveryTheme("select-pad-drawn-in-top", view, WINDOW);
      SwingUtilities.invokeAndWait(() -> view.run("tools.commit"));
      await(
          () ->
              edt(() ->
                  ExtensionUiFixture.currentEditor(view.editorPanel())
                      .getText()
                      .contains("level = -61")),
          () ->
              "The pad was not written: "
                  + edt(() -> ExtensionUiFixture.currentEditor(view.editorPanel()).getText()));
      var design = edt(() -> ExtensionUiFixture.currentEditor(view.editorPanel()).getText());
      var boxes =
          java.util.regex.Pattern.compile(
                  "min = \\[(-?\\d+), (-?\\d+), (-?\\d+)\\]\\s*max = \\[(-?\\d+), (-?\\d+), (-?\\d+)\\]")
              .matcher(design.substring(design.indexOf("pads")));
      var found = new ArrayList<String>();
      while (boxes.find()) found.add(boxes.group(2) + " to " + boxes.group(5));
      assertEquals(List.of("-64 to -56", "-64 to -56"), found, design);
      var added = new ShapeId("pads", 1, "box");
      await(
          () -> added.equals(edt(() -> view.elementInspector().currentAddress())),
          () ->
              "The new pad did not become current: "
                  + edt(() -> view.elementInspector().currentAddress()));
      settle(view, added, "Add pad");
      ReviewScreenshotTest.shootEveryTheme("select-pad-drawn-in-top-written", view, WINDOW);
    } finally {
      live.close();
    }
  }

  @org.junit.jupiter.api.Test
  void clickedAndTypedPadLevelsUseTheSameEngineRange() throws Exception {
    var live = open(Theme.DARK);
    var view = live.view();
    try {
      SwingUtilities.invokeAndWait(() -> view.run("scene.next-shape"));
      assertEquals(
          new ShapeId("pads", 0, "box"), edt(() -> view.elementInspector().currentAddress()));
      awaitReachablePadLevels(view);
      var before = edt(() -> ExtensionUiFixture.currentEditor(view.editorPanel()).getText());
      SwingUtilities.invokeAndWait(() -> {
        view.view3dPane().setMode(ViewMode.ELEVATION);
        view.run("inspector.pickLevel");
        for (int pass = 0; pass < 4; pass++) layout(view);
        var slice = view.view3dPane().sliceView();
        var pixel = slice.placementPixel(6, -58, slice.sectionZ());
        assertTrue(slice.drawingBounds().contains((int) pixel[0], (int) pixel[1]));
        clickAt(slice, (int) pixel[0], (int) pixel[1]);
        assertTrue(containsCopy(view.view3dPane(), OUTSIDE_PAD_LEVEL));
        assertEquals(before, ExtensionUiFixture.currentEditor(view.editorPanel()).getText());
        view.run("tools.draw");
        var field = drawingEntry(view.view3dPane());
        assertNotNull(field);
        field.setText("-58");
        field.postActionEvent();
        assertTrue(containsCopy(field.getParent(), OUTSIDE_PAD_LEVEL));
        assertEquals("-58", field.getText());
        assertEquals(before, ExtensionUiFixture.currentEditor(view.editorPanel()).getText());
      });
    } finally {
      live.close();
    }
  }

  @Test
  void aSidePickWaitsForTheSavedSurveyThenChecksTheClickedLevel() throws Exception {
    var live = open(Theme.DARK);
    var view = live.view();
    try {
      SwingUtilities.invokeAndWait(() -> view.run("scene.next-shape"));
      awaitReachablePadLevels(view);
      var before = edt(() -> ExtensionUiFixture.currentEditor(view.editorPanel()).getText());
      var ready = new boolean[1];
      SwingUtilities.invokeAndWait(() -> {
        var earthworks = earthworksContext(view);
        var range = earthworks.levelRange(PAD_LEVEL, Optional.empty());
        // Hold the real survey's answer back until the builder has clicked.
        earthworks.levelRanges((address, footprint) ->
            ready[0] && address.equals(PAD_LEVEL) ? range : Optional.empty());
        view.view3dPane().setMode(ViewMode.ELEVATION);
        view.run("inspector.pickLevel");
        for (int pass = 0; pass < 4; pass++) layout(view);
        var slice = view.view3dPane().sliceView();
        var prompt = drawingPrompt(view.view3dPane());
        var point = slice.placementPixel(6, -58, slice.sectionZ());
        assertTrue(slice.drawingBounds().contains((int) point[0], (int) point[1]));
        assertTrue(
            prompt
                .getAccessibleContext()
                .getAccessibleName()
                .contains("Checking reachable levels…"));
        clickAt(slice, (int) point[0], (int) point[1]);
        assertTrue(
            prompt
                .getAccessibleContext()
                .getAccessibleDescription()
                .contains("Checking reachable levels…"));
        assertEquals(before, ExtensionUiFixture.currentEditor(view.editorPanel()).getText());
      });
      ReviewScreenshotTest.shootEveryTheme("r8-side-waiting-for-level-range", view, WINDOW);
      SwingUtilities.invokeAndWait(() -> ready[0] = true);
      await(
          () -> edt(() -> containsCopy(view.view3dPane(), OUTSIDE_PAD_LEVEL)),
          () ->
              edt(() ->
                  drawingPrompt(view.view3dPane())
                      .getAccessibleContext()
                      .getAccessibleDescription()));
      assertEquals(
          before, edt(() -> ExtensionUiFixture.currentEditor(view.editorPanel()).getText()));
      ReviewScreenshotTest.shootEveryTheme("r8-side-level-refused-after-waiting", view, WINDOW);
    } finally {
      live.close();
    }
  }

  @ParameterizedTest
  @org.junit.jupiter.params.provider.MethodSource("missingRangeCases")
  void aSidePickNamesAnUncheckedWriteOnlyWhenItsRangeCheckTimedOut(Theme theme, boolean hasProvider)
      throws Exception {
    var live = open(Theme.DARK);
    var view = live.view();
    try {
      SwingUtilities.invokeAndWait(() -> view.run("scene.next-shape"));
      awaitReachablePadLevels(view);
      String checking = "Checking reachable levels…";
      String result = "Pad 1 set to -64.";
      String warning = "Reachable levels couldn't be checked; Solve will confirm it.";
      SwingUtilities.invokeAndWait(() -> {
        var earthworks = earthworksContext(view);
        var unavailable = earthworks.levelRanges((address, footprint) -> Optional.empty());
        if (!hasProvider) unavailable.close();
        view.view3dPane().setMode(ViewMode.ELEVATION);
        view.run("inspector.pickLevel");
        for (int pass = 0; pass < 4; pass++) layout(view);
        var prompt = drawingPrompt(view.view3dPane());
        assertTrue(prompt.isVisible());
        assertEquals(
            hasProvider, prompt.getAccessibleContext().getAccessibleName().contains(checking));
        var slice = view.view3dPane().sliceView();
        var pixel = slice.placementPixel(6, -64, slice.sectionZ());
        assertTrue(slice.drawingBounds().contains((int) pixel[0], (int) pixel[1]));
        clickAt(slice, (int) pixel[0], (int) pixel[1]);
        var description = prompt.getAccessibleContext().getAccessibleDescription();
        if (hasProvider) {
          assertTrue(description.contains(checking), description);
          assertEquals(-60, writtenPadLevel(view));
        } else {
          assertTrue(description.contains("Setting the level."), description);
          assertFalse(description.contains(checking), description);
        }
      });
      await(
          () -> edt(() -> view.statusBar().message().startsWith(result)),
          () -> edt(() -> view.statusBar().message()));
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(-64, writtenPadLevel(view));
        var message = view.statusBar().message();
        assertEquals(hasProvider, message.contains(warning), message);
      });
      if (hasProvider)
        ReviewScreenshotTest.shootEveryTheme("r8-side-level-written-unchecked", view, WINDOW);
    } finally {
      live.close();
    }
  }

  static java.util.stream.Stream<org.junit.jupiter.params.provider.Arguments> missingRangeCases() {
    return java.util.Arrays.stream(Theme.values())
        .flatMap(theme ->
            java.util.stream.Stream.of(
                org.junit.jupiter.params.provider.Arguments.of(theme, true),
                org.junit.jupiter.params.provider.Arguments.of(theme, false)));
  }

  @ParameterizedTest
  @org.junit.jupiter.params.provider.MethodSource("sidePickCases")
  void sideRowsReportAndWriteTheSameLevel(Theme theme, double borderPhase) throws Exception {
    // The sweep edits the pad repeatedly without re-solving. Keep the ground candidate intact
    // so it remains valid for level checks after each edit.
    var live = open(Theme.DARK, text -> text.replace("  fits = [berm]\n", ""));
    var view = live.view();
    record RowPixel(int level, int x, int y) {}
    try {
      var pixels =
          edt(() -> {
            view.run("scene.next-shape");
            view.view3dPane().setMode(ViewMode.ELEVATION);
            for (int pass = 0; pass < 4; pass++) layout(view);
            var slice = view.view3dPane().sliceView();
            int section = slice.sectionZ();
            double first = slice.shapePixel(6.5, -59, section)[1];
            // Exercise a fractional row border that the painter rounds to a whole pixel.
            slice.panBy(0, Math.floor(first) + borderPhase - first);
            var points = new ArrayList<RowPixel>();
            for (int level = -64; level <= -56; level++) {
              var top = slice.shapePixel(6.5, level + 1, section);
              int start = (int) Math.round(top[1]);
              int end = (int) Math.round(slice.shapePixel(6.5, level, section)[1]);
              int x = (int) Math.round(top[0]);
              for (int y : new int[] {start, start + 1, (start + end) / 2, end - 1}) {
                assertTrue(slice.drawingBounds().contains(x, y), "The sampled row is visible");
                points.add(new RowPixel(level, x, y));
              }
            }
            return points;
          });
      var mismatches = new ArrayList<String>();
      for (var pixel : pixels) {
        awaitReachablePadLevels(view);
        int before = edt(() -> writtenPadLevel(view));
        int hoverY =
            edt(() -> {
              var slice = view.view3dPane().sliceView();
              var edgeBefore = slice.shapePixel(6.5, pixel.level(), slice.sectionZ());
              var scaleBefore = slice.cellSize();
              var originBefore = SwingUtilities.convertPoint(slice, 0, 0, view);
              view.run("inspector.pickLevel");
              var prompt = drawingPrompt(view.view3dPane());
              assertTrue(prompt.isVisible(), "A level pick must be active before moving");
              slice.dispatchEvent(
                  new MouseEvent(
                      slice,
                      MouseEvent.MOUSE_MOVED,
                      1,
                      0,
                      pixel.x(),
                      pixel.y(),
                      0,
                      false,
                      MouseEvent.NOBUTTON));
              var description = prompt.getAccessibleContext().getAccessibleDescription();
              var level = java.util.regex.Pattern.compile("\\. Y (-?\\d+)\\.").matcher(description);
              assertTrue(level.find(), description);
              int reported = Integer.parseInt(level.group(1));
              var readout = (JLabel) named(view.view3dPane(), "previewPointerY");
              assertEquals(Integer.toString(reported), readout.getText());
              var edgeOnHover = slice.shapePixel(6.5, pixel.level(), slice.sectionZ());
              assertArrayEquals(edgeBefore, edgeOnHover, 0.000001, pixel.toString());
              for (int pass = 0; pass < 4; pass++) layout(view);
              var edgeAfter = slice.shapePixel(6.5, pixel.level(), slice.sectionZ());
              assertArrayEquals(edgeBefore, edgeAfter, 0.000001, pixel.toString());
              assertEquals(scaleBefore, slice.cellSize(), 0.000001, pixel.toString());
              assertEquals(originBefore, SwingUtilities.convertPoint(slice, 0, 0, view));
              assertEquals(
                  reported,
                  slice.placementCell(pixel.x(), pixel.y()).y(),
                  "The click still projects to the hovered level");
              clickAt(slice, pixel.x(), pixel.y());
              return reported;
            });
        if (reachablePadLevel(hoverY)) {
          await(
              () -> edt(() -> view.unavailableReason("inspector.pickLevel") == null),
              () ->
                  edt(() ->
                      "The click at "
                          + pixel
                          + " did not finish, hover Y "
                          + hoverY
                          + ": "
                          + drawingPrompt(view.view3dPane())
                              .getAccessibleContext()
                              .getAccessibleDescription()));
          int written = edt(() -> writtenPadLevel(view));
          if (written != hoverY)
            mismatches.add(pixel + ": hover Y " + hoverY + ", wrote " + written);
        } else {
          String expected = "Level " + hoverY + " can't be reached. Reachable levels: -62 to -60.";
          // An extension reload can start after the readiness check. Its queued pick must
          // still refuse the same level, without writing, once the range is available again.
          await(
              () ->
                  edt(() -> {
                    var prompt = drawingPrompt(view.view3dPane());
                    var refusal = prompt.getAccessibleContext().getAccessibleDescription();
                    assertEquals(before, writtenPadLevel(view), () -> pixel + ": " + refusal);
                    assertTrue(prompt.isVisible(), () -> pixel + ": " + refusal);
                    return refusal.contains(expected);
                  }),
              () -> pixel + " did not refuse hover Y " + hoverY);
          SwingUtilities.invokeAndWait(() -> view.run("tools.cancel"));
        }
        if (hoverY != pixel.level())
          mismatches.add(pixel + ": hover Y " + hoverY + ", painted row Y " + pixel.level());
      }
      assertTrue(mismatches.isEmpty(), String.join("\n", mismatches));
    } finally {
      live.close();
    }
  }

  static java.util.stream.Stream<org.junit.jupiter.params.provider.Arguments> sidePickCases() {
    int sweeps = Integer.parseInt(System.getenv().getOrDefault("STUDIO_SIDE_PICK_SWEEPS", "1"));
    double[] phases = {0.25, 0.5, 0.75, 0};
    return java.util.stream.IntStream.range(0, sweeps)
        .boxed()
        .flatMap(run ->
            java.util.Arrays.stream(Theme.values())
                .map(theme ->
                    org.junit.jupiter.params.provider.Arguments.of(
                        theme, phases[run % phases.length])));
  }

  private static org.assemblyengine.studio.extensions.ModuleContext earthworksContext(
      WorkspaceView view) {
    return view.extensionSession().loadedModules().stream()
        .filter(module -> module.name().equals("earthworks"))
        .findFirst()
        .orElseThrow()
        .context();
  }

  private static void awaitReachablePadLevels(WorkspaceView view) throws Exception {
    // The draw and layout sweep checks every row against a range the survey has published.
    await(
        () ->
            edt(() ->
                view.unavailableReason("inspector.pickLevel") == null
                    && earthworksContext(view)
                        .levelRange(PAD_LEVEL, Optional.empty())
                        .filter(PAD_LEVEL_RANGE::equals)
                        .isPresent()),
        () -> "Earthworks did not supply " + PAD_LEVEL_RANGE + " for " + PAD_LEVEL);
  }

  private static boolean reachablePadLevel(int y) {
    return y >= PAD_LEVEL_RANGE.lowest() && y <= PAD_LEVEL_RANGE.highest();
  }

  private static int writtenPadLevel(WorkspaceView view) {
    var text = ExtensionUiFixture.currentEditor(view.editorPanel()).getText();
    var setting = java.util.regex.Pattern.compile("\\blevel\\s*=\\s*(-?\\d+)").matcher(text);
    assertTrue(setting.find(), text);
    return Integer.parseInt(setting.group(1));
  }

  static org.assemblyengine.studio.tools.DrawingPrompt drawingPrompt(Component root) {
    if (root instanceof org.assemblyengine.studio.tools.DrawingPrompt prompt) return prompt;
    if (root instanceof Container container)
      for (var child : container.getComponents()) {
        var prompt = drawingPrompt(child);
        if (prompt != null) return prompt;
      }
    return null;
  }

  private static ToolDrawingEditor drawingEntry(Component root) {
    if (root instanceof ToolDrawingEditor field) return field;
    if (root instanceof Container container)
      for (var child : container.getComponents()) {
        var field = drawingEntry(child);
        if (field != null) return field;
      }
    return null;
  }

  private static boolean containsCopy(Component root, String copy) {
    if (root instanceof JLabel label && label.getText() != null && label.isVisible())
      return label.getText().contains(copy);
    if (root instanceof JTextComponent text && text.isVisible())
      return text.getText().contains(copy);
    if (root instanceof Container container)
      for (var child : container.getComponents()) if (containsCopy(child, copy)) return true;
    return false;
  }

  private static String chain(Component component) {
    var out = new StringBuilder();
    for (var c = component; c != null; c = c.getParent())
      out.append(c.getClass().getSimpleName())
          .append(c.getBounds())
          .append(c.isVisible() ? "" : " hidden")
          .append(" < ");
    return out.toString();
  }

  /// The address is held while the form is rebuilt around it.
  private static void settle(WorkspaceView view, ShapeId expected, String after) throws Exception {
    for (int i = 0; i < 12; i++) {
      var address = edt(() -> view.elementInspector().currentAddress());
      assertEquals(expected, address, after + ": " + address);
      Thread.sleep(250);
    }
  }

  private static boolean readyMessages(WorkspaceView view, String label) {
    return named(view.elementInspector(), "designMessageAction") instanceof JButton button
        && button.isVisible()
        && label.equals(button.getText());
  }

  private static String text(Component component) {
    if (component == null) return "<missing>";
    var out = new StringBuilder();
    collect(component, out);
    return out.toString().trim();
  }

  private static void collect(Component component, StringBuilder out) {
    if (!component.isVisible()) return;
    if (component instanceof JTextComponent text) out.append(text.getText()).append(" | ");
    else if (component instanceof JButton button)
      out.append("[").append(button.getText()).append("] ");
    else if (component instanceof JLabel label) out.append(label.getText()).append(" | ");
    if (component instanceof Container container)
      for (var child : container.getComponents()) collect(child, out);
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

  private static void clickAt(Component hit, int x, int y) {
    for (int id :
        List.of(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED, MouseEvent.MOUSE_CLICKED)) {
      hit.dispatchEvent(new MouseEvent(hit, id, 1, 0, x, y, 1, false, MouseEvent.BUTTON1));
    }
  }

  private static void layout(Container root) {
    root.invalidate();
    root.doLayout();
    for (var child : root.getComponents()) if (child instanceof Container nested) layout(nested);
  }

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

  private static void await(Condition condition) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(40);
    while (!condition.ready()) {
      if (System.nanoTime() >= deadline) fail("The workspace did not show the expected state.");
      Thread.sleep(20);
    }
  }
}
