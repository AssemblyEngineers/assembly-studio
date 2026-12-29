package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertFalse;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BlockListTest {
  @Test
  void aFileWithNoBlocksReadsAsNoList(@TempDir Path folder) throws IOException {
    var file = Files.writeString(folder.resolve("blocks.json"), "{}");
    var list = BlockList.read(file, null);
    assertFalse(list.lacks("minecraft:stone"));
  }
}
