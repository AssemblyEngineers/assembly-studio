package org.assemblyengine.studio.schematic;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.lsp.LanguageServer.Run;
import org.assemblyengine.studio.schematic.Overlaps.Overlap;
import org.junit.jupiter.api.Test;

class OverlapsTest {
  @Test
  void limitsCountEmptyNamesComparisonsAndMatches() {
    var empty = Map.<String, List<Run>>of();
    assertEquals(Overlaps.Status.COMPLETE, Overlaps.of(empty, List.of("a", "b"), 2, 2, 2).status());
    assertEquals(
        Overlaps.Status.LIMIT_EXCEEDED, Overlaps.of(empty, List.of("a", "b"), 1, 2, 2).status());
    var cells = Map.of("a", List.of(write(1, 1, 1, 1)), "b", List.of(write(1, 2, 1, 1)));
    assertEquals(
        Overlaps.Status.LIMIT_EXCEEDED, Overlaps.of(cells, List.of("a"), 10, 2, 10).status());
    var matches = Map.of("a", List.of(write(1, 1, 1, 1)), "b", List.of(write(1, 1, 1, 1)));
    var limited = Overlaps.of(matches, List.of("a"), 10, 10, 0);
    assertEquals(Overlaps.Status.LIMIT_EXCEEDED, limited.status());
    assertTrue(limited.overlaps().isEmpty());
    assertEquals(Overlaps.Status.COMPLETE, Overlaps.of(matches, List.of("a"), 10, 10, 1).status());
  }

  private static Run write(int y, int z, int x, int length) {
    return new Run(y, z, x, length, "write", "minecraft:stone");
  }

  @Test
  void sharedCellsAreTheXSpanBothRunsCover() {
    var cells =
        Map.of(
            "deck", List.of(write(64, 0, 10, 6)),
            "rail", List.of(write(64, 0, 13, 6)));

    var overlaps = Overlaps.of(cells, List.of("deck")).overlaps();

    assertEquals(1, overlaps.size());
    var overlap = overlaps.get(0);
    assertEquals("deck", overlap.element());
    assertEquals("rail", overlap.other());
    assertEquals(new Run(64, 0, 13, 3, "conflict", "two structure parts"), overlap.run());
  }

  @Test
  void runsOnDifferentRowsOrOnlyTouchingDoNotOverlap() {
    var cells =
        Map.of(
            "deck", List.of(write(64, 0, 10, 4)),
            "rail", List.of(write(65, 0, 10, 4), write(64, 1, 10, 4), write(64, 0, 14, 4)));

    assertTrue(Overlaps.of(cells, List.of("deck")).overlaps().isEmpty());
  }

  @Test
  void clearsAndAdoptsNeverConflict() {
    var cells =
        Map.of(
            "deck", List.of(write(64, 0, 10, 4)),
            "rail", List.of(new Run(64, 0, 10, 4, "clear", "minecraft:air")),
            "shed", List.of(new Run(64, 0, 10, 4, "adopt", null)));

    assertTrue(Overlaps.of(cells, List.of("deck")).overlaps().isEmpty());
  }

  @Test
  void describeNamesTheBoxAndTheOtherElementsOnce() {
    var shared = new Run(64, -39, 112, 5, "conflict", "two structure parts");
    var more = new Run(64, -33, 112, 5, "conflict", "two structure parts");
    var overlaps =
        List.of(
            new Overlap("deck", "platform_deck", shared),
            new Overlap("deck", "platform_deck", more));

    assertEquals(
        "10 cells at Y 64, X 112 to 116, Z -39 to -33, shared with platform_deck",
        Overlaps.describe(overlaps));
  }

  @Test
  void describeUsesTheSingularForOneCell() {
    var one = new Run(64, 3, 7, 1, "conflict", "two structure parts");

    assertEquals(
        "1 cell at Y 64, X 7, Z 3, shared with rail",
        Overlaps.describe(List.of(new Overlap("deck", "rail", one))));
  }

  @Test
  void descriptionUsesLongCellCount() {
    var run = new Run(1, 1, 0, Integer.MAX_VALUE, "conflict", "block");
    assertTrue(
        Overlaps.describe(List.of(new Overlap("a", "b", run), new Overlap("a", "b", run)))
            .startsWith("4294967294 cells"));
  }

  @Test
  void anElementIsNotSharedWithItsOwnInFileTakerOnlyWithAnotherFilesElement() {
    // window took x 13 to 14 from wall in the same file, and beam in another file also writes x 12
    // to 13. Only the beam overlap is a conflict.
    var lost = new Run(64, 0, 13, 2, "write", "minecraft:stone", "window");
    var cells =
        Map.of(
            "wall", List.of(write(64, 0, 10, 3), lost),
            "window", List.of(write(64, 0, 13, 2)),
            "beam", List.of(write(64, 0, 12, 2)));

    var overlaps = Overlaps.of(cells, List.of("wall")).overlaps();

    assertEquals(1, overlaps.size());
    assertEquals("beam", overlaps.getFirst().other());
    assertEquals(12, overlaps.getFirst().run().x());
    assertEquals(1, overlaps.getFirst().run().length());
    // A taker that lost the same cells to a still later element does not write them either.
    var lostByOther = new Run(64, 0, 12, 2, "write", "minecraft:stone", "roof");
    var again =
        Overlaps.of(
            Map.of("wall", List.of(write(64, 0, 10, 3)), "beam", List.of(lostByOther)),
            List.of("wall"));
    assertTrue(again.overlaps().isEmpty());
  }

  @Test
  void describeIsEmptyWithoutOverlaps() {
    assertEquals("", Overlaps.describe(List.of()));
  }
}
