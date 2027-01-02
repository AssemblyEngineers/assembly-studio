package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.PickMeshes.Box;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// Journey runs 1 and 2: a builder could not read a coordinate or the height of the ground. The
/// status row names the cell under the pointer in 3D, Top and Side, and says when it is a cell of
/// the design. It names no block: that is the engine's to say, and `ae serve` cannot yet.
class PointerReadoutTest {
  private static final int GREEN = 0x4f9a3a;
  private static final int GRAY = 0x8a8a8a;

  /// Eight by eight of ground at level 0 with one block standing on it at 5, 1, 3.
  private static List<TileMesh> ground() {
    var boxes = new ArrayList<Box>();
    for (int x = 0; x < 8; x++) for (int z = 0; z < 8; z++) boxes.add(Box.block(x, 0, z, GREEN));
    boxes.add(Box.block(5, 1, 3, GRAY));
    return List.of(PickMeshes.tile("ground", 0, 0, boxes));
  }

  // Aimed at the middle of the top of the standing block, so the middle pixel is over it.
  private static final Camera OVER_THE_BLOCK = new Camera(5.5, 2.0, 3.5, 0.6, 0.8, 14);

  private static void move(View3dPane pane, int id, int x, int y) {
    if (id == MouseEvent.MOUSE_MOVED)
      assertTrue(pane.editBounds().contains(x, y), pane.editBounds().toString());
    dispatchPointer(pane, id, x, y);
  }

  private static void dispatchPointer(View3dPane pane, int id, int x, int y) {
    pane.dispatchEvent(new MouseEvent(pane, id, System.currentTimeMillis(), 0, x, y, 0, false, 0));
  }

  private static Component named(Component root, String name) {
    if (name.equals(root.getName())) return root;
    if (root instanceof Container container)
      for (var child : container.getComponents()) {
        var found = named(child, name);
        if (found != null) return found;
      }
    return null;
  }

  private static void layoutAll(Component component) {
    component.doLayout();
    if (component instanceof Container container)
      for (var child : container.getComponents()) layoutAll(child);
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void pointingAtTheWorldIn3dNamesTheCell(Theme theme) throws Exception {
    var picks = new ArrayList<Ray>();
    var pane = openPickingPane(theme, picks);
    try {
      View3dPaneTest.awaitFrame(pane);
      View3dPaneTest.paint(pane);
      SwingUtilities.invokeAndWait(() -> assertRestedPointerNamesBlock(pane, picks));
      View3dPaneTest.write(View3dPaneTest.paint(pane), "view3d-pointer-cell-" + theme.id());

      SwingUtilities.invokeAndWait(() -> {
        // The default pane is narrow. The coordinates keep their place there.
        pane.setSize(300, 440);
        layoutAll(pane);
        layoutAll(pane);
        assertTrue(named(pane, "previewPointerCoordinates").isVisible());
      });
      // Resizing posts an event. Check the readout on the next EDT turn, after it is dispatched.
      View3dPaneTest.awaitCurrentSceneFrame(pane);
      SwingUtilities.invokeAndWait(() -> assertNarrowPaneNamesBlock(pane, picks));
      View3dPaneTest.write(View3dPaneTest.paint(pane), "view3d-pointer-cell-narrow-" + theme.id());

      SwingUtilities.invokeAndWait(() -> {
        move(pane, MouseEvent.MOUSE_EXITED, 300, 220);
        pane.setSize(800, 520);
        layoutAll(pane);
      });
      View3dPaneTest.awaitCurrentSceneFrame(pane);
      SwingUtilities.invokeAndWait(() -> moveCameraUnderPointedCell(pane, picks));
      View3dPaneTest.awaitCurrentSceneFrame(pane);
      awaitReadout(pane, "Pointer X ");
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(4, picks.size());
        assertTrue(pane.readoutText().startsWith("Pointer X "), pane.readoutText());
        assertReadoutTracksPointerTravel(pane);
        assertReadoutClearsOutsideGround(pane, picks);
      });
    } finally {
      SwingUtilities.invokeAndWait(pane::close);
    }
  }

  private static View3dPane openPickingPane(Theme theme, List<Ray> picks) throws Exception {
    var meshes = ground();
    var pane = new View3dPane[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      var view = new View3dPane(PickMeshes.scene(meshes), text -> {}, OVER_THE_BLOCK);
      view.setSize(800, 520);
      layoutAll(view);
      view.startForTest();
      view.pointerCells(ray -> {
        picks.add(ray);
        var cut = view.cutRegion();
        return cancelled ->
            Optional.ofNullable(WorldCellPick.pick(ray, cut, meshes, cancelled))
                .map(hit -> new View3dPane.Pointed(hit.cell(), null));
      });
      pane[0] = view;
    });
    return pane[0];
  }

  private static void assertRestedPointerNamesBlock(View3dPane pane, List<Ray> picks) {
    assertTrue(pane.readoutText().startsWith("3D X 5.5 Y 2.0 Z 3.5"));
    assertTrue(pane.pointedCell().isEmpty());
    // A pointer crossing the view costs nothing: no pick is made.
    for (int x = 300; x <= 400; x += 10) move(pane, MouseEvent.MOUSE_MOVED, x, 260);
    assertEquals(0, picks.size());
    assertTrue(pane.readoutText().startsWith("3D X 5.5"), pane.readoutText());

    // Once it rests, the cell is found from the faces in memory.
    pane.restPointerForTest();
    assertEquals(1, picks.size());
    assertTrue(pane.readoutText().startsWith("Pointer X 5 Y 1 Z 3"), pane.readoutText());
    // No block is named and nothing is said of the design over the world's own cell.
    assertFalse(pane.readoutText().contains("minecraft:"), pane.readoutText());
    assertFalse(pane.readoutText().contains("Design cell"), pane.readoutText());
    assertEquals(Optional.of(new Point(5, 1, 3)), pane.pointedCell());
    layoutAll(pane);
    assertTrue(named(pane, "previewPointerCoordinates").isVisible());
    assertEquals(
        pane.readoutText(),
        named(pane, "previewPointerCoordinates")
            .getParent()
            .getAccessibleContext()
            .getAccessibleName(),
        "a screen reader hears the same cell");
  }

  private static void assertNarrowPaneNamesBlock(View3dPane pane, List<Ray> picks) {
    // The old position is beyond the narrow pane. Its center still points at the block.
    assertTrue(pane.readoutText().startsWith("3D X "), pane.readoutText());
    pane.restPointerForTest();
    assertEquals(1, picks.size());
    move(pane, MouseEvent.MOUSE_MOVED, 150, 220);
    pane.restPointerForTest();
    assertEquals(2, picks.size());
    assertTrue(pane.readoutText().startsWith("Pointer X 5 Y 1 Z 3"), pane.readoutText());
    layoutAll(pane);
    assertTrue(named(pane, "previewPointerCoordinates").isVisible());
  }

  private static void moveCameraUnderPointedCell(View3dPane pane, List<Ray> picks) {
    move(pane, MouseEvent.MOUSE_MOVED, 400, 260);
    pane.restPointerForTest();
    assertEquals(3, picks.size());
    // The camera moved under a pointer that did not: the cell is stale at once and is
    // found again when the view rests.
    pane.pan(40, 0);
    assertTrue(pane.readoutText().startsWith("3D X "), pane.readoutText());
    pane.restPointerForTest();
    assertEquals(3, picks.size(), "the frame has not caught up to the camera");
  }

  private static void assertReadoutTracksPointerTravel(View3dPane pane) {
    // A pointer that travels is over another cell, so the row stops naming this one
    // before the next rest. A tremble of a few pixels keeps it.
    move(pane, MouseEvent.MOUSE_MOVED, 400, 260);
    pane.restPointerForTest();
    assertTrue(pane.readoutText().startsWith("Pointer X "), pane.readoutText());
    int travel = View3dPane.POINTER_TRAVEL_PIXELS;
    move(pane, MouseEvent.MOUSE_MOVED, 400 + travel, 260 - travel);
    assertTrue(pane.readoutText().startsWith("Pointer X "), pane.readoutText());
    move(pane, MouseEvent.MOUSE_MOVED, 400 + travel + 1, 260);
    assertTrue(pane.readoutText().startsWith("3D X "), pane.readoutText());
    assertTrue(pane.pointedCell().isPresent(), "Copy position keeps the cell");
    pane.restPointerForTest();
    assertTrue(pane.readoutText().startsWith("Pointer X "), pane.readoutText());
    move(pane, MouseEvent.MOUSE_MOVED, 400 + travel + 1, 260 + travel + 1);
    assertTrue(pane.readoutText().startsWith("3D X "), pane.readoutText());
    pane.restPointerForTest();
  }

  private static void assertReadoutClearsOutsideGround(View3dPane pane, List<Ray> picks) {
    int picksBeforeExit = picks.size();
    // Leaving the view ends the readout and keeps the cell for Copy position.
    var last = pane.pointedCell();
    move(pane, MouseEvent.MOUSE_EXITED, 900, 260);
    assertTrue(pane.readoutText().startsWith("3D X "), pane.readoutText());
    assertEquals(last, pane.pointedCell());
    pane.restPointerForTest();
    assertEquals(picksBeforeExit, picks.size(), "nothing is picked for a pointer that has left");

    // A drag moves the camera, so nothing is read under it.
    move(pane, MouseEvent.MOUSE_MOVED, 400, 260);
    pane.restPointerForTest();
    assertTrue(pane.readoutText().startsWith("Pointer X "));
    move(pane, MouseEvent.MOUSE_DRAGGED, 402, 260);
    assertTrue(pane.readoutText().startsWith("3D X "), pane.readoutText());

    // A ray through open sky is checked, but names no cell.
    int picksBeforeSky = picks.size();
    move(pane, MouseEvent.MOUSE_MOVED, 20, 100);
    pane.restPointerForTest();
    assertEquals(picksBeforeSky + 1, picks.size());
    assertTrue(pane.readoutText().startsWith("3D X "), pane.readoutText());

    // The mode bar is inside the pane, but outside the scene that can answer a ray.
    var header = ((BorderLayout) pane.getLayout()).getLayoutComponent(BorderLayout.NORTH);
    int x = header.getX() + header.getWidth() / 2;
    int y = header.getY() + header.getHeight() / 2;
    assertTrue(header.getBounds().contains(x, y));
    assertTrue(pane.contains(x, y));
    assertFalse(pane.editBounds().contains(x, y));
    int picksBeforeControls = picks.size();
    dispatchPointer(pane, MouseEvent.MOUSE_MOVED, x, y);
    pane.restPointerForTest();
    assertEquals(picksBeforeControls, picks.size(), "controls do not start a pick");
    assertTrue(pane.readoutText().startsWith("3D X "), pane.readoutText());
  }

  /// Whether a component is in the pane and neither it nor anything that holds it is hidden.
  private static boolean shows(Component component, Component root) {
    Component at = component;
    for (; at != null && at != root; at = at.getParent()) if (!at.isVisible()) return false;
    return at == root;
  }

  private static java.awt.Rectangle in(Component component, Component root) {
    return SwingUtilities.convertRectangle(component.getParent(), component.getBounds(), root);
  }

  /// A view too wide for its tiles says for as long as it is so that part of the world is not
  /// drawn. The note took the readout's row, and the cell under the pointer was not shown for as
  /// long. The row stays and the note has its own under it.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void aStandingNoteAboutThePreviewLeavesTheReadoutItsRow(Theme theme) throws Exception {
    var meshes = ground();
    var pane = new View3dPane[1];
    String note = "Part of the world snapshot is not drawn in a view this wide. Zoom in to see it.";
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      pane[0] = new View3dPane(PickMeshes.scene(meshes), text -> {}, OVER_THE_BLOCK);
      // The tool strip puts a notice in the readout's own row, as the app does.
      var strip = new javax.swing.JPanel();
      strip.setPreferredSize(new java.awt.Dimension(28, 100));
      pane[0].previewTools(strip);
      pane[0].setSize(800, 520);
      layoutAll(pane[0]);
      pane[0].startForTest();
      pane[0].pointerCells(ray ->
          cancelled ->
              Optional.ofNullable(WorldCellPick.pick(ray, null, meshes, cancelled))
                  .map(hit -> new View3dPane.Pointed(hit.cell(), null)));
    });
    try {
      View3dPaneTest.awaitFrame(pane[0]);
      View3dPaneTest.paint(pane[0]);
      SwingUtilities.invokeAndWait(() -> {
        pane[0].showPreviewProblem(
            "left-out",
            new TileStreamer.PreviewProgress(
                note,
                0,
                0,
                "About 33% of the world snapshot in this view is not drawn.",
                null,
                null));
        move(pane[0], MouseEvent.MOUSE_MOVED, 414, 260);
        pane[0].restPointerForTest();
        pane[0].validate();
        layoutAll(pane[0]);
        layoutAll(pane[0]);
        assertTrue(pane[0].readoutText().startsWith("Pointer X "), pane[0].readoutText());
        var coordinates = named(pane[0], "previewPointerCoordinates");
        var said = named(pane[0], "previewLoadingText");
        assertTrue(shows(coordinates, pane[0]), "the cell under the pointer is shown");
        assertTrue(shows(said, pane[0]), "and so is the note");
        var whole = new java.awt.Rectangle(pane[0].getSize());
        var row = in(coordinates, pane[0]);
        var noteRow = in(said, pane[0]);
        assertFalse(row.isEmpty(), row.toString());
        assertFalse(noteRow.isEmpty(), noteRow.toString());
        assertTrue(whole.contains(row), row + " in " + whole);
        assertTrue(whole.contains(noteRow), noteRow + " in " + whole);
        assertTrue(row.y + row.height <= noteRow.y, row + " over " + noteRow);
        View3dPaneTest.layoutAfresh(pane[0]);
        assertEquals(List.of(), View3dPaneTest.cutShort(pane[0]));

        // Work that passes still takes the row while it is said, as before.
        pane[0].showPreviewProgress(
            new TileStreamer.PreviewProgress("Loading world: 40%", 4, 10, null, null, null));
        assertFalse(shows(coordinates, pane[0]));
        pane[0].showPreviewProgress(null);
        assertTrue(shows(coordinates, pane[0]));

        // When the note is no longer true the row is alone again.
        pane[0].showPreviewProblem("left-out", null);
        assertTrue(shows(coordinates, pane[0]));
        assertFalse(shows(said, pane[0]));
        pane[0].showPreviewProblem(
            "left-out",
            new TileStreamer.PreviewProgress(
                note,
                0,
                0,
                "About 33% of the world snapshot in this view is not drawn.",
                null,
                null));
        View3dPaneTest.layoutAfresh(pane[0]);
      });
      View3dPaneTest.write(View3dPaneTest.paint(pane[0]), "view3d-pointer-left-out-" + theme.id());
    } finally {
      SwingUtilities.invokeAndWait(pane[0]::close);
    }
  }

  /// A pane made another size, or moved to a display of another scale, draws another picture under
  /// a pointer that did not move. The cell the row named is not the one under the pointer any more,
  /// so the row stops naming it, and reads the pointer again if it is still over the view.
  @Test
  void aResizeOrAnotherDisplayEndsTheNamedCellAndReadsAPointerStillInsideAgain() throws Exception {
    var meshes = ground();
    var picks = new CopyOnWriteArrayList<Ray>();
    var pane = new View3dPane[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      pane[0] = new View3dPane(PickMeshes.scene(meshes), text -> {}, OVER_THE_BLOCK);
      pane[0].setSize(800, 520);
      layoutAll(pane[0]);
      pane[0].startForTest();
      pane[0].pointerCells(ray -> {
        picks.add(ray);
        return cancelled ->
            Optional.ofNullable(WorldCellPick.pick(ray, null, meshes, cancelled))
                .map(hit -> new View3dPane.Pointed(hit.cell(), null));
      });
    });
    try {
      View3dPaneTest.awaitFrame(pane[0]);
      SwingUtilities.invokeAndWait(() -> {
        move(pane[0], MouseEvent.MOUSE_MOVED, 400, 260);
        pane[0].restPointerForTest();
        assertTrue(pane[0].readoutText().startsWith("Pointer X 5 Y 1 Z 3"), pane[0].readoutText());
        pane[0].setSize(800, 460);
        layoutAll(pane[0]);
      });
      // The resize is told to the pane after the block that made it.
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(pane[0].readoutText().startsWith("3D X "), pane[0].readoutText());
        assertEquals(Optional.of(new Point(5, 1, 3)), pane[0].pointedCell(), "kept to copy");
      });
      // The pointer is still inside, so it is read again with no move of it, by another ray.
      awaitPicks(picks, 2);
      awaitReadout(pane[0], "Pointer X ");
      assertFalse(
          java.util.Arrays.equals(picks.get(0).direction(), picks.get(1).direction()),
          "the same pixel is another ray in a pane of another height");

      // A display of another scale, as a component tells its listeners of one.
      SwingUtilities.invokeAndWait(() -> {
        var change =
            new java.beans.PropertyChangeEvent(pane[0], "graphicsConfiguration", null, null);
        for (var listener : pane[0].getPropertyChangeListeners("graphicsConfiguration"))
          listener.propertyChange(change);
        assertTrue(pane[0].readoutText().startsWith("3D X "), pane[0].readoutText());
      });
      awaitPicks(picks, 3);
      awaitReadout(pane[0], "Pointer X ");

      // A pane made so short that the pointer is no longer over it reads nothing.
      SwingUtilities.invokeAndWait(() -> {
        move(pane[0], MouseEvent.MOUSE_MOVED, 400, 290);
        pane[0].restPointerForTest();
        assertTrue(pane[0].readoutText().startsWith("Pointer X "), pane[0].readoutText());
        pane[0].setSize(800, 280);
        layoutAll(pane[0]);
      });
      // The rest is ended here and the search made before it returns, so that nothing being read
      // is seen and not waited out: a pointer still taken to be over the pane would be picked.
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(pane[0].readoutText().startsWith("3D X "), pane[0].readoutText());
        int picked = picks.size();
        pane[0].restPointerForTest();
        assertEquals(picked, picks.size(), "no pick is made for a pointer outside the pane");
        assertTrue(pane[0].readoutText().startsWith("3D X "), pane[0].readoutText());
      });
    } finally {
      SwingUtilities.invokeAndWait(pane[0]::close);
    }
  }

  private static void awaitPicks(List<Ray> picks, int count) throws Exception {
    long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
    while (picks.size() < count) {
      assertTrue(System.nanoTime() < deadline, "picks made: " + picks.size());
      Thread.sleep(10);
    }
  }

  private static void awaitReadout(View3dPane pane, String start) throws Exception {
    long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
    var text = new String[1];
    while (true) {
      SwingUtilities.invokeAndWait(() -> text[0] = pane.readoutText());
      if (text[0].startsWith(start)) return;
      assertTrue(System.nanoTime() < deadline, text[0]);
      Thread.sleep(10);
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void aCellOfTheDesignIsNamedAsOneWithItsElement(Theme theme) throws Exception {
    var pane = new View3dPane[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      pane[0] = new View3dPane(PickMeshes.scene(ground()), text -> {}, OVER_THE_BLOCK);
      pane[0].setSize(800, 520);
      layoutAll(pane[0]);
      pane[0].startForTest();
      pane[0].pointerCells(ray ->
          cancelled -> Optional.of(new View3dPane.Pointed(new Point(5, 1, 3), "north-wall")));
    });
    try {
      View3dPaneTest.awaitFrame(pane[0]);
      View3dPaneTest.paint(pane[0]);
      SwingUtilities.invokeAndWait(() -> {
        move(pane[0], MouseEvent.MOUSE_MOVED, 400, 260);
        pane[0].restPointerForTest();
        assertTrue(pane[0].readoutText().startsWith("Pointer X 5 Y 1 Z 3"), pane[0].readoutText());
        assertTrue(
            pane[0].readoutText().contains("Design cell of north-wall"), pane[0].readoutText());
        layoutAll(pane[0]);
        assertTrue(
            pane[0].shownReadoutForTest().contains("Design cell of north-wall"),
            pane[0].shownReadoutForTest());
      });
      View3dPaneTest.write(View3dPaneTest.paint(pane[0]), "view3d-pointer-design-" + theme.id());
    } finally {
      SwingUtilities.invokeAndWait(pane[0]::close);
    }
  }

  /// Far ground is drawn two by two blocks at the height of the highest, so the row gives the
  /// column and says where the height can be read, and Copy position has no cell to copy.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void farGroundGivesXAndZAndNoLevel(Theme theme) throws Exception {
    var answer = new View3dPane.Pointed[] {new View3dPane.Pointed(new Point(7, 2, 9), null)};
    var pane = new View3dPane[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      pane[0] = new View3dPane(PickMeshes.scene(ground()), text -> {}, OVER_THE_BLOCK);
      pane[0].setSize(800, 520);
      layoutAll(pane[0]);
      pane[0].startForTest();
      pane[0].pointerCells(ray -> cancelled -> Optional.of(answer[0]));
    });
    try {
      View3dPaneTest.awaitFrame(pane[0]);
      View3dPaneTest.paint(pane[0]);
      SwingUtilities.invokeAndWait(() -> {
        move(pane[0], MouseEvent.MOUSE_MOVED, 400, 260);
        pane[0].restPointerForTest();
        assertEquals(Optional.of(new Point(7, 2, 9)), pane[0].pointedCell());
        assertEquals(null, pane[0].copyPositionUnavailable());

        answer[0] = new View3dPane.Pointed(new Point(5, 40, 3), null, false);
        move(pane[0], MouseEvent.MOUSE_MOVED, 401, 260);
        pane[0].restPointerForTest();
        assertTrue(pane[0].readoutText().startsWith("Pointer X 5 Z 3"), pane[0].readoutText());
        assertFalse(pane[0].readoutText().contains("40"), pane[0].readoutText());
        assertTrue(
            pane[0].readoutText().contains("Height shows on nearer ground"), pane[0].readoutText());
        layoutAll(pane[0]);
        assertFalse(named(pane[0], "previewPointerY").getParent().isVisible());
        // X and Z stand as close as X and Y did: no space is left where the level was.
        var axes = named(pane[0], "previewPointerY").getParent().getParent();
        var x = axes.getComponent(0);
        var z = axes.getComponent(axes.getComponentCount() - 1);
        int gap = z.getX() - x.getX() - x.getWidth();
        assertEquals(StudioTheme.px("space-4"), gap);
        // The cell pointed at before is not kept behind it: pasting it would be a mistake.
        assertEquals(Optional.empty(), pane[0].pointedCell());
        assertEquals(
            "Point at nearer ground to copy a position. Far ground is drawn without its"
                + " height.",
            pane[0].copyPositionUnavailable());
      });
      View3dPaneTest.write(View3dPaneTest.paint(pane[0]), "view3d-pointer-far-" + theme.id());
      SwingUtilities.invokeAndWait(() -> {
        // The level comes back with the camera's own coordinates and with a nearer cell.
        move(pane[0], MouseEvent.MOUSE_EXITED, 900, 260);
        assertTrue(pane[0].readoutText().startsWith("3D X 5.5 Y 2.0 Z 3.5"));
        assertTrue(named(pane[0], "previewPointerY").getParent().isVisible());
        answer[0] = new View3dPane.Pointed(new Point(7, 2, 9), null);
        move(pane[0], MouseEvent.MOUSE_MOVED, 400, 260);
        pane[0].restPointerForTest();
        assertTrue(pane[0].readoutText().startsWith("Pointer X 7 Y 2 Z 9"));
        assertEquals(Optional.of(new Point(7, 2, 9)), pane[0].pointedCell());
      });
    } finally {
      SwingUtilities.invokeAndWait(pane[0]::close);
    }
  }

  /// A ray that grazes the ground reads the faces of every tile under it. That is a worker's job:
  /// the event thread stays free while it runs, an answer for a pointer that has since moved is
  /// dropped, and only the latest request is answered.
  @Test
  void thePickRunsOnAWorkerAndAnAnswerThePointerHasLeftIsDropped() throws Exception {
    var started = new java.util.concurrent.Semaphore(0);
    var release = new java.util.concurrent.Semaphore(0);
    var threads = new java.util.concurrent.CopyOnWriteArrayList<String>();
    var cancels = new java.util.concurrent.CopyOnWriteArrayList<Boolean>();
    var asked = new java.util.concurrent.atomic.AtomicInteger();
    var pane = new View3dPane[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      pane[0] = new View3dPane(PickMeshes.scene(ground()), text -> {}, OVER_THE_BLOCK);
      pane[0].setSize(800, 520);
      layoutAll(pane[0]);
      pane[0].pointerCells(ray -> {
        int request = asked.incrementAndGet();
        return cancelled -> {
          threads.add(Thread.currentThread().getName());
          started.release();
          // On the event thread the test would wait for itself. It fails below instead.
          if (SwingUtilities.isEventDispatchThread()) return Optional.empty();
          release.acquireUninterruptibly();
          cancels.add(cancelled.getAsBoolean());
          return Optional.of(new View3dPane.Pointed(new Point(request, 1, 3), null));
        };
      });
    });
    try {
      View3dPaneTest.awaitCurrentSceneFrame(pane[0]);
      SwingUtilities.invokeAndWait(() -> move(pane[0], MouseEvent.MOUSE_MOVED, 400, 260));
      // The first pick is running and has not answered. The event thread is not waiting on it.
      assertTrue(
          started.tryAcquire(
              View3dPaneTest.WAIT_MILLIS, java.util.concurrent.TimeUnit.MILLISECONDS));
      assertEquals(List.of("studio-pointer-pick"), threads);
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(pane[0].pointedCell().isEmpty());
        // The pointer moves on while the pick is still reading.
        move(pane[0], MouseEvent.MOUSE_MOVED, 420, 260);
      });
      release.release();
      // The second pick starts once the pointer has rested again, after the first gave up.
      assertTrue(
          started.tryAcquire(
              View3dPaneTest.WAIT_MILLIS, java.util.concurrent.TimeUnit.MILLISECONDS));
      assertEquals(List.of(true), cancels, "the first pick was told to stop");
      SwingUtilities.invokeAndWait(() -> {});
      SwingUtilities.invokeAndWait(
          () -> assertTrue(pane[0].pointedCell().isEmpty(), "its answer is not shown"));
      release.release();
      long deadline = System.currentTimeMillis() + 5_000;
      var seen = new java.util.concurrent.atomic.AtomicReference<Optional<Point>>(Optional.empty());
      while (seen.get().isEmpty() && System.currentTimeMillis() < deadline) {
        Thread.sleep(20);
        SwingUtilities.invokeAndWait(() -> seen.set(pane[0].pointedCell()));
      }
      assertEquals(Optional.of(new Point(2, 1, 3)), seen.get(), "only the latest is answered");
      assertEquals(List.of(true, false), cancels);
      assertEquals(2, asked.get());
    } finally {
      release.release(8);
      SwingUtilities.invokeAndWait(pane[0]::close);
    }
  }

  /// The camera can move under a pointer that does not. A pick made for the view as it was is told
  /// to stop and its answer is not shown.
  @Test
  void aPickMadeBeforeTheCameraMovedIsDropped() throws Exception {
    var started = new java.util.concurrent.Semaphore(0);
    var release = new java.util.concurrent.Semaphore(0);
    var cancels = new java.util.concurrent.CopyOnWriteArrayList<Boolean>();
    var onEventThread = new java.util.concurrent.atomic.AtomicBoolean();
    var pane = new View3dPane[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      pane[0] = new View3dPane(PickMeshes.scene(ground()), text -> {}, OVER_THE_BLOCK);
      pane[0].setSize(800, 520);
      layoutAll(pane[0]);
      pane[0].pointerCells(ray ->
          cancelled -> {
            onEventThread.set(SwingUtilities.isEventDispatchThread());
            started.release();
            // On the event thread the test would wait for itself. It fails below instead.
            if (onEventThread.get()) return Optional.empty();
            release.acquireUninterruptibly();
            cancels.add(cancelled.getAsBoolean());
            return Optional.of(new View3dPane.Pointed(new Point(5, 1, 3), null));
          });
    });
    try {
      View3dPaneTest.awaitCurrentSceneFrame(pane[0]);
      SwingUtilities.invokeAndWait(() -> move(pane[0], MouseEvent.MOUSE_MOVED, 400, 260));
      assertTrue(
          started.tryAcquire(
              View3dPaneTest.WAIT_MILLIS, java.util.concurrent.TimeUnit.MILLISECONDS));
      assertFalse(onEventThread.get(), "the pick is a worker's");
      SwingUtilities.invokeAndWait(() -> pane[0].pan(40, 0));
      release.release();
      // The view asks again for where the camera now is, which starts once the first gave up.
      assertTrue(
          started.tryAcquire(
              View3dPaneTest.WAIT_MILLIS, java.util.concurrent.TimeUnit.MILLISECONDS));
      assertEquals(List.of(true), cancels);
      SwingUtilities.invokeAndWait(() -> {});
      SwingUtilities.invokeAndWait(
          () -> assertTrue(pane[0].pointedCell().isEmpty(), "the old view's cell is not shown"));
    } finally {
      release.release(8);
      SwingUtilities.invokeAndWait(pane[0]::close);
    }
  }

  /// A tile is the unit of cancelling: a pick told to stop reads no further tile.
  @Test
  void aCancelledPickReadsNoFurtherTile() {
    var meshes = ground();
    var ray = new Ray(new double[] {5.5, 20, 3.5}, new double[] {0, -1, 0});
    var asks = new java.util.concurrent.atomic.AtomicInteger();
    assertEquals(null, WorldCellPick.pick(ray, null, meshes, () -> asks.incrementAndGet() > 0));
    assertEquals(1, asks.get());
    assertEquals(
        WorldCellPick.pick(ray, null, meshes).cell(),
        WorldCellPick.pick(ray, null, meshes, () -> false).cell());
  }

  // ---- Top and Side ----

  private static final class Runs implements SliceSource {
    private final List<CellRun> runs;
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();

    Runs(List<CellRun> runs) {
      this.runs = runs;
    }

    @Override
    public Slice slice(Plane plane, int at, int limit) {
      var found = new ArrayList<CellRun>();
      for (var run : runs) if ((plane == Plane.LAYER ? run.y() : run.z()) == at) found.add(run);
      return new Slice(found, false);
    }

    @Override
    public Optional<Extent> extent() {
      return Optional.of(new Extent(0, 64, 0, 7, 66, 7));
    }

    @Override
    public int nearest(Plane plane, int middle) {
      return plane == Plane.LAYER ? 64 : 3;
    }

    @Override
    public void onChange(Runnable listener) {
      listeners.add(listener);
    }
  }

  private static List<CellRun> floor() {
    var runs = new ArrayList<CellRun>();
    for (int z = 0; z < 8; z++)
      runs.add(new CellRun(0, 64, z, 8, CellRun.Kind.WRITE, List.of("floor"), "minecraft:stone"));
    runs.add(new CellRun(0, 65, 3, 8, CellRun.Kind.WRITE, List.of("wall"), "minecraft:stone"));
    runs.add(new CellRun(0, 66, 3, 8, CellRun.Kind.WRITE, List.of("wall"), "minecraft:stone"));
    return runs;
  }

  @Test
  void slicePickKeysCannotChooseTheElementOfTheFormerLayer() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = new View3dPane(new TestScene(), text -> {});
      try {
        pane.setSize(800, 520);
        pane.useSlices(new Runs(floor()));
        pane.setMode(ViewMode.PLAN);
        var slice = pane.sliceView();
        slice.setLayerBelow(false);
        slice.setLayerY(64);
        layoutAll(pane);
        var picked = new ArrayList<String>();
        pane.pickElement("Pick a reference.", name -> true, picked::add, () -> {});

        View3dPaneTest.firePickKey(slice, "DOWN");
        var target = (JLabel) named(pane, "elementPickTarget");
        assertTrue(target.isVisible());
        assertEquals("floor", target.getText());

        slice.setLayerY(65);
        assertFalse(target.isVisible());
        View3dPaneTest.firePickKey(slice, "ENTER");
        assertTrue(picked.isEmpty());
        View3dPaneTest.firePickKey(slice, "DOWN");
        View3dPaneTest.firePickKey(slice, "ENTER");
        assertEquals(List.of("wall"), picked);
      } finally {
        pane.close();
      }
    });
  }

  /// Moves over the slice until the readout names `cell`, and leaves the pointer there.
  private static void pointAt(View3dPane pane, String cell) {
    var view = pane.slicePane().view();
    for (int y = 4; y < view.getHeight(); y += 2)
      for (int x = 4; x < view.getWidth(); x += 2) {
        view.dispatchEvent(
            new MouseEvent(
                view, MouseEvent.MOUSE_MOVED, System.currentTimeMillis(), 0, x, y, 0, false, 0));
        if (pane.readoutText().contains(cell)) return;
      }
    throw new AssertionError("The pointer found no cell " + cell + ": " + pane.readoutText());
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void topAndSideNameTheCellOfTheSliceAndItsElement(Theme theme) throws Exception {
    var pane = new View3dPane[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      pane[0] = new View3dPane(new TestScene(), text -> {});
      pane[0].setSize(800, 520);
      layoutAll(pane[0]);
      pane[0].useSlices(new Runs(floor()));
      pane[0].setMode(ViewMode.PLAN);
      layoutAll(pane[0]);
    });
    try {
      SwingUtilities.invokeAndWait(() -> {
        // The slice knows its cell at once, with no rest and no engine.
        pointAt(pane[0], "X 2  Y 64  Z 5");
        assertTrue(
            pane[0].readoutText().contains("X 2  Y 64  Z 5   Design cell of floor"),
            pane[0].readoutText());
        assertFalse(pane[0].readoutText().contains("minecraft:"), pane[0].readoutText());
        assertEquals(Optional.of(new Point(2, 64, 5)), pane[0].pointedCell());
        layoutAll(pane[0]);
        assertTrue(
            pane[0].shownReadoutForTest().contains("Design cell of floor"),
            pane[0].shownReadoutForTest());
      });
      View3dPaneTest.write(View3dPaneTest.paint(pane[0]), "preview-top-pointer-" + theme.id());
      SwingUtilities.invokeAndWait(() -> {
        // Beside the floor there is a cell and no element.
        pointAt(pane[0], "X 9  Y 64  Z 5");
        assertFalse(pane[0].readoutText().contains("Design cell"), pane[0].readoutText());
        assertEquals(Optional.of(new Point(9, 64, 5)), pane[0].pointedCell());

        var view = pane[0].slicePane().view();
        view.dispatchEvent(
            new MouseEvent(
                view, MouseEvent.MOUSE_EXITED, System.currentTimeMillis(), 0, -5, -5, 0, false, 0));
        assertFalse(pane[0].readoutText().contains("X 9"), pane[0].readoutText());
        assertEquals(Optional.of(new Point(9, 64, 5)), pane[0].pointedCell());

        pane[0].setMode(ViewMode.ELEVATION);
        layoutAll(pane[0]);
        pointAt(pane[0], "X 2  Y 65  Z 3");
        assertTrue(
            pane[0].readoutText().contains("X 2  Y 65  Z 3   Design cell of wall"),
            pane[0].readoutText());
        assertEquals("[2, 65, 3]", View3dPane.positionText(pane[0].pointedCell().orElseThrow()));
        // The cell under the pointer belongs to the view it was in.
        pane[0].setMode(ViewMode.SCENE);
        assertFalse(pane[0].readoutText().contains("Design cell"), pane[0].readoutText());
      });
    } finally {
      SwingUtilities.invokeAndWait(pane[0]::close);
    }
  }
}
