package org.assemblyengine.studio.contracts;

import static java.nio.file.StandardWatchEventKinds.ENTRY_CREATE;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.util.Objects;

/// Java's Windows provider does not expose a file key in basic attributes. Its NTFS watch
/// registration holds an open directory handle and reuses the registration by volume and file ID.
/// Re-registering the path compares the directories synchronously, regardless of event delivery.
record WindowsDirectoryWatch(WatchService service, WatchKey key) implements AutoCloseable {
  static boolean availableFor(Path folder) throws IOException {
    // The provider's watch uses a 64-bit ID. ReFS, for example, requires 128 bits.
    return folder.getFileSystem() == FileSystems.getDefault()
        && System.getProperty("os.name", "").startsWith("Windows")
        && "NTFS".equalsIgnoreCase(Files.getFileStore(folder).type());
  }

  static WindowsDirectoryWatch open(Path folder) throws IOException {
    var service = folder.getFileSystem().newWatchService();
    try {
      // A drive root has no parent; the catch below refuses it.
      var parent = Objects.requireNonNull(folder.getParent()).register(service, ENTRY_CREATE);
      var key = folder.register(service, ENTRY_CREATE);
      // Some volumes return the same placeholder identity for different directories.
      if (key == parent || !key.isValid()) throw new IOException("No distinct directory identity.");
      parent.cancel();
      return new WindowsDirectoryWatch(service, key);
    } catch (IOException | RuntimeException failure) {
      try {
        service.close();
      } catch (IOException closing) {
        failure.addSuppressed(closing);
      }
      throw failure;
    }
  }

  boolean matches(Path folder) throws IOException {
    if (!key.isValid()) return false;
    var current = folder.register(service, ENTRY_CREATE);
    if (current == key) return key.isValid();
    current.cancel();
    return false;
  }

  @Override
  public void close() throws IOException {
    service.close();
  }
}
