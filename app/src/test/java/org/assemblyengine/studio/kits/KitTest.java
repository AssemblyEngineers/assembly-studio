package org.assemblyengine.studio.kits;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

/// The grids of a kit refuse what the grid editor can't draw, so a reply from the engine that holds
/// it is turned down rather than painted.
class KitTest {
  private static final Kit.Fill STONE = new Kit.Fill("stone", "stone", "kit-paint-1");

  @Test
  void aFillNeedsAnIdAndALabel() {
    refused("The empty fill is Studio’s.", () -> new Kit.Fill("", "Empty", "kit-paint-1"));
    refused("A fill needs a label.", () -> new Kit.Fill("stone", " ", "kit-paint-1"));
  }

  @Test
  void aSectionNeedsANameASizeAndACellForEveryPlace() {
    refused("A section needs a name.", () -> new Kit.Section(" ", 1, 1, 1, List.of("")));
    refused(
        "The section wall needs a size of at least 1.",
        () -> new Kit.Section("wall", 1, 1, 0, List.of("")));
    refused("The section wall needs 2 cells.", () -> new Kit.Section("wall", 2, 1, 1, List.of("")));
  }

  @Test
  void aKitsCellsUseOnlyItsOwnFillsAndNoTwoFillsShareAnId() {
    var wall = new Kit.Section("wall", 1, 1, 1, List.of("wood"));
    refused("Two fills share stone", () -> new Kit(List.of(STONE, STONE), List.of()));
    refused(
        "The section wall uses wood, which is no fill.",
        () -> new Kit(List.of(STONE), List.of(wall)));
  }

  @Test
  void aKitKeepsItsOwnCopyOfWhatItWasGiven() {
    var cells = new ArrayList<>(List.of("stone", ""));
    var fills = new ArrayList<>(List.of(STONE));
    var sections = new ArrayList<>(List.of(new Kit.Section("wall", 2, 1, 1, cells)));
    var kit = new Kit(fills, sections);

    cells.set(0, "");
    fills.clear();
    sections.clear();

    assertEquals(List.of(STONE), kit.fills());
    assertEquals("stone", kit.sections().getFirst().cell(0, 0));
  }

  private static void refused(String reason, Executable make) {
    assertEquals(reason, assertThrows(IllegalArgumentException.class, make).getMessage());
  }
}
