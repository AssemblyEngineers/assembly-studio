package org.assemblyengine.studio.artifacts;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** Reads recorded index integrity against a receipt store already accepted by its reader. */
public final class OwnershipIndexInspection {
  private static final String ID = "r-[0-9]{12}", HASH = "sha256:[0-9a-f]{64}";
  private static final String RESOURCE = "[a-z0-9_.-]+:[a-z0-9_./-]+", ELEMENT = "[a-z][a-z0-9_]*";
  private static final Pattern CHUNK =
      Pattern.compile(
          "([a-z0-9_.-]+)/([a-z0-9_./-]+)/r\\.(0|-?[1-9][0-9]*)\\.(0|-?[1-9][0-9]*)/c\\.(0|-?[1-9][0-9]*)\\.(0|-?[1-9][0-9]*)\\.own");
  private static final Pattern WORKING_FILE = Pattern.compile("lock|staged/[0-9a-f]{64}");

  public enum Status {
    ABSENT,
    RECORDED,
    REFUSED,
    UNREADABLE
  }

  public record Result(
      Status status, String reason, @Nullable String receipt, int chunks, int acceptances) {}

  private record Role(int id, boolean scoped) {}

  private record Coordinates(long cx, long cz) {}

  private record Record(long x, long y, long z, int role, int element, long since, long until) {}

  private static final class Refusal extends Exception {
    Refusal(String reason) {
      super(reason);
    }
  }

  private OwnershipIndexInspection() {}

  public static Result inspect(
      @Nullable Path site, ReceiptStoreInspection.AcceptedReceipts accepted) {
    return inspect(site, accepted, RecordLimits.DEFAULT);
  }

  static Result inspect(
      @Nullable Path site, ReceiptStoreInspection.AcceptedReceipts accepted, RecordLimits limits) {
    if (site == null || accepted == null)
      return fail(Status.REFUSED, "Accepted receipts folder required");
    var scope = accepted.scope();
    Path root = site.toAbsolutePath().normalize();
    Path index = scope.index();
    Path pending = scope.pendingIndex();
    var world = scope.format();
    if (!root.equals(accepted.site()))
      return fail(Status.REFUSED, "Receipt results belong to another site");
    try {
      scope.checkCurrent();
      checkIndexPaths(root, pending);
      Map<String, Path> files =
          present(index) ? indexFiles(index, world != null, limits) : new TreeMap<>();
      // In a world the folder may hold the engine's lock alone, since planning takes that before
      // anything was applied.
      if (files.isEmpty() && (world != null || !present(index))) {
        checkNothingIndexed(accepted);
        scope.checkCurrent();
        return new Result(Status.ABSENT, "No index", null, 0, 0);
      }
      var result = readIndex(accepted, files, limits);
      if (present(pending)) throw bad("A pending write exists");
      scope.checkCurrent();
      return result;
    } catch (ArtifactJson.LimitException e) {
      return fail(Status.REFUSED, said(e));
    } catch (Refusal e) {
      return fail(Status.REFUSED, said(e));
    } catch (IllegalArgumentException | PlanJsonStream.Mismatch e) {
      return fail(Status.REFUSED, "Ownership index file is invalid");
    } catch (IOException | java.io.UncheckedIOException | SecurityException e) {
      return fail(Status.UNREADABLE, "Unable to read index");
    }
  }

  /// A site may be without an index only while nothing says that one was written.
  private static void checkNothingIndexed(ReceiptStoreInspection.AcceptedReceipts accepted)
      throws Refusal {
    var world = accepted.scope().format();
    var legacy = world == null ? null : world.legacy();
    if (legacy != null && (legacy.manifest() != null || legacy.acceptances() > 0)
        || accepted.receipts().values().stream().anyMatch(r -> r.indexAfter().isPresent()))
      throw bad("Missing manifest");
  }

  private static Result readIndex(
      ReceiptStoreInspection.AcceptedReceipts accepted,
      Map<String, Path> files,
      RecordLimits limits)
      throws IOException, Refusal {
    var world = accepted.scope().format();
    var legacy = world == null ? null : world.legacy();
    Path manifestPath = files.remove("manifest.json");
    if (manifestPath == null) throw bad("Missing manifest");
    ReadBudget budget = new ReadBudget(limits.indexBytes());
    String manifestText =
        ArtifactJson.decode(budget.read(manifestPath, limits.entryBytes()), limits.entryBytes());
    Map<?, ?> manifest = map(ArtifactJson.parse(manifestText));
    boolean imported = world != null && !manifest.containsKey("format");
    checkIdentity(
        manifest,
        imported ? null : world,
        "elements",
        "files",
        "next_element",
        "next_role",
        "receipt",
        "roles");
    Map<?, ?> elements = map(manifest.get("elements")),
        roles = map(manifest.get("roles")),
        listed = map(manifest.get("files"));
    long nextElement = number(manifest.get("next_element"), 1, Integer.MAX_VALUE),
        nextRole = number(manifest.get("next_role"), 1, Integer.MAX_VALUE);
    String receipt = matching(manifest.get("receipt"), ID);
    if (world != null) checkLatestReceipt(accepted.receipts(), receipt);
    String manifestHash = hash(manifestText.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    var names = ownerNames(elements, nextElement, world, imported);
    Map<Integer, Role> roleIds = roleIds(roles, nextRole);
    Path sidecar = files.remove("scope.json");
    if (imported) {
      if (world == null
          || !world.importedReceipt(receipt)
          || legacy == null
          || !manifestHash.equals(legacy.manifest())) throw bad("Unbound legacy manifest");
      checkScope(sidecar, manifestHash, names.ids(), budget, limits);
    } else if (sidecar != null) throw bad("Unexpected scope file");
    IndexFiles indexFiles = classify(files);
    Map<String, Path> chunks = indexFiles.chunks();
    Map<String, Path> acceptances = indexFiles.acceptances();
    checkListedChunks(listed, chunks);
    String latestAfter =
        checkAcceptances(
            acceptances, accepted.receipts(), receipt, budget, limits, names, imported);

    checkManifestHash(accepted.receipts().get(receipt), manifestHash, latestAfter);
    for (var e : chunks.entrySet()) {
      if (Thread.currentThread().isInterrupted())
        throw new InterruptedIOException("Reading the index was stopped");
      byte[] raw = budget.read(e.getValue(), limits.indexChunkBytes());
      if (!hash(raw).equals(listed.get(e.getKey()))) throw bad("Chunk hash does not match");
      records(raw, coordinates(e.getKey()), names.knownIds(), roleIds, accepted.receipts());
    }
    return new Result(
        Status.RECORDED,
        "Recorded index integrity checked against supplied receipts",
        receipt,
        chunks.size(),
        acceptances.size());
  }

  /// Every refusal and limit is raised with a message.
  private static String said(Exception e) {
    return Objects.requireNonNull(e.getMessage());
  }

  private static void checkIndexPaths(Path root, Path pending) throws IOException, Refusal {
    for (Path path = root; path != null; path = path.getParent())
      if (Files.isSymbolicLink(path)) throw bad("Linked site path");
    checkParents(root, pending);
    if (present(pending)) throw bad("A pending write exists");
  }

  /// The files of the index by their path in its folder. A world's folder also holds the engine's
  /// lock and the chunks it stages before it publishes them. Neither says who owns a cell, so they
  /// are held to the folder's limits and then left out.
  private static Map<String, Path> indexFiles(Path index, boolean inWorld, RecordLimits limits)
      throws IOException, Refusal {
    if (Files.isSymbolicLink(index)) throw bad("Linked index directory");
    if (!Files.isDirectory(index, LinkOption.NOFOLLOW_LINKS)) throw bad("Invalid index directory");
    Map<String, Path> files = new TreeMap<>();
    long total = 0;
    int entries = 0;
    try (var walk = Files.walk(index, 65)) {
      for (Path p : (Iterable<Path>) walk::iterator) {
        if (p.equals(index)) continue;
        if (++entries > limits.indexFiles() || index.relativize(p).getNameCount() > 64)
          throw bad("Studio directory limit");
        if (Files.isSymbolicLink(p)) throw bad("Linked index entry");
        if (Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)) continue;
        if (!Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) throw bad("Nonregular index entry");
        if (files.size() >= limits.indexFiles()) throw bad("Studio file limit");
        total += Files.size(p);
        if (total > limits.indexBytes()) throw bad("Studio aggregate byte limit");
        String name = index.relativize(p).toString().replace('\\', '/');
        if (inWorld && WORKING_FILE.matcher(name).matches()) continue;
        files.put(name, p);
      }
    }
    return files;
  }

  private static void checkIdentity(Map<?, ?> members, @Nullable WorldFormat world, String... keys)
      throws Refusal {
    var expected = new HashSet<>(Set.of(keys));
    if (world != null) {
      expected.add("world");
      expected.add("format");
      if (!Long.valueOf(2).equals(members.get("format"))
          || !world.world().equals(members.get("world"))) throw bad("Ownership identity mismatch");
    }
    if (!members.keySet().equals(expected)) throw bad("Invalid members");
  }

  private static String element(
      @Nullable Object value, @Nullable WorldFormat world, boolean imported) throws Refusal {
    String name = string(value);
    if (world == null) return matching(name, ELEMENT);
    String prefix = world.assembly() + ".";
    if (imported) return prefix + matching(name, ELEMENT);
    if (!name.startsWith(prefix) || !name.substring(prefix.length()).matches(ELEMENT))
      throw bad("Invalid element name");
    return name;
  }

  private record OwnerNames(
      @Nullable WorldFormat world, Map<String, Integer> ids, Set<Integer> knownIds) {}

  private static OwnerNames ownerNames(
      Map<?, ?> elements, long nextElement, @Nullable WorldFormat world, boolean imported)
      throws Refusal {
    var ids = new HashMap<String, Integer>();
    var knownIds = new HashSet<Integer>();
    for (var e : elements.entrySet()) {
      String name = element(e.getKey(), world, imported);
      int id = (int) number(e.getValue(), 1, Integer.MAX_VALUE - 1);
      if (id >= nextElement || !knownIds.add(id)) throw bad("Invalid or duplicate element ID");
      ids.put(name, id);
    }
    return new OwnerNames(world, ids, knownIds);
  }

  private static void checkScope(
      @Nullable Path sidecar,
      String manifest,
      Map<String, Integer> ids,
      ReadBudget budget,
      RecordLimits limits)
      throws IOException, Refusal {
    if (sidecar == null) throw bad("Missing ownership scope");
    String text =
        ArtifactJson.decode(budget.read(sidecar, limits.entryBytes()), limits.entryBytes());
    var scope = object(ArtifactJson.parse(text), "manifest", "elements");
    var expected = new HashMap<String, Long>();
    ids.forEach((name, id) -> expected.put(name, id.longValue()));
    if (!manifest.equals(scope.get("manifest")) || !expected.equals(scope.get("elements")))
      throw bad("Ownership scope does not match the imported manifest");
  }

  private static Map<Integer, Role> roleIds(Map<?, ?> roles, long nextRole) throws Refusal {
    Map<Integer, Role> roleIds = new HashMap<>();
    for (var e : roles.entrySet()) {
      resource(e.getKey());
      Map<?, ?> value = map(e.getValue());
      if (value.containsKey("running_water")) {
        object(value, "class", "id", "scoped", "running_water");
        if (!Boolean.TRUE.equals(value.get("running_water"))) throw bad("Invalid role");
      } else object(value, "class", "id", "scoped");
      if (!Set.of("earth", "envelope", "body", "surface", "overlay", "edge", "fixture")
              .contains(string(value.get("class")))
          || !(value.get("scoped") instanceof Boolean scoped)) throw bad("Invalid role");
      int id = (int) number(value.get("id"), 1, Integer.MAX_VALUE - 1);
      if (id >= nextRole || roleIds.put(id, new Role(id, scoped)) != null)
        throw bad("Invalid or duplicate role ID");
    }
    return roleIds;
  }

  private record IndexFiles(Map<String, Path> chunks, Map<String, Path> acceptances) {}

  private static IndexFiles classify(Map<String, Path> files) throws Refusal {
    Map<String, Path> chunks = new TreeMap<>(), acceptances = new TreeMap<>();
    for (var e : files.entrySet()) {
      if (e.getKey().matches("accepted/a-[0-9]{12}\\.json"))
        acceptances.put(e.getKey(), e.getValue());
      else {
        coordinates(e.getKey());
        chunks.put(e.getKey(), e.getValue());
      }
    }
    return new IndexFiles(chunks, acceptances);
  }

  private static void checkListedChunks(Map<?, ?> listed, Map<String, Path> chunks) throws Refusal {
    if (listed.size() != chunks.size()) throw bad("Chunk count differs from the manifest");
    for (var e : listed.entrySet()) {
      String name = string(e.getKey());
      coordinates(name);
      matching(e.getValue(), HASH);
      if (!chunks.containsKey(name)) throw bad("Missing chunk");
    }
  }

  /// Receipt IDs have fixed width. Their order is independent of the map's iteration order.
  private static void checkLatestReceipt(
      Map<String, ReceiptStoreInspection.IndexReceipt> receipts, String receipt) throws Refusal {
    for (var entry : receipts.values()) {
      if (entry.indexAfter().isPresent() && entry.id().compareTo(receipt) > 0)
        throw bad("Manifest predates a later indexed receipt");
    }
  }

  private static @Nullable String checkAcceptances(
      Map<String, Path> acceptances,
      Map<String, ReceiptStoreInspection.IndexReceipt> receipts,
      String receipt,
      ReadBudget budget,
      RecordLimits limits,
      OwnerNames names,
      boolean importedManifest)
      throws IOException, Refusal {
    var world = names.world();
    long importedCount = checkAcceptanceBoundary(world, acceptances.size(), importedManifest);
    boolean upgrade = world != null && !importedManifest && world.importedReceipt(receipt);
    String latestAfter = null;
    String priorReceipt = "";
    int expected = 0;
    for (var e : acceptances.entrySet()) {
      if (!e.getKey()
          .equals("accepted/a-" + String.format(Locale.ROOT, "%012d", ++expected) + ".json"))
        throw bad("Missing acceptance record");
      boolean imported = expected <= importedCount;
      var acceptance = acceptance(e.getValue(), budget, limits, names, imported, receipts);
      if (world != null && acceptance.receipt().compareTo(priorReceipt) < 0)
        throw bad("Acceptance receipts are out of order");
      priorReceipt = acceptance.receipt();
      if (receipt.equals(priorReceipt) && (!upgrade || !imported)) latestAfter = acceptance.after();
    }
    if (upgrade && latestAfter == null) throw bad("Missing record of the ownership upgrade");
    return latestAfter;
  }

  private static long checkAcceptanceBoundary(
      @Nullable WorldFormat world, int count, boolean importedManifest) throws Refusal {
    var legacy = world == null ? null : world.legacy();
    long importedCount = legacy == null ? 0 : legacy.acceptances();
    if (count < importedCount || (importedManifest && count != importedCount))
      throw bad("Acceptance sequence disagrees with legacy boundary");
    return importedCount;
  }

  private record Acceptance(String receipt, String after) {}

  /// One acceptance lists each cell it accepted, so those are checked as they are read.
  private static Acceptance acceptance(
      Path file,
      ReadBudget budget,
      RecordLimits limits,
      OwnerNames names,
      boolean imported,
      Map<String, ReceiptStoreInspection.IndexReceipt> receipts)
      throws IOException, Refusal {
    long size = budget.take(file, limits.indexBytes());
    var members = new HashMap<String, Object>();
    var refused = new Refusal[1];
    try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
      var stream =
          new PlanJsonStream(
              input,
              null,
              "An acceptance record",
              size,
              limits.entryBytes(),
              RecordLimits::tooLarge);
      stream.object(name -> {
        if (!name.equals("records")) {
          members.put(name, stream.value());
          return;
        }
        int count =
            stream.array(() -> {
              var item = stream.value();
              try {
                // Canonical member order puts receipt before the streamed records.
                acceptanceRecord(item, names, imported, receipts, string(members.get("receipt")));
              } catch (Refusal wrong) {
                if (refused[0] == null) refused[0] = wrong;
              }
            });
        members.put(name, count);
      });
      stream.end();
    }
    if (refused[0] != null) throw refused[0];
    checkIdentity(
        members,
        imported ? null : names.world(),
        "after",
        "dimension",
        "receipt",
        "records",
        "snapshot",
        "tick");
    if (Integer.valueOf(0).equals(members.get("records"))) throw bad("Empty acceptance record");
    String receipt = matching(members.get("receipt"), ID);
    if (imported && (names.world() == null || !names.world().importedReceipt(receipt)))
      throw bad("Imported acceptance names a new receipt");
    resource(members.get("dimension"));
    matching(members.get("snapshot"), HASH);
    number(members.get("tick"), Long.MIN_VALUE, Long.MAX_VALUE);
    var referenced = receipts.get(receipt);
    if (referenced == null || referenced.indexAfter().isEmpty())
      throw bad("Acceptance refers to a receipt without a recorded index");
    return new Acceptance(receipt, matching(members.get("after"), HASH));
  }

  private static void checkManifestHash(
      ReceiptStoreInspection.@Nullable IndexReceipt reference,
      String manifestHash,
      @Nullable String latestAfter)
      throws Refusal {
    if (latestAfter == null) {
      if (reference == null
          || reference.indexAfter().isEmpty()
          || !manifestHash.equals(reference.indexAfter().orElse(null)))
        throw bad("Acceptance manifest hash does not match");
    } else if (!manifestHash.equals(latestAfter))
      throw bad("Acceptance manifest hash does not match");
  }

  private static boolean present(Path path) throws IOException {
    try {
      Files.readAttributes(
          path, java.nio.file.attribute.BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
      return true;
    } catch (NoSuchFileException e) {
      return false;
    }
  }

  private static final class ReadBudget {
    private long remaining;

    ReadBudget(long total) {
      remaining = total;
    }

    byte[] read(Path path, int limit) throws IOException, Refusal {
      int allowed = (int) Math.min(remaining, limit);
      byte[] bytes;
      try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
        bytes = input.readNBytes(allowed + 1);
      }
      if (bytes.length > allowed) throw bad("Studio read byte limit");
      remaining -= bytes.length;
      return bytes;
    }

    /// Counts a file that is read an entry at a time, and returns its size.
    long take(Path path, long limit) throws IOException, Refusal {
      long size = Files.size(path);
      if (size > Math.min(remaining, limit)) throw bad("Studio read byte limit");
      remaining -= size;
      return size;
    }
  }

  private static void records(
      byte[] bytes,
      Coordinates c,
      Set<Integer> elements,
      Map<Integer, Role> roles,
      Map<String, ReceiptStoreInspection.IndexReceipt> receipts)
      throws Refusal {
    try {
      ByteBuffer b = ByteBuffer.wrap(bytes);
      if (b.getInt() != 0x41454f31) throw bad("Invalid chunk header");
      int count = b.getInt();
      if (count <= 0) throw bad("Empty chunk");
      Record prev = null;
      long cellX = 0, cellY = 0, cellZ = 0;
      boolean scoped = false;
      for (int i = 0; i < count; i++) {
        Record r = readRecord(b);
        checkChunkRecord(b, c, elements, roles, prev, r);
        checkReceiptRange(prev, r);
        if (prev == null || cellX != r.x || cellY != r.y || cellZ != r.z) {
          cellX = r.x;
          cellY = r.y;
          cellZ = r.z;
          scoped = false;
        }
        // checkChunkRecord refused a role that the manifest does not list.
        if (r.until == 0 && Objects.requireNonNull(roles.get(r.role)).scoped) {
          if (scoped) throw bad("Cell has multiple active scoped roles");
          scoped = true;
        }
        receiptRef(receipts, r.since);
        if (r.until != 0) receiptRef(receipts, r.until);
        prev = r;
      }
      if (b.hasRemaining()) throw bad("Unexpected bytes after chunk records");
    } catch (java.nio.BufferUnderflowException e) {
      throw bad("Incomplete chunk record");
    }
  }

  private static Record readRecord(ByteBuffer b) {
    return new Record(
        b.getLong(), b.getLong(), b.getLong(), b.getInt(), b.getInt(), b.getLong(), b.getLong());
  }

  private static void checkChunkRecord(
      ByteBuffer b,
      Coordinates c,
      Set<Integer> elements,
      Map<Integer, Role> roles,
      @Nullable Record prev,
      Record r)
      throws Refusal {
    int owners = b.getInt();
    if (owners < 0 || owners > b.remaining() / 4) throw bad("Invalid co-owner count");
    if (Math.floorDiv(r.x, 16) != c.cx || Math.floorDiv(r.z, 16) != c.cz)
      throw bad("Cell is outside its chunk");
    if (prev != null && compare(prev, r) >= 0) throw bad("Chunk records are out of order");
    if (!roles.containsKey(r.role)) throw bad("Unknown role");
    if (!elements.contains(r.element)) throw bad("Unknown element");
    int last = 0;
    for (int j = 0; j < owners; j++) {
      int owner = b.getInt();
      if (!elements.contains(owner)) throw bad("Unknown co-owner");
      if (owner <= last || owner == r.element) throw bad("Invalid co-owner order or ID");
      last = owner;
    }
  }

  private static void checkReceiptRange(@Nullable Record prev, Record r) throws Refusal {
    if (r.since < 1
        || r.since > 999999999999L
        || r.until < 0
        || r.until > 999999999999L
        || (r.until != 0 && r.until <= r.since)) throw bad("Invalid receipt range");
    if (prev != null
        && prev.x == r.x
        && prev.y == r.y
        && prev.z == r.z
        && prev.role == r.role
        && (prev.until == 0 || prev.until > r.since)) throw bad("Overlapping receipt ranges");
  }

  private static int compare(Record a, Record b) {
    int c = Long.compare(a.y, b.y);
    if (c == 0) c = Long.compare(a.z, b.z);
    if (c == 0) c = Long.compare(a.x, b.x);
    if (c == 0) c = Integer.compare(a.role, b.role);
    if (c == 0) c = Long.compare(a.since, b.since);
    return c;
  }

  private static void receiptRef(Map<String, ReceiptStoreInspection.IndexReceipt> receipts, long n)
      throws Refusal {
    checkIndexedApply(receipts.get(String.format(Locale.ROOT, "r-%012d", n)));
  }

  private static void checkIndexedApply(ReceiptStoreInspection.@Nullable IndexReceipt r)
      throws Refusal {
    if (r == null
        || !"apply".equals(r.kind())
        || !("done".equals(r.state()) || "rolled_back".equals(r.state()))
        || r.indexAfter().isEmpty()) throw bad("Invalid indexed Apply receipt reference");
  }

  private static void acceptanceRecord(
      @Nullable Object v,
      OwnerNames names,
      boolean imported,
      Map<String, ReceiptStoreInspection.IndexReceipt> receipts,
      String receipt)
      throws Refusal {
    Map<?, ?> r = object(v, "at", "co_owners", "element", "expected", "found", "role", "since");
    List<?> at = list(r.get("at"));
    if (at.size() != 3) throw bad("Invalid position");
    for (Object n : at) number(n, Long.MIN_VALUE, Long.MAX_VALUE);
    String owner = element(r.get("element"), names.world(), imported);
    if (names.world() != null && !names.ids().containsKey(owner))
      throw bad("Unknown acceptance owner");
    int previous = 0;
    for (Object o : list(r.get("co_owners"))) {
      String coOwner = element(o, names.world(), imported);
      if (names.world() == null) continue;
      Integer id = names.ids().get(coOwner);
      if (id == null || id <= previous || coOwner.equals(owner))
        throw bad("Invalid acceptance co-owner");
      previous = id;
    }
    resource(r.get("role"));
    String since = matching(r.get("since"), ID);
    if (names.world() != null) {
      if (since.compareTo(receipt) > 0) throw bad("Acceptance refers to a later Apply");
      checkIndexedApply(receipts.get(since));
    }
    content(r.get("expected"));
    content(r.get("found"));
  }

  private static void content(@Nullable Object v) throws Refusal {
    Map<?, ?> m = map(v);
    if (!m.keySet().equals(Set.of("block", "properties"))
        && !m.keySet().equals(Set.of("block", "properties", "payload")))
      throw bad("Invalid cell content");
    resource(m.get("block"));
    for (var e : map(m.get("properties")).entrySet()) {
      name(e.getKey());
      name(e.getValue());
    }
    if (m.containsKey("payload")) {
      String s = string(m.get("payload"));
      if (!base64Shape(s)) throw bad("Invalid encoded payload");
    }
  }

  private static boolean base64Shape(String value) {
    int size = value.length();
    if (size < 4 || size % 4 != 0) return false;
    int end = size;
    if (value.charAt(end - 1) == '=') {
      end--;
      if (value.charAt(end - 1) == '=') end--;
    }
    for (int i = 0; i < end; i++) {
      char c = value.charAt(i);
      if (!(c >= 'A' && c <= 'Z')
          && !(c >= 'a' && c <= 'z')
          && !(c >= '0' && c <= '9')
          && c != '+'
          && c != '/') return false;
    }
    return true;
  }

  private static void name(@Nullable Object v) throws Refusal {
    String s = string(v);
    if (s.length() > 64 || !s.matches("[a-z0-9_]+")) throw bad("Invalid property");
  }

  private static Coordinates coordinates(String s) throws Refusal {
    if (s.length() > 4096) throw bad("Studio path length limit");
    var m = CHUNK.matcher(s);
    if (!m.matches() || m.group(1).equals(".") || m.group(1).equals(".."))
      throw bad("Invalid chunk path");
    if (m.group(1).length() + 1L + m.group(2).length() > 256)
      throw bad("Studio dimension length limit");
    for (String segment : m.group(2).split("/", -1))
      if (segment.isEmpty() || segment.equals(".") || segment.equals(".."))
        throw bad("Invalid chunk path");
    try {
      long rx = Long.parseLong(m.group(3)),
          rz = Long.parseLong(m.group(4)),
          cx = Long.parseLong(m.group(5)),
          cz = Long.parseLong(m.group(6));
      if (Math.floorDiv(cx, 32) != rx || Math.floorDiv(cz, 32) != rz)
        throw bad("Chunk is outside its region");
      return new Coordinates(cx, cz);
    } catch (NumberFormatException e) {
      throw bad("Studio coordinate limit");
    }
  }

  private static void checkParents(Path root, Path p) throws Refusal {
    for (Path x = p; x != null && x.startsWith(root); x = x.getParent())
      if (Files.isSymbolicLink(x)) throw bad("Linked pending path");
  }

  private static Map<?, ?> object(@Nullable Object o, String... keys) throws Refusal {
    Map<?, ?> m = map(o);
    if (!m.keySet().equals(Set.of(keys))) throw bad("Invalid members");
    return m;
  }

  private static Map<?, ?> map(@Nullable Object o) throws Refusal {
    if (o instanceof Map<?, ?> m) return m;
    throw bad("Expected object");
  }

  private static List<?> list(@Nullable Object o) throws Refusal {
    if (o instanceof List<?> l) return l;
    throw bad("Expected array");
  }

  private static String string(@Nullable Object o) throws Refusal {
    if (o instanceof String s) return s;
    throw bad("Expected string");
  }

  private static String matching(@Nullable Object o, String pattern) throws Refusal {
    String s = string(o);
    if (!s.matches(pattern)) throw bad("Invalid string");
    return s;
  }

  private static void resource(@Nullable Object o) throws Refusal {
    String s = matching(o, RESOURCE);
    if (s.length() > 256) throw bad("Resource ID too long");
  }

  private static long number(@Nullable Object o, long min, long max) throws Refusal {
    if (!(o instanceof Long n) || n < min || n > max) throw bad("Invalid integer");
    return n;
  }

  private static String hash(byte[] b) {
    try {
      return "sha256:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));
    } catch (NoSuchAlgorithmException e) {
      throw new AssertionError(e);
    }
  }

  private static Refusal bad(String reason) {
    return new Refusal(reason);
  }

  private static Result fail(Status status, String reason) {
    return new Result(status, reason, null, 0, 0);
  }
}
