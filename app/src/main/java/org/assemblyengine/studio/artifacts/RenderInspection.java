package org.assemblyengine.studio.artifacts;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.assemblyengine.studio.contracts.EngineFinding;
import org.jspecify.annotations.Nullable;

/// Inspects a selected plan's render index, without verifying the plan or images.
public final class RenderInspection {
  static final int MAX_ENTRIES = 10_000;
  private static final LinkOption NOFOLLOW = LinkOption.NOFOLLOW_LINKS;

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

  /// A moved camera, relative to the view's own pose. The engine never records the default camera,
  /// so a `Camera` on an entry always names a moved one.
  public record Camera(int orbit, int tilt, int distance, Position shift) {
    public static final long SHIFT_LIMIT = 30_000_000L;
    public static final Camera DEFAULT = new Camera(0, 0, 100, new Position(0, 0, 0));

    public Camera {
      Objects.requireNonNull(shift);
      if (orbit < 0 || orbit > 359) throw new IllegalArgumentException("orbit out of range");
      if (tilt < -90 || tilt > 90) throw new IllegalArgumentException("tilt out of range");
      if (distance < 1 || distance > 400)
        throw new IllegalArgumentException("distance out of range");
      for (long axis : new long[] {shift.x(), shift.y(), shift.z()})
        if (axis < -SHIFT_LIMIT || axis > SHIFT_LIMIT)
          throw new IllegalArgumentException("shift out of range");
    }

    public boolean isDefault() {
      return equals(DEFAULT);
    }
  }

  public sealed interface Entry permits Rendered, Failed {
    String view();

    String image();

    /// The moved camera of this entry, or null for the view's default slot.
    @Nullable Camera camera();

    default String filename() {
      return view() + "." + image() + (camera() == null ? "" : ".camera") + ".png";
    }
  }

  public record Rendered(
      String view,
      String image,
      Provenance provenance,
      Frame frame,
      Counts counts,
      @Nullable Camera camera)
      implements Entry {
    public Rendered {
      Objects.requireNonNull(view);
      Objects.requireNonNull(image);
      Objects.requireNonNull(provenance);
      Objects.requireNonNull(frame);
      Objects.requireNonNull(counts);
    }

    public Rendered(String view, String image, Provenance provenance, Frame frame, Counts counts) {
      this(view, image, provenance, frame, counts, null);
    }
  }

  public record Failed(String view, String image, EngineFinding finding, @Nullable Camera camera)
      implements Entry {
    public Failed {
      Objects.requireNonNull(view);
      Objects.requireNonNull(image);
      Objects.requireNonNull(finding);
    }

    public Failed(String view, String image, EngineFinding finding) {
      this(view, image, finding, null);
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
    if (!validPlanId(planId)) return result(Status.REFUSED, "Invalid plan ID");
    return inspect(
        site.toAbsolutePath().normalize(), planId, List.of(".ae", "plans", planId, "renders"));
  }

  public static Result inspect(WorldFormat world, String planId) {
    if (!validPlanId(planId)) return result(Status.REFUSED, "Invalid plan ID");
    try {
      return inspect(WorldPlan.metadata(world, planId));
    } catch (ArtifactJson.LimitException e) {
      return result(Status.REFUSED, Objects.requireNonNull(e.getMessage()));
    } catch (IllegalArgumentException e) {
      return result(Status.MALFORMED, "Invalid plan views");
    } catch (IOException | SecurityException e) {
      return result(Status.UNREADABLE, "Cannot inspect world plan: " + e.getMessage());
    }
  }

  static Result inspect(WorldPlan.Metadata metadata) throws IOException {
    var plan = metadata.plan();
    var result =
        inspectDirectory(plan.directory(), ReceiptSchema.required(metadata.fields(), "plan_id"));
    if (result.status() == Status.UNVERIFIED) {
      var views = new HashSet<>(Set.of("iso", "top"));
      if (metadata.files().containsKey("views.json")) {
        var value = ArtifactJson.parse(metadata.companion("views.json"));
        PlanCompanionSchema.views(value);
        var named = ((Map<?, ?>) Objects.requireNonNull(value)).get("views");
        for (Object view : (List<?>) Objects.requireNonNull(named))
          views.add(ReceiptSchema.required((Map<?, ?>) Objects.requireNonNull(view), "name"));
      }
      for (var entry : result.entries()) {
        if (!views.contains(entry.view()))
          return result(Status.MALFORMED, "Render names an undeclared view");
        if (!plan.historical()
            && entry instanceof Rendered rendered
            && !ArtifactSha256.isFingerprint(rendered.provenance().imageHash()))
          return result(Status.MALFORMED, "World render requires a SHA-256 fingerprint");
      }
    }
    plan.world().checkCurrent();
    return result;
  }

  /// Looks for a render index inside an explicitly selected plan folder.
  public static Result inspectDirectory(Path directory, String planId) {
    Path selected = selectedPlanDirectory(directory, planId);
    if (selected == null) return result(Status.REFUSED, "Invalid plan folder");
    // A folder that has a name has a parent.
    return inspect(
        Objects.requireNonNull(selected.getParent()), planId, List.of(planId, "renders"));
  }

  static @Nullable Path selectedPlanDirectory(Path directory, String planId) {
    if (directory == null || !validPlanId(planId)) return null;
    Path selected = directory.toAbsolutePath().normalize();
    return selected.getFileName() != null && planId.equals(selected.getFileName().toString())
        ? selected
        : null;
  }

  private static boolean validPlanId(String planId) {
    return planId != null && planId.matches("p-[0-9a-f]{16}");
  }

  private static Result inspect(Path root, String planId, List<String> path) {
    Path current = root;
    try {
      for (String part : path) {
        current = current.resolve(part);
        checkRenderDirectory(current);
      }
      checkPendingMarker(current);
      Path index = current.resolve("renders.json");
      if (Files.isSymbolicLink(index))
        return result(Status.REFUSED, "Symbolic link in render index");
      if (Files.notExists(index, NOFOLLOW)) return inspectWithoutIndex(current);
      if (!Files.isRegularFile(index, NOFOLLOW))
        return result(Status.UNREADABLE, "Render index is not a regular file");

      List<Entry> entries = RenderIndex.decode(ArtifactJson.read(index), planId);
      checkPublishedFiles(current, entries);
      checkExpectedImages(current, entries);
      return new Result(
          Status.UNVERIFIED,
          "Render list read. Images have not been checked; the list does not prove who created them.",
          entries);
    } catch (Failure e) {
      return result(e.status, Objects.requireNonNull(e.getMessage()));
    } catch (ArtifactJson.LimitException e) {
      return result(Status.REFUSED, Objects.requireNonNull(e.getMessage()));
    } catch (CharacterCodingException e) {
      return result(Status.MALFORMED, "Render index is not UTF-8");
    } catch (IOException | SecurityException | DirectoryIteratorException e) {
      return result(Status.UNREADABLE, "Cannot inspect " + current + ": " + e);
    }
  }

  private static void checkRenderDirectory(Path path) throws Failure {
    if (Files.isSymbolicLink(path))
      throw new Failure(Status.REFUSED, "Symbolic link in renders path");
    if (Files.notExists(path, NOFOLLOW))
      throw new Failure(Status.ABSENT, "Renders directory is absent");
    if (!Files.isDirectory(path, NOFOLLOW))
      throw new Failure(Status.UNREADABLE, "Renders path is not a directory");
  }

  private static void checkPendingMarker(Path directory) throws Failure {
    Path pending = directory.resolve(".pending");
    if (Files.isSymbolicLink(pending))
      throw new Failure(Status.REFUSED, "Symbolic link in renders directory");
    if (Files.exists(pending, NOFOLLOW))
      throw new Failure(Status.PENDING, "A .pending marker is present in the renders folder");
  }

  private static Result inspectWithoutIndex(Path directory) throws IOException, Failure {
    try (var files = Files.newDirectoryStream(directory)) {
      int count = 0;
      boolean other = false;
      for (Path file : files) {
        checkListedEntry(file, ++count);
        if (!file.getFileName().toString().equals(".lock") || !Files.isRegularFile(file, NOFOLLOW))
          other = true;
      }
      // Check the whole bounded listing before reporting a partial publication.
      if (other) return result(Status.PARTIAL, "Render index is absent but other files exist");
    }
    return result(Status.ABSENT, "Render index is absent");
  }

  private static void checkPublishedFiles(Path directory, List<Entry> entries)
      throws IOException, Failure {
    Set<String> allowed = new HashSet<>(Set.of("renders.json", ".lock"));
    for (Entry entry : entries) {
      if (entry instanceof Rendered) allowed.add(entry.filename());
    }
    try (var files = Files.newDirectoryStream(directory)) {
      int count = 0;
      for (Path file : files) {
        checkListedEntry(file, ++count);
        if (!allowed.contains(file.getFileName().toString()))
          throw new Failure(
              Status.MALFORMED, "Unexpected file in renders directory: " + file.getFileName());
        if (!Files.isRegularFile(file, NOFOLLOW))
          throw new Failure(
              Status.UNREADABLE, "Renders entry is not a regular file: " + file.getFileName());
      }
    }
  }

  private static void checkListedEntry(Path file, int count) throws Failure {
    if (count > MAX_ENTRIES)
      throw new Failure(Status.REFUSED, "Renders directory exceeds entry limit");
    if (Files.isSymbolicLink(file))
      throw new Failure(Status.REFUSED, "Symbolic link in renders directory");
  }

  private static void checkExpectedImages(Path directory, List<Entry> entries) throws Failure {
    for (Entry entry : entries) {
      if (!(entry instanceof Rendered)) continue;
      Path image = directory.resolve(entry.filename());
      if (Files.isSymbolicLink(image))
        throw new Failure(Status.REFUSED, "Symbolic link in render image");
      if (Files.notExists(image, NOFOLLOW))
        throw new Failure(Status.PARTIAL, "Render image is absent: " + entry.filename());
      if (!Files.isRegularFile(image, NOFOLLOW))
        throw new Failure(
            Status.UNREADABLE, "Render image is not a regular file: " + entry.filename());
    }
  }

  private static Result result(Status status, String reason) {
    return new Result(status, reason, List.of());
  }

  static final class Failure extends Exception {
    private final Status status;

    Failure(Status status, String reason) {
      super(reason);
      this.status = status;
    }
  }
}
