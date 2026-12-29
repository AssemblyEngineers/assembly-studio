package org.assemblyengine.studio.artifacts;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/// Says whether the site's render archive is the one a saved render was made with.
///
/// A moved camera that meets a `renders/` folder made with another archive is refused by the
/// engine. Checking first lets Studio say what to do before any run. The engine's refusal stays the
/// safety, so this is a courtesy and an answer of "unknown" never blocks a run by itself.
///
/// The hash is of the archive file's bytes. A file is hashed again only when its identity, size or
/// modified time changes.
public final class RenderArchiveGuard {
  public enum Match {
    SAME,
    DIFFERENT,
    UNREADABLE
  }

  /// What the file system says about the archive, cheap to read. It differs when the archive was
  /// replaced or rewritten at the same path, and is empty when the file cannot be read.
  public static String identity(@Nullable Path archive) {
    if (archive == null) return "";
    try {
      var a = Files.readAttributes(archive, BasicFileAttributes.class);
      return a.fileKey() + " " + a.size() + " " + a.lastModifiedTime();
    } catch (IOException | RuntimeException unreadable) {
      return "unreadable";
    }
  }

  private record Stamp(Path path, @Nullable Object key, long size, FileTime modified) {}

  private @Nullable Stamp stamp;
  private @Nullable String hash;

  /// Compares the archive with the fingerprint a render recorded, as `sha256:` and 64 hex digits.
  /// Reads the archive when it changed, so call it off the event thread.
  public synchronized Match compare(Path archive, String recorded) {
    Objects.requireNonNull(recorded);
    try {
      var attributes = Files.readAttributes(archive, BasicFileAttributes.class);
      var current =
          new Stamp(
              archive, attributes.fileKey(), attributes.size(), attributes.lastModifiedTime());
      if (!current.equals(stamp)) {
        hash = fingerprint(archive);
        stamp = current;
      }
      return recorded.equals(hash) ? Match.SAME : Match.DIFFERENT;
    } catch (IOException | RuntimeException unreadable) {
      stamp = null;
      hash = null;
      return Match.UNREADABLE;
    }
  }

  private static String fingerprint(Path archive) throws IOException {
    var digest = ArtifactSha256.newDigest();
    try (InputStream input = Files.newInputStream(archive)) {
      var buffer = new byte[1 << 16];
      for (int read = input.read(buffer); read >= 0; read = input.read(buffer))
        digest.update(buffer, 0, read);
    }
    return ArtifactSha256.finishFingerprint(digest);
  }
}
