package org.assemblyengine.studio.workspace.setup;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.awt.Component;
import java.awt.Container;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.accessibility.Accessible;
import javax.accessibility.AccessibleContext;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.shell.WelcomePanel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// What the macOS accessibility bridge asks of every component of the way from a server to a site:
/// a role, with a key, and a state set with no empty state. A role of null makes the bridge throw
/// on every query.
class StartAccessibilityTest {
  @TempDir Path temp;

  /// Every problem found under a component, through both the AWT tree and the accessible tree,
  /// since the bridge walks the second and a list's rows are in it only.
  static List<String> problems(Component root) {
    var found = new ArrayList<String>();
    walk(root, found);
    return found;
  }

  private static void walk(Component component, List<String> found) {
    if (component instanceof Accessible accessible) {
      check(accessible.getAccessibleContext(), describe(component), found, 0);
    }
    if (component instanceof Container container) {
      for (var child : container.getComponents()) walk(child, found);
    }
  }

  private static void check(
      AccessibleContext context, String where, List<String> found, int depth) {
    if (context == null) {
      found.add(where + ": no accessible context");
      return;
    }
    var role = context.getAccessibleRole();
    if (role == null) found.add(where + ": role is null");
    else if (role.toString() == null || role.toDisplayString(java.util.Locale.ROOT) == null) {
      found.add(where + ": role has no key");
    }
    var states = context.getAccessibleStateSet();
    if (states != null) {
      for (var state : states.toArray()) {
        if (state == null || state.toString() == null) found.add(where + ": a state has no key");
      }
    }
    if (depth > 6) return;
    for (int i = 0; i < context.getAccessibleChildrenCount(); i++) {
      var child = context.getAccessibleChild(i);
      var childContext = child == null ? null : child.getAccessibleContext();
      check(childContext, where + " > child " + i, found, depth + 1);
    }
  }

  private static String describe(Component component) {
    var name = component.getName();
    return component.getClass().getSimpleName() + (name == null ? "" : " " + name);
  }

  @Test
  void everyComponentOfEveryStepHasARoleWithAKey() throws Exception {
    var h = new StartHarness(temp, true);
    var problems = new ArrayList<String>();
    for (int step = 0; step <= 4; step++) {
      h.goTo(step);
      final int at = step;
      StartHarness.onEdt(() -> {
        for (var problem : problems(h.wizard)) problems.add("step " + at + ": " + problem);
      });
    }
    assertEquals(List.of(), problems);
  }

  @Test
  void theServerEditFormHasARoleWithAKeyForEveryComponent() throws Exception {
    var h = new StartHarness(temp, true);
    var panel = new java.util.concurrent.atomic.AtomicReference<ServerEditPanel>();
    SwingUtilities.invokeAndWait(() ->
        panel.set(
            new ServerEditPanel(
                h.journey.serversFile,
                ServerEditPanel.Mode.ADD_SERVER,
                null,
                () -> {},
                plan -> {})));
    var found = new ArrayList<String>();
    SwingUtilities.invokeAndWait(() -> found.addAll(problems(panel.get())));
    assertEquals(List.of(), found);
  }

  @Test
  void theWelcomeWindowHasARoleWithAKeyForEveryComponent() throws Exception {
    var actions =
        new ActionContext() {
          @Override
          public void run(String id) {}

          @Override
          public String unavailableReason(String id) {
            return id.equals("file.start-from-server")
                ? "Choose an engine before fetching a region from a server."
                : null;
          }

          @Override
          public String commandLine(String id) {
            return null;
          }

          @Override
          public void status(String text) {}
        };
    var found = new ArrayList<String>();
    SwingUtilities.invokeAndWait(() -> {
      org.assemblyengine.studio.theme.StudioTheme.install(
          org.assemblyengine.studio.theme.Theme.DARK);
      var panel = new WelcomePanel(List.of(), actions);
      panel.refreshActions(true);
      found.addAll(problems(panel));
    });
    assertEquals(List.of(), found);
  }
}
