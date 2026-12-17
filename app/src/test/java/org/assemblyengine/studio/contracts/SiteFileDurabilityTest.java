package org.assemblyengine.studio.contracts;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SiteFileDurabilityTest {
  @TempDir Path site;

  @Test
  void aRewrittenSiteFileIsForcedBeforeTheRenameAndItsFolderAfter() throws Exception {
    var file = site.resolve("site.ae");
    Files.writeString(file, "site harbor {\n}\n");
    var text = "site harbor {\n  language = 1\n}\n";

    var order = DiskOrder.record(() -> SiteFile.replace(file, text));

    assertEquals(List.of("forced " + text, "moved", "synced"), order.of(file));
  }
}
