package org.assemblyengine.studio.workspace.review;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/// A file or folder of the site that Studio may not read, said in words. The failure the disk gives
/// for it names only a path, which says neither what went wrong nor what to do.
final class UnreadableFiles extends IOException {
  private static final String START = "Studio can’t read ";

  private UnreadableFiles(String named, Throwable cause) {
    super(START + named + ". Make it readable, then try again.", cause);
  }

  /// The words alone, so that a failure shown with its own text shows no class name before them.
  @Override
  public String toString() {
    // The constructor gives it one.
    return Objects.requireNonNull(getMessage());
  }

  /// Whether `detail` is the text of such a failure.
  static boolean says(@Nullable String detail) {
    return detail != null && detail.startsWith(START);
  }

  /// `problem` in words when it is that something under `site` cannot be read, and `problem` as it
  /// is otherwise. A refused write is left as it is, since making a file readable would not help.
  static Throwable explain(Throwable problem, Path site) {
    var denied = problem instanceof UncheckedIOException unchecked ? unchecked.getCause() : problem;
    if (!(denied instanceof AccessDeniedException refused)) return problem;
    var path = Path.of(refused.getFile());
    // A file is out of reach too when a folder above it cannot be entered.
    // Nothing above the site is the builder's to mend here, and a shared one may not be listable.
    for (var below = path; below.getParent() != null && !below.equals(site); ) {
      below = below.getParent();
      if (Files.isDirectory(below) && !readable(below)) path = below;
    }
    // A refused write can name a file that is not there yet, which nothing has to read.
    if (!Files.exists(path) || readable(path)) return problem;
    return new UnreadableFiles(named(path, site), problem);
  }

  private static boolean readable(Path path) {
    return Files.isReadable(path) && (!Files.isDirectory(path) || Files.isExecutable(path));
  }

  private static String named(Path path, Path site) {
    if (path.equals(site)) return "the site folder";
    return path.startsWith(site)
        ? site.relativize(path).toString().replace('\\', '/')
        : path.toString();
  }
}
