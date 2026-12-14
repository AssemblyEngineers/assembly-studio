package org.assemblyengine.studio.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.swing.SwingUtilities;
import javax.swing.text.Segment;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.fife.ui.rsyntaxtextarea.Token;
import org.junit.jupiter.api.Test;

class AeTokenMakerTest {
  private record Piece(String text, int type) {}

  private static List<Piece> pieces(String line) {
    var segment = new Segment(line.toCharArray(), 0, line.length());
    var out = new ArrayList<Piece>();
    for (var token = new AeTokenMaker().getTokenList(segment, Token.NULL, 0);
        token != null && token.isPaintable();
        token = token.getNextToken()) {
      if (token.getType() != Token.WHITESPACE)
        out.add(new Piece(token.getLexeme(), token.getType()));
    }
    return out;
  }

  @Test
  void aBareWordAfterAMemberIsAWord() {
    assertEquals(
        List.of(
            new Piece("look", Token.VARIABLE),
            new Piece("=", Token.SEPARATOR),
            new Piece("iso", AeTokenMaker.WORD)),
        pieces("  look = iso"));
  }

  @Test
  void wordsInAListAndAOneLineRecordAreWordsAndMembersStayMembers() {
    assertEquals(
        List.of(
            new Piece("part", Token.VARIABLE),
            new Piece("=", Token.SEPARATOR),
            new Piece("pier", AeTokenMaker.WORD),
            new Piece("on", Token.VARIABLE),
            new Piece("=", Token.SEPARATOR),
            new Piece("deck", AeTokenMaker.WORD)),
        pieces("  part = pier on = deck").stream()
            .filter(piece -> !piece.text().equals("{") && !piece.text().equals("}"))
            .toList());
    var list = pieces("  carries = [route3, route4]");
    assertEquals(AeTokenMaker.WORD, list.get(3).type());
    assertEquals("route3", list.get(3).text());
    assertEquals(AeTokenMaker.WORD, list.get(5).type());
    assertEquals("route4", list.get(5).text());
  }

  @Test
  void aBlockLineKeepsItsKeywordAndName() {
    assertEquals(
        List.of(
            new Piece("view", Token.RESERVED_WORD),
            new Piece("hall", Token.FUNCTION),
            new Piece("{", Token.SEPARATOR)),
        pieces("view hall {"));
  }

  @Test
  void aQuotedStringIsStillAString() {
    assertEquals(
        Token.LITERAL_STRING_DOUBLE_QUOTE, pieces("  block = \"minecraft:stone\"").get(2).type());
  }

  @Test
  void aWordIsColoredAsAName() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var editor = AeEditor.plainText(Path.of("x.ae"), "");
      try {
        var scheme = editor.area().getSyntaxScheme();
        assertEquals(StudioTheme.color("syn-name"), scheme.getStyle(AeTokenMaker.WORD).foreground);
        assertNotEquals(
            StudioTheme.color("syn-member"), scheme.getStyle(AeTokenMaker.WORD).foreground);
      } finally {
        editor.dispose();
      }
    });
  }
}
