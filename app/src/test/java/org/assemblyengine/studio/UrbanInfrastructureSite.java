package org.assemblyengine.studio;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.lang.module.ModuleDescriptor.Version;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.jar.JarFile;
import org.assemblyengine.studio.settings.StudioPreferences;

/// A disposable copy of Urban Infrastructure's offline fixture site, which pins Urban
/// Infrastructure and the Earthworks it requires. Run `./gradlew fixtureSite` in
/// `assembly-urban-infrastructure` to build it.
public record UrbanInfrastructureSite(
    Path site, String earthworksDigest, String urbanInfrastructureDigest) {
  private static final String VARIABLE = "AE_URBAN_INFRASTRUCTURE_FIXTURE";

  /// Copies the generated site into `destination`. Skips the test when none is named or built.
  public static UrbanInfrastructureSite copyTo(Path destination) throws IOException {
    return copyTo(
        destination,
        FixtureSite.sibling("urban_infrastructure", VARIABLE, "assembly-urban-infrastructure"));
  }

  /// As [#copyTo(Path)], for a test of behavior that Urban Infrastructure has since `oldest`. An
  /// older fixture skips the test and says so, or fails it when the variable names that fixture.
  public static UrbanInfrastructureSite copyTo(Path destination, Version oldest)
      throws IOException {
    return copyTo(
        destination,
        oldest,
        FixtureSite.sibling("urban_infrastructure", VARIABLE, "assembly-urban-infrastructure"));
  }

  static UrbanInfrastructureSite copyTo(Path destination, Version oldest, FixtureSite urban)
      throws IOException {
    var source = urban.built(false);
    var found = version(urban.pinned(source, true).orElseThrow().jar());
    if (found.isEmpty() || found.get().compareTo(oldest) < 0) {
      var older =
          "This test needs Urban Infrastructure %s or newer, and the fixture at %s holds %s. Build it again with ./gradlew fixtureSite."
              .formatted(
                  oldest, source, found.map(Version::toString).orElse("one without a version"));
      assumeTrue(urban.named(), older);
      throw new IOException(older);
    }
    return copyTo(destination, urban);
  }

  /// The version a component's build writes in its manifest, which the first builds did not do.
  private static Optional<Version> version(Path jar) throws IOException {
    try (var component = new JarFile(jar.toFile())) {
      return Optional.ofNullable(component.getManifest())
          .map(manifest -> manifest.getMainAttributes().getValue("Implementation-Version"))
          .map(Version::parse);
    }
  }

  static UrbanInfrastructureSite copyTo(Path destination, FixtureSite urban) throws IOException {
    var source = urban.built(false);
    var earthworks =
        new FixtureSite("earthworks", urban.variable(), urban.build(), urban.override());
    var earthworksDigest = earthworks.pinned(source, true).orElseThrow().sha256();
    var urbanDigest = urban.pinned(source, true).orElseThrow().sha256();
    var site = FixtureSite.copy(source, destination, FixtureSite::travels);
    return new UrbanInfrastructureSite(site, earthworksDigest, urbanDigest);
  }

  /// Preferences for a window that asks about neither module, since both are already allowed.
  public StudioPreferences consentedPreferences(Path state) throws IOException {
    return FixtureSite.preferences(
        state, site, null, List.of(earthworksDigest, urbanInfrastructureDigest));
  }

  /// Preferences for a window that has yet to ask about either module.
  public StudioPreferences preferences(Path state) throws IOException {
    return FixtureSite.preferences(state, site, null, List.of());
  }
}
