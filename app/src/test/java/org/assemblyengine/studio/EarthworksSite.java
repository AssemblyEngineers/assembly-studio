package org.assemblyengine.studio;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.settings.StudioPreferences;

/// A disposable copy of the pinned Earthworks site. Job and plan histories refer to paths and
/// engine sessions in the original run, so they never travel with the design.
public record EarthworksSite(Path site, Path engine, String studioModuleDigest) {
  private static final String FIXTURE_OVERRIDE = "AE_EARTHWORKS_FIXTURE";
  private static final String COMPONENT_OVERRIDE = "AE_EARTHWORKS_COMPONENT";
  private static final String SHA256 = "sha256:";

  public enum Contents {
    SAVED,
    UNSOLVED,
    SAVED_WITHOUT_STUDIO_STATE;

    boolean includes(Path relative) {
      if (relative.startsWith(".ae/jobs") || relative.startsWith(".ae/plans")) return false;
      return switch (this) {
        case SAVED -> true;
        case UNSOLVED ->
            !relative.startsWith("data/solved") && !relative.startsWith("data/stores/earthworks");
        case SAVED_WITHOUT_STUDIO_STATE -> !relative.startsWith(".ae/studio");
      };
    }
  }

  /// The file and the SHA-256 of its bytes at discovery.
  public record Component(Path jar, String sha256) {}

  /// Some tests borrow only the fixture's inputs. Each consumer checks the files it needs.
  public static Path source() throws IOException {
    return source(earthworksBuild(), System.getenv(FIXTURE_OVERRIDE));
  }

  private static Path source(Path build, String fixtureOverride) throws IOException {
    if (!configured(fixtureOverride)) return build.resolve("fixture");
    var fixture = Path.of(fixtureOverride).toAbsolutePath().normalize();
    if (!Files.isDirectory(fixture))
      throw new IOException(FIXTURE_OVERRIDE + " must name a directory: " + fixture);
    return fixture;
  }

  /// Catalog tests can load a Studio module without a live engine. A configured component wins,
  /// then the fixture's pinned bytes, then a standalone sibling build if no fixture was requested.
  public static Optional<Component> component() throws IOException {
    return component(
        earthworksBuild(), System.getenv(FIXTURE_OVERRIDE), System.getenv(COMPONENT_OVERRIDE));
  }

  static Optional<Component> component(Path build, String fixtureOverride, String componentOverride)
      throws IOException {
    if (configured(componentOverride)) {
      var jar = Path.of(componentOverride).toAbsolutePath().normalize();
      requireFile(jar, COMPONENT_OVERRIDE);
      return Optional.of(new Component(jar, sha256(jar)));
    }
    var fixture = source(build, fixtureOverride);
    var pinned = lockedComponent(fixture, configured(fixtureOverride));
    if (pinned.isPresent()) return pinned;
    var jar = build.resolve("libs/earthworks.jar");
    return Files.isRegularFile(jar)
        ? Optional.of(new Component(jar, sha256(jar)))
        : Optional.empty();
  }

  private static Path earthworksBuild() {
    return TestEngine.projectRoot().resolve("../assembly-earthworks/build").normalize();
  }

  private static boolean configured(String override) {
    return override != null && !override.isBlank();
  }

  public static EarthworksSite copyTo(Path destination) throws IOException {
    return copyTo(destination, Contents.SAVED);
  }

  public static EarthworksSite copyTo(Path destination, Contents contents) throws IOException {
    return copyTo(destination, contents, false);
  }

  /// Tests that opt into a live workstation workflow require the fixture and runtime to be present.
  public static EarthworksSite copyRequiredTo(Path destination) throws IOException {
    return copyTo(destination, Contents.SAVED, true);
  }

  private static EarthworksSite copyTo(Path destination, Contents contents, boolean required)
      throws IOException {
    var override = System.getenv(FIXTURE_OVERRIDE);
    var source = source(earthworksBuild(), override);
    if (!required && !configured(override))
      assumeTrue(
          Files.isRegularFile(source.resolve("ae.lock")),
          "Build the Earthworks fixture with ae.lock");
    var component = lockedComponent(source, true).orElseThrow();
    var engine = TestEngine.earthworksRuntime().resolve("ae").toAbsolutePath().normalize();
    var message = "Install the pinned Earthworks runtime: " + engine;
    boolean executable = Files.isExecutable(engine);
    if (required && !executable) throw new IOException(message);
    assumeTrue(executable, message);
    return copy(source, destination, contents, engine, component.sha256());
  }

  private static EarthworksSite copy(
      Path source, Path destination, Contents contents, Path engine, String digest)
      throws IOException {
    try (var files = Files.walk(source)) {
      for (var file : files.toList()) {
        var relative = source.relativize(file);
        if (!contents.includes(relative)) continue;
        var copy = destination.resolve(relative);
        if (Files.isDirectory(file)) Files.createDirectories(copy);
        else Files.copy(file, copy);
      }
    }
    return new EarthworksSite(destination.toRealPath(), engine, digest);
  }

  private static Optional<Component> lockedComponent(Path site, boolean required)
      throws IOException {
    var lock = site.resolve("ae.lock");
    if (!required && Files.notExists(lock)) return Optional.empty();
    var digest = lockedDigest(lock);
    var jar = site.resolve(".ae/components").resolve(digest + ".jar");
    if (!required && Files.notExists(jar)) return Optional.empty();
    requireFile(jar, "ae.lock");
    var actual = sha256(jar);
    if (!digest.equals(actual))
      throw new IOException(
          "Earthworks component SHA-256 does not match ae.lock: " + jar + ", found " + actual);
    return Optional.of(new Component(jar, digest));
  }

  private static String lockedDigest(Path lock) throws IOException {
    Object contents;
    try {
      contents = Json.parse(Files.readString(lock));
    } catch (IllegalArgumentException malformed) {
      throw new IOException("Invalid Earthworks lock file: " + lock, malformed);
    }
    if (contents instanceof Map<?, ?> object
        && object.get("components") instanceof Map<?, ?> pins
        && pins.get("earthworks") instanceof String pin
        && pin.matches(SHA256 + "[0-9a-f]{64}")) return pin.substring(SHA256.length());
    throw new IOException("No pinned Earthworks component in " + lock);
  }

  private static void requireFile(Path file, String selection) throws IOException {
    if (!Files.isRegularFile(file))
      throw new IOException(selection + " requires a regular file: " + file);
  }

  private static String sha256(Path file) throws IOException {
    try {
      return HexFormat.of()
          .formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
    } catch (NoSuchAlgorithmException unavailable) {
      throw new AssertionError("JDK lacks SHA-256", unavailable);
    }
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
