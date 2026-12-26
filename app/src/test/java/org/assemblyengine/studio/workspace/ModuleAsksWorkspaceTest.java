package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import javax.swing.JPanel;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/// What a module asks, in a whole window that is never shown.
@Timeout(60)
class ModuleAsksWorkspaceTest {
  @TempDir Path temporary;

  @Test
  void aModulesQuestionIsAskedOverTheWindowAndGoesWithIt() throws Exception {
    var standIns = new StandIns();
    var dialogs = new ArrayList<DialogScaffold>();
    standIns.moduleQuestion.set(dialogs::add);
    var open = open(standIns);
    var view = open.view();
    var confirmed = new ArrayList<String>();
    try {
      ExtensionUiFixture.edt(() -> {
        var context = ExtensionUiFixture.extra(open, "fixture.asks");
        context.ask(
            new Contributions.Question(
                "Name the structure",
                new JPanel(),
                "Copy style",
                Optional::empty,
                () -> confirmed.add("confirmed")));
        assertEquals(1, dialogs.size());
        assertEquals("Name the structure", dialogs.getFirst().headingText());
        // Closing the context is what taking the module away does.
        context.close();
        assertTrue(dialogs.getFirst().dismissed());

        var loaded = view.extensionSession().loadedModules().getFirst().context();
        loaded.ask(
            new Contributions.Question(
                "Name the other",
                new JPanel(),
                "Copy style",
                Optional::empty,
                () -> confirmed.add("confirmed")));
        return null;
      });
    } finally {
      ExtensionUiFixture.edt(() -> {
        view.dispose();
        return null;
      });
    }
    ExtensionUiFixture.edt(() -> {
      assertTrue(dialogs.getLast().dismissed(), "closing the site cancels");
      return null;
    });
    assertEquals(List.of(), confirmed);
  }

  private ExtensionUiFixture.Open open(StandIns standIns) throws Exception {
    var site = ExtensionUiFixture.copySite(temporary.resolve("site"));
    var preferences =
        new StudioPreferences(temporary.resolve("state").resolve("preferences.properties"));
    ExtensionUiFixture.rememberConsent(site, temporary.resolve("state"));
    return ExtensionUiFixture.openSite(site, preferences, Theme.DARK, null, standIns);
  }
}
