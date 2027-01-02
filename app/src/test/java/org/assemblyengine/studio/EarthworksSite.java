package org.assemblyengine.studio;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import org.assemblyengine.studio.settings.StudioPreferences;

/// A disposable copy of the pinned Earthworks site.
public record EarthworksSite(Path site, Path engine, String studioModuleDigest) {
  private static final String ID = "earthworks";
  private static final String FIXTURE_OVERRIDE = "AE_EARTHWORKS_FIXTURE";
  private static final String COMPONENT_OVERRIDE = "AE_EARTHWORKS_COMPONENT";
  private static final Pattern VANILLA_LOCK =
      Pattern.compile("(\"vanilla_1_20_1\"\\s*:\\s*\"sha256:)[0-9a-f]{64}(?=\")");

  public enum Contents {
    SAVED,
    UNSOLVED,
    SAVED_WITHOUT_STUDIO_STATE;

    boolean includes(Path relative) {
      if (!FixtureSite.travels(relative)) return false;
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
    return fixture().source();
  }

  /// Catalog tests can load a Studio module without a live engine. A configured component wins,
  /// then the fixture's pinned bytes, then a standalone sibling build if no fixture was requested.
  public static Optional<Component> component() throws IOException {
    var fixture = fixture();
    return component(fixture.build(), fixture.override(), System.getenv(COMPONENT_OVERRIDE));
  }

  static Optional<Component> component(Path build, String fixtureOverride, String componentOverride)
      throws IOException {
    if (configured(componentOverride)) {
      var jar = Path.of(componentOverride).toAbsolutePath().normalize();
      FixtureSite.requireFile(jar, COMPONENT_OVERRIDE);
      return Optional.of(new Component(jar, FixtureSite.sha256(jar)));
    }
    var fixture = new FixtureSite(ID, FIXTURE_OVERRIDE, build, fixtureOverride);
    var pinned = fixture.pinned(fixture.source(), fixture.named());
    if (pinned.isPresent()) return pinned.map(pin -> new Component(pin.jar(), pin.sha256()));
    var jar = build.resolve("libs/earthworks.jar");
    return Files.isRegularFile(jar)
        ? Optional.of(new Component(jar, FixtureSite.sha256(jar)))
        : Optional.empty();
  }

  private static FixtureSite fixture() {
    return FixtureSite.sibling(ID, FIXTURE_OVERRIDE, "assembly-earthworks");
  }

  private static boolean configured(String override) {
    return override != null && !override.isBlank();
  }

  public static EarthworksSite copyTo(Path destination) throws IOException {
    return copyTo(destination, Contents.SAVED);
  }

  public static EarthworksSite copyTo(Path destination, Contents contents) throws IOException {
    return copyTo(destination, contents, false, false);
  }

  /// Tests that opt into a live workstation workflow require the fixture and runtime to be present.
  public static EarthworksSite copyRequiredTo(Path destination) throws IOException {
    return copyTo(destination, Contents.SAVED, true, false);
  }

  /// For a test that opens a world and neither needs a `site.ae` folder nor converts one: a fixture
  /// that is a world stays as Earthworks built it. An older fixture is copied as `copyTo` does.
  public static EarthworksSite copyAsBuiltTo(Path destination) throws IOException {
    return copyAsBuiltTo(destination, Contents.SAVED);
  }

  public static EarthworksSite copyAsBuiltTo(Path destination, Contents contents)
      throws IOException {
    return copyTo(destination, contents, false, true);
  }

  public static EarthworksSite copyRequiredAsBuiltTo(Path destination) throws IOException {
    return copyTo(destination, Contents.SAVED, true, true);
  }

  private static EarthworksSite copyTo(
      Path destination, Contents contents, boolean required, boolean asBuilt) throws IOException {
    var fixture = fixture();
    var source = fixture.built(required);
    var component = fixture.pinned(source, true).orElseThrow();
    var engine = TestEngine.earthworksRuntime().resolve("ae").toAbsolutePath().normalize();
    var message = "Install the pinned Earthworks runtime: " + engine;
    boolean executable = Files.isExecutable(engine);
    if (required && !executable) throw new IOException(message);
    assumeTrue(executable, message);
    var site =
        asBuilt
            ? FixtureSite.copyAsBuilt(source, destination, contents::includes)
            : FixtureSite.copy(source, destination, contents::includes);
    return new EarthworksSite(site, engine, component.sha256());
  }

  /// This site with the last Engine that serves the `site.ae` it holds. Without it the site has to
  /// be converted to a world before an engine opens it.
  ///
  /// The fixture may lock a vanilla component that is newer than that Engine and that it cannot
  /// load. The site gets the one the Engine ships, as it had when that Engine was last used on it.
  public EarthworksSite withOldSiteEngine() throws IOException {
    var old = TestEngine.oldSiteRuntime().resolve("ae").toAbsolutePath().normalize();
    assumeTrue(Files.isExecutable(old), "run :app:installOldSiteEngine, no Engine at " + old);
    lockVanilla(old.resolveSibling("packs/vanilla-1.20.1/vanilla-1.20.1.jar"));
    return new EarthworksSite(site, old, studioModuleDigest);
  }

  private void lockVanilla(Path jar) throws IOException {
    var digest = FixtureSite.sha256(jar);
    var lock = site.resolve("ae.lock");
    var entry = VANILLA_LOCK.matcher(Files.readString(lock));
    if (!entry.find()) throw new IOException("No vanilla component is locked in " + lock);
    Files.copy(
        jar,
        site.resolve(".ae/components").resolve(digest + ".jar"),
        StandardCopyOption.REPLACE_EXISTING);
    Files.writeString(lock, entry.replaceFirst("$1" + digest));
  }

  public StudioPreferences preferences(Path state) throws IOException {
    return preferences(state, site, studioModuleDigest, engine);
  }

  public static StudioPreferences preferences(
      Path state, Path site, String consentDigest, Path engine) throws IOException {
    var consented = consentDigest == null ? List.<String>of() : List.of(consentDigest);
    return FixtureSite.preferences(state, site, engine, consented);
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
