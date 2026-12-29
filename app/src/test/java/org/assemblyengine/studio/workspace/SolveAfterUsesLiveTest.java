package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import javax.swing.JButton;
import org.assemblyengine.studio.EarthworksSite;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.serve.JobClient;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Solve follows the site's `uses` line while the site stays open.
class SolveAfterUsesLiveTest {
  private static final Path SITE = Path.of("site.ae");
  private static final String USES = "  uses = [\"earthworks\"]\n";
  private static final String GRADE_ACTION = "extension.earthworks.action.solve";

  @TempDir Path temporary;

  @Test
  void anAddedUsesLineOffersSolve() throws Exception {
    var fixture = unsolved();
    var design = Files.readString(fixture.site().resolve(EarthworksWorkspaceFixture.DESIGN));
    var declared = Files.readString(fixture.site().resolve(SITE));
    assertTrue(declared.contains(USES), declared);
    Files.writeString(fixture.site().resolve(EarthworksWorkspaceFixture.DESIGN), "");
    Files.writeString(fixture.site().resolve(SITE), declared.replace(USES, ""));
    var model = DemoSite.openLocal(fixture.site());
    var engine = (LanguageServerSession) model.lsp();
    var view = fixture.open(Theme.DARK, model);
    try {
      ready(view, fixture, engine);
      assertEquals(List.of(), solvers(engine), "the site uses nothing yet");

      Files.writeString(fixture.site().resolve(SITE), declared);
      awaitState(engine::designCurrent, "the engine to check the uses line", 20);
      Files.writeString(fixture.site().resolve(EarthworksWorkspaceFixture.DESIGN), design);
      select(view, fixture, engine);

      awaitState(() -> offers(view), "Solve after the uses line was added", 20);
    } finally {
      onEdt(() -> {
        view.dispose();
        return null;
      });
    }
  }

  @Test
  void aRemovedUsesLineRefusesSolve() throws Exception {
    var fixture = unsolved();
    var declared = Files.readString(fixture.site().resolve(SITE));
    var model = DemoSite.openLocal(fixture.site());
    var engine = (LanguageServerSession) model.lsp();
    var view = fixture.open(Theme.DARK, model);
    try {
      ready(view, fixture, engine);
      select(view, fixture, engine);
      awaitState(() -> offers(view), "Solve before the uses line is removed", 20);

      Files.writeString(fixture.site().resolve(SITE), declared.replace(USES, ""));
      awaitState(
          () -> !engine.checkingDesign() && !engine.designCurrent() && !solve(view).isEnabled(),
          "Solve to be refused without the uses line",
          20);

      Files.writeString(fixture.site().resolve(SITE), declared);
      awaitState(() -> offers(view), "Solve after the uses line is back", 20);
    } finally {
      onEdt(() -> {
        view.dispose();
        return null;
      });
    }
  }

  private EarthworksWorkspaceFixture unsolved() throws IOException {
    var site = EarthworksSite.copyTo(temporary.resolve("site"), EarthworksSite.Contents.UNSOLVED);
    return new EarthworksWorkspaceFixture(site, site.preferences(temporary.resolve("state")));
  }

  private static void ready(
      WorkspaceView view, EarthworksWorkspaceFixture fixture, LanguageServerSession engine)
      throws Exception {
    WorkspaceTestSupport.awaitLoaded(view);
    onEdt(view::extensionSession).ready().get(15, TimeUnit.SECONDS);
    fixture.selectStoredInputs(engine);
    awaitState(engine::designCurrent, "the engine to check the site", 20);
  }

  private static void select(
      WorkspaceView view, EarthworksWorkspaceFixture fixture, LanguageServerSession engine)
      throws Exception {
    EarthworksWorkspaceFixture.awaitGrade(engine, 20);
    onEdt(() -> {
      view.editorPanel().open(EarthworksWorkspaceFixture.DESIGN);
      view.reveal("grade");
      return null;
    });
  }

  private static List<JobClient.Solver> solvers(LanguageServerSession engine) throws Exception {
    var listed = new JobClient(ServeChannel.over(engine)).list().get(20, TimeUnit.SECONDS);
    // The window asked first; let its answer reach the event thread.
    onEdt(() -> null);
    return listed;
  }

  private static JButton solve(WorkspaceView view) {
    return (JButton) named(view, "workspaceSolve");
  }

  private static boolean offers(WorkspaceView view) {
    return solve(view) != null
        && GRADE_ACTION.equals(solve(view).getClientProperty("studio.actionId"))
        && solve(view).isEnabled();
  }
}
