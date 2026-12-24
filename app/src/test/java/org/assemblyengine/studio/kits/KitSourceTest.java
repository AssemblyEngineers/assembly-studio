package org.assemblyengine.studio.kits;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/// Where Studio places the edits of a kit's text that the engine has no request for.
/// `KitChangeEngineTest` shows that the engine reads what they make.
class KitSourceTest {
  @Test
  void aNewSectionFollowsTheLastOneAndItsComment() {
    var text =
        """
        section low {
          bay = 1
          at = [0, 0]
          rows = [ "." ]
        } # end of low

        part post { cells = [] }

        kit wall { version = 1 roles = {} legend = {} }
        """;

    assertEquals(
        """
        section low {
          bay = 1
          at = [0, 0]
          rows = [ "." ]
        } # end of low

        section high {
          bay = 3
          at = [1, 2]
          rows = [
            "....",
            "....",
            "...."
          ]
        }

        part post { cells = [] }

        kit wall { version = 1 roles = {} legend = {} }
        """,
        applied(text, KitSource.newSection(text, "high", 4, 3, 1, 2, 3)));
  }

  @Test
  void theFirstSectionGoesAtTheEndOfTheFile() {
    var section = "section a {\n  bay = 1\n  at = [0, 0]\n  rows = [\n    \".\"\n  ]\n}\n";

    for (var end : List.of("\n# last words", "\n", "\n\n", "")) {
      var text = "kit k { version = 1 roles = {} legend = {} }" + end;
      var between = end.equals("\n\n") ? "" : end.endsWith("\n") ? "\n" : "\n\n";
      assertEquals(
          text + between + section,
          applied(text, KitSource.newSection(text, "a", 1, 1, 0, 0, 1)),
          end);
    }
  }

  @Test
  void aTextEndedByCarriageReturnsKeepsThem() {
    var text = "kit k {\r\n  version = 1\r\n  roles = {}\r\n  legend = {}\r\n}\r\n";

    var added = applied(text, KitSource.newSection(text, "a", 2, 1, 1, 0, 1));
    assertEquals(
        text
            + "\r\nsection a {\r\n  bay = 1\r\n  at = [1, 0]\r\n  rows = [\r\n    \"..\"\r\n  ]\r\n"
            + "}\r\n",
        added);
    assertEquals(text, applied(added, KitSource.delete(added, "a")));
    assertEquals(
        "kit k {\r\n  version = 1\r\n  roles = {\r\n    s = \"a:b\"\r\n  }\r\n  legend = {}\r\n}\r\n",
        applied(text, KitSource.addRole(text, "s", "a:b")));
  }

  private static final String THREE =
      """
      # one
      section a {
        bay = 1
      }

      # two
      section b { # its own
        bay = 1 # the bay
        # inside
      } # after

      section c {
        bay = 1
      }
      """;

  @Test
  void aCopyHasTheCommentsOfItsSectionAndFollowsIt() {
    assertEquals(
        """
        # one
        section a {
          bay = 1
        }

        # two
        section b { # its own
          bay = 1 # the bay
          # inside
        } # after

        section wide { # its own
          bay = 1 # the bay
          # inside
        }

        section c {
          bay = 1
        }
        """,
        applied(THREE, KitSource.duplicate(THREE, "b", "wide")));
  }

  private static final String SIZED =
      """
      section a {
        bay = 2
        at = [1, 1]
        rows = [
          "abc", # top
          # the middle
          "d.f",
          "ghi" # floor
        ]
      } # end
      """;

  @Test
  void aWiderCopyGainsHalfOnEachSideAndTheOddColumnOnTheRight() {
    assertEquals(
        SIZED
            + """

            section b {
              bay = 2
              at = [2, 1]
              rows = [
                ".abc.", # top
                # the middle
                ".d.f.",
                ".ghi." # floor
              ]
            }
            """,
        applied(SIZED, KitSource.duplicate(SIZED, "a", "b", 5, 3, 1)));
    // Three more columns: one on the left and two on the right. The path cell moves by the one.
    var odd = applied(SIZED, KitSource.duplicate(SIZED, "a", "b", 6, 3, KitChanges.left(3, 6)));
    assertTrue(odd.contains("at = [2, 1]"), odd);
    assertTrue(odd.contains("\".abc..\", # top"), odd);
    // One more column goes to the right and nothing moves.
    var one = applied(SIZED, KitSource.duplicate(SIZED, "a", "b", 4, 3, KitChanges.left(3, 4)));
    assertEquals(SIZED + "\n" + one.substring(SIZED.length() + 1), one);
    assertTrue(one.substring(SIZED.length()).contains("at = [1, 1]"), one);
    assertTrue(one.contains("\"abc.\", # top"), one);
  }

  @Test
  void aNarrowerCopyDropsColumnsFromTheSidesAColumnIsAddedTo() {
    var text = "section a {\n  at = [1, 0]\n  rows = [ \"abcd\" ]\n}\n";

    var copy = applied(text, KitSource.duplicate(text, "a", "b", 1, 1, KitChanges.left(4, 1)));
    assertEquals(
        text + "\nsection b {\n  at = [0, 0]\n  rows = [ \"b\" ]\n}\n",
        copy,
        "one column off the left and two off the right");
  }

  @Test
  void rowsAreAddedAndDroppedAtTheBottomWithTheCommentsKept() {
    assertEquals(
        SIZED
            + """

            section b {
              bay = 2
              at = [1, 1]
              rows = [
                "abc", # top
                # the middle
                "d.f",
                "ghi", # floor
                "...",
                "..."
              ]
            }
            """,
        applied(SIZED, KitSource.duplicate(SIZED, "a", "b", 3, 5, 0)));
    var shorter = applied(SIZED, KitSource.duplicate(SIZED, "a", "b", 3, 1, 0));
    assertEquals(
        SIZED
            + """

            section b {
              bay = 2
              at = [1, 1]
              rows = [
                "abc"
                # top
                # the middle
                # floor
              ]
            }
            """,
        shorter);
  }

  @Test
  void rowsOnOneLineStayOnIt() {
    var text = "section a {\r\n  rows = [ \"ab\", \"cd\" ]\r\n  at = [0, 0]\r\n}\r\n";

    assertTrue(
        applied(text, KitSource.duplicate(text, "a", "b", 2, 4, 0))
            .endsWith("rows = [ \"ab\", \"cd\", \"..\", \"..\" ]\r\n  at = [0, 0]\r\n}\r\n"));
    assertTrue(
        applied(text, KitSource.duplicate(text, "a", "b", 3, 1, 0))
            .endsWith("rows = [ \"ab.\" ]\r\n  at = [0, 0]\r\n}\r\n"));
    var trailing = "section a {\n  at = [0, 0]\n  rows = [\n    \"a\",\n  ]\n}\n";
    assertTrue(
        applied(trailing, KitSource.duplicate(trailing, "a", "b", 1, 2, 0))
            .endsWith("  rows = [\n    \"a\",\n    \".\"\n  ]\n}\n"));
  }

  @Test
  void renamingChangesTheNameOfTheSectionAndNothingElse() {
    var text = THREE + "part b { cells = [] }\n";

    assertEquals(
        text.replace("section b {", "section deck {"),
        applied(text, KitSource.rename(text, "b", "deck")));
  }

  @Test
  void removingASectionKeepsItsCommentsWhereItStood() {
    assertEquals(
        """
        # one
        section a {
          bay = 1
        }

        # two
        # its own
        # the bay
        # inside
        # after

        section c {
          bay = 1
        }
        """,
        applied(THREE, KitSource.delete(THREE, "b")));
  }

  @Test
  void removingASectionTakesOneBlankLineWithIt() {
    var first = "section a {\n}\n";
    var second = "section b {\n}\n";
    var third = "section c {\n}\n";
    var text = first + "\n" + second + "\n" + third;

    assertEquals(second + "\n" + third, applied(text, KitSource.delete(text, "a")));
    assertEquals(first + "\n" + third, applied(text, KitSource.delete(text, "b")));
    assertEquals(first + "\n" + second, applied(text, KitSource.delete(text, "c")));
    assertEquals("", applied(first, KitSource.delete(first, "a")));
  }

  @Test
  void aSectionOnALineWithAnotherBlockLeavesThatLineWhole() {
    var text = "part p { cells = [] } section b {}\nkit k {}\n";

    assertEquals("part p { cells = [] } \nkit k {}\n", applied(text, KitSource.delete(text, "b")));
    var shared = "section b {} part p {}\n";
    assertEquals("part p {}\n", applied(shared, KitSource.delete(shared, "b")).stripLeading());
    assertEquals(
        "section b {}\n\nsection c {} part p {}\n",
        applied(shared, KitSource.duplicate(shared, "b", "c")));
  }

  @Test
  void aRoleFollowsTheLastOneHoweverTheRolesAreWritten() {
    assertEquals(
        "kit k {\n  roles = {\n    s = \"a:b\"\n  }\n}\n", role("kit k {\n  roles = {}\n}\n"));
    assertEquals(
        "kit k {\n  roles = { r = \"a:a\" s = \"a:b\" }\n}\n",
        role("kit k {\n  roles = { r = \"a:a\" }\n}\n"));
    assertEquals(
        "kit k {\n\troles = {\n\t\tr = \"a:a\" # grey\n\t\t# more below\n\t\ts = \"a:b\"\n\t}\n}\n",
        role("kit k {\n\troles = {\n\t\tr = \"a:a\" # grey\n\t\t# more below\n\t}\n}\n"));
    assertEquals(
        "kit k {\n  roles = {\n    r = \"a:a\"\n    s = \"a:b\" }\n}\n",
        role("kit k {\n  roles = {\n    r = \"a:a\" }\n}\n"));
    assertEquals(
        "kit k {\n  roles = {\n    # none yet\n    s = \"a:b\"\n  }\n}\n",
        role("kit k {\n  roles = {\n    # none yet\n  }\n}\n"));
  }

  @Test
  void aCopiedKitTakesItsNewName() {
    var text = "# the wall\nkit wall {\n  roles = {}\n}\n\nsection wall {}\n";

    assertEquals(
        Optional.of(text.replace("kit wall", "kit fence")), KitSource.named(text, "fence"));
    assertEquals(Optional.empty(), KitSource.named("section wall {}\n", "fence"));
  }

  @Test
  void thereIsNoEditWhereTheTextHasNoPlaceForIt() {
    for (var text : List.of("section a {", "section a {} }", "section a { rows = [ } ]", "?")) {
      assertEquals(Optional.empty(), KitSource.delete(text, "a"), text);
      assertEquals(Optional.empty(), KitSource.newSection(text, "b", 1, 1, 0, 0, 1), text);
    }
    var other = "section a {}\nkit k { roles = [] }\n";
    assertEquals(Optional.empty(), KitSource.delete(other, "b"));
    assertEquals(Optional.empty(), KitSource.rename(other, "b", "c"));
    assertEquals(Optional.empty(), KitSource.duplicate(other, "b", "c"));
    assertEquals(Optional.empty(), KitSource.addRole(other, "r", "a:b"));
  }

  @Test
  void stringsAndCommentsHoldingBracesAreNotReadAsThem() {
    var text = "section a { # }\n  rows = [ \"}{\\\"#\" ]\n}\n";

    var blocks = SourceBlocks.parse(text).orElseThrow();
    assertEquals(1, blocks.size());
    var rows = (SourceBlocks.Items) blocks.getFirst().member("rows").orElseThrow().value();
    assertEquals("}{\"#", ((SourceBlocks.Quoted) rows.values().getFirst()).text());
    assertTrue(SourceBlocks.parse("a b " + "{ a = ".repeat(65) + "}".repeat(65)).isEmpty());
  }

  private static String role(String text) {
    return applied(text, KitSource.addRole(text, "s", "a:b"));
  }

  private static String applied(String text, Optional<List<KitPainting.Edit>> edits) {
    return applied(text, edits.orElseThrow());
  }

  private static String applied(String text, List<KitPainting.Edit> edits) {
    return EngineKits.edited(text, edits);
  }
}
