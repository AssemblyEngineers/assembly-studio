package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.ToolClient;
import org.assemblyengine.studio.tools.MeasurementModel;
import org.assemblyengine.studio.tools.ToolSession;
import org.junit.jupiter.api.Test;

class MeasurementModelTest {
  @Test
  void acceptsTypedBoxDimensionsAndKeepsInvalidInputForCorrection() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      try (var session = ToolLayerTest.overlaySession(List.of())) {
        var committed = new ArrayList<List<Point>>();
        session.beginDrawing(
            new ToolSession.HostDraft(
                "Add pad",
                new ToolClient.Box(),
                List.of(),
                (points, done) -> {
                  committed.add(List.copyOf(points));
                  done.accept(null);
                }));
        var model = new MeasurementModel(session, () -> {});
        model.refresh(new Point(2, 5, 3));
        assertTrue(model.accept());
        assertEquals(MeasurementModel.Dimension.WIDTH, model.state().dimension());

        model.type('0');
        assertTrue(model.accept());
        assertEquals("0", model.state().displayValue());
        assertEquals("Width must be at least 1 block.", model.state().error());
        assertEquals(1, session.drawing().size());
        assertTrue(model.escape());
        assertNull(model.state().error());

        model.type('4');
        assertTrue(model.accept());
        assertEquals(MeasurementModel.Dimension.LENGTH, model.state().dimension());
        assertTrue(model.back());
        assertEquals(MeasurementModel.Dimension.WIDTH, model.state().dimension());
        assertTrue(model.accept());

        model.refresh(new Point(2, 5, 8));
        model.type('3');
        assertTrue(model.accept());
        assertEquals(MeasurementModel.Dimension.HEIGHT, model.state().dimension());
        model.type('2');
        assertTrue(model.accept());
        assertEquals(1, committed.size(), "one finished gesture produces one write");
        assertEquals(List.of(new Point(2, 1, 3), new Point(5, 2, 5)), committed.getFirst());
      }
    });
  }

  @Test
  void theBoxFollowsThePointerAtTheLengthStep() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      try (var session = ToolLayerTest.overlaySession(List.of())) {
        session.beginDrawing(
            new ToolSession.HostDraft(
                "Add pad", new ToolClient.Box(), List.of(), (points, done) -> done.accept(null)));
        var model = new MeasurementModel(session, () -> {});
        model.refresh(new Point(2, 5, 3));
        model.accept();
        model.type('4');
        model.accept();

        model.refresh(new Point(2, 5, 8));
        assertEquals("6", model.state().displayValue());
        var corner = session.drawing().getLast();
        assertEquals(List.of(5L, 8L), List.of(corner.x(), corner.z()));
      }
    });
  }

  @Test
  void acceptsTypedFootprintLevelAfterBothDimensions() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      try (var session = ToolLayerTest.overlaySession(List.of())) {
        var committedLevels = new ArrayList<MemberValue>();
        session.beginDrawing(
            new ToolSession.HostDraft(
                "Add area",
                "Set the area dimensions.",
                false,
                new ToolClient.Box(),
                List.of(),
                (points, level, done) -> {
                  committedLevels.add(level);
                  done.accept(null);
                },
                null,
                "Add area",
                new ToolSession.Footprint(
                    new ToolSession.FootprintLevel("level", MemberType.INTEGER, null), null)));
        var model = new MeasurementModel(session, () -> {});
        model.refresh(new Point(1, 2, 4));
        model.accept();
        model.type('2');
        model.accept();
        model.refresh(new Point(1, 2, 6));
        model.type('3');
        model.accept();
        assertEquals(MeasurementModel.Dimension.LEVEL, model.state().dimension());
        model.type('7');
        assertTrue(model.accept());
        assertEquals(List.of(new MemberValue.IntegerValue(7)), committedLevels);
      }
    });
  }
}
