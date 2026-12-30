package org.assemblyengine.studio.workspace.command;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// A site can be shared. The servers file holds keys and must stay outside it.
public final class ServerFileLocation {
  private ServerFileLocation() {}

  /// Resolve existing paths and files that have yet to be created on the disk worker.
  public static boolean inSite(@Nullable Path site, @Nullable Path file) {
    return refusal(site, file, false) != null;
  }

  /// Check both spellings and their real paths. Resolving a link before normalizing `..` can lead
  /// to a different directory than normalizing first. A link inside the shared folder and a target
  /// inside it both make the location unsuitable.
  ///
  /// @param named include the folder when a dialog may refer to multiple sites
  public static @Nullable String refusal(@Nullable Path site, @Nullable Path file, boolean named) {
    if (site == null || file == null) return null;
    var folder = site.toAbsolutePath().normalize();
    var realFolder = real(folder, 0);
    var written = file.toAbsolutePath();
    var plain = written.normalize();
    Path where = null;
    for (var real : List.of(real(written, 0), real(plain, 0))) {
      if (real.startsWith(folder) || real.startsWith(realFolder)) {
        where = real;
        break;
      }
    }
    boolean spelledInside = plain.startsWith(folder) || plain.startsWith(realFolder);
    if (where == null && !spelledInside) return null;
    String place = named ? "the site folder " + folder : "this site’s folder";
    String rule = " A servers file holds keys and must not be in a site folder.";
    if (where == null) {
      return file
          + " is a link in "
          + place
          + " to a file elsewhere."
          + rule
          + " Choose the file itself, by the path it really has.";
    }
    // Said by the path the person gave when that is where the file is, and with where it leads
    // when a link stands between the two.
    boolean direct = spelledInside || where.equals(plain);
    String subject = direct ? file.toString() : file + " leads to " + where + ", which";
    if (!Files.exists(written)) {
      return subject + " would be in " + place + "." + rule + " Choose a place outside the site.";
    }
    return "The servers file "
        + subject
        + " is in "
        + place
        + "."
        + rule
        + (direct ? " Move it out of the site" : " Move " + where + " out of the site")
        + ", then choose it again.";
  }

  /// The real path of the nearest folder above `path` that is there, with the rest of `path` after
  /// it, so a file that is not made yet is still placed where it would be. A link whose target is
  /// not there is followed by what it says, since making the file would make it at the target.
  private static Path real(Path path, int followed) {
    var rest = new ArrayDeque<Path>();
    for (Path at = path; at != null; at = at.getParent()) {
      Path real = null;
      try {
        real = at.toRealPath();
      } catch (IOException | RuntimeException absent) {
        try {
          // More links than any real chain has means a loop, which leads nowhere.
          if (followed < 40 && Files.isSymbolicLink(at)) {
            var target = at.resolveSibling(Files.readSymbolicLink(at)).toAbsolutePath();
            real = real(target, followed + 1);
          }
        } catch (IOException | RuntimeException unreadable) {
          // Treated as a name that is not there.
        }
      }
      if (real != null) {
        for (var name : rest) real = real.resolve(name);
        return real.normalize();
      }
      if (at.getFileName() != null) rest.addFirst(at.getFileName());
    }
    return path.normalize();
  }
}
