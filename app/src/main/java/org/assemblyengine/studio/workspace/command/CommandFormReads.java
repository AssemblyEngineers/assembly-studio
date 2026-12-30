package org.assemblyengine.studio.workspace.command;

import java.nio.file.Path;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.workspace.site.SiteMemory;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.assemblyengine.studio.workspace.site.WorkspaceProblems;
import org.jspecify.annotations.Nullable;

/// One read at a time for this site. A watcher can queue newer picker data while a read is in
/// flight. Only a new request for the same form or closing it can supersede an explicit handoff.
public final class CommandFormReads implements AutoCloseable {
  private record Delivery(
      @Nullable CommandTarget target, Consumer<CommandForm.Selection> use, boolean refresh) {}

  private final Function<Set<CommandForm>, Callable<CommandDefaults>> snapshot;
  private final BiConsumer<Throwable, Runnable> failed;
  private final LatestRead read = new LatestRead();
  private final EnumMap<CommandForm, Delivery> pending = new EnumMap<>(CommandForm.class);
  private long retryVersion;
  private boolean publishing;
  private boolean closed;

  CommandFormReads(
      Function<Set<CommandForm>, Callable<CommandDefaults>> snapshot,
      BiConsumer<Throwable, Runnable> failed) {
    this.snapshot = snapshot;
    this.failed = failed;
  }

  /// Reads the site's saved files for its forms. What a read uses is captured on the event thread
  /// before the read starts.
  ///
  /// @param memory the site's remembered state, or null for a site that keeps none
  /// @param readsArchive whether Render reads the scene archive itself, since no live scene shares
  ///   its choice, which can change while a read waits
  public static CommandFormReads forSite(
      DemoSite site,
      @Nullable StudioPreferences preferences,
      @Nullable SiteMemory memory,
      boolean readsArchive,
      WorkspaceProblems problems) {
    return new CommandFormReads(
        forms -> {
          var accepted = site.lsp().context().orElse(null);
          var state = memory == null ? null : memory.state();
          boolean archive = readsArchive && forms.contains(CommandForm.RENDER);
          return () ->
              CommandDefaults.load(
                  new SiteScope(site), preferences, accepted, state, forms, archive);
        },
        (failure, retry) ->
            problems.report(
                "stored-files",
                site.world().isPresent() ? "Read saved world files" : "Read saved site files",
                "Studio couldn’t read saved files for " + site.name() + ".",
                failure,
                retry));
  }

  public void request(
      CommandForm form, @Nullable CommandTarget target, Consumer<CommandForm.Selection> use) {
    if (closed) return;
    pending.put(form, new Delivery(target, use, false));
    retryVersion++;
    start();
  }

  /// A refresh must not replace a pending request to open a particular plan or receipt.
  public void refresh(Map<CommandForm, Consumer<CommandDefaults>> updates) {
    if (closed) return;
    updates.forEach((form, update) -> {
      var waiting = pending.get(form);
      if (waiting == null || waiting.refresh())
        pending.put(
            form, new Delivery(null, selection -> update.accept(selection.choices()), true));
    });
    start();
  }

  /// If the watcher has seen a change to the target, an older read may have already finished
  /// checking it. Queue a fresh read without interrupting the one in flight. Unknown changes still
  /// refresh the pickers, and explicit targets are checked at the end of each read.
  public void artifactsChanged(@Nullable List<Path> paths) {
    if (closed || paths == null) return;
    pending.replaceAll((form, delivery) ->
        delivery.target() != null
                && paths.stream().anyMatch(path -> delivery.target().affectedBy(form, path))
            ? new Delivery(delivery.target(), delivery.use(), false)
            : delivery);
  }

  public void cancel(CommandForm form) {
    pending.remove(form);
    retryVersion++;
  }

  private void start() {
    if (closed || publishing || read.pending() || pending.isEmpty()) return;
    retryVersion++;
    var batch = new EnumMap<>(pending);
    // A refresh of a form that lists saved renders must not expand a request to check a receipt.
    if (batch.values().stream().anyMatch(delivery -> !delivery.refresh()))
      batch.values().removeIf(Delivery::refresh);
    var load = snapshot.apply(Set.copyOf(batch.keySet()));
    read.start(
        () -> readBatch(load.call(), batch),
        selections -> finish(() -> publish(batch, selections)),
        error -> finish(() -> reportFailure(batch, error)));
  }

  private static Map<CommandForm, CommandForm.Selection> readBatch(
      CommandDefaults choices, Map<CommandForm, Delivery> batch) {
    var selections = new EnumMap<CommandForm, CommandForm.Selection>(CommandForm.class);
    batch.forEach(
        (form, delivery) -> selections.put(form, form.readTarget(delivery.target(), choices)));
    return selections;
  }

  private void publish(
      Map<CommandForm, Delivery> batch, Map<CommandForm, CommandForm.Selection> selections) {
    // Showing a dialog can reenter the event loop and replace or close the next dialog.
    batch.forEach((form, delivery) -> {
      if (take(form, delivery)) delivery.use().accept(selections.get(form));
    });
  }

  private boolean take(CommandForm form, Delivery delivery) {
    if (pending.get(form) != delivery) return false;
    pending.remove(form);
    return true;
  }

  private void finish(Runnable deliver) {
    publishing = true;
    try {
      deliver.run();
    } finally {
      publishing = false;
      start();
    }
  }

  private void reportFailure(Map<CommandForm, Delivery> batch, Throwable error) {
    var retry = new EnumMap<CommandForm, Delivery>(CommandForm.class);
    batch.forEach((form, delivery) -> {
      if (take(form, delivery)) retry.put(form, delivery);
    });
    if (retry.isEmpty()) return;
    // A later scan is not permission to resume a failed request, which may include Save and plan.
    long version = retryVersion;
    failed.accept(
        error,
        () -> {
          if (closed || retryVersion != version) return;
          retryVersion++;
          retry.forEach(pending::putIfAbsent);
          start();
        });
  }

  @Override
  public void close() {
    closed = true;
    pending.clear();
    read.close();
  }
}
