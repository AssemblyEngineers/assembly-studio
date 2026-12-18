package org.assemblyengine.studio.workspace;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Objects;

public final class OneBoxPlanFixture {
  private OneBoxPlanFixture() {}

  static Path directory() throws Exception {
    var resource =
        Objects.requireNonNull(
            OneBoxPlanFixture.class.getResource("/contracts/plan-directory/one-box/.ae/plans"),
            "Missing one-box plan fixture");
    try (var children = Files.list(Path.of(resource.toURI()))) {
      var plans = children.toList();
      if (plans.size() != 1) throw new AssertionError("Expected one saved plan: " + plans);
      return plans.getFirst();
    }
  }

  public static Path copyDirectoryTo(Path targetParent) throws Exception {
    Path source = directory();
    Path destination = targetParent.resolve(source.getFileName());
    try (var paths = Files.walk(source)) {
      for (Path path : paths.toList()) {
        Path target = destination.resolve(source.relativize(path));
        if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) Files.createDirectories(target);
        else Files.copy(path, target, StandardCopyOption.COPY_ATTRIBUTES);
      }
    }
    return destination;
  }
}
