package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.assemblyengine.studio.proposal.Annotations;
import org.junit.jupiter.api.Test;

class AnnotationLayerTest {
  @Test
  void buildsOnePinForEverySpatialNoteAndNoneForNonspatialNotes() throws Exception {
    var built = new CountDownLatch(2);
    try (var layer = new AnnotationLayer(built::countDown)) {
      layer.show(
          Annotations.parse(
              """
              {"version":1,"annotations":[
                {"id":"a1","note":"Ramp","status":"open","at":[72,68,33]},
                {"id":"a2","note":"General comment","status":"open"},
                {"id":"a3","note":"Finished","status":"done","at":[73,68,33]}
              ]}
              """));
      assertTrue(built.await(5, TimeUnit.SECONDS));
      assertEquals(2, layer.count());
      assertEquals(4, layer.meshes().stream().mapToInt(TileMesh::quadCount).sum());
      var vertices = layer.meshes().getFirst().vertices();
      assertEquals(MarkStyle.ANNOTATION_OUTLINE, Byte.toUnsignedInt(vertices.get(12)));
      assertEquals(
          MarkStyle.ANNOTATION, Byte.toUnsignedInt(vertices.get(VertexLayout.BYTES_PER_QUAD + 12)));
      assertEquals(
          MarkStyle.ANNOTATION_DONE,
          Byte.toUnsignedInt(vertices.get(3 * VertexLayout.BYTES_PER_QUAD + 12)));
      layer.setVisible(false);
      assertTrue(layer.meshes().isEmpty());
      layer.setVisible(true);
      assertEquals(4, layer.meshes().stream().mapToInt(TileMesh::quadCount).sum());
    }
  }

  @Test
  void pinsUseRelativeHeightsRatherThanDroppingValidCoordinates() throws Exception {
    var built = new CountDownLatch(2);
    try (var layer = new AnnotationLayer(built::countDown)) {
      layer.show(
          Annotations.parse(
              """
              {"version":1,"annotations":[
                {"id":"a1","note":"High","status":"open","at":[2147483647,2147483647,2147483647]},
                {"id":"a2","note":"Low","status":"open","at":[-2147483648,-2147483648,-2147483648]}
              ]}
              """));
      assertTrue(built.await(5, TimeUnit.SECONDS));
      assertEquals(4, layer.meshes().stream().mapToInt(TileMesh::quadCount).sum());
      assertEquals(2, layer.meshes().size());
    }
  }

  @Test
  void throughTerrainToggleChangesTheRendererDepthFlagAndNotifiesTheScene() {
    try (var scene = new LayeredScene(new TestScene())) {
      var changes = new AtomicInteger();
      scene.onChange(changes::incrementAndGet);
      assertTrue(scene.annotationsThroughTerrain());
      scene.annotations().setThroughTerrain(false);
      assertFalse(scene.annotationsThroughTerrain());
      assertEquals(1, changes.get());
      scene.annotations().setThroughTerrain(true);
      assertTrue(scene.annotationsThroughTerrain());
      assertEquals(2, changes.get());
    }
  }

  @Test
  void buildsAPinAtTheTopCenterOfABoxAnnotation() throws Exception {
    var built = new CountDownLatch(2);
    try (var layer = new AnnotationLayer(built::countDown)) {
      layer.show(
          Annotations.parse(
              """
              {"version":1,"annotations":[
                {"id":"b1","note":"Depot area","status":"open","box":{"min":[10,64,-30],"max":[20,70,-20]}}
              ]}
              """));
      assertTrue(built.await(5, TimeUnit.SECONDS));
      assertEquals(1, layer.count());
      assertEquals(2, layer.meshes().stream().mapToInt(TileMesh::quadCount).sum());
    }
  }
}
