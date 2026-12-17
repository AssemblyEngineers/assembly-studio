package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.beans.PropertyChangeEvent;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import javax.accessibility.AccessibleContext;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.demo.RecordedServe;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Target;
import org.assemblyengine.studio.serve.ToolClient;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.tools.ToolSession;
import org.junit.jupiter.api.Test;

/// The 3D pane reports the shape's grips and a tool's grips to assistive technology as its own
/// children, after its components, shape grips first.
class View3dGripAccessibilityTest {
  @Test
  void shapeGripsAndThenToolGripsFollowThePanesComponents() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = HandleLayerTest.pane();
      var channel =
          new RecordedServe(
              Path.of(System.getProperty("studio.root", ".."))
                  .resolve("fixtures/test-extension/recordings/tool-lifecycle"));
      var session = toolSession(channel);
      try {
        var context = pane.getAccessibleContext();
        int components = context.getAccessibleChildrenCount();
        HandleLayerTest.recordingBoxGrips(pane, new ArrayList<MemberValue>());
        new ToolLayer(pane, session);

        var shapeGrips = grips(pane, components);
        assertEquals(
            List.of(
                "Box, bottom north west corner: X 2, Y 3, Z 4",
                "Box, bottom north east corner: X 7, Y 3, Z 4",
                "Box, top north west corner: X 2, Y 4, Z 4",
                "Box, top north east corner: X 7, Y 4, Z 4",
                "Box, bottom south west corner: X 2, Y 3, Z 9",
                "Box, bottom south east corner: X 7, Y 3, Z 9",
                "Box, top south west corner: X 2, Y 4, Z 9",
                "Box, top south east corner: X 7, Y 4, Z 9",
                "Box, west face: X 2, Y 3.5, Z 6.5",
                "Box, east face: X 7, Y 3.5, Z 6.5",
                "Box, bottom face: X 4.5, Y 3, Z 6.5",
                "Box, top face: X 4.5, Y 4, Z 6.5",
                "Box, north face: X 4.5, Y 3.5, Z 4",
                "Box, south face: X 4.5, Y 3.5, Z 9"),
            shapeGrips.stream().map(grip -> grip.substring(0, grip.indexOf(" | "))).toList());
        assertEquals(
            "Box, bottom north west corner: X 2, Y 3, Z 4 | Arrows move X and Z. Shift Up and Down"
                + " move Y. Tab moves between handles. | push button | focusable,visible,enabled | "
                + components
                + " | Focus handle",
            shapeGrips.getFirst());
        assertEquals(
            "Box, south face: X 4.5, Y 3.5, Z 9 | Up and Down move Z. Tab moves between handles. |"
                + " push button | focusable,visible,enabled | "
                + (components + 13)
                + " | Focus handle",
            shapeGrips.getLast());
        var firstShapeGrip = context.getAccessibleChild(components);
        assertSame(firstShapeGrip, context.getAccessibleChild(components), "a grip keeps its node");
        var changes = new ArrayList<String>();
        firstShapeGrip
            .getAccessibleContext()
            .addPropertyChangeListener(event -> changes.add(describe(event)));

        var tool = new ToolClient(channel).list().join().getFirst();
        session.begin(tool, Target.of("piece.ae", new WorkspaceEdit.Position(0, 0)));
        assertNotNull(session.session());
        pane.handleReadoutChanged();
        var toolGrips = grips(pane, components);
        assertEquals(2, toolGrips.size(), String.join("\n", toolGrips));
        assertEquals(
            "points 1: X 2, Y 4, Z 4 | Use the arrow keys to move this tool grip. Tab moves between"
                + " grips. | push button | focusable,visible,enabled | "
                + components
                + " | Focus handle",
            toolGrips.getFirst());
        assertSame(
            firstShapeGrip,
            context.getAccessibleChild(components),
            "the node at an ordinal now names the tool's grip");
        assertTrue(
            changes.contains(
                AccessibleContext.ACCESSIBLE_NAME_PROPERTY + " points 1: X 2, Y 4, Z 4"),
            String.join("\n", changes));
        assertNull(context.getAccessibleChild(components + toolGrips.size()));
      } finally {
        session.close();
        pane.close();
      }
    });
  }

  private static ToolSession toolSession(RecordedServe channel) {
    return new ToolSession(
        channel,
        new ToolSession.Host() {
          @Override
          public String text(String path) {
            return "original";
          }

          @Override
          public void apply(WorkspaceEdit edit, Consumer<String> done) {
            done.accept(null);
          }
        });
  }

  private static List<String> grips(View3dPane pane, int components) {
    var context = pane.getAccessibleContext();
    var grips = new ArrayList<String>();
    for (int index = components; index < context.getAccessibleChildrenCount(); index++) {
      var grip = context.getAccessibleChild(index).getAccessibleContext();
      var action = grip.getAccessibleAction();
      grips.add(
          String.join(
              " | ",
              grip.getAccessibleName(),
              grip.getAccessibleDescription(),
              grip.getAccessibleRole().toDisplayString(Locale.ROOT),
              grip.getAccessibleStateSet().toString(),
              Integer.toString(grip.getAccessibleIndexInParent()),
              action.getAccessibleActionCount() == 0
                  ? "no action"
                  : action.getAccessibleActionDescription(0)));
    }
    return grips;
  }

  private static String describe(PropertyChangeEvent event) {
    return event.getPropertyName() + " " + event.getNewValue();
  }
}
