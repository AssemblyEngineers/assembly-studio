package org.assemblyengine.studio.forms;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.awt.Component;
import java.awt.Container;
import java.awt.DefaultKeyboardFocusManager;
import java.awt.KeyboardFocusManager;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.WorkspaceEdit.Position;
import org.assemblyengine.studio.serve.WorkspaceEdit.Range;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;

/// Removing adoption from the keyboard leaves focus on the control that adopts again, since Add
/// setting does not exist while properties is the only other setting and it is written.
class AdoptionFocusTest {
  private static final class Focus extends DefaultKeyboardFocusManager {
    void own(Component c) {
      setGlobalFocusOwner(c);
      setGlobalPermanentFocusOwner(c);
    }
  }

  @Test
  void removingAdoptionFocusesTheAdoptControlWhenAddSettingIsAbsent() throws Exception {
    var previous = KeyboardFocusManager.getCurrentKeyboardFocusManager();
    var focus = new Focus();
    var requested = new ArrayList<Component>();
    var holder = new MemberForm[1];
    SwingUtilities.invokeAndWait(() -> {
      KeyboardFocusManager.setCurrentKeyboardFocusManager(focus);
      try {
        StudioTheme.install(Theme.DARK);
        holder[0] = form(holder, requested);
        var remove = (JButton) find(holder[0], "remove-adopt--1");
        assertNotNull(remove);
        focus.own(remove);
        remove.doClick(0);
      } finally {
        KeyboardFocusManager.setCurrentKeyboardFocusManager(previous);
      }
    });
    for (int i = 0; i < 5; i++) SwingUtilities.invokeAndWait(() -> {});
    SwingUtilities.invokeAndWait(() -> {
      var adopt = find(holder[0], "adoptSetting");
      assertNotNull(adopt);
      assertNull(find(holder[0], "addSetting"));
      assertEquals(List.of(adopt), requested);
    });
  }

  private static MemberForm form(MemberForm[] holder, List<Component> requested) {
    var adopt =
        new Member(
            "adopt",
            MemberType.CHOICE,
            false,
            List.of("in_place"),
            List.of(),
            Optional.of(written(new MemberValue.TextValue("in_place"), 1)));
    var properties =
        new Member(
            "properties",
            MemberType.PROPERTIES,
            false,
            List.of(),
            List.of(),
            Optional.of(written(new MemberValue.PropertiesValue(Map.of("snowy", "true")), 2)));
    var cells =
        new MemberForm.CellControls() {
          @Override
          public JComponent block(JTextField field) {
            return field;
          }

          @Override
          public JComponent adoption(JButton toggle, boolean adopted) {
            return toggle;
          }
        };
    MemberForm.Submit submit =
        (name, value, current, done) -> done.accept(MemberForm.Submission.APPLIED);
    return MemberForm.elementSettings(
        List.of(adopt, properties),
        new MemberForm.References(List.of()),
        null,
        submit,
        id -> holder[0].runAction(id),
        MemberPresentation::fallback,
        new ElementShapes(),
        null,
        requested::add,
        new MemberForm.ElementControls(
            cells, null, null, null, () -> null, null, null, MemberForm.EditAvailability.ALL),
        null);
  }

  private static Member.Written written(MemberValue value, int line) {
    return new Member.Written(value, new Range(new Position(line, 2), new Position(line, 7)));
  }

  private static Component find(Container root, String name) {
    for (var child : root.getComponents()) {
      if (name.equals(child.getName())) return child;
      if (child instanceof Container c) {
        var found = find(c, name);
        if (found != null) return found;
      }
    }
    return null;
  }
}
