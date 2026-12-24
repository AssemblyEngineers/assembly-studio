package org.assemblyengine.studio.kits;

import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.lsp.EngineWaits;
import org.assemblyengine.studio.lsp.LiveLanguageServer;
import org.assemblyengine.studio.lsp.ServeRefusal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The pinned engine's largest replies. A kit's reply repeats a role's name in every cell, so a
/// long name makes a reply of many megabytes from a short text.
class KitLargeReplyEngineTest {
  private static final String NAME = "q".repeat(1000);
  private static final int WIDTH = 100;

  @TempDir Path temporary;

  @Test
  void aKitNearTheEnginesLimitIsReadAndPaintedAndOnePastItIsRefused() throws Exception {
    var ae = TestEngine.runtime().resolve("ae");
    assumeTrue(Files.isExecutable(ae), "pinned runtime not present at " + ae);
    var root = temporary.toRealPath();
    // A reply of about 60 million bytes, under the 64 MiB the engine sends at most.
    var near = kit(600);
    FakeKitEngine.writeSite(root, near);
    try (var server = new LiveLanguageServer(List.of(ae.toString(), "serve"), root)) {
      EngineWaits.awaitReady(server);
      long connection = server.connectionGeneration();
      var kits = new EngineKits(server);

      var grids = read(kits, near);
      var section = grids.kit().sections().getFirst();
      assertEquals(WIDTH * 600, section.cells().size());
      assertEquals(Collections.nCopies(WIDTH * 600, NAME), section.cells());

      // A paint sends every section's grid back, which is as long again.
      var painted = emptyFirstCell(grids);
      var saved = onEdt(() -> kits.paint(near, painted)).get(120, TimeUnit.SECONDS);
      assertNull(saved.refusal());
      assertTrue(saved.text().contains("\"." + "q".repeat(WIDTH - 1) + "\""));

      var refused = assertThrows(ExecutionException.class, () -> read(kits, kit(700)));
      var refusal = assertInstanceOf(ServeRefusal.class, refused.getCause());
      assertEquals("Response too large", refusal.getMessage());

      // The connection is the one it was, and goes on answering.
      assertEquals(1, read(kits, kit(1)).kit().sections().size());
      assertEquals(connection, server.connectionGeneration());
    }
  }

  private static EngineKits.Grids read(EngineKits kits, String text) throws Exception {
    return (EngineKits.Grids) onEdt(() -> kits.read(text)).get(120, TimeUnit.SECONDS);
  }

  private static EngineKits.Grids emptyFirstCell(EngineKits.Grids grids) {
    var section = grids.kit().sections().getFirst();
    var cells = new ArrayList<>(section.cells());
    cells.set(0, "");
    var painted =
        new Contributions.Section(
            section.name(), section.width(), section.height(), section.bay(), cells);
    return new EngineKits.Grids(
        new Contributions.Kit(grids.kit().fills(), List.of(painted)), grids.details());
  }

  private static String kit(int rows) {
    var row = "    \"" + "q".repeat(WIDTH) + "\"";
    return """
    kit wall {
      version = 1
      roles = { %s = "minecraft:stone" }
      legend = { q = %s }
    }

    section s {
      bay = 1
      at = [0, 0]
      rows = [
    %s
      ]
    }
    """
        .formatted(NAME, NAME, String.join(",\n", Collections.nCopies(rows, row)));
  }
}
