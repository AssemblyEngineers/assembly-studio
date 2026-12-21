package org.assemblyengine.studio.workspace;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.Rectangle;
import java.awt.event.MouseEvent;
import java.nio.file.Path;
import java.util.List;
import javax.swing.JComponent;
import javax.swing.JFormattedTextField;
import javax.swing.JLabel;
import javax.swing.JScrollPane;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.EngineWaits;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.kit.CoordinateField;
import org.assemblyengine.studio.ui.kit.FormRow;
import org.assemblyengine.studio.ui.kit.NumberField;
import org.assemblyengine.studio.workspace.inspector.ElementInspector;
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
          new Dimension(StudioTheme.px("dock-properties-min-width"), 640),
          () -> {
            assertEquals(300, inspector.getWidth());
            assertFootprint(inspector);
            assertHeightRow(inspector);
          });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static void assertFootprint(ElementInspector inspector) {
    var selected = inspector.currentMembers();
    assertNotNull(selected);
    var reply = selected.members();
    assertEquals("berm", reply.element().name());
    var member =
        reply.members().stream().filter(m -> m.name().equals("points")).findFirst().orElseThrow();
    assertEquals(MemberType.POSITIONS, member.type());
    var facts = reply.presentation().get(member.name());
    assertNotNull(facts);
    assertTrue(facts.footprint(), "Earthworks must declare landform points as a footprint");
    var points =
        assertInstanceOf(MemberValue.PositionsValue.class, member.written().orElseThrow().value())
            .points();
    assertEquals(3, points.size());
    for (int index = 0; index < points.size(); index++) {
      assertPointRow(inspector, index, points.get(index));
    }
    var helpText = facts.description().orElseThrow();
    assertTrue(helpText.contains("Only X and Z are used."));
    var firstX = WorkspaceTestSupport.component(pointRow(inspector, 0), CoordinateField.class);
    assertHelpFits(inspector, firstX.axis(0).input(), helpText);
  }

  private static void assertPointRow(ElementInspector inspector, int index, Point written) {
    var sourceY = assertInstanceOf(Prose.class, named(inspector, "source-y-points-" + index));
    assertEquals("Y " + written.y() + " in file", sourceY.getText());
    assertFalse(sourceY.isEditable());
    assertFalse(sourceY.isFocusable());
    assertTrue(sourceY.getToolTipText().contains("Y stays as written."));
    assertFitsInDock(sourceY);
    var row = pointRow(inspector, index);
    var point = WorkspaceTestSupport.component(row, CoordinateField.class);
    assertNull(point.axis(1).getParent());
    for (int axis : List.of(0, 2)) {
      var input = point.axis(axis).input();
      var caption =
          assertInstanceOf(JLabel.class, input.getClientProperty("JTextField.leadingComponent"));
      assertEquals(String.valueOf("XYZ".charAt(axis)), caption.getText());
      assertEquals(Long.toString(axis == 0 ? written.x() : written.z()), input.getText());
      assertTrue(input.isEditable() && input.isEnabled() && input.isFocusable(), input.getName());
      assertTrue(input.getWidth() >= input.getPreferredSize().width, input.getName());
      assertFitsInDock(input);
    }
  }

  private static FormRow pointRow(ElementInspector inspector, int index) {
    var sourceY = named(inspector, "source-y-points-" + index);
    return assertInstanceOf(
        FormRow.class, SwingUtilities.getAncestorOfClass(FormRow.class, sourceY));
  }

  private static void assertFitsInDock(Component component) {
    assertTrue(component.isVisible());
    assertTrue(component.getWidth() > 0 && component.getHeight() > 0);
    var scroll =
        assertInstanceOf(
            JScrollPane.class, SwingUtilities.getAncestorOfClass(JScrollPane.class, component));
    assertFalse(scroll.getHorizontalScrollBar().isVisible());
    var viewport = scroll.getViewport();
    assertTrue(
        new Rectangle(viewport.getExtentSize())
            .contains(
                SwingUtilities.convertRectangle(
                    component.getParent(), component.getBounds(), viewport)),
        () -> component.getName() + " fits in the dock");
  }

  private static void assertHeightRow(ElementInspector inspector) {
    var input = assertInstanceOf(JFormattedTextField.class, named(inspector, "field-height"));
    var row =
        assertInstanceOf(FormRow.class, SwingUtilities.getAncestorOfClass(FormRow.class, input));
    assertEquals("1", input.getText());
    assertTrue(input.isEditable() && input.isEnabled());
    assertTrue(input.getWidth() >= input.getPreferredSize().width);
    var hint = assertInstanceOf(JLabel.class, findText(row, "At least 1"));
    assertEquals(hint.getPreferredSize().width, hint.getWidth());
    assertTrue(input.getToolTipText().contains("1 to 2147483647"));
    assertFitsInDock(input);
    assertFitsInDock(hint);
    assertRefusalMatchesHint(input);
    var height = inspector.currentMembers().members().presentation().get("height");
    assertHelpFits(inspector, input, height.description().orElseThrow());
  }

  /// The hint names only the real bound, so the refusal must not name the storage limit instead.
  private static void assertRefusalMatchesHint(JFormattedTextField input) {
    var number = (NumberField) input.getClientProperty("studio.numberField");
    input.setText("0");
    input.postActionEvent();
    try {
      assertEquals("Enter at least 1.", number.invalidMessage());
      // A number past the storage limit is refused too, and for being too large.
      input.setText("9999999999");
      input.postActionEvent();
      assertEquals("Enter a smaller number.", number.invalidMessage());
    } finally {
      number.restore();
    }
    assertEquals("1", input.getText());
    assertNull(number.invalidMessage());
  }

  /// A description is not printed under its row. Hovering the row shows it in the Inspector's
  /// footer, which wraps it within the dock's minimum width.
  private static void assertHelpFits(ElementInspector inspector, JComponent control, String text) {
    assertNull(findText(inspector, text), text);
    control.dispatchEvent(new MouseEvent(control, MouseEvent.MOUSE_ENTERED, 0, 0, 1, 1, 0, false));
    var help = assertInstanceOf(Prose.class, named(inspector, "inspectorSettingHelp"));
    assertTrue(help.isVisible());
    assertTrue(help.getText().startsWith(text), help::getText);
    assertTrue(control.getAccessibleContext().getAccessibleDescription().contains(text), text);
    inspector.validate();
    assertTrue(help.getHeight() >= help.getPreferredSize().height, text);
    assertTrue(
        new Rectangle(inspector.getSize())
            .contains(
                SwingUtilities.convertRectangle(help.getParent(), help.getBounds(), inspector)),
        () -> text + " fits in the Inspector");
  }

  private static Component findText(Component component, String text) {
    if (component instanceof JLabel label && text.equals(label.getText())
        || component instanceof Prose prose && text.equals(prose.getText())) return component;
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var found = findText(child, text);
        if (found != null) return found;
      }
    return null;
  }
}
