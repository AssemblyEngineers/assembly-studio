package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import org.assemblyengine.studio.demo.DemoSite;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CommandLinesTest {
  @TempDir Path temporary;

  @Test
  void theFormatCommandsSayTheyCoverKitFiles() throws Exception {
    var site = temporary.toRealPath();
    Files.writeString(site.resolve("site.ae"), "site formats {}\n");
    var lines = new CommandLines(DemoSite.openLocal(site), false, id -> false, () -> null);

    assertEquals(
        "See the exact command before checking design and kit file formatting.",
        lines.line("edit.check-format"));
    assertEquals(
        "See the exact command before formatting design and kit files.", lines.line("edit.format"));
  }
}
