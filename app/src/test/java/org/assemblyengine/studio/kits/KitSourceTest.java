package org.assemblyengine.studio.kits;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Random;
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
  void aSectionGoesWithOneBlankLineWhicheverWayEachLineEnds() {
    // A file with Windows line ends, and lines typed in Studio that end in a line feed alone.
    var section = "section low {\r\n  bay = 1\r\n}\r\n";
    for (var above :
        List.of(
            "# keep this in step with bridges.ae\n",
            "part post { cells = [] }\r\n",
            "section a {\r\n}\r\n",
            "kit k {}\n")) {
      for (var blank : List.of("\n", "\r\n")) {
        var text = above + blank + section;
        assertEquals(above, applied(text, KitSource.delete(text, "low")), text);
      }
    }
  }

  @Test
  void aCommentOfASectionThatSharesItsLineCommentsOutNothing() {
    var text =
        "kit k {} section low { bay = 1 # one\n  at = [0, 0] # two\n} part post { cells = [] } # p\n";

    assertEquals(
        "kit k {} \n# one\n# two\n part post { cells = [] } # p\n",
        applied(text, KitSource.delete(text, "low")));
    var first = "section low { # one\n} part post { cells = [] }\n";
    assertEquals(
        "# one\n part post { cells = [] }\n", applied(first, KitSource.delete(first, "low")));
  }

  @Test
  void theCheckOfAChangedTextSeesALostPartOrComment() {
    var text = "# top\nsection a {} # a\npart p { cells = [] }\nsection b {}\n";
    var removed = new KitDocument.Subject("section", "a", null);

    assertTrue(
        KitSource.untouched(text, "# top\n# a\npart p { cells = [] }\nsection b {}\n", removed));
    for (var after :
        List.of(
            "# top\n# a\nsection b {}\n",
            "# top\npart p { cells = [] }\nsection b {}\n",
            "# top # a\npart p { cells = [] }\nsection b {}\n",
            "# top\n# a\n# part p { cells = [] }\nsection b {}\n",
            "# top\n# a\n# a\npart p { cells = [] }\nsection b {}\n",
            "# top\n# a\nsection b {}\npart p { cells = [] }\n",
            "# top\n# a\npart p { cells = [ ] }\nsection b {}\n",
            "# top\n# a\npart p { cells = [] }\nsection b {}\nsection c {}\n"))
      assertFalse(KitSource.untouched(text, after, removed), after);
  }

  /// A kit typed by hand can hold anything the grammar takes: either line end, comments anywhere
  /// and blocks side by side. Whatever it holds, a change leaves the other blocks and the comments.
  @Test
  void everyChangeOfAGeneratedKitKeepsTheOtherBlocksAndComments() {
    var random = new Random(176);
    for (int kit = 0; kit < 2_000; kit++) {
      var written = new Generated(random);
      var text = written.text;
      var section = written.sections.get(random.nextInt(written.sections.size()));
      var gone = new KitDocument.Subject("section", section, null);
      var added = new KitDocument.Subject("section", null, "added");

      var deleted = applied(text, KitSource.delete(text, section));
      kept(text, deleted, gone);
      tookOnlyTheSection(text, deleted, section);
      kept(
          text,
          applied(text, KitSource.rename(text, section, "added")),
          new KitDocument.Subject("section", section, "added"));
      kept(text, applied(text, KitSource.duplicate(text, section, "added")), added);
      var width = 1 + random.nextInt(5);
      var height = 1 + random.nextInt(4);
      var left = KitChanges.left(2, width);
      // The cell on the path is the first, which a narrower copy would cut off.
      if (left >= 0) {
        var sized = KitSource.duplicate(text, section, "added", width, height, left);
        var copy = applied(text, sized);
        kept(text, copy, added);
        var rows = (SourceBlocks.Items) block(copy, "added").member("rows").orElseThrow().value();
        assertEquals(height, rows.values().size(), copy);
        for (var row : rows.values())
          assertEquals(width, ((SourceBlocks.Quoted) row).text().length(), copy);
      }
      kept(text, applied(text, KitSource.newSection(text, "added", 2, 2, 0, 0, 1)), added);
      kept(
          text,
          applied(text, KitSource.addRole(text, "s", "a:b")),
          new KitDocument.Subject("kit", "k", "k"));
    }
  }

  private static void kept(String before, String after, KitDocument.Subject subject) {
    var said = subject + "\n" + before + "\n--- became ---\n" + after;
    assertEquals(
        others(before, subject.type(), subject.before()),
        others(after, subject.type(), subject.after()),
        said);
    var comments = new ArrayList<>(SourceBlocks.comments(after, 0, after.length()));
    for (var comment : SourceBlocks.comments(before, 0, before.length())) {
      int at = comments.indexOf(comment);
      assertTrue(at >= 0, () -> "lost " + comment + "\n" + said);
      comments.subList(0, at + 1).clear();
    }
    // The check Studio makes must not refuse what it places itself.
    assertTrue(KitSource.untouched(before, after, subject), said);
  }

  private static void tookOnlyTheSection(String before, String after, String section) {
    var block = block(before, section);
    var within = String.join("", SourceBlocks.comments(before, block.start(), block.end()));
    assertEquals(
        squashed(before.substring(0, block.start()) + within + before.substring(block.end())),
        squashed(after),
        before);
    var inside = before.substring(block.start(), block.end()).lines().skip(1);
    long allowed = inside.filter(String::isBlank).count() + 1;
    assertTrue(blank(before) - blank(after) <= allowed, before + "\n--- became ---\n" + after);
  }

  private static String squashed(String text) {
    return text.replaceAll("\\s", "");
  }

  private static long blank(String text) {
    return text.lines().filter(String::isBlank).count();
  }

  private static SourceBlocks.Block block(String text, String name) {
    return SourceBlocks.parse(text).orElseThrow().stream()
        .filter(each -> each.type().equals("section") && each.name().equals(name))
        .findFirst()
        .orElseThrow();
  }

  private static List<String> others(String text, String type, String name) {
    return SourceBlocks.parse(text).orElseThrow(() -> new AssertionError(text)).stream()
        .filter(each -> !(each.type().equals(type) && each.name().equals(name)))
        .map(each -> text.substring(each.start(), each.end()))
        .toList();
  }

  /// A kit with its entry, some sections two cells wide and some parts, in any order and layout.
  private static final class Generated {
    private final Random random;
    private int comments;
    final List<String> sections = new ArrayList<>();
    final String text;

    Generated(Random random) {
      this.random = random;
      var blocks = new ArrayList<String>();
      blocks.add(words("kit k {", "version = 1", "roles = {", role(), "}", "legend = {}", "}"));
      for (int at = 0, count = 1 + random.nextInt(3); at < count; at++) {
        sections.add("s" + at);
        var more = random.nextBoolean() ? words(",", "\"cd\"") : "";
        blocks.add(
            words(
                "section s" + at + " {",
                "bay = 1",
                "at = [0, 0]",
                "rows = [",
                "\"ab\"",
                more,
                "]",
                "}"));
      }
      for (int at = 0, count = random.nextInt(3); at < count; at++)
        blocks.add(words("part p" + at + " {", "cells = []", "}"));
      Collections.shuffle(blocks, random);
      var written = new StringBuilder(random.nextBoolean() ? gap() : "");
      for (var block : blocks) written.append(block).append(gap());
      text = written.toString();
    }

    private String role() {
      return random.nextBoolean() ? "r = \"a:a\"" : "";
    }

    private String words(String... words) {
      var joined = new StringBuilder(words[0]);
      for (int at = 1; at < words.length; at++) joined.append(gap()).append(words[at]);
      return joined.toString();
    }

    private String gap() {
      var end = random.nextBoolean() ? "\n" : "\r\n";
      return switch (random.nextInt(8)) {
        case 0, 1 -> " ";
        case 2 -> end + "  ";
        case 3 -> end + (random.nextBoolean() ? "\n" : "\r\n");
        case 4 -> " # c" + comments++ + end;
        case 5 -> end + "# c" + comments++ + end;
        default -> end;
      };
    }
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
