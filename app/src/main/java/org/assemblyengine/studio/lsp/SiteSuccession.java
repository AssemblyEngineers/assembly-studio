package org.assemblyengine.studio.lsp;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.assemblyengine.studio.diagnostics.StudioDiagnostics;
import org.assemblyengine.studio.lifecycle.ChildProcesses;
import org.jspecify.annotations.Nullable;

/// The engine processes of each site, by its real path, that are starting, running or not yet
/// ended, across every server in the JVM.
///
/// `ae serve` writes the site's scene tiles and cells files from processes of its own. A process
/// for a site starts only once every earlier one of that site that was closed or replaced, and all
/// their descendants, have ended, or been killed after the polite shutdown's bound. So two
/// processes Studio started never write one site's files together. A process still in use by
/// another server, such as a second window on the site, is not waited for.
final class SiteSuccession {
  /// One connection's process, as succession sees it.
  interface Member {
    /// Whether the connection was closed or replaced.
    boolean closing();

    /// Completes once the process and its descendants have ended, or at once if none started.
    CompletableFuture<Void> ended();

    /// The process, or null before it started.
    @Nullable Process process();
  }

  /// How long a closed process may take to end before the next one of its site kills it: the polite
  /// shutdown's deadline, after which the server kills it anyway, and time for that kill.
  private static final Duration WAIT = Duration.ofSeconds(3);

  /// How long the next process then waits for the tree it killed.
  private static final Duration KILL_WAIT = Duration.ofSeconds(1);

  private final ConcurrentHashMap<Path, Set<Member>> sites = new ConcurrentHashMap<>();

  /// Counts `next` among the processes of `site` until it has ended, and returns the site's
  /// processes that were closed or replaced and have not ended yet.
  List<Member> enter(Path site, Member next) {
    sites.compute(
        site,
        (key, members) -> {
          var set = members != null ? members : ConcurrentHashMap.<Member>newKeySet();
          set.add(next);
          return set;
        });
    next.ended()
        .whenComplete((ignored, failure) ->
            sites.computeIfPresent(
                site,
                (key, members) -> {
                  members.remove(next);
                  return members.isEmpty() ? null : members;
                }));
    return sites.getOrDefault(site, Set.of()).stream()
        .filter(other -> other != next && other.closing())
        .filter(other -> !other.ended().isDone())
        .toList();
  }

  /// Waits for `earlier`, which [#enter] returned for the connection `epoch`. One that outlasts the
  /// bound of its polite shutdown is killed with its descendants.
  void awaitPredecessors(List<Member> earlier, long epoch) {
    StudioDiagnostics.record(
        "engine waits for closed engines generation=" + epoch + " count=" + earlier.size());
    if (awaitEnded(earlier, WAIT)) return;
    for (var other : earlier) {
      var p = other.process();
      if (p != null && !other.ended().isDone()) ChildProcesses.shared().killAsync(p);
    }
    if (!awaitEnded(earlier, KILL_WAIT))
      StudioDiagnostics.record("engine closed engine did not end generation=" + epoch);
  }

  /// Waits up to `time` for every process closed or replaced, and their descendants, to end, and
  /// returns whether they all did.
  boolean awaitClosed(Duration time) {
    var closed =
        sites.values().stream()
            .flatMap(Set::stream)
            .filter(member -> member.closing() && !member.ended().isDone())
            .toList();
    return awaitEnded(closed, time);
  }

  /// A completed future can still be in the map while its cleanup callback is running. Wait for
  /// this root's unfinished writers, not the cleanup or any other root.
  boolean awaitSite(Path site, Duration time) {
    var pending =
        sites.getOrDefault(site, Set.of()).stream()
            .filter(member -> !member.ended().isDone())
            .toList();
    return awaitEnded(pending, time)
        && sites.getOrDefault(site, Set.of()).stream().allMatch(member -> member.ended().isDone());
  }

  /// Whether any process of `site` is still counted.
  boolean holds(Path site) {
    return sites.containsKey(site);
  }

  private static boolean awaitEnded(Collection<Member> members, Duration time) {
    try {
      CompletableFuture.allOf(members.stream().map(Member::ended).toArray(CompletableFuture[]::new))
          .get(time.toNanos(), TimeUnit.NANOSECONDS);
      return true;
    } catch (TimeoutException late) {
      return false;
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      return false;
    } catch (ExecutionException unreachable) {
      return true;
    }
  }
}
