package org.assemblyengine.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.module.ModuleDescriptor.Version;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.jar.Attributes;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opentest4j.TestAbortedException;

class UrbanInfrastructureSiteTest {
  private static final String SHA256 =
      "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
  private static final String VARIABLE = "AE_URBAN_INFRASTRUCTURE_FIXTURE";

  private static final Version OLDEST = Version.parse("0.2.0");

  @TempDir Path temporary;

  @Test
  void anUnbuiltSiblingFixtureSkipsTheTest() {
    assertThrows(
        TestAbortedException.class,
        () -> UrbanInfrastructureSite.copyTo(temporary.resolve("copy"), urban(null)));
  }

  @Test
  void aNamedDirectoryThatIsMissingIsAnError() {
    var missing = temporary.resolve("missing").toString();
    var failure =
        assertThrows(
            IOException.class,
            () -> UrbanInfrastructureSite.copyTo(temporary.resolve("copy"), urban(missing)));
    assertTrue(failure.getMessage().contains(VARIABLE), failure.getMessage());
  }

  @Test
  void aNamedSiteWithoutAPinIsAnError() throws IOException {
    var fixture = Files.createDirectories(temporary.resolve("named"));
    assertThrows(
        IOException.class,
        () -> UrbanInfrastructureSite.copyTo(temporary.resolve("copy"), urban(fixture.toString())));
  }

  @Test
  void eitherModuleWithOtherBytesThanItsPinIsAnError() throws IOException {
    var fixture = fixture(temporary.resolve("named"));
    var jar = fixture.resolve(".ae/components/" + SHA256 + ".jar");
    Files.writeString(jar, "different bytes");
    var earthworks =
        assertThrows(
            IOException.class,
            () ->
                UrbanInfrastructureSite.copyTo(
                    temporary.resolve("copy"), urban(fixture.toString())));
    assertTrue(earthworks.getMessage().startsWith("earthworks component SHA-256"));

    // Earthworks now matches, and Urban Infrastructure pins bytes that are not there.
    Files.writeString(jar, "abc");
    write(fixture.resolve("ae.lock"), lock(SHA256, "0".repeat(64)));
    write(fixture.resolve(".ae/components/" + "0".repeat(64) + ".jar"), "abc");
    var urban =
        assertThrows(
            IOException.class,
            () ->
                UrbanInfrastructureSite.copyTo(
                    temporary.resolve("copy"), urban(fixture.toString())));
    assertTrue(urban.getMessage().startsWith("urban_infrastructure component SHA-256"));
  }

  @Test
  void theBuiltSiteIsCopiedWithoutItsRunHistories() throws IOException {
    var fixture = fixture(temporary.resolve("build/fixture"));
    write(fixture.resolve(".ae/jobs/one.json"), "{}");
    write(fixture.resolve(".ae/plans/one.json"), "{}");

    var copy = UrbanInfrastructureSite.copyTo(temporary.resolve("copy"), urban(null));

    assertEquals(SHA256, copy.earthworksDigest());
    assertEquals(SHA256, copy.urbanInfrastructureDigest());
    assertTrue(Files.isRegularFile(copy.site().resolve(".ae/components/" + SHA256 + ".jar")));
    assertFalse(Files.exists(copy.site().resolve(".ae/jobs")));
    assertFalse(Files.exists(copy.site().resolve(".ae/plans")));
  }

  @Test
  void anOlderNamedFixtureIsAnErrorThatNamesBothVersions() throws IOException {
    for (var old : List.of("0.1.0", "")) {
      var fixture = versioned(temporary.resolve("named" + old), old);
      var failure =
          assertThrows(
              IOException.class,
              () ->
                  UrbanInfrastructureSite.copyTo(
                      temporary.resolve("copy"), OLDEST, urban(fixture.toString())));
      assertTrue(failure.getMessage().contains("0.2.0 or newer"), failure.getMessage());
      assertTrue(
          failure.getMessage().contains(old.isEmpty() ? "without a version" : old),
          failure.getMessage());
    }
  }

  @Test
  void anOlderBuiltFixtureSkipsTheTest() throws IOException {
    versioned(temporary.resolve("build/fixture"), "0.1.0");
    var skipped =
        assertThrows(
            TestAbortedException.class,
            () -> UrbanInfrastructureSite.copyTo(temporary.resolve("copy"), OLDEST, urban(null)));
    assertTrue(skipped.getMessage().contains("0.1.0"), skipped.getMessage());
  }

  @Test
  void aFixtureOfTheOldestVersionOrANewerOneIsCopied() throws IOException {
    for (var version : List.of("0.2.0", "0.10.0")) {
      var fixture = versioned(temporary.resolve("named" + version), version);
      var copy =
          UrbanInfrastructureSite.copyTo(
              temporary.resolve("copy" + version), OLDEST, urban(fixture.toString()));
      assertTrue(Files.isRegularFile(copy.site().resolve("ae.lock")));
    }
  }

  /// A fixture whose components carry `version` in their manifest, or none when it is empty.
  private static Path versioned(Path fixture, String version) throws IOException {
    var manifest = new Manifest();
    manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
    if (!version.isEmpty())
      manifest.getMainAttributes().put(Attributes.Name.IMPLEMENTATION_VERSION, version);
    var components = Files.createDirectories(fixture.resolve(".ae/components"));
    var jar = components.resolve("component.jar");
    new JarOutputStream(Files.newOutputStream(jar), manifest).close();
    var digest = FixtureSite.sha256(jar);
    Files.move(jar, components.resolve(digest + ".jar"));
    write(fixture.resolve("ae.lock"), lock(digest, digest));
    return fixture;
  }

  private FixtureSite urban(String override) {
    return new FixtureSite("urban_infrastructure", VARIABLE, temporary.resolve("build"), override);
  }

  private static Path fixture(Path fixture) throws IOException {
    write(fixture.resolve("ae.lock"), lock(SHA256, SHA256));
    write(fixture.resolve(".ae/components/" + SHA256 + ".jar"), "abc");
    return fixture;
  }

  private static String lock(String earthworks, String urban) {
    return """
    {"components":{"earthworks":"sha256:%s","urban_infrastructure":"sha256:%s"},"libraries":{}}
    """
        .formatted(earthworks, urban);
  }

  private static void write(Path target, String text) throws IOException {
    Files.createDirectories(target.getParent());
    Files.writeString(target, text);
  }
}
