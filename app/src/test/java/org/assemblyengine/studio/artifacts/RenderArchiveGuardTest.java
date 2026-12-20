package org.assemblyengine.studio.artifacts;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RenderArchiveGuardTest {
  @TempDir Path folder;

  private static String fingerprint(String text) throws Exception {
    var digest = MessageDigest.getInstance("SHA-256");
    return "sha256:"
        + HexFormat.of().formatHex(digest.digest(text.getBytes(StandardCharsets.UTF_8)));
  }

  @Test
  void theRecordedFingerprintOfTheArchiveBytesIsTheSame() throws Exception {
    var archive = Files.writeString(folder.resolve("assets.zip"), "first archive");
    var guard = new RenderArchiveGuard();
    assertEquals(
        RenderArchiveGuard.Match.SAME, guard.compare(archive, fingerprint("first archive")));
  }

  @Test
  void anotherArchiveIsDifferent() throws Exception {
    var archive = Files.writeString(folder.resolve("assets.zip"), "second archive");
    var guard = new RenderArchiveGuard();
    assertEquals(
        RenderArchiveGuard.Match.DIFFERENT, guard.compare(archive, fingerprint("first archive")));
  }

  @Test
  void aChangedFileIsHashedAgainButAnUnchangedOneIsNot() throws Exception {
    var archive = Files.writeString(folder.resolve("assets.zip"), "first archive");
    var guard = new RenderArchiveGuard();
    assertEquals(
        RenderArchiveGuard.Match.SAME, guard.compare(archive, fingerprint("first archive")));

    Files.writeString(archive, "other archive!");
    Files.setLastModifiedTime(archive, FileTime.fromMillis(1_000_000_000_000L));
    assertEquals(
        RenderArchiveGuard.Match.DIFFERENT, guard.compare(archive, fingerprint("first archive")));
    assertEquals(
        RenderArchiveGuard.Match.SAME, guard.compare(archive, fingerprint("other archive!")));
  }

  @Test
  void aMissingArchiveIsUnreadable() throws Exception {
    var guard = new RenderArchiveGuard();
    assertEquals(
        RenderArchiveGuard.Match.UNREADABLE,
        guard.compare(folder.resolve("missing.zip"), fingerprint("first archive")));
  }
}
