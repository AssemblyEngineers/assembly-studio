package org.assemblyengine.studio.forms;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.awt.event.MouseEvent;
import java.util.List;
import javax.accessibility.AccessibleExtendedText;
import javax.accessibility.AccessibleText;
import javax.swing.JComponent;
import javax.swing.JList;
import javax.swing.JTextField;
import javax.swing.JToggleButton;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.AccessibleTreeProbe;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.kit.DescribedMenu;
import org.assemblyengine.studio.ui.kit.ReferenceList;
import org.assemblyengine.studio.ui.kit.SegmentedChoice;
import org.assemblyengine.studio.ui.kit.ValueSource;
import org.junit.jupiter.api.Test;

/// What a screen reader reads from an Inspector control is what the builder sees in it: its label,
/// shown value, choice descriptions and element references.
class ValueControlAccessibilityTest {
  @Test
  void anInheritedNumberReadsTheValueShownByItsField() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var fixture = new EarthworkFixture(false);
      fixture.inheritBenchInterval(6);
      var form =
          new MemberForm(
              fixture.members,
              List.of(),
              null,
              (member, value, current, done) -> fail("No edit expected"),
              action -> fail("No action expected"),
              fixture,
              null,
              null);
      try {
        var field = named(form, "field-bench_every", JTextField.class);
        var context = field.getAccessibleContext();
        assertEquals("Bench interval", context.getAccessibleName());
        assertEquals("6", field.getText());
        var text = context.getAccessibleText();
        var range = (AccessibleExtendedText) text;
        assertEquals(1, text.getCharCount());
        assertEquals("6", range.getTextRange(0, text.getCharCount()));
        assertEquals("6", text.getAtIndex(AccessibleText.CHARACTER, 0));
        assertEquals(List.of(), AccessibleTreeProbe.unvalued(field));
        // Its help opens under the field, not under the pointer on top of the value.
        field.setToolTipText("Blocks between benches.");
        field.setSize(field.getPreferredSize());
        var hover = new MouseEvent(field, MouseEvent.MOUSE_MOVED, 0, 0, 4, 4, 0, false);
        assertTrue(field.getToolTipLocation(hover).y >= field.getHeight());
        var source = named(form, "source-bench_every--1-null", ValueSource.class);
        assertEquals(ValueSource.Source.SITE, source.source());
      } finally {
        form.dispose();
      }
    });
  }

  @Test
  void aSegmentedChoiceReadsItsLabelAndDescription() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var choice =
          new SegmentedChoice<>(
              "Replanting",
              List.of(
                  new SegmentedChoice.Option<>(
                      "none", "Do not replant", "Do not add new vegetation."),
                  new SegmentedChoice.Option<>("same", "Replant", "Put back what was cleared.")),
              "none");
      assertEquals("Replanting", choice.getAccessibleContext().getAccessibleName());
      var track = (Container) choice.getComponent(0);
      var first = (JToggleButton) track.getComponent(0);
      assertEquals("Do not replant", first.getAccessibleContext().getAccessibleName());
      assertEquals(
          "Do not add new vegetation.", first.getAccessibleContext().getAccessibleDescription());
    });
  }

  @Test
  void aDescribedMenuReadsItsChoiceAndAnUnsetValue() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var menu =
          new DescribedMenu<>(
              "Replanting",
              List.of(
                  new DescribedMenu.Option<>(
                      "none", "Do not replant", "Leaves cleared ground bare."),
                  new DescribedMenu.Option<>(
                      "match", "Match nearby ground", "Plants what grows nearby.")),
              "none");
      var combo = menu.combo();
      assertEquals("Replanting", combo.getAccessibleContext().getAccessibleName());
      assertEquals(
          "Leaves cleared ground bare.", combo.getAccessibleContext().getAccessibleDescription());
      var selected = (DescribedMenu.Option<?>) combo.getSelectedItem();
      assertEquals("Do not replant", selected.label());

      menu.setUnset();
      assertEquals("Not set.", combo.getAccessibleContext().getAccessibleDescription());
    });
  }

  @Test
  void anElementReferenceNamesItsListWhenFocused() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var references = new ReferenceList("Landforms to fit");
      assertEquals(
          "Add element", references.focusTarget().getAccessibleContext().getAccessibleName());
      var reference = new ReferenceList.Reference("berm", "landform", "A raised bank.", false);
      references.setReferences(List.of(reference));
      var list = assertInstanceOf(JList.class, references.focusTarget());
      assertEquals("Landforms to fit", list.getAccessibleContext().getAccessibleName());
      assertEquals(List.of(), AccessibleTreeProbe.unnamed(references));
    });
  }

  private static <T extends Component> T named(Component parent, String name, Class<T> type) {
    if (parent instanceof JComponent component
        && type.isInstance(component)
        && name.equals(component.getName())) return type.cast(component);
    if (parent instanceof Container container)
      for (var child : container.getComponents()) {
        var found = named(child, name, type);
        if (found != null) return found;
      }
    return null;
  }
}
