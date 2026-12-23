package org.assemblyengine.studio;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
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
