package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.lsp.DesignState;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.shapes.ElementShapes.Shape;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.SceneProjection.Sight;
import org.assemblyengine.studio.view3d.SliceSource.Extent;
import org.assemblyengine.studio.view3d.TileStreamer.PreviewProgress;
import org.junit.jupiter.api.Test;

class ViewSelectionTest {
  private static final Extent POST = new Extent(2, 80, 3, 2, 89, 3);
  private static final Extent BEAM = new Extent(2, 90, 3, 8, 90, 3);

  @Test
  void aHiddenSelectionKeepsItsRecoveryMessageWhenAlsoOutOfView() {
    var selection = new ViewSelection(new OutlineLayer());
    selection.select("post", null, new LanguageServer.Box(2, 80, 3, 2, 89, 3));
    var cutBelowPost = situation(ViewMode.SCENE, false, false, 70);
    var outside = selection.visibility(cutBelowPost, box -> Sight.OUT, () -> false);
    assertEquals(Sight.OUT, outside.sight());
    assertEquals("The 3D cutaway at Y 70 hides post, which starts at Y 80.", outside.footerText());
    assertEquals("post", outside.footerName());

    selection.designLayerShown(false);
    selection.unseen().add("post", POST);
    var hiddenNew = selection.visibility(cutBelowPost, box -> Sight.OUT, () -> false);
    assertEquals(
        "The design layer is hidden and the 3D cutaway at Y 70 is below post.",
        hiddenNew.footerText());
    assertEquals("post", hiddenNew.footerName(), "the new-elements overlay has no layer recovery");

    selection.designLayerShown(true);
    var cutAtPost = situation(ViewMode.SCENE, false, false, 80);
    var newOutside = selection.visibility(cutAtPost, box -> Sight.OUT, () -> false);
    assertNull(newOutside.footerName(), "a visible layer leaves the new element to its overlay");
    assertEquals(Sight.OUT, newOutside.sight());
  }

  @Test
  void scaleMattersOnlyUntilAnElementHasBeenSeenAndPlansSuppressSelectionNotices() {
    var selection = new ViewSelection(new OutlineLayer());
    selection.select("post", null, null);
    selection.unseen().add("post", POST);
    var scene = situation(ViewMode.SCENE, false, false, 500);
    assertEquals(Sight.TOO_SMALL, selection.sight(scene, box -> Sight.TOO_SMALL, () -> false));
    assertEquals(Sight.UNKNOWN, selection.sight(scene, box -> Sight.UNKNOWN, () -> false));

    selection.select("post", null, new LanguageServer.Box(2, 80, 3, 2, 89, 3));
    selection.unseen().forget("post");
    assertEquals(Sight.IN, selection.sight(scene, box -> Sight.TOO_SMALL, () -> false));
    var slice = situation(ViewMode.PLAN, false, false, 500);
    assertEquals(Sight.OUT, selection.sight(slice, box -> Sight.IN, () -> true));
    var plan = situation(ViewMode.PLAN, false, true, 500);
    var comparison = situation(ViewMode.SCENE, true, false, 500);
    assertEquals(Sight.IN, selection.sight(plan, box -> Sight.OUT, () -> true));
    assertEquals(Sight.IN, selection.sight(comparison, box -> Sight.OUT, () -> true));

    selection.unseen().add("post", POST);
    assertEquals("post", selection.visibility(slice, box -> Sight.IN, () -> true).footerName());
  }

  @Test
  void aStandaloneBoxUsesTheOutlineControlWithoutACellObstruction() {
    var file = Path.of("design.ae");
    var box = new MemberValue.BoxValue(new Span(new Point(2, 80, 3), new Point(2, 89, 3)));
    var shape = new Shape(new ShapeId("box", -1, null), "Box", 0, box, false, false, 0, false);
    var outlines = new OutlineLayer();
    outlines.use(List.of(new OutlineLayer.Declaration(file, "post", List.of(shape))));
    outlines.select("post", file);
    var selection = new ViewSelection(outlines);
    selection.select("post", null, null);
    selection.designLayerShown(false);
    var scene = situation(ViewMode.SCENE, false, false, 70);
    assertNull(selection.obstruction(scene));
    assertNull(selection.framingUnavailable(scene));
    outlines.toggle();
    assertEquals("Design outlines are hidden.", selection.framingUnavailable(scene));
  }

  @Test
  void lateCellReportsCannotForgetAnUnseenElementOrResurrectADismissedOne() {
    var unseen = new UnseenElements();
    unseen.add("post", POST);
    unseen.add("beam", BEAM);
    unseen.add("removed", POST);
    assertTrue(unseen.updateCells(Map.of("beam", BEAM), false, "removed"::equals));
    assertEquals(Set.of("post", "beam"), unseen.names());
    assertNull(unseen.bounds("post"), "the late report has no cells for the new post");
    assertEquals(List.of("beam"), unseen.refresh(null, Sight.IN, true, box -> Sight.OUT).names());

    assertTrue(unseen.updateCells(Map.of("post", POST, "beam", BEAM), true, name -> false));
    assertEquals(
        List.of("post", "beam"),
        unseen.refresh("post", Sight.OUT, true, box -> Sight.TOO_SMALL).names());
    assertEquals("2 new elements are out of view", unseen.notice().text());
    unseen.refresh("post", Sight.IN, true, box -> Sight.TOO_SMALL);
    unseen.dismissNotice();
    assertFalse(unseen.updateCells(Map.of("post", POST, "beam", BEAM), false, name -> false));
    assertEquals(Set.of("post"), unseen.names());
    assertTrue(unseen.updateCells(Map.of(), true, name -> false));
    assertTrue(unseen.names().isEmpty());
  }

  @Test
  void anUnmeasurableSceneKeepsTrackingUntilThereIsAViewToJudge() {
    var unseen = new UnseenElements();
    unseen.add("post", POST);
    unseen.add("beam", BEAM);
    var waiting = unseen.refresh(null, Sight.IN, true, box -> Sight.UNKNOWN);
    assertTrue(waiting.awaitingProjection());
    assertEquals(List.of(), waiting.names());
    assertEquals(Set.of("post", "beam"), unseen.names());

    var measured =
        unseen.refresh(null, Sight.IN, true, box -> box.equals(POST) ? Sight.TOO_SMALL : Sight.IN);
    assertFalse(measured.awaitingProjection());
    assertEquals("The new element post is too far away to see", measured.text());
    assertEquals(Set.of("post"), unseen.names());
  }

  @Test
  void aLateReportCanChangeTheNoticeWhileTheBuildersCameraStaysPut() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = new View3dPane(new TestScene(), ignored -> {});
      try {
        pane.setSize(640, 480);
        pane.doLayout();
        pane.showPreviewProgress(new PreviewProgress("Loading the world", 0, 0, null, null, null));
        var held = new Camera(0.5, 80.5, 0.5, 0, 0, 40);
        pane.moveTo(held);
        var moves = new ArrayList<Camera>();
        pane.onCameraChange(moves::add);
        var distant = new Extent(500, 80, 0, 500, 89, 0);
        var nearby = new Extent(0, 80, 0, 0, 85, 0);
        pane.elementsChecked(
            new ElementDiscovery.Update(
                Map.of("beam", nearby, "post", distant), Set.of(), List.of("beam", "post"), true));
        assertEquals("The new element post is out of view", pane.newElementsNotice());
        assertEquals(Set.of("beam", "post"), pane.newElementsForTest(), "no cells have been shown");

        pane.elementsChecked(new ElementDiscovery.Update(Map.of(), Set.of(), List.of(), false));
        assertNull(pane.newElementsNotice());
        assertEquals(Set.of("beam", "post"), pane.newElementsForTest());
        pane.elementsChecked(
            new ElementDiscovery.Update(Map.of("post", distant), Set.of(), List.of(), true));
        assertEquals("The new element post is out of view", pane.newElementsNotice());
        assertEquals(held, pane.camera());
        assertTrue(moves.isEmpty());

        pane.showNewElements();
        assertEquals(500.5, pane.camera().x());
        assertEquals(List.of(pane.camera()), moves);
        assertNull(pane.newElementsNotice());
      } finally {
        pane.close();
      }
    });
  }

  @Test
  void aSelectionWithNoPlaceSaysWhatStudioKnowsAboutWhy() {
    var selection = new ViewSelection(new OutlineLayer());
    var scene = situation(ViewMode.SCENE, false, false, null);
    assertNull(selection.absence(scene, DesignState.Engine.READY), "nothing is selected");

    selection.select("post", null, null);
    assertEquals(
        "Studio can’t tell where post is while the engine is not running.",
        selection.absence(scene, DesignState.Engine.OFF));
    assertEquals(
        "Where post is isn’t known yet. The engine is still checking the design.",
        selection.absence(scene, DesignState.Engine.CHECKING));
    assertEquals(
        "The engine reports no cells or outline for post, so there is nothing to show.",
        selection.absence(scene, DesignState.Engine.READY));

    selection.unseen().add("post", POST);
    assertNull(selection.absence(scene, DesignState.Engine.READY), "a new element has its cells");
    selection.unseen().forget("post");
    selection.select("post", null, new LanguageServer.Box(2, 80, 3, 2, 89, 3));
    assertNull(selection.absence(scene, DesignState.Engine.READY), "it has a place");
  }

  private static ViewSelection.Situation situation(
      ViewMode mode, boolean comparing, boolean plan, Integer cut) {
    var region = cut == null ? null : CutRegion.above(cut);
    return new ViewSelection.Situation(mode, false, comparing, false, plan, region);
  }
}
