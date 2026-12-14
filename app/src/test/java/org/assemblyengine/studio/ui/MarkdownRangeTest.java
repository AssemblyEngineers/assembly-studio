package org.assemblyengine.studio.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.assemblyengine.studio.ui.Markdown.Block;
import org.assemblyengine.studio.ui.Markdown.Kind;
import org.assemblyengine.studio.ui.Markdown.Span;
import org.junit.jupiter.api.Test;

class MarkdownRangeTest {
  @Test
  void aStyledLinkEmitsItsLabelAndAddressInReadingOrder() {
    assertEquals(
        List.of(
            new Span("see ", true, false, false),
            new Span("a*b", true, false, true),
            new Span(" (https://example.org) next", true, false, false)),
        Markdown.inline("**[see `a*b`](https://example.org) next**"));
  }

  @Test
  void aBacktickInALinkLabelCannotCloseOutsideTheLabel() {
    assertEquals(
        List.of(new Span("code `value (https://example.org) tail`", true, false, false)),
        Markdown.inline("**[code `value](https://example.org) tail`**"));
  }

  @Test
  void aPartialFenceKeepsItsLinesAndResumesBlockReadingOnceClosed() {
    var partial =
        "  2) item\r\n  continued\r> quote\r\ncontinues\r\n~~~ae\r\n| cell |\r\n  **code**";
    var item = new Block(Kind.ITEM, 1, "2.", List.of(plain("item continued")));
    var quote = new Block(Kind.QUOTE, 0, "", List.of(plain("quote continues")));
    var code =
        new Block(Kind.CODE, 0, "", List.of(new Span("| cell |\n  **code**", false, false, true)));
    assertEquals(List.of(item, quote, code), Markdown.read(partial));
    assertEquals(
        List.of(item, quote, code, new Block(Kind.HEADING, 0, "", List.of(plain("Next")))),
        Markdown.read(partial + "\n~~~\n# Next"));
  }

  private static Span plain(String text) {
    return new Span(text, false, false, false);
  }
}
