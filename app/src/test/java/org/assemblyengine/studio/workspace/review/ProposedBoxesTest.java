package org.assemblyengine.studio.workspace.review;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.util.List;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.proposal.SolverAcceptance.DesignText;
import org.junit.jupiter.api.Test;

class ProposedBoxesTest {
  private static final String BEFORE =
      """
      # protection commented {
      protection kept {
        box = { min = [0, 0, 0] max = [1, 1, 1] }
        allows = [trunk]
      }
      protection moved {
        box = { min = [0, 0, 0] max = [1, 1, 1] }
      }
      """;

  private static final String AFTER =
      """
      # protection commented {
      protection kept {
        box = { min = [0, 0, 0] max = [1, 1, 1] }
        allows = [trunk]
      }
      protection moved {
        box = { min = [0, 0, 0] max = [2, 1, 1] }
      }

      test_piece added {
        label = "protection quoted { box"
        nested = { box = { min = [9, 9, 9] max = [9, 9, 9] } }
        box = { max = [6, 3, 8] min = [-2, 3, 4] }
      }

      test_link loose {
        along = sample
      }

      protection computed {
        box = { min = [0, ground + 1, 0] max = [1, 1, 1] }
      }
      """;

  private static DesignText edit(String before, String after) {
    return new DesignText(Path.of("design.ae"), before, after);
  }

  private static ProposedBoxes.Added block(
      String kind, String name, List<Integer> min, List<Integer> max) {
    return new ProposedBoxes.Added(kind, name, min, max);
  }

  // Plants: a block that stays, a brace in a comment or a string, or a box of a member's own.
  @Test
  void onlyWhatIsNewOrMovedIsPlacedByItsOwnWholeNumberBox() {
    assertEquals(
        List.of(
            block("protection", "moved", List.of(0, 0, 0), List.of(2, 1, 1)),
            block("test_piece", "added", List.of(-2, 3, 4), List.of(6, 3, 8)),
            block("test_link", "loose", null, null),
            block("protection", "computed", null, null)),
        ProposedBoxes.added(List.of(edit(BEFORE, AFTER))));
  }

  // Plant: a string matched by a group the regex engine walks by recursion overflows the stack.
  @Test
  void aLongStringOrCommentDoesNotStopTheReading() {
    var text =
        "protection wall {\n  # "
            + "c".repeat(100_000)
            + "\n  note = \""
            + "s\\\"".repeat(100_000)
            + "\"\n  box = { min = [0, 0, 0] max = [1, 1, 1] }\n}\n";

    assertEquals(
        List.of(block("protection", "wall", List.of(0, 0, 0), List.of(1, 1, 1))),
        ProposedBoxes.added(List.of(edit(null, text))));
  }

  @Test
  void aBoxIsOutlinedAroundItsLastCell() {
    var overlay =
        ProposedBoxes.overlay(
                ProposedBoxes.added(
                    List.of(
                        edit(
                            null,
                            "protection wall { box = { min = [0, 70, 0] max = [3, 72, 3] } }\n"))))
            .orElseThrow();

    var outline = (Viewport.Outline) overlay.primitives().getFirst();
    assertEquals(new Workspace.Point(0, 70, 0), outline.minimum());
    assertEquals(new Workspace.Point(4, 73, 4), outline.maximum());
    assertEquals(
        List.of(new Viewport.LegendEntry("Proposed protection", "cad-protection")),
        overlay.legend());
  }

  @Test
  void aBlockASecondEditMovesAgainIsShownWhereItEndsUp() {
    var first = "protection wall { box = { min = [0, 0, 0] max = [1, 1, 1] } }\n";
    var second = "protection wall { box = { min = [0, 0, 0] max = [5, 1, 1] } }\n";

    assertEquals(
        List.of(block("protection", "wall", List.of(0, 0, 0), List.of(5, 1, 1))),
        ProposedBoxes.added(List.of(edit("", first), edit(first, second))));
  }
}
