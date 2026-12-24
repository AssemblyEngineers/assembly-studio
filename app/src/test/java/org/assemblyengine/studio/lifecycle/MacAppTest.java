package org.assemblyengine.studio.lifecycle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MacAppTest {
  @TempDir Path directory;

  @Test
  void aLibraryInADownloadedAppNamesTheAppAndItsEngine() throws Exception {
    var bundle = directory.resolve("Assembly Studio.app");
    var library = bundle.resolve("Contents/app/lib/app.jar");
    Files.createDirectories(library.getParent());
    Files.writeString(bundle.resolve("Contents/Info.plist"), "");

    var app = MacApp.holding(library).orElseThrow();

    assertEquals(bundle, app.bundle());
    assertEquals(bundle.resolve("Contents/app/engine"), app.engine());
  }

  @Test
  void aBuildOfACheckoutIsNoApp() {
    assertEquals(
        Optional.empty(),
        MacApp.holding(directory.resolve("build/install/assembly-studio/lib/app.jar")));
    assertEquals(
        Optional.empty(), MacApp.holding(directory.resolve("Other.app/Contents/app/lib/app.jar")));
    assertTrue(MacApp.current().isEmpty());
  }
}
