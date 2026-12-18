package org.assemblyengine.studio.workspace.command;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Invocation;

public final class LocalCommandTestBridge {
  private LocalCommandTestBridge() {}

  public static void subscribe(LocalCommandRuns owner, Runnable callback) {
    owner.subscribeHistory(callback);
  }

  public static CompletableFuture<CommandReport> submit(
      LocalCommandRuns owner, Path site, Runnable command) {
    var entry =
        owner.submit(
            "format",
            new Invocation(Path.of("/ae"), site, List.of("fmt")),
            new LocalCommandPanel.Run() {
              public CommandReport run(Invocation invocation) {
                command.run();
                return new CommandReport("done", "", "");
              }

              public void cancel() {}
            },
            10000);
    var result = new CompletableFuture<CommandReport>();
    Runnable listener =
        () -> {
          if (!entry.running()) result.complete(entry.report());
        };
    entry.subscribe(listener);
    result.whenComplete((report, error) -> entry.unsubscribe(listener));
    listener.run();
    return result;
  }
}
