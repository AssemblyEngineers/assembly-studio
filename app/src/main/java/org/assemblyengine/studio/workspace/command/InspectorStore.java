package org.assemblyengine.studio.workspace.command;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import org.assemblyengine.studio.cli.ReceiptNote;
import org.jspecify.annotations.Nullable;

/// A user-chosen inspector name, independent of server names and operating-system accounts.
record InspectorStore(@Nullable Path file) {
  String read() {
    if (file == null) return "";
    try {
      if (Files.size(file) > 256) return "";
      var name = Files.readString(file).strip();
      return ReceiptNote.isInspectorName(name) ? name : "";
    } catch (IOException unavailable) {
      return "";
    }
  }

  void save(String name) throws IOException {
    if (file == null) return;
    if (!ReceiptNote.isInspectorName(name))
      throw new IllegalArgumentException("Choose an inspector name.");
    Files.createDirectories(file.getParent());
    var temporary = Files.createTempFile(file.getParent(), "inspector", ".tmp");
    try {
      Files.writeString(temporary, name + "\n");
      Files.move(
          temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    } finally {
      Files.deleteIfExists(temporary);
    }
  }
}
