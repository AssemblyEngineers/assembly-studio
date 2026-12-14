package org.assemblyengine.studio.artifacts;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.assemblyengine.studio.contracts.EngineFinding;
import org.assemblyengine.studio.json.Json;

/// Inspects a selected plan's render index, without verifying the plan or images.
public final class RenderInspection {
  private static final int MAX_ENTRIES = 10_000;
  private static final Set<String> ROOT = Set.of("images", "plan_id");
  private static final Set<String> RENDERED =
      Set.of(
          "assets",
          "dhash",
          "fallbacks",
          "frame",
          "image",
          "plan_fallbacks",
          "sha256",
          "unknown",
          "unknown_margin",
          "view");
  private static final Set<String> FAILED = Set.of("failed", "image", "view");

  public enum Status {
    ABSENT,
    PENDING,
    UNREADABLE,
    MALFORMED,
    UNSUPPORTED,
    REFUSED,
    PARTIAL,
    UNVERIFIED
  }

  public record Position(long x, long y, long z) {}

  public record Frame(Position min, Position max) {
    public Frame {
      Objects.requireNonNull(min);
      Objects.requireNonNull(max);
    }
  }

  /// The image hash is either the current PNG SHA-256 or a recorded legacy difference hash.
  public record Provenance(String assets, String imageHash) {
    public Provenance {
      Objects.requireNonNull(assets);
      Objects.requireNonNull(imageHash);
    }
  }

  public record Counts(long fallbacks, long planFallbacks, long unknown, long unknownMargin) {}

  public sealed interface Entry permits Rendered, Failed {
    String view();

    String image();

    default String filename() {
      return view() + "." + image() + ".png";
    }
  }

  public record Rendered(
      String view, String image, Provenance provenance, Frame frame, Counts counts)
      implements Entry {
    public Rendered {
      Objects.requireNonNull(view);
      Objects.requireNonNull(image);
      Objects.requireNonNull(provenance);
      Objects.requireNonNull(frame);
      Objects.requireNonNull(counts);
    }
  }

  public record Failed(String view, String image, EngineFinding finding) implements Entry {
    public Failed {
      Objects.requireNonNull(view);
      Objects.requireNonNull(image);
      Objects.requireNonNull(finding);
    }
  }

  public record Result(Status status, String reason, List<Entry> entries) {
    public Result {
      Objects.requireNonNull(status);
      Objects.requireNonNull(reason);
      entries = List.copyOf(entries);
      if (status != Status.UNVERIFIED && !entries.isEmpty())
        throw new IllegalArgumentException("Only readable results carry entries");
    }
  }

  private RenderInspection() {}

  public static Result inspect(Path site, String planId) {
    if (planId == null || !planId.matches("p-[0-9a-f]{16}"))
      return result(Status.REFUSED, "Invalid plan ID");
    Path current = site.toAbsolutePath().normalize();
    try {
      for (String part : List.of(".ae", "plans", planId, "renders")) {
        current = current.resolve(part);
        if (Files.isSymbolicLink(current))
          return result(Status.REFUSED, "Symbolic link in renders path");
        if (Files.notExists(current, LinkOption.NOFOLLOW_LINKS))
          return result(Status.ABSENT, "Renders directory is absent");
        if (!Files.isDirectory(current, LinkOption.NOFOLLOW_LINKS))
          return result(Status.UNREADABLE, "Renders path is not a directory");
      }
      Path pending = current.resolve(".pending");
      if (Files.isSymbolicLink(pending))
        return result(Status.REFUSED, "Symbolic link in renders directory");
      if (Files.exists(pending, LinkOption.NOFOLLOW_LINKS))
        return result(Status.PENDING, "A .pending marker is present in the renders folder");
      Path index = current.resolve("renders.json");
      if (Files.isSymbolicLink(index))
        return result(Status.REFUSED, "Symbolic link in render index");
      if (Files.notExists(index, LinkOption.NOFOLLOW_LINKS)) {
        try (var entries = Files.newDirectoryStream(current)) {
          int count = 0;
          boolean other = false;
          for (Path entry : entries) {
            if (++count > MAX_ENTRIES)
              return result(Status.REFUSED, "Renders directory exceeds entry limit");
            if (Files.isSymbolicLink(entry))
              return result(Status.REFUSED, "Symbolic link in renders directory");
            if (!entry.getFileName().toString().equals(".lock")
                || !Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)) other = true;
          }
          if (other) return result(Status.PARTIAL, "Render index is absent but other files exist");
        }
        return result(Status.ABSENT, "Render index is absent");
      }
      if (!Files.isRegularFile(index, LinkOption.NOFOLLOW_LINKS))
        return result(Status.UNREADABLE, "Render index is not a regular file");
      Result parsed = parse(ArtifactJson.read(index), planId);
      if (parsed.status() != Status.UNVERIFIED) return parsed;
      Set<String> allowed = new HashSet<>(Set.of("renders.json", ".lock"));
      for (Entry entry : parsed.entries()) {
        if (entry instanceof Rendered) allowed.add(entry.filename());
      }
      try (var files = Files.newDirectoryStream(current)) {
        int count = 0;
        for (Path file : files) {
          if (++count > MAX_ENTRIES)
            return result(Status.REFUSED, "Renders directory exceeds entry limit");
          if (Files.isSymbolicLink(file))
            return result(Status.REFUSED, "Symbolic link in renders directory");
          if (!allowed.contains(file.getFileName().toString()))
            return result(
                Status.MALFORMED, "Unexpected file in renders directory: " + file.getFileName());
          if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
            return result(
                Status.UNREADABLE, "Renders entry is not a regular file: " + file.getFileName());
        }
      }
      for (Entry entry : parsed.entries()) {
        if (!(entry instanceof Rendered)) continue;
        Path image = current.resolve(entry.filename());
        if (Files.isSymbolicLink(image))
          return result(Status.REFUSED, "Symbolic link in render image");
        if (Files.notExists(image, LinkOption.NOFOLLOW_LINKS))
          return result(Status.PARTIAL, "Render image is absent: " + entry.filename());
        if (!Files.isRegularFile(image, LinkOption.NOFOLLOW_LINKS))
          return result(
              Status.UNREADABLE, "Render image is not a regular file: " + entry.filename());
      }
      return parsed;
    } catch (ArtifactJson.LimitException e) {
      return result(Status.REFUSED, e.getMessage());
    } catch (CharacterCodingException e) {
      return result(Status.MALFORMED, "Render index is not UTF-8");
    } catch (IOException | SecurityException | java.nio.file.DirectoryIteratorException e) {
      return result(Status.UNREADABLE, "Cannot inspect " + current + ": " + e);
    }
  }

  private static Result parse(String text, String planId) {
    try {
      Object value = ArtifactJson.parse(text);
      if (!(value instanceof Map<?, ?> map) || ArtifactJson.hasNull(value))
        return result(Status.MALFORMED, "Invalid render index object");
      if (!ROOT.containsAll(map.keySet()))
        return result(Status.UNSUPPORTED, "Unknown render index member");
      if (!planId.equals(map.get("plan_id"))
          || !(map.get("images") instanceof List<?> images)
          || images.isEmpty()) return result(Status.MALFORMED, "Invalid plan ID or images");
      if (images.size() > MAX_ENTRIES)
        return result(Status.REFUSED, "Render index exceeds entry limit");
      var entries = new ArrayList<Entry>();
      Entry previous = null;
      var order = java.util.Comparator.comparing(Entry::view).thenComparing(Entry::image);
      for (Object item : images) {
        if (!(item instanceof Map<?, ?> image))
          return result(Status.MALFORMED, "Invalid image entry");
        boolean failed = image.containsKey("failed");
        Set<String> allowed = failed ? FAILED : RENDERED;
        if (!allowed.containsAll(image.keySet()))
          return result(Status.UNSUPPORTED, "Unknown image member");
        if (!(image.get("view") instanceof String view)
            || !view.matches("[a-z][a-z0-9_]*")
            || !(image.get("image") instanceof String kind)
            || !Set.of("after", "before", "change").contains(kind))
          return result(Status.MALFORMED, "Invalid view or image");
        if (failed) {
          if (!(image.get("failed") instanceof Map<?, ?>))
            return result(Status.MALFORMED, "Invalid finding");
          entries.add(
              new Failed(view, kind, EngineFinding.parse(Json.object(image.get("failed")))));
        } else {
          boolean sha256 = image.containsKey("sha256");
          Object hash = image.get(sha256 ? "sha256" : "dhash");
          if (!(image.get("assets") instanceof String assets)
              || !assets.matches("sha256:[0-9a-f]{64}")
              || (sha256 && image.containsKey("dhash"))
              || !(hash instanceof String imageHash)
              || !imageHash.matches(sha256 ? "sha256:[0-9a-f]{64}" : "[0-9a-f]{16}")
              || !(image.get("frame") instanceof Map<?, ?> frame)
              || !frame.keySet().equals(Set.of("min", "max"))
              || !nonnegative(image.get("fallbacks"))
              || !nonnegative(image.get("plan_fallbacks"))
              || !nonnegative(image.get("unknown"))
              || !nonnegative(image.get("unknown_margin")))
            return result(Status.MALFORMED, "Invalid rendered fields");
          Position min = position(frame.get("min"));
          Position max = position(frame.get("max"));
          if (min == null || max == null) return result(Status.MALFORMED, "Invalid frame");
          entries.add(
              new Rendered(
                  view,
                  kind,
                  new Provenance(assets, imageHash),
                  new Frame(min, max),
                  new Counts(
                      (Long) image.get("fallbacks"),
                      (Long) image.get("plan_fallbacks"),
                      (Long) image.get("unknown"),
                      (Long) image.get("unknown_margin"))));
        }
        Entry current = entries.getLast();
        if (previous != null && order.compare(previous, current) >= 0)
          return result(Status.MALFORMED, "Images are duplicated or out of order");
        previous = current;
      }
      return new Result(
          Status.UNVERIFIED,
          "Render list read. Images have not been checked; the list does not prove who created them.",
          entries);
    } catch (EngineFinding.Unsupported e) {
      return result(Status.UNSUPPORTED, e.getMessage());
    } catch (IllegalArgumentException e) {
      return result(Status.MALFORMED, "Invalid JSON: " + e.getMessage());
    }
  }

  private static boolean nonnegative(Object value) {
    return value instanceof Long n && n >= 0;
  }

  private static Position position(Object value) {
    if (!(value instanceof List<?> p)
        || p.size() != 3
        || !(p.get(0) instanceof Long x)
        || !(p.get(1) instanceof Long y)
        || !(p.get(2) instanceof Long z)) return null;
    return new Position(x, y, z);
  }

  private static Result result(Status status, String reason) {
    return new Result(status, reason, List.of());
  }
}
