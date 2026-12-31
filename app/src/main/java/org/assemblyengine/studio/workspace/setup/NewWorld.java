package org.assemblyengine.studio.workspace.setup;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Path;
import java.util.List;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.artifacts.WorldInspection.Assembly;
import org.assemblyengine.studio.artifacts.WorldInspection.Point;
import org.assemblyengine.studio.artifacts.WorldInspection.World;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.ProcessRunner;
import org.assemblyengine.studio.cli.StreamingRunner;
import org.assemblyengine.studio.cli.WorldCreate;
import org.assemblyengine.studio.cli.WorldInspect;
import org.assemblyengine.studio.contracts.SiteFile;
import org.assemblyengine.studio.contracts.SiteFile.FolderIdentity;
import org.jspecify.annotations.Nullable;

/// A single assembly in a new folder under an existing parent. The folder name is independent of
/// the world identity. Present [#files] for confirmation before starting [#creation].
public record NewWorld(Path root, String world, Assembly assembly) {
  public NewWorld {
    Path name = root.getFileName();
    if (!root.isAbsolute()
        || !root.equals(root.normalize())
        || name == null
        || !SiteFile.validFolderName(name.toString()))
      throw new IllegalArgumentException("Choose an absolute path for a new world folder.");
    WorldFormat.newDeclaration(world, assembly.name());
  }

  /// Expected Engine output in publication order. Studio uses these bytes for review and
  /// verification.
  public record File(Path path, String text) {}

  public List<File> files() {
    return List.of(
        new File(
            root.resolve(WorldFormat.FORMAT), WorldFormat.newDeclaration(world, assembly.name())),
        new File(root.resolve(assembly.name()).resolve("assembly.ae"), assemblyHeader()),
        new File(
            root.resolve("world.ae"), "world " + world + " {\n  format = 2\n  language = 1\n}\n"));
  }

  private String assemblyHeader() {
    String min = corner(assembly.min());
    String max = corner(assembly.max());
    String bounds = "  bounds = { min = " + min + " max = " + max + " }";
    if (bounds.length() > 120)
      bounds = "  bounds = {\n    min = " + min + "\n    max = " + max + "\n  }";
    return "assembly "
        + assembly.name()
        + " {\n  dimension = \""
        + assembly.dimension()
        + "\"\n"
        + bounds
        + "\n}\n";
  }

  private static String corner(Point point) {
    return "[" + point.x() + ", " + point.y() + ", " + point.z() + "]";
  }

  public Creation creation(Engine engine) {
    return new Creation(engine, null, null);
  }

  /// Server setup reserves the empty, listed folder for ae info before its bounds are known.
  Creation inReservedFolder(
      Engine engine, FolderIdentity folder, @Nullable ProcessRunner override) {
    return new Creation(engine, folder, override);
  }

  /// Cancellation can stop inspection before it returns a reply. Any cleanup failures are attached
  /// to this exception so the caller can report paths that may still be present.
  public static final class Cancelled extends InterruptedIOException {
    private static final long serialVersionUID = 1;

    private Cancelled() {
      super("World creation cancelled.");
    }
  }

  /// Run once on a worker. Cancellation can come from the dialog thread, including during the
  /// inspection. The caller can open the returned world through the normal session handshake.
  public final class Creation {
    private final Engine engine;
    private final WorldCreate writer;
    private final @Nullable FolderIdentity reserved;
    // Each process runner is single-use. Cancellation must reach whichever read is in progress.
    private final WorldInspect probe = new WorldInspect();
    private final WorldInspect inspect = new WorldInspect();
    private boolean started;
    private boolean cancelled;
    private boolean finished;

    Creation(Engine engine, @Nullable FolderIdentity reserved, @Nullable ProcessRunner override) {
      this.engine = engine;
      this.reserved = reserved;
      writer =
          override == null
              ? new WorldCreate(engine, root, world, assembly)
              : new WorldCreate(engine, root, world, assembly, override);
    }

    public World create() throws IOException {
      return create(null);
    }

    World create(StreamingRunner.@Nullable Listener listener) throws IOException {
      synchronized (this) {
        if (started) throw new IllegalStateException("Creation already started.");
        started = true;
        checkCancelled();
      }
      var publication = new WorldFiles(root);
      try {
        probe.checkSupport(engine);
        checkCancelled();
        publication.claim(reserved);
        checkCancelled();
        publication.verify();
        writer.run(listener);
        publication.capture(files());
        checkCancelled();
        var result = inspect.read(engine, root);
        if (!(result instanceof World opened)) throw refused(result);
        if (!opened.format().root().equals(root)
            || !opened.format().world().equals(world)
            || !opened.assembly().equals(assembly)
            || opened.pending() != null)
          throw new IOException("The inspected world differs from the confirmed world: " + root);
        publication.verify();
        opened.checkCurrent();
        synchronized (this) {
          checkCancelled();
          finished = true;
        }
        return opened;
      } catch (IOException | RuntimeException failure) {
        if (failedAfterCancellation() && !(failure instanceof Cancelled)) {
          var stopped = new Cancelled();
          stopped.initCause(failure);
          publication.undo(stopped, writer.terminationConfirmed());
          throw stopped;
        }
        publication.undo(failure, writer.terminationConfirmed());
        throw failure;
      }
    }

    private synchronized boolean failedAfterCancellation() {
      finished = true;
      return cancelled;
    }

    private IOException refused(WorldInspection.Result result) {
      String reason =
          switch (result) {
            case WorldInspection.Invalid invalid -> invalid.path() + ": " + invalid.reason();
            case WorldInspection.Interrupted interrupted ->
                interrupted.path() + ": " + interrupted.reason();
            case WorldInspection.Convertible site -> site.reason();
            case WorldInspection.Newer newer -> "Unsupported format: " + newer.path();
            case World ignored -> throw new IllegalStateException();
          };
      return new IOException(root + ": " + reason);
    }

    public void cancel() {
      synchronized (this) {
        if (finished) return;
        cancelled = true;
      }
      // Stopping a process can block. Record the decision before returning to the dialog.
      Thread.ofVirtual()
          .start(() -> {
            probe.cancel();
            writer.cancel();
            inspect.cancel();
          });
    }

    private synchronized void checkCancelled() throws IOException {
      if (cancelled || Thread.currentThread().isInterrupted()) throw new Cancelled();
    }
  }
}
