package org.assemblyengine.studio.ui;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.assemblyengine.studio.ui.Markdown.Block;
import org.assemblyengine.studio.ui.Markdown.Kind;
import org.assemblyengine.studio.ui.Markdown.Span;
import org.junit.jupiter.api.Test;

class MarkdownTest {
  private static Span plain(String text) {
    return new Span(text, false, false, false);
  }

  private static Span bold(String text) {
    return new Span(text, true, false, false);
  }

  private static Span italic(String text) {
    return new Span(text, false, true, false);
  }

  private static Span code(String text) {
    return new Span(text, false, false, true);
  }

  @Test
  void paragraphsJoinTheirLinesAndABlankLineParts() {
    var blocks = Markdown.read("One line\nand the next.\n\nA second paragraph.\n");
    assertEquals(
        List.of(
            new Block(Kind.PARAGRAPH, 0, "", List.of(plain("One line and the next."))),
            new Block(Kind.PARAGRAPH, 0, "", List.of(plain("A second paragraph.")))),
        blocks);
  }

  @Test
  void boldItalicsAndCodeAreRunsOfTheirOwn() {
    assertEquals(
        List.of(
            plain("Added "),
            bold("platform_east"),
            plain(" with "),
            italic("four"),
            plain(" legs in "),
            code("platform.ae"),
            plain(".")),
        Markdown.inline("Added **platform_east** with *four* legs in `platform.ae`."));
    assertEquals(
        List.of(bold("bold"), plain(" and "), italic("slanted")),
        Markdown.inline("__bold__ and _slanted_"));
    assertEquals(List.of(new Span("both", true, true, false)), Markdown.inline("***both***"));
    assertEquals(
        List.of(italic("a "), new Span("b", true, true, false), italic(" c")),
        Markdown.inline("*a **b** c*"));
    assertEquals(
        List.of(bold("a "), new Span("b", true, true, false)), Markdown.inline("**a *b***"));
  }

  @Test
  void markersThatOpenNothingStayAsWritten() {
    assertEquals(List.of(plain("2 * 3 * 4")), Markdown.inline("2 * 3 * 4"));
    assertEquals(
        List.of(plain("platform_east and south_gate")),
        Markdown.inline("platform_east and south_gate"));
    assertEquals(List.of(plain("an *unclosed marker")), Markdown.inline("an *unclosed marker"));
    assertEquals(List.of(plain("a `tick alone")), Markdown.inline("a `tick alone"));
    assertEquals(List.of(plain("*not slanted*")), Markdown.inline("\\*not slanted\\*"));
    assertEquals(List.of(plain("**")), Markdown.inline("**"));
  }

  @Test
  void codeKeepsWhatIsInsideItAsWritten() {
    assertEquals(
        List.of(plain("Run "), code("ae plan **now** <b>"), plain(" next")),
        Markdown.inline("Run `ae plan **now** <b>` next"));
    assertEquals(List.of(code("a ` b")), Markdown.inline("`` a ` b ``"));
    assertEquals(
        List.of(bold("see "), new Span("a*b", true, false, true)),
        Markdown.inline("**see `a*b`**"));
  }

  @Test
  void aLinkIsItsWordsAndItsAddressAsText() {
    assertEquals(
        List.of(plain("See the guide (https://example.org/guide) first.")),
        Markdown.inline("See [the guide](https://example.org/guide \"Guide\") first."));
    assertEquals(
        List.of(plain("https://example.org")),
        Markdown.inline("[https://example.org](https://example.org)"));
    assertEquals(List.of(plain("https://example.org")), Markdown.inline("<https://example.org>"));
    assertEquals(List.of(plain("[not a link] (really)")), Markdown.inline("[not a link] (really)"));
  }

  @Test
  void htmlIsOnlyText() {
    var blocks =
        Markdown.read("<html><b>bold</b> <img src=x onerror=alert(1)>\n<script>x</script>");
    assertEquals(1, blocks.size());
    assertEquals(
        "<html><b>bold</b> <img src=x onerror=alert(1)> <script>x</script>",
        blocks.getFirst().text());
    assertEquals(Kind.PARAGRAPH, blocks.getFirst().kind());
  }

  @Test
  void listsKeepTheirMarkersNumbersAndNesting() {
    var blocks =
        Markdown.read(
            "Steps:\n- first\n  continues\n- **second**\n  - nested\n1. one\n2) two\n* star\n");
    assertEquals(
        List.of(
            new Block(Kind.PARAGRAPH, 0, "", List.of(plain("Steps:"))),
            new Block(Kind.ITEM, 0, "•", List.of(plain("first continues"))),
            new Block(Kind.ITEM, 0, "•", List.of(bold("second"))),
            new Block(Kind.ITEM, 1, "•", List.of(plain("nested"))),
            new Block(Kind.ITEM, 0, "1.", List.of(plain("one"))),
            new Block(Kind.ITEM, 0, "2.", List.of(plain("two"))),
            new Block(Kind.ITEM, 0, "•", List.of(plain("star")))),
        blocks);
  }

  @Test
  void aFencedBlockIsCodeAsWrittenEvenBeforeItsFenceCloses() {
    var closed = Markdown.read("Before\n```ae\ncells a {\n  **x** = 1\n}\n```\nAfter");
    assertEquals(
        List.of(
            new Block(Kind.PARAGRAPH, 0, "", List.of(plain("Before"))),
            new Block(Kind.CODE, 0, "", List.of(code("cells a {\n  **x** = 1\n}"))),
            new Block(Kind.PARAGRAPH, 0, "", List.of(plain("After")))),
        closed);
    var streaming = Markdown.read("```\ncells a {\n  x");
    assertEquals(List.of(new Block(Kind.CODE, 0, "", List.of(code("cells a {\n  x")))), streaming);
  }

  @Test
  void headingsQuotesRulesAndTablesAreRead() {
    var blocks =
        Markdown.read(
            "## What changed\n> a quote\n> goes on\n\n---\n"
                + "| File | Lines |\n|---|---:|\n| `a.ae` | 4 |\n");
    assertEquals(
        List.of(
            new Block(Kind.HEADING, 0, "", List.of(plain("What changed"))),
            new Block(Kind.QUOTE, 0, "", List.of(plain("a quote goes on"))),
            new Block(Kind.ROW, 0, "", List.of(bold("File"), plain("  ·  "), bold("Lines"))),
            new Block(Kind.ROW, 0, "", List.of(code("a.ae"), plain("  ·  4")))),
        blocks);
    assertEquals(
        List.of(new Block(Kind.PARAGRAPH, 0, "", List.of(plain("#hashtag and 5 # 6")))),
        Markdown.read("#hashtag and 5 # 6"));
  }

  @Test
  void anyTextReadsWithoutFailing() {
    for (var text :
        List.of(
            "",
            "\n\n",
            "*",
            "**",
            "***",
            "`",
            "```",
            "[",
            "[](",
            "|",
            "| a",
            "- ",
            "1.",
            "\\",
            "_ _ _",
            "* * *",
            "**a*",
            "*a**",
            "`a``b`",
            "<",
            ">",
            "#",
            "####### seven")) {
      assertDoesNotThrow(() -> Markdown.read(text), text);
    }
    assertEquals(List.of(), Markdown.read(""));
  }

  /// Replies written to make reading them slow: nested and unclosed markers, by the tens of
  /// thousands. Reading one twice as long takes about twice as long, so each is read in well under
  /// the bound here, which is wide enough for a busy machine. Read with a time that grows with the
  /// square of the length, the first alone takes minutes.
  static final List<String> HOSTILE =
      List.of(
          "**a *b ".repeat(8_000) + " c* d**".repeat(8_000),
          "*a **b ".repeat(8_000),
          "**a ".repeat(8_000),
          "<".repeat(100_000),
          "[".repeat(100_000),
          "[a](".repeat(30_000),
          "` `` ``` ```` ````` ".repeat(6_000),
          "|" + "-".repeat(60_000) + "x",
          "# a" + " ".repeat(60_000) + "b",
          "|" + " a |".repeat(30_000),
          "_a ".repeat(40_000),
          "\\".repeat(60_000) + "*");

  @Test
  void hostileRepliesAreReadInBoundedTime() {
    assertEquals(112_000, HOSTILE.get(0).length());
    assertEquals(56_000, HOSTILE.get(1).length());
    assertEquals(32_000, HOSTILE.get(2).length());
    for (var reply : HOSTILE) {
      var blocks =
          assertTimeoutPreemptively(
              java.time.Duration.ofSeconds(20),
              () -> Markdown.read(reply),
              () -> "reading " + reply.length() + " characters starting " + reply.substring(0, 12));
      assertFalse(blocks.isEmpty());
      // Eight times as long is read in about eight times as long. Were the time to grow with the
      // square of the length it would be sixty-four times, and minutes: that is what this catches,
      // whatever the machine.
      var longer = reply.repeat(8);
      assertTimeoutPreemptively(
          java.time.Duration.ofSeconds(20),
          () -> Markdown.read(longer),
          () -> "reading " + longer.length() + " characters starting " + reply.substring(0, 12));
    }
  }

  @Test
  void aLineOfThousandsOfDashesIsARuleAndOverflowsNothing() {
    assertEquals(List.of(), Markdown.read("- ".repeat(8_000)));
    assertEquals(List.of(), Markdown.read("* ".repeat(8_000) + "\n" + "_".repeat(50_000)));
    assertEquals(List.of(), Markdown.read("---\n- - -\n***\n_ _ _"));
    assertEquals(
        List.of(new Block(Kind.PARAGRAPH, 0, "", List.of(plain("--")))), Markdown.read("--"));
    assertEquals(
        List.of(new Block(Kind.ITEM, 0, "•", List.of(plain("a -")))), Markdown.read("- a -"));
    assertEquals(
        List.of(new Block(Kind.PARAGRAPH, 0, "", List.of(plain("-*-")))), Markdown.read("-*-"));
  }

  @Test
  void aMarkerClosesOnlyNearbyAndNestsOnlySoDeep() {
    var far = "**" + "a".repeat(Markdown.SPAN + 50) + "**";
    assertEquals(
        List.of(plain(far)), Markdown.inline(far), "a marker that closes far away is text");
    var near = "**" + "a".repeat(Markdown.SPAN - 50) + "**";
    assertEquals(List.of(bold("a".repeat(Markdown.SPAN - 50))), Markdown.inline(near));
    var deep = new StringBuilder();
    for (int level = 0; level < 40; level++) deep.append(level % 2 == 0 ? "*a " : "**b ");
    deep.append("x");
    for (int level = 39; level >= 0; level--) deep.append(level % 2 == 0 ? " a*" : " b**");
    var spans = Markdown.inline(deep.toString());
    var text = new StringBuilder();
    for (var span : spans) text.append(span.text());
    assertTrue(text.toString().contains("x"), "all of it is still there: " + spans);
    assertTrue(text.toString().contains("*"), "markers past the deepest level are text: " + text);
  }

  @Test
  void headingsDividersAndCellsAreReadWithoutPatterns() {
    assertEquals(
        List.of(new Block(Kind.HEADING, 0, "", List.of(plain("Title")))),
        Markdown.read("## Title ##"));
    assertEquals(
        List.of(new Block(Kind.HEADING, 0, "", List.of(plain("C#")))), Markdown.read("# C#"));
    assertEquals(
        List.of(
            new Block(Kind.ROW, 0, "", List.of(bold("a|b"), plain("  ·  "), bold("c"))),
            new Block(Kind.ROW, 0, "", List.of(plain("1  ·  2")))),
        Markdown.read("| a\\|b | c |\n|:--|--:|\n| 1 | 2 |"));
    assertEquals(
        List.of(plain("See https://example.org/a and <b> and <https://> and <http://a b>")),
        Markdown.inline("See <https://example.org/a> and <b> and <https://> and <http://a b>"));
  }
}
