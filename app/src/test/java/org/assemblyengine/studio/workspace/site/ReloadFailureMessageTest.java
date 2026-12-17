package org.assemblyengine.studio.workspace.site;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class ReloadFailureMessageTest {
  @Test
  void missingFileExplainsRecoveryAndPreservedEditsWithoutLeakingPath() {
    var message =
        ReloadFailureMessage.create(
            Path.of("site.ae"), new NoSuchFileException("/private/work/site.ae"));

    assertTrue(message.contains("site.ae"));
    assertTrue(message.contains("unsaved edits"));
    assertTrue(message.contains("Restore the file"));
    assertFalse(message.contains("/private/work"));
  }

  @Test
  void genericFailureKeepsDiagnosticsOutOfTheMessage() {
    var message =
        ReloadFailureMessage.create(Path.of("site.ae"), new IOException("raw diagnostic"));
    assertFalse(message.contains("raw diagnostic"));
    assertFalse(message.contains("IOException"));
  }
}
