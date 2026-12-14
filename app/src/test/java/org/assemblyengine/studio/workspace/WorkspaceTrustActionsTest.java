package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.file.Files;
import java.nio.file.Path;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The trust actions of a workspace window, which has Studio's preferences to remember trust in.
class WorkspaceTrustActionsTest {
  @TempDir Path temp;

  private WorkspaceView open(StudioPreferences preferences, Path root) throws Exception {
    var view = new WorkspaceView[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      view[0] =
          new WorkspaceView(
              DemoSite.openLocal(root), ignored -> {}, StudioTheme::switchTo, null, preferences);
    });
    // The window asks about its site once it is up, which a window with no display cannot do.
    SwingUtilities.invokeAndWait(() -> {});
    return view[0];
  }

  private Path site() throws Exception {
    var root = Files.createDirectories(temp.resolve("site"));
    Files.writeString(root.resolve("site.ae"), "site = {}\n");
    return root.toRealPath();
  }

  @Test
  void theTrustActionsAreInTheRegistryWithoutAWorldEffect() {
    for (var id : new String[] {"language.trust", "language.forget-trust"}) {
      assertNull(Actions.get(id).command());
      assertFalse(Actions.get(id).name().isBlank());
    }
  }

  @Test
  void anUnansweredSiteCanBeTrustedButNotForgotten() throws Exception {
    var preferences = new StudioPreferences(temp.resolve("config/preferences.properties"));
    var root = site();
    var view = open(preferences, root);
    try {
      SwingUtilities.invokeAndWait(() -> {
        assertNull(view.unavailableReason("language.trust"));
        assertNotNull(view.unavailableReason("language.forget-trust"));
      });
      assertEquals(StudioPreferences.SiteTrust.UNASKED, preferences.siteTrust(root));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void aTrustedSiteCanBeForgottenAndNothingIsRunWithoutARuntime() throws Exception {
    var preferences = new StudioPreferences(temp.resolve("config/preferences.properties"));
    var root = site();
    preferences.setSiteTrust(root, true);
    var view = open(preferences, root);
    try {
      SwingUtilities.invokeAndWait(() -> {
        assertNotNull(view.unavailableReason("language.trust"));
        assertNull(view.unavailableReason("language.forget-trust"));
        view.run("language.forget-trust");
        assertNull(view.unavailableReason("language.trust"));
        assertNotNull(view.unavailableReason("language.forget-trust"));
      });
      assertEquals(StudioPreferences.SiteTrust.UNASKED, preferences.siteTrust(root));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void aWindowWithoutPreferencesHasNothingToTrustWith() throws Exception {
    var root = site();
    var view = new WorkspaceView[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      view[0] = new WorkspaceView(DemoSite.openLocal(root));
    });
    try {
      SwingUtilities.invokeAndWait(() -> {
        assertNotNull(view[0].unavailableReason("language.trust"));
        assertNotNull(view[0].unavailableReason("language.forget-trust"));
      });
    } finally {
      SwingUtilities.invokeAndWait(view[0]::dispose);
    }
  }
}
