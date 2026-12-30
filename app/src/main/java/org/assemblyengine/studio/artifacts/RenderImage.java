package org.assemblyengine.studio.artifacts;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Semaphore;
import org.jspecify.annotations.Nullable;

/// Bounded decoding of one explicitly selected render. This does not verify render provenance.
public final class RenderImage {
  private static final Semaphore DECODER = new Semaphore(1);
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
  public record Result(Status status, String reason, @Nullable BufferedImage image) {
    public Result {
      Objects.requireNonNull(status);
      Objects.requireNonNull(reason);
      if ((status == Status.UNVERIFIED) != (image != null))
        throw new IllegalArgumentException("Only a readable result carries an image");
    }
  }

  private RenderImage() {}

  public static Result read(Path site, String planId, RenderInspection.Rendered entry) {
    return read(site, List.of(".ae", "plans"), planId, entry);
  }

  public static Result read(WorldFormat world, String planId, RenderInspection.Rendered entry) {
    if (!validSelection(world.root(), planId, entry))
      return result(Status.REFUSED, "Invalid render selection");
    try {
      var metadata = WorldPlan.metadata(world, planId);
      var index = RenderInspection.inspect(metadata);
      if (!index.entries().contains(entry))
        return result(Status.REFUSED, "Render is no longer listed by this plan");
      var image = readDirectory(metadata.plan().directory(), planId, entry);
      world.checkCurrent();
      return image;
    } catch (IOException | IllegalArgumentException | SecurityException e) {
      return result(Status.UNREADABLE, "Cannot read world render: " + e.getMessage());
    }
  }

  /// Uses the same decoder and admission limit for a render from a selected plan folder.
  public static Result readDirectory(
      Path directory, String planId, RenderInspection.Rendered entry) {
    Path selected = RenderInspection.selectedPlanDirectory(directory, planId);
    if (selected == null) return result(Status.REFUSED, "Invalid plan folder");
    // A folder that has a name has a parent.
    return read(Objects.requireNonNull(selected.getParent()), List.of(), planId, entry);
  }

  private static Result read(
      Path root, List<String> prefix, String planId, RenderInspection.Rendered entry) {
    try {
      DECODER.acquire();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return result(Status.REFUSED, "Render image loading was interrupted");
    }
    try {
      return readAdmitted(root, prefix, planId, entry);
    } finally {
      DECODER.release();
    }
  }

  private static Result readAdmitted(
      Path root, List<String> prefix, String planId, RenderInspection.Rendered entry) {
    if (!validSelection(root, planId, entry))
      return result(Status.REFUSED, "Invalid render selection");
    var folders = new ArrayList<>(prefix);
    folders.add(planId);
    folders.add("renders");
    Path path = root.toAbsolutePath().normalize();
    try {
      // Parent aliases are permitted, but links from the plan folder onward are refused.
      for (String part : folders) {
        path = path.resolve(part);
        Result invalid = checkComponent(path, true);
        if (invalid != null) return invalid;
      }
      path = path.resolve(entry.filename());
      Result invalid = checkComponent(path, false);
      return invalid == null ? readPng(path, entry.provenance().imageHash()) : invalid;
    } catch (IOException | SecurityException e) {
      return result(Status.UNREADABLE, "Cannot read " + path + ": " + e);
    }
  }

  private static boolean validSelection(Path site, String planId, RenderInspection.Rendered entry) {
    return site != null
        && planId != null
        && planId.matches("p-[0-9a-f]{16}")
        && entry != null
        && entry.view().matches("[a-z][a-z0-9_]*")
        && Set.of("after", "before", "change").contains(entry.image());
  }

  private static @Nullable Result checkComponent(Path path, boolean directory) {
    if (Files.isSymbolicLink(path)) return result(Status.REFUSED, "Symbolic link in render path");
    if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS))
      return result(Status.ABSENT, "Render image is absent");
    if (directory && !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS))
      return result(Status.UNREADABLE, "Render path is not a directory");
    if (!directory && !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
      return result(Status.UNREADABLE, "Render image is not a regular file");
    return null;
  }

  private static Result readPng(Path path, String imageHash) throws IOException {
    byte[] bytes;
    try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
      bytes = input.readNBytes(MAX_BYTES + 1);
    }
    if (bytes.length > MAX_BYTES)
      return result(Status.REFUSED, "Render image exceeds Studio’s byte limit");
    try {
      var image = RenderPng.decode(bytes, imageHash);
      return new Result(
          Status.UNVERIFIED,
          "Image format and hash checked. This does not prove who created the render or what is in the world now.",
          image);
    } catch (RenderPng.Invalid e) {
      return result(
          e.unsupported ? Status.UNSUPPORTED : Status.MALFORMED,
          Objects.requireNonNull(e.getMessage()));
    }
  }

  private static Result result(Status status, String reason) {
    return new Result(status, reason, null);
  }
}
