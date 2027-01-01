package org.assemblyengine.studio.cli;

import java.io.IOException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.artifacts.ApplyRequestSize;
import org.assemblyengine.studio.artifacts.InspectionRecordInspection;
import org.assemblyengine.studio.artifacts.MutationArtifactInspection;
import org.assemblyengine.studio.artifacts.OwnershipIndexInspection;
import org.assemblyengine.studio.artifacts.ReceiptStoreInspection;
import org.assemblyengine.studio.artifacts.RecordLimits;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.contracts.ServerConfiguration;
import org.assemblyengine.studio.contracts.SitePath;
import org.jspecify.annotations.Nullable;

/** Captures bounded change-detection evidence; it neither confirms nor launches a mutation. */
public final class MutationReview {
  // Sized for a real site once its caches and content-named stores are left out (see Inputs);
  // a guard against a runaway folder, not a measure of a normal one.
  // The receipts are among the files, and each holds every cell of its change.
  static final Limits LIMITS = new Limits(50_000, 128, RecordLimits.DEFAULT.siteBytes());
  private static final int MAX_CONFIG = 1024 * 1024;
  private static final int MAX_EXECUTABLE = 64 * 1024 * 1024;

  /// Stores whose files are named by the digest of their bytes, or a directory of them by the
  /// digest of its own, so their content cannot change without their name changing. The engine
  /// checks the digest of what it reads from them. Apply and rollback read only components among
  /// them, through the lock, which names the digests and is checked.
  private static final List<String> CONTENT_NAMED =
      List.of("snapshots", "manifests", "registry", "components", "libraries");

  /// How much of the site a review may check: files and folders, folder depth and bytes. How many
  /// records of applied changes Studio reads. And the bytes and cells of the largest request the
  /// server takes.
  record Limits(
      int entries,
      int depth,
      long bytes,
      int records,
      long requestBytes,
      int requestCells,
      long indexBytes) {
    Limits(int entries, int depth, long bytes, int records, long requestBytes, int requestCells) {
      this(
          entries,
          depth,
          bytes,
          records,
          requestBytes,
          requestCells,
          RecordLimits.DEFAULT.indexBytes());
    }

    Limits(int entries, int depth, long bytes, int records) {
      this(
          entries, depth, bytes, records, ApplyRequestSize.MOST_BYTES, ApplyRequestSize.MOST_CELLS);
    }

    Limits(int entries, int depth, long bytes) {
      this(entries, depth, bytes, ReceiptStoreInspection.MAX_RECORDS);
    }

    /// These limits with a smaller ownership index, for tests of what an apply adds to it.
    Limits indexing(long bytes) {
      return new Limits(entries, depth, this.bytes, records, requestBytes, requestCells, bytes);
    }
  }

  public enum Mode {
    APPLY,
    ROLLBACK,
    ROLLBACK_STAGED
  }

  public enum Failure {
    INVALID_INPUT,
    UNAVAILABLE,
    LINK,
    LIMIT,
    INVALID_CONFIGURATION,
    INVALID_ARTIFACT,
    LATER_STAGE,
    INCOMPLETE_ROLLBACK,
    RECONCILIATION_REQUIRED,
    /// The server would refuse the Apply's request for its size.
    TOO_LARGE_FOR_SERVER,
    CHANGED,
    ALREADY_USED
  }

  public static final class ReviewException extends Exception {
    private final Failure reason;

    private ReviewException(Failure reason) {
      super("Mutation review: " + reason.name());
      this.reason = reason;
    }

    private ReviewException(Failure reason, String message) {
      super(message);
      this.reason = reason;
    }

    private ReviewException(Path path) {
      super(
          "Studio won’t use "
              + path
              + " because its path contains a symbolic link. Choose the file or folder again.");
      this.reason = Failure.LINK;
    }

    public Failure reason() {
      return reason;
    }
  }

  /// Notes in the log that a command was turned down while its review was prepared. Capture itself
  /// does not, since it also answers whether a command is on offer.
  public static void logRefusal(Mode mode, @Nullable Throwable problem) {
    var arguments = List.of(mode == Mode.APPLY ? "apply" : "rollback");
    if (problem instanceof ReviewException refusal)
      CommandLog.refused(arguments, refusal.reason().name(), null);
    else CommandLog.refused(arguments, null, problem);
  }

  private record Snapshot(byte[] engine, byte[] config, Map<String, byte[]> site) {}

  private record Artifacts(
      MutationArtifactInspection.@Nullable Plan plan,
      MutationArtifactInspection.@Nullable Receipt receipt,
      ReceiptStoreInspection.Result store,
      OwnershipIndexInspection.Result index) {}

  private final WorldInspection.@Nullable World world;
  private final @Nullable Engine engine;
  private final Mode mode;
  private final Path executable, site, config;
  private final String server, artifact;
  private final ServerConfiguration.Server metadata;
  private final Snapshot snapshot;
  private final Artifacts artifacts;
  private final Limits limits;
  private final @Nullable RollbackScope scope;
  private final boolean rollbackBeyondLimits;
  private final ApplyRequestSize.Result requestSize;
  private boolean consumed;

  private MutationReview(
      @Nullable Engine engine,
      Mode mode,
      Path executable,
      Path site,
      Path config,
      String server,
      String artifact,
      ServerConfiguration.Server metadata,
      Snapshot snapshot,
      Artifacts artifacts,
      Limits limits,
      boolean rollbackBeyondLimits,
      ApplyRequestSize.Result requestSize,
      WorldInspection.@Nullable World world) {
    this.world = world;
    this.rollbackBeyondLimits = rollbackBeyondLimits;
    this.requestSize = requestSize;
    this.engine = engine;
    this.mode = mode;
    this.executable = executable;
    this.site = site;
    this.config = config;
    this.server = server;
    this.artifact = artifact;
    this.metadata = metadata;
    this.snapshot = snapshot;
    this.artifacts = artifacts;
    this.limits = limits;
    this.scope =
        switch (mode) {
          case APPLY -> null;
          case ROLLBACK -> RollbackScope.single(artifact, reviewed(artifacts.receipt()));
          case ROLLBACK_STAGED ->
              RollbackScope.staged(
                  site, artifact, reviewed(artifacts.receipt()), artifacts.store(), format());
        };
  }

  /// A rollback review is only built from artifacts that include the receipt it names.
  private static MutationArtifactInspection.Receipt reviewed(
      MutationArtifactInspection.@Nullable Receipt receipt) {
    return Objects.requireNonNull(receipt);
  }

  public WorldInspection.@Nullable World world() {
    return world;
  }

  public @Nullable WorldFormat format() {
    return world == null ? null : world.format();
  }

  public String recordFolder() {
    return world == null ? "receipts" : ".ae-world/history/entries";
  }

  public Mode mode() {
    return mode;
  }

  public Path executable() {
    return executable;
  }

  public Path site() {
    return site;
  }

  public Path config() {
    return config;
  }

  public String artifact() {
    return artifact;
  }

  public ServerConfiguration.Server server() {
    return metadata;
  }

  public Optional<MutationArtifactInspection.Plan> planMetadata() {
    return Optional.ofNullable(artifacts.plan());
  }

  /// Identifies the frozen Apply manifest for evidence shown beside the review, without a new read.
  public Optional<String> planManifestFingerprint() {
    if (mode != Mode.APPLY) return Optional.empty();
    var manifest =
        Path.of(world == null ? ".ae" : ".ae-world", "plans", artifact, "manifest.json").toString();
    var digest = snapshot.site().get(manifest);
    return digest == null || digest.length == 0
        ? Optional.empty()
        : Optional.of("sha256:" + HexFormat.of().formatHex(digest));
  }

  public Optional<MutationArtifactInspection.Receipt> receiptMetadata() {
    return Optional.ofNullable(artifacts.receipt());
  }

  public ReceiptStoreInspection.Result receiptStore() {
    return artifacts.store();
  }

  /// The receipts a rollback reverses, as the frozen records give them; empty for Apply.
  public Optional<RollbackScope> rollbackScope() {
    return Optional.ofNullable(scope);
  }

  /** Frozen review fingerprints for later comparison; concurrent changes remain possible. */
  public Map<String, String> receiptFileFingerprints() {
    var files = new TreeMap<String, String>();
    snapshot
        .site()
        .forEach((name, digest) -> {
          if (Path.of(name).startsWith(recordFolder()))
            files.put(name, digest.length == 0 ? "directory" : HexFormat.of().formatHex(digest));
        });
    return Map.copyOf(files);
  }

  public OwnershipIndexInspection.Result ownershipIndex() {
    return artifacts.index();
  }

  public List<String> arguments() {
    var args = new ArrayList<String>();
    args.add("--json");
    args.add(mode == Mode.APPLY ? "apply" : "rollback");
    if (mode == Mode.ROLLBACK_STAGED) args.add("--stage");
    args.add(artifact);
    args.add("--servers");
    args.add(config.toString());
    args.add("--server");
    args.add(server);
    return List.copyOf(args);
  }

  public Invocation invocation() {
    return new Invocation(executable, site, arguments(), engine).inWorld(world);
  }

  public Invocation dryRunInvocation() {
    if (mode != Mode.APPLY) throw new IllegalStateException("Only Apply has a dry run");
    var invocation = ApplyDryRun.invocation(executable, site, config, server, artifact);
    return engine == null ? invocation : invocation.with(engine).inWorld(world);
  }

  /// Binds follow-up reads to the reviewed Engine and server configuration. A receipt check against
  /// saved evidence uses only the Engine fingerprint.
  public record ReadTarget(String executableDigest, String configurationDigest) {
    public enum Validation {
      MATCH,
      /// A readable fingerprint differs from the review.
      CHANGED,
      /// Access failed before Studio could verify the target.
      UNAVAILABLE,
      /// The target does not meet the review's path or file limits.
      INVALID
    }

    public ReadTarget {
      if (!executableDigest.matches("[0-9a-f]{64}") || !configurationDigest.matches("[0-9a-f]{64}"))
        throw new IllegalArgumentException("Invalid target fingerprint");
    }

    public boolean matches(Path executable, Path site, Path configuration) {
      return validate(executable, site, configuration) == Validation.MATCH;
    }

    /// Checks the supplied paths and fingerprints off the event thread. Only MATCH permits a read.
    public Validation validate(Path executable, Path site, Path configuration) {
      requireBackground();
      try {
        checkAncestors(executable);
        checkAncestors(site);
        checkAncestors(configuration);
        if (!Files.isDirectory(site, LinkOption.NOFOLLOW_LINKS) || !Files.isExecutable(executable))
          return Validation.UNAVAILABLE;
        return matchesExecutableDigest(executable)
                && configurationDigest.equals(digest(configuration, MAX_CONFIG))
            ? Validation.MATCH
            : Validation.CHANGED;
      } catch (ReviewException refused) {
        return refused.reason() == Failure.UNAVAILABLE
            ? Validation.UNAVAILABLE
            : Validation.INVALID;
      } catch (IOException | SecurityException unavailable) {
        return Validation.UNAVAILABLE;
      }
    }

    /// Verifies the reviewed Engine off the event thread without reading the server configuration.
    /// Only MATCH permits a check of saved evidence.
    public Validation validateExecutable(Path executable) {
      requireBackground();
      try {
        checkAncestors(executable);
        if (!Files.isExecutable(executable)) return Validation.UNAVAILABLE;
        return matchesExecutableDigest(executable) ? Validation.MATCH : Validation.CHANGED;
      } catch (ReviewException refused) {
        return refused.reason() == Failure.UNAVAILABLE
            ? Validation.UNAVAILABLE
            : Validation.INVALID;
      } catch (IOException | SecurityException unavailable) {
        return Validation.UNAVAILABLE;
      }
    }

    private boolean matchesExecutableDigest(Path executable) throws IOException, ReviewException {
      return executableDigest.equals(HexFormat.of().formatHex(engineFingerprint(executable)));
    }

    private static String digest(Path path, int limit) throws IOException, ReviewException {
      return HexFormat.of().formatHex(hash(read(path, limit, "File exceeds the review limit.")));
    }
  }

  /// The receipt must contain the exact approval that Studio checked before launch.
  boolean matchesApproval(Map<String, String> saved, String receipt) {
    if (world == null || mode != Mode.APPLY || metadata.sandbox()) return true;
    var approval =
        snapshot.site.get(Path.of(".ae-world", "reviews", artifact + ".json").toString());
    var captured = saved.get(Path.of(recordFolder(), receipt, "review.json").toString());
    return approval != null
        && approval.length > 0
        && HexFormat.of().formatHex(approval).equals(captured);
  }

  public ReadTarget readTarget() {
    return new ReadTarget(
        HexFormat.of().formatHex(snapshot.engine), HexFormat.of().formatHex(snapshot.config));
  }

  /// Captures a review of the command `engine` would run, which runs with the engine's environment.
  public static MutationReview capture(
      Mode mode, Engine engine, Path site, Path config, String server, String artifact)
      throws ReviewException {
    if (engine == null) throw new ReviewException(Failure.INVALID_INPUT);
    return capture(mode, engine.executable(), site, config, server, artifact, engine, LIMITS);
  }

  public static MutationReview capture(
      Mode mode, Path executable, Path site, Path config, String server, String artifact)
      throws ReviewException {
    return capture(mode, executable, site, config, server, artifact, null, LIMITS);
  }

  static MutationReview capture(
      Mode mode,
      Path executable,
      Path site,
      Path config,
      String server,
      String artifact,
      @Nullable Engine engine,
      Limits limits)
      throws ReviewException {
    return capture(mode, executable, site, config, server, artifact, engine, limits, null);
  }

  public static MutationReview captureWorld(
      Mode mode,
      Engine engine,
      WorldInspection.World world,
      Path config,
      String server,
      String artifact)
      throws ReviewException {
    return capture(
        mode,
        engine.executable(),
        world.format().root(),
        config,
        server,
        artifact,
        engine,
        LIMITS,
        world);
  }

  private static MutationReview capture(
      Mode mode,
      Path executable,
      Path site,
      Path config,
      String server,
      String artifact,
      @Nullable Engine engine,
      Limits limits,
      WorldInspection.@Nullable World expected)
      throws ReviewException {
    validateCaptureInputs(mode, executable, site, config, server, artifact);
    executable = executable.normalize();
    site = site.normalize();
    config = config.normalize();
    String plan = mode == Mode.APPLY ? artifact : null;
    if (expected != null && config.startsWith(site))
      throw new ReviewException(Failure.INVALID_CONFIGURATION);
    var world =
        expected == null
            ? null
            : inspectWorld(expected, new Invocation(executable, site, List.of(), engine));
    var format = world == null ? null : world.format();
    var inputs = new Inputs(plan, world != null);
    var captured = captureFiles(executable, site, config, inputs, limits);
    var selected = selectServer(mode, server, captured.configBytes);
    var artifacts = inspectArtifacts(mode, site, artifact, format);
    if (world != null) validateWorldCommand(world, selected, artifacts, artifact);
    // Only an Apply names a plan, and inspecting its artifacts has read that plan.
    var requestSize =
        plan == null
            ? ApplyRequestSize.Result.FITS
            : fits(site, plan, Objects.requireNonNull(artifacts.plan()), limits, format);
    var afterInspection = captureFiles(executable, site, config, inputs, limits).snapshot;
    if (!sameSnapshot(captured.snapshot, afterInspection))
      throw new ReviewException(Failure.CHANGED);
    return new MutationReview(
        engine,
        mode,
        executable,
        site,
        config,
        server,
        artifact,
        selected,
        captured.snapshot,
        artifacts,
        limits,
        plan != null && rollbackBeyondLimits(site, plan, artifacts, captured, limits, format),
        requestSize,
        world);
  }

  private static WorldInspection.World inspectWorld(
      WorldInspection.World expected, Invocation command) throws ReviewException {
    try {
      return PlanGeneration.inspectWorld(new WorldInspect(), command, expected, true);
    } catch (IOException | IllegalArgumentException | SecurityException failure) {
      throw new ReviewException(Failure.UNAVAILABLE, CommandSupport.message(failure));
    }
  }

  private static void validateWorldCommand(
      WorldInspection.World world,
      ServerConfiguration.Server server,
      Artifacts artifacts,
      String artifact)
      throws ReviewException {
    var plan = artifacts.plan();
    if (plan != null) {
      if (!plan.dimension().equals(world.assembly().dimension()))
        throw new ReviewException(Failure.INVALID_ARTIFACT);
      if (!server.sandbox()) checkLiveEvidence(world.format(), artifact);
    } else if (!server.name().equals(reviewed(artifacts.receipt()).originalServer())) {
      throw new ReviewException(
          Failure.INVALID_CONFIGURATION, "Choose the original server for this rollback.");
    }
  }

  private static void checkLiveEvidence(WorldFormat world, String id) throws ReviewException {
    var evidence = InspectionRecordInspection.inspect(world, id);
    if (evidence.status() != InspectionRecordInspection.Status.UNVERIFIED)
      throw new ReviewException(Failure.INVALID_ARTIFACT, evidence.reason());
  }

  /// An Apply the server is certain to refuse for its size is not offered.
  private static ApplyRequestSize.Result fits(
      Path site,
      String id,
      MutationArtifactInspection.Plan plan,
      Limits limits,
      @Nullable WorldFormat world)
      throws ReviewException {
    ApplyRequestSize.Result size;
    try {
      size =
          ApplyRequestSize.of(
              site.resolve(world == null ? ".ae/plans" : ".ae-world/plans").resolve(id),
              id,
              plan.dimension(),
              plan.cells(),
              plan.stageUnits(),
              limits.requestBytes(),
              limits.requestCells());
    } catch (IOException | IllegalArgumentException | SecurityException e) {
      throw new ReviewException(Failure.UNAVAILABLE);
    }
    boolean cells = size.verdict() == ApplyRequestSize.Verdict.OVER_CELLS;
    if (!cells && size.verdict() != ApplyRequestSize.Verdict.OVER_BYTES) return size;
    boolean staged = size.stage() >= 0;
    String what =
        staged ? "stage " + StagePresentation.number(size.stage()) + " of this plan" : "this plan";
    throw new ReviewException(
        Failure.TOO_LARGE_FOR_SERVER,
        "The server would refuse this Apply: it takes at most "
            + (cells
                ? String.format(Locale.ROOT, "%,d cells", limits.requestCells())
                : (limits.requestBytes() >> 20) + " MB")
            + " in one request, and "
            + what
            + (cells ? " writes or clears more." : " is larger.")
            + " Plan it again with "
            + (staged ? "a smaller --stage" : "--stage")
            + ", then review the new plan.");
  }

  /// Whether the Apply's request, or the largest of its stages', is close to the most the server
  /// takes, and which stage that is.
  public ApplyRequestSize.Result requestSize() {
    return requestSize;
  }

  /// Whether the site would be past what Studio checks once this apply is recorded, so that Studio
  /// could not offer to roll it back. A rollback's review reads no plan, and the apply adds a
  /// record for each of its stages and what the ownership index gains, each about the size of the
  /// plan's files at most in all.
  public boolean rollbackBeyondLimits() {
    return rollbackBeyondLimits;
  }

  private static boolean rollbackBeyondLimits(
      Path site,
      String plan,
      Artifacts artifacts,
      Captured captured,
      Limits limits,
      @Nullable WorldFormat world)
      throws ReviewException {
    try {
      long planBytes =
          size(site.resolve(world == null ? ".ae/plans" : ".ae-world/plans").resolve(plan));
      int records = Math.max(1, Objects.requireNonNull(artifacts.plan()).stageUnits().size());
      // A record is a folder of three files.
      return artifacts.store().receipts().size() + records > limits.records()
          || captured.snapshot.site.size() + 4L * records > limits.entries()
          || captured.bytes + planBytes > limits.bytes()
          || size(site.resolve(world == null ? "index" : ".ae-world/ownership")) + planBytes
              > limits.indexBytes();
    } catch (IOException | SecurityException | DirectoryIteratorException e) {
      throw new ReviewException(Failure.UNAVAILABLE);
    }
  }

  private static long size(Path folder) throws IOException {
    if (!Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)) return 0;
    long bytes = 0;
    try (var files = Files.walk(folder)) {
      for (Path file : (Iterable<Path>) files::iterator)
        if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) bytes += Files.size(file);
    }
    return bytes;
  }

  private static void validateCaptureInputs(
      Mode mode, Path executable, Path site, Path config, String server, String artifact)
      throws ReviewException {
    if (mode == null
        || executable == null
        || site == null
        || config == null
        || !executable.isAbsolute()
        || !site.isAbsolute()
        || !config.isAbsolute()
        || server == null
        || !server.matches("[a-z][a-z0-9_-]{0,63}")
        || artifact == null
        || !(mode == Mode.APPLY
            ? artifact.matches("p-[0-9a-f]{16}")
            : artifact.matches("r-[0-9]{12}"))) throw new ReviewException(Failure.INVALID_INPUT);
  }

  private static ServerConfiguration.Server selectServer(
      Mode mode, String server, byte[] configBytes) throws ReviewException {
    ServerConfiguration parsed;
    try {
      parsed = ServerConfiguration.parse(configBytes);
    } catch (ServerConfiguration.ReadException e) {
      throw new ReviewException(Failure.INVALID_CONFIGURATION);
    }
    var selected =
        parsed.servers().stream().filter(s -> s.name().equals(server)).findFirst().orElse(null);
    if (selected == null
        || (mode != Mode.APPLY
            && (!selected.sandbox()
                || parsed.servers().stream()
                    .anyMatch(s -> !s.sandbox() && s.port() == selected.port()))))
      throw new ReviewException(Failure.INVALID_CONFIGURATION);
    return selected;
  }

  private static Artifacts inspectArtifacts(
      Mode mode, Path site, String artifact, @Nullable WorldFormat world) throws ReviewException {
    boolean applying = mode == Mode.APPLY;
    var planMetadata = applying ? inspectApplyPlan(site, artifact, world) : null;
    var receiptMetadata = applying ? null : inspectRollbackReceipt(mode, site, artifact, world);
    var store =
        world == null
            ? ReceiptStoreInspection.inspect(site)
            : ReceiptStoreInspection.inspect(world);
    var storeProblem = applying ? null : store.rollbackStoreProblem();
    if (storeProblem != null) throw new ReviewException(Failure.INVALID_ARTIFACT, storeProblem);
    if (applying && store.acceptedReceipts().isEmpty())
      throw new ReviewException(Failure.INVALID_ARTIFACT);
    // Engine may settle older work before the requested operation. That scope needs its own review.
    if (store.pendingIndex() || !store.reconciliation().isEmpty())
      throw new ReviewException(Failure.RECONCILIATION_REQUIRED);
    if (!applying) {
      validateRollbackAgainstStore(mode, artifact, reviewed(receiptMetadata), store);
      if (world != null) validateWorldReceipt(world, artifact, reviewed(receiptMetadata), store);
    }
    var index = OwnershipIndexInspection.inspect(site, store.acceptedReceipts().orElseThrow());
    if (index.status() != OwnershipIndexInspection.Status.ABSENT
        && index.status() != OwnershipIndexInspection.Status.RECORDED) {
      if (applying) throw new ReviewException(Failure.INVALID_ARTIFACT);
      throw new ReviewException(
          Failure.INVALID_ARTIFACT,
          "Studio couldn’t validate the ownership index. " + index.reason() + ".");
    }
    return new Artifacts(planMetadata, receiptMetadata, store, index);
  }

  private static void validateWorldReceipt(
      WorldFormat world,
      String artifact,
      MutationArtifactInspection.Receipt receipt,
      ReceiptStoreInspection.Result store)
      throws ReviewException {
    if (store.receipts().stream()
        .noneMatch(r ->
            r.id().equals(artifact)
                && world.assembly().equals(r.assembly())
                && r.dimension().equals(receipt.dimension())))
      throw new ReviewException(Failure.INVALID_ARTIFACT);
  }

  private static MutationArtifactInspection.Plan inspectApplyPlan(
      Path site, String artifact, @Nullable WorldFormat world) throws ReviewException {
    var metadata =
        (world == null
                ? MutationArtifactInspection.plan(site, artifact)
                : MutationArtifactInspection.plan(world, artifact))
            .metadata();
    if (metadata == null || metadata.blocking())
      throw new ReviewException(Failure.INVALID_ARTIFACT);
    return metadata;
  }

  /// A failure reading this receipt takes precedence over a failure in its store.
  private static MutationArtifactInspection.Receipt inspectRollbackReceipt(
      Mode mode, Path site, String artifact, @Nullable WorldFormat world) throws ReviewException {
    var inspection =
        world == null
            ? MutationArtifactInspection.receipt(site, artifact)
            : MutationArtifactInspection.receipt(world, artifact);
    var receipt = inspection.metadata();
    if (receipt == null)
      throw new ReviewException(
          Failure.INVALID_ARTIFACT,
          "Studio couldn’t use the selected applied change. " + inspection.refusal() + ".");
    if (receipt.liveReviewPresent())
      throw new ReviewException(
          Failure.INVALID_ARTIFACT, "This applied change includes a live review file.");
    if (mode == Mode.ROLLBACK && receipt.rejectsIndividualRollback())
      throw new ReviewException(
          Failure.INVALID_ARTIFACT, "Only a completed Apply can be rolled back.");
    if (mode == Mode.ROLLBACK_STAGED && receipt.rejectsStagedRollback())
      throw new ReviewException(
          Failure.INVALID_ARTIFACT, "Choose an applied change that records a stage.");
    return receipt;
  }

  private static void validateRollbackAgainstStore(
      Mode mode,
      String artifact,
      MutationArtifactInspection.Receipt receiptMetadata,
      ReceiptStoreInspection.Result store)
      throws ReviewException {
    if (mode == Mode.ROLLBACK
        && store.receipts().stream()
            .anyMatch(r -> artifact.equals(r.rollsBack()) && !r.state().equals("failed")))
      throw new ReviewException(
          Failure.INVALID_ARTIFACT, "A rollback of this Apply is already recorded.");
    if (mode == Mode.ROLLBACK && RollbackScope.hasLaterStage(receiptMetadata, store))
      throw new ReviewException(Failure.LATER_STAGE);
    if (mode == Mode.ROLLBACK_STAGED) {
      String originalServer = receiptMetadata.originalServer();
      if (store.stagedCandidates(receiptMetadata.planId()).stream()
          .anyMatch(candidate ->
              candidate.server().equals(originalServer) && candidate.liveReviewPresent()))
        throw new ReviewException(
            Failure.INVALID_ARTIFACT, "A completed stage has a live review file.");
    }
  }

  /** Consumes this review whether it succeeds or fails; no process is started. */
  public synchronized void revalidate() throws ReviewException {
    if (consumed) throw new ReviewException(Failure.ALREADY_USED);
    consumed = true;
    if (mode == Mode.ROLLBACK_STAGED && !Objects.requireNonNull(scope).complete())
      throw new ReviewException(Failure.INCOMPLETE_ROLLBACK);
    if (world != null) inspectWorld(world, invocation());
    checkInputs();
  }

  /** A dry run checks the same frozen files without consuming permission for a later Apply. */
  public void checkInputs() throws ReviewException {
    if (world != null && !metadata.sandbox()) checkLiveEvidence(world.format(), artifact);
    if (changed() != null) throw new ReviewException(Failure.CHANGED);
  }

  /// Which of the frozen inputs differs from the disk.
  public enum Part {
    /// A file or folder of the site.
    SITE,
    /// The servers file or the engine, and nothing in the site.
    OUTSIDE
  }

  /// What differs now from what was frozen, or null when nothing does. Reads every frozen file, so
  /// not for the event thread.
  ///
  /// @throws ReviewException if the files can no longer be read as a review reads them
  public @Nullable Part changed() throws ReviewException {
    var current = captureFiles(executable, site, config, inputs(), limits).snapshot;
    if (sameSnapshot(snapshot, current)) return null;
    return same(snapshot.site, current.site) ? Part.OUTSIDE : Part.SITE;
  }

  /// Whether a change to `path` cannot change what this review froze: a path in the site that the
  /// review leaves out, as [Inputs#unread] says, or one under a folder it leaves out. A path
  /// outside the site is never said to be left out, since the servers file and the engine are
  /// frozen too.
  public boolean leavesOut(Path path) {
    Path changed = path.toAbsolutePath().normalize();
    Path root = site.toAbsolutePath().normalize();
    if (changed.equals(root) || !changed.startsWith(root)) return false;
    var inputs = inputs();
    Path within = null;
    for (Path name : root.relativize(changed)) {
      within = within == null ? name : within.resolve(name);
      if (inputs.unread(SitePath.slashed(within))) return true;
    }
    return false;
  }

  private Inputs inputs() {
    return new Inputs(mode == Mode.APPLY ? artifact : null, world != null);
  }

  private static boolean sameSnapshot(Snapshot a, Snapshot b) {
    return Arrays.equals(a.engine, b.engine)
        && Arrays.equals(a.config, b.config)
        && same(a.site, b.site);
  }

  private static boolean same(Map<String, byte[]> a, Map<String, byte[]> b) {
    if (!a.keySet().equals(b.keySet())) return false;
    for (String key : a.keySet()) if (!Arrays.equals(a.get(key), b.get(key))) return false;
    return true;
  }

  /// Settlement may need the pending operation's plan, so include all world plans as well as the
  /// journal, history, ownership, engine and server configuration in the review.
  static final class SettlementInputs {
    private final Snapshot frozen;

    private SettlementInputs(Snapshot frozen) {
      this.frozen = frozen;
    }

    static SettlementInputs capture(Invocation invocation, Path config, String pending)
        throws IOException {
      var root = invocation.directory();
      if (config.toRealPath().startsWith(root.toRealPath()))
        throw new IOException("Choose a servers file outside the world.");
      try {
        var snapshot = captureFiles(invocation.executable(), root, config, null, LIMITS).snapshot;
        var digest = snapshot.site.get(Path.of(pending).toString());
        if (digest == null || digest.length == 0) throw new IOException("Pending work is missing.");
        return new SettlementInputs(snapshot);
      } catch (ReviewException failure) {
        throw new IOException(failure.getMessage(), failure);
      }
    }

    boolean matches(Invocation invocation, Path config, String pending) throws IOException {
      return sameSnapshot(frozen, capture(invocation, config, pending).frozen);
    }
  }

  /// @param bytes the bytes of the site's files that were checked
  private record Captured(Snapshot snapshot, byte[] configBytes, long bytes) {}

  // Settlement must freeze every input, including all plans, so it supplies no exclusions.
  private static Captured captureFiles(
      Path executable, Path site, Path config, @Nullable Inputs inputs, Limits limits)
      throws ReviewException {
    requireBackground();
    try {
      checkAncestors(executable);
      checkAncestors(site);
      checkAncestors(config);
      if (!Files.isDirectory(site, LinkOption.NOFOLLOW_LINKS) || !Files.isExecutable(executable))
        throw new ReviewException(Failure.UNAVAILABLE);
      byte[] engine = engineFingerprint(executable);
      byte[] cfg = read(config, MAX_CONFIG, "The servers file is larger than 1 MB: " + config);
      var entries = new TreeMap<String, byte[]>();
      long[] total = {0};
      inventory(site, site, inputs, limits, entries, total, 0);
      return new Captured(new Snapshot(engine, hash(cfg), entries), cfg, total[0]);
    } catch (IOException | SecurityException | DirectoryIteratorException e) {
      throw new ReviewException(Failure.UNAVAILABLE);
    }
  }

  private static void requireBackground() {
    if (SwingUtilities.isEventDispatchThread())
      throw new IllegalStateException("Engine review files must be read off the event thread.");
  }

  private static byte[] engineFingerprint(Path executable) throws IOException, ReviewException {
    return EngineFingerprint.capture(
        executable,
        read(executable, MAX_EXECUTABLE, "The engine file is larger than 64 MB: " + executable));
  }

  private static void checkAncestors(Path path) throws ReviewException {
    for (Path p = path; p != null; p = p.getParent())
      if (Files.isSymbolicLink(p)) throw new ReviewException(path);
  }

  /// Whether the review leaves a path of the site out, given relative to the site with `/` between
  /// names. What it leaves out is what apply and rollback never read, or what cannot change without
  /// its name changing, so a change there cannot change what the reviewed command does:
  ///
  /// - engine job files and Studio's caches and annotations, as the compile watch leaves them out;
  /// - the stores named by their content, [#CONTENT_NAMED];
  /// - fetches, the journals of unfinished fetches, which only a fetch reads;
  /// - every plan but the one an apply names. A plan's id is the digest of what it says, and the
  ///   engine refuses a plan whose files no longer match it. Rollback reads no plan file but its
  ///   renders, and those only as below;
  /// - the renders `ae render` writes into a plan. A live apply's or rollback's gate reads only the
  ///   renders the inspection record in `.ae/reviews/` names and compares each with the hash the
  ///   record holds, refusing one that changed. The review keeps that record, so a render can
  ///   change only in a way the engine refuses;
  /// - a `.git` folder at the top of the site, which no engine command reads;
  /// - a `.claude` folder at the top of the site, where the agent's runtime keeps files while a
  ///   turn runs. The engine excludes dot folders from the design, and a write there ended an open
  ///   Apply review as a change to the site.
  ///
  /// @param plan the plan an apply names, or null for a rollback
  record Inputs(@Nullable String plan, boolean world) {
    boolean unread(String name) {
      if (SitePath.scratch(name)) return true;
      if (name.equals(".git") || name.equals(".claude")) return true;
      var prefix = world ? ".ae-world/" : ".ae/";
      if (!name.startsWith(prefix)) return false;
      var local = name.substring(prefix.length());
      if (local.equals("fetches") || CONTENT_NAMED.contains(local)) return true;
      if (world && local.equals("history/legacy/plans")) return true;
      var plans = prefix + "plans/";
      if (!name.startsWith(plans)) return false;
      String within = name.substring(plans.length());
      int slash = within.indexOf('/');
      String id = slash < 0 ? within : within.substring(0, slash);
      if (!id.equals(plan)) return true;
      return slash >= 0 && within.substring(slash + 1).equals("renders");
    }
  }

  private static void inventory(
      Path root,
      Path dir,
      @Nullable Inputs inputs,
      Limits limits,
      Map<String, byte[]> entries,
      long[] total,
      int depth)
      throws IOException, ReviewException {
    if (depth > limits.depth()) {
      Path nested = root.relativize(dir);
      throw new ReviewException(
          Failure.LIMIT,
          "Folders nest more than "
              + limits.depth()
              + " deep under "
              + relative(root, root.resolve(nested.subpath(0, Math.min(2, nested.getNameCount()))))
              + ".");
    }
    try (var children = Files.newDirectoryStream(dir)) {
      for (Path child : children) {
        String key = root.relativize(child).toString();
        if (inputs != null && inputs.unread(SitePath.slashed(root.relativize(child)))) continue;
        if (entries.size() >= limits.entries())
          throw new ReviewException(
              Failure.LIMIT,
              "The site has more than "
                  + String.format("%,d", limits.entries())
                  + " files and folders to check. Studio stopped counting in "
                  + relative(root, dir)
                  + ".");
        if (Files.isSymbolicLink(child)) throw new ReviewException(child);
        if (Files.isDirectory(child, LinkOption.NOFOLLOW_LINKS)) {
          entries.put(key, new byte[0]);
          inventory(root, child, inputs, limits, entries, total, depth + 1);
        } else entries.put(key, hashSiteFile(root, child, limits.bytes(), total));
      }
    }
  }

  private static String relative(Path root, Path dir) {
    String name = root.relativize(dir).toString();
    return name.isEmpty() ? "the top of the site" : name + "/";
  }

  // Streamed, so a large receipt request costs no more memory than a small one.
  private static byte[] hashSiteFile(Path root, Path file, long limit, long[] total)
      throws IOException, ReviewException {
    if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
      throw new ReviewException(Failure.UNAVAILABLE);
    String tooLarge =
        "The files to check hold more than "
            + (limit % (1L << 30) == 0 ? limit / (1L << 30) + " GB" : limit / (1L << 20) + " MB")
            + ". Studio stopped at "
            + root.relativize(file)
            + ".";
    if (Files.size(file) > limit - total[0]) throw new ReviewException(Failure.LIMIT, tooLarge);
    MessageDigest digest = digest();
    try (var input =
        Files.newInputStream(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
      byte[] buffer = new byte[64 * 1024];
      for (int n; (n = input.read(buffer)) != -1; ) {
        total[0] += n;
        // The file may grow while it is read.
        if (total[0] > limit) throw new ReviewException(Failure.LIMIT, tooLarge);
        digest.update(buffer, 0, n);
      }
    }
    return digest.digest();
  }

  private static byte[] read(Path file, int limit, String tooLarge)
      throws IOException, ReviewException {
    if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
      throw new ReviewException(Failure.UNAVAILABLE);
    if (Files.size(file) > limit) throw new ReviewException(Failure.LIMIT, tooLarge);
    try (var input =
        Files.newInputStream(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
      byte[] bytes = input.readNBytes(limit + 1);
      if (bytes.length > limit) throw new ReviewException(Failure.LIMIT, tooLarge);
      return bytes;
    }
  }

  private static MessageDigest digest() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException e) {
      throw new AssertionError(e);
    }
  }

  private static byte[] hash(byte[] bytes) {
    return digest().digest(bytes);
  }
}
