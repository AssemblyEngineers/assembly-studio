package org.assemblyengine.studio.workspace.site;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class SaveFailureMessageTest {
  @Test
  void permissionFailureExplainsTargetAndRecoveryWithoutLeakingTemporaryPath() {
    var target = Path.of("/a/long/folder/site.ae");
    var message =
        SaveFailureMessage.create(
            target, new AccessDeniedException("/private/tmp/.studio-save-123"));

    assertTrue(message.contains("site.ae"));
    assertTrue(message.contains("unsaved edits"));
    assertTrue(message.contains("write permission"));
    assertFalse(message.contains(".studio-save-123"));
  }

  @Test
  void missingLocationHasSpecificReason() {
    var message = SaveFailureMessage.create(Path.of("site.ae"), new NoSuchFileException("temp"));

    assertTrue(message.contains("folder"));
    assertFalse(message.contains("temp"));
  }

  @Test
  void genericFailureKeepsDiagnosticsOutOfTheMessage() {
    var message = SaveFailureMessage.create(Path.of("site.ae"), new IOException("raw diagnostic"));
    assertFalse(message.contains("raw diagnostic"));
    assertFalse(message.contains("IOException"));
  }
}
