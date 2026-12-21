package org.assemblyengine.studio.actions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import javax.swing.JCheckBox;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Motion;
import org.assemblyengine.studio.workspace.site.CommandBindings;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Reduce motion applies to the running Studio at once and is remembered for the next start. Each
/// test keeps its preferences in a temporary folder, never the person's own.
final class ReduceMotionTest {
  @TempDir Path temporaryDirectory;

  @AfterEach
  void detach() throws Exception {
    // Leaves motion off and the command unattached, as every other test expects.
    SwingUtilities.invokeAndWait(() -> ReduceMotion.use(null));
  }

  @Test
  void togglingFlipsMotionAtOnceAndAtTheNextStart() throws Exception {
    var file = temporaryDirectory.resolve("preferences.properties");
    var preferences = new StudioPreferences(file);
    SwingUtilities.invokeAndWait(() -> {
      ReduceMotion.use(preferences);
      assertTrue(Motion.enabled(), "motion plays until the person asks for less");
      assertFalse(ReduceMotion.selected());
      assertNull(ReduceMotion.unavailableReason());

      ReduceMotion.toggle();
      assertFalse(Motion.enabled());
      assertTrue(ReduceMotion.selected());
    });
    StudioPreferences.flushPendingWrites().get(5, TimeUnit.SECONDS);

    var restarted = new StudioPreferences(file);
    SwingUtilities.invokeAndWait(() -> {
      ReduceMotion.use(restarted);
      assertFalse(Motion.enabled(), "the next start keeps motion off");

      ReduceMotion.toggle();
      assertTrue(Motion.enabled());
    });
  }

  @Test
  void systemPropertyStillKeepsMotionOffWhenThePreferenceIsClear() throws Exception {
    var preferences = new StudioPreferences(temporaryDirectory.resolve("preferences.properties"));
    System.setProperty(Motion.REDUCED, "true");
    try {
      SwingUtilities.invokeAndWait(() -> {
        ReduceMotion.use(preferences);
        assertFalse(ReduceMotion.selected());
        assertFalse(Motion.enabled());
      });
    } finally {
      System.clearProperty(Motion.REDUCED);
    }
  }

  @Test
  void withoutPreferencesTheCommandSaysWhyAndChangesNothing() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      ReduceMotion.use(null);
      assertNotNull(ReduceMotion.unavailableReason());
      ReduceMotion.toggle();
      assertFalse(ReduceMotion.selected());
      assertFalse(Motion.enabled());
    });
  }

  @Test
  void settingsCheckboxRunsThroughAWorkspacesBindings() throws Exception {
    var preferences = new StudioPreferences(temporaryDirectory.resolve("preferences.properties"));
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      ReduceMotion.use(preferences);
      var context = new BindingsContext(new CommandBindings());
      var option = checkbox(SettingsDialog.createPanel(context), "reduceMotion");
      assertTrue(option.isEnabled());
      assertFalse(option.isSelected());

      option.doClick(0);
      assertTrue(option.isSelected());
      assertTrue(preferences.reduceMotion());
      assertFalse(Motion.enabled());

      option.doClick(0);
      assertFalse(option.isSelected());
      assertTrue(Motion.enabled());
    });
  }

  private static JCheckBox checkbox(Component root, String name) {
    if (root instanceof JCheckBox check && name.equals(check.getName())) return check;
    if (root instanceof Container container) {
      for (var child : container.getComponents()) {
        var found = checkbox(child, name);
        if (found != null) return found;
      }
    }
    return null;
  }

  /// A window that answers commands the way a site workspace does, from its [CommandBindings].
  private record BindingsContext(CommandBindings bindings) implements ActionContext {
    @Override
    public void run(String id) {
      assertEquals(null, bindings.dispatch(id, null, null));
    }

    @Override
    public String unavailableReason(String id) {
      return bindings.unavailableReason(id);
    }

    @Override
    public String commandLine(String id) {
      return null;
    }

    @Override
    public void status(String text) {}
  }
}
