package org.assemblyengine.studio.documents;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import org.assemblyengine.studio.artifacts.SiteWriteLock;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.contracts.SitePath;
import org.jspecify.annotations.Nullable;

/// Names and creates a kit file under the site's `data/`, as [NewDesignFile] does a design file. A
/// kit is data a design names, so it stays out of the folders whose files the engine's solvers
/// write, and takes only a path a design can name and Studio reads.
public final class NewKitFile {
  private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9_]*+");
  // A segment of the engine's data path, without which a design gets AE2340 malformed_path.
  private static final Pattern FOLDER = Pattern.compile("[a-z][a-z0-9_]*+(?:\\.[a-z0-9_]++)?+");
  // The names from the site to a kit that Open kit walks to and a checkpoint holds.
  private static final int MAX_NAMES = 8;
  private static final int MAX_NAME_BYTES = 255;
  private static final String SUFFIX = ".aekit";

  private NewKitFile() {}

  public sealed interface Answer permits Accepted, Refused {}

  /// @param file the kit file to create, relative to the site folder
  public record Accepted(Path file) implements Answer {}

  public record Refused(String reason) implements Answer {}

  /// Checks a folder under `data/` and a kit's name without reading the site folder. The name is
  /// the file's name and the kit's, so it follows the language's rule for a name.
  public static Answer spelled(String folder, String name) {
    var file = name.strip();
    if (file.isEmpty()) return new Refused("Enter a name for the kit.");
    if (!NAME.matcher(file).matches())
      return new Refused(
          "A name starts with a lowercase letter and holds lowercase letters, digits and"
              + " underscores.");
    var typed = Normalizer.normalize(folder.strip(), Normalizer.Form.NFC);
    var parts = new ArrayList<String>();
    var refusal = folderParts(typed, parts);
    if (refusal != null) return refusal;
    parts.add(file + SUFFIX);
    if (parts.getLast().getBytes(StandardCharsets.UTF_8).length > MAX_NAME_BYTES)
      return new Refused("The name is too long. Shorten it to 249 letters or fewer.");
    var at = Path.of("data", parts.toArray(String[]::new));
    return new Accepted(at);
  }

  private static @Nullable Refused folderParts(String typed, List<String> parts) {
    if (typed.isEmpty()) return null;
    if (typed.chars().anyMatch(Character::isISOControl) || typed.indexOf(':') >= 0)
      return new Refused("Remove the characters that can’t be in a folder name.");
    if (typed.indexOf('\\') >= 0) return new Refused("Use / between folders.");
    if (typed.startsWith("/") || typed.startsWith("~"))
      return new Refused("Name the folder from data, such as kits.");
    var text = typed.endsWith("/") ? typed.substring(0, typed.length() - 1) : typed;
    var names = new ArrayList<>(List.of(text.split("/", -1)));
    // The folder is inside data, so a builder who names data means the same place.
    if (names.getFirst().equals("data")) names.removeFirst();
    for (var part : names) {
      var refusal = folderName(part);
      if (refusal != null) return refusal;
    }
    if (!names.isEmpty()) {
      var top = names.getFirst();
      if (top.equalsIgnoreCase("solved") || top.equalsIgnoreCase("stores"))
        return new Refused(
            "data/"
                + top.toLowerCase(Locale.ROOT)
                + " holds what solvers write. Choose another folder.");
    }
    // data and the file are two of the names.
    if (names.size() > MAX_NAMES - 2)
      return new Refused(
          "A kit can be at most "
              + (MAX_NAMES - 2)
              + " folders below data. Open kit and checkpoints read no deeper.");
    parts.addAll(names);
    return null;
  }

  private static @Nullable Refused folderName(String part) {
    if (part.isEmpty()) return new Refused("Remove the empty folder name between the slashes.");
    if (!part.equals(part.strip())) return new Refused("Remove the spaces around /.");
    if (part.startsWith("."))
      return new Refused("A folder’s name can’t start with a dot. A kit stays under data.");
    if (part.getBytes(StandardCharsets.UTF_8).length > MAX_NAME_BYTES)
      return new Refused("A folder name is too long. Shorten it to 255 bytes or fewer.");
    if (!FOLDER.matcher(part).matches())
      return new Refused(
          "A design can’t name a kit in "
              + part
              + ". A folder’s name starts with a lowercase letter and holds lowercase letters,"
              + " digits and underscores, with at most one dot before an ending.");
    return null;
  }

  /// Checks the spelling and then the files the site already holds, so that no file is replaced and
  /// none differs from another only by case.
  public static Answer check(Path root, String folder, String name) {
    return switch (spelled(folder, name)) {
      case Refused refused -> refused;
      case Accepted accepted -> {
        var taken = NewDesignFile.taken(root, accepted.file());
        yield taken == null ? accepted : new Refused(taken);
      }
    };
  }

  /// A world dialog takes the same names under data, and returns a physical path for the editor.
  public static Answer check(WorldInspection.World world, String folder, String name) {
    var assembly = Path.of(world.assembly().name());
    var checked = check(world.format().root().resolve(assembly), folder, name);
    return checked instanceof Accepted accepted
        ? new Accepted(assembly.resolve(accepted.file()))
        : checked;
  }

  /// Recheck the exact target under the world write lock, including folder spelling and links.
  public static void create(WorldInspection.World world, Path file, String text)
      throws IOException {
    var format = world.format();
    var root = format.root();
    new SiteWriteLock(root, format)
        .locked(() -> {
          world.checkCurrent();
          format.checkAssemblyFile(file);
          var local = Path.of(format.assembly()).relativize(file);
          var name = local.getFileName().toString();
          if (!local.startsWith("data")
              || local.getNameCount() < 2
              || !name.endsWith(SUFFIX)
              || !(check(
                      world,
                      SitePath.slashed(local.subpath(0, local.getNameCount() - 1)),
                      name.substring(0, name.length() - SUFFIX.length()))
                  instanceof Accepted accepted)
              || !accepted.file().equals(file))
            throw new IOException("Choose a new kit file inside the assembly’s data folder.");
          return NewDesignFile.writeChecked(root, file, text);
        });
  }

  /// Creates the kit with its text, and the folders it names that the site lacks, without opening
  /// any file that took the name.
  ///
  /// @param file the checked path, relative to the site folder
  public static NewDesignFile.Created create(Path root, Path file, String text) throws IOException {
    return NewDesignFile.write(root, file, text);
  }
}
