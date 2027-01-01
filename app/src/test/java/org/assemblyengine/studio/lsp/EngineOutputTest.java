package org.assemblyengine.studio.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.assemblyengine.studio.diagnostics.CapturedLog;
import org.junit.jupiter.api.Test;

class EngineOutputTest {
  @Test
  void linesOfAnotherConnectionAreDroppedAndHidden() {
    var output = new EngineOutput();
    output.begin(2);
    output.append(1, "from the replaced process");
    output.append(2, "from this one");
    assertEquals(List.of("from this one"), output.lines(2));
    assertEquals(List.of(), output.lines(1));
    output.begin(3);
    assertEquals(List.of(), output.lines(2), "a stop never shows a newer process's output");
    assertEquals(List.of(), output.snapshot(), "begin clears");
  }

  @Test
  void keepsTheLastHundredLines() {
    var output = new EngineOutput();
    output.begin(1);
    for (int i = 0; i < 105; i++) output.append(1, "line " + i);
    var lines = output.snapshot();
    assertEquals(100, lines.size());
    assertEquals("line 5", lines.getFirst());
    assertEquals("line 104", lines.getLast());
  }

  @Test
  void readCutsALongLineAndKeepsTheLastOneWithoutALineFeed() {
    var output = new EngineOutput();
    output.begin(1);
    var text = "x".repeat(2000) + "\nshort\nunterminated";
    output.read(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)), 1);
    var lines = output.lines(1);
    assertEquals(3, lines.size());
    assertEquals(1024, lines.getFirst().length());
    assertEquals(List.of("short", "unterminated"), lines.subList(1, 3));
  }

  @Test
  void readOfARetiredConnectionKeepsNothing() {
    var output = new EngineOutput();
    output.begin(2);
    output.read(new ByteArrayInputStream("late\n".getBytes(StandardCharsets.UTF_8)), 1);
    assertTrue(output.snapshot().isEmpty());
  }

  @Test
  void everyLineReadReachesTheLogAlsoThoseOfARetiredConnection() throws Exception {
    var output = new EngineOutput();
    output.begin(2);
    var log = new CapturedLog();
    output.read(stream("retired line\nretired, cut off"), 1);
    output.read(stream("current line\ncurrent, cut off"), 2);

    log.await("engine stderr generation=1 retired line");
    log.await("engine stderr generation=1 retired, cut off");
    log.await("engine stderr generation=2 current line");
    log.await("engine stderr generation=2 current, cut off");
    assertEquals(List.of("current line", "current, cut off"), output.lines(2));
  }

  /// The screen's cut falls inside the host name, which the log must still know as a server.
  @Test
  void aServerNameAtTheScreensCutIsStillMaskedInTheLog() throws Exception {
    var output = new EngineOutput();
    output.begin(1);
    var log = new CapturedLog();
    var before = "x".repeat(EngineOutput.LINE_LENGTH - 10) + " ";
    output.read(stream(before + "play.example.org:25565 refused\n"), 1);

    log.await("[server] refused");
    var text = log.text();
    assertFalse(text.contains("play.ex"), () -> text);
    assertEquals(EngineOutput.LINE_LENGTH, output.lines(1).getFirst().length());
  }

  @Test
  void aLineTooLongForTheLogIsCutBetweenWords() throws Exception {
    var output = new EngineOutput();
    output.begin(1);
    var log = new CapturedLog();
    var before = "x".repeat(EngineOutput.LOGGED_LENGTH - 9) + " ";
    output.read(stream(before + "play.example.org:25565 refused\n"), 1);
    // A word that ends where the line is cut is whole, and stays.
    var whole = "y".repeat(EngineOutput.LOGGED_LENGTH - 5) + " last";
    output.read(stream(whole + " dropped\n"), 1);
    output.read(stream("z".repeat(3 * EngineOutput.LOGGED_LENGTH)), 1);

    log.await("engine stderr generation=1 [cut]");
    var text = log.text();
    assertTrue(text.contains("x [cut]"), () -> text);
    assertFalse(text.contains("play."), () -> text);
    assertTrue(text.contains("y last [cut]"), () -> text);
    assertFalse(text.contains("zzz"), () -> text);
  }

  private static ByteArrayInputStream stream(String text) {
    return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
  }
}
