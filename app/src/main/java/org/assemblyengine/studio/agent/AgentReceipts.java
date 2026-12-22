package org.assemblyengine.studio.agent;

import java.io.IOException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/// Synchronous, single-owner receipt discovery for one turn. Call only off the EDT. Observes
/// receipt publication, not receipt validity, provenance, or world state.
public final class AgentReceipts {
  // Match ReceiptStoreInspection's store contract without parsing or hashing its contents.
  private static final Pattern RECEIPT_ID = Pattern.compile("r-[0-9]{12}");
  private static final int MAX_ENTRIES = 10_000;
  private static final int MAX_FILE = 1_048_576;

  private final Path site;
  private final Set<String> seen;

  private AgentReceipts(Path site, Set<String> baseline) {
    this.site = site;
    seen = baseline;
  }

  /// A failed baseline never produces an observer with an empty, misleading baseline.
  public static AgentReceipts begin(Path site) throws IOException {
    Path root = site.toAbsolutePath().normalize();
    return new AgentReceipts(root, scan(root));
  }

  /// Returns newly published IDs in receipt order, once each, including a final turn scan. A failed
  /// scan leaves all observations unchanged so a later successful scan can report them.
  public List<String> poll() throws IOException {
    Set<String> current = scan(site);
    current.removeAll(seen);
    if (current.size() > MAX_ENTRIES - seen.size())
      throw new IOException("Too many records to check");
    var added = List.copyOf(current);
    seen.addAll(current);
    return added;
  }

  private static Set<String> scan(Path site) throws IOException {
    try {
      requireUnlinkedSite(site);
      Path store = site.resolve("receipts");
      var storeAttributes = unlinkedAttributes(store, "Linked receipts folder");
      var found = new TreeSet<String>();
      if (storeAttributes == null) return found;
      if (!storeAttributes.isDirectory())
        throw new IOException("The receipts path is not a folder");
      int count = 0;
      try (var entries = Files.newDirectoryStream(store)) {
        for (Path entry : entries) {
          if (++count > MAX_ENTRIES) throw new IOException("Receipts folder exceeds entry limit");
          String id = entry.getFileName().toString();
          if (RECEIPT_ID.matcher(id).matches() && published(entry)) found.add(id);
        }
      }
      return found;
    } catch (DirectoryIteratorException failure) {
      throw failure.getCause();
    } catch (SecurityException failure) {
      throw new IOException("Cannot read the receipts folder", failure);
    }
  }

  private static void requireUnlinkedSite(Path site) throws IOException {
    for (Path part = site; part != null; part = part.getParent()) {
      var attributes =
          Files.readAttributes(part, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
      if (attributes.isSymbolicLink()) throw new IOException("Linked site path");
      if (!attributes.isDirectory()) throw new IOException("Site path is not a directory");
    }
  }

  private static boolean published(Path entry) throws IOException {
    var directory = unlinkedAttributes(entry, "Linked entry in the receipts folder");
    if (directory == null || !directory.isDirectory()) return false;
    // The entry can appear before the receipt is published inside it.
    var receipt = unlinkedAttributes(entry.resolve("receipt.json"), "Linked record file");
    if (receipt == null || !receipt.isRegularFile()) return false;
    if (receipt.size() > MAX_FILE) throw new IOException("Record file exceeds size limit");
    return true;
  }

  private static BasicFileAttributes unlinkedAttributes(Path path, String linkError)
      throws IOException {
    try {
      var attributes =
          Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
      if (attributes.isSymbolicLink()) throw new IOException(linkError);
      return attributes;
    } catch (NoSuchFileException absent) {
      return null;
    }
  }
}
