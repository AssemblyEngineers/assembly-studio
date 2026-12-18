package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.findings.Findings;
import org.assemblyengine.studio.view3d.Camera;
import org.assemblyengine.studio.workspace.command.CommandFlow;
import org.assemblyengine.studio.workspace.site.ElementSelection;
import org.junit.jupiter.api.Test;

/// An agent turn hears what the builder sees: the selection, the open file relative to the site,
/// the findings the list shows, and the world data the site uses now.
class AgentSiteContextTest {
  private static final Path ROOT = Path.of("/sites/yard").toAbsolutePath();

  private final ElementSelection selection = new ElementSelection();
  private final AtomicReference<Path> file = new AtomicReference<>();
  private final AtomicReference<CommandFlow.Inputs> used =
      new AtomicReference<>(CommandFlow.Inputs.UNKNOWN);
  private final AtomicReference<List<Findings.Finding>> findings = new AtomicReference<>(List.of());
  private final AgentSiteContext context =
      new AgentSiteContext(
          ROOT,
          selection,
          file::get,
          () -> new Camera(1, 2, 3, 0, 0, 10),
          findings::get,
          used::get);

  @Test
  void anEmptyWindowSaysSoInEachField() {
    var text = context.text();
    assertTrue(text.contains("\"selection\":\"\""), text);
    assertTrue(text.contains("\"openFile\":\"\""), text);
    assertTrue(text.contains("\"findings\":[]"), text);
  }

  @Test
  void theOpenFileIsNamedFromTheSiteAndTheFindingsAreListed() throws Exception {
    SwingUtilities.invokeAndWait(() -> selection.select("tower"));
    file.set(ROOT.resolve("plots/yard.ae"));
    used.set(new CommandFlow.Inputs("snap-1", "reg-1"));
    findings.set(
        List.of(
            new Findings.Finding(
                "Design",
                "error",
                "AE101",
                "tower",
                null,
                "Walls overlap.",
                "plots/yard.ae:3",
                null,
                null,
                null)));

    var text = context.text();
    assertTrue(text.contains("\"selection\":\"tower\""), text);
    assertTrue(text.contains("\"openFile\":\"plots/yard.ae\""), text);
    assertTrue(text.contains("error AE101 plots/yard.ae:3: Walls overlap."), text);
    assertTrue(text.contains("\"snapshot\":\"snap-1\""), text);
    assertTrue(text.contains("\"registry\":\"reg-1\""), text);
  }
}
