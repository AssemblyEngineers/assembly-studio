package org.assemblyengine.studio.ui;

import java.io.File;
import java.nio.file.Path;
import java.util.function.ToIntFunction;

/// How Studio writes a local path for a person to read.
///
/// A path under the home folder is shown with that folder written as `~`. It is shorter, and it
/// keeps the account name off a shared screen. This is display text only: anything that runs,
/// stores or compares a path uses the path itself.
public final class DisplayPath {
  private static final String ELLIPSIS = "…";

  private DisplayPath() {}

  /// The home folder of the account Studio runs as, read each time so a test or capture that sets
  /// `user.home` sees its own.
  public static Path home() {
    return Path.of(System.getProperty("user.home", "")).toAbsolutePath().normalize();
  }

  /// `path` with the home folder written as `~`.
  public static String of(Path path) {
    return of(path, home());
  }

  /// `path` with `home` written as `~`. Only whole folder names match, so a sibling such as
  /// `/Users/ann2` stays as it is when the home folder is `/Users/ann`.
  public static String of(Path path, Path home) {
    // The file system root as home would put every path under it.
    if (home == null || home.getNameCount() == 0) return path.toString();
    var base = home.toAbsolutePath().normalize();
    var normal = path.toAbsolutePath().normalize();
    if (normal.equals(base)) return "~";
    return normal.startsWith(base)
        ? "~" + File.separator + base.relativize(normal)
        : path.toString();
  }

  /// `text` cut in the middle until it is at most `available` wide. The end, from the last
  /// separator on, is always kept whole, since the folder name is what tells sites apart. The
  /// beginning keeps as much as fits, so `~/` and the first folders stay readable.
  ///
  /// When even the ellipsis and the folder name are too wide, that is what it returns, and the
  /// component clips it: a partial folder name would name the wrong site.
  public static String elideMiddle(String text, ToIntFunction<String> width, int available) {
    if (available <= 0 || width.applyAsInt(text) <= available) return text;
    int cut = text.lastIndexOf(File.separatorChar);
    if (cut <= 0) return text;
    var tail = text.substring(cut);
    for (int keep = cut - 1; keep > 0; keep--) {
      var candidate = text.substring(0, keep) + ELLIPSIS + tail;
      if (width.applyAsInt(candidate) <= available) return candidate;
    }
    return ELLIPSIS + tail;
  }
}
