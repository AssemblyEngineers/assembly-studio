package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.DefaultKeyboardFocusManager;
import java.awt.Dimension;
import java.awt.KeyboardFocusManager;
import java.awt.event.FocusEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.concurrent.TimeUnit;
import java.util.function.UnaryOperator;
import javax.swing.AbstractButton;
import javax.swing.JComponent;
import javax.swing.JSlider;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.EngineWaits;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.kit.NumberField;
import org.assemblyengine.studio.ui.kit.ValueSource;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.view3d.ViewMode;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// What a builder sees at a field belongs to its source, in the real workspace against the real
/// engine: a refused number sits under its own row and Escape gives back the value the design
/// holds, removing an override leaves no trace in the file or the layout, an unchecked level says
/// so at its field, and a drawing hands focus back where the builder left it.
class FieldSourceRealTest {
  private static final int FIXTURE_TIMEOUT_SECONDS = 60;
  private static final Dimension WINDOW = new Dimension(1440, 900);
  private static final Path ROOT = Path.of(System.getProperty("studio.root", "."));
  private static final String SECOND_AREA =
      "    { box = { min = [10, -60, 11] max = [11, -48, 12] } }\n  ]\n";
  private static final String CUT_SLOPE = "  cut_slope = 1/2\n";
  private static final String UNCHECKED =
      "Reachable levels couldn't be checked; Solve will confirm it.";

  @TempDir Path temporary;

  /// Keyboard focus with no window: it tells the workspace who owns the focus and delivers the
  /// focus events a window would.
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

    /// Escape as the window delivers it: the workspace's dispatchers first, then the focused
    /// component's own key bindings.
    void pressEscape(Component target) {
      grant(target);
      var key = new KeyEvent(target, KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_ESCAPE, (char) 27);
      var dispatchers = getKeyEventDispatchers();
      if (dispatchers != null && dispatchers.stream().anyMatch(d -> d.dispatchKeyEvent(key)))
        return;
      redispatchEvent(target, key);
    }
  }

  private record Earthwork(Path site, WorkspaceView view, Focus window) {
    void close() throws Exception {
      try {
        SwingUtilities.invokeAndWait(view::dispose);
      } finally {
        KeyboardFocusManager.setCurrentKeyboardFocusManager(null);
      }
    }

    String source() throws Exception {
      return edt(() -> ExtensionUiFixture.currentEditor(view.editorPanel()).getText());
    }
  }

  private Earthwork open(Theme theme, UnaryOperator<String> design) throws Exception {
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
    copyEarthworkSite(fixture, site);
    var grade = site.resolve("grade.ae");
    Files.writeString(grade, design.apply(Files.readString(grade)));
    var pins = Json.object(Json.object(Json.read(site.resolve("ae.lock"))).get("components"));
    var model = DemoSite.openLocal(site);
    var state = Files.createDirectories(temporary.resolve("state"));
    var consent = Files.createDirectories(state.resolve("extension-consent"));
    Files.writeString(
        consent.resolve(((String) pins.get("earthworks")).substring(7) + ".decision"), "allowed\n");
    var preferences = new StudioPreferences(state.resolve("preferences.properties"));
    preferences.setSiteTrust(model.root(), true);
    preferences.setEnginePath(ae);
    var window = new Focus();
    // The workspace watches Escape through the focus manager it is built under.
    var view =
        edt(() -> {
          StudioTheme.install(theme);
          KeyboardFocusManager.setCurrentKeyboardFocusManager(window);
          var workspace = new WorkspaceView(model, path -> {}, t -> {}, null, preferences);
          workspace.elementInspector().focusRequest(window::grant);
          workspace.toolsForTest().focusRequest(window::grant);
          return workspace;
        });
    var engine = (LanguageServerSession) model.lsp();
    edt(view::extensionSession).ready().get(15, TimeUnit.SECONDS);
    WorkspaceTestSupport.awaitLoaded(view);
    SwingUtilities.invokeAndWait(() -> view.editorPanel().open(Path.of("grade.ae"), 1, 1));
    var timeout = Duration.ofSeconds(FIXTURE_TIMEOUT_SECONDS);
    EngineWaits.await(
        engine,
        () ->
            engine.state() == LanguageServer.State.READY
                || engine.state() == LanguageServer.State.PAUSED,
        timeout,
        () -> "The fixture engine did not become ready: " + engine.state());
    try (var snapshots = Files.list(site.resolve(".ae/snapshots"));
        var registries = Files.list(site.resolve(".ae/registry"))) {
      engine
          .setContext(
              LanguageContext.Change.select(selector(snapshots.toList())),
              LanguageContext.Change.select(selector(registries.toList())))
          .get(60, TimeUnit.SECONDS);
    }
    EngineWaits.await(
        engine,
        () -> engine.elements().stream().anyMatch(e -> e.name().equals("grade")),
        timeout,
        () -> "The engine never listed grade");
    SwingUtilities.invokeAndWait(() -> {
      view.reveal("grade");
      view.view3dPane().setMode(ViewMode.PLAN);
    });
    SwingTestSignals.awaitState(
        () -> view.elementInspector().currentAddress() != null,
        "grade to become current",
        FIXTURE_TIMEOUT_SECONDS);
    SwingUtilities.invokeAndWait(() -> {
      // At this width the task slot shows one pane, Site first; these checks work in Inspector.
      view.dockHost().showPane("inspector");
      view.setSize(WINDOW);
      for (int pass = 0; pass < 6; pass++) layout(view);
    });
    return new Earthwork(site, view, window);
  }

  private static void copyEarthworkSite(Path fixture, Path site) throws Exception {
    try (var files = Files.walk(fixture)) {
      for (var file : files.toList()) {
        var relative = fixture.relativize(file);
        if (relative.startsWith(".ae/jobs") || relative.startsWith(".ae/plans")) continue;
        var target = site.resolve(relative);
        if (Files.isDirectory(file)) Files.createDirectories(target);
        else Files.copy(file, target);
      }
    }
  }

  private static String selector(List<Path> entries) {
    return entries.stream()
        .map(path -> path.getFileName().toString())
        .filter(name -> name.endsWith(".json"))
        .findFirst()
        .orElseThrow()
        .substring(0, 12);
  }

  private static AbstractButton resetButton(Component root, String member) {
    var source = named(root, "source-" + member + "--1-null");
    if (!(source instanceof ValueSource valueSource)) return null;
    for (var child : valueSource.getComponents())
      if (child instanceof AbstractButton button) return button;
    return null;
  }

  /// R9-2 and R9-3: Area 1's refused X sits under Area 1, above Area 2, and Escape gives back the
  /// value the design holds and clears the refusal, writing nothing.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void aRefusedNumberSitsUnderItsRowAndEscapeGivesBackTheDesignValue(Theme theme) throws Exception {
    var live =
        open(theme, text -> text.replace("} }\n  ]\n  pads", "} },\n" + SECOND_AREA + "  pads"));
    var view = live.view();
    try {
      SwingTestSignals.awaitState(
          () -> named(view.elementInspector(), "shape-areas-1-box") != null,
          "Area 2 in the Inspector",
          FIXTURE_TIMEOUT_SECONDS);
      var before = live.source();
      var grade = live.site().resolve("grade.ae");
      var saved = Files.readString(grade);
      var field =
          edt(() -> {
            return (JTextField) named(view.elementInspector(), "Area 1 Max X");
          });
      assertNotNull(field);
      SwingUtilities.invokeAndWait(() -> {
        assertEquals("10", field.getText());
        live.window().grant(field);
        field.setText("111");
        field.postActionEvent();
        for (int pass = 0; pass < 4; pass++) layout(view);
        var number = (org.assemblyengine.studio.ui.kit.NumberField) field.getParent();
        assertEquals("111", field.getText(), "A refused edit stays in its field");
        assertEquals("Enter a value from 0 to 15.", number.invalidMessage());
        assertFalse(number.isPending(), "Range validation refused the edit before saving");
        var own = named(view.elementInspector(), "shape-areas-0-box");
        assertTrue(
            SwingUtilities.isDescendingFrom(number, own),
            "The validation message belongs to Area 1's coordinate field");
      });
      ReviewScreenshotTest.shoot("r10-refusal-under-its-row", theme, view, WINDOW);
      SwingUtilities.invokeAndWait(() -> {
        live.window().pressEscape(field);
        assertEquals("10", field.getText(), "Escape gives back the design's value");
        var number = (org.assemblyengine.studio.ui.kit.NumberField) field.getParent();
        assertNull(number.invalidMessage(), "The refusal no longer applies");
      });
      ReviewScreenshotTest.shoot("r10-refusal-escaped", theme, view, WINDOW);
      assertEquals(before, live.source(), "Neither the refusal nor Escape edits the buffer.");
      assertEquals(saved, Files.readString(grade), "Neither the refusal nor Escape writes.");
    } finally {
      live.close();
    }
  }

  /// Reset to site value removes the override's whole line from the file, and the Slopes rows keep
  /// their labels beside their fields whether or not one of them overrides the site.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void resetToSiteValueLeavesNoLineAndSlopesKeepOneLayout(Theme theme) throws Exception {
    var live =
        open(theme, text -> text.replace("  fits = [berm]\n", "  fits = [berm]\n" + CUT_SLOPE));
    var view = live.view();
    try {
      SwingTestSignals.awaitState(
          () -> resetButton(view.elementInspector(), "cut_slope") != null,
          "Reset to site value for the cut slope",
          FIXTURE_TIMEOUT_SECONDS);
      var reset = edt(() -> resetButton(view.elementInspector(), "cut_slope"));
      assertNotNull(reset);
      var before = live.source();
      assertTrue(before.contains(CUT_SLOPE), before);
      boolean overridden =
          edt(() -> {
            for (int pass = 0; pass < 4; pass++) layout(view);
            var resetName = reset.getAccessibleContext().getAccessibleName();
            assertTrue(resetName.startsWith("Reset to site value "), resetName);
            assertEquals(
                beside(view, "field-fill_slope"),
                beside(view, "field-cut_slope"),
                "An override keeps the section's label layout");
            assertEquals(
                column(view, "field-cut_slope"),
                column(view, "field-fill_slope"),
                "An override keeps its field in the section's column");
            return beside(view, "field-cut_slope");
          });
      ReviewScreenshotTest.shoot("r10-slopes-override", theme, view, WINDOW);
      SwingUtilities.invokeAndWait(() -> reset.doClick(0));
      awaitResetStatus(view);
      assertEquals(
          before.replace(CUT_SLOPE, ""),
          live.source(),
          "The override's line is gone, with no blank line left behind");
      SwingTestSignals.awaitState(
          () ->
              named(view.elementInspector(), "source-cut_slope--1-null")
                      instanceof ValueSource source
                  && source.source() == ValueSource.Source.SITE,
          "the Inspector to show the site value",
          FIXTURE_TIMEOUT_SECONDS);
      SwingUtilities.invokeAndWait(() -> {
        for (int pass = 0; pass < 4; pass++) layout(view);
        assertEquals(overridden, beside(view, "field-cut_slope"), "Labels keep their place");
        assertEquals(overridden, beside(view, "field-fill_slope"), "Labels keep their place");
      });
      ReviewScreenshotTest.shoot("r10-slopes-site-value", theme, view, WINDOW);
    } finally {
      live.close();
    }
  }

  /// A level field shows either its reachable range or why it has not been checked.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void anUncheckedLevelSaysSoAtItsFieldUntilItIsChecked(Theme theme) throws Exception {
    var live = open(theme, UnaryOperator.identity());
    var view = live.view();
    try {
      var padLevel = new Jobs.Subject("grade", "pads", OptionalInt.of(0), Optional.of("level"));
      SwingTestSignals.awaitState(
          () ->
              earthworks(view).levelRange(padLevel, Optional.empty()).isPresent()
                  && named(view.elementInspector(), "field-pads-0-level") != null,
          "the pad's reachable levels in the Inspector",
          FIXTURE_TIMEOUT_SECONDS);
      var checked = new boolean[1];
      var expectedRange = new String[1];
      SwingUtilities.invokeAndWait(() -> {
        var earthworks = earthworks(view);
        var real = earthworks.levelRange(padLevel, Optional.empty());
        var range =
            assertInstanceOf(
                org.assemblyengine.studio.api.Contributions.LevelRange.class, real.orElseThrow());
        expectedRange[0] = range.lowest() + " to " + range.highest();
        var field = numberField(named(view.elementInspector(), "field-pads-0-level"));
        assertNotNull(field);
        assertEquals(expectedRange[0], field.rangeText());
        assertNull(named(view.elementInspector(), "reachable-pads-0-level"));
        earthworks.levelRanges((address, footprint) -> checked[0] ? real : Optional.empty());
        earthworks.refreshActionAvailability();
      });
      SwingUtilities.invokeAndWait(() -> {
        for (int pass = 0; pass < 4; pass++) layout(view);
        var note = (JTextComponent) named(view.elementInspector(), "unchecked-pads-0-level");
        assertTrue(note.getParent().isVisible(), "An unchecked level says so at its field");
        assertEquals(UNCHECKED, note.getText());
        var field = named(view.elementInspector(), "field-pads-0-level");
        var inspector = view.elementInspector();
        assertTrue(
            SwingUtilities.convertPoint(field, 0, field.getHeight(), inspector).y
                <= SwingUtilities.convertPoint(note, 0, 0, inspector).y,
            "The note is under the field");
      });
      ReviewScreenshotTest.shoot("r10-level-unchecked", theme, view, WINDOW);
      SwingUtilities.invokeAndWait(() -> {
        checked[0] = true;
        earthworks(view).refreshActionAvailability();
      });
      SwingUtilities.invokeAndWait(() -> {
        var note = named(view.elementInspector(), "unchecked-pads-0-level");
        var field = numberField(named(view.elementInspector(), "field-pads-0-level"));
        assertFalse(note.isVisible(), "The unchecked reason disappears");
        assertNotNull(field);
        assertEquals(expectedRange[0], field.rangeText());
      });
    } finally {
      live.close();
    }
  }

  /// A drawing ends on the canvas unless the builder moved focus elsewhere during it.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void aDrawingHandsFocusBackWhereTheBuilderLeftIt(Theme theme) throws Exception {
    var live = open(theme, UnaryOperator.identity());
    try {
      var preview = edt(live.view()::view3dPane);
      assertCanvasKeepsFocusAfterEscape(live, preview);
      assertCanvasKeepsFocusAfterPromptCancel(live, preview);
      assertEscapeReturnsToTheEditedField(live, preview);
      assertEscapeKeepsFocusOnTheSlider(live, preview);
      ReviewScreenshotTest.shoot("r10-drawing-escaped-from-slider", theme, live.view(), WINDOW);
      assertEscapeClearsGripFocus(live, preview);
      ReviewScreenshotTest.shoot("r10-drawing-escaped-no-grip", theme, live.view(), WINDOW);
    } finally {
      live.close();
    }
  }

  private static void beginAddPad(Earthwork live) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var add = named(live.view().elementInspector(), "add-pads");
      live.window().grant(add);
      click(live.view(), add);
    });
    SwingTestSignals.awaitState(
        () -> live.view().unavailableReason("tools.cancel") == null,
        "Add pad to start",
        FIXTURE_TIMEOUT_SECONDS);
  }

  private static void assertCanvasKeepsFocusAfterEscape(Earthwork live, View3dPane preview)
      throws Exception {
    beginAddPad(live);
    var canvas = edt(preview::sliceView);
    SwingUtilities.invokeAndWait(() -> live.window().pressEscape(canvas));
    assertDrawingEndedWithFocus(live, canvas);
  }

  private static void assertCanvasKeepsFocusAfterPromptCancel(Earthwork live, View3dPane preview)
      throws Exception {
    beginAddPad(live);
    var canvas = edt(preview::sliceView);
    SwingUtilities.invokeAndWait(() -> {
      live.window().grant(canvas);
      for (int pass = 0; pass < 4; pass++) layout(live.view());
      var cancel =
          find(LiveSelectionTest.drawingPrompt(preview), AbstractButton.class, "tools.cancel");
      assertNotNull(cancel);
      cancel.doClick(0);
    });
    assertDrawingEndedWithFocus(live, canvas);
  }

  private static void assertEscapeReturnsToTheEditedField(Earthwork live, View3dPane preview)
      throws Exception {
    var view = live.view();
    var window = live.window();
    var field = edt(() -> (JTextField) named(view.elementInspector(), "Area 1 Max X"));
    assertNotNull(field);
    SwingUtilities.invokeAndWait(() -> {
      window.grant(field);
      view.run("inspector.redraw");
      field.setText("111");
      window.pressEscape(field);
      assertEquals("10", field.getText(), "Escape reverts the Inspector field");
      assertNull(view.unavailableReason("tools.cancel"), "The drawing remains active");
      window.pressEscape(preview.sliceView());
    });
    assertDrawingEndedWithFocus(live, field);
  }

  private static void assertEscapeKeepsFocusOnTheSlider(Earthwork live, View3dPane preview)
      throws Exception {
    var slider = edt(() -> find(preview, JSlider.class, "Layer Y"));
    assertNotNull(slider);
    SwingUtilities.invokeAndWait(() -> {
      live.window().grant(preview.sliceView());
      live.view().run("inspector.redraw");
      live.window().pressEscape(slider);
    });
    assertDrawingEndedWithFocus(live, slider);
    assertNoGripTakesArrowKeys(preview);
  }

  private static void assertEscapeClearsGripFocus(Earthwork live, View3dPane preview)
      throws Exception {
    var canvas = edt(preview::sliceView);
    SwingUtilities.invokeAndWait(() -> {
      preview.focusFirstGrip();
      live.window().grant(canvas);
      assertTrue(preview.readoutText().contains(" move "), preview.readoutText());
      live.view().run("inspector.redraw");
      live.window().pressEscape(canvas);
    });
    assertDrawingEndedWithFocus(live, canvas);
    assertNoGripTakesArrowKeys(preview);
  }

  private static void assertDrawingEndedWithFocus(Earthwork live, Component expected)
      throws Exception {
    // The cancellation posts the focus handoff to the EDT before its action returns.
    SwingUtilities.invokeAndWait(() -> {
      assertNotNull(live.view().unavailableReason("tools.cancel"), "The drawing ended");
      assertSame(expected, live.window().getFocusOwner(), "Focus after the drawing ended");
    });
  }

  private static void assertNoGripTakesArrowKeys(View3dPane preview) throws Exception {
    SwingUtilities.invokeAndWait(
        () -> assertFalse(preview.readoutText().contains(" move "), preview.readoutText()));
  }

  private static org.assemblyengine.studio.extensions.ModuleContext earthworks(WorkspaceView view) {
    return view.extensionSession().loadedModules().stream()
        .filter(module -> module.name().equals("earthworks"))
        .findFirst()
        .orElseThrow()
        .context();
  }

  /// Whether the label sits to the left of its field on the field's line, rather than above it.
  private static boolean beside(WorkspaceView view, String name) {
    var field = (JComponent) named(view.elementInspector(), name);
    assertNotNull(field, name);
    var row =
        (org.assemblyengine.studio.ui.kit.FormRow)
            SwingUtilities.getAncestorOfClass(
                org.assemblyengine.studio.ui.kit.FormRow.class, field);
    assertNotNull(row, name);
    var label = row.label();
    assertSame(field, label.getLabelFor(), name);
    var labelPosition = SwingUtilities.convertPoint(label, 0, 0, row);
    var fieldPosition = SwingUtilities.convertPoint(field, 0, 0, row);
    int labelMiddle = labelPosition.y + label.getHeight() / 2;
    return labelPosition.x + label.getWidth() <= fieldPosition.x
        && labelMiddle >= fieldPosition.y
        && labelMiddle <= fieldPosition.y + field.getHeight();
  }

  private static int column(WorkspaceView view, String name) {
    var field = named(view.elementInspector(), name);
    return SwingUtilities.convertPoint(field, 0, 0, view.elementInspector()).x;
  }

  private static <T extends Component> T find(Component root, Class<T> type, String name) {
    if (root == null) return null;
    if (type.isInstance(root)
        && (name.equals(root.getName())
            || root instanceof AbstractButton button && name.equals(button.getActionCommand())
            || root instanceof JComponent component
                && name.equals(component.getAccessibleContext().getAccessibleName())))
      return type.cast(root);
    if (root instanceof Container container)
      for (var child : container.getComponents()) {
        var found = find(child, type, name);
        if (found != null) return found;
      }
    return null;
  }

  private static void click(Container root, Component button) {
    assertNotNull(button);
    for (int pass = 0; pass < 2; pass++) layout(root);
    var point =
        SwingUtilities.convertPoint(button, button.getWidth() / 2, button.getHeight() / 2, root);
    var hit = SwingUtilities.getDeepestComponentAt(root, point.x, point.y);
    assertTrue(
        hit != null && (hit == button || SwingUtilities.isDescendingFrom(hit, button)),
        () -> button.getName() + " is not clickable");
    var local = SwingUtilities.convertPoint(root, point, hit);
    for (int id :
        List.of(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED, MouseEvent.MOUSE_CLICKED))
      hit.dispatchEvent(
          new MouseEvent(hit, id, 1, 0, local.x, local.y, 1, false, MouseEvent.BUTTON1));
  }

  private static void layout(Container root) {
    root.invalidate();
    root.doLayout();
    for (var child : root.getComponents()) if (child instanceof Container nested) layout(nested);
  }

  private static NumberField numberField(Component component) {
    for (var current = component; current != null; current = current.getParent())
      if (current instanceof NumberField field) return field;
    return null;
  }

  private static void awaitResetStatus(WorkspaceView view) throws Exception {
    try {
      SwingTestSignals.awaitState(
          () -> view.statusBar().message().startsWith("Cut slope uses the site value"),
          "the cut slope reset confirmation",
          FIXTURE_TIMEOUT_SECONDS);
    } catch (AssertionError failure) {
      throw new AssertionError("Status: " + edt(() -> view.statusBar().message()), failure);
    }
  }
}
