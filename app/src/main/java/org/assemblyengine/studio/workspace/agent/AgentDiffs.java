package org.assemblyengine.studio.workspace.agent;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Function;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import org.assemblyengine.studio.agent.AgentLimits;
import org.assemblyengine.studio.agent.AgentToolText;
import org.assemblyengine.studio.agent.AgentToolText.Change;

/// The lines an agent's writes change, compared off the event thread.
///
/// Comparing two texts takes time that grows with them, and the agent chooses the texts. So the
/// event thread never compares: it shows the start and end of the new text at once, and a worker
/// compares each write once and hands the lines back. A write whose texts were cut at
/// [AgentLimits#DIFF_LINES] is not compared, and a comparison that is not done after
/// [AgentLimits#DIFF_MILLIS] is given up. Either way the block says so and still shows the start
/// and the end of what would be written, and a request above it can be answered throughout.
final class AgentDiffs {
  static final String TOO_LONG = "Too long to compare.";
  static final String TOO_SLOW = "Took too long to compare.";
  static final String COMPARING = "Comparing…";

  // The writes compared last, so a row and the request for it, and a request drawn again, compare
  // a write once.
  private static final int KEPT = 16;

  private final ExecutorService worker =
      Executors.newSingleThreadExecutor(task -> {
        var thread = new Thread(task, "agent-diff");
        thread.setDaemon(true);
        return thread;
      });
  private final Map<Change, String> done =
      new LinkedHashMap<>(KEPT, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Change, String> eldest) {
          return size() > KEPT;
        }
      };
  // Who is told when a write has been compared, each once however often it asks while it waits.
  private final Map<Change, Set<Runnable>> waiting = new LinkedHashMap<>();
  private final Function<Change, String> compare;
  private final int millis;

  AgentDiffs() {
    this(AgentToolText::diff, AgentLimits.DIFF_MILLIS);
  }

  /// @param compare what compares a write, which a test replaces with one that never finishes
  AgentDiffs(Function<Change, String> compare, int millis) {
    this.compare = compare;
    this.millis = millis;
  }

  /// The lines of one write as they stand now. When a comparison is still to come, `again` runs on
  /// the event thread once it is here, for the caller to ask again.
  String lines(Change change, Runnable again) {
    if (!change.comparable()) return AgentToolText.uncompared(change, TOO_LONG);
    var known = done.get(change);
    if (known != null) return known;
    var asked = waiting.get(change);
    if (asked != null) {
      asked.add(again);
      return AgentToolText.uncompared(change, COMPARING);
    }
    var callers = new LinkedHashSet<Runnable>();
    callers.add(again);
    waiting.put(change, callers);
    Future<?> task =
        worker.submit(() -> {
          String lines;
          try {
            lines = compare.apply(change);
          } catch (RuntimeException | Error failed) {
            lines = AgentToolText.uncompared(change, "Studio couldn’t compare this.");
          }
          var result = lines;
          SwingUtilities.invokeLater(() -> finish(change, result));
        });
    var limit =
        new Timer(
            millis,
            event -> {
              task.cancel(true);
              finish(change, AgentToolText.uncompared(change, TOO_SLOW));
            });
    limit.setRepeats(false);
    limit.start();
    return AgentToolText.uncompared(change, COMPARING);
  }

  /// The first answer for a write stands: the comparison, or that it took too long.
  private void finish(Change change, String lines) {
    var callers = waiting.remove(change);
    if (callers == null) return;
    done.put(change, lines);
    for (var caller : List.copyOf(callers)) caller.run();
  }

  void close() {
    worker.shutdownNow();
  }
}
