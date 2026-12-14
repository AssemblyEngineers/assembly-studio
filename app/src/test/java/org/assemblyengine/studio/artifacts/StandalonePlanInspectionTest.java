package org.assemblyengine.studio.artifacts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StandalonePlanInspectionTest {
  @TempDir Path temporary;

  @Test
  void inspectsCompletePlanAtUnrelatedLocation() throws Exception {
    Path directory = copyPlan("one-box");

    var result = PlanInspection.inspectDirectory(directory);

    assertEquals(PlanInspection.Status.UNVERIFIED, result.status(), result.reason());
    assertNotNull(result.manifest());
    assertEquals(directory.getFileName().toString(), result.manifest().planId());
  }

  @Test
  void refusesInvalidDirectoryNameAndSelectedSymlinks() throws Exception {
    Path invalidName = Files.createDirectory(temporary.resolve("not-a-plan"));
    assertEquals(
        PlanInspection.Status.REFUSED, PlanInspection.inspectDirectory(invalidName).status());

    Path plan = copyPlan("one-box");
    Path parent = Files.createDirectory(temporary.resolve("linked-parent"));
    Path link = parent.resolve(plan.getFileName());
    Files.createSymbolicLink(link, plan);
    assertEquals(PlanInspection.Status.REFUSED, PlanInspection.inspectDirectory(link).status());
  }

  @Test
  void distinguishesAbsentManifestAndMalformedCompanionChecksum() throws Exception {
    Path absent = Files.createDirectory(temporary.resolve("p-0000000000000000"));
    assertEquals(PlanInspection.Status.ABSENT, PlanInspection.inspectDirectory(absent).status());

    Path plan = copyPlan("one-box");
    Path manifest = plan.resolve("manifest.json");
    Files.writeString(manifest, Files.readString(manifest).replace("sha256:", "invalid:"));
    assertEquals(PlanInspection.Status.MALFORMED, PlanInspection.inspectDirectory(plan).status());
  }

  @Test
  void reportsOlderFormatWithoutChangingTheMalformedResultShape() throws Exception {
    Path plan = copyPlan("one-box");
    Path manifest = plan.resolve("manifest.json");
    Files.writeString(
        manifest, Files.readString(manifest).replace("\"order.json\"", "\"order.json.gz\""));
    var declared = PlanInspection.inspectDirectory(plan);
    assertEquals(PlanInspection.Status.MALFORMED, declared.status());
    assertNull(declared.manifest());
    assertTrue(declared.usesOlderFormat());
    assertTrue(declared.reason().endsWith("order.json.gz"));
  }

  private Path copyPlan(String fixture) throws Exception {
    Path source = fixtureRoot().resolve(fixture).resolve(".ae/plans");
    Path plan;
    try (var children = Files.newDirectoryStream(source)) {
      plan = children.iterator().next();
    }
    Path destination = temporary.resolve(plan.getFileName());
    try (var paths = Files.walk(plan)) {
      for (Path path : paths.toList()) {
        Path target = destination.resolve(plan.relativize(path).toString());
        if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) Files.createDirectories(target);
        else Files.copy(path, target, StandardCopyOption.COPY_ATTRIBUTES);
      }
    }
    return destination;
  }

  private Path fixtureRoot() throws URISyntaxException {
    return Path.of(getClass().getResource("/contracts/plan-directory").toURI());
  }
}
