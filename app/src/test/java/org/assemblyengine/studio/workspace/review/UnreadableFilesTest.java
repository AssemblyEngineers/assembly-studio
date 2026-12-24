package org.assemblyengine.studio.workspace.review;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class UnreadableFilesTest {
  private static final String SAID = ". Make it readable, then try again.";

  @TempDir Path temp;
  private final List<Path> locked = new ArrayList<>();

  @AfterEach
  void unlock() throws IOException {
    for (var path : locked)
      Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rwx------"));
  }

  /// A shared folder above the site may be one to pass through and not to list.
  @Test
  void theFolderNamedIsNeverAboveTheSite() throws Exception {
    var share = Files.createDirectories(temp.resolve("share")).toRealPath();
    var site = share.resolve("site");
    var kit = Files.createDirectories(site.resolve("data/kits")).resolve("wall.aekit");
    Files.writeString(kit, "wall\n");
    lock(kit, "---------");
    lock(share, "--x------");

    assertEquals(
        "Studio can’t read data/kits/wall.aekit" + SAID,
        UnreadableFiles.explain(new AccessDeniedException(kit.toString()), site).getMessage());
    // Nothing on the way to a file that is only not writable has to be made readable.
    var refused = new AccessDeniedException(site.resolve("data/kits/new.aekit").toString());
    assertSame(refused, UnreadableFiles.explain(refused, site));
    var itself = new AccessDeniedException(site.toString());
    assertSame(itself, UnreadableFiles.explain(itself, site));
  }

  @Test
  void aSiteThatCannotBeEnteredIsNamedAsTheSiteFolder() throws Exception {
    var site = Files.createDirectories(temp.resolve("site")).toRealPath();
    var design = Files.writeString(site.resolve("site.ae"), "site x {\n}\n");
    lock(site, "---------");

    assertEquals(
        "Studio can’t read the site folder" + SAID,
        UnreadableFiles.explain(new AccessDeniedException(design.toString()), site).getMessage());
  }

  private void lock(Path file, String mode) throws IOException {
    locked.addFirst(file);
    Files.setPosixFilePermissions(file, PosixFilePermissions.fromString(mode));
    assumeTrue(!Files.isReadable(file), "permissions are not enforced");
  }
}
