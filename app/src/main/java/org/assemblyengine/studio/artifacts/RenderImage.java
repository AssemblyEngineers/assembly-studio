package org.assemblyengine.studio.artifacts;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/// Bounded decoding of one explicitly selected render. This does not verify render provenance.
public final class RenderImage {
  private static final java.util.concurrent.Semaphore DECODER =
      new java.util.concurrent.Semaphore(1);
  private static final int MAX_BYTES = 16 * 1024 * 1024;

  public enum Status {
    ABSENT,
    UNREADABLE,
    REFUSED,
    MALFORMED,
    UNSUPPORTED,
    UNVERIFIED
  }

  /// The decoded image is caller-owned and must not be shared as immutable data.
  public record Result(Status status, String reason, BufferedImage image) {
    public Result {
      Objects.requireNonNull(status);
      Objects.requireNonNull(reason);
      if ((status == Status.UNVERIFIED) != (image != null))
        throw new IllegalArgumentException("Only a readable result carries an image");
    }
  }

  private RenderImage() {}

  public static Result read(Path site, String planId, RenderInspection.Rendered entry) {
    try {
      DECODER.acquire();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return result(Status.REFUSED, "Render image loading was interrupted");
    }
    try {
      return readAdmitted(site, planId, entry);
    } finally {
      DECODER.release();
    }
  }

  private static Result readAdmitted(Path site, String planId, RenderInspection.Rendered entry) {
    if (site == null
        || planId == null
        || !planId.matches("p-[0-9a-f]{16}")
        || entry == null
        || !entry.view().matches("[a-z][a-z0-9_]*")
        || !Set.of("after", "before", "change").contains(entry.image()))
      return result(Status.REFUSED, "Invalid render selection");
    Path path = site.toAbsolutePath().normalize();
    try {
      for (String part :
          List.of(".ae", "plans", planId, "renders", entry.view() + "." + entry.image() + ".png")) {
        path = path.resolve(part);
        if (Files.isSymbolicLink(path))
          return result(Status.REFUSED, "Symbolic link in render path");
        if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS))
          return result(Status.ABSENT, "Render image is absent");
        if (!part.endsWith(".png") && !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS))
          return result(Status.UNREADABLE, "Render path is not a directory");
      }
      if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
        return result(Status.UNREADABLE, "Render image is not a regular file");
      byte[] bytes;
      try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
        bytes = input.readNBytes(MAX_BYTES + 1);
      }
      if (bytes.length > MAX_BYTES)
        return result(Status.REFUSED, "Render image exceeds Studio's byte limit");
      try {
        var image = RenderPng.decode(bytes, entry.provenance().imageHash());
        return new Result(
            Status.UNVERIFIED,
            "Image format and hash checked. This does not prove who created the render or what is in the world now.",
            image);
      } catch (RenderPng.Invalid e) {
        return result(e.unsupported ? Status.UNSUPPORTED : Status.MALFORMED, e.getMessage());
      }

    } catch (IOException | SecurityException e) {
      return result(Status.UNREADABLE, "Cannot read " + path + ": " + e);
    }
  }

  private static Result result(Status status, String reason) {
    return new Result(status, reason, null);
  }
}
