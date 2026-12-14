package org.assemblyengine.studio.artifacts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class NeotrainsDemoPlanTest {
  @Test
  void demoPlansHaveInspectibleCellsAndRecordedMaterials() {
    Path site = Path.of("..", "demo", "sites", "neotrains-east").toAbsolutePath();
    var discovery = PlanInspection.discover(site);
    assertEquals(PlanInspection.DiscoveryStatus.AVAILABLE, discovery.status());
    assertEquals(2, discovery.planIds().size());
    for (String id : discovery.planIds()) {
      var plan = PlanInspection.inspect(site, id);
      assertEquals(PlanInspection.Status.UNVERIFIED, plan.status(), plan.reason());
      assertEquals(PlanCells.Status.AVAILABLE, plan.cells().status());
      assertTrue(plan.manifest().blocking());
      var counts =
          plan.cells().cells().stream()
              .filter(cell -> cell.kind() == PlanCells.Kind.WRITE)
              .collect(Collectors.groupingBy(cell -> cell.to().block(), Collectors.counting()));
      Map<String, Long> expected =
          id.equals("p-6078b9ce6df0ac89")
              ? Map.of(
                  "minecraft:stone_bricks",
                  112L,
                  "minecraft:smooth_stone",
                  253L,
                  "minecraft:spruce_fence",
                  56L,
                  "minecraft:polished_andesite",
                  32L)
              : Map.of(
                  "minecraft:stone_bricks",
                  112L,
                  "minecraft:smooth_stone",
                  253L,
                  "minecraft:polished_andesite",
                  32L);
      assertEquals(expected, counts);
      assertEquals(
          35,
          plan.cells().cells().stream()
              .filter(cell -> cell.kind() == PlanCells.Kind.CONFLICT)
              .count());
    }
  }
}
