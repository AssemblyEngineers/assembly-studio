package org.assemblyengine.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opentest4j.TestAbortedException;

class UrbanInfrastructureSiteTest {
  private static final String SHA256 =
      "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
  private static final String VARIABLE = "AE_URBAN_INFRASTRUCTURE_FIXTURE";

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
