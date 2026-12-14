package org.assemblyengine.studio.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import javax.swing.SwingUtilities;
import javax.swing.text.StyleConstants;
import javax.swing.text.StyledDocument;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;

class MarkdownPaneTest {
  private static MarkdownPane pane(String markdown) throws Exception {
    var out = new MarkdownPane[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      out[0] = new MarkdownPane();
      out[0].setMarkdown(markdown);
    });
    return out[0];
  }

  private static javax.swing.text.AttributeSet at(MarkdownPane pane, String words) {
    var document = (StyledDocument) pane.getDocument();
    int offset = pane.getText().replace("\r", "").indexOf(words);
    assertTrue(offset >= 0, "'" + words + "' is shown in: " + pane.getText());
    return document.getCharacterElement(offset).getAttributes();
  }

  @Test
  void theMarkersAreGoneAndTheirWordsAreStyled() throws Exception {
    var pane =
        pane(
            "Added **platform_east** with *four* legs.\n\n- run `ae plan`\n  - nested\n- check it\n\n"
                + "```\ncells a {}\n```\n");
    SwingUtilities.invokeAndWait(() -> {
      var shown = pane.getText().replace("\r", "");
      assertEquals(
          "Added platform_east with four legs.\n• run ae plan\n• nested\n• check it\ncells a {}",
          shown);
      assertTrue(StyleConstants.isBold(at(pane, "platform_east")));
      assertFalse(StyleConstants.isBold(at(pane, "Added")));
      assertTrue(StyleConstants.isItalic(at(pane, "four")));
      var mono = StudioTheme.font("code-small").getFamily();
      assertEquals(mono, StyleConstants.getFontFamily(at(pane, "ae plan")));
      assertEquals(mono, StyleConstants.getFontFamily(at(pane, "cells a")));
      assertNotEquals(mono, StyleConstants.getFontFamily(at(pane, "check it")));
      assertFalse(StyleConstants.isBold(at(pane, "check it")), "a list item is plain text");
      assertFalse(StyleConstants.isBold(at(pane, "• run")));
      var document = (StyledDocument) pane.getDocument();
      var item = document.getParagraphElement(shown.indexOf("• run")).getAttributes();
      var nested = document.getParagraphElement(shown.indexOf("• nested")).getAttributes();
      assertTrue(
          StyleConstants.getLeftIndent(nested) > StyleConstants.getLeftIndent(item),
          "a nested item steps in from the item it is under");
      assertTrue(
          StyleConstants.getFirstLineIndent(item) >= 0,
          "a first line set back from its paragraph is painted twice");
      var code = document.getParagraphElement(shown.indexOf("cells a")).getAttributes();
      assertTrue(StyleConstants.getLeftIndent(code) > 0, "a code block steps in");
    });
  }

  @Test
  void htmlFromAnAgentIsShownAsItsCharactersAndNeverRendered() throws Exception {
    var markup = "<html><b>bold</b><img src=\"file:///etc/passwd\"><a href=\"x\">link</a>";
    var pane = pane(markup);
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(markup, pane.getText());
      assertEquals("text/plain", pane.getContentType());
      assertFalse(pane.getEditorKit() instanceof javax.swing.text.html.HTMLEditorKit);
      assertFalse(pane.getDocument() instanceof javax.swing.text.html.HTMLDocument);
      assertFalse(StyleConstants.isBold(at(pane, "bold")));
    });
  }

  @Test
  void aWordWiderThanThePaneBreaksAndNothingRunsOutOfTheSide() throws Exception {
    var path = "/sites/example/" + "nested-designs/".repeat(12) + "platform.ae";
    var pane = pane("Wrote " + path);
    SwingUtilities.invokeAndWait(() -> {
      pane.setSize(240, 10);
      var needs = pane.getPreferredSize();
      int line = pane.getFontMetrics(pane.getFont()).getHeight();
      assertEquals(240, needs.width);
      assertTrue(needs.height >= 4 * line, "the path takes lines, not width: " + needs);
      pane.setSize(needs);
      pane.doLayout();
      try {
        for (int offset = 0; offset < pane.getDocument().getLength(); offset++) {
          var box = pane.modelToView2D(offset);
          assertTrue(
              box.getMaxX() <= 240 && box.getMaxY() <= needs.height,
              "character " + offset + " is outside the pane: " + box);
        }
      } catch (javax.swing.text.BadLocationException impossible) {
        throw new AssertionError(impossible);
      }
    });
  }

  @Test
  void aNewThemeColorsTheReplyAgain() throws Exception {
    var pane = pane("Some **words**");
    SwingUtilities.invokeAndWait(() -> {
      var dark = StyleConstants.getForeground(at(pane, "words"));
      assertEquals(StudioTheme.color("text-primary"), dark);
      StudioTheme.install(Theme.LIGHT);
      pane.updateUI();
      var light = StyleConstants.getForeground(at(pane, "words"));
      assertEquals(StudioTheme.color("text-primary"), light);
      assertNotEquals(dark, light);
      assertEquals("Some **words**", pane.markdown());
      StudioTheme.install(Theme.DARK);
    });
  }

  @Test
  void aReplyPastTheLimitIsShownAsTheTextItIs() throws Exception {
    var within = "**a** ".repeat(Markdown.LIMIT / 6) + "a".repeat(Markdown.LIMIT % 6);
    var past = within + "**b**";
    assertEquals(Markdown.LIMIT, within.length());
    var pane = pane(within);
    SwingUtilities.invokeAndWait(() -> {
      assertFalse(pane.plain());
      assertFalse(pane.getText().contains("*"), "within the limit it is read as Markdown");
      pane.setMarkdown(past);
      assertTrue(pane.plain());
      assertEquals(past, pane.getText().replace("\r", ""), "past it every character is shown");
      assertFalse(StyleConstants.isBold(at(pane, "b")));
    });
  }

  @Test
  void plainTextIsShownAsWrittenAndAddedTo() throws Exception {
    var pane = pane("**x**");
    SwingUtilities.invokeAndWait(() -> {
      org.junit.jupiter.api.Assertions.assertThrows(
          IllegalStateException.class, () -> pane.appendPlain("more"));
      pane.setPlain("# Not a heading\n- **not** a list");
      assertEquals("# Not a heading\n- **not** a list", pane.getText().replace("\r", ""));
      pane.appendPlain("\nand `more`");
      assertEquals(
          "# Not a heading\n- **not** a list\nand `more`", pane.getText().replace("\r", ""));
      assertEquals("# Not a heading\n- **not** a list\nand `more`", pane.markdown());
      assertFalse(StyleConstants.isBold(at(pane, "not")));
    });
  }

  /// The hostile replies are laid out, at a pane's width, in time a person would not notice much
  /// of. The bound is wide for a busy machine.
  @Test
  void hostileRepliesAreLaidOutInBoundedTime() throws Exception {
    for (var reply : MarkdownTest.HOSTILE) {
      org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(
          java.time.Duration.ofSeconds(30),
          () -> {
            var pane = pane(reply);
            SwingUtilities.invokeAndWait(() -> {
              pane.setSize(320, 10);
              assertTrue(pane.getPreferredSize().height > 0);
              assertEquals(reply.length() > Markdown.LIMIT, pane.plain());
            });
          },
          () -> "laying out " + reply.length() + " characters starting " + reply.substring(0, 12));
    }
  }
}
