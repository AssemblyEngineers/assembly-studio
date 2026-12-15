package org.assemblyengine.studio.artifacts;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.assemblyengine.studio.contracts.RollbackLeft;

/// Inspects a selected receipt and its request without verifying the receipt store.
public final class ReceiptInspection {
  private static final int MAX_ENTRIES = 10_000;

  public enum Status {
    ABSENT,
    UNREADABLE,
    MALFORMED,
    UNSUPPORTED,
    REFUSED,
    PARTIAL,
    UNVERIFIED
  }

  public enum DiscoveryStatus {
    ABSENT,
    UNREADABLE,
    REFUSED,
    TOO_LARGE,
    AVAILABLE
  }

  /// Candidate IDs are not evidence that the store is complete or valid.
  public record Discovery(DiscoveryStatus status, String reason, List<String> receiptIds) {
    public Discovery {
      Objects.requireNonNull(status);
      Objects.requireNonNull(reason);
      receiptIds = List.copyOf(receiptIds);
      if (status != DiscoveryStatus.AVAILABLE && !receiptIds.isEmpty())
        throw new IllegalArgumentException("Only available discovery carries IDs");
    }
  }

  /// Recorded values do not establish plan validity or the transaction outcome.
  public record Receipt(
      String receiptId,
      String planId,
      String kind,
      String server,
      String state,
      String requestFingerprint,
      String rollsBack,
      Long written,
      Long cells,
      Long clears,
      RollbackLeft left) {
    public Receipt {
      Objects.requireNonNull(left);
    }

    public Receipt(
        String receiptId,
        String planId,
        String kind,
        String server,
        String state,
        String requestFingerprint,
        String rollsBack,
        Long written,
        Long cells,
        Long clears) {
      this(
          receiptId,
          planId,
          kind,
          server,
          state,
          requestFingerprint,
          rollsBack,
          written,
          cells,
          clears,
          RollbackLeft.NONE);
    }

    public Receipt(
        String receiptId,
        String planId,
        String kind,
        String server,
        String state,
        String requestFingerprint) {
      this(receiptId, planId, kind, server, state, requestFingerprint, null, null, null, null);
    }

    public RecordedStatus recordedStatus() {
      return new RecordedStatus(kind, state);
    }
  }

  /// The kind and state recorded in a receipt header, independent of store relationships.
  public record RecordedStatus(String kind, String state) {}

  /// The version fingerprints receipt.json. Its request fingerprint binds the accompanying bytes.
  public record Result(Status status, String reason, Receipt receipt, String version) {
    public Result(Status status, String reason, Receipt receipt) {
      this(status, reason, receipt, null);
    }

    public Result {
      Objects.requireNonNull(status);
      Objects.requireNonNull(reason);
      if ((status == Status.UNVERIFIED) != (receipt != null))
        throw new IllegalArgumentException("Only a readable result carries a receipt");
    }
  }

  private ReceiptInspection() {}

  public static Discovery discover(Path site) {
    Path dir = site.toAbsolutePath().normalize().resolve("receipts");
    try {
      if (Files.isSymbolicLink(dir))
        return discovery(DiscoveryStatus.REFUSED, "Symbolic link in receipts path");
      if (Files.notExists(dir, LinkOption.NOFOLLOW_LINKS))
        return discovery(DiscoveryStatus.ABSENT, "Receipts directory is absent");
      if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS))
        return discovery(DiscoveryStatus.UNREADABLE, "Receipts path is not a directory");
      var ids = new ArrayList<String>();
      try (var entries = Files.newDirectoryStream(dir)) {
        for (Path entry : entries) {
          if (ids.size() >= MAX_ENTRIES)
            return discovery(DiscoveryStatus.TOO_LARGE, "Receipts directory exceeds entry limit");
          if (Files.isSymbolicLink(entry))
            return discovery(DiscoveryStatus.REFUSED, "Symbolic link in receipts directory");
          String id = entry.getFileName().toString();
          if (!id.matches("r-[0-9]{12}") || !Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS))
            return discovery(DiscoveryStatus.REFUSED, "Invalid entry in receipts directory: " + id);
          ids.add(id);
        }
      }
      ids.sort(String::compareTo);
      return new Discovery(
          DiscoveryStatus.AVAILABLE, "Saved receipts found. Select one to read its result.", ids);
    } catch (IOException | SecurityException | java.nio.file.DirectoryIteratorException e) {
      return discovery(DiscoveryStatus.UNREADABLE, "Cannot enumerate receipts: " + e.getMessage());
    }
  }

  private static Discovery discovery(DiscoveryStatus status, String reason) {
    return new Discovery(status, reason, List.of());
  }

  public static Result inspect(Path site, String receiptId) {
    return inspect(site, receiptId, true);
  }

  /// Reads the saved kind without inspecting the request.
  public static String recordedKind(Path site, String receiptId) {
    var status = recordedStatus(site, receiptId);
    return status == null ? null : status.kind();
  }

  /// Reads the validated header for a picker. A command targeting the receipt still inspects its
  /// request. The header has no dependency on the sequence or contents of other receipts.
  public static RecordedStatus recordedStatus(Path site, String receiptId) {
    var header = inspect(site, receiptId, false).receipt();
    return header == null ? null : header.recordedStatus();
  }

  private static Result inspect(Path site, String receiptId, boolean withRequest) {
    if (receiptId == null || !receiptId.matches("r-[0-9]{12}"))
      return result(Status.REFUSED, "Invalid receipt ID");
    Path current = site.toAbsolutePath().normalize();
    try {
      for (String part : List.of("receipts", receiptId, "receipt.json")) {
        current = current.resolve(part);
        if (Files.isSymbolicLink(current))
          return result(Status.REFUSED, "Symbolic link in receipt path");
        if (Files.notExists(current, LinkOption.NOFOLLOW_LINKS))
          return result(Status.ABSENT, "Receipt or receipt.json is absent");
        if (!part.equals("receipt.json") && !Files.isDirectory(current, LinkOption.NOFOLLOW_LINKS))
          return result(Status.UNREADABLE, "Receipt path is not a directory");
      }
      if (!Files.isRegularFile(current, LinkOption.NOFOLLOW_LINKS))
        return result(Status.UNREADABLE, "Receipt is not a regular file");
      String text = ArtifactJson.read(current);
      return parse(text, receiptId, current.getParent(), withRequest);
    } catch (ArtifactJson.LimitException e) {
      return result(Status.REFUSED, e.getMessage());
    } catch (CharacterCodingException e) {
      return result(Status.MALFORMED, "Receipt file is not UTF-8");
    } catch (IOException | SecurityException | java.nio.file.DirectoryIteratorException e) {
      return result(Status.UNREADABLE, "Cannot read receipt: " + e.getMessage());
    }
  }

  private static Result parse(String text, String receiptId, Path directory, boolean withRequest)
      throws IOException {
    try {
      Object value = ArtifactJson.parse(text);
      if (!(value instanceof Map<?, ?> map))
        return result(Status.MALFORMED, "Receipt must be an object");
      if (ArtifactJson.hasNull(value)) return result(Status.MALFORMED, "Null receipt value");
      RollbackLeft left = ReceiptSchema.validate(map);
      String id = (String) map.get("receipt_id");
      if (!id.equals(receiptId))
        return result(Status.MALFORMED, "Receipt ID does not match directory");
      if (!withRequest) return readable(map, null, left);
      var checked = inspectFiles(directory, map, left);
      return checked.receipt() == null
          ? checked
          : new Result(
              checked.status(), checked.reason(), checked.receipt(), "sha256:" + digest(text));
    } catch (ReceiptSchema.Unsupported | ReceiptRequestSchema.Unsupported e) {
      return result(Status.UNSUPPORTED, e.getMessage());
    } catch (IllegalArgumentException e) {
      return result(Status.MALFORMED, "Invalid receipt: " + e.getMessage());
    }
  }

  private static Result inspectFiles(Path directory, Map<?, ?> receipt, RollbackLeft left)
      throws IOException {
    Result layoutFailure = checkDirectory(directory);
    if (layoutFailure != null) return layoutFailure;
    return inspectRequest(directory.resolve("request.json"), receipt, left);
  }

  private static Result checkDirectory(Path directory) throws IOException {
    try (var files = Files.newDirectoryStream(directory)) {
      int count = 0;
      for (Path file : files) {
        if (++count > MAX_ENTRIES)
          return result(Status.REFUSED, "Receipt directory exceeds entry limit");
        if (Files.isSymbolicLink(file))
          return result(Status.REFUSED, "Symbolic link in receipt directory");
        if (!Set.of("receipt.json", "request.json", "review.json")
            .contains(file.getFileName().toString()))
          return result(
              Status.MALFORMED, "Unexpected file in receipt directory: " + file.getFileName());
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
          return result(
              Status.UNREADABLE, "Receipt entry is not a regular file: " + file.getFileName());
      }
    }
    return null;
  }

  private static Result inspectRequest(Path requestFile, Map<?, ?> receipt, RollbackLeft left)
      throws IOException {
    if (Files.isSymbolicLink(requestFile))
      return result(Status.REFUSED, "Symbolic link in receipt request");
    if (!receipt.containsKey("request")) {
      if (Files.exists(requestFile, LinkOption.NOFOLLOW_LINKS))
        return result(Status.MALFORMED, "Request file has no recorded fingerprint");
      return readable(receipt, null, left);
    }
    if (Files.notExists(requestFile, LinkOption.NOFOLLOW_LINKS))
      return result(Status.PARTIAL, "Receipt request is absent");
    if (!Files.isRegularFile(requestFile, LinkOption.NOFOLLOW_LINKS))
      return result(Status.UNREADABLE, "Receipt request is not a regular file");
    return inspectRequestBytes(ArtifactJson.read(requestFile), receipt, left);
  }

  private static Result inspectRequestBytes(String text, Map<?, ?> receipt, RollbackLeft left) {
    Object value = ArtifactJson.parse(text);
    if (!(value instanceof Map<?, ?> request))
      return result(Status.MALFORMED, "Receipt request must be an object");
    ReceiptRequestSchema.validate(request);
    if (!receipt.get("request").equals("sha256:" + digest(text)))
      return result(Status.MALFORMED, "Receipt request fingerprint does not match its bytes");
    String key = receipt.get("plan_id") + ":" + receipt.get("receipt_id");
    if (!key.equals(request.get("key")))
      return result(Status.MALFORMED, "Receipt request key does not match receipt identity");
    if (!ReceiptSchema.rollbackOrderMatchesUnits(receipt, ((List<?>) request.get("units")).size()))
      return result(Status.MALFORMED, "Invalid rollback order for receipt request units");
    if (!(receipt.get("result") instanceof Map<?, ?> answer)) return readable(receipt, null, left);
    var counts = RequestCounts.of(request);
    if (!key.equals(answer.get("key"))
        || !("tx-" + digest(key)).equals(answer.get("id"))
        || !Long.valueOf(counts.cells()).equals(answer.get("cells"))
        || (answer.containsKey("request") && !receipt.get("request").equals(answer.get("request"))))
      return result(Status.MALFORMED, "Receipt result does not match its request");
    // A partial outcome supplies a written count, but cannot establish which clears occurred.
    return readable(receipt, counts.clearsIfFullyWritten(answer.get("written")), left);
  }

  private record RequestCounts(long cells, long clears) {
    static RequestCounts of(Map<?, ?> request) {
      long cells = 0, clears = 0;
      for (Object unit : (List<?>) request.get("units")) {
        for (Object entry : (List<?>) unit) {
          cells++;
          var write = (Map<?, ?>) ((Map<?, ?>) entry).get("write");
          if ("minecraft:air".equals(write.get("block"))) clears++;
        }
      }
      return new RequestCounts(cells, clears);
    }

    Long clearsIfFullyWritten(Object written) {
      return Long.valueOf(cells).equals(written) ? clears : null;
    }
  }

  private static Result readable(Map<?, ?> map, Long clears, RollbackLeft left) {
    Map<?, ?> transaction = map.get("result") instanceof Map<?, ?> recorded ? recorded : null;
    var receipt =
        new Receipt(
            (String) map.get("receipt_id"),
            (String) map.get("plan_id"),
            (String) map.get("kind"),
            (String) map.get("server"),
            (String) map.get("state"),
            (String) map.get("request"),
            (String) map.get("rolls_back"),
            transaction == null ? null : (Long) transaction.get("written"),
            transaction == null ? null : (Long) transaction.get("cells"),
            clears,
            left);
    return new Result(
        Status.UNVERIFIED,
        "Receipt and request read. They do not prove the receipt store is complete or what changed in the world.",
        receipt);
  }

  private static String digest(String text) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is unavailable", e);
    }
  }

  private static Result result(Status status, String reason) {
    return new Result(status, reason, null);
  }
}
