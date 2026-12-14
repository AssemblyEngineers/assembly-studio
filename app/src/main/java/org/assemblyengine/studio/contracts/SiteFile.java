package org.assemblyengine.studio.contracts;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Locale;
import java.util.regex.Pattern;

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
  private static final java.util.Set<PosixFilePermission> FOLDER_MODE =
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
  ///   the folder is its to remove
  /// @throws IOException if the folder is not empty or the file cannot be written
  public static boolean create(Path folder, String text) throws IOException {
    return make(folder, text, () -> {}).made();
  }

  /// A folder by its real path and its file key, which together say it is the same folder.
  public record FolderIdentity(Path real, Object key) {
    /// The folder's identity now, or null when it cannot be read or the file system gives no key.
    public static FolderIdentity of(Path folder) {
      try {
        var real = folder.toRealPath();
        var key =
            Files.readAttributes(real, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS)
                .fileKey();
        return key == null ? null : new FolderIdentity(real, key);
      } catch (IOException | RuntimeException unreadable) {
        return null;
      }
    }
  }

  /// What [#make] did.
  ///
  /// @param made whether the folder was made here
  /// @param identity the folder just after it was made, or null when it was not made here or could
  ///   not be read
  public record Made(boolean made, FolderIdentity identity) {}

  /// [#create(Path, String)], saying also which folder it made, read straight after making it, and
  /// with `beforeFolder` run just before the folder is made, so a test can make the folder appear
  /// in between, as another user can.
  public static Made make(Path folder, String text, Runnable beforeFolder) throws IOException {
    var parent = folder.toAbsolutePath().getParent();
    if (parent != null) Files.createDirectories(parent);
    beforeFolder.run();
    boolean posix = folder.getFileSystem().supportedFileAttributeViews().contains("posix");
    boolean made;
    FolderIdentity identity = null;
    try {
      // Made in one step that fails if the folder is there, so a folder someone else made after
      // any earlier check is never reported as made here. The caller trusts only a folder it made.
      if (posix) Files.createDirectory(folder, PosixFilePermissions.asFileAttribute(FOLDER_MODE));
      else Files.createDirectory(folder);
      made = true;
    } catch (FileAlreadyExistsException existing) {
      made = false;
      if (!Files.isDirectory(folder)) throw new IOException(folder + " is not a folder.");
      try (var entries = Files.list(folder)) {
        if (entries.findAny().isPresent()) throw new IOException(folder + " is not empty.");
      }
    }
    try {
      if (made) {
        // The umask may take bits away from the mode asked for; set it whole, so only the owner
        // can write in the folder, whatever the umask.
        if (posix) Files.setPosixFilePermissions(folder, FOLDER_MODE);
        identity = FolderIdentity.of(folder);
      }
      replace(folder.resolve(NAME), text);
    } catch (IOException | RuntimeException failure) {
      remove(folder, made);
      throw failure;
    }
    return new Made(made, identity);
  }

  /// Replaces the contents of `site.ae` whole, through a temporary file and an atomic move. A new
  /// file gets the mode of any new file, and a replaced one keeps its mode.
  public static void replace(Path file, String text) throws IOException {
    var temporary = DesignFiles.temporaryBeside(file, ".site-");
    try {
      Files.writeString(temporary, text, StandardCharsets.UTF_8);
      DesignFiles.keepMode(temporary, file);
      Files.move(
          temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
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
    if (!folderToo) return;
    try (var entries = Files.list(folder)) {
      if (entries.findAny().isPresent()) return;
    }
    Files.deleteIfExists(folder);
  }
}
