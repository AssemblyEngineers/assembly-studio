package org.assemblyengine.studio.workspace.setup;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.contracts.ServerConfiguration;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.workspace.command.SiteServerChoice;
import org.assemblyengine.studio.workspace.site.CommandWindows;
import org.assemblyengine.studio.workspace.site.SiteMemory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// What becomes of a server chosen in the Servers window for the open site.
class ServerCommandsTest {
  @TempDir Path temp;

  @Test
  void onlyATakenServerRereadsTheSitesSavedFiles() throws Exception {
    var site = Files.createDirectories(temp.resolve("site")).toRealPath();
    Files.writeString(site.resolve("site.ae"), "site s {}\n");
    var config = Files.createDirectories(temp.resolve("config")).toRealPath();
    var preferences = new StudioPreferences(config.resolve("preferences.properties"));
    var memory =
        SiteMemory.open(
            SiteMemory.prepare(preferences.siteStatesDirectory(), site),
            10,
            (failure, retry) -> {});
    var reread = new AtomicInteger();
    var answers = new ArrayList<SiteServerChoice.Outcome>();
    var server = new ServerConfiguration.Server("main", 25575, true, List.of(), null);
    try {
      SwingUtilities.invokeAndWait(() -> {
        memory.begin(state -> state);
        var servers =
            new ServerCommands(
                DemoSite.openLocal(site),
                false,
                preferences,
                new SiteServerChoice(memory, site, Runnable::run, Runnable::run),
                new CommandWindows().dialog(dialog -> {}),
                new JPanel(),
                null,
                reread::incrementAndGet);
        servers.use(site.resolve("servers.json"), server, answers::add);
        assertEquals(0, reread.get(), "a servers file in the site is never taken");
        servers.use(config.resolve("servers.json"), server, answers::add);
        assertEquals(1, reread.get());
      });
      assertEquals(
          List.of(SiteServerChoice.Outcome.IN_SITE, SiteServerChoice.Outcome.USED), answers);
    } finally {
      SwingUtilities.invokeAndWait(memory::close);
    }
  }
}
