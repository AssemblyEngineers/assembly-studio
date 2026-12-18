package org.assemblyengine.studio.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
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
  void readCutsALongLineAndKeepsOnlyCompleteOnes() {
    var output = new EngineOutput();
    output.begin(1);
    var text = "x".repeat(2000) + "\nshort\nunterminated";
    output.read(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)), 1);
    var lines = output.lines(1);
    assertEquals(2, lines.size());
    assertEquals(1024, lines.getFirst().length());
    assertEquals("short", lines.get(1));
  }

  @Test
  void readOfARetiredConnectionKeepsNothing() {
    var output = new EngineOutput();
    output.begin(2);
    output.read(new ByteArrayInputStream("late\n".getBytes(StandardCharsets.UTF_8)), 1);
    assertTrue(output.snapshot().isEmpty());
  }
}
