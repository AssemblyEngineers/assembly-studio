package org.assemblyengine.studio;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;

/// Locates the installed Engine used by live Studio tests.
public final class TestEngine {
  private static final Path RUNTIME_TOOLS = Path.of("tools", "engine-runtime");

  private TestEngine() {}

  public static Path runtime() {
    return runtime(null);
  }

  public static Path earthworksRuntime() {
    return runtime(System.getenv("AE_EARTHWORKS_RUNTIME"));
  }

  /// The last Engine that serves a `site.ae` folder, which Studio still opens with such an Engine.
  /// The overrides of the pinned Engine don't apply, since those name one that refuses the folder.
  /// `./gradlew :app:installOldSiteEngine` installs it.
  public static Path oldSiteRuntime() {
    var override = System.getenv("AE_OLD_SITE_TEST_RUNTIME");
    if (override != null && !override.isBlank())
      return Path.of(override).toAbsolutePath().normalize();
    return pinned("test-runtimes", "old-site-revision");
  }

  public static Path projectRoot() {
    var configured = System.getProperty("studio.root");
    if (configured != null) return Path.of(configured).toAbsolutePath().normalize();
    var workingDirectory = Path.of("").toAbsolutePath();
    for (var directory = workingDirectory; directory != null; directory = directory.getParent()) {
      if (Files.isDirectory(directory.resolve(RUNTIME_TOOLS))) return directory;
    }
    return workingDirectory;
  }

  private static Path runtime(String fallbackOverride) {
    var override = System.getenv("AE_TEST_RUNTIME");
    if (override == null || override.isBlank()) override = fallbackOverride;
    if (override != null && !override.isBlank())
      return Path.of(override).toAbsolutePath().normalize();

    return pinned("runtimes", "runtime-revision");
  }

  private static Path pinned(String folder, String pinFile) {
    var runtimes = Path.of(System.getProperty("user.home"), ".config", "assembly-studio", folder);
    var pin = projectRoot().resolve(RUNTIME_TOOLS).resolve(pinFile);
    try {
      var revision = Files.readString(pin).strip();
      if (!revision.matches("[0-9a-fA-F]{7,64}")) {
        throw new IllegalStateException("Expected an Engine Git SHA in " + pin);
      }
      return runtimes.resolve(revision);
    } catch (NoSuchFileException missing) {
      // Live tests use executable checks so a checkout without a pin can still run unit tests.
      return runtimes.resolve(".missing-" + pinFile);
    } catch (IOException failure) {
      throw new UncheckedIOException("Could not read the Engine revision from " + pin, failure);
    }
  }
}
