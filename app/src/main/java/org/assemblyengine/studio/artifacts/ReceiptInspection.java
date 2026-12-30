package org.assemblyengine.studio.artifacts;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.assemblyengine.studio.contracts.RollbackLeft;
import org.jspecify.annotations.Nullable;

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
      @Nullable String requestFingerprint,
      @Nullable String rollsBack,
      @Nullable Long written,
      @Nullable Long cells,
      @Nullable Long clears,
      RollbackLeft left,
      @Nullable String assembly,
      @Nullable String aeVersion) {
    public Receipt {
      Objects.requireNonNull(left);
    }

    public Receipt(
        String receiptId,
        String planId,
        String kind,
        String server,
        String state,
        @Nullable String requestFingerprint,
        @Nullable String rollsBack,
        @Nullable Long written,
        @Nullable Long cells,
        @Nullable Long clears,
        RollbackLeft left) {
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
          left,
          null,
          null);
    }

    public Receipt(
        String receiptId,
        String planId,
        String kind,
        String server,
        String state,
        @Nullable String requestFingerprint,
        @Nullable String rollsBack,
        @Nullable Long written,
        @Nullable Long cells,
        @Nullable Long clears) {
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
        @Nullable String requestFingerprint) {
      this(receiptId, planId, kind, server, state, requestFingerprint, null, null, null, null);
    }

    public RecordedStatus recordedStatus() {
      return new RecordedStatus(kind, state);
    }
  }

  /// The kind and state recorded in a receipt header, independent of store relationships.
  public record RecordedStatus(String kind, String state) {}

  /// The version fingerprints receipt.json. Its request fingerprint binds the accompanying bytes.
  public record Result(
      Status status, String reason, @Nullable Receipt receipt, @Nullable String version) {
    /// Whether the record was refused only for its size. The Engine reads such a record.
    public boolean tooLarge() {
      return status == Status.REFUSED && reason.startsWith(RecordLimits.TOO_LARGE);
    }

    public Result(Status status, String reason, @Nullable Receipt receipt) {
      this(status, reason, receipt, null);
    }

    public Result {
      Objects.requireNonNull(status);
      Objects.requireNonNull(reason);
      if ((status == Status.UNVERIFIED) != (receipt != null))
        throw new IllegalArgumentException("Only a readable result carries a receipt");
    }
  }

  /// The first position at which a failed change found other content than its request expected.
  ///
  /// @param expected the block state that the request expected there
  /// @param others how many more such positions the server named or counted
  public record Blocked(long x, long y, long z, String expected, long others) {}

  private ReceiptInspection() {}

  /// Where a change that failed with `expectation_failed` stopped. Empty unless the saved record
  /// and its request both say it. The server does not report what it found there.
  public static Optional<Blocked> blocked(Path site, String receiptId) {
    return blocked(ArtifactScope.site(site), receiptId);
  }

  public static Optional<Blocked> blocked(WorldFormat world, String receiptId) {
    return blocked(ArtifactScope.world(world), receiptId);
  }

  private static Optional<Blocked> blocked(ArtifactScope scope, String receiptId) {
    var read = read(scope, receiptId, true, RecordLimits.DEFAULT);
    var header = read.header();
    if (header == null
        || read.request() == null
        || !(header.members().get("result") instanceof Map<?, ?> transaction)
        || !(transaction.get("failure") instanceof Map<?, ?> failure)
        || !"expectation_failed".equals(failure.get("code"))) return Optional.empty();
    // The receipt schema requires places and unlisted of a failure.
    var places =
        ((List<?>) Objects.requireNonNull(failure.get("places")))
            .stream()
                .map(place -> ((Map<?, ?>) place).get("cell"))
                .filter(Objects::nonNull)
                .toList();
    if (places.isEmpty()) return Optional.empty();
    var first = (List<?>) places.getFirst();
    var expected = new @Nullable String[1];
    try {
      scope.checkReceiptPath();
      var request =
          RecordReader.request(
              scope.receipts().resolve(receiptId).resolve("request.json"),
              RecordLimits.DEFAULT,
              cell -> {
                if (first.equals(cell.get("at")))
                  expected[0] = state((Map<?, ?>) Objects.requireNonNull(cell.get("expect")));
              },
              header.originalTransaction(),
              header.runningWater());
      if (!request.fingerprint().equals(read.request().fingerprint())) return Optional.empty();
      scope.checkCurrent();
    } catch (IOException | IllegalArgumentException | SecurityException e) {
      return Optional.empty();
    }
    if (expected[0] == null) return Optional.empty();
    return Optional.of(
        new Blocked(
            (Long) first.get(0),
            (Long) first.get(1),
            (Long) first.get(2),
            expected[0],
            places.size() - 1 + (Long) Objects.requireNonNull(failure.get("unlisted"))));
  }

  private static String state(Map<?, ?> content) {
    // The request schema requires both of a cell's content.
    var properties = new TreeMap<String, @Nullable Object>();
    ((Map<?, ?>) Objects.requireNonNull(content.get("properties")))
        .forEach((name, value) -> properties.put((String) name, value));
    var block = ReceiptSchema.required(content, "block");
    return properties.isEmpty()
        ? block
        : properties.entrySet().stream()
            .map(entry -> entry.getKey() + "=" + entry.getValue())
            .collect(Collectors.joining(",", block + "[", "]"));
  }

  public static Discovery discover(Path site) {
    return discover(ArtifactScope.site(site));
  }

  public static Discovery discover(WorldFormat world) {
    return discover(ArtifactScope.world(world));
  }

  private static Discovery discover(ArtifactScope scope) {
    Path dir = scope.receipts();
    try {
      if (scope.format() != null) scope.checkReceiptPath();
      if (Files.isSymbolicLink(dir))
        return discovery(DiscoveryStatus.REFUSED, "Symbolic link in receipts path");
      if (Files.notExists(dir, LinkOption.NOFOLLOW_LINKS)) {
        scope.checkCurrent();
        return scope.importedReceipts() > 0
            ? discovery(DiscoveryStatus.REFUSED, "Missing imported receipts")
            : discovery(DiscoveryStatus.ABSENT, "Receipts directory is absent");
      }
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
      if (scope.importedReceipts() > ids.size())
        return discovery(DiscoveryStatus.REFUSED, "Missing imported receipts");
      for (int i = 0; i < scope.importedReceipts(); i++) {
        if (!ids.get(i).equals(ReceiptStoreFiles.sequenceId(i + 1)))
          return discovery(DiscoveryStatus.REFUSED, "Missing imported receipts");
      }
      scope.checkCurrent();
      return new Discovery(
          DiscoveryStatus.AVAILABLE, "Saved receipts found. Select one to read its result.", ids);
    } catch (IOException | SecurityException | java.nio.file.DirectoryIteratorException e) {
      return discovery(DiscoveryStatus.UNREADABLE, "Cannot enumerate receipts: " + e.getMessage());
    }
  }

  private static Discovery discovery(DiscoveryStatus status, String reason) {
    return new Discovery(status, reason, List.of());
  }

  /// A result with what the receipt and its request say that [Receipt] leaves out.
  record Read(
      Result result, RecordReader.@Nullable Header header, RecordReader.@Nullable Request request) {
    static Read refused(Result result) {
      return new Read(result, null, null);
    }
  }

  public static Result inspect(Path site, String receiptId) {
    return inspect(site, receiptId, RecordLimits.DEFAULT);
  }

  public static Result inspect(WorldFormat world, String receiptId) {
    return read(ArtifactScope.world(world), receiptId, true, RecordLimits.DEFAULT).result();
  }

  static Result inspect(Path site, String receiptId, RecordLimits limits) {
    return read(site, receiptId, true, limits).result();
  }

  /// Reads the saved kind without inspecting the request.
  public static @Nullable String recordedKind(Path site, String receiptId) {
    var status = recordedStatus(site, receiptId);
    return status == null ? null : status.kind();
  }

  /// Reads the validated header for a picker. A command targeting the receipt still inspects its
  /// request. The header has no dependency on the sequence or contents of other receipts.
  public static @Nullable RecordedStatus recordedStatus(Path site, String receiptId) {
    return recordedStatus(ArtifactScope.site(site), receiptId);
  }

  public static @Nullable RecordedStatus recordedStatus(WorldFormat world, String receiptId) {
    return recordedStatus(ArtifactScope.world(world), receiptId);
  }

  private static @Nullable RecordedStatus recordedStatus(ArtifactScope scope, String receiptId) {
    var header = read(scope, receiptId, false, RecordLimits.DEFAULT).result().receipt();
    return header == null ? null : header.recordedStatus();
  }

  static Read read(Path site, String receiptId, boolean withRequest, RecordLimits limits) {
    return read(ArtifactScope.site(site), receiptId, withRequest, limits);
  }

  static Read read(
      ArtifactScope scope, String receiptId, boolean withRequest, RecordLimits limits) {
    if (receiptId == null || !receiptId.matches("r-[0-9]{12}"))
      return Read.refused(result(Status.REFUSED, "Invalid receipt ID"));
    Path current = scope.root();
    try {
      scope.checkCurrent();
      Path file = scope.receipts().resolve(receiptId).resolve("receipt.json");
      for (Path part : scope.root().relativize(file)) {
        current = current.resolve(part);
        if (Files.isSymbolicLink(current))
          return Read.refused(result(Status.REFUSED, "Symbolic link in receipt path"));
        if (Files.notExists(current, LinkOption.NOFOLLOW_LINKS))
          return Read.refused(result(Status.ABSENT, "Receipt or receipt.json is absent"));
        if (!current.equals(file) && !Files.isDirectory(current, LinkOption.NOFOLLOW_LINKS))
          return Read.refused(result(Status.UNREADABLE, "Receipt path is not a directory"));
      }
      if (!Files.isRegularFile(current, LinkOption.NOFOLLOW_LINKS))
        return Read.refused(result(Status.UNREADABLE, "Receipt is not a regular file"));
      var result = parse(current, receiptId, withRequest, limits, scope.format());
      scope.checkCurrent();
      return result;
    } catch (IOException | IllegalArgumentException | SecurityException e) {
      return Read.refused(failure(e));
    } catch (java.nio.file.DirectoryIteratorException e) {
      return Read.refused(failure(e));
    }
  }

  /// The message of a failure that is always raised with one.
  private static String said(Exception failure) {
    return Objects.requireNonNull(failure.getMessage());
  }

  private static Result failure(Exception failure) {
    return switch (failure) {
      case ReceiptSchema.Unsupported e -> result(Status.UNSUPPORTED, said(e));
      case ReceiptRequestSchema.Unsupported e -> result(Status.UNSUPPORTED, said(e));
      case ArtifactJson.LimitException e -> result(Status.REFUSED, said(e));
      case RecordReader.Malformed e -> result(Status.MALFORMED, said(e));
      case CharacterCodingException e -> result(Status.MALFORMED, "Receipt file is not UTF-8");
      case PlanJsonStream.Mismatch e ->
          result(Status.MALFORMED, "Invalid receipt: JSON is not canonical");
      case IllegalArgumentException e ->
          result(Status.MALFORMED, "Invalid receipt: " + e.getMessage());
      default -> result(Status.UNREADABLE, "Cannot read receipt: " + failure.getMessage());
    };
  }

  private static Read parse(
      Path file,
      String receiptId,
      boolean withRequest,
      RecordLimits limits,
      @Nullable WorldFormat format)
      throws IOException {
    var header = RecordReader.header(file, limits, format);
    if (!receiptId.equals(header.members().get("receipt_id")))
      return Read.refused(result(Status.MALFORMED, "Receipt ID does not match directory"));
    if (!withRequest) return new Read(readable(header, null), header, null);
    // The file is in its record's folder.
    var checked = inspectFiles(Objects.requireNonNull(file.getParent()), header, limits);
    var result = checked.result();
    if (result.receipt() == null) return checked;
    return new Read(
        new Result(result.status(), result.reason(), result.receipt(), header.fingerprint()),
        header,
        checked.request());
  }

  private static Read inspectFiles(Path directory, RecordReader.Header header, RecordLimits limits)
      throws IOException {
    Result layoutFailure = checkDirectory(directory);
    if (layoutFailure != null) return Read.refused(layoutFailure);
    return inspectRequest(directory.resolve("request.json"), header, limits);
  }

  private static @Nullable Result checkDirectory(Path directory) throws IOException {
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

  private static Read inspectRequest(
      Path requestFile, RecordReader.Header header, RecordLimits limits) throws IOException {
    var receipt = header.members();
    if (Files.isSymbolicLink(requestFile))
      return Read.refused(result(Status.REFUSED, "Symbolic link in receipt request"));
    if (!receipt.containsKey("request")) {
      if (Files.exists(requestFile, LinkOption.NOFOLLOW_LINKS))
        return Read.refused(result(Status.MALFORMED, "Request file has no recorded fingerprint"));
      return new Read(readable(header, null), header, null);
    }
    if (Files.notExists(requestFile, LinkOption.NOFOLLOW_LINKS))
      return Read.refused(result(Status.PARTIAL, "Receipt request is absent"));
    if (!Files.isRegularFile(requestFile, LinkOption.NOFOLLOW_LINKS))
      return Read.refused(result(Status.UNREADABLE, "Receipt request is not a regular file"));
    try {
      return checkRequest(
          header,
          RecordReader.request(
              requestFile,
              limits,
              RecordReader.Cells.NONE,
              header.originalTransaction(),
              header.runningWater()));
    } catch (ArtifactJson.LimitException past) {
      if (RecordReader.changed(past, requestFile, receipt.get("request"), limits))
        return Read.refused(mismatch());
      throw past;
    }
  }

  private static Result mismatch() {
    return result(Status.MALFORMED, "Receipt request fingerprint does not match its bytes");
  }

  private static Read checkRequest(RecordReader.Header header, RecordReader.Request request) {
    var receipt = header.members();
    if (!Objects.equals(receipt.get("request"), request.fingerprint()))
      return Read.refused(mismatch());
    String key = receipt.get("plan_id") + ":" + receipt.get("receipt_id");
    if (!key.equals(request.key()))
      return Read.refused(
          result(Status.MALFORMED, "Receipt request key does not match receipt identity"));
    if (!ReceiptSchema.rollbackOrderMatchesUnits(header.rollbackOrder(), request.units()))
      return Read.refused(
          result(Status.MALFORMED, "Invalid rollback order for receipt request units"));
    if (!(receipt.get("result") instanceof Map<?, ?> answer))
      return new Read(readable(header, null), header, request);
    if (!key.equals(answer.get("key"))
        || !RecordReader.transactionId(key).equals(answer.get("id"))
        || !Long.valueOf(request.cells()).equals(answer.get("cells"))
        || (answer.containsKey("request")
            && !Objects.equals(receipt.get("request"), answer.get("request"))))
      return Read.refused(result(Status.MALFORMED, "Receipt result does not match its request"));
    // A partial outcome supplies a written count, but cannot establish which clears occurred.
    Long clears =
        Long.valueOf(request.cells()).equals(answer.get("written")) ? request.clears() : null;
    return new Read(readable(header, clears), header, request);
  }

  private static Result readable(RecordReader.Header header, @Nullable Long clears) {
    var map = header.members();
    Map<?, ?> transaction = map.get("result") instanceof Map<?, ?> recorded ? recorded : null;
    var receipt =
        new Receipt(
            ReceiptSchema.required(map, "receipt_id"),
            ReceiptSchema.required(map, "plan_id"),
            ReceiptSchema.required(map, "kind"),
            ReceiptSchema.required(map, "server"),
            ReceiptSchema.required(map, "state"),
            (String) map.get("request"),
            (String) map.get("rolls_back"),
            transaction == null ? null : (Long) transaction.get("written"),
            transaction == null ? null : (Long) transaction.get("cells"),
            clears,
            header.left(),
            header.assembly(),
            (String) map.get("ae_version"));
    return new Result(
        Status.UNVERIFIED,
        "Receipt and request read. They do not prove the receipt store is complete or what changed in the world.",
        receipt);
  }

  private static Result result(Status status, String reason) {
    return new Result(status, reason, null);
  }
}
