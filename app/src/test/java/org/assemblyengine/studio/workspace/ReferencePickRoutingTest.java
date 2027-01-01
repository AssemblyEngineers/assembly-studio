package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.DefaultKeyboardFocusManager;
import java.awt.KeyboardFocusManager;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.AbstractAction;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Controls;
import org.assemblyengine.studio.demo.RecordedServe;
import org.assemblyengine.studio.extensions.ModuleContext;
import org.assemblyengine.studio.lsp.EngineWaits;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.ToolClient;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.tools.ToolSession;
import org.assemblyengine.studio.ui.kit.ReferenceList;
import org.assemblyengine.studio.view3d.CellRun;
import org.assemblyengine.studio.view3d.SliceSource;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.drawing.ToolPanelHarness;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

class ReferencePickRoutingTest {
  private static final String SAMPLE = "sample";
  private static final Point CORNER = new Point(0, 0, 0);

  @ParameterizedTest
  @EnumSource(names = {"SCENE", "PLAN"})
  void withdrawingAnInspectorSectionRetiresOnlyItsReferencePick(ViewMode mode, @TempDir Path temp)
      throws Exception {
    var engine = TestEngine.runtime().resolve("ae");
    assumeTrue(Files.isExecutable(engine));
    var opened = ExtensionUiFixture.openWorld(temp, Theme.DARK, engine);
    var view = opened.view();
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      var language = opened.site().lsp();
      ExtensionUiFixture.edt(() -> {
        view.editorPanel().open(Path.of("bay/piece.ae"));
        return null;
      });
      // A pick reads the engine's elements as they are, and a running check can withdraw them.
      EngineWaits.await(
          language,
          () ->
              ExtensionWorkspace.referenceByName("bay." + SAMPLE, language).isPresent()
                  && language instanceof LanguageServerSession session
                  && session.completedDesignCheck().isPresent()
                  && !session.checkingDesign(),
          Duration.ofSeconds(20),
          () -> "The Engine did not publish sample");
      ExtensionUiFixture.edt(() -> {
        try (var focus = new Focus()) {
          var module = view.extensionSession().loadedModules().getFirst().context();
          var canvas = preview(view.view3dPane(), mode, "bay." + SAMPLE);
          assertSectionWithdrawal(focus, module, view, canvas);
        }
        return null;
      });
    } finally {
      ExtensionUiFixture.edt(() -> {
        view.dispose();
        return null;
      });
    }
  }

  private static void assertSectionWithdrawal(
      Focus focus, ModuleContext module, WorkspaceView view, JComponent canvas) {
    var withdrawn = module.controls().referenceList("Original references");
    var independent = module.controls().referenceList("Independent references");
    var originalCommits = new ArrayList<String>();
    var independentCommits = new ArrayList<String>();
    var pickStates = new ArrayList<Boolean>();
    withdrawn.onCommit(refs -> originalCommits.add(refs.getLast().name()));
    independent.onCommit(refs -> independentCommits.add(refs.getLast().name()));
    withdrawn.onPick(pickStates::add);
    var originalSection =
        new Contributions.InspectorSection(
            "refs",
            "References",
            () -> {
              var contents = new JPanel();
              contents.add(withdrawn.component());
              return contents;
            });
    var otherSection =
        new Contributions.InspectorSection(
            "other-refs", "Other references", independent::component);
    var banner = banner(view.view3dPane());
    var original = module.inspector(originalSection);
    module.inspector(otherSection);
    startPick(withdrawn);
    focus.press(canvas, KeyEvent.VK_DOWN);
    assertTrue(banner.isVisible());
    var enter = KeyStroke.getKeyStroke("ENTER");
    var pickKey = canvas.getInputMap(JComponent.WHEN_FOCUSED).get(enter);
    var formerChoose = canvas.getActionMap().get(pickKey);
    assertNotNull(formerChoose);

    original.close();
    assertFalse(SwingUtilities.isDescendingFrom(withdrawn.component(), view.elementInspector()));
    assertFalse(banner.isVisible());
    assertFalse(withdrawn.pickBanner().isVisible());
    assertEquals(List.of(true, false), pickStates);
    focus.press(canvas, KeyEvent.VK_DOWN);
    focus.press(canvas, KeyEvent.VK_ENTER);
    assertTrue(originalCommits.isEmpty());

    startPick(independent);
    withdrawn.setPicking(true);
    formerChoose.actionPerformed(new ActionEvent(canvas, ActionEvent.ACTION_PERFORMED, "Enter"));
    assertTrue(banner.isVisible());
    assertFalse(withdrawn.pickBanner().isVisible());
    assertTrue(independent.pickBanner().isVisible());
    assertTrue(independentCommits.isEmpty());
    assertEquals(List.of(true, false), pickStates);
    focus.press(canvas, KeyEvent.VK_DOWN);
    focus.press(canvas, KeyEvent.VK_ENTER);
    assertEquals(List.of(SAMPLE), independentCommits);
    assertTrue(originalCommits.isEmpty());

    module.inspector(originalSection);
    startPick(withdrawn);
    focus.press(canvas, KeyEvent.VK_DOWN);
    focus.press(canvas, KeyEvent.VK_ENTER);
    assertEquals(List.of(SAMPLE), originalCommits);
  }

  private static void startPick(Controls.ReferenceList references) {
    assertInstanceOf(ReferenceList.class, references.component())
        .runAction("inspector.pickReference");
  }

  @ParameterizedTest
  @CsvSource({"SCENE, ESCAPE", "SCENE, ENTER", "PLAN, ESCAPE", "PLAN, ENTER"})
  void pickKeysGoToALateReferencePickBeforeTheOpenDrawing(ViewMode mode, String stroke)
      throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      try (var focus = new Focus();
          var ui = tools()) {
        ui.panel.watchDrawingEscape(ui.view);
        var writes = new ArrayList<List<Point>>();
        var draft = beginDrawing(ui.panel.session(), writes);
        var canvas = preview(ui.view, mode);
        var picked = new ArrayList<String>();
        var cancelled = new AtomicInteger();
        ui.view.pickElement(
            "Pick a reference.", name -> true, picked::add, cancelled::incrementAndGet);
        focus.press(canvas, KeyEvent.VK_DOWN);
        focus.press(canvas, KeyStroke.getKeyStroke(stroke).getKeyCode());
        boolean choose = stroke.equals("ENTER");
        assertEquals(choose ? List.of(SAMPLE) : List.of(), picked);
        assertEquals(choose ? 0 : 1, cancelled.get());
        assertFalse(banner(ui.view).isVisible());
        assertDrawingOpen(ui, draft, writes);
        focus.press(canvas, KeyEvent.VK_ENTER);
        assertEquals(List.of(List.of(CORNER)), writes);
      }
    });
  }

  @Test
  void clickingAReferenceInTopDoesNotPlaceARedrawCorner() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      try (var ui = tools()) {
        var writes = new ArrayList<List<Point>>();
        var draft =
            new ToolSession.HostDraft(
                "Redraw box",
                new ToolClient.Box(),
                List.of(new Point(1, 0, 1), new Point(3, 1, 3)),
                (points, done) -> {
                  writes.add(points);
                  done.accept(null);
                });
        ui.panel.session().beginDrawing(draft);
        ui.panel.session().addCell(CORNER);
        preview(ui.view, ViewMode.PLAN);
        var canvas = ui.view.sliceView();
        var point = canvas.placementPixel(4, 0, 4);
        assertTrue(canvas.drawingBounds().contains(point[0], point[1]));
        var picked = new ArrayList<String>();
        ui.view.pickElement("Pick a reference.", name -> true, picked::add, () -> {});
        click(canvas, (int) point[0], (int) point[1]);
        assertEquals(List.of(SAMPLE), picked);
        assertDrawingOpen(ui, draft, writes);
        click(canvas, (int) point[0], (int) point[1]);
        assertEquals(List.of(CORNER, new Point(4, 1, 4)), ui.panel.session().drawing());
      }
    });
  }

  private static void click(JComponent canvas, int x, int y) {
    for (int id :
        List.of(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED, MouseEvent.MOUSE_CLICKED)) {
      int modifiers = id == MouseEvent.MOUSE_PRESSED ? MouseEvent.BUTTON1_DOWN_MASK : 0;
      canvas.dispatchEvent(
          new MouseEvent(canvas, id, 0, modifiers, x, y, 1, false, MouseEvent.BUTTON1));
    }
  }

  @Test
  void aTextEditorKeepsItsEscapeDuringDrawingAndReferencePicking() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      try (var focus = new Focus();
          var ui = tools()) {
        var workspace = new JPanel();
        workspace.add(ui.view);
        var editor = new JTextField();
        workspace.add(editor);
        ui.panel.watchDrawingEscape(workspace);
        var writes = new ArrayList<List<Point>>();
        var draft = beginDrawing(ui.panel.session(), writes);
        editor.getInputMap().put(KeyStroke.getKeyStroke("ESCAPE"), "revert");
        editor
            .getActionMap()
            .put(
                "revert",
                new AbstractAction() {
                  @Override
                  public void actionPerformed(ActionEvent event) {
                    editor.setText("Kept value");
                  }
                });
        ui.view.pickElement("Pick a reference.", name -> true, ignored -> {}, () -> {});
        focus.press(editor, KeyEvent.VK_ESCAPE);
        assertEquals("Kept value", editor.getText());
        assertTrue(banner(ui.view).isVisible());
        assertDrawingOpen(ui, draft, writes);
      }
    });
  }

  private static ToolPanelHarness tools() {
    return new ToolPanelHarness(
        new RecordedServe(TestEngine.projectRoot().resolve("fixtures/test-extension/recordings")));
  }

  private static ToolSession.HostDraft beginDrawing(ToolSession session, List<List<Point>> writes) {
    var draft =
        new ToolSession.HostDraft(
            "Draw outline",
            "Place points",
            false,
            new ToolClient.Sequence(1, 4, false),
            List.of(),
            (points, done) -> {
              writes.add(points);
              done.accept(null);
            });
    session.beginDrawing(draft);
    session.addCell(CORNER);
    assertEquals(List.of(CORNER), session.drawing());
    return draft;
  }

  private static void assertDrawingOpen(
      ToolPanelHarness ui, ToolSession.HostDraft draft, List<List<Point>> writes) {
    assertSame(draft, ui.panel.session().hostDraft());
    assertEquals(List.of(CORNER), ui.panel.session().drawing());
    assertTrue(writes.isEmpty());
  }

  private static JComponent preview(View3dPane view, ViewMode mode) {
    return preview(view, mode, SAMPLE);
  }

  private static JComponent preview(View3dPane view, ViewMode mode, String element) {
    view.setSize(800, 580);
    view.setMode(mode);
    view.elementPickSource(() -> List.of(element), ray -> Optional.empty());
    if (mode == ViewMode.PLAN) view.useSlices(sampleSlice(element));
    layout(view);
    return mode == ViewMode.SCENE ? view : view.sliceView();
  }

  private static SliceSource sampleSlice(String element) {
    return new SliceSource() {
      @Override
      public Slice slice(Plane plane, int at, int limit) {
        int layer = plane == Plane.LAYER ? 0 : 4;
        if (at != layer) return new Slice(List.of(), false);
        return new Slice(
            List.of(
                new CellRun(4, 0, 4, 1, CellRun.Kind.WRITE, List.of(element), "minecraft:stone")),
            false);
      }

      @Override
      public Optional<Extent> extent() {
        return Optional.of(new Extent(4, 0, 4, 4, 0, 4));
      }

      @Override
      public int nearest(Plane plane, int midpoint) {
        return plane == Plane.LAYER ? 0 : 4;
      }

      @Override
      public void onChange(Runnable listener) {}
    };
  }

  private static void layout(Component component) {
    component.doLayout();
    if (component instanceof Container container)
      for (var child : container.getComponents()) layout(child);
  }

  private static Component banner(View3dPane view) {
    var banner = ExtensionUiFixture.named(view, "elementPickBanner");
    assertNotNull(banner);
    return banner;
  }

  private static final class Focus extends DefaultKeyboardFocusManager implements AutoCloseable {
    private final KeyboardFocusManager previous = getCurrentKeyboardFocusManager();

    Focus() {
      setCurrentKeyboardFocusManager(this);
    }

    void press(JComponent source, int code) {
      setGlobalFocusOwner(source);
      var event = new KeyEvent(source, KeyEvent.KEY_PRESSED, 0, 0, code, KeyEvent.CHAR_UNDEFINED);
      var dispatchers = getKeyEventDispatchers();
      if (dispatchers == null
          || dispatchers.stream().noneMatch(dispatcher -> dispatcher.dispatchKeyEvent(event))) {
        redispatchEvent(source, event);
      }
    }

    @Override
    public void close() {
      setGlobalFocusOwner(null);
      setCurrentKeyboardFocusManager(previous);
    }
  }
}
