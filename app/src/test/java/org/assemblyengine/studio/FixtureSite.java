package org.assemblyengine.studio;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.settings.StudioPreferences;

/// A site that an extension's sibling checkout generates, and the pin of one component in it. A
/// test copies the site before it uses it and never writes to the generated one.
///
/// @param component the id whose pin in `ae.lock` names the component's bytes
/// @param variable the environment variable that names a generated site somewhere else
/// @param build the sibling's build directory, which holds the generated site as `fixture`
/// @param override the value of the variable, or null to use the sibling's site
public record FixtureSite(String component, String variable, Path build, String override) {
  private static final String SHA256 = "sha256:";

  /// The file and the SHA-256 of its bytes at discovery.
  public record Pin(Path jar, String sha256) {}

  /// The fixture of the checkout named `sibling`, beside this one, unless `variable` names another.
  public static FixtureSite sibling(String component, String variable, String sibling) {
    var build = TestEngine.projectRoot().resolve("..").resolve(sibling).resolve("build");
    return new FixtureSite(component, variable, build.normalize(), System.getenv(variable));
  }

  /// Whether the variable names a site. A site named this way is never skipped.
  public boolean named() {
    return override != null && !override.isBlank();
  }

  /// The directory the variable names, or else the sibling's, which need not have been built.
  public Path source() throws IOException {
    if (!named()) return build.resolve("fixture");
    var fixture = Path.of(override).toAbsolutePath().normalize();
    if (!Files.isDirectory(fixture))
      throw new IOException(variable + " must name a directory: " + fixture);
    return fixture;
  }

  /// The site to copy. Skips the test when no site is named or required and the sibling has not
  /// built one.
  public Path built(boolean required) throws IOException {
    var source = source();
    if (!required && !named())
      assumeTrue(
          Files.isRegularFile(source.resolve("ae.lock")),
          "Build the " + component + " fixture, or set " + variable);
    return source;
  }

  /// The component `site` pins, with its bytes checked. An optional pin is empty when the lock or
  /// the jar is not there, and a pin that does not match its jar is always an error.
  public Optional<Pin> pinned(Path site, boolean required) throws IOException {
    var lock = site.resolve("ae.lock");
    if (!required && Files.notExists(lock)) return Optional.empty();
    var digest = lockedDigest(lock);
    var jar = site.resolve(".ae/components").resolve(digest + ".jar");
    if (!required && Files.notExists(jar)) return Optional.empty();
    requireFile(jar, "ae.lock");
    var actual = sha256(jar);
    if (!digest.equals(actual))
      throw new IOException(
          component + " component SHA-256 does not match ae.lock: " + jar + ", found " + actual);
    return Optional.of(new Pin(jar, digest));
  }

  private String lockedDigest(Path lock) throws IOException {
    Object contents;
    try {
      contents = Json.parse(Files.readString(lock));
    } catch (IllegalArgumentException malformed) {
      throw new IOException("Invalid " + component + " lock file: " + lock, malformed);
    }
    if (contents instanceof Map<?, ?> object
        && object.get("components") instanceof Map<?, ?> pins
        && pins.get(component) instanceof String pin
        && pin.matches(SHA256 + "[0-9a-f]{64}")) return pin.substring(SHA256.length());
    throw new IOException("No pinned " + component + " component in " + lock);
  }

  /// Job and plan histories refer to paths and engine sessions in the original run, so they never
  /// travel with the design.
  public static boolean travels(Path relative) {
    return !relative.startsWith(".ae/jobs") && !relative.startsWith(".ae/plans");
  }

  /// Copies what `includes` of `source` and answers the real path of the copy.
  public static Path copy(Path source, Path destination, Predicate<Path> includes)
      throws IOException {
    try (var files = Files.walk(source)) {
      for (var file : files.toList()) {
        var relative = source.relativize(file);
        if (!includes.test(relative)) continue;
        var copy = destination.resolve(relative);
        if (Files.isDirectory(file)) Files.createDirectories(copy);
        else Files.copy(file, copy);
      }
    }
    return destination.toRealPath();
  }

  /// Preferences in `state` for `site`, trusted when there is an engine, with each of the
  /// `consented` component digests already allowed to load.
  public static StudioPreferences preferences(
      Path state, Path site, Path engine, List<String> consented) throws IOException {
    Files.createDirectories(state);
    for (var digest : consented) {
      var consent = Files.createDirectories(state.resolve("extension-consent"));
      Files.writeString(consent.resolve(digest + ".decision"), "allowed\n");
    }
    var preferences = new StudioPreferences(state.resolve("preferences.properties"));
    preferences.setSiteTrust(site, engine != null);
    if (engine != null) preferences.setEnginePath(engine);
    return preferences;
  }

  static void requireFile(Path file, String selection) throws IOException {
    if (!Files.isRegularFile(file))
      throw new IOException(selection + " requires a regular file: " + file);
  }

  static String sha256(Path file) throws IOException {
    try {
      return HexFormat.of()
          .formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
    } catch (NoSuchAlgorithmException unavailable) {
      throw new AssertionError("JDK lacks SHA-256", unavailable);
    }
  }
}
