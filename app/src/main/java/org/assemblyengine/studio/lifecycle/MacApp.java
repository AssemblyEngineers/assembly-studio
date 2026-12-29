package org.assemblyengine.studio.lifecycle;

import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.Optional;

/// The Mac app that people download, when Studio runs from it. `tools/macos-app/package.py` lays it
/// out: Studio's libraries are in `Contents/app/lib`, and the engine it comes with is beside them.
///
/// @param bundle the app itself, a folder whose name ends in `.app`
public record MacApp(Path bundle) {
  private static final Path CONTENTS = Path.of("Contents", "app");

  /// The app this Studio runs from, or empty for a build of a checkout.
  public static Optional<MacApp> current() {
    try {
      return holding(
          Path.of(MacApp.class.getProtectionDomain().getCodeSource().getLocation().toURI()));
    } catch (URISyntaxException invalid) {
      return Optional.empty();
    }
  }

  static Optional<MacApp> holding(Path library) {
    var folder = library.getParent();
    if (folder == null || !folder.endsWith(CONTENTS.resolve("lib"))) return Optional.empty();
    // A folder that ends in Contents/app/lib has the two folders above lib.
    var contents = Objects.requireNonNull(Objects.requireNonNull(folder.getParent()).getParent());
    var bundle = contents.getParent();
    return bundle != null && Files.isRegularFile(bundle.resolve("Contents/Info.plist"))
        ? Optional.of(new MacApp(bundle))
        : Optional.empty();
  }

  /// The folder of the engine the app comes with.
  public Path engine() {
    return bundle.resolve(CONTENTS).resolve("engine");
  }
}
