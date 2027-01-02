package org.assemblyengine.studio.proposal;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assemblyengine.studio.proposal.SolverOffer.require;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.function.BooleanSupplier;
import org.assemblyengine.studio.artifacts.SiteWriteLock;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.cli.CheckSolve;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.contracts.WorldFolder;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.jspecify.annotations.Nullable;
import org.slf4j.LoggerFactory;

/// Store-aware jobs are never previewed by writing into the site. The journal becomes visible with
/// a single rename; its backups outlive the job and are never consumed by rollback.
public final class SolverAcceptance {
  static final Path PENDING = SiteWriteLock.PENDING;
  static final Path LOCK = SiteWriteLock.LOCK;
  private static final int MAX_FILE = 67_108_864, MAX_TOTAL = 268_435_456;
  private static final int MAX_MANIFEST = 16_777_216;
  private final StoreDisk disk;
  private final Path siteAlias;
  private final @Nullable WorldFormat world;
  private final Path pending;
  private final SiteWriteLock lock;

  public SolverAcceptance(Path site) throws IOException {
    this(site, null);
  }

  public SolverAcceptance(WorldFormat world) throws IOException {
    this(world.root(), world);
  }

  private SolverAcceptance(Path site, @Nullable WorldFormat world) throws IOException {
    this.world = world;
    pending = world == null ? PENDING : SiteWriteLock.WORLD_PENDING;
    siteAlias = site.toAbsolutePath().normalize();
    try {
      disk = new StoreDisk(siteAlias, world);
      lock = new SiteWriteLock(disk.site, world).holdingFolder();
    } catch (IOException failure) {
      throw new Refusal(
          Check.INVALID_SOURCE, new SitePath.ReadFailure(StoreDisk.ROOT, true, failure));
    }
  }

  public record Buffer(String text, @Nullable Long version) {}

  public interface Host {
    @Nullable Buffer buffer(Path design) throws IOException;

    /// Whether the results were solved from the saved files, as `ae solve --stale` solves them. An
    /// offer then has no version of a design that is open, and only its text can be compared.
    default boolean solvedSavedFiles() {
      return false;
    }

    /// A host that cannot supply its current Engine and all buffers refuses guarded offers.
    default @Nullable Invocation checkInvocation() {
      return null;
    }

    default Map<String, Buffer> openBuffers() {
      throw new IllegalStateException("Studio can’t read all open documents.");
    }

    String checkpoint() throws IOException;

    default String guardedCheckpoint() throws IOException {
      return checkpoint();
    }

    /// A world requires both sides of the acceptance in the open assembly's checkpoint store.
    default @Nullable Proposal worldProposal() {
      return null;
    }

    default void guardedCommitted() throws IOException {}

    void checkpointRolledBack(String checkpoint) throws IOException;

    /// @param accepted every offer the transaction accepted, in solve order
    void checkpointAccepted(List<SolverOffer> accepted) throws IOException;

    boolean current();
  }

  @FunctionalInterface
  interface Progress {
    void durable(String step) throws IOException;
  }

  interface Locked<T extends @Nullable Object> {
    T run() throws IOException;
  }

  private <T extends @Nullable Object> T locked(Locked<T> call) throws IOException {
    try {
      return lock.locked(call::run);
    } catch (SitePath.ReadFailure failure) {
      if (failure.siteRoot()) throw new Refusal(Check.INVALID_SOURCE, failure);
      throw new IOException(failure.getMessage() + " " + failure.permissions() + ".", failure);
    }
  }

  @FunctionalInterface
  interface Restore {
    void run() throws IOException;
  }

  @FunctionalInterface
  public interface Rollback {
    void checkpoint(String checkpoint) throws IOException;
  }

  void withRecoveredLock(Rollback rollback, Restore action) throws IOException {
    locked(() -> {
      recoverLocked(rollback);
      action.run();
      return null;
    });
  }

  void recover(Rollback rollback) throws IOException {
    WorldFolder.advising(
        WorldFolder.REOPEN,
        () -> {
          lock.checkLayout();
          if (disk.stat(pending) != null) withRecoveredLock(rollback, () -> {});
          lock.checkLayout();
          return null;
        });
  }

  <T extends @Nullable Object> T opening(Rollback rollback, SiteWriteLock.Action<T> action)
      throws IOException {
    return WorldFolder.advising(
        WorldFolder.REOPEN,
        () ->
            lock.opening(() -> {
              if (lock.reconciling()) recoverLocked(rollback);
              else if (disk.stat(pending) != null)
                throw new IOException("The solver acceptance lock is missing for " + pending + ".");
              return action.run();
            }));
  }

  enum Check {
    PENDING_JOURNAL("Studio couldn’t finish restoring the earlier solve."),
    UNSUPPORTED("Studio can’t save these changes together."),
    RETIRED("This solve is no longer open for review."),
    INVALID_SOURCE("A file or folder is not where the solve expected it."),
    VERSION_MODIFIED("The design file was opened, closed or edited after the solve."),
    DESIGN_MODIFIED("The saved design file changed."),
    BUFFER_MODIFIED("The open design differs from the saved file. Save your changes."),
    DESTINATION_MODIFIED("The earlier result was added, removed or changed."),
    STORE_MODIFIED("The solver’s saved files changed or could not be read."),
    GUARD_MISMATCH("The saved files and the solve result came from different designs or solves."),
    STAGED_MODIFIED("A proposed file is missing or changed."),
    CONFLICT("The site changed since the result was made.");

    private final String reason;

    Check(String reason) {
      this.reason = reason;
    }

    void require(boolean ok) throws Refusal {
      if (!ok) throw new Refusal(this, null);
    }

    void checking(Restore guard) throws IOException {
      checking(() -> {
        guard.run();
        return null;
      });
    }

    <T extends @Nullable Object> T checking(Locked<T> read) throws IOException {
      try {
        return read.run();
      } catch (Refusal failure) {
        throw failure;
      } catch (IOException failure) {
        throw new Refusal(this, failure);
      }
    }

    <T extends @Nullable Object> T reading(Path path, boolean folder, Locked<T> read)
        throws IOException {
      try {
        return read.run();
      } catch (Refusal failure) {
        throw failure;
      } catch (SitePath.ReadFailure | SolverOffer.Invalid | StoreDisk.FileState failure) {
        throw new Refusal(this, failure);
      } catch (IOException | DirectoryIteratorException failure) {
        throw new Refusal(this, new SitePath.ReadFailure(path, folder, failure));
      }
    }
  }

  /// A reason written for the builder as it stands, with its own next step.
  static final class Told extends IOException {
    Told(String sentence) {
      super(sentence);
    }
  }

  static final class Refusal extends IOException {
    final Check check;
    private final boolean survey;
    // The element of the offer of a review set that was refused, or null.
    private final @Nullable String element;

    Refusal(Check check, @Nullable IOException detail) {
      this(check, detail, false, null);
    }

    private Refusal(
        Check check, @Nullable IOException detail, boolean survey, @Nullable String element) {
      super(message(check, detail, survey), detail);
      this.check = check;
      this.survey = survey;
      this.element = element;
    }

    /// The same refusal in a survey's words.
    Refusal forSurvey() {
      return copy(true, element);
    }

    /// The same refusal, saying whose offer of a review set it is.
    Refusal forElement(String name) {
      return copy(survey, name);
    }

    private Refusal copy(boolean inSurvey, @Nullable String name) {
      var refused = new Refusal(check, (IOException) getCause(), inSurvey, name);
      for (var suppressed : getSuppressed()) refused.addSuppressed(suppressed);
      return refused;
    }

    private static String message(Check check, @Nullable IOException detail, boolean survey) {
      // These say what to do by themselves, and another run would not change a shape.
      if (detail instanceof SolverOffer.Unsupported || detail instanceof Told)
        return Objects.requireNonNull(detail.getMessage());
      if (detail instanceof SitePath.ReadFailure failure)
        return failure.getMessage() + " " + failure.permissions() + ", then " + again(survey) + ".";
      String message =
          detail == null
              ? reason(check, survey)
              : reason(check, survey) + " " + detail.getMessage();
      if (survey) return message.replace(" Solve again.", "") + " Run the survey again.";
      return message.contains("Solve again") ? message : message + " Solve again.";
    }

    private static String reason(Check check, boolean survey) {
      if (survey && check == Check.RETIRED) return "This survey is no longer open for review.";
      if (survey && check == Check.INVALID_SOURCE)
        return "A file or folder is not where the survey expected it.";
      return check.reason;
    }

    private static String again(boolean survey) {
      return survey ? "run the survey again" : "solve again";
    }
  }

  /// The refusal of a result whose changes Studio cannot accept, saying why. Review says it in
  /// place of its own words for a result it could not open.
  public static Optional<String> unsupportedMessage(Throwable failure) {
    if (!(failure instanceof Refusal refused)) return Optional.empty();
    var cause = refused.getCause();
    return cause instanceof SolverOffer.Unsupported || cause instanceof Told
        ? Optional.of(Objects.requireNonNull(cause.getMessage()))
        : Optional.empty();
  }

  /// The element whose offer refused a review set, when one did.
  public static Optional<String> refusedElement(Throwable failure) {
    return failure instanceof Refusal refused
        ? Optional.ofNullable(refused.element)
        : Optional.empty();
  }

  /// Whether the refused acceptance may have left files changed, which its message then names.
  public static boolean mayHaveChanged(Throwable failure) {
    return failure instanceof Refusal refused && refused.check == Check.PENDING_JOURNAL;
  }

  /// Builder-facing text for a known refusal. Technical causes belong in Details.
  public static @Nullable String refusalMessage(Throwable failure) {
    var swapped = swappedFolder(failure);
    if (!(failure instanceof Refusal refused)) return swapped;
    if (swapped != null)
      return refused.check == Check.PENDING_JOURNAL
          ? "Studio couldn’t restore the earlier solve. " + swapped + " The pending files are kept."
          : swapped;
    var unsupported = unsupportedMessage(failure);
    if (unsupported.isPresent()) return unsupported.get();
    if (refused.check == Check.PENDING_JOURNAL)
      return NewerWorld.stopped(failure)
          ? "Studio couldn’t restore the earlier solve. Its earlier text is kept in "
              + SitePath.slashed(PENDING)
              + ". "
              + NewerWorld.ADVICE
          : "Studio couldn’t restore the earlier solve. Keep the pending files, check their permissions, and reopen the site.";
    var reason = Refusal.reason(refused.check, refused.survey);
    var again = Refusal.again(refused.survey);
    if (refused.getCause() instanceof SitePath.ReadFailure read)
      return reason + " " + read.permissions() + ", then " + again + ".";
    return reason + (refused.survey ? " Run the survey again." : " Solve again.");
  }

  /// What a folder that was moved or swapped under this failure says, or null.
  private static @Nullable String swappedFolder(Throwable failure) {
    for (var cause = failure; cause != null; cause = cause.getCause())
      if (cause instanceof WorldFolder.Swapped) return cause.getMessage();
    for (var other : failure.getSuppressed()) {
      var message = swappedFolder(other);
      if (message != null) return message;
    }
    return null;
  }

  private SolverOffer bind(SolverOffer.Request request) throws IOException {
    var offer = world == null ? request.bind(siteAlias) : SolverOffer.decode(world, request);
    checkPaths(offer);
    return offer;
  }

  public SolverOffer inspect(
      SolverOffer.Request request, BooleanSupplier current, Rollback rollback) throws IOException {
    Check.PENDING_JOURNAL.checking(() -> recover(rollback));
    Check.UNSUPPORTED.checking(request::supported);
    Check.RETIRED.require(current.getAsBoolean());
    var offer = Check.INVALID_SOURCE.checking(() -> bind(request));
    lock.checkLayout();
    if (disk.stat(pending) != null)
      throw new IOException("An accept started. Review the solve again.");
    return offer;
  }

  /// A correctly named staged file can disappear. Review may show the missing size, but must not
  /// report a staged-file refusal ahead of earlier guards when the builder accepts.
  public record FileSummary(
      Path path, String change, @Nullable Long previousSize, @Nullable Long size) {
    /// What accepting does to a design file. Its size says nothing a builder can use, so it has
    /// none.
    public static final String EDITS_DESIGN = "Edits design";

    public static final String NEW_DESIGN = "New design file";

    public boolean design() {
      return change.equals(EDITS_DESIGN) || change.equals(NEW_DESIGN);
    }
  }

  /// A design file as one offer would leave it, for Review.
  ///
  /// @param before the text the offer's edit applies to, or null for a file it creates
  /// @param after the text accepting leaves, or null when the edit can't be shown because the file
  ///   no longer holds the text it was made for
  /// @param madeFor the fingerprint of the text an edit that can't be shown was made for, or null
  public record DesignText(
      Path file, @Nullable String before, @Nullable String after, @Nullable String madeFor) {
    public DesignText(Path file, @Nullable String before, @Nullable String after) {
      this(file, before, after, null);
    }

    public boolean shown() {
      return after != null;
    }

    /// Whether `text` is what an edit that can't be shown was made for.
    public boolean madeFrom(@Nullable String text) {
      return text != null
          && madeFor != null
          && StoreDisk.hash(text.getBytes(StandardCharsets.UTF_8)).equals(madeFor);
    }
  }

  /// What each offer of one review does to design files, in solve order, a later one applied to
  /// what the earlier ones leave. Nothing is written, and Accept checks every guard again.
  public List<List<DesignText>> designTexts(List<SolverOffer> offers) throws IOException {
    var proposed = new ProposedSite(disk);
    var texts = new ArrayList<List<DesignText>>();
    for (var offer : offers) texts.add(proposed.show(offer));
    return texts;
  }

  /// The text of a proposed data file, from where the job staged it. Refused once the staged file
  /// no longer holds what the offer named, so Review shows only what Accept would write.
  public String proposedText(SolverOffer.Artifact file) throws IOException {
    var bytes = disk.read(file.from(), MAX_FILE);
    var name = SitePath.slashed(file.to());
    if (!StoreDisk.hash(bytes).equals(file.fingerprint()))
      throw new IOException("The proposed " + name + " changed since the job made it.");
    return ProposedSite.decoded(name, bytes);
  }

  public List<FileSummary> preview(SolverOffer offer) throws IOException {
    var summaries = new ArrayList<FileSummary>();
    for (var file : offer.solved()) summaries.add(summary(file.file(), true));
    for (var file : offer.companions()) summaries.add(summary(file, false));
    for (var file : offer.data()) summaries.add(summary(file, false));
    if (offer.bindings() != null) summaries.add(summary(offer.bindings().file(), false));
    for (var edit : offer.edits())
      summaries.add(
          new FileSummary(
              edit.file(),
              edit.creates() ? FileSummary.NEW_DESIGN : FileSummary.EDITS_DESIGN,
              null,
              null));
    return List.copyOf(summaries);
  }

  private FileSummary summary(SolverOffer.Artifact file, boolean solved) throws IOException {
    var source = disk.size(file.from());
    var previous = disk.size(file.to());
    if (source == null) return new FileSummary(file.to(), "Missing", previous, null);
    boolean same =
        previous != null
            && previous.equals(source)
            && disk.copy(file.to(), null, MAX_FILE).digest().equals(file.fingerprint());
    // Accepting a file that is already what the site holds saves nothing, whichever file it is.
    String change =
        previous == null
            ? "New"
            : same ? "Unchanged" : solved ? "Replaces earlier result" : "Changed";
    return new FileSummary(file.to(), change, previous, source);
  }

  public SolverOffer accept(SolverOffer.Request request, Host host) throws IOException {
    return accept(request, host, step -> {});
  }

  SolverOffer accept(SolverOffer.Request request, Host host, Progress progress) throws IOException {
    return acceptAll(List.of(request), host, progress).getFirst();
  }

  /// Accepts every offer of an `ae solve --stale` review set together, or none. Each offer goes
  /// through every check in solve order before any file changes, and the first refusal refuses the
  /// whole set. One transaction and one checkpoint cover every destination, so one undo restores
  /// them all.
  ///
  /// @param requests the offers in solve order
  public List<SolverOffer> acceptSet(List<SolverOffer.Request> requests, Host host)
      throws IOException {
    require(!requests.isEmpty(), "A review set has at least one proposal.");
    return acceptAll(requests, host, step -> {});
  }

  List<SolverOffer> acceptAll(List<SolverOffer.Request> requests, Host host, Progress progress)
      throws IOException {
    return WorldFolder.advising(
        "Put the folder back and solve again.",
        () -> locked(() -> acceptLocked(requests, host, progress)));
  }

  private List<SolverOffer> acceptLocked(
      List<SolverOffer.Request> requests, Host host, Progress progress) throws IOException {
    var proposal = world == null ? null : host.worldProposal();
    if (world != null && requests.size() > 1)
      require(
          requests.stream().noneMatch(r -> r.survey() != null),
          "A survey must be reviewed on its own.");
    if (world != null) {
      require(proposal != null && proposal.covers(world), "Studio needs the assembly checkpoint.");
    }
    Rollback rollback =
        proposal == null ? host::checkpointRolledBack : proposal::checkpointRolledBack;
    Check.PENDING_JOURNAL.checking(() -> recoverLocked(rollback));
    var work = disk.temporaryDirectory();
    final List<SolverOffer> offers;
    try {
      var staging = new Staging(work);
      for (var request : requests) stage(staging, request, host, requests.size() > 1);
      offers = List.copyOf(staging.offers);
      staging.stageDesigns();
      var seal = checkConditions(requests, offers, host);
      var checkpoint =
          proposal != null
              ? proposal.checkpointBeforeGuardedSolve()
              : seal == null ? host.checkpoint() : host.guardedCheckpoint();
      try {
        finishAcceptance(
            staging, work, requests, offers, host, progress, seal, checkpoint, proposal);
      } catch (IOException | RuntimeException failed) {
        if (seal != null && disk.stat(pending) == null) rollback.checkpoint(checkpoint);
        throw failed;
      }
    } catch (IOException | RuntimeException | Error failed) {
      // The refusal is what the person needs, not a cleanup that the same cause can stop.
      try {
        disk.removeWork(work);
      } catch (IOException leftover) {
        failed.addSuppressed(leftover);
      }
      throw failed;
    }
    disk.removeWork(work);
    return offers;
  }

  private void finishAcceptance(
      Staging staging,
      Path work,
      List<SolverOffer.Request> requests,
      List<SolverOffer> offers,
      Host host,
      Progress progress,
      @Nullable GuardSeal seal,
      String checkpoint,
      @Nullable Proposal proposal)
      throws IOException {
    var journal = staging.journal(checkpoint, seal != null);
    byte[] manifest = staging.seal(journal);
    // Taking the checkpoint and syncing the staged files can outlast the design we checked.
    Check.RETIRED.require(host.current());
    recheck(requests, offers, host);
    if (proposal != null) proposal.verifySolveCheckpoint(journal.before());
    if (seal != null) seal.verify(host, List.of());
    publish(work, journal, manifest, offers, host, progress, seal, proposal);
  }

  /// Check once under the same exclusion as the initial file checks and the journal publication.
  private @Nullable GuardSeal checkConditions(
      List<SolverOffer.Request> requests, List<SolverOffer> offers, Host host) throws IOException {
    // Every request has passed supported(), which refuses a missing result.
    if (requests.stream().noneMatch(r -> Objects.requireNonNull(r.result()).guarded())) return null;
    var invocation = checkInvocation(requests, host);
    var open = openBuffers(host);
    var survey = world != null && requests.getFirst().survey() != null;
    var designs =
        survey
            ? ReviewedDesigns.survey(disk, Objects.requireNonNull(world), offers.getFirst())
            : ReviewedDesigns.capture(disk, world);
    var seal = new GuardSeal(invocation, designs.checkedBuffers(open, offers), designs, offers);
    if (world != null) recheck(requests, offers, host);
    var results = requests.stream().map(r -> Objects.requireNonNull(r.result())).toList();
    var buffers = new TreeMap<String, Object>();
    for (var entry : open.entrySet()) {
      var buffer = entry.getValue();
      if (buffer.version() == null || buffer.text() == null)
        throw new Refusal(
            Check.CONFLICT,
            new Told("Studio can’t verify the open text. Solve again. No files changed."));
      // These offers name no version of an open design. The Engine reads the same text on disk, and
      // would refuse the version of a tab as a change to the offer.
      if (host.solvedSavedFiles() && designs.saved(entry.getKey(), buffer.text())) continue;
      buffers.put(entry.getKey(), Map.of("text", buffer.text(), "version", buffer.version()));
    }
    var reason = CheckSolve.refusal(invocation, results, buffers, world);
    if (reason != null)
      throw new Refusal(
          Check.CONFLICT,
          new Told(reason + (survey ? "" : " Solve again.") + " No files changed."));
    seal.verify(host, List.of());
    recheck(requests, offers, host);
    return seal;
  }

  private Invocation checkInvocation(List<SolverOffer.Request> requests, Host host)
      throws IOException {
    var invocation = requests.getFirst().check();
    if (invocation == null
        || !invocation.directory().equals(siteAlias)
        || world != null
            && (invocation.engine() == null
                || invocation.arguments().size() < 2
                || !invocation.arguments().subList(0, 2).equals(List.of("--json", "check-solve")))
        || !invocation.equals(host.checkInvocation())
        || requests.stream().anyMatch(r -> !invocation.equals(r.check())))
      throw new Refusal(
          Check.CONFLICT,
          new Told(
              "Studio can’t verify the conditions with this engine and selection. "
                  + (requests.getFirst().survey() == null
                      ? "Solve again."
                      : "Run the survey again.")
                  + " No files changed."));
    return invocation;
  }

  /// The lock excludes other acceptances. Check the effective inputs again around the Engine call
  /// and publication, including files another editor can add outside Studio's lock.
  private record GuardSeal(
      Invocation invocation,
      Map<String, Buffer> open,
      ReviewedDesigns designs,
      List<SolverOffer> offers) {
    private boolean unchanged(Host host) throws IOException {
      return invocation.equals(host.checkInvocation())
          && open.equals(designs.checkedBuffers(openBuffers(host), offers));
    }

    void verify(Host host, List<Original> published) throws IOException {
      Check.RETIRED.require(host.current());
      Check.CONFLICT.require(unchanged(host));
      var expected = new TreeMap<>(designs.files());
      for (var entry : published) {
        expected.put(entry.path(), entry.written());
      }
      designs.verify(expected);
      Check.RETIRED.require(host.current());
      Check.CONFLICT.require(unchanged(host));
    }
  }

  private static Map<String, Buffer> openBuffers(Host host) throws IOException {
    try {
      return Map.copyOf(host.openBuffers());
    } catch (IllegalStateException unavailable) {
      throw new Refusal(
          Check.CONFLICT, new Told(unavailable.getMessage() + " Solve again. No files changed."));
    }
  }

  private void stage(Staging staging, SolverOffer.Request request, Host host, boolean set)
      throws IOException {
    try {
      staging.stage(request, host);
    } catch (Refusal refused) {
      var said = request.survey() == null ? refused : refused.forSurvey();
      throw set ? of(said, request) : said;
    }
  }

  private void recheck(List<SolverOffer.Request> requests, List<SolverOffer> offers, Host host)
      throws IOException {
    var now = new ProposedSite(disk);
    for (int i = 0; i < offers.size(); i++) {
      try {
        var offer = offers.get(i);
        now.apply(offer, host);
        if (world != null) for (var file : offer.data()) verified(file, null, MAX_FILE);
        if (offer.bindings() != null) {
          ProposedFiles.verifyBindings(disk, offer.bindings());
          for (var file : offer.solved()) verified(file.file(), null, Long.MAX_VALUE);
          for (var file : offer.companions()) verified(file, null, MAX_FILE);
        }
      } catch (Refusal refused) {
        throw offers.size() > 1 ? of(refused, requests.get(i)) : refused;
      }
    }
  }

  private static Refusal of(Refusal refused, SolverOffer.Request request) {
    var binding = request.binding();
    return binding == null ? refused : refused.forElement(binding.element());
  }

  private void publish(
      Path work,
      Journal journal,
      byte[] manifest,
      List<SolverOffer> offers,
      Host host,
      Progress progress,
      @Nullable GuardSeal seal,
      @Nullable Proposal proposal)
      throws IOException {
    boolean staged = false;
    try {
      disk.move(work, pending);
      staged = true;
      progress.durable("staged");
      if (journal.entries().getFirst().table()) checkTable(journal.entries().getFirst());
      if (seal != null) seal.verify(host, List.of());
      for (var dir : journal.dirs()) disk.mkdir(dir);
      int i = 0;
      for (var original : journal.entries()) {
        // Nothing but the transaction may have touched a file a person writes.
        if (original.table()) checkTable(original);
        else if (journal.guarded() || original.guarded())
          Check.CONFLICT.require(Objects.equals(current(original.path()), original.hash()));
        disk.move(pending.resolve("new-" + i++), original.path());
        progress.durable(original.path().toString());
      }
      progress.durable("synced");
      if (seal != null) seal.verify(host, journal.entries());
      if (proposal == null) host.checkpointAccepted(offers);
      else {
        proposal.checkpointAcceptedSolve(offers);
        proposal.verifySolveCheckpoint(journal.after());
      }
      progress.durable("checkpointed");
      disk.write(pending.resolve("commit.tmp"), StoreDisk.hash(manifest).getBytes(UTF_8));
      if (seal != null) seal.verify(host, journal.entries());
      WorldFolder.requireInPlace();
      disk.move(pending.resolve("commit.tmp"), pending.resolve("committed"));
    } catch (IOException | RuntimeException failure) {
      rollbackPublication(host, proposal, journal, staged, failure);
      throw failure;
    }
    progress.durable("committed");
    // Cleanup cannot reverse a durable commit.
    try {
      if (proposal != null) proposal.keepGuardedCheckpoint();
      else if (seal != null) host.guardedCommitted();
      retire();
    } catch (IOException cleanup) {
      LoggerFactory.getLogger(SolverAcceptance.class)
          .warn("The result is committed; its journal could not be retired.", cleanup);
    }
  }

  private @Nullable String current(Path path) throws IOException {
    return disk.stat(path) == null ? null : disk.copy(path, null, Long.MAX_VALUE).digest();
  }

  private void checkTable(Original table) throws IOException {
    if (!Objects.equals(current(table.path()), table.hash()))
      throw new Refusal(
          Check.DESTINATION_MODIFIED,
          new Told("The solution bindings at " + table.path() + " changed. Solve again."));
  }

  private void rollbackPublication(
      Host host, @Nullable Proposal proposal, Journal journal, boolean staged, Exception failure)
      throws IOException {
    try {
      Check.PENDING_JOURNAL.checking(() -> {
        // A marker whose directory sync failed is not a committed acceptance.
        disk.delete(pending.resolve("committed"), false);
        recoverLocked(
            proposal == null ? host::checkpointRolledBack : proposal::checkpointRolledBack, staged);
      });
    } catch (Refusal restoring) {
      var changed = stillChanged(journal);
      var converted = NewerWorld.stopped(failure) || NewerWorld.stopped(restoring);
      if (converted && changed.isEmpty()) {
        // Every file is as it was, so this is the conversion's refusal and nothing more.
        var untouched = new NewerWorld.Refused();
        untouched.addSuppressed(restoring);
        untouched.addSuppressed(failure);
        throw untouched;
      }
      var refused =
          changed.isEmpty()
              ? restoring
              : new Refusal(Check.PENDING_JOURNAL, new Told(partial(changed, converted)));
      if (refused != restoring) refused.addSuppressed(restoring);
      refused.addSuppressed(failure);
      throw refused;
    }
  }

  /// The files a rollback that stopped left different from what they were.
  private List<String> stillChanged(Journal journal) {
    var changed = new ArrayList<String>();
    for (var entry : journal.entries()) {
      try {
        if (!Objects.equals(current(entry.path()), entry.hash()))
          changed.add(SitePath.slashed(entry.path()));
      } catch (IOException unreadable) {
        changed.add(SitePath.slashed(entry.path()));
      }
    }
    return changed;
  }

  private String partial(List<String> changed, boolean converted) {
    return "Studio couldn’t put every file back. These are still changed: "
        + String.join(", ", changed)
        + ". Their earlier text is kept in "
        + SitePath.slashed(pending)
        + (converted
            ? ". " + NewerWorld.ADVICE
            : ". Check their permissions, then reopen the site.");
  }

  /// Private work under the site lock. Each destination has one original backup and one final
  /// write. Later offers see the store and design files left by earlier offers in solve order.
  private final class Staging {
    private final Path work;
    private final List<SolverOffer> offers = new ArrayList<>();
    private final List<Original> entries = new ArrayList<>();
    private final Set<Path> dirs = new LinkedHashSet<>();
    private final Map<Path, Path> writes = new LinkedHashMap<>();
    private final Set<Path> solvedDestinations = new HashSet<>();
    private final Map<Path, StoreSnapshot> stores = new LinkedHashMap<>();
    private final ProposedSite proposed = new ProposedSite(disk);
    private int staged;

    Staging(Path work) {
      this.work = work;
    }

    void stage(SolverOffer.Request request, Host host) throws IOException {
      Check.UNSUPPORTED.checking(request::supported);
      Check.UNSUPPORTED.checking(() -> {
        var changes = Objects.requireNonNull(request.result()).edit().orElseThrow().changes();
        if (world == null
            && changes.stream().anyMatch(WorkspaceEdit.SolutionBindings.class::isInstance))
          throw new SolverOffer.Unsupported(
              "Studio needs the open assembly to publish the solution bindings. No files changed.");
      });
      Check.RETIRED.require(host.current());
      var offer =
          Check.INVALID_SOURCE.checking(() -> {
            var bound = bind(request);
            for (var file : bound.solved())
              require(
                  solvedDestinations.add(file.file().to()),
                  "Two proposals of the set replace " + file.file().to() + ".");
            return bound;
          });
      proposed.apply(offer, host);
      if (offer.bindings() != null) stageTable(offer.bindings());
      for (var solved : offer.solved()) checkDestination(solved);
      var store = offer.store() == null ? null : storeBefore(offer, stores);
      for (var solved : offer.solved()) {
        var copy = nextCopy();
        verified(solved.file(), copy, Long.MAX_VALUE);
        writes.put(solved.file().to(), copy);
      }
      stageCompanions(offer, store);
      if (store != null) Check.STAGED_MODIFIED.checking(() -> limits(store.sizes()));
      stageData(offer);
      offers.add(offer);
    }

    private void stageTable(SolverOffer.Solved table) throws IOException {
      var file = table.file();
      var first = writes.get(file.to());
      if (first == null) {
        var original = backup(file.to());
        Check.DESTINATION_MODIFIED.require(
            Objects.equals(original.hash(), table.previousFingerprint()));
        var copy = nextCopy();
        verified(file, copy, Long.MAX_VALUE);
        writes.put(file.to(), copy);
      } else {
        var prior = Objects.requireNonNull(offers.getFirst().bindings());
        Check.CONFLICT.require(
            Objects.equals(prior.previousFingerprint(), table.previousFingerprint())
                && prior.file().fingerprint().equals(file.fingerprint()));
        verified(file, null, Long.MAX_VALUE);
      }
    }

    private void checkDestination(SolverOffer.Solved solved) throws IOException {
      var to = solved.file().to();
      Check.DESTINATION_MODIFIED.reading(
          to,
          false,
          () -> {
            var original = backup(to);
            Check.DESTINATION_MODIFIED.require(
                Objects.equals(original.hash(), solved.previousFingerprint()));
            return null;
          });
    }

    private void stageCompanions(SolverOffer offer, @Nullable StoreSnapshot store)
        throws IOException {
      for (var file : offer.companions()) {
        var copy = nextCopy();
        var size = verified(file, copy, MAX_FILE);
        // Only a solve with a store has companions, and stage() captured that store.
        var root = Objects.requireNonNull(offer.store());
        Objects.requireNonNull(store)
            .overlay(root.relativize(file.to()).toString(), size, file.fingerprint());
        if (!writes.containsKey(file.to()))
          Check.STORE_MODIFIED.reading(file.to(), false, () -> backup(file.to()));
        writes.put(file.to(), copy);
      }
    }

    private void stageData(SolverOffer offer) throws IOException {
      long total = 0;
      for (var file : offer.data()) {
        var copy = nextCopy();
        total += verified(file, copy, MAX_FILE);
        Check.STAGED_MODIFIED.require(total <= MAX_TOTAL);
        var original =
            Check.DESTINATION_MODIFIED.reading(file.to(), false, () -> backup(file.to()));
        Check.CONFLICT.require(original.hash() == null);
        writes.put(file.to(), copy);
      }
    }

    /// Design files come last, with the text the whole set leaves, so that a failure earlier in the
    /// transaction never reaches them.
    void stageDesigns() throws IOException {
      for (var path : proposed.changed()) {
        var bytes = proposed.proposed(path);
        var before = proposed.original(path);
        var original = Check.DESIGN_MODIFIED.reading(path, false, () -> backup(path));
        Check.DESIGN_MODIFIED.require(
            Objects.equals(original.hash(), before == null ? null : StoreDisk.hash(before)));
        var copy = nextCopy();
        disk.write(copy, bytes);
        if (before != null) Check.DESIGN_MODIFIED.checking(() -> disk.keepPermissions(path, copy));
        writes.put(path, copy);
      }
    }

    private Original backup(Path target) throws IOException {
      var missing = new ArrayDeque<Path>();
      for (Path parent = target.getParent();
          parent != null && disk.stat(parent) == null;
          parent = parent.getParent()) missing.push(parent);
      dirs.addAll(missing);
      var hash =
          disk.stat(target) == null
              ? null
              : disk.copy(target, work.resolve("old-" + entries.size()), Long.MAX_VALUE).digest();
      var original = new Original(target, hash, null);
      entries.add(original);
      return original;
    }

    private Path nextCopy() {
      return work.resolve("copy-" + staged++);
    }

    Journal journal(String checkpoint, boolean guarded) throws IOException {
      var roots =
          offers.stream().map(SolverOffer::store).filter(Objects::nonNull).distinct().toList();
      // Only a transaction that writes design or data files records what it writes, so an
      // ordinary solve leaves the journal it always did.
      boolean records =
          guarded || offers.stream().anyMatch(o -> !o.edits().isEmpty() || !o.data().isEmpty());
      var recorded = new ArrayList<Original>();
      for (var entry : entries)
        recorded.add(
            records
                ? new Original(
                    entry.path(),
                    entry.hash(),
                    disk.copy(
                            Objects.requireNonNull(writes.get(entry.path())), null, Long.MAX_VALUE)
                        .digest())
                : entry);
      return new Journal(
          checkpoint,
          roots,
          List.copyOf(recorded),
          List.copyOf(dirs),
          offers.size() > 1,
          guarded,
          world);
    }

    byte[] seal(Journal journal) throws IOException {
      var manifest = journal.bytes();
      require(manifest.length <= MAX_MANIFEST, "The result has too many files to accept at once.");
      // Pair each final write with its original, even if a later offer supplied the final write.
      int index = 0;
      for (var original : journal.entries())
        disk.move(
            Objects.requireNonNull(writes.get(original.path())), work.resolve("new-" + index++));
      // A superseded copy is unnamed in the journal, which would prevent recovery.
      for (int i = 0; i < staged; i++) disk.delete(work.resolve("copy-" + i), false);
      disk.write(work.resolve("manifest"), manifest);
      disk.sync(work);
      return manifest;
    }
  }

  /// Checks an offer's store fingerprint and guards, against the destination store for the first
  /// offer of its component and against what the set's earlier offers leave for a later one.
  ///
  /// @return the store as this offer leaves it, which the caller updates with its files
  private StoreSnapshot storeBefore(SolverOffer offer, Map<Path, StoreSnapshot> stores)
      throws IOException {
    var path = Objects.requireNonNull(offer.store());
    var store = stores.get(path);
    if (store == null) {
      store = Check.STORE_MODIFIED.reading(path, true, () -> capture(path));
      stores.put(path, store);
    }
    Check.STORE_MODIFIED.require(store.fingerprint().equals(offer.capture()));
    Check.GUARD_MISMATCH.require(
        Objects.requireNonNull(offer.designFingerprint()).equals(offer.storeDesignFingerprint())
            && offer
                .solved()
                .getFirst()
                .file()
                .fingerprint()
                .equals(offer.storeSolutionFingerprint()));
    return store;
  }

  private void checkPaths(SolverOffer offer) throws IOException {
    if (world != null && offer.solved().isEmpty()) {
      var proof = Path.of(".ae-world/jobs", offer.job(), "survey.json");
      require(disk.size(proof) != null, "The retained survey is missing. Run the survey again.");
      SitePath.requireSingleLink(disk.site.resolve(proof), proof);
      for (var file : offer.destinations()) world.checkAssemblyFile(file);
    }
    if (offer.bindings() != null) {
      var table = offer.bindings().file();
      SitePath.requireWritable(disk.site, table.to());
      plain(table.from());
      plain(table.to());
      var evidence = table.from().resolveSibling("evidence.json");
      require(
          disk.size(evidence) != null, "A required file is missing from the solve. Solve again.");
    }
    for (var file : offer.solved()) SitePath.requireWritable(disk.site, file.file().to());
    if (offer.design() != null) plain(offer.design());
    if (offer.store() != null) {
      SitePath.requireWritable(disk.site, offer.store());
      var root = SitePath.checkReadable(disk.site, offer.store());
      require(root == null || root.isDirectory(), "Expected a folder at " + offer.store());
    }
    for (var file : offer.solved()) {
      plain(file.file().from());
      plain(file.file().to());
    }
    for (var file : offer.companions()) {
      plain(file.from());
      plain(file.to());
    }
    for (var file : offer.data()) {
      SitePath.requireWritable(disk.site, file.to());
      plain(file.from());
      if (world != null) SitePath.requireSingleLink(disk.site.resolve(file.from()), file.from());
    }
    for (var edit : offer.edits()) {
      SitePath.requireWritable(disk.site, edit.file());
      if (!edit.creates()) plain(edit.file());
    }
  }

  private void plain(Path path) throws IOException {
    var attributes = SitePath.checkReadable(disk.site, path);
    require(
        attributes == null || attributes.isRegularFile(),
        "Expected a regular file at " + path + ". Solve again.");
  }

  private long verified(SolverOffer.Artifact artifact, @Nullable Path staged, long limit)
      throws IOException {
    var copy =
        Check.STAGED_MODIFIED.reading(
            artifact.from(), false, () -> disk.copy(artifact.from(), staged, limit));
    Check.STAGED_MODIFIED.require(copy.digest().equals(artifact.fingerprint()));
    return copy.size();
  }

  static void limits(Map<String, Long> sizes) throws IOException {
    require(
        sizes.size() <= 1024
            && sizes.values().stream().mapToLong(Long::longValue).sum() <= MAX_TOTAL,
        "The solver’s saved files exceed the store limit.");
  }

  /// Directory markers participate in the fingerprint, but not in the file count or byte budget.
  record StoreSnapshot(SortedMap<String, @Nullable String> hashes, Map<String, Long> sizes) {
    void overlay(String name, long size, String fingerprint) {
      sizes.put(name, size);
      hashes.put(name, fingerprint);
      int slash = name.indexOf('/');
      if (slash > 0) hashes.put(name.substring(0, slash + 1), null);
    }

    String fingerprint() {
      var rows =
          hashes.entrySet().stream().map(e -> Arrays.asList(e.getKey(), e.getValue())).toList();
      return StoreDisk.hash(Json.encode(rows).getBytes(UTF_8));
    }
  }

  StoreSnapshot capture(@Nullable Path root) throws IOException {
    var snapshot = new StoreSnapshot(new TreeMap<>(), new HashMap<>());
    if (root != null && disk.stat(root) != null) captureEntries(root, "", snapshot, 0);
    return snapshot;
  }

  private long captureEntries(Path directory, String prefix, StoreSnapshot snapshot, long total)
      throws IOException {
    return Check.STORE_MODIFIED.reading(
        directory, true, () -> captureDirectory(directory, prefix, snapshot, total));
  }

  private long captureDirectory(Path directory, String prefix, StoreSnapshot snapshot, long total)
      throws IOException {
    var observed = SitePath.observe(disk.site, directory);
    require(
        observed != null && observed.attributes().isDirectory(),
        "The saved folder changed: " + directory);
    try (var entries = disk.directory(directory)) {
      for (var child : entries) {
        String name = child.getFileName().toString();
        var path = directory.resolve(name);
        var attributes = disk.stat(path);
        require(attributes != null, "A saved file disappeared. Solve again: " + path);
        if (Objects.requireNonNull(attributes).isDirectory()) {
          require(
              prefix.isEmpty() && SolverOffer.ELEMENT.matcher(name).matches(),
              "Invalid folder in the solver’s saved files: " + path);
          snapshot.hashes().put(name + "/", null);
          total = captureEntries(path, name + "/", snapshot, total);
        } else {
          require(
              attributes.isRegularFile()
                  && SolverOffer.validName(name)
                  && snapshot.sizes().size() < 1024,
              "The solver’s saved files have invalid names or exceed the store limit: " + path);
          long remaining = Math.min(MAX_FILE, MAX_TOTAL - total);
          var copy =
              Check.STORE_MODIFIED.reading(path, false, () -> disk.copy(path, null, remaining));
          total += copy.size();
          snapshot.sizes().put(prefix + name, copy.size());
          snapshot.hashes().put(prefix + name, copy.digest());
        }
      }
    }
    // The require above has thrown for a folder that is not there.
    Objects.requireNonNull(observed).verify();
    return total;
  }

  /// @param hash the digest of the file before the transaction, or null when there was none
  /// @param written the digest of what the transaction writes there, or null in a journal that does
  ///   not record it
  private record Original(Path path, @Nullable String hash, @Nullable String written) {
    boolean table() {
      return path.startsWith(".ae-world/bindings");
    }

    /// A design or new data file, which recovery only restores while it holds what was written,
    /// since a person writes those too.
    boolean guarded() {
      return written != null
          && (table()
              || SolverOffer.designPath(path)
              || ProposedFiles.dataPath(SitePath.slashed(path)));
    }
  }

  /// Version 2 records one solve and its store. Version 3 records a review set: several solved
  /// files, each followed by its store files, and every store the set writes. Version 4 records a
  /// transaction that also writes design or data files, with the digest of what it writes. Version
  /// 5 protects every destination, including solved files and store entries. Version 6 binds those
  /// destinations and one table to the inspected world and assembly. Version 7 binds a world
  /// survey's ordinary design and new data files to that same scope.
  private record Journal(
      String checkpoint,
      List<Path> stores,
      List<Original> entries,
      List<Path> dirs,
      boolean set,
      boolean guarded,
      @Nullable WorldFormat world) {
    Map<String, String> before() {
      var versions = new LinkedHashMap<String, String>();
      for (var entry : entries)
        versions.put(entry.path().toString(), entry.hash() == null ? "missing" : entry.hash());
      return versions;
    }

    Map<String, String> after() {
      var versions = new LinkedHashMap<String, String>();
      for (var entry : entries)
        versions.put(entry.path().toString(), Objects.requireNonNull(entry.written()));
      return versions;
    }

    private boolean recordsWrites() {
      return entries.stream().anyMatch(e -> e.written() != null);
    }

    byte[] bytes() {
      var json = new LinkedHashMap<String, Object>();
      boolean records = recordsWrites();
      if (world != null) json.put("version", entries.getFirst().table() ? 6L : 7L);
      else json.put("version", guarded ? 5L : records ? 4L : set ? 3L : 2L);
      if (world != null) {
        json.put("world", world.world());
        json.put("assembly", world.assembly());
      }
      json.put("checkpoint", checkpoint);
      if (set || records) json.put("stores", stores.stream().map(Path::toString).toList());
      else json.put("store", stores.isEmpty() ? "" : stores.getFirst().toString());
      json.put(
          "files",
          entries.stream()
              .map(e -> {
                var row = new ArrayList<String>();
                row.add(e.path().toString());
                row.add(e.hash() == null ? "absent" : e.hash());
                if (records) row.add(e.written());
                return row;
              })
              .toList());
      json.put("directories", dirs.stream().map(Path::toString).toList());
      return Json.encode(json).getBytes(UTF_8);
    }

    static Journal parse(byte[] bytes, @Nullable WorldFormat world) throws IOException {
      try {
        Map<String, @Nullable Object> object =
            new LinkedHashMap<>(
                Json.object(Objects.requireNonNull(Json.parse(new String(bytes, UTF_8)))));
        boolean survey = world != null && Long.valueOf(7).equals(object.get("version"));
        if (world != null) {
          world.checkCurrent();
          require(
              (survey || Long.valueOf(6).equals(object.get("version")))
                  && world.world().equals(object.remove("world"))
                  && world.assembly().equals(object.remove("assembly")),
              "Invalid world journal.");
        }
        boolean guarded = world != null || Long.valueOf(5).equals(object.get("version"));
        boolean records = guarded || Long.valueOf(4).equals(object.get("version"));
        boolean set = records || Long.valueOf(3).equals(object.get("version"));
        requireShape(object, records, set);
        var checkpoint = Objects.requireNonNull((String) object.get("checkpoint"));
        require(SolverOffer.HASH.matcher(checkpoint).matches(), "Invalid checkpoint identifier.");
        var stores = readStores(object, set, world);
        var rows = Json.array(Objects.requireNonNull(object.get("files")));
        var files =
            survey
                ? JournalFiles.survey(rows, Objects.requireNonNull(world))
                : JournalFiles.read(rows, set, records, world);
        if (guarded)
          require(
              files.entries().stream().allMatch(entry -> entry.written() != null),
              "A guarded journal must identify every published file.");
        if (survey) require(stores.isEmpty(), "A survey journal cannot contain stores.");
        else files.checkDestinations(stores, set, records);
        var dirs =
            files.readDirectories(
                Json.array(Objects.requireNonNull(object.get("directories"))), stores);
        return new Journal(checkpoint, stores, files.entries(), dirs, set, guarded, world);
      } catch (RuntimeException invalid) {
        throw new IOException("Invalid solver acceptance journal.", invalid);
      }
    }

    private static void requireShape(
        Map<String, @Nullable Object> object, boolean records, boolean set) throws IOException {
      var storeKey = set ? "stores" : "store";
      require(
          (set || Long.valueOf(2).equals(object.get("version")))
              && object
                  .keySet()
                  .equals(Set.of("version", "checkpoint", storeKey, "files", "directories")),
          "Unsupported journal format.");
    }

    private static List<Path> readStores(
        Map<String, @Nullable Object> object, boolean set, @Nullable WorldFormat world)
        throws IOException {
      List<String> roots;
      if (set)
        roots =
            Json.array(Objects.requireNonNull(object.get("stores"))).stream()
                .map(String.class::cast)
                .toList();
      else {
        var root = Objects.requireNonNull((String) object.get("store"));
        roots = root.isEmpty() ? List.of() : List.of(root);
      }
      var stores = new LinkedHashSet<Path>();
      for (var root : roots) {
        require(
            Path.of(root).toString().equals(root)
                && SolverOffer.ROOT.matcher(local(Path.of(root), world)).matches(),
            "Invalid journal store.");
        require(stores.add(Path.of(root)), "Invalid journal store.");
      }
      return List.copyOf(stores);
    }
  }

  /// The solved entries name the owners whose stores recovery may touch. Collect them all before
  /// validating companions, since a later solve may share files with an earlier one.
  private static String local(Path path, @Nullable WorldFormat world) throws IOException {
    if (world == null) return path.toString();
    var assembly = Path.of(world.assembly());
    require(
        path.startsWith(assembly) && !path.equals(assembly) && path.normalize().equals(path),
        "Invalid journal destination.");
    return assembly.relativize(path).toString();
  }

  private record JournalFiles(
      List<Original> entries, Set<Path> paths, Set<String> owners, @Nullable WorldFormat world) {
    static JournalFiles read(
        List<@Nullable Object> rows, boolean set, boolean records, @Nullable WorldFormat world)
        throws IOException {
      require(
          !rows.isEmpty() && rows.size() <= (set ? 1025 * 1024 : 1025),
          "Invalid journal file count.");
      var entries = new ArrayList<Original>();
      var paths = new HashSet<Path>();
      var owners = new HashSet<String>();
      for (var row : rows) {
        var entry = readOriginal(row, paths, records);
        if (world != null && entries.isEmpty()) {
          require(
              entry.path().equals(Path.of(".ae-world/bindings", world.assembly() + ".json")),
              "Invalid journal solution bindings.");
          entries.add(entry);
          continue;
        }
        var data = SolverOffer.DATA.matcher(local(entry.path(), world));
        boolean solved = data.matches() && (entries.isEmpty() || set);
        require(records || !entries.isEmpty() || solved, "Invalid journal destination.");
        if (solved) owners.add(data.group(1));
        entries.add(entry);
      }
      require(world == null || !owners.isEmpty(), "Missing journal solve.");
      return new JournalFiles(List.copyOf(entries), paths, owners, world);
    }

    private static JournalFiles survey(List<@Nullable Object> rows, WorldFormat world)
        throws IOException {
      // The manifest byte limit bounds all entries. Only the data files have a separate count
      // limit, since a survey may edit several designs alongside its full set of data files.
      require(!rows.isEmpty(), "Invalid survey journal file count.");
      int dataFiles = 0;
      var paths = new HashSet<Path>();
      var entries = new ArrayList<Original>();
      boolean design = false;
      for (var row : rows) {
        var entry = readOriginal(row, paths, true);
        var name = local(entry.path(), world);
        if (SolverOffer.worldDesign(Path.of(name))) design = true;
        else
          require(
              !design
                  && entry.hash() == null
                  && ProposedFiles.dataPath(name)
                  && ++dataFiles <= ProposedFiles.MAX_DATA_FILES,
              "Invalid survey journal destination.");
        entries.add(entry);
      }
      return new JournalFiles(List.copyOf(entries), paths, Set.of(), world);
    }

    private static Original readOriginal(@Nullable Object row, Set<Path> paths, boolean records)
        throws IOException {
      var pair = Json.array(Objects.requireNonNull(row));
      require(pair.size() == (records ? 3 : 2), "Invalid journal entry.");
      var name = Objects.requireNonNull((String) pair.get(0));
      var path = Path.of(name);
      var hash = (String) pair.get(1);
      var written = records ? (String) pair.get(2) : null;
      boolean absent = "absent".equals(hash);
      require(
          path.toString().equals(name)
              && paths.add(path)
              && (absent || SolverOffer.HASH.matcher(Objects.requireNonNull(hash)).matches())
              && (written == null || SolverOffer.HASH.matcher(written).matches()),
          "Invalid journal backup.");
      return new Original(path, absent ? null : hash, written);
    }

    void checkDestinations(List<Path> stores, boolean set, boolean records) throws IOException {
      for (var entry : entries) {
        var path = entry.path();
        if (world != null && entry == entries.getFirst()) continue;
        var name = local(path, world);
        if (SolverOffer.DATA.matcher(name).matches() && (set || entry == entries.getFirst()))
          continue;
        if (world == null && records && entry.guarded() && !entry.table()) continue;
        if (world != null && SolverOffer.designPath(Path.of(name)) && !name.equals("assembly.ae"))
          continue;
        require(inStore(path, stores), "Invalid journal destination.");
      }
    }

    private boolean inStore(Path path, List<Path> stores) {
      for (var store : stores) {
        if (!path.startsWith(store)) continue;
        String name = store.relativize(path).toString();
        if (owners.stream().anyMatch(owner -> SolverOffer.writablePath(name, owner))) return true;
      }
      return false;
    }

    List<Path> readDirectories(List<@Nullable Object> names, List<Path> stores) throws IOException {
      var dirs = new LinkedHashSet<Path>();
      for (var name : names) {
        var dir = Path.of(Objects.requireNonNull((String) name));
        require(
            knownDirectory(dir, stores)
                && dirs.add(dir)
                && paths.stream().anyMatch(p -> p.startsWith(dir)),
            "Invalid journal directory.");
      }
      return List.copyOf(dirs);
    }

    private boolean surveyDirectory(Path dir, Path assembly) {
      return dir.startsWith(assembly)
          && !dir.equals(assembly)
          && dir.normalize().equals(dir)
          && paths.stream().anyMatch(p -> !p.equals(dir) && p.startsWith(dir));
    }

    private boolean knownDirectory(Path dir, List<Path> stores) {
      if (world != null) {
        var assembly = Path.of(world.assembly());
        if (!entries.getFirst().table()) return surveyDirectory(dir, assembly);
        if (dir.equals(Path.of(".ae-world/bindings"))
            || dir.equals(assembly.resolve("data"))
            || dir.equals(assembly.resolve("data/solved"))) return true;
        if (!dir.startsWith(assembly) || dir.equals(assembly)) return false;
      }
      return knownSolveDirectory(dir, stores);
    }

    private boolean knownSolveDirectory(Path dir, List<Path> stores) {
      if (dir.equals(Path.of("data")) || dir.equals(Path.of("data/solved"))) return true;
      if (entries.stream().anyMatch(e -> e.guarded() && e.path().startsWith(dir))) return true;
      for (var store : stores) {
        if (dir.equals(store)
            || dir.equals(store.getParent())
            || owners.stream().anyMatch(owner -> dir.equals(store.resolve(owner)))) return true;
      }
      return false;
    }
  }

  private void recoverLocked(Rollback rollback) throws IOException {
    recoverLocked(rollback, false);
  }

  private void recoverLocked(Rollback rollback, boolean staged) throws IOException {
    WorldFolder.advising(
        WorldFolder.REOPEN,
        () -> {
          recoverJournal(rollback, staged);
          return null;
        });
  }

  private void recoverJournal(Rollback rollback, boolean staged) throws IOException {
    try {
      if (disk.stat(pending) == null) {
        // A journal that was staged and is gone went with a folder that was swapped.
        if (staged) WorldFolder.requireInPlace();
        return;
      }
      var bytes = disk.read(pending.resolve("manifest"), MAX_MANIFEST);
      if (world != null) checkAssembly(bytes, world);
      var j = Journal.parse(bytes, world);
      requireJournalEntries(j);
      if (disk.stat(pending.resolve("committed")) != null) {
        require(
            new String(disk.read(pending.resolve("committed"), 128), UTF_8)
                .equals(StoreDisk.hash(bytes)),
            "Invalid commit marker.");
      } else {
        restore(j);
        rollback.checkpoint(j.checkpoint());
      }
      WorldFolder.requireInPlace();
      retire();
    } catch (Told | NewerWorld.Refused | WorldFolder.Swapped said) {
      throw said;
    } catch (IOException | RuntimeException invalid) {
      throw new IOException(
          "Studio couldn’t restore the earlier solve. "
              + "Keep the pending files and check their permissions.",
          invalid);
    }
  }

  private static void checkAssembly(byte[] bytes, WorldFormat world) throws IOException {
    var fields = Json.object(Objects.requireNonNull(Json.parse(new String(bytes, UTF_8))));
    if ((Long.valueOf(6).equals(fields.get("version"))
            || Long.valueOf(7).equals(fields.get("version")))
        && world.world().equals(fields.get("world"))
        && fields.get("assembly") instanceof String assembly
        && !world.assembly().equals(assembly)) {
      WorldFormat.read(world.root(), world.world(), assembly);
      throw new Told(
          "An accept is unfinished in assembly " + assembly + ". Open that assembly to finish it.");
    }
  }

  private void requireJournalEntries(Journal j) throws IOException {
    var allowed = new HashSet<>(Set.of("manifest", "committed", "commit.tmp", "restore"));
    for (int i = 0; i < j.entries().size(); i++) {
      allowed.add("new-" + i);
      if (j.entries().get(i).hash() != null) allowed.add("old-" + i);
    }
    try (var directory = disk.directory(pending)) {
      for (var child : directory) {
        var name = child.getFileName();
        require(
            allowed.contains(name.toString())
                && Objects.requireNonNull(disk.stat(pending.resolve(name))).isRegularFile(),
            "The journal contains an unsupported entry.");
      }
    }
  }

  /// Puts back every file the transaction wrote. A design or data file that holds something else by
  /// now was changed by someone, so it is left as it is, the journal stays with its backup, and the
  /// message says which file and where its earlier text is.
  private void restore(Journal j) throws IOException {
    // Validate every retained backup before rolling back even one destination.
    for (int i = 0; i < j.entries().size(); i++) {
      var hash = j.entries().get(i).hash();
      if (hash != null)
        require(
            disk.copy(pending.resolve("old-" + i), null, Long.MAX_VALUE).digest().equals(hash),
            "A solver acceptance backup is missing or changed.");
    }
    var foreign = new ArrayList<String>();
    for (int i = j.entries().size() - 1; i >= 0; i--) {
      var e = j.entries().get(i);
      if (j.guarded() || e.guarded()) {
        // A staged copy that is still there was never moved into place.
        if (disk.stat(pending.resolve("new-" + i)) != null) continue;
        var now = current(e.path());
        if (Objects.equals(now, e.hash())) continue;
        if (!Objects.equals(now, e.written())) {
          foreign.add(
              SitePath.slashed(e.path())
                  + (e.hash() == null
                      ? ""
                      : " (earlier text in " + SitePath.slashed(pending) + "/old-" + i + ")"));
          continue;
        }
      }
      restore(e, i);
    }
    // A folder the transaction made stays while it holds something else, and recovery still ends.
    for (var dir : j.dirs().reversed()) if (empty(dir)) disk.delete(dir, true);
    if (!foreign.isEmpty())
      throw new Told(
          "Studio stopped partway through saving, and these files changed since: "
              + String.join(", ", foreign.reversed())
              + ". Studio left them as they are. Move your copies elsewhere, put back the earlier"
              + " text where there was one, then reopen the site.");
  }

  private void restore(Original e, int i) throws IOException {
    if (e.hash() == null) {
      disk.delete(e.path(), false);
      return;
    }
    var temp = pending.resolve("restore");
    disk.delete(temp, false);
    disk.copy(pending.resolve("old-" + i), temp, Long.MAX_VALUE);
    if (e.guarded() && disk.stat(e.path()) != null) disk.keepPermissions(e.path(), temp);
    disk.move(temp, e.path());
  }

  private boolean empty(Path dir) throws IOException {
    if (disk.stat(dir) == null) return false;
    try (var entries = disk.directory(dir)) {
      return !entries.iterator().hasNext();
    }
  }

  private void retire() throws IOException {
    var done = disk.temporaryDirectory();
    disk.move(pending, done);
    disk.removeWork(done);
  }
}
