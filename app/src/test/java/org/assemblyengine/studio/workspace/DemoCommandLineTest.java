package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.function.Function;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/// The demo shows a recorded command with its placeholders filled from what the demo has.
@Timeout(60)
class DemoCommandLineTest {
  private static final Path DEMO =
      Path.of(System.getProperty("studio.root", ".")).resolve("demo/sites/neotrains-east");

  @TempDir Path copy;

  @Test
  void aReceiptPlaceholderNamesTheLatestDemoReceipt() throws Exception {
    var site = DemoSite.open(DEMO);
    var receipt = site.receipts().getFirst();
    assertEquals(
        "ae rollback " + receipt + " --servers ~/.config/assembly/servers.json --server sandbox-1",
        commandLine(site, view -> view.commandLine("server.rollback")));
  }

  @Test
  void aReceiptPlaceholderStaysAsWrittenWithoutDemoReceipts() throws Exception {
    var root = WorkspaceTestSupport.copyDemoSite(copy, "neotrains-east");
    deleteTree(root.resolve("receipts"));
    var site = DemoSite.open(root);
    assertTrue(site.receipts().isEmpty());
    assertEquals(
        "ae rollback {receipt} --servers ~/.config/assembly/servers.json --server sandbox-1",
        commandLine(site, view -> view.commandLine("server.rollback")));
  }

  private static String commandLine(DemoSite site, Function<WorkspaceView, String> read)
      throws Exception {
    var line = new String[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var view = new WorkspaceView(site);
      try {
        line[0] = read.apply(view);
      } finally {
        view.dispose();
      }
    });
    return line[0];
  }

  private static void deleteTree(Path root) throws IOException {
    try (var paths = Files.walk(root)) {
      for (var path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
    }
  }
}
