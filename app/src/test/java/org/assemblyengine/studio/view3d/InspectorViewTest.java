package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.DefaultKeyboardFocusManager;
import java.awt.KeyboardFocusManager;
import java.awt.event.FocusEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import javax.swing.AbstractButton;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Retained;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

public class InspectorViewTest {
  private static final ElementShapes.ShapeId PAD = new ElementShapes.ShapeId("pads", 0, "box");
  private static final int WIDTH = 420;
  private static final int HEIGHT = 350;

  /// Builds and focuses a real grip while exercising the view's palette-only bindings.
  public static void assertGripSurfaceBuildsWithoutAKey() {
    try (var focus = new Focus();
        var fixture = new Fixture()) {
      fixture.selectPad(ViewMode.ELEVATION);
      var view = fixture.pane.sliceView();
      focus.give(view);
      paint(fixture.pane);
      focus.key(view, KeyEvent.VK_TAB, 0);
      assertStatus(
          fixture.pane,
          "Pad 1, bottom north west corner. Arrows move X and Y. Shift Up and Down move Z.");
    }
  }

  @Test
  void openingTopFramesThePadAndItsEnclosingArea() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      try (var fixture = new Fixture()) {
        fixture.openOnPad(ViewMode.PLAN);
        var view = fixture.pane.sliceView();
        var first = view.shapePixel(6, -60, 5);
        var last = view.shapePixel(12, -60, 10);
        assertTrue(view.drawingBounds().contains(first[0], first[1]));
        assertTrue(view.drawingBounds().contains(last[0], last[1]));
        var enclosing = view.shapePixel(20, -60, 18);
        var inset = view.drawingBounds();
        inset.grow(-StudioTheme.px("space-8"), -StudioTheme.px("space-8"));
        assertTrue(inset.contains(first[0], first[1]));
        assertTrue(inset.contains(enclosing[0], enclosing[1]));
      }
    });
  }

  @Test
  void sideFramesTheCurrentShapeAndAnArrowMovesTheSameUpperGripAfterARefresh() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      try (var focus = new Focus();
          var fixture = new Fixture()) {
        fixture.selectPad(ViewMode.ELEVATION);
        var view = fixture.pane.sliceView();
        focus.give(view);
        layout(fixture.pane);
        var top = view.shapePixel(6, -58, 5);
        var other = view.shapePixel(12, -64, 5);
        var enclosing = view.shapePixel(20, -70, 5);
        assertTrue(view.drawingBounds().contains(enclosing[0], enclosing[1]));
        assertTrue(view.drawingBounds().contains(top[0], top[1]));
        assertTrue(view.drawingBounds().contains(other[0], other[1]));
        drag(view, top, new double[] {top[0], top[1] - view.cellSize()});
        assertEquals(-58, fixture.box().span().max().y());
        assertSame(view, KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner());
        assertStatus(
            fixture.pane,
            "Pad 1, top north west corner. Arrows move X and Y. Shift Up and Down move Z.");
        focus.key(view, KeyEvent.VK_UP, 0);
        assertEquals(-57, fixture.box().span().max().y());
        assertEquals(-64, fixture.box().span().min().y());
        assertEquals(2, fixture.printed.size());
      }
    });
  }

  @Test
  void outlineClickRevealsEvenAnAlreadyCurrentRowAndTabEntersItsFirstGrip() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      try (var focus = new Focus();
          var fixture = new Fixture()) {
        fixture.openOnPad(ViewMode.ELEVATION);
        var view = fixture.pane.sliceView();
        focus.give(view);
        paint(fixture.pane);
        var revealed = new ArrayList<ElementShapes.ShapeId>();
        fixture.shapes.listen((model, source) -> {
          if (source == ElementShapes.SelectionOrigin.CANVAS)
            revealed.add(model.current().orElseThrow());
        });
        var stroke = view.shapePixel(12, -62.5, 5);
        click(view, stroke);
        assertEquals(List.of(PAD), revealed);
        assertSame(view, KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner());
        assertFloatingHint(fixture.pane);
        focus.key(view, KeyEvent.VK_TAB, 0);
        assertFalse(gripArea(fixture.pane, "previewGripHint").isVisible());
        assertStatus(
            fixture.pane,
            "Pad 1, bottom north west corner. Arrows move X and Y. Shift Up and Down move Z.");
      }
    });
  }

  private static BufferedImage paintedAlone(Component hint, Color background) {
    var alone = new BufferedImage(hint.getWidth(), hint.getHeight(), BufferedImage.TYPE_INT_RGB);
    var g = alone.createGraphics();
    g.setColor(background);
    g.fillRect(0, 0, alone.getWidth(), alone.getHeight());
    hint.paint(g);
    g.dispose();
    return alone;
  }

  /// The grip hint floats over the scene, so the selection's outline and grips stop at its edge
  /// rather than crossing its text.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void theGripHintPaintsAboveTheSelectedOutline(Theme theme) throws Exception {
    var opened = new java.util.concurrent.atomic.AtomicReference<Fixture>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      var fixture = new Fixture();
      fixture.openOnPad(ViewMode.SCENE);
      fixture.pane.moveTo(new Camera(9, -58, 7, Math.toRadians(145), Math.toRadians(5), 9));
      layout(fixture.pane);
      opened.set(fixture);
    });
    var fixture = opened.get();
    try {
      View3dPaneTest.awaitCurrentSceneFrame(fixture.pane);
      SwingUtilities.invokeAndWait(() -> {
        layout(fixture.pane);
        var hint = gripArea(fixture.pane, "previewGripHint");
        assertTrue(hint.isVisible() && hint.getWidth() > 0, "the grip hint shows");
        BufferedImage image;
        try {
          image = capture(fixture.pane, "grip-hint-over-outline", theme);
        } catch (Exception failure) {
          throw new AssertionError(failure);
        }
        var bounds =
            SwingUtilities.convertRectangle(hint.getParent(), hint.getBounds(), fixture.pane);
        // The hint is a pill whose rounded corners let the scene through. Wherever the pill covers
        // the scene fully, which is where it paints the same over black and over white, the pane
        // must show exactly what the hint paints alone.
        var overBlack = paintedAlone(hint, Color.BLACK);
        var overWhite = paintedAlone(hint, Color.WHITE);
        int covered = 0;
        int differing = 0;
        for (int y = 0; y < bounds.height; y++)
          for (int x = 0; x < bounds.width; x++) {
            if (overBlack.getRGB(x, y) != overWhite.getRGB(x, y)) continue;
            covered++;
            if (overBlack.getRGB(x, y) != image.getRGB(bounds.x + x, bounds.y + y)) differing++;
          }
        assertTrue(
            covered > bounds.width * bounds.height * 9 / 10,
            "the pill covers nearly all of its bounds");
        assertEquals(0, differing, "pixels of the outline or grips painted over the hint");
      });
    } finally {
      SwingUtilities.invokeAndWait(fixture::close);
    }
  }

  @ParameterizedTest
  @EnumSource(
      value = ViewMode.class,
      names = {"PLAN", "ELEVATION", "SCENE"})
  void insideTheOutlineAndNearItsStrokeKeepTheSelection(ViewMode mode) throws Exception {
    var opened = new java.util.concurrent.atomic.AtomicReference<Fixture>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var fixture = new Fixture();
      fixture.openOnPad(mode);
      opened.set(fixture);
    });
    var fixture = opened.get();
    try {
      if (mode == ViewMode.SCENE) View3dPaneTest.awaitCurrentSceneFrame(fixture.pane);
      SwingUtilities.invokeAndWait(() -> {
        paint(fixture.pane);
        var picked = new ArrayList<String>();
        fixture.pane.onElementPick(picked::add);
        fixture.pane.onScenePick(
            (ray, keepSelection) -> picked.add(keepSelection ? "earthwork_1" : null));
        var view = fixture.pane.sliceView();
        var canvas = mode == ViewMode.SCENE ? fixture.pane : view;
        if (mode == ViewMode.SCENE) {
          // The second outline shares a corner with the pad; lower down there are no grips.
          var at = HandleLayerTest.pixel(fixture.pane, 11.8, -67.2, 12.3);
          click(canvas, new double[] {at[0], at[1]});
        } else {
          click(canvas, view.shapePixel(8.2, -62.4, 7.3));
        }
        if (mode == ViewMode.SCENE) assertEquals(List.of("earthwork_1"), picked);
        else assertTrue(picked.isEmpty(), "a blank spot inside the box must not deselect it");
        assertEquals(PAD, fixture.shapes.current().orElseThrow());
        if (mode != ViewMode.SCENE) {
          var stroke = view.shapePixel(12, -62.4, 8.3);
          click(canvas, new double[] {stroke[0] + StudioTheme.px("space-4"), stroke[1]});
          assertTrue(picked.isEmpty(), "a few pixels outside the stroke must not deselect");
          assertEquals(PAD, fixture.shapes.current().orElseThrow());
        }

        // Empty space away from both boxes can still change the selection.
        var away =
            mode == ViewMode.SCENE
                ? new double[] {canvas.getWidth() - 12.0, canvas.getHeight() / 2.0}
                : new double[] {
                  view.drawingBounds().getMinX() + 10.0, view.drawingBounds().getCenterY()
                };
        click(canvas, away);
        assertFalse(picked.isEmpty(), "clicking away should reach world selection");
        assertNull(picked.getLast());
      });
    } finally {
      SwingUtilities.invokeAndWait(fixture::close);
    }
  }

  @Test
  void focusGripsCanJumpFromAHiddenSliceToTheFirstGrip() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      try (var focus = new Focus();
          var fixture = new Fixture()) {
        fixture.selectPad(ViewMode.PLAN);
        var view = fixture.pane.sliceView();
        view.setLayerY(-70);
        focus.give(new JTextArea("Inspector field"));
        layout(fixture.pane);
        fixture.pane.focusFirstGrip();
        focus.give(view); // The test has no native window to honor requestFocusInWindow.
        focus.redispatchEvent(view, new FocusEvent(view, FocusEvent.FOCUS_GAINED));
        layout(fixture.pane);
        assertEquals(-64, view.layerY());
        assertStatus(
            fixture.pane,
            "Pad 1, bottom north west corner. Arrows move X and Z. Shift Up and Down move Y.");
      }
    });
  }

  @Test
  void eachModeGivesTheFocusedGripNameAndMovementKeysInTheLaidOutStatus() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      try (var focus = new Focus();
          var fixture = new Fixture()) {
        for (var mode : List.of(ViewMode.PLAN, ViewMode.ELEVATION, ViewMode.SCENE)) {
          fixture.selectPad(mode);
          var target = mode == ViewMode.SCENE ? fixture.pane : fixture.pane.sliceView();
          focus.give(target);
          fixture.reload();
          layout(fixture.pane);
          String axes =
              mode == ViewMode.ELEVATION
                  ? "Arrows move X and Y. Shift Up and Down move Z."
                  : "Arrows move X and Z. Shift Up and Down move Y.";
          assertStatus(
              fixture.pane,
              "Pad 1, "
                  + (mode == ViewMode.PLAN ? "top" : "bottom")
                  + " north west corner. "
                  + axes);
        }
      }
    });
  }

  @Test
  void modeChangesKeepAChosenGripOnlyWhileItsProjectionShowsIt() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      try (var focus = new Focus();
          var fixture = new Fixture()) {
        fixture.selectPad(ViewMode.ELEVATION);
        fixture.selectPad(ViewMode.PLAN);
        var pane = fixture.pane;
        var slice = pane.sliceView();
        focus.give(slice);
        pane.focusFirstGrip();
        assertStatus(
            pane, "Pad 1, top north west corner. Arrows move X and Z. Shift Up and Down move Y.");

        fixture.selectPad(ViewMode.ELEVATION);
        assertStatus(
            pane, "Pad 1, top north west corner. Arrows move X and Y. Shift Up and Down move Z.");

        fixture.selectPad(ViewMode.SCENE);
        focus.give(pane);
        focus.redispatchEvent(slice, new FocusEvent(slice, FocusEvent.FOCUS_LOST, false, pane));
        focus.redispatchEvent(pane, new FocusEvent(pane, FocusEvent.FOCUS_GAINED, false, slice));
        layout(pane);
        assertStatus(
            pane, "Pad 1, top north west corner. Arrows move X and Z. Shift Up and Down move Y.");

        fixture.selectPad(ViewMode.PLAN);
        focus.give(slice);
        var southEast = slice.shapePixel(12, -58, 10);
        mouse(slice, MouseEvent.MOUSE_PRESSED, southEast[0], southEast[1]);
        mouse(slice, MouseEvent.MOUSE_RELEASED, southEast[0], southEast[1]);
        assertStatus(
            pane, "Pad 1, top south east corner. Arrows move X and Z. Shift Up and Down move Y.");

        fixture.selectPad(ViewMode.ELEVATION);
        assertFalse(statusArea(pane).isVisible());
        focus.key(slice, KeyEvent.VK_RIGHT, 0);
        assertTrue(fixture.printed.isEmpty());
      }
    });
  }

  @Test
  void planeDragAndLevelNudgesPrintOnlyTheLevel() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      try (var focus = new Focus();
          var fixture = new Fixture()) {
        fixture.selectPad(ViewMode.ELEVATION);
        var view = fixture.pane.sliceView();
        focus.give(view);
        layout(fixture.pane);
        var original = fixture.box();
        var at = view.shapePixel(9, -60, 7.5);
        drag(view, at, new double[] {at[0], at[1] - view.cellSize()});
        assertEquals(new MemberValue.IntegerValue(-59), fixture.level());
        assertStatus(fixture.pane, "Pad 1, Pad level -59. Up and Down move Y.");
        focus.key(view, KeyEvent.VK_DOWN, 0);
        assertEquals(new MemberValue.IntegerValue(-60), fixture.level());
        assertEquals(original, fixture.box());

        fixture.selectPad(ViewMode.PLAN);
        focus.give(view);
        fixture.reload();
        layout(fixture.pane);
        // Selecting the box address leaves the canvas unarmed. Tab enters the eight box grips
        // and then the level.
        focus.key(view, KeyEvent.VK_RIGHT, 0);
        assertEquals(2, fixture.printed.size());
        for (int i = 0; i < 9; i++) focus.key(view, KeyEvent.VK_TAB, 0);
        assertStatus(fixture.pane, "Pad 1, Pad level -60. Shift Up and Down move Y.");
        focus.key(view, KeyEvent.VK_UP, 0);
        assertEquals(2, fixture.printed.size());
        focus.key(view, KeyEvent.VK_UP, KeyEvent.SHIFT_DOWN_MASK);
        assertEquals(new MemberValue.IntegerValue(-59), fixture.level());
        assertEquals(original, fixture.box());
        assertEquals(3, fixture.printed.size());

        fixture.selectPad(ViewMode.SCENE);
        focus.give(fixture.pane);
        layout(fixture.pane);
        var from = HandleLayerTest.pixel(fixture.pane, 9, -59, 7.5);
        var to = HandleLayerTest.pixel(fixture.pane, 9, -58, 7.5);
        mouse(fixture.pane, MouseEvent.MOUSE_PRESSED, from[0], from[1]);
        mouse(fixture.pane, MouseEvent.MOUSE_RELEASED, to[0], to[1]);
        assertEquals(new MemberValue.IntegerValue(-58), fixture.level());
        focus.key(fixture.pane, KeyEvent.VK_DOWN, 0);
        assertEquals(new MemberValue.IntegerValue(-59), fixture.level());
        assertEquals(original, fixture.box());
        assertEquals(5, fixture.printed.size());
      }
    });
  }

  @Test
  void anElementLevelUsesTheCurrentFootprintWithoutReplacingItsGeometryMember() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var shapes = new ElementShapes();
      var withCrest = withCrestLevel(fixtureMembers());
      shapes.rebuild(
          withCrest,
          null,
          org.assemblyengine.studio.forms.MemberPresentation.from(withCrest)::levelFields);
      var level = shapes.levelsFor(PAD).getFirst();
      assertEquals(new ElementShapes.LevelId("crest", -1, null), level.id());
      assertEquals(
          new MemberValue.NumberValue("3/2"),
          shapes.withLevel(
              level.id(), ElementShapes.Level.shifted(level.value().orElseThrow(), 1)));
    });
  }

  @Test
  void editWithKeysFindsTheOnlyEditableLevelOutsideTheSlice() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      try (var focus = new Focus();
          var fixture = new Fixture()) {
        fixture.handles.show(
            fixture.target, withCrestLevel(fixture.reply), false, Set.of("areas", "pads"));
        fixture.selectPad(ViewMode.ELEVATION);
        var slice = fixture.pane.sliceView();
        slice.setSectionZ(4);
        assertEquals(0, fixture.handles.accessibleHandleCount());
        assertNull(fixture.pane.previewGripUnavailable());
        focus.give(slice);
        fixture.pane.focusFirstGrip();
        assertEquals(5, slice.sectionZ());
        assertEquals(1, fixture.handles.accessibleHandleCount());
        assertTrue(
            fixture.handles.accessibleHandleFocused(fixture.handles.accessibleHandleIndex(0)));
      }
    });
  }

  private static WorkspaceClient.Members withCrestLevel(WorkspaceClient.Members reply) {
    var scalar =
        new Member(
            "crest",
            MemberType.NUMBER,
            false,
            List.of(),
            List.of(),
            Optional.of(
                new Member.Written(
                    new MemberValue.NumberValue("1/2"),
                    reply.members().getFirst().written().orElseThrow().range())));
    return new WorkspaceClient.Members(
        reply.retained(),
        reply.element(),
        List.of(reply.members().getFirst(), reply.members().getLast(), scalar),
        reply.solved(),
        Map.of("crest", facts("Crest level", "y", Map.of())),
        reply.groups());
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void lastSolveLegendMakesRoomForTheCurrentCornerInSide(Theme theme) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      try (var fixture = new Fixture()) {
        fixture.openOnPad(ViewMode.ELEVATION);
        var view = fixture.pane.sliceView();
        var drawing = view.drawingBounds();
        var corner = view.shapePixel(12, -64, 5);
        double dx = drawing.getMaxX() - 70 - corner[0];
        double dy = drawing.getMaxY() - 35 - corner[1];
        double x = drawing.getX() + 10, y = drawing.getY() + 10;
        drag(view, new double[] {x, y}, new double[] {x + dx, y + dy});
        layout(fixture.pane);
        corner = view.shapePixel(12, -64, 5);
        var before = paint(fixture.pane);
        showLastSolveLegend(fixture.pane);
        layout(fixture.pane);
        var image = capture(fixture.pane, "last-solve-legend-side", theme);
        var grip =
            SwingUtilities.convertPoint(
                view, (int) Math.round(corner[0]), (int) Math.round(corner[1]), fixture.pane);
        assertTrue(drawing.getMaxX() - corner[0] < 80 && drawing.getMaxY() - corner[1] < 40);
        for (int dyGrip = -5; dyGrip <= 5; dyGrip++)
          for (int dxGrip = -5; dxGrip <= 5; dxGrip++)
            assertEquals(
                before.getRGB(grip.x + dxGrip, grip.y + dyGrip),
                image.getRGB(grip.x + dxGrip, grip.y + dyGrip),
                "Legend must not cover the lower right grip");
        var topLeft = SwingUtilities.convertPoint(view, drawing.x, drawing.y, fixture.pane);
        // The legend is a floating card in the hint's surface.
        int panel = StudioTheme.color("surface-raised").getRGB();
        int leftLegendPixels = 0;
        // Either left corner is far from the grip in the lower right.
        for (int py = topLeft.y; py < topLeft.y + drawing.height; py++)
          for (int px = topLeft.x; px < topLeft.x + drawing.width / 2; px++)
            if (before.getRGB(px, py) != panel && image.getRGB(px, py) == panel) leftLegendPixels++;
        assertTrue(leftLegendPixels > 500, "The far side holds the wrapped legend");
      } catch (Exception failure) {
        throw new AssertionError(failure);
      }
    });
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void lastSolveLegendHasAShelfWhenNoCornerIsClear(Theme theme) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      try (var fixture = new Fixture()) {
        fixture.selectPad(ViewMode.ELEVATION);
        var view = fixture.pane.sliceView();
        var midpoint = view.shapePixel(9, -61, 5);
        view.zoomAt(8, (int) midpoint[0], (int) midpoint[1]);
        showLastSolveLegend(fixture.pane);
        paint(fixture.pane);
        layout(fixture.pane);
        var image = capture(fixture.pane, "last-solve-legend-shelf", theme);
        var drawing = SwingUtilities.convertRectangle(view, view.drawingBounds(), fixture.pane);
        int swatch = StudioTheme.color("earth-cut-muted").getRGB();
        int count = 0;
        for (int y = 0; y < image.getHeight(); y++)
          for (int x = 0; x < image.getWidth(); x++)
            if (image.getRGB(x, y) == swatch) {
              assertTrue(y >= drawing.getMaxY(), "Legend is outside the drawing");
              count++;
            }
        assertTrue(count > 0, "Legend and its swatches are visible beside the status");
        assertTrue(statusArea(fixture.pane).getWidth() > WIDTH / 2);
        view.zoomAt(1.0 / 8, (int) midpoint[0], (int) midpoint[1]);
        paint(fixture.pane);
        layout(fixture.pane);
        image = paint(fixture.pane);
        drawing = SwingUtilities.convertRectangle(view, view.drawingBounds(), fixture.pane);
        boolean found = false;
        for (int y = drawing.y; y < drawing.getMaxY() && !found; y++)
          for (int x = drawing.x; x < drawing.getMaxX() && !found; x++)
            found = image.getRGB(x, y) == swatch;
        assertTrue(found, "The key leaves the shelf once the drawing has a clear corner");
      } catch (Exception failure) {
        throw new AssertionError(failure);
      }
    });
  }

  private static void showLastSolveLegend(View3dPane pane) {
    pane.extensionOverlay(
        "earthworks.last-solve",
        new Viewport.Overlay(
            List.of(
                new Viewport.ShadedColumn(
                    new Workspace.Point(7, -61, 5),
                    new Workspace.Point(11, -60, 6),
                    "earth-fill-muted"),
                new Viewport.ShadedColumn(
                    new Workspace.Point(7, -61, 5),
                    new Workspace.Point(8, -60, 6),
                    "earth-cut-muted")),
            List.of(
                new Viewport.LegendEntry("Cut", "earth-cut-muted"),
                new Viewport.LegendEntry("Fill", "earth-fill-muted")),
            "Last solve, before your changes"));
  }

  @Test
  void scopedKeysReachThePreviewAndEscapeClearsOnlyTheCurrentAddress() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      try (var focus = new Focus();
          var fixture = new Fixture()) {
        var ids = new ArrayList<String>();
        fixture.pane.attachActions(
            new ActionContext() {
              public void run(String id) {
                ids.add(id);
              }

              public String commandLine(String id) {
                return null;
              }

              public void status(String message) {}
            });
        fixture.selectPad(ViewMode.PLAN);
        var view = fixture.pane.sliceView();
        focus.give(view);
        var scoped =
            List.of(
                "inspector.redraw",
                "inspector.changeHeight",
                "inspector.pickLevel",
                "inspector.addPoint",
                "inspector.editWithKeys");
        for (var id : scoped) {
          var key = Actions.get(id).keyStroke();
          focus.key(view, key.getKeyCode(), key.getModifiers());
        }
        assertEquals(scoped, ids);
        focus.key(view, KeyEvent.VK_ESCAPE, 0);
        assertTrue(fixture.shapes.current().isEmpty());
        fixture.reload();
        assertTrue(fixture.shapes.current().isEmpty(), "a retained reply keeps element selection");
      }
    });
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void hillsideConditionClosesOnlyApplicablePointPaths(Theme theme) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      try (var fixture = new Fixture()) {
        var original = fixture.reply;
        fixture.pane.setMode(ViewMode.PLAN);
        showPointPath(fixture, landformPath(original, Optional.of("ridge")));
        assertFalse(fixture.shapes.currentShape().orElseThrow().closed(), "A ridge stays open");
        var ridge = paint(fixture.pane);

        // An unwritten shape uses the engine's default hill. Bowl covers an explicit choice.
        showPointPath(fixture, landformPath(original, Optional.empty()));
        assertClosingEdge(fixture, ridge, "hill", theme);
        showPointPath(fixture, landformPath(original, Optional.of("bowl")));
        assertClosingEdge(fixture, ridge, "bowl", theme);
      } catch (Exception failure) {
        throw new AssertionError(failure);
      }
    });
  }

  private static WorkspaceClient.Members landformPath(
      WorkspaceClient.Members original, Optional<String> writtenShape) {
    var range = original.members().getFirst().written().orElseThrow().range();
    var points =
        new Member(
            "points",
            MemberType.POSITIONS,
            true,
            List.of(),
            List.of(),
            Optional.of(
                new Member.Written(
                    new MemberValue.PositionsValue(
                        List.of(
                            new Point(6, -60, 5), new Point(16, -60, 5), new Point(16, -60, 13))),
                    range)));
    var shape =
        new Member(
            "shape",
            MemberType.CHOICE,
            false,
            List.of("hill", "ridge", "bowl"),
            List.of(),
            writtenShape.map(word -> new Member.Written(new MemberValue.TextValue(word), range)));
    return new WorkspaceClient.Members(
        original.retained(),
        new WorkspaceClient.ElementRef(original.element().name(), "landform", "earthworks"),
        List.of(points, shape),
        Map.of(),
        Map.of(
            "points",
            pointPathFacts(
                Optional.of("Points"),
                Optional.empty(),
                Optional.of(new WorkspaceClient.ChoiceCondition("shape", List.of("hill", "bowl")))),
            "shape",
            pointPathFacts(
                Optional.empty(),
                Optional.of(new MemberValue.TextValue("hill")),
                Optional.empty())),
        List.of());
  }

  private static WorkspaceClient.MemberFacts pointPathFacts(
      Optional<String> label,
      Optional<MemberValue> defaultValue,
      Optional<WorkspaceClient.ChoiceCondition> closedWhen) {
    return new WorkspaceClient.MemberFacts(
        label,
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        defaultValue,
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        List.of(),
        Map.of(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        closedWhen,
        false);
  }

  private static void showPointPath(Fixture fixture, WorkspaceClient.Members landform) {
    fixture.shapes.clear();
    fixture.reply = landform;
    fixture.reload();
    var slice = fixture.pane.sliceView();
    slice.setLayerY(-60);
    slice.fitBounds(new LanguageServer.Box(6, -60, 5, 16, -60, 13));
    layout(fixture.pane);
  }

  private static void assertClosingEdge(
      Fixture fixture, BufferedImage open, String form, Theme theme) throws Exception {
    assertTrue(fixture.shapes.currentShape().orElseThrow().closed(), form + " closes the path");
    var closed = capture(fixture.pane, "closed-" + form + "-outline", theme);
    var slice = fixture.pane.sliceView();
    // Sample the midpoint of the closing segment, away from the shared corners and other edges.
    var edge = slice.shapePixel(11.5, -60, 9.5);
    var pixel = SwingUtilities.convertPoint(slice, (int) edge[0], (int) edge[1], fixture.pane);
    boolean changed = false;
    for (int y = pixel.y - 3; y <= pixel.y + 3; y++)
      for (int x = pixel.x - 3; x <= pixel.x + 3; x++)
        changed |= open.getRGB(x, y) != closed.getRGB(x, y);
    assertTrue(changed, "The closing edge is visible for " + form);
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void footprintAppearsAboveItsWrittenBoxAndOnlyMovesInXAndZ(Theme theme) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      try (var fixture = new Fixture()) {
        var original = fixture.reply;
        var pads =
            facts(
                "Pads",
                null,
                Map.of(
                    "box", facts("Box", null, Map.of(), true),
                    "level", facts("Pad level", "y", Map.of())));
        fixture.reply =
            new WorkspaceClient.Members(
                original.retained(),
                original.element(),
                original.members(),
                original.solved(),
                Map.of("pads", pads),
                original.groups());
        fixture.pane.siteBounds(new Span(new Point(-70, -110, -50), new Point(90, -2, 70)));
        fixture.reload();
        for (var mode : List.of(ViewMode.PLAN, ViewMode.ELEVATION, ViewMode.SCENE)) {
          fixture.selectPad(mode);
          var model = new TypedHandles(fixture.shapes, false);
          assertEquals(8, model.handles().size());
          assertTrue(model.handles().stream().noneMatch(grip -> (grip.axes() & 2) != 0));
          assertEquals(-60.0, model.position(model.handles().getFirst())[1]);
          if (mode == ViewMode.PLAN) {
            fixture.pane.sliceView().setLayerY(-2);
            assertTrue(fixture.pane.sliceView().hasOutlineInSlice());
            fixture
                .pane
                .sliceView()
                .fitBounds(
                    new org.assemblyengine.studio.lsp.LanguageServer.Box(6, -2, 5, 14, -2, 11));
          }
          layout(fixture.pane);
          capture(
              fixture.pane, "footprint-" + mode.name().toLowerCase(java.util.Locale.ROOT), theme);
        }
      } catch (Exception failure) {
        throw new AssertionError(failure);
      }
    });
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void levelsRecoveryAndFocusedGripPaintAtDockedWidth(Theme theme) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      try (var focus = new Focus();
          var fixture = new Fixture()) {
        for (var mode : List.of(ViewMode.ELEVATION, ViewMode.SCENE, ViewMode.PLAN)) {
          fixture.selectPad(mode);
          layout(fixture.pane);
          assertFloatingHint(fixture.pane);
          var image =
              capture(
                  fixture.pane,
                  "pad-level-" + mode.name().toLowerCase(java.util.Locale.ROOT),
                  theme);
          int ink = StudioTheme.color("cad-selection").getRGB();
          boolean hasLevelInk = false;
          for (int y = 65; y < image.getHeight() - 50 && !hasLevelInk; y++)
            for (int x = 65; x < image.getWidth() - 30 && !hasLevelInk; x++)
              hasLevelInk = image.getRGB(x, y) == ink;
          assertTrue(hasLevelInk, mode + " paints the level using the Y axis token");
        }
        fixture.selectPad(ViewMode.ELEVATION);
        var view = fixture.pane.sliceView();
        focus.give(view);
        fixture.reload();
        layout(fixture.pane);
        assertStatus(
            fixture.pane,
            "Pad 1, bottom north west corner. Arrows move X and Y. Shift Up and Down move Z.");
        capture(fixture.pane, "focused-grip", theme);

        fixture.pane.setMode(ViewMode.PLAN);
        showLastSolveLegend(fixture.pane);
        view.setLayerY(-58);
        layout(fixture.pane);
        var nearest = button(fixture.pane, "Show nearest design layer");
        assertNull(
            button(fixture.pane, "Fit design cells"),
            "one recovery action in the empty layer notice");
        assertTrue(nearest.isVisible());
        assertEquals("view.nearest-design-layer", nearest.getClientProperty("studio.actionId"));
        var empty = capture(fixture.pane, "empty-layer", theme);
        assertTrue(visibleLabel(fixture.pane, "No design cells at Y -58."));
        int obsoleteLegend = StudioTheme.color("earth-cut-muted").getRGB();
        for (int y = 0; y < empty.getHeight(); y++)
          for (int x = 0; x < empty.getWidth(); x++)
            assertNotEquals(obsoleteLegend, empty.getRGB(x, y), "No legend on a cut with no marks");
        click(fixture.pane, nearest);
        assertEquals(-60, view.layerY());
        assertFalse(view.visible().isEmpty());

        fixture.pane.setMode(ViewMode.ELEVATION);
        view.setSectionZ(8);
        layout(fixture.pane);
        click(fixture.pane, nearest);
        assertEquals(5, view.sectionZ());
        assertFalse(view.visible().isEmpty());

        fixture.selectPad(ViewMode.PLAN);
        var commands = new ArrayList<String>();
        fixture.pane.attachActions(
            new ActionContext() {
              @Override
              public void run(String id) {
                commands.add(id);
              }

              @Override
              public String commandLine(String id) {
                return null;
              }

              @Override
              public void status(String text) {}
            });
        layout(fixture.pane);
        assertNull(button(fixture.pane, "Solve"), "Solve belongs to the title and Inspector");
        assertTrue(commands.isEmpty());
      } catch (Exception failure) {
        throw new AssertionError(failure);
      }
    });
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void aDesignWithNoCellsAnywhereSaysSoAndOffersNoButton(Theme theme) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      try (var fixture = new Fixture()) {
        fixture.pane.useSlices(
            new SliceSource() {
              @Override
              public Slice slice(Plane plane, int at, int limit) {
                return new Slice(List.of(), false);
              }

              @Override
              public Optional<Extent> extent() {
                return Optional.empty();
              }

              @Override
              public int nearest(Plane plane, int at) {
                return at;
              }

              @Override
              public void onChange(Runnable listener) {}
            });
        // A selected, unsolved shape has an outline but no cells; the rule still applies.
        // The tool strip puts the notice in the preview's own row, as the app does.
        var strip = new javax.swing.JPanel();
        strip.setPreferredSize(new java.awt.Dimension(28, 100));
        fixture.pane.previewTools(strip);
        fixture.selectPad(ViewMode.PLAN);
        layout(fixture.pane);
        // The engine says the shape has not been solved, so the sentence asks for a solve
        // instead of telling the builder to draw what is already drawn.
        fixture.pane.designFacts(
            new org.assemblyengine.studio.lsp.DesignState.Facts(
                org.assemblyengine.studio.lsp.DesignState.Engine.READY,
                0,
                0,
                0,
                0,
                1,
                false,
                false,
                java.util.Optional.empty(),
                org.assemblyengine.studio.lsp.DesignState.Cells.NONE,
                false,
                null,
                true));
        for (var mode : List.of(ViewMode.PLAN, ViewMode.ELEVATION)) {
          fixture.selectPad(mode);
          layout(fixture.pane);
          assertTrue(visibleLabel(fixture.pane, "Solve to make cells."), mode.name());
          for (var label : List.of("Show nearest design layer", "Fit design cells")) {
            var button = button(fixture.pane, label);
            assertTrue(button == null || !button.isVisible(), label);
          }
        }
        capture(fixture.pane, "empty-everywhere", theme);
      } catch (Exception failure) {
        throw new AssertionError(failure);
      }
    });
  }

  static void layout(Component done) {
    done.doLayout();
    if (done instanceof Container container)
      for (var child : container.getComponents()) layout(child);
  }

  static void mouse(Container root, int id, double px, double py) {
    int x = (int) Math.round(px), y = (int) Math.round(py);
    var deepest = SwingUtilities.getDeepestComponentAt(root, x, y);
    assertNotNull(deepest, "No component at " + x + ", " + y);
    var at = SwingUtilities.convertPoint(root, x, y, deepest);
    boolean motion = id == MouseEvent.MOUSE_MOVED || id == MouseEvent.MOUSE_DRAGGED;
    int modifiers =
        id == MouseEvent.MOUSE_DRAGGED || id == MouseEvent.MOUSE_PRESSED
            ? MouseEvent.BUTTON1_DOWN_MASK
            : 0;
    deepest.dispatchEvent(
        new MouseEvent(
            deepest,
            id,
            0,
            modifiers,
            at.x,
            at.y,
            motion ? 0 : 1,
            false,
            motion ? MouseEvent.NOBUTTON : MouseEvent.BUTTON1));
  }

  private static void click(Container root, double[] at) {
    for (int id :
        List.of(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED, MouseEvent.MOUSE_CLICKED))
      mouse(root, id, at[0], at[1]);
  }

  private static void drag(Container view, double[] from, double[] to) {
    mouse(view, MouseEvent.MOUSE_PRESSED, from[0], from[1]);
    mouse(view, MouseEvent.MOUSE_DRAGGED, to[0], to[1]);
    mouse(view, MouseEvent.MOUSE_RELEASED, to[0], to[1]);
  }

  private static void click(Container root, AbstractButton target) {
    assertTrue(target.isVisible(), target.getText());
    assertTrue(target.getWidth() > 0 && target.getHeight() > 0, target.getText());
    var at =
        SwingUtilities.convertPoint(target, target.getWidth() / 2, target.getHeight() / 2, root);
    for (int id :
        List.of(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED, MouseEvent.MOUSE_CLICKED))
      mouse(root, id, at.x, at.y);
  }

  private static AbstractButton button(Container root, String text) {
    for (var child : root.getComponents()) {
      if (child instanceof AbstractButton candidate && text.equals(candidate.getText()))
        return candidate;
      if (child instanceof Container container) {
        var found = button(container, text);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static boolean visibleLabel(Container root, String text) {
    for (var child : root.getComponents()) {
      if (!child.isVisible()) continue;
      if (child instanceof javax.swing.JLabel label && text.equals(label.getText())) return true;
      if (child instanceof Container nested && visibleLabel(nested, text)) return true;
    }
    return false;
  }

  private static void assertStatus(View3dPane pane, String expected) {
    var status = statusArea(pane);
    assertNotNull(status);
    assertTrue(status.isVisible());
    assertTrue(status.getWidth() > 280, "laid out status width");
    assertEquals(expected, status.getText());
    assertEquals(expected, status.getAccessibleContext().getAccessibleName());
  }

  private static void assertFloatingHint(View3dPane pane) {
    var hint = gripArea(pane, "previewGripHint");
    assertNotNull(hint);
    assertTrue(hint.isVisible());
    assertTrue(hint.getWidth() > 0 && hint.getHeight() > 0);
    assertInstanceOf(javax.swing.JLayeredPane.class, hint.getParent());
    assertEquals("Drag a grip, or press Tab to edit with keys", hint.getText());
    assertFalse(statusArea(pane).isVisible(), "The tip never occupies the footer");
    assertFalse(pane.readoutText().contains(hint.getText()), "The footer does not repeat the tip");
  }

  private static JTextArea statusArea(Container root) {
    return gripArea(root, "previewGripStatus");
  }

  private static JTextArea gripArea(Container root, String name) {
    for (var child : root.getComponents()) {
      if (child instanceof JTextArea area && name.equals(area.getName())) return area;
      if (child instanceof Container container) {
        var found = gripArea(container, name);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static java.awt.image.BufferedImage capture(View3dPane pane, String name, Theme theme)
      throws Exception {
    var image = paint(pane);
    View3dPaneTest.write(image, "inspector-view-" + name + "-" + theme.id());
    return image;
  }

  private static java.awt.image.BufferedImage paint(View3dPane pane) {
    var image =
        new java.awt.image.BufferedImage(
            pane.getWidth(), pane.getHeight(), java.awt.image.BufferedImage.TYPE_INT_RGB);
    var graphics = image.createGraphics();
    pane.paint(graphics);
    graphics.dispose();
    return image;
  }

  static SliceSource cells() {
    return new SliceSource() {
      @Override
      public Slice slice(Plane plane, int at, int limit) {
        return new Slice(
            (plane == Plane.LAYER ? at == -60 : at == 5)
                ? List.of(
                    new CellRun(6, -60, 5, 6, CellRun.Kind.WRITE, List.of("earthwork_1"), "stone"))
                : List.of(),
            false);
      }

      @Override
      public Optional<Extent> extent() {
        return Optional.of(new Extent(-70, -110, -50, 90, -58, 70));
      }

      @Override
      public int nearest(Plane plane, int at) {
        return plane == Plane.LAYER ? -60 : 5;
      }

      @Override
      public void onChange(Runnable listener) {}
    };
  }

  private static WorkspaceClient.MemberFacts facts(
      String label, String coordinate, Map<String, WorkspaceClient.MemberFacts> fields) {
    return facts(label, coordinate, fields, false);
  }

  private static WorkspaceClient.MemberFacts facts(
      String label,
      String coordinate,
      Map<String, WorkspaceClient.MemberFacts> fields,
      boolean footprint) {
    return new WorkspaceClient.MemberFacts(
        Optional.of(label),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        List.of(),
        fields,
        Optional.ofNullable(coordinate),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        footprint);
  }

  private static WorkspaceClient.Members fixtureMembers() {
    var original = DesignOutlineScreenshotTest.earthwork();
    var area = new MemberValue.BoxValue(new Span(new Point(6, -70, 5), new Point(19, -59, 17)));
    var pad = new MemberValue.BoxValue(new Span(new Point(6, -64, 5), new Point(11, -59, 9)));
    return new WorkspaceClient.Members(
        original.retained(),
        original.element(),
        List.of(
            replace(
                original.members().getFirst(),
                new MemberValue.RecordsValue(List.of(Map.of("box", area)))),
            replace(
                original.members().getLast(),
                new MemberValue.RecordsValue(
                    List.of(Map.of("box", pad, "level", new MemberValue.IntegerValue(-60)))))),
        original.solved(),
        Map.of("pads", facts("Pads", null, Map.of("level", facts("Pad level", "y", Map.of())))),
        original.groups());
  }

  private static Member replace(Member member, MemberValue value) {
    return new Member(
        member.name(),
        member.type(),
        member.required(),
        member.words(),
        member.fields(),
        Optional.of(new Member.Written(value, member.written().orElseThrow().range())));
  }

  private static final class Fixture implements AutoCloseable {
    private final View3dPane pane =
        new View3dPane(
            new TestScene(),
            ignored -> {},
            new Camera(10, -63, 9, Math.toRadians(145), Math.toRadians(30), 30));
    private final ElementShapes shapes = new ElementShapes();
    private final WorkspaceClient.ElementTarget target;
    private final HandleLayer handles;
    private final List<MemberValue> printed = new ArrayList<>();
    private WorkspaceClient.Members reply = fixtureMembers();
    private String source = "design";

    Fixture() {
      pane.setSize(WIDTH, HEIGHT);
      layout(pane);
      pane.useSlices(cells());
      target =
          new WorkspaceClient.ElementTarget(
              "ground.ae", reply.members().getFirst().written().orElseThrow().range().start());
      handles = new HandleLayer(pane, shapes, ignored -> source, this::print);
      reload();
    }

    private void print(
        ElementShapes.ShapeId address,
        MemberValue value,
        java.util.function.BooleanSupplier guard,
        java.util.function.Consumer<String> done) {
      assertEquals("pads", address.member());
      assertTrue(guard.getAsBoolean());
      printed.add(value);
      var previous = reply.retained();
      int version = previous.versions().get(target.path()) + 1;
      source = value.toJson().toString();
      reply =
          new WorkspaceClient.Members(
              new Retained(
                  previous.compile() + 1, "pad-" + version, Map.of(target.path(), version), false),
              reply.element(),
              List.of(reply.members().getFirst(), replace(reply.members().getLast(), value)),
              reply.solved(),
              reply.presentation(),
              reply.groups());
      done.accept(null);
      reload();
    }

    /// The pad is current before the view opens, so the view's first frame holds it.
    void openOnPad(ViewMode mode) {
      shapes.select(PAD, this);
      pane.setMode(mode);
      if (mode == ViewMode.PLAN) pane.sliceView().setLayerY(-60);
      if (mode == ViewMode.ELEVATION) pane.sliceView().setSectionZ(5);
      layout(pane);
    }

    void selectPad(ViewMode mode) {
      pane.setMode(mode);
      shapes.select(PAD, this);
      if (mode == ViewMode.PLAN) pane.sliceView().setLayerY(-60);
      if (mode == ViewMode.ELEVATION) pane.sliceView().setSectionZ(5);
      layout(pane);
    }

    void reload() {
      handles.show(target, reply, false);
    }

    private Map<String, MemberValue> row() {
      var written = reply.members().getLast().written().orElseThrow();
      return ((MemberValue.RecordsValue) written.value()).rows().getFirst();
    }

    MemberValue.BoxValue box() {
      return (MemberValue.BoxValue) row().get("box");
    }

    MemberValue level() {
      return row().get("level");
    }

    @Override
    public void close() {
      pane.close();
    }
  }

  private static final class Focus extends DefaultKeyboardFocusManager implements AutoCloseable {
    private final KeyboardFocusManager prior =
        KeyboardFocusManager.getCurrentKeyboardFocusManager();

    Focus() {
      KeyboardFocusManager.setCurrentKeyboardFocusManager(this);
    }

    void give(Component target) {
      setGlobalFocusOwner(target);
    }

    void key(Component target, int key, int modifiers) {
      for (int kind : List.of(KeyEvent.KEY_PRESSED, KeyEvent.KEY_RELEASED))
        redispatchEvent(
            target, new KeyEvent(target, kind, 0, modifiers, key, KeyEvent.CHAR_UNDEFINED));
    }

    @Override
    public void close() {
      setGlobalFocusOwner(null);
      KeyboardFocusManager.setCurrentKeyboardFocusManager(prior);
    }
  }
}
