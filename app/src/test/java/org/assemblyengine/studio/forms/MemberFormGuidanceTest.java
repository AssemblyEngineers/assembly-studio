package org.assemblyengine.studio.forms;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.awt.KeyboardFocusManager;
import java.awt.event.FocusEvent;
import java.awt.event.MouseEvent;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import javax.swing.JButton;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Prose;
import org.junit.jupiter.api.Test;

final class MemberFormGuidanceTest {
  private static final String COUNT_DESCRIPTION = "Choose how many markers to keep.";
  private static final String RESOURCE_DESCRIPTION = "Choose a resource for this marker.";
  private static final String BOUNDARY_DESCRIPTION = "Mark the boundary around this marker.";
  private static final String COUNT_DEFAULT = "Default 2.";
  private static final String MARKERS_DESCRIPTION = "Place markers around the site.";

  @Test
  void contextualHelpKeepsDefaultsAndHelpForAnUnsetRecordField() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var form = form();
      try {
        var hint = new AtomicReference<String>();
        form.onHelp(hint::set);
        String countHelp = COUNT_DESCRIPTION + " " + COUNT_DEFAULT;
        assertEquals(
            List.of(countHelp, MARKERS_DESCRIPTION, RESOURCE_DESCRIPTION, BOUNDARY_DESCRIPTION),
            form.helpTexts());

        // A description waits for hover or focus in the footer rather than sitting under its row.
        var count = input(form, "field-count");
        hover(count);
        assertEquals(countHelp, hint.get());
        focus(count);
        assertEquals(countHelp, hint.get());
        assertNoNote(form, COUNT_DESCRIPTION);

        var resource = input(form, "field-markers-0-resource");
        focus(resource);
        assertEquals(RESOURCE_DESCRIPTION, hint.get());
        assertNoNote(form, RESOURCE_DESCRIPTION);
        assertEquals("Resource", resource.getAccessibleContext().getAccessibleName());
        assertEquals(
            RESOURCE_DESCRIPTION, resource.getAccessibleContext().getAccessibleDescription());
        assertTrue(resource.getToolTipText().contains(RESOURCE_DESCRIPTION));

        var addBoundary =
            descendants(form)
                .filter(JButton.class::isInstance)
                .map(JButton.class::cast)
                .filter(button -> button.getText().equals("Add boundary"))
                .findFirst()
                .orElseThrow();
        hover(addBoundary);
        assertEquals(BOUNDARY_DESCRIPTION, hint.get());
        focus(addBoundary);
        assertEquals(BOUNDARY_DESCRIPTION, hint.get());
        assertEquals("Add boundary", addBoundary.getAccessibleContext().getAccessibleName());
      } finally {
        form.dispose();
      }
    });
  }

  @Test
  void aChoiceDefaultReadsByItsLabelAndNotItsWord() {
    var finish =
        new MemberPresentation(
            "Finish",
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            Optional.of(new MemberValue.TextValue("rough")),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            List.of(new MemberPresentation.Choice("rough", "Sawn oak", Optional.empty())),
            Map.of(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty());

    assertEquals("Default Sawn oak.", FormGuidance.rowHelp(finish, MemberType.CHOICE));
  }

  private static MemberForm form() {
    var count = new MemberValue.IntegerValue(3);
    var row =
        new MemberValue.RecordsValue(
            List.of(Map.of("resource", new MemberValue.TextValue("site:marker"))));
    var members =
        List.of(
            new Member(
                "count",
                MemberType.INTEGER,
                true,
                List.of(),
                List.of(),
                Optional.of(EarthworkFixture.written(count))),
            new Member(
                "markers",
                MemberType.RECORDS,
                true,
                List.of(),
                List.of(
                    new Member.Field("resource", MemberType.RESOURCE_ID, true, List.of()),
                    new Member.Field("boundary", MemberType.BOX, false, List.of())),
                Optional.of(EarthworkFixture.written(row))));
    var presentations =
        Map.of(
            "count",
                presentation("Count", COUNT_DESCRIPTION, new MemberValue.IntegerValue(2), Map.of()),
            "markers",
                presentation(
                    "Markers",
                    MARKERS_DESCRIPTION,
                    null,
                    Map.of(
                        "resource", presentation("Resource", RESOURCE_DESCRIPTION, null, Map.of()),
                        "boundary",
                            presentation("Boundary", BOUNDARY_DESCRIPTION, null, Map.of()))));
    return new MemberForm(
        members,
        List.of(),
        null,
        (member, value, current, done) -> fail("No edit expected"),
        action -> fail("No action expected"),
        member -> presentations.get(member.name()),
        null,
        null);
  }

  private static MemberPresentation presentation(
      String label,
      String description,
      MemberValue defaultValue,
      Map<String, MemberPresentation> fields) {
    return new MemberPresentation(
        label,
        Optional.empty(),
        Optional.of(description),
        Optional.empty(),
        Optional.ofNullable(defaultValue),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        List.of(),
        fields,
        Optional.empty(),
        Optional.empty(),
        Optional.empty());
  }

  private static void assertNoNote(MemberForm form, String description) {
    assertTrue(
        descendants(form)
            .filter(Prose.class::isInstance)
            .map(Prose.class::cast)
            .noneMatch(note -> note.getText().equals(description)),
        description + " is not printed under its row");
  }

  private static JTextField input(MemberForm form, String name) {
    return descendants(form)
        .filter(component -> name.equals(component.getName()))
        .map(JTextField.class::cast)
        .findFirst()
        .orElseThrow();
  }

  private static Stream<Component> descendants(Component root) {
    if (root instanceof Container container) {
      return Stream.concat(
          Stream.of(root),
          Arrays.stream(container.getComponents()).flatMap(MemberFormGuidanceTest::descendants));
    }
    return Stream.of(root);
  }

  private static void hover(Component component) {
    component.dispatchEvent(
        new MouseEvent(component, MouseEvent.MOUSE_ENTERED, 0, 0, 1, 1, 0, false));
  }

  private static void focus(Component component) {
    KeyboardFocusManager.getCurrentKeyboardFocusManager()
        .redispatchEvent(
            component,
            new FocusEvent(
                component,
                FocusEvent.FOCUS_GAINED,
                false,
                null,
                FocusEvent.Cause.TRAVERSAL_FORWARD));
  }
}
