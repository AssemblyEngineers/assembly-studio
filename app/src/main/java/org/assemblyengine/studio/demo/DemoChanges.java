package org.assemblyengine.studio.demo;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;
import org.assemblyengine.studio.review.DesignChanges;
import org.assemblyengine.studio.serve.DesignCellsFile;

/// The design cells of the demo site before and after an edit, for the list of changes.
///
/// The two files under `demo/changes/<site>/` are written by hand to the design cells schema and
/// read the way a real file is, so they are checked against it. They hold the four elements of the
/// demo site's plots: the platform deck loses two columns, gains four and changes its last two
/// rows, the approach road turns two stairs, the fence is gone and a signal post is new, while the
/// old shed is as it was.
public final class DemoChanges {
  private DemoChanges() {}

  /// The design cells before the edit.
  ///
  /// @param siteDir the demo site's directory, `demo/sites/<site>`
  /// @throws IOException if the file cannot be read
  public static DesignCellsFile before(Path siteDir) throws IOException {
    return DesignCellsFile.readAt(directory(siteDir).resolve("before.json"));
  }

  /// The design cells after the edit.
  ///
  /// @param siteDir the demo site's directory, `demo/sites/<site>`
  /// @throws IOException if the file cannot be read
  public static DesignCellsFile after(Path siteDir) throws IOException {
    return DesignCellsFile.readAt(directory(siteDir).resolve("after.json"));
  }

  /// What changed between the two.
  ///
  /// @throws IOException if either file cannot be read
  public static DesignChanges changes(Path siteDir) throws IOException {
    return DesignChanges.compare(before(siteDir), after(siteDir));
  }

  private static Path directory(Path siteDir) {
    var root = siteDir.toAbsolutePath().normalize();
    // A demo site is demo/sites/<name>.
    var demo = Objects.requireNonNull(Objects.requireNonNull(root.getParent()).getParent());
    return demo.resolve("changes").resolve(root.getFileName());
  }
}
