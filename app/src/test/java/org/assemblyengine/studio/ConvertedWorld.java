package org.assemblyengine.studio;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/// A site folder as a newer version of Assembly leaves it: `world.ae`, an assembly folder with
/// `assembly.ae`, and no `site.ae`. Written here by hand, since Studio reads neither file.
public final class ConvertedWorld {
  private ConvertedWorld() {}

  public static Path convert(Path folder) throws IOException {
    Files.createDirectories(folder);
    Files.deleteIfExists(folder.resolve("site.ae"));
    Files.writeString(folder.resolve("world.ae"), "world hall {\n  language = 1\n}\n");
    var assembly = Files.createDirectories(folder.resolve("hall"));
    Files.writeString(assembly.resolve("assembly.ae"), "assembly hall {\n}\n");
    return folder;
  }
}
