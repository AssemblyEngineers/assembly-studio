package org.assemblyengine.studio.cli;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.assemblyengine.studio.artifacts.ConversionPreview;
import org.assemblyengine.studio.artifacts.ConversionPreview.Finding;
import org.assemblyengine.studio.artifacts.ConversionPreview.Operation;
import org.assemblyengine.studio.artifacts.RecordLimits;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.assemblyengine.studio.contracts.SiteFile.FolderIdentity;
import org.jspecify.annotations.Nullable;

/// Run off the event thread with the same mutation owner and preferences as the open session. A
/// review holds the root reservation and keeps Studio's writers stopped until closed.
public final class WorldConversion {
  /// The assembly is absent only for the original site. Checkpoints and window state must carry
  /// this identity when saved and match it when restored, including after a restart.
  public record Layout(Path root, String world, @Nullable String assembly) {}

  public interface Session {
    /// Stop admission, close editors and workers, and wait for this client's serve to exit. Throw
    /// if any writer may still be running. Keep admission closed through reopening.
    void closeAndWait(Path root) throws IOException;

    /// Check other clients and external records, including pending work outside the Engine tree.
    List<Finding> refusals(Path root) throws IOException;

    /// Reopen only the inspected layout, with its own saved state. An interrupted or invalid root
    /// stays closed. Never transfer paths from the previous layout.
    void reopen(Layout layout, WorldInspection.Result inspection) throws IOException;
  }

  public record Outcome(Optional<ConversionPreview.Report> report, List<Finding> refusals) {}

  private final Engine engine;
  private final Path root;
  private final FolderIdentity folder;
  private final MutationRuns mutations;
  private final Session session;
  private boolean terminationUnconfirmed;

  public WorldConversion(Engine engine, Path root, MutationRuns mutations, Session session)
      throws IOException {
    this.engine = Objects.requireNonNull(engine);
    this.mutations = Objects.requireNonNull(mutations);
    this.session = Objects.requireNonNull(session);
    var identity = FolderIdentity.of(root);
    if (identity == null || !identity.real().equals(root) || root.getParent() == null)
      throw new IOException("Select the canonical world or site root: " + root);
    this.folder = identity;
    this.root = root;
  }

  public Review convert(String assembly) throws IOException {
    WorldFormat.checkAssemblyName(assembly);
    return prepare(Operation.CONVERT, assembly);
  }

  public Review undo() throws IOException {
    return prepare(Operation.UNDO, null);
  }

  /// Opening may read an undo preview but must never reserve a writer, close a session or authorize
  /// a conversion. The result only decides whether to show an informational message.
  public static boolean undoAvailableOnOpen(Engine engine, WorldInspection.World world) {
    if (!world.format().converted() || world.pending() != null) return false;
    var runner = new ProcessRunner(RecordLimits.DEFAULT.outputBytes());
    var task = new FutureTask<>(() -> readUndoAvailability(engine, world, runner));
    Thread.ofVirtual().start(task);
    try {
      return task.get(3, TimeUnit.SECONDS);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
    } catch (ExecutionException | TimeoutException unavailable) {
      // A missing or late preview must not prevent opening the world.
    }
    task.cancel(true);
    Thread.ofVirtual().start(runner::cancel);
    return false;
  }

  private static boolean readUndoAvailability(
      Engine engine, WorldInspection.World world, ProcessRunner runner) throws IOException {
    var root = world.format().root();
    var command =
        new Invocation(
            engine.executable(),
            root,
            List.of("world", "undo-conversion", "--preview", "--json"),
            engine);
    var result = runner.scoped(command, world, null);
    if (!(result instanceof ProcessRunner.Completed completed)
        || !completed.stderr().isEmpty()
        || !completed.lifecycle().terminationConfirmed()) return false;
    var preview =
        ConversionPreview.read(
            completed.stdout(), 0, root, Operation.UNDO, world.assembly().name());
    world.checkCurrent();
    return preview.refusals().isEmpty()
        && world.format().world().equals(preview.world())
        && world.assembly().dimension().equals(preview.dimension())
        && preview.freeBytes() != null
        && (preview.archiveBytes() == null || preview.freeBytes() >= preview.archiveBytes());
  }

  public Review recover() throws IOException {
    return prepare(null, null);
  }

  private Review prepare(@Nullable Operation operation, @Nullable String assembly)
      throws IOException {
    var lease = mutations.ownership().acquire(root);
    if (lease == null) throw new IOException("Another command owns " + root);
    try {
      checkRoot();
      session.closeAndWait(root);
    } catch (IOException | RuntimeException failure) {
      // The caller may still own a running writer. Only a confirmed shutdown permits reopening.
      lease.release();
      throw failure;
    }
    try {
      var inspection = inspect();
      if (operation == null
          && inspection instanceof WorldInspection.Interrupted interrupted
          && NewerWorld.at(root)) {
        return new Review(
            lease,
            interrupted,
            null,
            null,
            new Command(List.of("world", "recover")),
            refusals(null));
      }
      if (operation == Operation.CONVERT
          && inspection instanceof WorldInspection.Convertible site) {
        var selected = Objects.requireNonNull(assembly);
        return preview(
            lease, site, operation, selected, List.of("world", "convert", "--assembly", selected));
      }
      if (operation == Operation.UNDO && inspection instanceof WorldInspection.World world) {
        requireSettled(world);
        return preview(
            lease, world, operation, world.assembly().name(), List.of("world", "undo-conversion"));
      }
      throw new IOException("The selected root does not support this operation: " + root);
    } catch (IOException | RuntimeException failure) {
      try {
        finish(lease);
      } catch (IOException | RuntimeException reopenFailure) {
        failure.addSuppressed(reopenFailure);
      }
      throw failure;
    }
  }

  private static void requireSettled(WorldInspection.World world) throws IOException {
    var pending = world.pending();
    if (pending != null)
      throw new IOException(
          "Settle " + pending.path() + " with " + pending.settlement() + " before undo.");
  }

  private Review preview(
      SiteCommandOwnership.Lease lease,
      WorldInspection.Result inspection,
      Operation operation,
      String assembly,
      List<String> arguments)
      throws IOException {
    var command = new Command(arguments, "--preview");
    var preview = read(command, operation, assembly, inspection);
    return new Review(
        lease,
        inspection,
        preview,
        command,
        new Command(arguments, "--confirm", preview.fingerprint()),
        refusals(preview));
  }

  private ConversionPreview read(
      Command command, Operation operation, String assembly, WorldInspection.Result inspection)
      throws IOException {
    var reply = command.run();
    try {
      var preview = ConversionPreview.read(reply.stdout(), reply.exit(), root, operation, assembly);
      if (preview.refusals().isEmpty()) {
        if (inspection instanceof WorldInspection.Convertible site
            && !site.name().equals(preview.world()))
          throw new IOException("The site name changed: " + root);
        if (inspection instanceof WorldInspection.World world
            && (!world.format().world().equals(preview.world())
                || !world.assembly().dimension().equals(preview.dimension())))
          throw new IOException("The world identity changed: " + root);
      }
      return preview;
    } catch (IllegalArgumentException invalid) {
      throw new IOException("Invalid preview from " + command.invocation().preview(), invalid);
    }
  }

  private List<Finding> refusals(@Nullable ConversionPreview preview) throws IOException {
    var findings = new ArrayList<>(session.refusals(root));
    if (preview != null) {
      findings.addAll(preview.refusals());
      var free = preview.freeBytes();
      var bytes = preview.archiveBytes();
      if (free == null || bytes != null && free < bytes)
        findings.add(
            new Finding(root.toString(), "Check the available staging space before proceeding."));
    }
    try {
      if (!mutations.readRecovery(root).join().isEmpty()
          || mutations.recoverySaveFailed()
          || mutations.awaitingHandoff(root)
          || mutations.historyForCanonical(root).stream().anyMatch(WorldConversion::unfinished))
        findings.add(
            new Finding(root.toString(), "Resolve the unfinished world command in Studio first."));
    } catch (CompletionException failure) {
      throw new IOException("Could not check Studio’s recovery records.", failure);
    }
    return List.copyOf(findings);
  }

  private static boolean unfinished(MutationRuns.Run run) {
    return run.running()
        || run.ownershipUnresolved()
        || MutationRecovery.uncertain(
            run.outcome(), run.evidence().orElseGet(MutationEvidence::unavailable));
  }

  private void checkRoot() throws IOException {
    if (!folder.matches(root) || !WorldInspect.isRoot(root))
      throw new IOException("The selected root changed: " + root);
  }

  private WorldInspection.Result inspect() throws IOException {
    checkRoot();
    return new WorldInspect().readRoot(engine, root);
  }

  private void finish(SiteCommandOwnership.Lease lease) throws IOException {
    // An unresolved writer keeps the reservation. A new session could race its last writes.
    if (terminationUnconfirmed) throw new IOException("The command may still be running: " + root);
    try {
      var inspection = inspect();
      if (inspection instanceof WorldInspection.Convertible site)
        session.reopen(new Layout(root, site.name(), null), site);
      if (inspection instanceof WorldInspection.World world)
        session.reopen(new Layout(root, world.format().world(), world.assembly().name()), world);
    } finally {
      lease.release();
    }
  }

  /// Show the full preview and the effective invocation. For recovery show the interruption,
  /// including its path and reason. Closing without confirmation cancels the review.
  public final class Review implements AutoCloseable {
    private final SiteCommandOwnership.Lease lease;
    private final WorldInspection.Result inspection;
    private final @Nullable ConversionPreview preview;
    private final @Nullable Command previewCommand;
    private final Command command;
    private final List<Finding> refusals;
    private boolean closed;

    private Review(
        SiteCommandOwnership.Lease lease,
        WorldInspection.Result inspection,
        @Nullable ConversionPreview preview,
        @Nullable Command previewCommand,
        Command command,
        List<Finding> refusals) {
      this.lease = lease;
      this.inspection = inspection;
      this.preview = preview;
      this.previewCommand = previewCommand;
      this.command = command;
      this.refusals = refusals;
    }

    public WorldInspection.Result inspection() {
      return inspection;
    }

    public Optional<ConversionPreview> preview() {
      return Optional.ofNullable(preview);
    }

    public Invocation invocation() {
      return command.invocation();
    }

    public List<Finding> refusals() {
      return refusals;
    }

    /// Explicit, single-use confirmation. Recheck volatile observations without substituting a
    /// different preview. The Engine checks the full staging inventory under its operation lock.
    public synchronized Outcome confirm() throws IOException {
      if (closed) throw new IllegalStateException("This review has ended.");
      try (this) {
        if (!refusals.isEmpty()) return new Outcome(Optional.empty(), refusals);
        var current = inspect();
        String expected = "recovered";
        ConversionPreview fresh = null;
        if (inspection instanceof WorldInspection.Convertible site && current.equals(site)) {
          var assembly = Objects.requireNonNull(preview().orElseThrow().assembly());
          fresh =
              read(Objects.requireNonNull(previewCommand), Operation.CONVERT, assembly, current);
          expected = "converted";
        } else if (inspection instanceof WorldInspection.World world
            && current instanceof WorldInspection.World next
            && world.sameScope(next)) {
          requireSettled(next);
          fresh =
              read(
                  Objects.requireNonNull(previewCommand),
                  Operation.UNDO,
                  world.assembly().name(),
                  next);
          expected = "restored";
        } else if (!(inspection instanceof WorldInspection.Interrupted
            && inspection.equals(current))) {
          throw new IOException("The selected root changed. Review it again.");
        }
        var blocked = WorldConversion.this.refusals(fresh);
        if (!blocked.isEmpty()) return new Outcome(Optional.empty(), blocked);
        if (fresh != null && !fresh.fingerprint().equals(preview().orElseThrow().fingerprint()))
          throw new IOException("The preview changed. Review it again.");
        var reply = command.run();
        try {
          return new Outcome(
              Optional.of(ConversionPreview.report(reply.stdout(), reply.exit(), expected)),
              List.of());
        } catch (IllegalArgumentException invalid) {
          throw new IOException("The conversion outcome is unknown. Inspect " + root, invalid);
        }
      }
    }

    @Override
    public synchronized void close() throws IOException {
      if (closed) return;
      closed = true;
      finish(lease);
    }
  }

  private record Reply(int exit, String stdout) {}

  /// Private construction keeps this process permission specific to the reviewed operation.
  final class Command {
    private final Invocation invocation;

    private Command(List<String> arguments, String... mode) {
      var words = new ArrayList<>(arguments);
      words.addAll(List.of(mode));
      words.add("--json");
      this.invocation = new Invocation(engine.executable(), root, words, engine);
    }

    Invocation invocation() {
      return invocation;
    }

    Engine engine() {
      return engine;
    }

    void checkRoot() throws IOException {
      WorldConversion.this.checkRoot();
    }

    private Reply run() throws IOException {
      terminationUnconfirmed = true;
      var result = new ProcessRunner(RecordLimits.DEFAULT.outputBytes()).conversion(this);
      if (!result.lifecycle().terminationConfirmed()) {
        // Never reopen while a process that may still change the root is running.
        var stopped =
            result
                .lifecycle()
                .terminationConfirmation()
                .orElseThrow(() -> new IOException("The command may still be running: " + root));
        stopped.toCompletableFuture().join();
      }
      if (result.lifecycle().terminationConfirmed()) {
        terminationUnconfirmed = false;
        if (result instanceof ProcessRunner.Completed completed)
          return new Reply(0, completed.stdout());
        if (result instanceof ProcessRunner.Nonzero refused && refused.exitCode() == 1)
          return new Reply(1, refused.stdout());
      }
      throw new IOException("Could not verify the result of " + invocation.preview());
    }
  }
}
