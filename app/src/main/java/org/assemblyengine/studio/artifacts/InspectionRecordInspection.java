package org.assemblyengine.studio.artifacts;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.CharacterCodingException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;

/// Reads a plan's inspection record without asserting who inspected it or source freshness.
public final class InspectionRecordInspection {
  private static final long MAX_IMAGE_BYTES = 64L * 1024 * 1024;
  private static final int MAX_RENDERS = 6;
  private static final String HASH = "sha256:[0-9a-f]{64}";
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

  public record Result(Status status, String reason, Record record) {}

  private InspectionRecordInspection() {}

  /// The manifest snapshot is an observed value, not proof that the plan is current.
  public static Result inspect(Path site, String planId, String manifestSnapshot) {
    if (planId == null || !planId.matches("p-[0-9a-f]{16}"))
      return result(Status.REFUSED, "Invalid plan ID");
    try {
      checkInterrupted();
      Path base = site.toAbsolutePath().normalize();
      Path directory = base;
      for (String part : List.of(".ae", "reviews")) {
        checkInterrupted();
        directory = directory.resolve(part);
        if (Files.isSymbolicLink(directory))
          return result(Status.REFUSED, "Symbolic link in record path");
        if (Files.notExists(directory, NOFOLLOW))
          return result(Status.ABSENT, "Inspection record is absent");
        if (!Files.isDirectory(directory, NOFOLLOW))
          return result(Status.UNREADABLE, "Record path is not a directory");
      }
      Path file = directory.resolve(planId + ".json");
      checkInterrupted();
      if (Files.isSymbolicLink(file)) return result(Status.REFUSED, "Symbolic link in record path");
      if (Files.notExists(file, NOFOLLOW))
        return result(Status.ABSENT, "Inspection record is absent");
      if (!Files.isRegularFile(file, NOFOLLOW))
        return result(Status.UNREADABLE, "Record is not a regular file");
      Object value = ArtifactJson.parse(ArtifactJson.read(file));
      checkInterrupted();
      if (!(value instanceof Map<?, ?> map) || ArtifactJson.hasNull(value))
        return result(Status.MALFORMED, "Invalid inspection record");
      if (!Set.of("by", "plan_id", "renders", "snapshot").containsAll(map.keySet()))
        return result(Status.UNSUPPORTED, "Unknown inspection record member");
      if (!(map.get("by") instanceof String by)
          || !by.matches("[a-z][a-z0-9_-]{0,63}")
          || !planId.equals(map.get("plan_id"))
          || !(map.get("snapshot") instanceof String snapshot)
          || !snapshot.matches(HASH)
          || !(map.get("renders") instanceof List<?> entries)
          || entries.isEmpty()) return result(Status.MALFORMED, "Invalid record fields");
      if (entries.size() > MAX_RENDERS)
        return result(Status.MALFORMED, "Too many distinct eligible renders");
      if (manifestSnapshot == null)
        return result(Status.PARTIAL, "Plan world snapshot is unavailable");
      if (!snapshot.equals(manifestSnapshot))
        return result(Status.MALFORMED, "The inspection's world snapshot differs from the plan");
      var renders = new ArrayList<Render>();
      String previous = "";
      for (Object entry : entries) {
        checkInterrupted();
        if (!(entry instanceof Map<?, ?> item)
            || !item.keySet().equals(Set.of("file", "hash"))
            || !(item.get("file") instanceof String name)
            || !(item.get("hash") instanceof String hash)
            || !hash.matches(HASH)
            || !name.matches(
                "\\.ae/plans/" + planId + "/renders/(iso|top)\\.(after|before|change)\\.png")
            || previous.compareTo(name) >= 0)
          return result(Status.MALFORMED, "Invalid or unordered render record");
        previous = name;
        Path image = base;
        for (String part : name.split("/")) {
          checkInterrupted();
          image = image.resolve(part);
          if (Files.isSymbolicLink(image))
            return result(Status.REFUSED, "Symbolic link in recorded render path");
        }
        if (Files.notExists(image, NOFOLLOW))
          return result(Status.PARTIAL, "Recorded render is absent: " + name);
        if (!Files.isRegularFile(image, NOFOLLOW))
          return result(Status.UNREADABLE, "Recorded render is not a regular file: " + name);
        var digest = MessageDigest.getInstance("SHA-256");
        long count = 0;
        try (var input = Files.newInputStream(image, NOFOLLOW)) {
          byte[] buffer = new byte[8192];
          int n;
          while (true) {
            checkInterrupted();
            n = input.read(buffer);
            if (n == -1) break;
            count += n;
            if (count > MAX_IMAGE_BYTES)
              return result(Status.REFUSED, "Recorded render exceeds byte limit: " + name);
            digest.update(buffer, 0, n);
          }
        }
        if (!("sha256:" + HexFormat.of().formatHex(digest.digest())).equals(hash))
          return result(Status.PARTIAL, "Recorded render has changed: " + name);
        renders.add(new Render(name, hash));
      }
      return new Result(
          Status.UNVERIFIED,
          "The saved render hashes match the files read. This does not prove that the plan is up to date, who created the files or who inspected them.",
          new Record(by, planId, snapshot, renders));
    } catch (InterruptedIOException e) {
      return result(Status.CANCELLED, "Inspection cancelled");
    } catch (ArtifactJson.LimitException e) {
      return result(Status.REFUSED, e.getMessage());
    } catch (CharacterCodingException | IllegalArgumentException e) {
      return result(Status.MALFORMED, "Invalid canonical inspection record");
    } catch (IOException | SecurityException e) {
      return result(Status.UNREADABLE, "Cannot inspect record: " + e.getMessage());
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private static void checkInterrupted() throws InterruptedIOException {
    if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
  }

  private static Result result(Status status, String reason) {
    return new Result(status, reason, null);
  }
}
