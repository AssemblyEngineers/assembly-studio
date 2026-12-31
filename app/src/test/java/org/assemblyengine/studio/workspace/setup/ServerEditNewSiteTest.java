package org.assemblyengine.studio.workspace.setup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.swing.AbstractButton;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.contracts.ServersFile;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The form for `servers.json` when it is opened by the way from a server to a site: it lists the
/// folder of a site Studio is about to make, and does not warn that the folder is missing.
class ServerEditNewSiteTest {
  private static final String KEY = "bWFpbi1rZXktZm9yLXRlc3RzLW9ubHk=";

  @TempDir Path temp;

  private static Component find(Container root, String name) {
    for (var child : root.getComponents()) {
      if (name.equals(child.getName())) return child;
      if (child instanceof Container nested) {
        var found = find(nested, name);
        if (found != null) return found;
      }
    }
    return null;
  }

  @Test
  void aNewServerListsTheNewSiteAndTheConfirmationSaysStudioMakesTheFolder() throws Exception {
    var path = temp.resolve("servers.json");
    var site = temp.resolve("harbor").toString();
    var written = new AtomicBoolean();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      try {
        var panel =
            new ServerEditPanel(
                ServersFile.openOrNew(path),
                ServerEditPanel.Mode.ADD_SERVER,
                null,
                site,
                ignored -> written.set(true),
                ServersFile.Plan::write);
        var folders = (JTextComponent) find(panel, "serverEditSites");
        assertEquals(site, folders.getText());
        assertEquals("Worlds", folders.getAccessibleContext().getAccessibleName());
        ((JTextComponent) find(panel, "serverEditName")).setText("main");
        ((JTextComponent) find(panel, "serverEditPort")).setText("25575");
        ((JTextComponent) find(panel, "serverEditKey")).setText(KEY);
        panel.review();
        assertTrue(
            find(panel, "serverEditWrite") != null, "a valid form goes on to the confirmation");
        var warnings = ((JTextComponent) find(panel, "serverEditWarnings")).getText();
        assertTrue(
            warnings.contains(
                "This lists " + site + ". Studio creates the world when you confirm the fetch."),
            warnings);
        assertFalse(warnings.contains("is not a folder on this machine"), warnings);
        assertTrue(warnings.contains("This creates " + path), warnings);
        assertFalse(Files.exists(path), "nothing is written before the confirmation");
        ((AbstractButton) find(panel, "serverEditWrite")).doClick();
      } catch (Exception failure) {
        throw new AssertionError(failure);
      }
    });
    for (int i = 0; i < 100 && !written.get(); i++) Thread.sleep(50);
    assertTrue(written.get());
    assertTrue(ServersFile.open(path).configuration().servers().get(0).sites().contains(site));
  }

  @Test
  void anExistingServerListsTheNewSiteInTheAddSiteForm() throws Exception {
    var path = temp.resolve("servers.json");
    Files.writeString(
        path,
        "{\"main\":{\"key\":\""
            + KEY
            + "\",\"port\":25575,\"sandbox\":false,\"sites\":[\"/sites/a\"]}}\n");
    var site = temp.resolve("harbor").toString();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      try {
        var file = ServersFile.open(path);
        var panel =
            new ServerEditPanel(
                file,
                ServerEditPanel.Mode.ADD_SITE,
                file.configuration().servers().get(0),
                site,
                ignored -> {},
                ServersFile.Plan::write);
        // The folder was asked for once, by the wizard: the change is shown at once, with no
        // way back to a form that asks again.
        assertNotNull(find(panel, "serverEditWrite"), "the confirmation, not the form");
        var back = find(panel, "serverEditBack");
        assertTrue(back == null || !back.isVisible(), "no Back to the form");
        var warnings = ((JTextComponent) find(panel, "serverEditWarnings")).getText();
        assertTrue(warnings.contains("This lists " + site), warnings);
      } catch (Exception failure) {
        throw new AssertionError(failure);
      }
    });
  }
}
