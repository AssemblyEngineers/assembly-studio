package org.assemblyengine.studio.workspace.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import org.assemblyengine.studio.extensions.ExtensionRecovery;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EditorEditingStateTest {
  @TempDir Path site;

  @Test
  void aPublishedRecoverySnapshotOutlivesSubsequentChangesAndClosing() {
    var state = new EditorEditingState(site);
    var first = Path.of("first.ae");
    var second = Path.of("second.ae");
    state.updateRecovery(first, "first edits", true);
    state.updateRecovery(second, "second edits", true);
    var captured = state.recoverySnapshots();

    state.updateRecovery(first, "saved", false);
    state.updateRecovery(second, "newer edits", true);
    assertEquals(
        List.of(new ExtensionRecovery.Copy(site.resolve(second), "newer edits")),
        state.recoverySnapshots());
    state.clearRecovery();

    assertTrue(state.recoverySnapshots().isEmpty());
    assertEquals(
        List.of(
            new ExtensionRecovery.Copy(site.resolve(first), "first edits"),
            new ExtensionRecovery.Copy(site.resolve(second), "second edits")),
        captured);
  }

  @Test
  void nestedReplacementsSuppressSelectionUntilTheOuterReplacementFinishes() {
    var state = new EditorEditingState(site);
    state.replaceText(() -> {
      assertTrue(state.replacingText());
      assertThrows(
          IllegalStateException.class,
          () ->
              state.replaceText(() -> {
                assertTrue(state.replacingText());
                throw new IllegalStateException("replacement failed");
              }));
      assertTrue(state.replacingText());
    });
    assertFalse(state.replacingText());
  }
}
