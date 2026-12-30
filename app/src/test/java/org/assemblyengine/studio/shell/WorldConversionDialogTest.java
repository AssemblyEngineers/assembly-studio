package org.assemblyengine.studio.shell;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import org.assemblyengine.studio.artifacts.ConversionPreview;
import org.assemblyengine.studio.artifacts.ConversionPreview.Finding;
import org.junit.jupiter.api.Test;

class WorldConversionDialogTest {
  @Test
  void previewKeepsTheFullInventoryAndShowsClientRefusalsOutsideIt() {
    var preview =
        new ConversionPreview(
            "{\"moves\":[[\"site.ae\",\"bay/assembly.ae\"]]}",
            "digest",
            "hall",
            "bay",
            "minecraft:overworld",
            100L,
            101L,
            List.of("sandbox"),
            List.of(),
            List.of());
    var text =
        WorldConversionDialog.details(
            preview, List.of(new Finding("operations/record.json", "Finish verification.")));
    assertTrue(text.startsWith("operations/record.json\nFinish verification."));
    assertTrue(text.contains("Free bytes 101"));
    assertTrue(text.contains("sandbox"));
    assertTrue(text.endsWith(preview.canonical()));
  }

  @Test
  void eachCommandHasItsOwnAction() {
    var ids =
        Arrays.stream(WorldConversionDialog.values())
            .map(action -> action.action(() -> {}).id())
            .toList();
    assertEquals(List.of("file.convert-world", "file.undo-conversion", "file.recover-world"), ids);
  }
}
