package org.assemblyengine.studio.documents;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.jspecify.annotations.Nullable;

/// Names and creates a design file in a site.
///
/// The engine's language contract makes a design file any file under the site whose name ends in
/// `.ae`, except `site.ae` at the root, anything under a folder whose name starts with a dot and
/// anything under `data/` at the root. Its architecture stops a site that holds a link, a name that
/// is not in Unicode's composed form or two names that differ only by case. A name is refused here
/// when the engine would not read the file as a design file, when the site would stop loading, or
/// when Studio's own site listing would not show the file.
public final class NewDesignFile {
  private static final String SUFFIX = ".ae";
  private static final int MAX_NAME_BYTES = 255;

  private NewDesignFile() {}

  /// What Studio makes of a typed name.
  public sealed interface Answer permits Accepted, Refused {}

  /// @param file the design file to create, relative to the site folder
  public record Accepted(Path file) implements Answer {}

  /// @param reason one sentence or two for the builder, saying what to change
  public record Refused(String reason) implements Answer {}

  /// Checks the spelling of a typed name without reading the site folder, and adds `.ae` when the
  /// name does not end with it.
  public static Answer spelled(String typed) {
    // The engine stops a site whose paths are not composed, so a decomposed name a keyboard or a
    // paste supplies is composed rather than refused: the builder sees the same letters.
    var text = composed(typed.strip());
    var refusal = pathTextRefusal(text);
    if (refusal != null) return refusal;
    var parts = new ArrayList<>(List.of(text.split("/", -1)));
    for (var part : parts) {
      refusal = componentRefusal(part);
      if (refusal != null) return refusal;
    }
    var name = parts.getLast();
    if (!name.endsWith(SUFFIX)) {
      // The engine compares the ending exactly, so a file named east.AE would not be read.
      if (name.regionMatches(true, name.length() - SUFFIX.length(), SUFFIX, 0, SUFFIX.length()))
        return new Refused("End the name with .ae in lower case.");
      parts.set(parts.size() - 1, name + SUFFIX);
    }
    refusal = designLocationRefusal(parts);
    if (refusal != null) return refusal;
    refusal = lengthRefusal(parts);
    if (refusal != null) return refusal;
    try {
      return new Accepted(
          Path.of(parts.getFirst(), parts.subList(1, parts.size()).toArray(String[]::new)));
    } catch (InvalidPathException invalid) {
      return new Refused("Remove the characters that can’t be in a file name.");
    }
  }

  private static @Nullable Refused pathTextRefusal(String text) {
    if (text.isEmpty()) return new Refused("Enter a name for the design file.");
    if (text.chars().anyMatch(Character::isISOControl))
      return new Refused("Remove the characters that can’t be in a file name.");
    if (text.indexOf('\\') >= 0) return new Refused("Use / between a folder and the file name.");
    // Refused on every platform, so a site made here opens on Windows, where D:east is a path on
    // another drive and plots:east is a second stream of the file plots.
    if (text.indexOf(':') >= 0) return new Refused("Remove the colon from the name.");
    if (text.startsWith("/") || text.startsWith("~/"))
      return new Refused("Name the file from the site folder, such as plots/east.ae.");
    if (text.endsWith("/")) return new Refused("Add a file name after the folder.");
    return null;
  }

  private static @Nullable Refused componentRefusal(String part) {
    if (part.isEmpty()) return new Refused("Remove the empty folder name between the slashes.");
    if (!part.equals(part.strip())) return new Refused("Remove the spaces around /.");
    if (part.equals(".") || part.equals(".."))
      return new Refused(
          "The name can’t use . or .. as a folder. A design file stays in the site folder.");
    return null;
  }

  private static @Nullable Refused designLocationRefusal(List<String> parts) {
    for (var folder : parts.subList(0, parts.size() - 1)) {
      if (folder.startsWith("."))
        return new Refused(
            "The engine doesn’t read design files in a folder whose name starts with a dot."
                + " Choose another folder.");
    }
    var name = parts.getLast();
    if (name.startsWith("."))
      return new Refused(
          "Studio doesn’t list files whose names start with a dot. Choose another name.");
    if (parts.size() == 1)
      return name.equals("site.ae")
          ? new Refused("site.ae holds the site block. Choose another name.")
          : null;
    var top = parts.getFirst();
    if (top.equalsIgnoreCase("data"))
      return new Refused(
          "The engine reads the files in data as data, not as design files."
              + " Choose another folder.");
    if (top.equalsIgnoreCase("receipts"))
      return new Refused(
          "Studio doesn’t make design files in receipts, which holds saved engine results."
              + " Choose another folder.");
    if (top.equalsIgnoreCase("index"))
      return new Refused(
          "Studio doesn’t make design files in index, which holds the engine’s ownership index."
              + " Choose another folder.");
    return null;
  }

  private static @Nullable Refused lengthRefusal(List<String> parts) {
    for (int index = 0; index < parts.size(); index++) {
      // The limit of the volumes Studio runs on, counted as they count it. Without this the
      // builder would only learn that the file could not be created.
      if (parts.get(index).getBytes(StandardCharsets.UTF_8).length <= MAX_NAME_BYTES) continue;
      return new Refused(
          index == parts.size() - 1
              ? "The file name is too long. Shorten it to 255 bytes or fewer, counting .ae."
              : "A folder name is too long. Shorten it to 255 bytes or fewer.");
    }
    return null;
  }

  /// Checks a typed name as [#spelled] does, then against the files the site already holds.
  ///
  /// @param root the site folder
  public static Answer check(Path root, String typed) {
    var answer = spelled(typed);
    if (!(answer instanceof Accepted accepted)) return answer;
    var taken = taken(root, accepted.file());
    return taken == null ? accepted : new Refused(taken);
  }

  /// Why the site can't hold a new file at `file`, or null when it can: something is there already,
  /// a name on the way differs only by case, or a folder on the way is a link or a file.
  ///
  /// @param root the site folder
  static @Nullable String taken(Path root, Path file) {
    var folder = root;
    for (int i = 0; i < file.getNameCount(); i++) {
      var wanted = file.getName(i).toString();
      boolean last = i == file.getNameCount() - 1;
      Path existing;
      try {
        existing = sameName(folder, wanted);
      } catch (IOException | DirectoryIteratorException unreadable) {
        return "Studio couldn’t read "
            + (folder.equals(root) ? "the site folder" : shown(root, folder))
            + " to check the name.";
      }
      // Nothing is here yet, so nothing below it can be in the way either.
      if (existing == null) return null;
      var stored = existing.getFileName().toString();
      var found = composed(stored);
      var shown = shown(root, folder.resolve(found));
      if (last) return shown + " already exists. Choose another name.";
      if (!found.equals(wanted))
        return "A folder named "
            + found
            + " already exists, and the engine stops a site with two names that differ only"
            + " by case. Use "
            + found
            + " instead.";
      // Checked before the folder is used: on a volume that tells the two forms apart, the
      // composed path names nothing, and on one that does not, the engine still stops the site.
      if (!stored.equals(found))
        return "The folder "
            + shown
            + " stores its accented letters as separate characters, and the engine stops a"
            + " site with such a name. Rename the folder, then try again.";
      if (Files.isSymbolicLink(existing))
        return shown
            + " is a link, and the engine stops a site that holds one. Choose another folder.";
      if (!Files.isDirectory(existing, LinkOption.NOFOLLOW_LINKS))
        return shown + " is a file, not a folder. Choose another folder.";
      folder = existing;
    }
    return null;
  }

  private static String composed(String name) {
    return Normalizer.normalize(name, Normalizer.Form.NFC);
  }

  private static String shown(Path root, Path file) {
    return root.relativize(file).toString().replace('\\', '/');
  }

  /// The entry of `folder` whose name is `wanted` or differs from it only by case, as the folder
  /// stores it, or null when there is none. The folder is listed rather than probed, so the answer
  /// is the same on a volume that ignores case and on one that does not.
  ///
  /// Case is compared a character at a time, which is not every volume's rule: one that treats `ß`
  /// and `SS` as the same name is not matched here. That is left as it is, since no table of one
  /// volume's rule is right for another. A name missed this way is still not overwritten: [#create]
  /// fails on it and the builder is told the name exists.
  private static @Nullable Path sameName(Path folder, String wanted) throws IOException {
    Path variant = null;
    try (var entries = Files.newDirectoryStream(folder)) {
      for (var entry : entries) {
        var name = composed(entry.getFileName().toString());
        if (name.equals(wanted)) return entry;
        if (name.equalsIgnoreCase(wanted)) variant = entry;
      }
    }
    return variant;
  }

  /// The dialog accepts names relative to the assembly, but returns paths relative to the world for
  /// the editor, language service and history. A root-only caller retains the legacy guard.
  public static final class Names {
    private final Path root;
    private final StudioDocument.@Nullable WorldSite site;
    private final @Nullable WorldDesigns designs;

    public Names(Path root) {
      this.root = root;
      site = null;
      designs = null;
    }

    public Names(StudioDocument.WorldSite site) {
      root = site.root();
      this.site = site;
      designs = site.world().isPresent() ? new WorldDesigns(site) : null;
    }

    public Path root() {
      return root;
    }

    public String suggestion(String name) {
      if (designs == null) return name;
      var prefix = designs.assembly() + "/";
      return name.startsWith(prefix) ? name.substring(prefix.length()) : name;
    }

    public Answer check(String typed) {
      if (designs == null) return NewDesignFile.check(root, typed);
      var spelling = spelled(typed);
      if (!(spelling instanceof Accepted accepted)) return spelling;
      var file = designs.assembly().resolve(accepted.file());
      try {
        designs.check(file);
        var taken = taken(root, file);
        return taken == null ? new Accepted(file) : new Refused(taken);
      } catch (IOException failure) {
        return new Refused("Choose a new design file inside the assembly.");
      }
    }

    public Created create(Path file, String text) throws IOException {
      if (designs == null) return NewDesignFile.create(root, file, text);
      var scoped = designs;
      return scoped
          .lock()
          .locked(() -> {
            scoped.check(file);
            var checked = check(shown(root.resolve(scoped.assembly()), root.resolve(file)));
            if (!(checked instanceof Accepted accepted) || !accepted.file().equals(file))
              throw new IOException("Choose a new design file inside the assembly.");
            var made = writeChecked(root, file, text);
            return new Created(file, made.added(), site);
          });
    }
  }

  /// What [#create] added to the site, so that a creation nobody is waiting for can be taken back.
  ///
  /// @param file the created file, relative to the site folder
  /// @param added the file and the folders made for it, as absolute paths, deepest first
  public record Created(Path file, List<Path> added, StudioDocument.@Nullable WorldSite site) {
    public Created(Path file, List<Path> added) {
      this(file, added, null);
    }

    public Created {
      added = List.copyOf(added);
    }

    /// Removes the file and the folders made for it. The file is removed only while it is still
    /// empty, and a folder only while nothing else is in it.
    public void remove() {
      if (added.isEmpty()) return;
      var root = added.getFirst();
      for (var i = 0; i < file.getNameCount(); i++) root = Objects.requireNonNull(root.getParent());
      if (site != null) {
        var scoped = new WorldDesigns(site);
        try {
          scoped
              .lock()
              .locked(() -> {
                scoped.check(file);
                if (scoped.mapped(file)) return null;
                var path = site.root().resolve(file);
                for (var entry : added) {
                  if (!path.equals(entry) || path.equals(site.root().resolve(scoped.assembly())))
                    return null;
                  path = Objects.requireNonNull(path.getParent());
                }
                removeEmpty();
                return null;
              });
        } catch (IOException changed) {
          // A changed world or a busy writer leaves the file for the next scan.
        }
        return;
      }
      if (NewerWorld.at(root)) return;
      removeEmpty();
    }

    private void removeEmpty() {
      if (!removeEmptyFile(added.getFirst())) return;
      for (var folder : added.subList(1, added.size())) {
        try {
          Files.delete(folder);
        } catch (IOException kept) {
          return;
        }
      }
    }

    private static boolean removeEmptyFile(Path path) {
      try {
        var attributes =
            Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attributes.isRegularFile() || attributes.size() != 0) return false;
        Files.delete(path);
        return true;
      } catch (IOException kept) {
        return false;
      }
    }
  }

  /// Creates the empty design file, and the folders it names that the site lacks.
  ///
  /// An empty file is a valid design file: the contract's grammar allows a file with no blocks, and
  /// its canonical form is the empty file. The file is created only if nothing has taken its name
  /// since [#check], and a folder this call made is removed again when the file cannot be made.
  ///
  /// @param root the site folder
  /// @param file the checked path, relative to the site folder
  /// @throws FileAlreadyExistsException if a file took the name after the check
  /// @throws IOException if a folder or the file cannot be created
  public static Created create(Path root, Path file) throws IOException {
    return create(root, file, "");
  }

  /// Creates a design file with its initial text, without opening any file that took the name. If
  /// writing fails after the name is taken, the partial file stays for the builder to inspect.
  public static Created create(Path root, Path file, String text) throws IOException {
    var spelling = spelled(file.toString().replace(file.getFileSystem().getSeparator(), "/"));
    if (!(spelling instanceof Accepted accepted) || !accepted.file().equals(file))
      throw new IOException("Expected a checked site-relative design file.");
    return write(root, file, text);
  }

  /// Writes a new file with `text`, and the folders on the way that the site lacks, without opening
  /// any file that took the name.
  static Created write(Path root, Path file, String text) throws IOException {
    NewerWorld.requireOlderForm(root);
    return writeChecked(root, file, text);
  }

  private static Created writeChecked(Path root, Path file, String text) throws IOException {
    byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
    var made = new ArrayList<Path>();
    try {
      var folder = root;
      for (int i = 0; i < file.getNameCount() - 1; i++) {
        folder = folder.resolve(file.getName(i));
        if (Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)) continue;
        Files.createDirectory(folder);
        made.add(folder);
      }
      var target = root.resolve(file);
      writeNew(target, bytes);
      made.add(target);
      return new Created(file, made.reversed());
    } catch (Incomplete incomplete) {
      throw incomplete;
    } catch (IOException | RuntimeException failure) {
      for (var folder : made.reversed()) {
        try {
          Files.delete(folder);
        } catch (IOException kept) {
          failure.addSuppressed(kept);
        }
      }
      throw failure;
    }
  }

  private static void writeNew(Path target, byte[] contents) throws IOException {
    // CREATE_NEW claims the name and opens the file in one operation. Even an empty file placed
    // here since the check belongs to its creator.
    var output =
        Files.newOutputStream(target, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
    try (output) {
      output.write(contents);
    } catch (IOException failure) {
      throw new Incomplete(failure);
    }
  }

  /// The file was opened for creation, but writing or closing it failed.
  public static final class Incomplete extends IOException {
    private static final long serialVersionUID = 1L;

    private Incomplete(IOException cause) {
      super(cause);
    }
  }
}
