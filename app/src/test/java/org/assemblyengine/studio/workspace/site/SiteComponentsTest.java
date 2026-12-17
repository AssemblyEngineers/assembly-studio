package org.assemblyengine.studio.workspace.site;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SiteComponentsTest {
  @TempDir Path site;

  @Test
  void readsLockNamesWithoutInventingVersionsOrLoadedState() throws Exception {
    Files.writeString(
        site.resolve("ae.lock"),
        "{\"components\":{\"roads\":\"sha256:abc\",\"blocks\":\"sha256:def\"},\"libraries\":{}}");
    Files.writeString(site.resolve("site.ae"), "site city {\n uses = [\"other\"]\n}\n");
    assertEquals(List.of("blocks", "roads"), SiteComponents.read(site));
  }

  @Test
  void readsSiteUsesWhenNoLockExistsAndIgnoresComments() throws Exception {
    Files.writeString(
        site.resolve("site.ae"),
        """
        // uses = ["not_real"]
        /*
          uses = ["also_not_real"]
        */
        site city {
          uses = ["roads", /* declared here */ "blocks"] // note
        }
        """);
    assertEquals(List.of("blocks", "roads"), SiteComponents.read(site));
  }

  @Test
  void unreadableOrMalformedDeclarationsDoNotBecomeDeadRows() throws Exception {
    assertEquals(List.of(), SiteComponents.read(site));
    Files.writeString(site.resolve("ae.lock"), "{}");
    assertEquals(List.of(), SiteComponents.read(site));
    Files.writeString(site.resolve("ae.lock"), "null");
    assertEquals(List.of(), SiteComponents.read(site));
    Files.writeString(site.resolve("ae.lock"), "{\"components\":{\"x\":1},\"components\":{}}");
    assertEquals(List.of(), SiteComponents.read(site));
  }
}
