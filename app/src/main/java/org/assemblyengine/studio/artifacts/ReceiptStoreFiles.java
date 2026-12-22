package org.assemblyengine.studio.artifacts;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.studio.artifacts.ReceiptStoreInspection.Failure;
import org.assemblyengine.studio.artifacts.ReceiptStoreInspection.Status;

/// Discovers the store and counts the bytes read during one inspection.
final class ReceiptStoreFiles {
  private static final int MAX_ENTRIES = 10_000;
  private static final int MAX_FILE = 1_048_576;
  private static final long MAX_TOTAL = 64L * 1024 * 1024;
  private static final LinkOption NOFOLLOW = LinkOption.NOFOLLOW_LINKS;
  private static final Set<String> ENTRY_NAMES =
      Set.of("receipt.json", "request.json", "review.json");

  record EntryFiles(Path receipt, Path request, boolean reviewPresent) {}

  private long bytesRead;

  static void checkStorePath(Path site, Path store) throws Failure {
    for (Path part = site; part != null; part = part.getParent()) {
      if (Files.isSymbolicLink(part)) throw new Failure(Status.REFUSED, "Linked site path");
    }
    if (Files.isSymbolicLink(store)) throw new Failure(Status.REFUSED, "Linked receipts folder");
  }

  static boolean pendingIndex(Path root) throws IOException {
    Path ae = root.resolve(".ae");
    Path index = ae.resolve("index");
    Path pending = index.resolve("pending.json");
    if (Files.isSymbolicLink(ae) || Files.isSymbolicLink(index) || Files.isSymbolicLink(pending))
      throw new IOException();
    return Files.exists(pending, NOFOLLOW);
  }

  static List<Path> receiptDirectories(Path store) throws IOException, Failure {
    if (!Files.isDirectory(store, NOFOLLOW))
      throw new Failure(Status.UNREADABLE, "The receipts path is not a folder");
    var directories = new TreeMap<String, Path>();
    try (var entries = Files.newDirectoryStream(store)) {
      for (Path entry : entries) {
        if (directories.size() >= MAX_ENTRIES)
          throw new Failure(Status.REFUSED, "Receipts folder exceeds entry limit");
        String id = entry.getFileName().toString();
        if (Files.isSymbolicLink(entry))
          throw new Failure(Status.REFUSED, "Linked entry in the receipts folder");
        if (!id.matches("r-[0-9]{12}") || !Files.isDirectory(entry, NOFOLLOW))
          throw new Failure(Status.MALFORMED, "Invalid receipt entry");
        directories.put(id, entry);
      }
    }
    return List.copyOf(directories.values());
  }

  static EntryFiles entryFiles(Path directory) throws IOException, Failure {
    var names = new HashSet<String>();
    try (var children = Files.newDirectoryStream(directory)) {
      for (Path child : children) {
        String name = child.getFileName().toString();
        if (!ENTRY_NAMES.contains(name))
          throw new Failure(Status.MALFORMED, "Unexpected receipt entry");
        // The review marker has no bearing on eligibility and its target is never opened.
        if (!name.equals("review.json")) checkReceiptFile(child);
        names.add(name);
      }
    }
    if (!names.contains("receipt.json")) throw new Failure(Status.PARTIAL, "Receipt file absent");
    return new EntryFiles(
        directory.resolve("receipt.json"),
        names.contains("request.json") ? directory.resolve("request.json") : null,
        names.contains("review.json"));
  }

  private static void checkReceiptFile(Path child) throws Failure {
    if (Files.isSymbolicLink(child)) throw new Failure(Status.REFUSED, "Linked record file");
    if (!Files.isRegularFile(child, NOFOLLOW))
      throw new Failure(Status.UNREADABLE, "Receipt entry is not a file");
  }

  byte[] read(Path file) throws IOException {
    try (var input = Files.newInputStream(file, NOFOLLOW)) {
      byte[] bytes = input.readNBytes(MAX_FILE + 1);
      bytesRead += bytes.length;
      if (bytes.length > MAX_FILE || bytesRead > MAX_TOTAL)
        throw new ArtifactJson.LimitException("limit");
      return bytes;
    }
  }
}
