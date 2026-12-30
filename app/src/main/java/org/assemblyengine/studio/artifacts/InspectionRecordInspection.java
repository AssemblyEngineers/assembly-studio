package org.assemblyengine.studio.artifacts;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// Reads a plan's inspection record without asserting who inspected it or source freshness.
public final class InspectionRecordInspection {
  private static final long MAX_IMAGE_BYTES = 64L * 1024 * 1024;
  private static final int MAX_RENDERS = 6;
  private static final LinkOption NOFOLLOW = LinkOption.NOFOLLOW_LINKS;

  public enum Status {
    ABSENT,
    UNREADABLE,
    MALFORMED,
    UNSUPPORTED,
    REFUSED,
    PARTIAL,
    CANCELLED,
    UNVERIFIED
  }

  public record Render(String file, String hash) {}

  public record Record(String by, String planId, String snapshot, List<Render> renders) {
    public Record {
      renders = List.copyOf(renders);
    }
  }

  public record Result(Status status, String reason, @Nullable Record record) {}

  private InspectionRecordInspection() {}

  /// The manifest snapshot is an observed value, not proof that the plan is current.
  public static Result inspect(Path site, String planId, @Nullable String manifestSnapshot) {
    return inspect(ArtifactScope.site(site), planId, manifestSnapshot, false);
  }

  public static Result inspect(WorldFormat world, String planId) {
    return inspect(ArtifactScope.world(world), planId, null, false);
  }

  public static Result inspectRollback(WorldFormat world, String planId) {
    return inspect(ArtifactScope.world(world), planId, null, true);
  }

  private static Result inspect(
      ArtifactScope scope, String planId, @Nullable String manifestSnapshot, boolean rollback) {
    if (planId == null || !planId.matches("p-[0-9a-f]{16}"))
      return result(Status.REFUSED, "Invalid plan ID");
    try {
      checkInterrupted();
      scope.checkCurrent();
      Path file = findRecord(scope, planId, rollback);
      var fields = decodeRecord(file, planId);
      var paths = renderPaths(scope, planId, file, fields, manifestSnapshot, rollback);
      List<Render> renders = verifyRenders(scope.root(), paths, fields.entries());
      scope.checkCurrent();
      return new Result(
          Status.UNVERIFIED,
          "The saved render hashes match the files read. This does not prove that the plan is up to"
              + " date, who created the files or who inspected them.",
          new Record(fields.by(), planId, fields.snapshot(), renders));
    } catch (Failure e) {
      return result(e.status, Objects.requireNonNull(e.getMessage()));
    } catch (InterruptedIOException e) {
      return result(Status.CANCELLED, "Inspection cancelled");
    } catch (ArtifactJson.LimitException e) {
      return result(Status.REFUSED, Objects.requireNonNull(e.getMessage()));
    } catch (CharacterCodingException | IllegalArgumentException e) {
      return result(Status.MALFORMED, "Invalid canonical inspection record");
    } catch (IOException | SecurityException e) {
      return result(Status.UNREADABLE, "Cannot inspect record: " + e.getMessage());
    }
  }

  private static Path findRecord(ArtifactScope scope, String planId, boolean rollback)
      throws Failure, InterruptedIOException {
    Path directory = scope.root();
    for (Path part : scope.root().relativize(scope.reviews())) {
      checkInterrupted();
      directory = directory.resolve(part);
      checkRecordPath(directory);
      if (!Files.isDirectory(directory, NOFOLLOW))
        throw new Failure(Status.UNREADABLE, "Record path is not a directory");
    }
    Path file = directory.resolve(planId + (rollback ? ".rollback.json" : ".json"));
    checkInterrupted();
    checkRecordPath(file);
    if (!Files.isRegularFile(file, NOFOLLOW))
      throw new Failure(Status.UNREADABLE, "Record is not a regular file");
    return file;
  }

  private static void checkRecordPath(Path path) throws Failure {
    if (Files.isSymbolicLink(path))
      throw new Failure(Status.REFUSED, "Symbolic link in record path");
    if (Files.notExists(path, NOFOLLOW))
      throw new Failure(Status.ABSENT, "Inspection record is absent");
  }

  private static RecordFields decodeRecord(Path file, String planId) throws IOException, Failure {
    String text = ArtifactJson.read(file);
    Object value = ArtifactJson.parse(text);
    checkInterrupted();
    if (!(value instanceof Map<?, ?> map) || ArtifactJson.hasNull(value))
      throw new Failure(Status.MALFORMED, "Invalid inspection record");
    if (!Set.of("by", "plan_id", "renders", "snapshot").containsAll(map.keySet()))
      throw new Failure(Status.UNSUPPORTED, "Unknown inspection record member");
    if (!(map.get("by") instanceof String by)
        || !by.matches("[a-z][a-z0-9_-]{0,63}")
        || !planId.equals(map.get("plan_id"))
        || !(map.get("snapshot") instanceof String snapshot)
        || !ArtifactSha256.isFingerprint(snapshot)
        || !(map.get("renders") instanceof List<?> entries)
        || entries.isEmpty()) throw new Failure(Status.MALFORMED, "Invalid record fields");
    if (entries.size() > MAX_RENDERS)
      throw new Failure(Status.MALFORMED, "Too many distinct eligible renders");
    return new RecordFields(
        by, snapshot, entries, ArtifactSha256.fingerprint(text.getBytes(StandardCharsets.UTF_8)));
  }

  private static void checkSnapshot(String saved, @Nullable String manifest) throws Failure {
    if (manifest == null) throw new Failure(Status.PARTIAL, "Plan world snapshot is unavailable");
    if (!saved.equals(manifest))
      throw new Failure(Status.MALFORMED, "The inspection’s world snapshot differs from the plan");
  }

  private record RenderPaths(String recorded, String actual, boolean rollback) {}

  private static RenderPaths renderPaths(
      ArtifactScope scope,
      String planId,
      Path file,
      RecordFields fields,
      @Nullable String manifestSnapshot,
      boolean rollback)
      throws IOException, Failure {
    String original = ".ae/plans/" + planId + "/renders/";
    var world = scope.format();
    if (world == null) {
      checkSnapshot(fields.snapshot(), manifestSnapshot);
      return new RenderPaths(original, original, false);
    }
    Path directory;
    if (rollback) {
      directory = WorldPlan.selectedDirectory(world, planId);
      if (directory == null)
        throw new Failure(Status.PARTIAL, "Recorded render directory is absent");
    } else {
      var metadata = WorldPlan.metadata(world, planId);
      var info = (Map<?, ?>) Objects.requireNonNull(metadata.fields().get("info"));
      checkSnapshot(fields.snapshot(), ReceiptSchema.required(info, "snapshot"));
      directory = metadata.plan().directory();
    }
    String actual = relative(scope, directory) + "/renders/";
    if (directory.startsWith(scope.historicalPlans()) && usesOriginalPath(fields, original)) {
      checkImportedRecord(world, relative(scope, file), fields.fingerprint());
      return new RenderPaths(original, actual, rollback);
    }
    return new RenderPaths(actual, actual, rollback);
  }

  private static String relative(ArtifactScope scope, Path file) {
    return scope.root().relativize(file).toString().replace('\\', '/');
  }

  private static boolean usesOriginalPath(RecordFields fields, String original) {
    return fields.entries().getFirst() instanceof Map<?, ?> item
        && item.get("file") instanceof String path
        && path.startsWith(original);
  }

  /// The conversion inventory binds the original record bytes to this exact published path.
  private static void checkImportedRecord(WorldFormat world, String path, String fingerprint)
      throws IOException, Failure {
    Path inventory = world.root().resolve(".ae-world/conversion.json");
    if (!Files.isRegularFile(inventory, NOFOLLOW))
      throw new Failure(Status.REFUSED, "Missing conversion inventory");
    var value =
        ArtifactJson.parse(ArtifactJson.read(inventory, PlanLimits.DEFAULT.documentBytes()));
    if (!(value instanceof Map<?, ?> map)
        || !map.keySet().equals(Set.of("format", "world", "files", "directories"))
        || !Long.valueOf(2).equals(map.get("format"))
        || !world.world().equals(map.get("world"))
        || !(map.get("directories") instanceof List<?>)
        || !(map.get("files") instanceof Map<?, ?> files)
        || !fingerprint.equals(files.get(path)))
      throw new Failure(
          Status.REFUSED, "Inspection record does not match the conversion inventory");
  }

  private static List<Render> verifyRenders(Path site, RenderPaths paths, List<?> entries)
      throws IOException, Failure {
    var renders = new ArrayList<Render>();
    String previous = "";
    // A problem with an earlier render takes precedence over a later record entry.
    for (Object entry : entries) {
      checkInterrupted();
      Render render = decodeRender(entry, paths, previous);
      String actual = paths.actual() + render.file().substring(paths.recorded().length());
      Path image = findRender(site, actual);
      if (!render.hash().equals(readRenderHash(image, render.file())))
        throw new Failure(Status.PARTIAL, "Recorded render has changed: " + render.file());
      renders.add(render);
      previous = render.file();
    }
    return renders;
  }

  private static Render decodeRender(Object entry, RenderPaths paths, String previous)
      throws Failure {
    if (!(entry instanceof Map<?, ?> item)
        || !item.keySet().equals(Set.of("file", "hash"))
        || !(item.get("file") instanceof String name)
        || !(item.get("hash") instanceof String hash)
        || !ArtifactSha256.isFingerprint(hash)
        || !name.startsWith(paths.recorded())
        || !name.substring(paths.recorded().length())
            .matches(
                paths.rollback()
                    ? "(iso|top)\\.before\\.png"
                    : "(iso|top)\\.(after|before|change)\\.png")
        || previous.compareTo(name) >= 0)
      throw new Failure(Status.MALFORMED, "Invalid or unordered render record");
    return new Render(name, hash);
  }

  /// A historical render can have a difference hash. Notes always bind the original PNG bytes.
  public static Optional<String> worldImageFingerprint(WorldFormat world, String path) {
    if (!path.matches(
        "\\.ae-world/(history/legacy/)?plans/p-[0-9a-f]{16}/renders/(iso|top)\\.(before|after|change)\\.png"))
      return Optional.empty();
    try {
      world.checkCurrent();
      var hash = readRenderHash(findRender(world.root(), path), path);
      world.checkCurrent();
      return Optional.of(hash);
    } catch (IOException | Failure | SecurityException unavailable) {
      return Optional.empty();
    }
  }

  private static Path findRender(Path site, String name) throws Failure, InterruptedIOException {
    Path image = site;
    for (String part : name.split("/")) {
      checkInterrupted();
      image = image.resolve(part);
      if (Files.isSymbolicLink(image))
        throw new Failure(Status.REFUSED, "Symbolic link in recorded render path");
    }
    if (Files.notExists(image, NOFOLLOW))
      throw new Failure(Status.PARTIAL, "Recorded render is absent: " + name);
    if (!Files.isRegularFile(image, NOFOLLOW))
      throw new Failure(Status.UNREADABLE, "Recorded render is not a regular file: " + name);
    return image;
  }

  private static String readRenderHash(Path image, String name) throws IOException, Failure {
    var digest = ArtifactSha256.newDigest();
    long count = 0;
    try (var input = Files.newInputStream(image, NOFOLLOW)) {
      byte[] buffer = new byte[8192];
      while (true) {
        checkInterrupted();
        int n = input.read(buffer);
        if (n == -1) break;
        count += n;
        if (count > MAX_IMAGE_BYTES)
          throw new Failure(Status.REFUSED, "Recorded render exceeds byte limit: " + name);
        digest.update(buffer, 0, n);
      }
    }
    return ArtifactSha256.finishFingerprint(digest);
  }

  private static void checkInterrupted() throws InterruptedIOException {
    if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
  }

  private static Result result(Status status, String reason) {
    return new Result(status, reason, null);
  }

  private record RecordFields(String by, String snapshot, List<?> entries, String fingerprint) {}

  private static final class Failure extends Exception {
    private final Status status;

    Failure(Status status, String reason) {
      super(reason);
      this.status = status;
    }
  }
}
