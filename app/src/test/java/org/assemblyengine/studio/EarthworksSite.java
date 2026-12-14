package org.assemblyengine.studio;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.settings.StudioPreferences;

/// A disposable copy of the pinned Earthworks site. Job and plan histories refer to paths and
/// engine sessions in the original run, so they never travel with the design.
public record EarthworksSite(Path site, Path engine, String studioModuleDigest) {
  public enum Contents {
    SAVED,
    UNSOLVED;

    boolean includes(Path relative) {
      if (relative.startsWith(".ae/jobs") || relative.startsWith(".ae/plans")) return false;
      return this == SAVED
          || !relative.startsWith("data/solved") && !relative.startsWith("data/stores/earthworks");
    }
  }

  public static Path source() {
    var configured = System.getenv("AE_EARTHWORKS_FIXTURE");
    if (configured != null && !configured.isBlank()) return Path.of(configured);
    return TestEngine.projectRoot().resolve("../assembly-earthworks/build/fixture").normalize();
  }

  public static EarthworksSite copyTo(Path destination) throws IOException {
    return copyTo(destination, Contents.SAVED);
  }

  public static EarthworksSite copyTo(Path destination, Contents contents) throws IOException {
    var source = source();
    var engine = TestEngine.earthworksRuntime().resolve("ae").toAbsolutePath().normalize();
    assumeTrue(
        Files.isExecutable(engine) && Files.isRegularFile(source.resolve("ae.lock")),
        "Build the Earthworks fixture with its pinned engine");
    try (var files = Files.walk(source)) {
      for (var file : files.toList()) {
        var relative = source.relativize(file);
        if (!contents.includes(relative)) continue;
        var copy = destination.resolve(relative);
        if (Files.isDirectory(file)) Files.createDirectories(copy);
        else Files.copy(file, copy);
      }
    }
    var site = destination.toRealPath();
    var pins = Json.object(Json.object(Json.read(site.resolve("ae.lock"))).get("components"));
    if (!(pins.get("earthworks") instanceof String pin) || !pin.matches("sha256:[0-9a-f]{64}"))
      throw new IOException("The fixture has no pinned Earthworks component in ae.lock");
    return new EarthworksSite(site, engine, pin.substring("sha256:".length()));
  }

  public StudioPreferences preferences(Path state) throws IOException {
    return preferences(state, site, studioModuleDigest, engine);
  }

  public static StudioPreferences preferences(
      Path state, Path site, String consentDigest, Path engine) throws IOException {
    Files.createDirectories(state);
    if (consentDigest != null) {
      var consent = Files.createDirectories(state.resolve("extension-consent"));
      Files.writeString(consent.resolve(consentDigest + ".decision"), "allowed\n");
    }
    var preferences = new StudioPreferences(state.resolve("preferences.properties"));
    preferences.setSiteTrust(site, engine != null);
    if (engine != null) preferences.setEnginePath(engine);
    return preferences;
  }

  /// The site supplies exactly one world snapshot and one block list. Directory order must never
  /// choose between competing inputs on a reused fixture.
  public static Path inputFile(Path directory) throws IOException {
    try (var files = Files.list(directory)) {
      var inputs =
          files
              .filter(file -> file.getFileName().toString().matches("[0-9a-f]{64}\\.json"))
              .sorted()
              .toList();
      if (inputs.size() != 1)
        throw new IOException("Expected one saved input in " + directory + ", found " + inputs);
      return inputs.getFirst();
    }
  }

  public static String digest(Path directory) throws IOException {
    return inputFile(directory).getFileName().toString().substring(0, 64);
  }

  public static String selector(Path directory) throws IOException {
    return digest(directory).substring(0, 12);
  }
}
