package org.assemblyengine.studio.workspace.run;

import java.time.Duration;
import java.util.List;
import java.util.function.LongSupplier;
import javax.swing.JComponent;
import org.assemblyengine.studio.cli.StreamingRunner;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;

/// The run package's test seams, for tests of the window and its panes in other packages. The seams
/// stay package-private in the run package, so main code outside it cannot reach them.
public final class RunTestHooks {
  private RunTestHooks() {}

  public static RunLog log(LongSupplier clock) {
    return new RunLog(clock);
  }

  public static void refreshLocalRuns(RunLog log, List<LocalCommandRuns.Entry> newestFirst) {
    log.refreshLocalRuns(newestFirst);
  }

  public static void selectLocal(RunLog log, LocalCommandRuns.Entry entry) {
    log.selectLocal(entry);
  }

  public static LocalCommandRuns.Entry localEntry(RunLog.Run run) {
    return run.localEntry();
  }

  public static String format(Duration elapsed) {
    return RunLog.format(elapsed);
  }

  public static String summary(RunLog.Run run) {
    return RunLog.summary(run);
  }

  public static String sentence(String label, String time) {
    return RunSentence.of(label, time);
  }

  public static String sentence(RunLog.Run run) {
    return RunSentence.of(run);
  }

  public static RunLog.Line describe(StreamingRunner.Event event) {
    return RunEventText.describe(event);
  }

  public static void flush(RunPane pane) {
    pane.flush();
  }

  public static JComponent popup(TasksPopover tasks) {
    return tasks.popup();
  }
}
