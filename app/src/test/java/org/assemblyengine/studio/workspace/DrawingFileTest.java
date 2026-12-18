package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/// Drawing keeps going into the design file the builder was working in.
class DrawingFileTest {
  private final DrawingFile drawing = new DrawingFile();

  @Test
  void theOpenDesignFileIsUsedWithForwardSlashes() {
    assertEquals("yard/east.ae", drawing.enginePath(Path.of("yard", "east.ae")));
  }

  @Test
  void aFileThatCannotHoldElementsKeepsTheLastDesignFile() {
    assertNull(drawing.enginePath(Path.of("notes.md")));

    drawing.shown(Path.of("east.ae"));
    drawing.shown(Path.of("notes.md"));
    drawing.shown(null);

    assertEquals("east.ae", drawing.enginePath(Path.of("notes.md")));
    assertEquals("east.ae", drawing.enginePath(null));
  }
}
