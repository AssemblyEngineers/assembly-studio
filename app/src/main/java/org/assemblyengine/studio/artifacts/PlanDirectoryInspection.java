package org.assemblyengine.studio.artifacts;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;

/// Checks selected directory bytes and static relationships without establishing freshness.
final class PlanDirectoryInspection {
  sealed interface Result permits Accepted, Failure {}

  record Accepted(
      List<String> views, PlanCells.Result cells, Optional<PlanInspection.Staging> staging)
      implements Result {
    Accepted {
      views = List.copyOf(views);
    }
  }

  record Failure(PlanInspection.Status status, String reason) implements Result {}

  private PlanDirectoryInspection() {}

  /// An unlisted folder leaves the plan intact only when all its descendants are folders.
  static boolean holdsNoFile(Path folder) throws IOException {
    try {
      return unlistedFile(folder, "", new EntryBudget(PlanLimits.DEFAULT.files())) == null;
    } catch (ArtifactJson.LimitException tooMany) {
      return false;
    }
  }

  private static @Nullable Failure unlistedFile(Path folder, String relative, EntryBudget entries)
      throws IOException {
    try (var children = Files.newDirectoryStream(folder)) {
      for (Path child : children) {
        entries.visit();
        String path = relative + "/" + child.getFileName();
        if (Files.isSymbolicLink(child))
          return failure(PlanInspection.Status.REFUSED, "Symbolic link in plan directory");
        if (!Files.isDirectory(child, LinkOption.NOFOLLOW_LINKS))
          return failure(PlanInspection.Status.MALFORMED, "Unlisted plan file: " + path);
        var inner = unlistedFile(child, path, entries);
        if (inner != null) return inner;
      }
    }
    return null;
  }

  static @Nullable Failure inspect(Path directory, Map<?, ?> manifest) throws IOException {
    return inspectContents(directory, manifest) instanceof Failure failure ? failure : null;
  }

  static Result inspectContents(Path directory, Map<?, ?> manifest) throws IOException {
    return inspectContents(directory, manifest, null);
  }

  /// Callers validate the manifest schema first, which restricts every companion path.
  static Result inspectContents(
      Path directory, Map<?, ?> manifest, PlanInspection.@Nullable Changes changes)
      throws IOException {
    return inspectContents(directory, manifest, changes, PlanLimits.DEFAULT);
  }

  static Result inspectContents(
      Path directory,
      Map<?, ?> manifest,
      PlanInspection.@Nullable Changes changes,
      PlanLimits limits)
      throws IOException {
    return inspectContents(directory, manifest, changes, limits, null);
  }

  static Result inspectContents(
      Path directory,
      Map<?, ?> manifest,
      PlanInspection.@Nullable Changes changes,
      PlanLimits limits,
      @Nullable WorldPlan plan)
      throws IOException {
    if (!matchesIdentity(manifest))
      return failure(PlanInspection.Status.MALFORMED, "Plan ID does not match manifest identity");

    // The caller has validated the schema, which requires a list of files.
    var declared = Objects.requireNonNull((Map<?, ?>) manifest.get("files"));
    var files = new PlanFiles(declared, limits.files());
    Failure layoutFailure = files.checkLayout(directory);
    if (layoutFailure != null) return layoutFailure;

    var companions = new Companions(manifest, changes, limits, plan);
    // Check in lexical order so the first diagnostic and the order of projected cells stay stable.
    for (String relative : files.actual) {
      Failure invalid =
          companions.inspect(directory.resolve(relative), relative, files.fingerprint(relative));
      if (invalid != null) return invalid;
    }
    return companions.finish();
  }

  private static boolean matchesIdentity(Map<?, ?> manifest) {
    // A later compile can return the same plan for a different snapshot or engine build.
    var identity = new LinkedHashMap<Object, Object>(manifest);
    identity.remove("plan_id");
    identity.remove("info");
    var bytes = CanonicalJson.encode(identity).getBytes(StandardCharsets.UTF_8);
    return ("p-" + digest(bytes).substring(0, 16)).equals(manifest.get("plan_id"));
  }

  /// Counts every enumerated entry, including folders inspected only to prove they are empty.
  private static final class EntryBudget {
    private final int maximum;
    private int count;

    EntryBudget(int maximum) {
      this.maximum = maximum;
    }

    void visit() throws ArtifactJson.LimitException {
      if (++count > maximum)
        throw PlanLimits.tooLarge(
            "Its folder holds more than %,d files and folders, the most Studio reads.", maximum);
    }
  }

  private static final class PlanFiles {
    private final Map<?, ?> declared;
    private final TreeSet<String> actual = new TreeSet<>();
    private final EntryBudget entries;

    PlanFiles(Map<?, ?> declared, int maximum) {
      this.declared = declared;
      entries = new EntryBudget(maximum);
    }

    String fingerprint(String relative) {
      return ReceiptSchema.required(declared, relative);
    }

    @Nullable Failure checkLayout(Path directory) throws IOException {
      try (var roots = Files.newDirectoryStream(directory)) {
        for (Path entry : roots) {
          entries.visit();
          Failure invalid = checkRoot(entry);
          if (invalid != null) return invalid;
        }
      }
      if (!actual.equals(declared.keySet()))
        return failure(PlanInspection.Status.PARTIAL, "Declared plan file is absent");
      return null;
    }

    private @Nullable Failure checkRoot(Path entry) throws IOException {
      if (Files.isSymbolicLink(entry))
        return failure(PlanInspection.Status.REFUSED, "Symbolic link in plan directory");
      String name = entry.getFileName().toString();
      if (Set.of("renders", "ir").contains(name)) {
        // Their contents belong to independent readers.
        return Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)
            ? null
            : failure(PlanInspection.Status.UNREADABLE, "Plan auxiliary path is not a directory");
      }
      if (Set.of("cells", "reports").contains(name)) return checkGroup(entry, name);
      if (!declared.containsKey(name) && Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS))
        return unlistedFile(entry, name, entries);
      return checkFile(entry, name);
    }

    private @Nullable Failure checkGroup(Path group, String name) throws IOException {
      if (!Files.isDirectory(group, LinkOption.NOFOLLOW_LINKS))
        return failure(PlanInspection.Status.UNREADABLE, "Plan file group is not a directory");
      try (var children = Files.newDirectoryStream(group)) {
        for (Path child : children) {
          entries.visit();
          if (Files.isSymbolicLink(child))
            return failure(PlanInspection.Status.REFUSED, "Symbolic link in plan file group");
          String relative = name + "/" + child.getFileName();
          Failure invalid =
              Files.isDirectory(child, LinkOption.NOFOLLOW_LINKS)
                  ? unlistedFile(child, relative, entries)
                  : checkFile(child, relative);
          if (invalid != null) return invalid;
        }
      }
      return null;
    }

    private @Nullable Failure checkFile(Path file, String relative) {
      if (relative.endsWith(".gz"))
        return failure(PlanInspection.Status.MALFORMED, PlanManifestSchema.retiredLayout(relative));
      boolean isManifest = relative.equals("manifest.json");
      if (!isManifest && !declared.containsKey(relative))
        return failure(PlanInspection.Status.MALFORMED, "Unlisted plan file: " + relative);
      if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
        return failure(
            PlanInspection.Status.UNREADABLE, "Plan entry is not a regular file: " + relative);
      if (!isManifest) actual.add(relative);
      return null;
    }
  }

  private static final class Companions {
    private final PlanRelationships relationships;
    private final @Nullable String assembly;
    private final boolean world;
    private final boolean blocking;
    private final PlanInspection.@Nullable Changes changes;
    private final @Nullable PlanStage stage;
    private final PlanLimits limits;
    private final @Nullable SchematicCells schematic;
    // RenderInputs.views at the pinned contract adds these even without views.json.
    private final TreeSet<String> views = new TreeSet<>(List.of("iso", "top"));
    private long total;
    private int cells;
    private int floatingCells;

    Companions(
        Map<?, ?> manifest,
        PlanInspection.@Nullable Changes changes,
        PlanLimits limits,
        @Nullable WorldPlan plan) {
      relationships = new PlanRelationships(manifest);
      world = plan != null;
      blocking = Boolean.TRUE.equals(manifest.get("blocking"));
      assembly = plan == null || plan.historical() ? null : plan.world().assembly();
      this.changes = changes;
      var files = (Map<?, ?>) Objects.requireNonNull(manifest.get("files"));
      stage = world && changes != null && files.containsKey("stages.json") ? new PlanStage() : null;
      this.limits = limits;
      String prefix = plan != null && plan.historical() ? plan.world().assembly() + "." : "";
      schematic = changes == null ? new SchematicCells(limits, prefix) : null;
    }

    @Nullable Failure inspect(Path file, String relative, String fingerprint) throws IOException {
      long size = Files.size(file);
      if (size > limits.planBytes() - total)
        throw PlanLimits.tooLarge(
            "%s (%,d bytes) takes it past %,d bytes, the most Studio reads of one plan.",
            relative, size, limits.planBytes());
      // The files that grow with the cells are read an entry at a time, and the others whole.
      try {
        if (relative.startsWith("cells/")) return cells(file, relative, fingerprint, size);
        if (relative.equals("order.json")) return order(file, relative, fingerprint);
        if (relative.equals("floating.json")) return floating(file, relative, fingerprint, size);
      } catch (PlanJsonStream.Mismatch unexpected) {
        // Reading it whole says what is wrong with it.
      }
      return document(file, relative, fingerprint, size);
    }

    private @Nullable Failure cells(Path file, String relative, String fingerprint, long size)
        throws IOException {
      var related = relationships.cells(relative);
      return stream(
          file,
          relative,
          fingerprint,
          (stream, problem) -> {
            int count =
                stream.array(() -> {
                  if (++cells > limits.cells())
                    throw PlanLimits.tooLarge(
                        "%s (%,d bytes) takes it past %,d cells, the most Studio reads.",
                        relative, size, limits.cells());
                  Object value = stream.value();
                  problem.check(() -> {
                    var cell = PlanCellsSchema.validateCell(value, assembly, world);
                    if (world && !blocking && "conflict".equals(cell.get("kind")))
                      throw new IllegalArgumentException("A plan with conflicts must block");
                    related.accept(cell);
                    project(cell);
                  });
                });
            problem.check(() -> PlanCellsSchema.require(count > 0));
          });
    }

    private @Nullable Failure order(Path file, String relative, String fingerprint)
        throws IOException {
      relationships.order();
      return stream(
          file,
          relative,
          fingerprint,
          (stream, problem) -> {
            stream.expect("{\"units\":");
            stream.array(() -> {
              Object unit = stream.value();
              problem.check(() -> {
                var positions = PlanCompanionSchema.unit(unit);
                relationships.unit(positions);
                if (stage != null) stage.unit(positions);
              });
            });
            stream.expect("}");
          });
    }

    // `floating.json` is not split by chunk as the cell files are, and it lists every cell of each
    // thing the plan leaves in the air, written by the plan or not. A small change under a large
    // overhang can therefore make it far larger than any other plan file, so it is read by cell.
    private @Nullable Failure floating(Path file, String relative, String fingerprint, long size)
        throws IOException {
      var floating = new PlanRelationships.Floating();
      return stream(
          file,
          relative,
          fingerprint,
          (stream, problem) -> {
            stream.expect("{\"components\":");
            int components =
                stream.array(() -> {
                  floating.component();
                  int held =
                      stream.array(() -> {
                        if (++floatingCells > limits.cells())
                          throw PlanLimits.tooLarge(
                              "%s (%,d bytes) lists more than %,d floating cells, the most Studio reads.",
                              relative, size, limits.cells());
                        Object at = stream.value();
                        problem.check(() -> {
                          floating.cell(PlanCompanionSchema.position(at));
                        });
                      });
                  problem.check(() -> {
                    PlanCompanionSchema.require(held > 0);
                    floating.endComponent();
                  });
                });
            stream.expect("}");
            problem.check(() -> {
              PlanCompanionSchema.require(components > 0);
              floating.finish();
            });
          });
    }

    private interface Entries {
      void read(PlanJsonStream stream, Problem problem) throws IOException;
    }

    private @Nullable Failure stream(
        Path file, String relative, String fingerprint, Entries entries) throws IOException {
      var digest = sha256();
      var problem = new Problem();
      try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
        var stream =
            new PlanJsonStream(
                input, digest, relative, limits.planBytes() - total, limits.documentBytes());
        try {
          entries.read(stream, problem);
          stream.end();
        } catch (ArtifactJson.LimitException past) {
          // Damage, such as a lost quote, can run one entry to the end of a file. A file is only
          // too large when its bytes are the ones the plan records.
          stream.drain();
          if (!matches(fingerprint, digest)) return mismatch(relative);
          throw past;
        }
        total += stream.length();
      }
      if (!matches(fingerprint, digest)) return mismatch(relative);
      problem.rethrow();
      return null;
    }

    private static boolean matches(String fingerprint, MessageDigest digest) {
      return fingerprint.equals("sha256:" + HexFormat.of().formatHex(digest.digest()));
    }

    private @Nullable Failure document(Path file, String relative, String fingerprint, long size)
        throws IOException {
      boolean streamed =
          relative.startsWith("cells/") || Set.of("order.json", "floating.json").contains(relative);
      // A file read by entry gets here only when it is broken, so one too large to say why is
      // simply not valid.
      if (streamed && size > limits.documentBytes()) throw invalid(relative);
      byte[] bytes = limits.document(file, relative);
      total += bytes.length;
      Object value = ArtifactJson.parse(ArtifactJson.decode(bytes, limits.documentBytes()));
      if (relative.startsWith("reports/") && !(value instanceof Map<?, ?>))
        return failure(PlanInspection.Status.MALFORMED, "Plan report must be an object");
      if (!fingerprint.equals("sha256:" + digest(bytes))) return mismatch(relative);
      validate(relative, value);
      if (streamed) throw invalid(relative);
      return null;
    }

    private static Failure mismatch(String relative) {
      return failure(
          PlanInspection.Status.MALFORMED, "Plan file fingerprint mismatch: " + relative);
    }

    private static IllegalArgumentException invalid(String relative) {
      return new IllegalArgumentException(
          relative.startsWith("cells/") ? "Invalid plan cells" : "Invalid plan companion metadata");
    }

    private void validate(String relative, @Nullable Object value) {
      switch (relative) {
        case "registry.json" -> RegistrySchema.validate(value);
        case "order.json" -> PlanCompanionSchema.order(value);
        case "stages.json" -> {
          PlanCompanionSchema.stages(value);
          relationships.stages(value);
          if (stage != null) {
            var counts =
                (List<?>)
                    Objects.requireNonNull(
                        ((Map<?, ?>) Objects.requireNonNull(value)).get("stages"));
            Objects.requireNonNull(changes).order(stage.finish(counts));
          }
        }
        case "floating.json" -> PlanCompanionSchema.floating(value);
        case "views.json" -> {
          PlanCompanionSchema.views(value);
          // The check above requires the list, and a name in each view.
          var named = Objects.requireNonNull((Map<?, ?>) value).get("views");
          for (Object view : Objects.requireNonNull((List<?>) named))
            views.add(ReceiptSchema.required((Map<?, ?>) Objects.requireNonNull(view), "name"));
        }
        case "downgrades.json" -> PlanCompanionSchema.downgrades(value, assembly);
        default -> {
          if (relative.startsWith("cells/")) PlanCellsSchema.validate(value, assembly);
        }
      }
    }

    private void project(Map<?, ?> cell) {
      if (schematic != null) schematic.add(cell);
      // There is no list of cells only when the caller takes the changes.
      else if ("write".equals(cell.get("kind")) || "clear".equals(cell.get("kind")))
        Objects.requireNonNull(changes).cell(cell);
    }

    Accepted finish() {
      var staging = relationships.finish();
      return new Accepted(
          List.copyOf(views),
          schematic == null ? PlanCells.unavailable() : schematic.result(),
          staging);
    }
  }

  /// The first thing wrong with what a file read by entry holds. It waits for the fingerprint,
  /// since bytes that have changed are the better account of both.
  private static final class Problem {
    private @Nullable IllegalArgumentException first;

    void check(Runnable check) {
      if (first != null) return;
      try {
        check.run();
      } catch (IllegalArgumentException invalid) {
        first = invalid;
      }
    }

    void rethrow() {
      if (first != null) throw first;
    }
  }

  /// Lists the cells of a plan while there are few enough, and counts all of them.
  private static final class SchematicCells {
    private final int listed;
    private final long listedBytes;
    private long held;
    // Whether the list was given up for the memory it would take and not for its length.
    private boolean heavy;
    private final PlanTally tally = new PlanTally();
    private final List<PlanCells.Cell> cells = new ArrayList<>();
    // A plan sets a few kinds of block in very many cells.
    private final Map<Object, Object> shared = new HashMap<>();
    private PlanCells.Status status = PlanCells.Status.AVAILABLE;

    private final String prefix;

    SchematicCells(PlanLimits limits, String prefix) {
      this.prefix = prefix;
      listed = limits.listedCells();
      listedBytes = limits.listedBytes();
    }

    void add(Map<?, ?> cell) {
      var named = ReceiptSchema.required(cell, "kind");
      var kind = PlanCells.Kind.valueOf(named.toUpperCase(Locale.ROOT));
      var owner = keep(owner(cell.get("owner"), prefix));
      var from = keep(content(cell.get("from")));
      var to = keep(content(cell.get("to")));
      tally.add(kind, owner == null ? null : owner.element(), from, to);
      if (status != PlanCells.Status.AVAILABLE) return;
      var at = PlanCellPosition.fromValidatedCell(cell);
      if (cells.size() == listed) discard(PlanCells.Status.LIMIT_EXCEEDED);
      else if (!at.fitsPreview()) discard(PlanCells.Status.UNSUPPORTED_COORDINATE);
      else {
        var coOwners = names(cell.get("co_owners"), prefix);
        var elements = names(cell.get("elements"), prefix);
        held += ListedSize.cell(coOwners, elements);
        if (held > listedBytes) {
          heavy = true;
          discard(PlanCells.Status.LIMIT_EXCEEDED);
        } else
          cells.add(
              new PlanCells.Cell(
                  (int) at.x(),
                  (int) at.y(),
                  (int) at.z(),
                  kind,
                  owner,
                  coOwners,
                  elements,
                  from,
                  to));
      }
    }

    /// The instance a listed cell keeps, counting what it adds to the memory the list takes.
    @SuppressWarnings("unchecked")
    private <T extends @Nullable Object> T keep(T value) {
      if (value == null || status != PlanCells.Status.AVAILABLE) return value;
      // A payload is mostly its cell's own, so there is nothing to share and much to hold.
      if (!(value instanceof PlanCells.Content content && content.payload() != null)) {
        var known = (T) shared.putIfAbsent(value, value);
        if (known != null) return known;
      }
      held += ListedSize.of(value);
      return value;
    }

    private void discard(PlanCells.Status failure) {
      status = failure;
      cells.clear();
      shared.clear();
    }

    PlanCells.Result result() {
      var counted = tally.result();
      String reason =
          switch (status) {
            case AVAILABLE ->
                "Plan cells read. They may no longer match your design or the world. Create a new plan to review current saved files.";
            case LIMIT_EXCEEDED ->
                heavy
                    ? String.format(
                        Locale.ROOT,
                        "This plan’s %,d cells hold too much block data for Studio to list them one by one.",
                        counted.cells())
                    : String.format(
                        Locale.ROOT,
                        "This plan has %,d cells. Studio lists them one by one only for plans of up to %,d.",
                        counted.cells(),
                        listed);
            case UNSUPPORTED_COORDINATE ->
                "Some cells in this plan are outside the range Studio can show.";
            case UNAVAILABLE -> throw new IllegalStateException();
          };
      return new PlanCells.Result(status, reason, cells, counted);
    }
  }

  private static PlanCells.@Nullable Owner owner(@Nullable Object value, String prefix) {
    return value instanceof Map<?, ?> map
        ? new PlanCells.Owner(
            prefix + ReceiptSchema.required(map, "element"), ReceiptSchema.required(map, "role"))
        : null;
  }

  private static List<String> names(@Nullable Object value, String prefix) {
    if (value == null) return List.of();
    return ((List<?>) value).stream().map(String.class::cast).map(prefix::concat).toList();
  }

  private static PlanCells.@Nullable Content content(@Nullable Object value) {
    if (value == null) return null;
    var map = (Map<?, ?>) value;
    var properties = new LinkedHashMap<String, String>();
    Objects.requireNonNull((Map<?, ?>) map.get("properties"))
        .forEach((k, v) -> properties.put((String) k, (String) v));
    return new PlanCells.Content(
        ReceiptSchema.required(map, "block"), properties, (String) map.get("payload"));
  }

  private static String digest(byte[] bytes) {
    return HexFormat.of().formatHex(sha256().digest(bytes));
  }

  private static MessageDigest sha256() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is unavailable", e);
    }
  }

  private static Failure failure(PlanInspection.Status status, String reason) {
    return new Failure(status, reason);
  }
}
