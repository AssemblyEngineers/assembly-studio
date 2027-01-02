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
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.settings.StudioPreferences;

/// A fixture that an extension's sibling checkout generates, and the pin of one component in it. A
/// test copies the fixture before it uses it and never writes to the generated one. It is a
/// `site.ae` folder or a world, whichever the sibling builds.
///
/// @param component the id whose pin in the lock file names the component's bytes
/// @param variable the environment variable that names a generated fixture somewhere else
/// @param build the sibling's build directory, which holds the generated site as `fixture`
/// @param override the value of the variable, or null to use the sibling's site
public record FixtureSite(String component, String variable, Path build, String override) {
  private static final String SHA256 = "sha256:";

  /// The parts of a world's store that a `site.ae` folder has too.
  private static final Set<String> SITE_STORES =
      Set.of("components", "libraries", "registry", "snapshots");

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
          Files.isRegularFile(source.resolve(isWorld(source) ? "world.lock" : "ae.lock")),
          "Build the " + component + " fixture, or set " + variable);
    return source;
  }

  /// The component `site` pins, with its bytes checked. An optional pin is empty when the lock or
  /// the jar is not there, and a pin that does not match its jar is always an error.
  public Optional<Pin> pinned(Path site, boolean required) throws IOException {
    var lock = site.resolve(isWorld(site) ? "world.lock" : "ae.lock");
    if (!required && Files.notExists(lock)) return Optional.empty();
    var digest = lockedDigest(lock);
    var jar = store(site).resolve("components").resolve(digest + ".jar");
    if (!required && Files.notExists(jar)) return Optional.empty();
    var name = lock.getFileName().toString();
    requireFile(jar, name);
    var actual = sha256(jar);
    if (!digest.equals(actual))
      throw new IOException(
          component
              + " component SHA-256 does not match "
              + name
              + ": "
              + jar
              + ", found "
              + actual);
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

  private static boolean isWorld(Path fixture) {
    return Files.exists(fixture.resolve("world.ae"));
  }

  /// Where a fixture keeps its components and saved inputs.
  public static Path store(Path fixture) {
    return fixture.resolve(isWorld(fixture) ? ".ae-world" : ".ae");
  }

  /// The one assembly folder of a world. The tests call their elements `bay.<name>` and stand in
  /// one assembly for one site, so a world with none or several cannot take a site's place.
  static Path assembly(Path world) throws IOException {
    List<String> found;
    try (var entries = Files.list(world)) {
      found =
          entries
              .filter(entry -> Files.isRegularFile(entry.resolve("assembly.ae")))
              .map(entry -> entry.getFileName().toString())
              .sorted()
              .toList();
    }
    if (found.size() == 1) return Path.of(found.getFirst());
    var held =
        found.isEmpty() ? "no assembly folder" : "the assembly folders " + String.join(", ", found);
    throw new IOException(
        "The world at %s has %s, and the tests need exactly one. Build it again with ./gradlew fixtureSite."
            .formatted(world, held));
  }

  /// Where a design or data file of a copied fixture is: in the assembly folder of a world, and at
  /// the root of a `site.ae` folder.
  public static Path inAssembly(Path root, String file) throws IOException {
    return isWorld(root) ? root.resolve(assembly(root)).resolve(file) : root.resolve(file);
  }

  /// Copies what `includes` of `source` as a `site.ae` folder, for the tests that open or convert
  /// one, and answers the real path of the copy. A world is turned back into that form. `includes`
  /// is asked about the path a file has in a `site.ae` folder.
  public static Path copy(Path source, Path destination, Predicate<Path> includes)
      throws IOException {
    if (!isWorld(source)) return copyAsBuilt(source, destination, includes);
    var assembly = assembly(source);
    walk(
        source,
        destination,
        relative -> {
          if (!carriesOver(relative, assembly)) return null;
          var name = siteName(relative, assembly);
          return includes.test(name) ? name : null;
        });
    writeSiteFile(source.resolve("world.ae"), source.resolve(assembly), destination);
    return destination.toRealPath();
  }

  /// As [#copy], but a world stays the world that its extension built.
  public static Path copyAsBuilt(Path source, Path destination, Predicate<Path> includes)
      throws IOException {
    var assembly = isWorld(source) ? assembly(source) : null;
    walk(
        source,
        destination,
        relative -> {
          var name = assembly == null ? relative : siteName(relative, assembly);
          return includes.test(name) ? relative : null;
        });
    return destination.toRealPath();
  }

  /// `target` answers where in `destination` a file of `source` goes, or null to leave it out.
  private static void walk(Path source, Path destination, UnaryOperator<Path> target)
      throws IOException {
    try (var files = Files.walk(source)) {
      for (var file : files.toList()) {
        var relative = target.apply(source.relativize(file));
        if (relative == null) continue;
        var copy = destination.resolve(relative);
        if (Files.isDirectory(file)) Files.createDirectories(copy);
        else Files.copy(file, copy);
      }
    }
  }

  private static Path siteName(Path relative, Path assembly) {
    if (relative.startsWith(assembly)) return assembly.relativize(relative);
    if (relative.startsWith(".ae-world"))
      return Path.of(".ae").resolve(Path.of(".ae-world").relativize(relative));
    return relative.equals(Path.of("world.lock")) ? Path.of("ae.lock") : relative;
  }

  /// The declarations become `site.ae`, and the rest of a world's store means nothing to a site.
  private static boolean carriesOver(Path relative, Path assembly) {
    if (relative.equals(Path.of("world.ae")) || relative.equals(assembly.resolve("assembly.ae")))
      return false;
    if (!relative.startsWith(".ae-world") || relative.getNameCount() == 1) return true;
    return SITE_STORES.contains(relative.getName(1).toString());
  }

  /// A `site.ae` declares in one block what a world declares in `world.ae` and its assembly.
  private static void writeSiteFile(Path worldFile, Path assembly, Path site) throws IOException {
    var world =
        Files.readString(worldFile)
            .replaceFirst("(?m)^world ", "site ")
            .replaceFirst("(?m)^ *format = \\d+\n", "");
    var placed = Files.readString(assembly.resolve("assembly.ae"));
    var settings =
        placed.substring(placed.indexOf('\n', placed.indexOf('{')) + 1, placed.lastIndexOf('}'));
    Files.writeString(
        site.resolve("site.ae"), world.substring(0, world.lastIndexOf('}')) + settings + "}\n");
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
