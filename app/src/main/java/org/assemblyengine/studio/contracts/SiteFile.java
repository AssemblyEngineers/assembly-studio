package org.assemblyengine.studio.contracts;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Arrays;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.slf4j.LoggerFactory;

/// The `site.ae` of a site Studio creates, and the folder it lives in.
///
/// The Engine has no command that makes a site, so Studio writes the smallest file the language
/// accepts: the site block, with `language`, `dimension` and `bounds`, in canonical form so `ae
/// fmt` leaves it as it is. The block's name starts with a lowercase letter and may contain
/// lowercase letters, digits and underscores.
public final class SiteFile {
  /// The name of the file in the site's folder.
  public static final String NAME = "site.ae";

  private static final Pattern BLOCK_NAME = Pattern.compile("[a-z][a-z0-9_]*");
  private static final int MAX_FOLDER_NAME = 100;
  private static final int CHUNK_BLOCKS = 16;
  private static final Set<PosixFilePermission> FOLDER_MODE =
      PosixFilePermissions.fromString("rwxr-xr-x");

  private SiteFile() {}

  /// Whether a text can be the name of the new site's folder: one path segment, with no leading
  /// dot.
  public static boolean validFolderName(String name) {
    return name != null
        && !name.isBlank()
        && name.equals(name.strip())
        && name.length() <= MAX_FOLDER_NAME
        && !name.startsWith(".")
        && name.chars().noneMatch(c -> c == '/' || c == '\\' || c == 0 || Character.isISOControl(c))
        && !name.contains(":");
  }

  /// The block name a folder name gives: lowercase, any other character an underscore, and a
  /// `site_` first when the name does not start with a letter.
  public static String blockName(String folderName) {
    var lowered = folderName.toLowerCase(Locale.ROOT);
    var name = new StringBuilder();
    for (int i = 0; i < lowered.length(); i++) {
      char c = lowered.charAt(i);
      boolean plain = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9');
      name.append(plain ? c : '_');
    }
    var text = name.toString().replaceAll("_+", "_").replaceAll("^_|_$", "");
    if (text.isEmpty()) return "site";
    if (!Character.isLetter(text.charAt(0))) text = "site_" + text;
    return BLOCK_NAME.matcher(text).matches() ? text : "site";
  }

  /// The file's text for a site in `dimension`, whose cells run from `min` to `max`, both corners
  /// inclusive, each as x, y, z.
  public static String text(String blockName, String dimension, long[] min, long[] max) {
    if (!BLOCK_NAME.matcher(blockName).matches()) {
      throw new IllegalArgumentException("a site block is named by a Name");
    }
    if (dimension == null || !dimension.matches("[a-z0-9_.-]+:[a-z0-9_./-]+")) {
      throw new IllegalArgumentException("a dimension is a resource id");
    }
    return "site "
        + blockName
        + " {\n  language = 1\n  dimension = \""
        + dimension
        // A short record is one line in canonical form, so `ae fmt` leaves this text as it is.
        + "\"\n  bounds = { min = "
        + corner(min)
        + " max = "
        + corner(max)
        + " }\n}\n";
  }

  /// The file Studio writes before it knows the dimension or the region: the overworld and its
  /// first 256 blocks each way, which a fetch later replaces with the region's own.
  public static String starter(String blockName) {
    return text(
        blockName, "minecraft:overworld", new long[] {0, -64, 0}, new long[] {255, 319, 255});
  }

  /// The file for a fetched region: the whole height of the dimension over the region's blocks.
  public static String forRegion(
      String blockName,
      String dimension,
      int minY,
      int height,
      long cx,
      long cz,
      long countX,
      long countZ) {
    return text(
        blockName,
        dimension,
        new long[] {cx * CHUNK_BLOCKS, minY, cz * CHUNK_BLOCKS},
        new long[] {
          (cx + countX) * CHUNK_BLOCKS - 1, minY + height - 1, (cz + countZ) * CHUNK_BLOCKS - 1
        });
  }

  private static String corner(long[] point) {
    return "[" + point[0] + ", " + point[1] + ", " + point[2] + "]";
  }

  /// Creates the folder and writes `site.ae` in it.
  ///
  /// @param folder the site's folder; it may exist only when it is empty
  /// @return whether the folder was made here, so a caller that undoes the creation knows whether
  ///   it can also remove the folder
  /// @throws IOException if the folder cannot be identified, is not empty, or the file cannot be
  ///   written
  public static boolean create(Path folder, String text) throws IOException {
    var made = make(folder, text, () -> {});
    made.identity().close();
    return made.made();
  }

  /// A directory entry by its real path and filesystem identity. A link in place of the directory
  /// is a replacement even if the link leads to the original directory.
  public record FolderIdentity(Path real, Object key) implements AutoCloseable {
    /// Returns null for a link, a missing or unreadable directory, or a filesystem with no key.
    public static @Nullable FolderIdentity of(Path folder) {
      try {
        var attributes =
            Files.readAttributes(folder, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        var key = attributes.fileKey();
        return attributes.isDirectory() && key != null
            ? new FolderIdentity(folder.toRealPath(), key)
            : null;
      } catch (IOException | RuntimeException unreadable) {
        return null;
      }
    }

    private static FolderIdentity capture(Path folder) throws UnverifiableFolderException {
      var identity = of(folder);
      if (identity != null) return identity;
      try {
        var real = directDirectory(folder);
        if (WindowsDirectoryWatch.availableFor(real))
          return new FolderIdentity(real, WindowsDirectoryWatch.open(real));
      } catch (IOException | RuntimeException failure) {
        throw new UnverifiableFolderException(folder, failure);
      }
      throw new UnverifiableFolderException(folder, null);
    }

    private static Path directDirectory(Path folder) throws IOException {
      var path = folder.toAbsolutePath().normalize();
      var real = path.toRealPath();
      var parent = path.getParent();
      // A Windows junction can look like a directory to the basic attribute view.
      if (parent == null
          || !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)
          || !real.equals(parent.toRealPath().resolve(path.getFileName())))
        throw new IOException("The site must be a directory entry at " + folder);
      return real;
    }

    /// Checks the original entry again before an operation uses its path.
    public boolean matches(Path folder) {
      if (key instanceof WindowsDirectoryWatch watch) {
        try {
          return real.equals(directDirectory(folder)) && watch.matches(real);
        } catch (IOException | RuntimeException unreadable) {
          return false;
        }
      }
      return equals(of(folder));
    }

    /// Releases any directory handle held for the wizard's lifetime.
    @Override
    public void close() {
      if (key instanceof WindowsDirectoryWatch watch) {
        try {
          watch.close();
        } catch (IOException failure) {
          LoggerFactory.getLogger(SiteFile.class)
              .warn("Could not close the site folder handle.", failure);
        }
      }
    }
  }

  /// There is no stable identity for the folder at the path Studio was asked to use.
  public static final class UnverifiableFolderException extends IOException {
    private UnverifiableFolderException(Path folder, @Nullable Throwable cause) {
      super("No stable directory identity at " + folder, cause);
    }
  }

  /// What [#make] did.
  ///
  /// @param made whether the folder was made here
  /// @param identity the folder accepted for use, whether created or already empty. The caller
  ///   closes it when it no longer needs to recheck the folder.
  public record Made(boolean made, FolderIdentity identity) {}

  /// [#create(Path, String)], returning the identity of the folder before writing its site file. A
  /// test can supply `beforeFolder` to make the folder appear before the attempt to create it.
  public static Made make(Path folder, String text, Runnable beforeFolder) throws IOException {
    var parent = folder.toAbsolutePath().getParent();
    if (parent != null) Files.createDirectories(parent);
    beforeFolder.run();
    boolean posix = folder.getFileSystem().supportedFileAttributeViews().contains("posix");
    boolean made = createFolder(folder, posix);
    // Without an identity, there is no basis to remove whatever now occupies the path.
    var identity = FolderIdentity.capture(folder);
    try {
      if (made && posix) {
        // The umask may take bits away from the mode asked for; set it whole, so only the owner
        // can write in the folder, whatever the umask.
        Files.setPosixFilePermissions(folder, FOLDER_MODE);
      }
      if (!made) requireEmpty(folder);
      requireSameFolder(folder, identity);
      writeNewSiteFile(folder, identity, text);
    } catch (IOException | RuntimeException failure) {
      try {
        if (made && identity.matches(folder)) removeEmptyFolder(folder);
      } catch (IOException cleanup) {
        failure.addSuppressed(cleanup);
      } finally {
        identity.close();
      }
      throw failure;
    }
    return new Made(made, identity);
  }

  private static boolean createFolder(Path folder, boolean posix) throws IOException {
    try {
      // Only a successful create gives the caller grounds to trust this folder automatically.
      if (posix) Files.createDirectory(folder, PosixFilePermissions.asFileAttribute(FOLDER_MODE));
      else Files.createDirectory(folder);
      return true;
    } catch (FileAlreadyExistsException existing) {
      if (!Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS))
        throw new IOException(folder + " is not a folder.", existing);
      return false;
    }
  }

  private static void requireEmpty(Path folder) throws IOException {
    try (var entries = Files.list(folder)) {
      if (entries.findAny().isPresent()) throw new IOException(folder + " is not empty.");
    }
  }

  private static void writeNewSiteFile(Path folder, FolderIdentity identity, String text)
      throws IOException {
    var prepared = DesignFiles.temporaryBeside(folder.resolve(NAME), ".site-");
    try {
      Files.writeString(
          prepared,
          text,
          StandardCharsets.UTF_8,
          StandardOpenOption.WRITE,
          StandardOpenOption.TRUNCATE_EXISTING,
          LinkOption.NOFOLLOW_LINKS);
      publishNewSiteFile(prepared, identity);
    } finally {
      if (identity.matches(folder)) Files.deleteIfExists(prepared);
    }
  }

  /// Publishes a complete file beside its temporary name. An atomic move can replace an existing
  /// target even when REPLACE_EXISTING was omitted. A new hard link claims the name exclusively.
  static void publishNewSiteFile(Path prepared, FolderIdentity identity) throws IOException {
    var folder = Objects.requireNonNull(prepared.getParent());
    var file = folder.resolve(NAME);
    requireSameFolder(folder, identity);
    try {
      Files.createLink(file, prepared);
    } catch (FileAlreadyExistsException existing) {
      throw existing;
    } catch (IOException | UnsupportedOperationException linkUnavailable) {
      requireSameFolder(folder, identity);
      copyToNewSiteFile(prepared, file, linkUnavailable);
    }
  }

  private static void copyToNewSiteFile(Path prepared, Path file, Exception linkUnavailable)
      throws IOException {
    // On volumes without hard links, CREATE_NEW still protects a name someone else took. A
    // partially written file can remain after an I/O failure, since that name may have been reused.
    try (var input = Files.newInputStream(prepared, LinkOption.NOFOLLOW_LINKS);
        var output =
            Files.newOutputStream(file, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
      input.transferTo(output);
    } catch (IOException failure) {
      failure.addSuppressed(linkUnavailable);
      throw failure;
    }
  }

  private static void requireSameFolder(Path folder, FolderIdentity identity) throws IOException {
    if (!identity.matches(folder)) throw new IOException("The site folder changed.");
  }

  /// Checks the bytes of a regular site file before granting trust or rewriting it.
  public static boolean hasText(Path file, String text) throws IOException {
    if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return false;
    var expected = text.getBytes(StandardCharsets.UTF_8);
    try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
      return Arrays.equals(expected, input.readNBytes(expected.length + 1));
    }
  }

  /// Replaces the contents of `site.ae` whole, through a temporary file and an atomic move. A new
  /// file gets the mode of any new file, and a replaced one keeps its mode.
  public static void replace(Path file, String text) throws IOException {
    var folder = file.toAbsolutePath().getParent();
    if (folder != null) NewerWorld.requireOlderForm(folder);
    var temporary = DesignFiles.temporaryBeside(file, ".site-");
    try {
      Files.writeString(temporary, text, StandardCharsets.UTF_8);
      DesignFiles.keepMode(temporary, file);
      DurableFiles.force(temporary);
      DurableFiles.replace(temporary, file);
    } finally {
      Files.deleteIfExists(temporary);
    }
  }

  /// Takes back what [#create] made: the `site.ae` it wrote and, when `folderToo` and nothing else
  /// is in it, the folder. A folder with anything else in it is left as it is.
  ///
  /// @param folderToo whether [#create] made the folder, which it reports
  public static void remove(Path folder, boolean folderToo) throws IOException {
    Files.deleteIfExists(folder.resolve(NAME));
    if (folderToo) removeEmptyFolder(folder);
  }

  private static void removeEmptyFolder(Path folder) throws IOException {
    try (var entries = Files.list(folder)) {
      if (entries.findAny().isPresent()) return;
    }
    Files.deleteIfExists(folder);
  }
}
