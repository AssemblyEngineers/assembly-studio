package org.assemblyengine.studio.artifacts;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

public final class RealRenderFixture {
  public static final String PLAN = "p-1ff8f4e3e445f169";

  private RealRenderFixture() {}

  public static Path install(Path site) throws Exception {
    Path directory = Files.createDirectories(site.resolve(".ae/plans/" + PLAN + "/renders"));
    for (String name : List.of("renders.json", "iso.change.png", "top.change.png")) {
      try (var input =
          RealRenderFixture.class.getResourceAsStream(
              "/contracts/render-live/" + PLAN + "/renders/" + name)) {
        Files.copy(Objects.requireNonNull(input), directory.resolve(name));
      }
    }
    return directory;
  }
}
