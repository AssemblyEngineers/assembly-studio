package org.assemblyengine.studio.artifacts;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeMap;

/// Inspects recorded store relationships, not the index, server, or world.
public final class ReceiptStoreInspection {
  private static final int MAX_ENTRIES = 10_000;
  private static final int MAX_FILE = 1_048_576;
  private static final long MAX_TOTAL = 64L * 1024 * 1024;

  public enum Status {
    ABSENT,
    RECORDED,
    PARTIAL,
    MALFORMED,
    UNSUPPORTED,
    REFUSED,
    UNREADABLE
  }

  public record Receipt(
      String id,
      String kind,
      String state,
      String planId,
      String server,
      String dimension,
      OptionalLong stage,
      boolean liveReviewPresent,
      boolean hasRequest,
      boolean hasIndex,
      String rollsBack) {
    public boolean needsReconciliation() {
      return !hasIndex && (state.equals("prepared") || state.equals("done"));
    }
  }

  public record IndexReceipt(String id, String kind, String state, Optional<String> indexAfter) {}

  /// Evidence from a complete bounded inspection, not an assertion about the index or freshness.
  public static final class AcceptedReceipts {
    private final Path site;
    private final Map<String, IndexReceipt> receipts;

    private AcceptedReceipts(Path site, Map<String, IndexReceipt> receipts) {
      this.site = site;
      this.receipts = Map.copyOf(receipts);
    }

    public Path site() {
      return site;
    }

    public Map<String, IndexReceipt> receipts() {
      return receipts;
    }
  }

  public static final class Result {
    private final Status status;
    private final String reason;
    private final List<Receipt> receipts;
    private final boolean pendingIndex;
    private final AcceptedReceipts acceptedReceipts;

    private Result(
        Status status,
        String reason,
        List<Receipt> receipts,
        boolean pendingIndex,
        AcceptedReceipts acceptedReceipts) {
      this.status = status;
      this.reason = reason;
      this.receipts = List.copyOf(receipts);
      this.pendingIndex = pendingIndex;
      this.acceptedReceipts = acceptedReceipts;
    }

    public Status status() {
      return status;
    }

    public String reason() {
      return reason;
    }

    public List<Receipt> receipts() {
      return receipts;
    }

    public boolean pendingIndex() {
      return pendingIndex;
    }

    public Optional<AcceptedReceipts> acceptedReceipts() {
      return Optional.ofNullable(acceptedReceipts);
    }

    public List<Receipt> reconciliation() {
      return receipts.stream().filter(Receipt::needsReconciliation).toList();
    }

    /// Recorded candidates may change during Engine reconciliation and subsequent stages.
    public List<Receipt> stagedCandidates(String planId) {
      return receipts.stream()
          .filter(r ->
              r.kind().equals("apply")
                  && r.state().equals("done")
                  && r.planId().equals(planId)
                  && r.stage().isPresent())
          .sorted(Comparator.comparingLong((Receipt r) -> r.stage().orElseThrow()).reversed())
          .toList();
    }
  }

  private record Entry(Map<?, ?> receipt, Map<?, ?> request, boolean review) {}

  private ReceiptStoreInspection() {}

  /// A known result without a receipt means no active apply changed the element.
  public record AppliedLookup(Receipt receipt, boolean known) {}

  /// Background only. A plan can list an element without changing it, and a staged apply may have
  /// written only some of its cells. Join the verified request to the validated plan.
  public static AppliedLookup appliedReceipt(Path site, String element) {
    var requests = new HashMap<String, Map<?, ?>>();
    var store = inspect(site, requests);
    if (store.status() != Status.RECORDED || store.pendingIndex())
      return new AppliedLookup(null, false);
    var reversed = new HashSet<String>();
    var uncertain = new HashSet<String>();
    for (var receipt : store.receipts()) {
      if (!receipt.kind().equals("rollback")) continue;
      if (receipt.state().equals("done")) reversed.add(receipt.rollsBack());
      if (receipt.state().equals("prepared")) uncertain.add(receipt.rollsBack());
    }
    var changes = new HashMap<String, Optional<Set<List<?>>>>();
    for (var receipt : store.receipts().reversed()) {
      var request = requests.get(receipt.id());
      if (request == null
          || !receipt.kind().equals("apply")
          || reversed.contains(receipt.id())
          || (!receipt.state().equals("done") && !receipt.state().equals("prepared"))) continue;
      var positions =
          changes.computeIfAbsent(
              receipt.planId(), plan -> PlanInspection.changedPositions(site, plan, element));
      if (positions.isEmpty()) return new AppliedLookup(null, false);
      if (changesElement(request, positions.orElseThrow()))
        return receipt.state().equals("done") && !uncertain.contains(receipt.id())
            ? new AppliedLookup(receipt, true)
            : new AppliedLookup(null, false);
    }
    return new AppliedLookup(null, true);
  }

  private static boolean changesElement(Map<?, ?> request, Set<List<?>> positions) {
    if (positions.isEmpty()) return false;
    for (Object unit : (List<?>) request.get("units"))
      for (Object entry : (List<?>) unit) {
        var cell = (Map<?, ?>) entry;
        if (positions.contains(cell.get("at")) && !cell.get("expect").equals(cell.get("write")))
          return true;
      }
    return false;
  }

  public static Result inspect(Path site) {
    return inspect(site, null);
  }

  private static Result inspect(Path site, Map<String, Map<?, ?>> acceptedRequests) {
    if (site == null) return failure(Status.REFUSED, "Invalid site");
    Path root = site.toAbsolutePath().normalize();
    Path dir = root.resolve("receipts");
    try {
      for (Path part = root; part != null; part = part.getParent())
        if (Files.isSymbolicLink(part)) return failure(Status.REFUSED, "Linked site path");
      if (Files.isSymbolicLink(dir)) return failure(Status.REFUSED, "Linked receipt store");
      boolean pending = pendingIndex(root);
      if (Files.notExists(dir, LinkOption.NOFOLLOW_LINKS))
        return new Result(
            Status.ABSENT,
            "Receipt store absent",
            List.of(),
            pending,
            new AcceptedReceipts(root, Map.of()));
      if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS))
        return failure(Status.UNREADABLE, "Receipt store is not a directory");
      var dirs = new TreeMap<String, Path>();
      try (var entries = Files.newDirectoryStream(dir)) {
        for (Path entry : entries) {
          if (dirs.size() >= MAX_ENTRIES)
            return failure(Status.REFUSED, "Receipt store exceeds entry limit");
          String id = entry.getFileName().toString();
          if (Files.isSymbolicLink(entry)) return failure(Status.REFUSED, "Linked receipt entry");
          if (!id.matches("r-[0-9]{12}") || !Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS))
            return failure(Status.MALFORMED, "Invalid receipt entry");
          dirs.put(id, entry);
        }
      }
      long[] total = {0};
      var entries = new TreeMap<String, Entry>();
      int sequence = 0;
      for (var item : dirs.entrySet()) {
        if (!item.getKey().equals("r-" + String.format(java.util.Locale.ROOT, "%012d", ++sequence)))
          return failure(Status.MALFORMED, "Receipt sequence has a gap");
        Path directory = item.getValue();
        var names = new HashSet<String>();
        try (var children = Files.newDirectoryStream(directory)) {
          for (Path child : children) {
            String name = child.getFileName().toString();
            if (!Set.of("receipt.json", "request.json", "review.json").contains(name))
              return failure(Status.MALFORMED, "Unexpected receipt entry");
            if (name.equals("review.json")) {
              names.add(name);
              continue;
            }
            if (Files.isSymbolicLink(child)) return failure(Status.REFUSED, "Linked receipt file");
            if (!Files.isRegularFile(child, LinkOption.NOFOLLOW_LINKS))
              return failure(Status.UNREADABLE, "Receipt entry is not a file");
            names.add(name);
          }
        }
        if (!names.contains("receipt.json")) return failure(Status.PARTIAL, "Receipt file absent");
        Map<?, ?> receipt = object(parse(read(directory.resolve("receipt.json"), total)));
        if (ArtifactJson.hasNull(receipt)) return failure(Status.MALFORMED, "Null receipt value");
        ReceiptSchema.validate(receipt);
        if (!item.getKey().equals(receipt.get("receipt_id")))
          return failure(Status.MALFORMED, "Receipt identity mismatch");
        if (receipt.containsKey("request") && !names.contains("request.json"))
          return failure(Status.PARTIAL, "Receipt request publication incomplete");
        if (!receipt.containsKey("request") && names.contains("request.json"))
          return failure(Status.MALFORMED, "Unexpected receipt request");
        Map<?, ?> request = null;
        if (names.contains("request.json")) {
          byte[] bytes = read(directory.resolve("request.json"), total);
          if (!fingerprint(bytes).equals(receipt.get("request")))
            return failure(Status.MALFORMED, "Request fingerprint mismatch");
          request = object(parse(bytes));
          if (ArtifactJson.hasNull(request)) return failure(Status.MALFORMED, "Null request value");
          ReceiptRequestSchema.validate(request);
          String key = receipt.get("plan_id") + ":" + item.getKey();
          if (!key.equals(request.get("key")))
            return failure(Status.MALFORMED, "Request identity mismatch");
          if (receipt.get("result") instanceof Map<?, ?> answer) {
            long cells = 0;
            for (Object unit : (List<?>) request.get("units")) cells += ((List<?>) unit).size();
            if (!key.equals(answer.get("key"))
                || !("tx-" + digest(key.getBytes(StandardCharsets.UTF_8))).equals(answer.get("id"))
                || !Long.valueOf(cells).equals(answer.get("cells"))
                || (answer.containsKey("request")
                    && !receipt.get("request").equals(answer.get("request"))))
              return failure(Status.MALFORMED, "Receipt result mismatch");
          }
        }
        entries.put(item.getKey(), new Entry(receipt, request, names.contains("review.json")));
      }
      var nonfailed = new HashSet<String>();
      var done = new HashSet<String>();
      for (var item : entries.entrySet()) {
        Entry entry = item.getValue();
        Map<?, ?> receipt = entry.receipt();
        if (!receipt.get("kind").equals("rollback")) continue;
        String targetId = (String) receipt.get("rolls_back");
        Entry target = entries.get(targetId);
        if (target == null
            || targetId.compareTo(item.getKey()) >= 0
            || !target.receipt().get("kind").equals("apply")
            || !Set.of("done", "rolled_back").contains(target.receipt().get("state"))
            || !receipt.get("plan_id").equals(target.receipt().get("plan_id"))
            || (entry.request() == null) != (target.request() == null)
            || !dimension(entry).equals(dimension(target)))
          return failure(Status.MALFORMED, "Invalid rollback relationship");
        if (entry.request() != null && !reverses(entry.request(), target.request()))
          return failure(Status.MALFORMED, "Invalid rollback request");
        if (!receipt.get("state").equals("failed") && !nonfailed.add(targetId))
          return failure(Status.MALFORMED, "Multiple active rollbacks");
        if (receipt.get("state").equals("done")) done.add(targetId);
      }
      for (var item : entries.entrySet())
        if (item.getValue().receipt().get("state").equals("rolled_back")
            && !done.contains(item.getKey()))
          return failure(Status.MALFORMED, "Missing completed rollback");
      var summaries = new ArrayList<Receipt>();
      var indexReceipts = new TreeMap<String, IndexReceipt>();
      for (var item : entries.entrySet()) {
        Entry e = item.getValue();
        Map<?, ?> m = e.receipt();
        if (acceptedRequests != null && e.request() != null && m.get("kind").equals("apply"))
          acceptedRequests.put(item.getKey(), e.request());
        Optional<String> indexAfter =
            m.get("index") instanceof Map<?, ?> index
                ? Optional.of((String) index.get("after"))
                : Optional.empty();
        indexReceipts.put(
            item.getKey(),
            new IndexReceipt(
                item.getKey(), (String) m.get("kind"), (String) m.get("state"), indexAfter));
        summaries.add(
            new Receipt(
                item.getKey(),
                (String) m.get("kind"),
                (String) m.get("state"),
                (String) m.get("plan_id"),
                (String) m.get("server"),
                dimension(e),
                m.containsKey("stage")
                    ? OptionalLong.of((Long) m.get("stage"))
                    : OptionalLong.empty(),
                e.review(),
                e.request() != null,
                m.containsKey("index"),
                (String) m.get("rolls_back")));
      }
      return new Result(
          Status.RECORDED,
          "Receipt links checked. This does not confirm the ownership index or what changed in the world.",
          summaries,
          pending,
          new AcceptedReceipts(root, indexReceipts));
    } catch (ReceiptSchema.Unsupported | ReceiptRequestSchema.Unsupported e) {
      return failure(Status.UNSUPPORTED, "Unsupported receipt data");
    } catch (ArtifactJson.LimitException e) {
      return failure(Status.REFUSED, "Receipt store exceeds inspection limit");
    } catch (IllegalArgumentException e) {
      return failure(Status.MALFORMED, "Malformed receipt store");
    } catch (java.nio.charset.CharacterCodingException e) {
      return failure(Status.MALFORMED, "Malformed receipt store");
    } catch (IOException | SecurityException | DirectoryIteratorException e) {
      return failure(Status.UNREADABLE, "Cannot read receipt store");
    }
  }

  private static boolean pendingIndex(Path root) throws IOException {
    Path ae = root.resolve(".ae"),
        index = ae.resolve("index"),
        pending = index.resolve("pending.json");
    if (Files.isSymbolicLink(ae) || Files.isSymbolicLink(index) || Files.isSymbolicLink(pending))
      throw new IOException();
    return Files.exists(pending, LinkOption.NOFOLLOW_LINKS);
  }

  private static boolean reverses(Map<?, ?> rollback, Map<?, ?> original) {
    Map<?, ?> a = object(original.get("masks")), b = object(rollback.get("masks"));
    if (!a.keySet().equals(b.keySet())) return false;
    for (Object key : a.keySet()) {
      Map<?, ?> first = object(a.get(key)), second = object(b.get(key));
      if (!first.get("fields").equals(second.get("fields"))
          || !first.get("transition").equals(second.get("transition"))) return false;
      List<?> x = (List<?>) first.get("properties"), y = (List<?>) second.get("properties");
      if (!(y.equals(x) || y.size() == x.size() + 1 && y.subList(0, x.size()).equals(x)))
        return false;
    }
    List<?> aUnits = (List<?>) original.get("units"), bUnits = (List<?>) rollback.get("units");
    if (aUnits.size() != bUnits.size()) return false;
    for (int i = 0; i < aUnits.size(); i++) {
      List<?> x = (List<?>) aUnits.get(i), y = (List<?>) bUnits.get(bUnits.size() - 1 - i);
      if (x.size() != y.size()) return false;
      for (int j = 0; j < x.size(); j++) {
        Map<?, ?> c = object(x.get(j)), d = object(y.get(y.size() - 1 - j));
        if (!c.get("at").equals(d.get("at"))
            || !c.get("expect").equals(d.get("write"))
            || !c.get("write").equals(d.get("expect"))) return false;
      }
    }
    return true;
  }

  private static String dimension(Entry e) {
    return (String)
        (e.request() == null ? e.receipt().get("dimension") : e.request().get("dimension"));
  }

  private static Map<?, ?> object(Object value) {
    if (value instanceof Map<?, ?> m) return m;
    throw new IllegalArgumentException();
  }

  private static Object parse(byte[] bytes) throws IOException {
    return ArtifactJson.parse(ArtifactJson.decode(bytes));
  }

  private static byte[] read(Path file, long[] total) throws IOException {
    try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
      byte[] bytes = input.readNBytes(MAX_FILE + 1);
      total[0] += bytes.length;
      if (bytes.length > MAX_FILE || total[0] > MAX_TOTAL)
        throw new ArtifactJson.LimitException("limit");
      return bytes;
    }
  }

  private static String fingerprint(byte[] bytes) {
    return "sha256:" + digest(bytes);
  }

  private static String digest(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (NoSuchAlgorithmException e) {
      throw new AssertionError(e);
    }
  }

  private static Result failure(Status status, String reason) {
    return new Result(status, reason, List.of(), false, null);
  }
}
