package org.assemblyengine.studio.forms;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.awt.event.ActionEvent;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;

/// A site's required settings are staged together and saved in one write. Focus requests are not
/// observable without a window; these tests pin the state each step leaves.
final class RequiredSiteSetupTest {
  private static final Member COUNT =
      new Member("count", MemberType.INTEGER, true, List.of(), List.of(), Optional.empty());

  private record Save(
      Map<String, MemberValue> values,
      BooleanSupplier current,
      Consumer<MemberForm.Submission> done) {}

  @Test
  void anAppliedSaveLeavesStagingAndKeepsTheSavedField() throws Exception {
    onEdt(() -> {
      var save = new AtomicReference<Save>();
      var form = setupForm(save);
      try {
        stage(form, "3");
        form.runAction("inspector.saveRequiredSiteSettings");
        assertEquals(Map.of("count", new MemberValue.IntegerValue(3)), save.get().values());
        assertTrue(save.get().current().getAsBoolean());
        save.get().done().accept(MemberForm.Submission.APPLIED);
        assertNull(find(form, "saveRequiredSiteSettings"), "Staging ended");
        assertFalse(form.canRunAction("inspector.cancelRequiredSiteSettings"));
        assertNotNull(find(form, "field-count"));
      } finally {
        form.dispose();
      }
    });
  }

  @Test
  void typingDuringTheSaveMakesItsInputStale() throws Exception {
    onEdt(() -> {
      var save = new AtomicReference<Save>();
      var form = setupForm(save);
      try {
        stage(form, "3");
        form.runAction("inspector.saveRequiredSiteSettings");
        var current = save.get().current();
        assertTrue(current.getAsBoolean());
        named(form, "field-count", JTextField.class).setText("4");
        assertFalse(current.getAsBoolean(), "A later edit is not part of this save");
      } finally {
        form.dispose();
      }
    });
  }

  @Test
  void anAnswerAfterDisposeChangesNothing() throws Exception {
    onEdt(() -> {
      var save = new AtomicReference<Save>();
      var form = setupForm(save);
      var changes = new AtomicInteger();
      form.onInputChanged(changes::incrementAndGet);
      stage(form, "3");
      form.runAction("inspector.saveRequiredSiteSettings");
      var saveButton = named(form, "saveRequiredSiteSettings", JButton.class);
      var current = save.get().current();
      form.dispose();
      int afterDispose = changes.get();
      assertFalse(current.getAsBoolean());
      save.get().done().accept(MemberForm.Submission.APPLIED);
      assertSame(saveButton, named(form, "saveRequiredSiteSettings", JButton.class));
      assertEquals(afterDispose, changes.get());
    });
  }

  @Test
  void escapeCancelsAndRemovesTheStagedValues() throws Exception {
    onEdt(() -> {
      var save = new AtomicReference<Save>();
      var form = setupForm(save);
      try {
        stage(form, "3");
        var field = named(form, "field-count", JTextField.class);
        var page = (JComponent) SwingUtilities.getAncestorOfClass(JComponent.class, field);
        while (page != null
            && page.getActionMap().get("inspector.cancelRequiredSiteSettings") == null)
          page = (JComponent) page.getParent();
        assertNotNull(page, "Escape is bound on the staging page");
        page.getActionMap()
            .get("inspector.cancelRequiredSiteSettings")
            .actionPerformed(new ActionEvent(page, 0, ""));
        assertNull(find(form, "saveRequiredSiteSettings"));
        assertNull(find(form, "field-count"));
        assertNotNull(find(form, "addSiteSetting"));
        assertNull(save.get());

        form.runAction("inspector.addSiteSetting");
        assertEquals("", named(form, "field-count", JTextField.class).getText());
      } finally {
        form.dispose();
      }
    });
  }

  @Test
  void assemblySetupNamesTheAddSaveAndProgressControls() throws Exception {
    onEdt(() -> {
      var form = setupForm(new AtomicReference<>(), true);
      try {
        assertEquals(
            "Add assembly setting…", named(form, "addSiteSetting", JButton.class).getText());
        stage(form, "3");
        assertEquals(
            "Save assembly settings",
            named(form, "saveRequiredSiteSettings", JButton.class).getText());
        assertEquals(
            "Saving assembly settings…",
            named(form, "requiredSiteSettingsProgress", javax.swing.JLabel.class).getText());
      } finally {
        form.dispose();
      }
    });
  }

  private static MemberForm setupForm(AtomicReference<Save> save) {
    return setupForm(save, false);
  }

  private static MemberForm setupForm(AtomicReference<Save> save, boolean assembly) {
    StudioTheme.install(Theme.DARK);
    var active = new AtomicReference<MemberForm>();
    var form =
        MemberForm.siteSettings(
            List.of(COUNT),
            new MemberForm.References(List.of()),
            null,
            (name, value, current, done) -> fail("Required values are staged together"),
            id -> active.get().runAction(id),
            MemberPresentation::fallback,
            Map.of(),
            List.of(COUNT),
            (values, current, done) -> save.set(new Save(values, current, done)),
            null,
            null,
            assembly);
    active.set(form);
    return form;
  }

  private static void stage(MemberForm form, String count) {
    form.runAction("inspector.addSiteSetting");
    var field = named(form, "field-count", JTextField.class);
    field.setText(count);
    field.postActionEvent();
  }

  private static void onEdt(Runnable test) throws Exception {
    SwingUtilities.invokeAndWait(test);
  }

  private static <T extends Component> T named(Component root, String name, Class<T> type) {
    var component = find(root, name);
    assertNotNull(component, name);
    return type.cast(component);
  }

  private static Component find(Component root, String name) {
    if (name.equals(root.getName())) return root;
    if (root instanceof Container container) {
      for (var child : container.getComponents()) {
        var found = find(child, name);
        if (found != null) return found;
      }
    }
    return null;
  }
}
