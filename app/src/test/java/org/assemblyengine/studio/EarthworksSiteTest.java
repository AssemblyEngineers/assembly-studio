package org.assemblyengine.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EarthworksSiteTest {
  private static final String SHA256 =
      "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";

  @TempDir Path temporary;

  @Test
  void explicitFixtureWinsOverTheSiblingFixtureAndJar() throws IOException {
    var build = temporary.resolve("build");
    var fixture = temporary.resolve("active");
    var pinned = pinnedJar(fixture);
    pinnedJar(build.resolve("fixture"));
    write(build.resolve("libs/earthworks.jar"), "sibling build");

    assertEquals(
        pinned, EarthworksSite.component(build, fixture.toString(), null).orElseThrow().jar());
  }

  @Test
  void explicitComponentWinsAndAMissingOverrideFails() throws IOException {
    var build = temporary.resolve("build");
    var fixture = build.resolve("fixture");
    pinnedJar(fixture);
    var override = write(temporary.resolve("override.jar"), "abc");
    var found =
        EarthworksSite.component(build, fixture.toString(), override.toString()).orElseThrow();
    assertEquals(new EarthworksSite.Component(override, SHA256), found);
    assertThrows(
        IOException.class,
        () -> EarthworksSite.component(build, fixture.toString(), override + ".missing"));
  }

  @Test
  void optionalDiscoveryUsesTheDefaultFixtureThenTheStandaloneBuild() throws IOException {
    var build = temporary.resolve("build");
    assertTrue(EarthworksSite.component(build, null, null).isEmpty());
    var sibling = write(build.resolve("libs/earthworks.jar"), "abc");
    assertEquals(sibling, EarthworksSite.component(build, null, null).orElseThrow().jar());

    var pinned = pinnedJar(build.resolve("fixture"));
    assertEquals(pinned, EarthworksSite.component(build, null, null).orElseThrow().jar());
    Files.delete(pinned);
    assertEquals(sibling, EarthworksSite.component(build, null, null).orElseThrow().jar());
  }

  @Test
  void explicitFixtureNeedsItsLockAndTheJarNamedByIt() throws IOException {
    var build = temporary.resolve("build");
    write(build.resolve("libs/earthworks.jar"), "sibling build");
    var fixture = temporary.resolve("active");
    var other = write(fixture.resolve(".ae/components/other.jar"), "abc");
    var noLock =
        assertThrows(
            IOException.class, () -> EarthworksSite.component(build, fixture.toString(), null));
    assertTrue(noLock.getMessage().contains("ae.lock"), noLock.getMessage());

    var pinned = pinnedJar(fixture);
    Files.delete(pinned);
    var missing =
        assertThrows(
            IOException.class, () -> EarthworksSite.component(build, fixture.toString(), null));
    assertTrue(
        missing.getMessage().contains(pinned.getFileName().toString()), missing.getMessage());
    assertTrue(Files.isRegularFile(other));
  }

  @Test
  void aDigestInTheFilenameCannotVouchForDifferentBytes() throws IOException {
    var build = temporary.resolve("build");
    write(build.resolve("libs/earthworks.jar"), "sibling build");
    var fixture = temporary.resolve("active");
    Files.writeString(pinnedJar(fixture), "different bytes");

    var mismatch =
        assertThrows(
            IOException.class, () -> EarthworksSite.component(build, fixture.toString(), null));
    assertTrue(
        mismatch.getMessage().contains("SHA-256 does not match ae.lock"), mismatch.getMessage());
  }

  private static Path pinnedJar(Path fixture) throws IOException {
    write(
        fixture.resolve("ae.lock"),
        """
        {"components":{"earthworks":"sha256:%s"},"libraries":{}}
        """
            .formatted(SHA256));
    return write(fixture.resolve(".ae/components").resolve(SHA256 + ".jar"), "abc");
  }

  private static Path write(Path target, String text) throws IOException {
    Files.createDirectories(target.getParent());
    return Files.writeString(target, text);
  }
}
