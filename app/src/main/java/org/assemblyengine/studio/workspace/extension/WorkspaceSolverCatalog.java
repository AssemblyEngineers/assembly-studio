package org.assemblyengine.studio.workspace.extension;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletionException;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.diagnostics.StudioDiagnostics;
import org.assemblyengine.studio.diagnostics.TraceOnly;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.serve.JobClient;
import org.assemblyengine.studio.serve.JobClient.Solver;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.ServeError;
import org.jspecify.annotations.Nullable;

/// Owns the job catalog for one workspace. A result can establish ownership only on the connection
/// that supplied it. The previous result can still reserve toolbar space.
///
/// The solvers are those of the components the site uses, and `uses` can change while a connection
/// stays open, so the engine is asked again after each design check. The connection's last answer
/// stands until the next one arrives.
public final class WorkspaceSolverCatalog implements AutoCloseable {
  private record Request(long connection, long revision) {}

  private record Catalog(long connection, List<Solver> options) {}

  private final LanguageServer language;
  private final JobClient jobs;
  private final Runnable changed;
  private @Nullable Request request;
  private @Nullable Catalog catalog;
  private boolean failed;
  private boolean closed;

  public WorkspaceSolverCatalog(LanguageServer language, Runnable changed) {
    this.language = language;
    jobs = new JobClient(ServeChannel.over(language));
    this.changed = changed;
  }

  public void refresh() {
    if (closed || !ready()) return;
    // The transport is ready before a catalog request can use the design binding.
    if (language.checkingDesign() || language.elementsSnapshot().isEmpty()) return;
    var next = new Request(language.connectionGeneration(), language.elementsRevision());
    if (next.equals(request)) return;
    request = next;
    failed = false;
    jobs.onConnection(next.connection())
        .list()
        .whenComplete(
            (result, failure) -> SwingUtilities.invokeLater(() -> finish(next, result, failure)));
  }

  private void finish(
      Request completed, @Nullable List<Solver> result, @Nullable Throwable failure) {
    if (closed
        || !completed.equals(request)
        || completed.connection() != language.connectionGeneration()) return;
    if (failure == null) {
      catalog = new Catalog(completed.connection(), Objects.requireNonNull(result));
    } else {
      var cause =
          failure instanceof CompletionException wrapped && wrapped.getCause() != null
              ? wrapped.getCause()
              : failure;
      // A new check can start between the binding read and the request. Its next revision may
      // retry.
      failed = !(cause instanceof ServeError.ContentModified);
      if (failed) StudioDiagnostics.warn("Solve options could not load", TraceOnly.of(cause));
    }
    changed.run();
  }

  /// An empty list is a complete result. Null means there is no usable catalog for this connection.
  public @Nullable List<Solver> current() {
    return !closed
            && catalog != null
            && ready()
            && catalog.connection() == language.connectionGeneration()
        ? catalog.options()
        : null;
  }

  public @Nullable List<Solver> lastKnown() {
    return catalog == null ? null : catalog.options();
  }

  public boolean failed() {
    return failed && request != null && request.connection() == language.connectionGeneration();
  }

  private boolean ready() {
    var state = language.state();
    return state == LanguageServer.State.READY || state == LanguageServer.State.PAUSED;
  }

  @Override
  public void close() {
    closed = true;
  }
}
