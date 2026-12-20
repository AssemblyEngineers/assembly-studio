package org.assemblyengine.studio.forms;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JList;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.kit.PicturePicker;
import org.assemblyengine.studio.ui.kit.ReferenceList;
import org.junit.jupiter.api.Test;

class MemberFormInitializationTest {
  @Test
  void replacementWithAnOpenSettingPickerBuildsOnlyThePicker() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var builds = new AtomicInteger();
      var previous = elementSettings(builds, null);
      try {
        assertNotNull(named(previous, "field-width"));
        assertEquals(1, builds.get());
        previous.runAction("inspector.addSetting");
        var query = assertInstanceOf(JTextField.class, named(previous, "settingSearch"));
        query.setText("Length");
        var options = assertInstanceOf(JList.class, named(previous, "unsetSettings"));
        options.setSelectedIndex(1);

        var replacement = elementSettings(builds, previous);
        try {
          assertEquals(1, builds.get(), "The full settings tree was built behind the picker");
          assertNull(named(replacement, "field-width"));
          var search = assertInstanceOf(JTextField.class, named(replacement, "settingSearch"));
          assertEquals("Length", search.getText());
          var list = assertInstanceOf(JList.class, named(replacement, "unsetSettings"));
          assertEquals(
              "ramp_length", assertInstanceOf(Member.class, list.getSelectedValue()).name());
        } finally {
          replacement.dispose();
        }
      } finally {
        previous.dispose();
      }
    });
  }

  @Test
  void firstElementTreeUsesItsCellControlsReferencePickerAndPictures() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var builds = new AtomicInteger();
      var pictures = new AtomicInteger();
      var picks = new AtomicInteger();
      var references =
          new MemberForm.References(
              List.of("edge", "wall"),
              Map.of("edge", new ReferenceList.Reference("edge", "Edge", "edge.ae", false)),
              name -> {
                pictures.incrementAndGet();
                return Optional.of(candidate -> Optional.empty());
              },
              (picked, cancelled) -> {
                picks.incrementAndGet();
                return () -> {};
              });
      var cells = new Cells();
      var form = cellForm(references, cells, builds, null);
      try {
        assertCellForm(form, cells, builds, pictures, 1);
        var list = assertInstanceOf(ReferenceList.class, named(form, "field-neighbors"));
        list.runAction("inspector.pickReference");
        assertEquals(1, picks.get());
        var next = cellForm(references, cells, builds, form);
        try {
          assertCellForm(next, cells, builds, pictures, 2);
        } finally {
          next.dispose();
        }
      } finally {
        form.dispose();
      }
    });
  }

  @Test
  void siteSetupRendersTheStagedValuesOnItsFirstReplacementTree() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.LIGHT);
      var builds = new AtomicInteger();
      var first = siteSetup(builds, null);
      try {
        assertEquals(1, builds.get());
        first.runAction("inspector.addSiteSetting");
        var field = assertInstanceOf(JTextField.class, named(first, "field-width"));
        field.setText("12");
        assertTrue(first.canRunAction("inspector.saveRequiredSiteSettings"));
        assertEquals(2, builds.get());

        var next = siteSetup(builds, first);
        try {
          assertEquals(3, builds.get());
          var staged = assertInstanceOf(JTextField.class, named(next, "field-width"));
          assertEquals("12", staged.getText());
          assertTrue(next.canRunAction("inspector.saveRequiredSiteSettings"));
        } finally {
          next.dispose();
        }
      } finally {
        first.dispose();
      }
    });
  }

  private static MemberForm elementSettings(AtomicInteger builds, MemberForm previous) {
    return MemberForm.elementSettings(
        List.of(
            written("width", MemberType.INTEGER, new MemberValue.IntegerValue(4)),
            unset("path_length"),
            unset("ramp_length")),
        new MemberForm.References(List.of()),
        null,
        (name, value, current, done) -> {},
        id -> {},
        countGroups(builds),
        null,
        null,
        component -> {},
        new MemberForm.ElementControls(
            null, null, null, null, null, null, null, MemberForm.EditAvailability.ALL),
        previous);
  }

  private static MemberForm cellForm(
      MemberForm.References references, Cells cells, AtomicInteger builds, MemberForm previous) {
    return MemberForm.elementSettings(
        List.of(
            written("block", MemberType.RESOURCE_ID, new MemberValue.TextValue("minecraft:stone")),
            written("material", MemberType.ELEMENT, new MemberValue.TextValue("edge")),
            written(
                "neighbors", MemberType.ELEMENTS, new MemberValue.ElementsValue(List.of("wall"))),
            new Member(
                "adopt",
                MemberType.CHOICE,
                false,
                List.of("in_place"),
                List.of(),
                Optional.empty())),
        references,
        null,
        (name, value, current, done) -> {},
        id -> {},
        countGroups(builds),
        null,
        null,
        component -> {},
        new MemberForm.ElementControls(
            cells, null, null, null, null, button -> {}, null, MemberForm.EditAvailability.ALL),
        previous);
  }

  private static void assertCellForm(
      MemberForm form, Cells cells, AtomicInteger builds, AtomicInteger pictures, int count) {
    assertEquals(count, builds.get());
    assertEquals(count, pictures.get());
    assertEquals(count, cells.blocks);
    assertEquals(count, cells.adoptions);
    assertInstanceOf(PicturePicker.class, named(form, "field-material"));
    var refs = assertInstanceOf(ReferenceList.class, named(form, "field-neighbors"));
    assertTrue(refs.canRunAction("inspector.pickReference"));
    assertNotNull(named(form, "adoptSetting"), "The inline adoption action stays in the form");
  }

  private static MemberForm siteSetup(AtomicInteger builds, MemberForm previous) {
    var width =
        new Member("width", MemberType.INTEGER, true, List.of(), List.of(), Optional.empty());
    return MemberForm.siteSettings(
        List.of(width),
        new MemberForm.References(List.of()),
        null,
        (name, value, current, done) -> {},
        id -> {},
        countGroups(builds),
        Map.of(),
        List.of(width),
        (values, current, done) -> {},
        null,
        previous);
  }

  private static MemberPresentation.Provider countGroups(AtomicInteger builds) {
    return new MemberPresentation.Provider() {
      @Override
      public MemberPresentation member(Member member) {
        return MemberPresentation.fallback(member);
      }

      @Override
      public List<MemberPresentation.Group> groups() {
        builds.incrementAndGet();
        return List.of();
      }
    };
  }

  private static Member written(String name, MemberType type, MemberValue value) {
    return new Member(
        name, type, true, List.of(), List.of(), Optional.of(EarthworkFixture.written(value)));
  }

  private static Member unset(String name) {
    return new Member(name, MemberType.INTEGER, false, List.of(), List.of(), Optional.empty());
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

  private static final class Cells implements MemberForm.CellControls {
    int blocks;
    int adoptions;

    @Override
    public JComponent block(JTextField field) {
      blocks++;
      return field;
    }

    @Override
    public JComponent adoption(JButton toggle, boolean adopted) {
      adoptions++;
      return toggle;
    }
  }
}
