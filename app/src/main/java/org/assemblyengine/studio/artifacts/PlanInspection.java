package org.assemblyengine.studio.artifacts;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.studio.artifacts.ReceiptStoreInspection.Failure;
import org.jspecify.annotations.Nullable;

/// Inspects selected plan bytes without verifying cell semantics or freshness.
public final class PlanInspection {
  /// The most bytes of a plan manifest Studio reads.
  public static final int MAX_MANIFEST_BYTES = PlanLimits.DEFAULT.documentBytes();

  private static final int MAX_PLAN_ENTRIES = 10_000;
  private static final String READ_FAILURE = "Cannot read plan: ";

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

  /// Candidate IDs are sorted lexically, which does not establish chronology.
  public record Discovery(DiscoveryStatus status, String reason, List<String> planIds) {
    public Discovery {
      Objects.requireNonNull(status);
      Objects.requireNonNull(reason);
      planIds = List.copyOf(planIds);
      if (status != DiscoveryStatus.AVAILABLE && !planIds.isEmpty()) {
        throw new IllegalArgumentException("Only available discovery carries IDs");
      }
    }
  }

  /// These fingerprints are recorded values, not verified evidence.
  ///
  /// @param registry the fingerprint of the plan's `registry.json`, which holds the bytes of the
  ///   stored block list the compile read, or null when the manifest lists none
  public record Provenance(
      String model, String snapshot, String engineBuild, @Nullable String registry) {
    public Provenance(String model, String snapshot, String engineBuild) {
      this(model, snapshot, engineBuild, null);
    }
  }

  /// The plan's recorded division of its ordered changes into stages.
  ///
  /// @param stageCount number of stages, which can be zero when there are no ordered changes
  /// @param maxCells recorded cell limit per stage, independent of how many cells each stage uses
  public record Staging(int stageCount, int maxCells) {}

  /// View names come from the inspected bytes plus Engine built-ins; they do not prove freshness.
  ///
  /// @param releases whether the plan releases elements the site no longer has, which its Apply
  ///   records even when it writes no cell
  /// @param staging validated stage metadata, empty when the plan has no `stages.json`
  public record Manifest(
      String planId,
      boolean blocking,
      int elementCount,
      Provenance provenance,
      List<String> views,
      boolean releases,
      Optional<Staging> staging,
      boolean historical) {
    /// The world-relative destination for a render of this inspected plan.
    public String worldRenderDirectory() {
      return (historical ? ".ae-world/history/legacy/plans/" : ".ae-world/plans/")
          + planId
          + "/renders/";
    }

    public Manifest {
      views = List.copyOf(views);
      Objects.requireNonNull(staging);
    }

    public Manifest(
        String planId,
        boolean blocking,
        int elementCount,
        Provenance provenance,
        List<String> views,
        boolean releases,
        Optional<Staging> staging) {
      this(planId, blocking, elementCount, provenance, views, releases, staging, false);
    }

    public Manifest(
        String planId,
        boolean blocking,
        int elementCount,
        Provenance provenance,
        List<String> views,
        boolean releases) {
      this(planId, blocking, elementCount, provenance, views, releases, Optional.empty());
    }

    public Manifest(
        String planId,
        boolean blocking,
        int elementCount,
        Provenance provenance,
        List<String> views) {
      this(planId, blocking, elementCount, provenance, views, false);
    }
  }

  /// The version fingerprints the inspected manifest, which in turn fingerprints the plan files. A
  /// new compile can reuse a plan ID while changing its recorded inputs.
  public record Result(
      Status status,
      String reason,
      @Nullable Manifest manifest,
      PlanCells.Result cells,
      @Nullable String version,
      CommandLine commandLine) {
    public Result(
        Status status,
        String reason,
        @Nullable Manifest manifest,
        PlanCells.Result cells,
        @Nullable String version) {
      this(status, reason, manifest, cells, version, CommandLine.NOTHING);
    }

    public Result(Status status, String reason, @Nullable Manifest manifest) {
      this(
          status,
          reason,
          manifest,
          status == Status.UNVERIFIED
              ? PlanCells.unavailable()
              : new PlanCells.Result(PlanCells.Status.UNAVAILABLE, reason, List.of()),
          null);
    }

    public Result(
        Status status, String reason, @Nullable Manifest manifest, PlanCells.Result cells) {
      this(status, reason, manifest, cells, null);
    }

    public Result {
      Objects.requireNonNull(status);
      Objects.requireNonNull(reason);
      Objects.requireNonNull(cells);
      Objects.requireNonNull(commandLine);
      if (status != Status.UNVERIFIED && cells.status() != PlanCells.Status.UNAVAILABLE)
        throw new IllegalArgumentException("Only an inspected plan can expose cells");
      if ((status == Status.UNVERIFIED) != (manifest != null)) {
        throw new IllegalArgumentException("Only a readable result carries a manifest");
      }
    }

    /// A filesystem read failed, rather than a file having a known invalid type or layout.
    public boolean readFailed() {
      return status == Status.UNREADABLE && reason.startsWith(READ_FAILURE);
    }

    /// The plan was refused only for its size. [#commandLine] says what there is to do with it.
    public boolean tooLarge() {
      return status == Status.REFUSED && reason.startsWith(PlanLimits.TOO_LARGE);
    }

    public boolean usesOlderFormat() {
      return status == Status.MALFORMED && PlanManifestSchema.isRetiredLayout(reason);
    }
  }

  /// What the command line can do with a plan that Studio refused for its size.
  public enum CommandLine {
    /// The engine takes the plan as it is.
    APPLIES,
    /// The plan has no stages and writes or clears more than one apply takes.
    NEEDS_STAGES,
    /// Findings block the plan.
    BLOCKED,
    /// The plan isn't known well enough to say.
    NOTHING
  }

  private PlanInspection() {}

  /// Reads the game version from the block list the inspected plan names, even when a different
  /// block list is active in the site. A replacement file cannot supply the version.
  public static Optional<String> registryGame(Path site, Manifest manifest) {
    var provenance = manifest.provenance();
    if (provenance == null
        || provenance.registry() == null
        || !manifest.planId().matches("p-[0-9a-f]{16}")) return Optional.empty();
    var file = site.resolve(".ae/plans").resolve(manifest.planId()).resolve("registry.json");
    try {
      if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return Optional.empty();
      var text = ArtifactJson.read(file, PlanLimits.DEFAULT.documentBytes());
      if (!provenance
          .registry()
          .equals(ArtifactSha256.fingerprint(text.getBytes(StandardCharsets.UTF_8))))
        return Optional.empty();
      return game(text);
    } catch (IOException | IllegalArgumentException | SecurityException unreadable) {
      return Optional.empty();
    }
  }

  public static Optional<String> registryGame(WorldFormat world, Manifest manifest) {
    var provenance = manifest.provenance();
    if (provenance == null || provenance.registry() == null) return Optional.empty();
    try {
      var data = WorldPlan.metadata(world, manifest.planId());
      if (data.plan().historical() != manifest.historical()
          || !provenance.registry().equals(data.files().get("registry.json")))
        return Optional.empty();
      String text = data.companion("registry.json");
      RegistrySchema.validate(ArtifactJson.parse(text));
      world.checkCurrent();
      return game(text);
    } catch (IOException | IllegalArgumentException | SecurityException unreadable) {
      return Optional.empty();
    }
  }

  private static Optional<String> game(String text) {
    if (ArtifactJson.parse(text) instanceof Map<?, ?> registry
        && registry.get("game") instanceof String game
        && !game.isBlank()) return Optional.of(game);
    return Optional.empty();
  }

  public static Discovery discover(Path site) {
    var scope = ArtifactScope.site(site);
    return discover(scope.root(), scope.plans());
  }

  public static Discovery discover(WorldFormat world) {
    var scope = ArtifactScope.world(world);
    try {
      scope.checkCurrent();
      var current = discover(scope.root(), scope.plans());
      if (current.status() != DiscoveryStatus.AVAILABLE
          && current.status() != DiscoveryStatus.ABSENT) return current;
      var history = discover(scope.root(), scope.historicalPlans());
      if (history.status() != DiscoveryStatus.AVAILABLE
          && history.status() != DiscoveryStatus.ABSENT) return history;
      var legacy = world.legacy();
      var declared = legacy == null ? Set.<String>of() : legacy.plans().keySet();
      if (!declared.equals(new HashSet<>(history.planIds())))
        return discovery(
            DiscoveryStatus.REFUSED, "Historical plan directories disagree with the declaration");
      if (current.planIds().size() + history.planIds().size() > MAX_PLAN_ENTRIES)
        return discovery(DiscoveryStatus.TOO_LARGE, "Plans directory exceeds entry limit");
      var ids = new java.util.TreeSet<>(current.planIds());
      for (String id : history.planIds()) {
        if (!ids.add(id))
          return discovery(DiscoveryStatus.REFUSED, "Plan ID occurs in both stores: " + id);
      }
      scope.checkCurrent();
      if (history.status() == DiscoveryStatus.ABSENT) return current;
      return new Discovery(
          DiscoveryStatus.AVAILABLE,
          "Candidate plan IDs; order does not imply recency",
          List.copyOf(ids));
    } catch (IOException | SecurityException e) {
      return discovery(DiscoveryStatus.UNREADABLE, "Cannot enumerate plans: " + e);
    }
  }

  private static Discovery discover(Path root, Path plans) {
    Path current = root;
    try {
      for (Path part : root.relativize(plans)) {
        current = current.resolve(part);
        if (Files.isSymbolicLink(current))
          return discovery(DiscoveryStatus.REFUSED, "Symbolic link in plans path");
        if (Files.notExists(current, LinkOption.NOFOLLOW_LINKS))
          return discovery(DiscoveryStatus.ABSENT, "Plans directory is absent");
        if (!Files.isDirectory(current, LinkOption.NOFOLLOW_LINKS))
          return discovery(DiscoveryStatus.UNREADABLE, "Plans path is not a directory");
      }
      var ids = new ArrayList<String>();
      try (var entries = Files.newDirectoryStream(current)) {
        for (Path entry : entries) {
          if (ids.size() >= MAX_PLAN_ENTRIES)
            return discovery(DiscoveryStatus.TOO_LARGE, "Plans directory exceeds entry limit");
          if (Files.isSymbolicLink(entry))
            return discovery(DiscoveryStatus.REFUSED, "Symbolic link in plans directory");
          String id = entry.getFileName().toString();
          if (!id.matches("p-[0-9a-f]{16}") || !Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS))
            return discovery(DiscoveryStatus.REFUSED, "Invalid entry in plans directory: " + id);
          ids.add(id);
        }
      }
      ids.sort(String::compareTo);
      return new Discovery(
          DiscoveryStatus.AVAILABLE, "Candidate plan IDs; order does not imply recency", ids);
    } catch (IOException | SecurityException | DirectoryIteratorException e) {
      return discovery(DiscoveryStatus.UNREADABLE, "Cannot enumerate plans: " + e);
    }
  }

  private static Discovery discovery(DiscoveryStatus status, String reason) {
    return new Discovery(status, reason, List.of());
  }

  /// Uses validated plan cells, not the size-limited preview representation.
  static Optional<Set<List<?>>> changedPositions(Path site, String planId, String element) {
    return changes(site, planId, element).map(Changes::positions);
  }

  static Optional<Changes> changes(Path site, String planId, String element) {
    var changes = new Changes(element);
    var result = inspect(site, planId, changes, PlanLimits.DEFAULT);
    return result.manifest() == null ? Optional.empty() : Optional.of(changes);
  }

  static Optional<Changes> changes(
      WorldFormat world, String element, ReceiptStoreInspection.Receipt receipt) {
    String storedName =
        world.importedReceipt(receipt.id())
            ? element.substring(world.assembly().length() + 1)
            : element;
    var changes = new Changes(storedName);
    var result = inspect(world, receipt.planId(), changes, receipt);
    return result.manifest() == null ? Optional.empty() : Optional.of(changes);
  }

  /// A single lookup's checked plan evidence. Each receipt still has to prove its own stage.
  static final class Changes {
    private final String element;
    private final Set<List<?>> positions = new HashSet<>();
    private PlanStage.@Nullable Order order;

    Changes(String element) {
      this.element = element;
    }

    void order(PlanStage.Order order) {
      this.order = order;
    }

    Set<List<?>> positions() {
      return positions;
    }

    boolean matches(ReceiptStoreEntry entry) throws IOException, Failure {
      return order == null ? entry.receipt().stage().isEmpty() : order.matches(entry);
    }

    void cell(Map<?, ?> cell) {
      var owner = cell.get("owner");
      if ((owner instanceof Map<?, ?> named && element.equals(named.get("element")))
          || (cell.get("co_owners") instanceof List<?> coOwners && coOwners.contains(element)))
        positions.add((List<?>) cell.get("at"));
    }
  }

  /// Whether a plan releases an element the site no longer has, read from its manifest alone, or
  /// null when the manifest can't be read. Cheaper than [#inspect], which reads the whole plan.
  public static @Nullable Boolean releases(Path site, String planId) {
    if (planId == null || !planId.matches("p-[0-9a-f]{16}")) return null;
    Path current = site.toAbsolutePath().normalize();
    try {
      for (String part : List.of(".ae", "plans", planId, "manifest.json")) {
        current = current.resolve(part);
        if (Files.isSymbolicLink(current) || Files.notExists(current, LinkOption.NOFOLLOW_LINKS))
          return null;
      }
      var text = ArtifactJson.read(current, MAX_MANIFEST_BYTES);
      return ArtifactJson.parse(text) instanceof Map<?, ?> map ? map.containsKey("releases") : null;
    } catch (IOException | RuntimeException unreadable) {
      return null;
    }
  }

  /// Position comparison needs the dimension from the same manifest as the inspected cells.
  public static @Nullable String dimension(WorldFormat world, String id, @Nullable String version) {
    try {
      var metadata = WorldPlan.metadata(world, id);
      return metadata.fingerprint().equals(version)
              && metadata.fields().get("dimension") instanceof String name
          ? name
          : null;
    } catch (IOException | IllegalArgumentException | SecurityException unreadable) {
      return null;
    }
  }

  public static @Nullable Boolean releases(WorldFormat world, String planId) {
    try {
      return WorldPlan.metadata(world, planId).fields().containsKey("releases");
    } catch (IOException | SecurityException unreadable) {
      return null;
    }
  }

  /// Reads and checks a whole plan. Blocking I/O: call off the event thread. Interrupting the
  /// thread stops the read, and the result then says the plan could not be read.
  public static Result inspect(Path site, String planId) {
    return inspect(site, planId, null, PlanLimits.DEFAULT);
  }

  public static Result inspect(WorldFormat world, String planId) {
    return inspect(world, planId, null, null);
  }

  private static Result inspect(
      WorldFormat world,
      String planId,
      @Nullable Changes changes,
      ReceiptStoreInspection.@Nullable Receipt receipt) {
    try {
      var plan = WorldPlan.resolve(world, planId);
      if (plan == null) {
        world.checkCurrent();
        return result(Status.ABSENT, "Plan or manifest is absent");
      }
      if (receipt != null && world.importedReceipt(receipt.id()) != plan.historical())
        return result(Status.REFUSED, "Receipt and plan belong to different histories");
      var result =
          inspectManifest(
              plan.manifest(),
              planId,
              changes,
              PlanLimits.DEFAULT,
              plan,
              receipt == null ? null : receipt.dimension());
      world.checkCurrent();
      return result;
    } catch (IllegalArgumentException e) {
      return result(Status.REFUSED, said(e));
    } catch (ArtifactJson.LimitException e) {
      return result(Status.REFUSED, said(e));
    } catch (CharacterCodingException e) {
      return result(Status.MALFORMED, "Plan JSON is not UTF-8");
    } catch (IOException | SecurityException | DirectoryIteratorException e) {
      return result(Status.UNREADABLE, READ_FAILURE + e);
    }
  }

  static Result inspect(Path site, String planId, PlanLimits limits) {
    return inspect(site, planId, null, limits);
  }

  private static Result inspect(
      Path site, String planId, @Nullable Changes changes, PlanLimits limits) {
    if (planId == null || !planId.matches("p-[0-9a-f]{16}")) {
      return result(Status.REFUSED, "Invalid plan ID");
    }
    Path root = site.toAbsolutePath().normalize();
    Path current = root;
    try {
      for (String part : List.of(".ae", "plans", planId, "manifest.json")) {
        current = current.resolve(part);
        if (Files.isSymbolicLink(current))
          return result(Status.REFUSED, "Symbolic link in plan path");
        if (Files.notExists(current, LinkOption.NOFOLLOW_LINKS))
          return result(Status.ABSENT, "Plan or manifest is absent");
      }
      return inspectManifest(current, planId, changes, limits, null, null);
    } catch (ArtifactJson.LimitException e) {
      return result(Status.REFUSED, said(e));
    } catch (CharacterCodingException e) {
      return result(Status.MALFORMED, "Plan JSON is not UTF-8");
    } catch (IOException | SecurityException | DirectoryIteratorException e) {
      return result(Status.UNREADABLE, READ_FAILURE + e);
    }
  }

  /// Inspects a plan directory outside a site's conventional artifact location.
  public static Result inspectDirectory(Path directory) {
    if (directory == null) return result(Status.REFUSED, "Invalid plan directory");
    Path selected = directory.toAbsolutePath().normalize();
    Path name = selected.getFileName();
    if (name == null || !name.toString().matches("p-[0-9a-f]{16}"))
      return result(Status.REFUSED, "Invalid plan directory name");
    try {
      if (Files.isSymbolicLink(selected))
        return result(Status.REFUSED, "Symbolic link in plan path");
      // The user selects the parent location, which may include system aliases such as /var.
      // An absolute path that ends in a plan ID has a parent.
      var parent = Objects.requireNonNull(selected.getParent());
      if (Files.exists(parent)) selected = parent.toRealPath().resolve(name);
      if (Files.notExists(selected, LinkOption.NOFOLLOW_LINKS))
        return result(Status.ABSENT, "Plan directory is absent");
      if (!Files.isDirectory(selected, LinkOption.NOFOLLOW_LINKS))
        return result(Status.UNREADABLE, "Plan path is not a directory");
      Path manifest = selected.resolve("manifest.json");
      if (Files.isSymbolicLink(manifest))
        return result(Status.REFUSED, "Symbolic link in plan path");
      if (Files.notExists(manifest, LinkOption.NOFOLLOW_LINKS))
        return result(Status.ABSENT, "Plan or manifest is absent");
      return inspectManifest(manifest, name.toString(), null, PlanLimits.DEFAULT, null, null);
    } catch (ArtifactJson.LimitException e) {
      return result(Status.REFUSED, said(e));
    } catch (CharacterCodingException e) {
      return result(Status.MALFORMED, "Plan JSON is not UTF-8");
    } catch (IOException | SecurityException | DirectoryIteratorException e) {
      return result(Status.UNREADABLE, READ_FAILURE + e);
    }
  }

  private static Result inspectManifest(
      Path manifest,
      String planId,
      @Nullable Changes changes,
      PlanLimits limits,
      @Nullable WorldPlan plan,
      @Nullable String dimension)
      throws IOException {
    if (!Files.isRegularFile(manifest, LinkOption.NOFOLLOW_LINKS))
      return result(Status.UNREADABLE, "Manifest is not a regular file");
    var bytes = limits.document(manifest, "manifest.json");
    if (plan != null
        && plan.importedFingerprint() != null
        && !plan.importedFingerprint().equals(ArtifactSha256.fingerprint(bytes)))
      return result(
          Status.REFUSED, "Historical manifest fingerprint does not match the declaration");
    var text = ArtifactJson.decode(bytes, limits.documentBytes());
    return parse(
        text,
        planId,
        Objects.requireNonNull(manifest.getParent()),
        changes,
        limits,
        plan,
        dimension);
  }

  private static Result parse(
      String text,
      String planId,
      Path directory,
      @Nullable Changes changes,
      PlanLimits limits,
      @Nullable WorldPlan plan,
      @Nullable String dimension)
      throws IOException {
    try {
      Object value = ArtifactJson.parse(text);
      if (!(value instanceof Map<?, ?> map))
        return result(Status.MALFORMED, "Manifest must be an object");
      if (ArtifactJson.hasNull(value)) return result(Status.MALFORMED, "Null manifest value");
      PlanManifestSchema.validate(map, plan == null ? null : plan.currentFormat());
      if (dimension != null && !dimension.equals(map.get("dimension")))
        return result(Status.MALFORMED, "Plan dimension does not match receipt");
      if (!planId.equals(map.get("plan_id")))
        return result(Status.MALFORMED, "Plan ID does not match directory");
      // PlanManifestSchema holds the manifest to the members read from here on.
      Map<?, ?> files = Objects.requireNonNull((Map<?, ?>) map.get("files"));
      if (files.size() > limits.files())
        throw PlanLimits.tooLarge(
            "manifest.json lists more than %,d files, the most Studio reads.", limits.files());
      boolean historical = plan != null && plan.historical();
      PlanDirectoryInspection.Result contents;
      try {
        contents = PlanDirectoryInspection.inspectContents(directory, map, changes, limits, plan);
      } catch (ArtifactJson.LimitException past) {
        return new Result(
            Status.REFUSED,
            said(past),
            null,
            new PlanCells.Result(PlanCells.Status.UNAVAILABLE, said(past), List.of()),
            null,
            historical ? CommandLine.NOTHING : PlanOversize.commandLine(directory, map, limits));
      }
      if (contents instanceof PlanDirectoryInspection.Failure refusal)
        return result(refusal.status(), refusal.reason());
      var accepted = (PlanDirectoryInspection.Accepted) contents;
      return acceptedPlan(map, files, accepted, planId, text, historical);
    } catch (PlanManifestSchema.Unsupported
        | PlanCellsSchema.Unsupported
        | PlanCompanionSchema.Unsupported
        | RegistrySchema.Unsupported e) {
      return result(Status.UNSUPPORTED, said(e));
    } catch (PlanManifestSchema.RetiredLayout e) {
      return result(Status.MALFORMED, said(e));
    } catch (IllegalArgumentException e) {
      return result(Status.MALFORMED, "Invalid plan: " + e.getMessage());
    }
  }

  private static Result acceptedPlan(
      Map<?, ?> map,
      Map<?, ?> files,
      PlanDirectoryInspection.Accepted accepted,
      String planId,
      String text,
      boolean historical) {
    boolean blocking = (Boolean) Objects.requireNonNull(map.get("blocking"));
    List<?> elements = Objects.requireNonNull((List<?>) map.get("elements"));
    Map<?, ?> info = Objects.requireNonNull((Map<?, ?>) map.get("info"));
    Map<?, ?> engine = Objects.requireNonNull((Map<?, ?>) info.get("engine"));
    var provenance =
        new Provenance(
            ReceiptSchema.required(map, "model"),
            ReceiptSchema.required(info, "snapshot"),
            ReceiptSchema.required(engine, "build"),
            files.get("registry.json") instanceof String registry ? registry : null);
    return new Result(
        Status.UNVERIFIED,
        "This saved plan may not match your current design or what’s in the world now.",
        new Manifest(
            planId,
            blocking,
            elements.size(),
            provenance,
            accepted.views(),
            map.containsKey("releases"),
            accepted.staging(),
            historical),
        accepted.cells(),
        ArtifactSha256.fingerprint(text.getBytes(StandardCharsets.UTF_8)));
  }

  /// Every limit and schema refusal is raised with a message.
  private static String said(Exception e) {
    return Objects.requireNonNull(e.getMessage());
  }

  private static Result result(Status status, String reason) {
    return new Result(status, reason, null);
  }
}
