package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Optional;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.run.RunLog;
import org.assemblyengine.studio.workspace.run.RunPane;
import org.junit.jupiter.api.Test;

class DesignCheckRunTest {
  @Test
  void completedChecksGroupSolveStepsAfterFindingsAndKeepOrderWithinEachGroup() throws Exception {
    var diagnostics =
        List.of(
            diagnostic(1, "AE3005", "stale", "First solve"),
            diagnostic(2, "AE3003", "invalid", "First finding"),
            diagnostic(3, "AE3005", "absent", "Second solve"),
            diagnostic(4, "AE3005", "invalid", "Second finding"));
    var server =
        (LanguageServer)
            Proxy.newProxyInstance(
                LanguageServer.class.getClassLoader(),
                new Class<?>[] {LanguageServer.class},
                (proxy, method, arguments) ->
                    switch (method.getName()) {
                      case "state" -> LanguageServer.State.READY;
                      case "notice" -> Optional.empty();
                      case "diagnostics" -> diagnostics;
                      default -> throw new AssertionError(method.getName());
                    });

    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var log = new RunLog();
      var pane = new RunPane(log);
      try {
        pane.refreshDesignCheck(true, "site.ae", server);
        pane.showDesignCheck();
        var run = log.selected();

        pane.refreshDesignCheck(false, null, server);

        assertEquals(RunLog.State.FINISHED, run.state());
        assertEquals(
            List.of(
                "Checking changes to site.ae…",
                "Design findings:",
                "site.ae:2  AE3003: First finding",
                "site.ae:4  AE3005: Second finding",
                "Needs solve:",
                "site.ae:1  AE3005: First solve",
                "site.ae:3  AE3005: Second solve"),
            run.lines().stream().map(RunLog.Line::text).toList());
      } finally {
        pane.close();
        log.dispose();
      }
    });
  }

  private static Diagnostic diagnostic(int line, String code, String cause, String message) {
    return new Diagnostic("site.ae", line - 1, 0, 1, 1, code, "element", cause, message);
  }
}
