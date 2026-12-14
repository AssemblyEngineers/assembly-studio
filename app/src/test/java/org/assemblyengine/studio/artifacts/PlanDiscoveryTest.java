package org.assemblyengine.studio.artifacts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PlanDiscoveryTest {
  @TempDir Path site;

  @Test
  void distinguishesMissingAndEmptyAndSortsCandidates() throws Exception {
    assertEquals(PlanInspection.DiscoveryStatus.ABSENT, PlanInspection.discover(site).status());
    Path plans = Files.createDirectories(site.resolve(".ae/plans"));
    assertEquals(List.of(), PlanInspection.discover(site).planIds());
    Files.createDirectory(plans.resolve("p-ffffffffffffffff"));
    Files.createDirectory(plans.resolve("p-0000000000000000"));
    var result = PlanInspection.discover(site);
    assertEquals(PlanInspection.DiscoveryStatus.AVAILABLE, result.status());
    assertEquals(List.of("p-0000000000000000", "p-ffffffffffffffff"), result.planIds());
    assertThrows(UnsupportedOperationException.class, () -> result.planIds().add("x"));
  }

  @Test
  void rejectsInvalidEntriesAndLinks() throws Exception {
    Path plans = Files.createDirectories(site.resolve(".ae/plans"));
    Files.createFile(plans.resolve("p-0000000000000000"));
    assertEquals(PlanInspection.DiscoveryStatus.REFUSED, PlanInspection.discover(site).status());
    Files.delete(plans.resolve("p-0000000000000000"));
    Files.createSymbolicLink(plans.resolve("p-0000000000000000"), site);
    assertEquals(PlanInspection.DiscoveryStatus.REFUSED, PlanInspection.discover(site).status());
    Files.delete(plans.resolve("p-0000000000000000"));
    Files.createFile(plans.resolve("unexpected"));
    assertEquals(PlanInspection.DiscoveryStatus.REFUSED, PlanInspection.discover(site).status());
  }

  @Test
  void rejectsLinkedRootsAndNonDirectories() throws Exception {
    Files.createSymbolicLink(site.resolve(".ae"), site);
    assertEquals(PlanInspection.DiscoveryStatus.REFUSED, PlanInspection.discover(site).status());
    Files.delete(site.resolve(".ae"));
    Files.createDirectory(site.resolve(".ae"));
    Files.createSymbolicLink(site.resolve(".ae/plans"), site);
    assertEquals(PlanInspection.DiscoveryStatus.REFUSED, PlanInspection.discover(site).status());
    Files.delete(site.resolve(".ae/plans"));
    Files.createFile(site.resolve(".ae/plans"));
    assertEquals(PlanInspection.DiscoveryStatus.UNREADABLE, PlanInspection.discover(site).status());
  }

  @Test
  void boundsEntries() throws Exception {
    Path plans = Files.createDirectories(site.resolve(".ae/plans"));
    for (int i = 0; i <= 10_000; i++) Files.createDirectory(plans.resolve("p-%016x".formatted(i)));
    assertEquals(PlanInspection.DiscoveryStatus.TOO_LARGE, PlanInspection.discover(site).status());
  }

  @Test
  void copiesResultAndRejectsInvalidState() {
    var ids = new ArrayList<>(List.of("p-0000000000000000"));
    var result = new PlanInspection.Discovery(PlanInspection.DiscoveryStatus.AVAILABLE, "ok", ids);
    ids.clear();
    assertEquals(1, result.planIds().size());
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new PlanInspection.Discovery(
                PlanInspection.DiscoveryStatus.ABSENT, "absent", result.planIds()));
  }
}
