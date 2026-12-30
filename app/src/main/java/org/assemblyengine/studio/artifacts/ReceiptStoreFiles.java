package org.assemblyengine.studio.artifacts;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.studio.artifacts.ReceiptStoreInspection.Failure;
import org.assemblyengine.studio.artifacts.ReceiptStoreInspection.Status;
import org.jspecify.annotations.Nullable;

/// Discovers the store and the files of each record.
final class ReceiptStoreFiles {
  private static final LinkOption NOFOLLOW = LinkOption.NOFOLLOW_LINKS;
  private static final Set<String> ENTRY_NAMES =
      Set.of("receipt.json", "request.json", "review.json");

  record EntryFiles(Path receipt, @Nullable Path request, boolean reviewPresent) {}

  static String sequenceId(int sequence) {
    return String.format(Locale.ROOT, "r-%012d", sequence);
  }

  static void checkStorePath(Path site, Path store) throws Failure {
    for (Path part = site; part != null; part = part.getParent()) {
      if (Files.isSymbolicLink(part)) throw new Failure(Status.REFUSED, "Linked site path");
    }
    for (Path part = store; part != null && !part.equals(site); part = part.getParent())
      if (Files.isSymbolicLink(part)) throw new Failure(Status.REFUSED, "Linked receipts folder");
  }

  static boolean pendingIndex(ArtifactScope scope) throws IOException {
    Path pending = scope.pendingIndex();
    for (Path part = pending; part != null && !part.equals(scope.root()); part = part.getParent())
      if (Files.isSymbolicLink(part)) throw new IOException();
    return Files.exists(pending, NOFOLLOW);
  }

  static List<Path> receiptDirectories(Path store) throws IOException, Failure {
    if (!Files.isDirectory(store, NOFOLLOW))
      throw new Failure(Status.UNREADABLE, "The receipts path is not a folder");
    var directories = new TreeMap<String, Path>();
    try (var entries = Files.newDirectoryStream(store)) {
      for (Path entry : entries) {
        if (directories.size() >= ReceiptStoreInspection.MAX_RECORDS)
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
}
