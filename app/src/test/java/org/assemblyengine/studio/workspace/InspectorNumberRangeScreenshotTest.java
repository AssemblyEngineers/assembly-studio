package org.assemblyengine.studio.workspace;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.Rectangle;
import java.nio.file.Path;
import javax.swing.JFormattedTextField;
import javax.swing.JLabel;
import javax.swing.JScrollPane;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.EngineWaits;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.kit.CoordinateField;
import org.assemblyengine.studio.ui.kit.FormRow;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

final class InspectorNumberRangeScreenshotTest {
  @TempDir Path temporary;

  @ParameterizedTest
  @EnumSource(Theme.class)
  void landformAtMinimumDockWidth(Theme theme) throws Exception {
    var fixture = EarthworksWorkspaceFixture.copy(temporary);
    var model = DemoSite.openLocal(fixture.site());
    var view = fixture.open(theme, model);
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      onEdt(view::extensionSession).ready().get(15, SECONDS);
      assertEquals(1, onEdt(() -> view.extensionSession().loadedModules().size()));
      SwingUtilities.invokeAndWait(
          () -> view.editorPanel().open(EarthworksWorkspaceFixture.DESIGN, 1, 1));
      var engine = (LanguageServerSession) model.lsp();
      fixture.selectStoredInputs(engine);
      EngineWaits.await(
          engine, () -> engine.elements().stream().anyMatch(e -> e.name().equals("berm")), "berm");
      SwingUtilities.invokeAndWait(() -> view.reveal("berm"));
      var inspector = view.elementInspector();
      awaitState(() -> named(inspector, "field-height") != null, "the landform height", 30);
      ReviewScreenshotTest.shoot(
          "inspector-number-range",
          theme,
          inspector,
          new Dimension(StudioTheme.px("dock-properties-min-width"), 640));
      SwingUtilities.invokeAndWait(() -> assertHeightRow(inspector));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static void assertHeightRow(ElementInspector inspector) {
    var input = assertInstanceOf(JFormattedTextField.class, named(inspector, "field-height"));
    var row =
        assertInstanceOf(FormRow.class, SwingUtilities.getAncestorOfClass(FormRow.class, input));
    assertEquals("1", input.getText());
    assertTrue(input.getWidth() >= input.getPreferredSize().width);
    var hint = findLabel(row, "At least 1");
    assertNotNull(hint);
    assertEquals(hint.getPreferredSize().width, hint.getWidth());
    assertTrue(input.getToolTipText().contains("1 to 2147483647"));
    var scroll =
        assertInstanceOf(
            JScrollPane.class, SwingUtilities.getAncestorOfClass(JScrollPane.class, row));
    assertFalse(scroll.getHorizontalScrollBar().isVisible());
    var viewport = scroll.getViewport();
    var visible = new Rectangle(viewport.getExtentSize());
    assertTrue(
        visible.contains(
            SwingUtilities.convertRectangle(input.getParent(), input.getBounds(), viewport)));
    assertTrue(
        visible.contains(
            SwingUtilities.convertRectangle(hint.getParent(), hint.getBounds(), viewport)));
    var point = WorkspaceTestSupport.component(inspector, CoordinateField.class);
    for (int axis = 0; axis < 3; axis++) {
      var coordinate = point.axis(axis).input();
      var caption =
          assertInstanceOf(
              JLabel.class, coordinate.getClientProperty("JTextField.leadingComponent"));
      assertEquals(String.valueOf("XYZ".charAt(axis)), caption.getText());
      assertTrue(coordinate.getWidth() > caption.getWidth());
    }
  }

  private static JLabel findLabel(Component component, String text) {
    if (component instanceof JLabel label && text.equals(label.getText())) return label;
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var found = findLabel(child, text);
        if (found != null) return found;
      }
    return null;
  }
}
