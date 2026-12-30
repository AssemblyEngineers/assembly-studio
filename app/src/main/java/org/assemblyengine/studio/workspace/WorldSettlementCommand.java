package org.assemblyengine.studio.workspace;

import java.io.IOException;
import java.nio.file.Path;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.artifacts.WorldInspection.World;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.WorldSettlement;
import org.assemblyengine.studio.workspace.command.LocalCommandPanel;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.site.CommandBindings;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.jspecify.annotations.Nullable;

/// The window owns the notice, including while offline. The site command lease owns the process.
/// Only the event thread changes the displayed inspection or offers a confirmation.
final class WorldSettlementCommand {
  private final Supplier<@Nullable World> session;
  private final WorkspaceEngine engines;
  private final Supplier<@Nullable Path> servers;
  private final LocalCommandRuns runs;
  private final BooleanSupplier closed;
  private final Predicate<String> confirm;
  private final Consumer<String> message;
  private final Runnable changed;
  private @Nullable World lastSession;
  private @Nullable World current;
  private @Nullable Target active;
  private LocalCommandRuns.@Nullable Entry running;

  WorldSettlementCommand(
      SiteScope scope,
      Supplier<@Nullable World> session,
      WorkspaceEngine engines,
      Supplier<@Nullable Path> servers,
      LocalCommandRuns runs,
      BooleanSupplier closed,
      Predicate<String> confirm,
      Consumer<String> message,
      Runnable changed) {
    current = scope.inspection();
    this.session = session;
    this.engines = engines;
    this.servers = servers;
    this.runs = runs;
    this.closed = closed;
    this.confirm = confirm;
    this.message = message;
    this.changed = changed;
  }

  void bind(CommandBindings commands) {
    commands.bind("server.settle", this::open, this::unavailableReason);
  }

  /// A live session can outlast a settlement. Only a new handshake supersedes our later read.
  private @Nullable World world() {
    var latest = session.get();
    if (latest != null && latest != lastSession && current != null && current.sameScope(latest)) {
      lastSession = latest;
      current = latest;
    }
    return current;
  }

  @Nullable String reason() {
    var world = world();
    if (world == null) return null;
    if (active != null) return "Wait for the world settlement to finish.";
    return SiteScope.settlementReason(world);
  }

  private @Nullable String unavailableReason() {
    var world = world();
    if (world == null) return "Open a world with pending work first.";
    if (active != null) return "Wait for the world settlement to finish.";
    if (world.pending() == null) return "This world has no pending work.";
    if (engines.current().isEmpty()) return "Choose an engine first.";
    if (servers.get() == null) return "Choose a servers file first.";
    if (runs.blocked(world.format().root())) return "Wait for the site command to finish.";
    return null;
  }

  private record Target(World world, Engine engine, Path config) {}

  private void open() {
    var world = world();
    var engine = engines.current().orElse(null);
    var config = servers.get();
    if (world == null
        || world.pending() == null
        || engine == null
        || config == null
        || active != null) return;
    var target = new Target(world, engine, config);
    active = target;
    message.accept("Preparing world settlement for review.");
    changed.run();
    Thread.startVirtualThread(() -> prepare(target));
  }

  private void prepare(Target target) {
    try {
      var review = new WorldSettlement(target.engine(), target.world(), target.config());
      SwingUtilities.invokeLater(() -> offer(target, review));
    } catch (IOException | SecurityException | IllegalArgumentException failure) {
      inspect(target, "Couldn’t prepare settlement. " + failure.getMessage());
    }
  }

  private boolean matches(Target target) {
    return target.world() == world()
        && engines.current().filter(target.engine()::equals).isPresent()
        && target.config().equals(servers.get())
        && !runs.blocked(target.world().format().root());
  }

  private void offer(Target target, WorldSettlement review) {
    if (closed.getAsBoolean()) return;
    var invocation = review.invocation();
    // The modal dialog can deliver a new handshake or a different servers selection.
    if (!matches(target)) {
      finish(target, null, "The world or command changed. Review settlement again.");
      return;
    }
    if (!confirm.test(review.effect() + "\n\n" + invocation.preview())) {
      finish(target, null, "World settlement cancelled.");
      return;
    }
    if (!closed.getAsBoolean() && matches(target)) submit(target, review);
    else finish(target, null, "The world or command changed. Review settlement again.");
  }

  private void submit(Target target, WorldSettlement review) {
    LocalCommandRuns.Entry entry;
    try {
      entry =
          runs.submit(
              "worldSettlement",
              review.invocation(),
              new LocalCommandPanel.Run() {
                @Override
                public CommandReport run(Invocation confirmed) {
                  return review.run(confirmed);
                }

                @Override
                public void cancel() {
                  review.cancel();
                }
              },
              120_000);
    } catch (IllegalStateException refused) {
      finish(target, null, "Couldn’t start settlement. " + refused.getMessage());
      return;
    }
    entry.openInRun();
    message.accept("Settling world.");
    running = entry;
    Runnable listener =
        new Runnable() {
          @Override
          public void run() {
            SwingUtilities.invokeLater(() -> completed(target, entry, this));
          }
        };
    entry.subscribe(listener);
    // A fast refusal may already have reached history before we subscribed.
    if (!entry.running()) listener.run();
  }

  private void completed(Target target, LocalCommandRuns.Entry entry, Runnable listener) {
    if (entry.running()) return;
    if (closed.getAsBoolean() || !entry.processTerminationUnconfirmed())
      entry.unsubscribe(listener);
    if (closed.getAsBoolean() || running != entry) return;
    var report = entry.report();
    if (report == null) return;
    if (entry.processTerminationUnconfirmed()) {
      message.accept(report.summary() + " The command may still be running.");
      return;
    }
    running = null;
    if (report.observation() instanceof CommandReport.Settled settled && entry.succeeded()) {
      finish(target, settled.world(), report.headline());
    } else {
      Thread.startVirtualThread(() -> inspect(target, report.summary()));
    }
  }

  private void inspect(Target target, String summary) {
    try {
      var inspected = WorldSettlement.inspectAgain(target.engine(), target.world());
      SwingUtilities.invokeLater(() -> finish(target, inspected, summary));
    } catch (IOException | SecurityException | IllegalArgumentException failure) {
      SwingUtilities.invokeLater(() ->
          finish(target, null, summary + " Couldn’t refresh the world. " + failure.getMessage()));
    }
  }

  private void finish(Target target, @Nullable World inspected, String summary) {
    if (closed.getAsBoolean() || active != target) return;
    if (inspected != null && target.world() == world()) current = inspected;
    active = null;
    changed.run();
    var pending = reason();
    message.accept(pending == null ? summary : summary + " " + pending);
  }
}
