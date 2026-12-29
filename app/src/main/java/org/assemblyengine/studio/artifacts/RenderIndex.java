package org.assemblyengine.studio.artifacts;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.assemblyengine.studio.artifacts.RenderInspection.Camera;
import org.assemblyengine.studio.artifacts.RenderInspection.Counts;
import org.assemblyengine.studio.artifacts.RenderInspection.Entry;
import org.assemblyengine.studio.artifacts.RenderInspection.Failed;
import org.assemblyengine.studio.artifacts.RenderInspection.Failure;
import org.assemblyengine.studio.artifacts.RenderInspection.Frame;
import org.assemblyengine.studio.artifacts.RenderInspection.Position;
import org.assemblyengine.studio.artifacts.RenderInspection.Provenance;
import org.assemblyengine.studio.artifacts.RenderInspection.Rendered;
import org.assemblyengine.studio.artifacts.RenderInspection.Status;
import org.assemblyengine.studio.contracts.EngineFinding;
import org.assemblyengine.studio.json.Json;
import org.jspecify.annotations.Nullable;

/// Decodes the canonical index and enforces Engine's ordering by view and image kind.
final class RenderIndex {
  private static final Set<String> ROOT = Set.of("images", "plan_id");
  private static final Set<String> RENDERED =
      Set.of(
          "assets",
          "camera",
          "dhash",
          "fallbacks",
          "frame",
          "image",
          "plan_fallbacks",
          "sha256",
          "unknown",
          "unknown_margin",
          "view");
  private static final Set<String> FAILED = Set.of("camera", "failed", "image", "view");
  private static final Set<String> CAMERA = Set.of("distance", "orbit", "shift", "tilt");
  private static final Set<String> IMAGE_KINDS = Set.of("after", "before", "change");
  // The default slot sorts before the moved-camera slot of the same view and image.
  private static final Comparator<Entry> ORDER =
      Comparator.comparing(Entry::view)
          .thenComparing(Entry::image)
          .thenComparing(entry -> entry.camera() != null);

  static List<Entry> decode(String text, String planId) throws Failure {
    try {
      List<?> images = indexImages(ArtifactJson.parse(text), planId);
      var entries = new ArrayList<Entry>();
      for (Object image : images) {
        Entry entry = decodeEntry(image);
        if (!entries.isEmpty() && ORDER.compare(entries.getLast(), entry) >= 0)
          throw malformed("Images are duplicated or out of order");
        entries.add(entry);
      }
      return entries;
    } catch (EngineFinding.Unsupported e) {
      throw new Failure(Status.UNSUPPORTED, Objects.requireNonNull(e.getMessage()));
    } catch (IllegalArgumentException e) {
      throw malformed("Invalid JSON: " + e.getMessage());
    }
  }

  private static List<?> indexImages(@Nullable Object value, String planId) throws Failure {
    if (!(value instanceof Map<?, ?> map) || ArtifactJson.hasNull(value))
      throw malformed("Invalid render index object");
    if (!ROOT.containsAll(map.keySet()))
      throw new Failure(Status.UNSUPPORTED, "Unknown render index member");
    if (!planId.equals(map.get("plan_id"))
        || !(map.get("images") instanceof List<?> images)
        || images.isEmpty()) throw malformed("Invalid plan ID or images");
    if (images.size() > RenderInspection.MAX_ENTRIES)
      throw new Failure(Status.REFUSED, "Render index exceeds entry limit");
    return images;
  }

  private static Entry decodeEntry(Object value) throws Failure {
    if (!(value instanceof Map<?, ?> image)) throw malformed("Invalid image entry");
    boolean failed = image.containsKey("failed");
    Set<String> allowed = failed ? FAILED : RENDERED;
    if (!allowed.containsAll(image.keySet()))
      throw new Failure(Status.UNSUPPORTED, "Unknown image member");
    if (!(image.get("view") instanceof String view)
        || !view.matches("[a-z][a-z0-9_]*")
        || !(image.get("image") instanceof String kind)
        || !IMAGE_KINDS.contains(kind)) throw malformed("Invalid view or image");
    Camera camera = image.containsKey("camera") ? camera(image.get("camera")) : null;
    if (failed) {
      if (!(image.get("failed") instanceof Map<?, ?>)) throw malformed("Invalid finding");
      return new Failed(view, kind, EngineFinding.parse(Json.object(image.get("failed"))), camera);
    }
    return decodeRendered(image, view, kind, camera);
  }

  /// Decodes a moved camera with the engine's ranges. The engine never writes the default camera,
  /// so an entry that spells it is malformed.
  private static Camera camera(@Nullable Object value) throws Failure {
    if (!(value instanceof Map<?, ?> map)) throw malformed("Invalid camera");
    // A future engine member is a format Studio does not know, not a corrupt list.
    if (!map.keySet().containsAll(CAMERA)) throw malformed("Invalid camera");
    if (!CAMERA.containsAll(map.keySet()))
      throw new Failure(Status.UNSUPPORTED, "Unknown camera member");
    if (!(map.get("orbit") instanceof Long orbit)
        || !(map.get("tilt") instanceof Long tilt)
        || !(map.get("distance") instanceof Long distance)
        || orbit < 0
        || orbit > 359
        || tilt < -90
        || tilt > 90
        || distance < 1
        || distance > 400) throw malformed("Invalid camera");
    Position shift = position(map.get("shift"));
    try {
      var camera = new Camera(orbit.intValue(), tilt.intValue(), distance.intValue(), shift);
      if (camera.isDefault()) throw malformed("Default camera is recorded");
      return camera;
    } catch (IllegalArgumentException e) {
      throw malformed("Invalid camera");
    }
  }

  private static Rendered decodeRendered(
      Map<?, ?> image, String view, String kind, @Nullable Camera camera) throws Failure {
    Provenance provenance = provenance(image);
    if (!(image.get("frame") instanceof Map<?, ?> frame)
        || !frame.keySet().equals(Set.of("min", "max"))) throw malformed("Invalid rendered fields");
    Counts counts = counts(image);
    return new Rendered(
        view,
        kind,
        provenance,
        new Frame(position(frame.get("min")), position(frame.get("max"))),
        counts,
        camera);
  }

  private static Provenance provenance(Map<?, ?> image) throws Failure {
    boolean sha256 = image.containsKey("sha256");
    Object hash = image.get(sha256 ? "sha256" : "dhash");
    if (!(image.get("assets") instanceof String assets)
        || !ArtifactSha256.isFingerprint(assets)
        || (sha256 && image.containsKey("dhash"))
        || !(hash instanceof String imageHash)
        || !(sha256 ? ArtifactSha256.isFingerprint(imageHash) : imageHash.matches("[0-9a-f]{16}")))
      throw malformed("Invalid rendered fields");
    return new Provenance(assets, imageHash);
  }

  private static Counts counts(Map<?, ?> image) throws Failure {
    return new Counts(
        count(image.get("fallbacks")),
        count(image.get("plan_fallbacks")),
        count(image.get("unknown")),
        count(image.get("unknown_margin")));
  }

  private static long count(@Nullable Object value) throws Failure {
    if (value instanceof Long n && n >= 0) return n;
    throw malformed("Invalid rendered fields");
  }

  private static Position position(@Nullable Object value) throws Failure {
    if (!(value instanceof List<?> p)
        || p.size() != 3
        || !(p.get(0) instanceof Long x)
        || !(p.get(1) instanceof Long y)
        || !(p.get(2) instanceof Long z)) throw malformed("Invalid frame");
    return new Position(x, y, z);
  }

  private static Failure malformed(String reason) {
    return new Failure(Status.MALFORMED, reason);
  }

  private RenderIndex() {}
}
