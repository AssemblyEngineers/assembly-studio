package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/// Drawing keeps going into the design file the builder was working in.
class DrawingFileTest {
  private final DrawingFile drawing = new DrawingFile(null);

  @Test
  void worldHeadersAndOtherAssembliesCannotBecomeDrawingDestinations() {
    var world = new DrawingFile(Path.of("bay"));
    for (var name :
        java.util.List.of("world.ae", "bay/assembly.ae", "other/door.ae", "bay/data/door.ae")) {
      world.shown(Path.of(name));
      assertNull(world.enginePath(Path.of(name)), name);
    }
    for (var name : java.util.List.of("bay/inside/assembly.ae", "bay/world.ae")) {
      world.shown(Path.of(name));
      assertEquals(name, world.enginePath(Path.of("bay/assembly.ae")));
    }
  }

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
