package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.SceneClient;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// A proposal against the pinned Engine and the test extension. The checkpoint keeps the Engine's
/// design cells, a saved edit shows the changed cells, and rejecting it restores the file.
class RealProposalTest {
  private static final Path ROOT = Path.of(System.getProperty("studio.root", "."));
  private static final Path RUNTIME = TestEngine.earthworksRuntime();
  private static final Path AE = RUNTIME.resolve("ae");
  private static final Path SITE = ROOT.resolve("fixtures/test-extension/site");
  private static final Path EARTHWORKS =
      Path.of(
          System.getenv()
              .getOrDefault(
                  "AE_EARTHWORKS_FIXTURE",
                  ROOT.resolve("../assembly-earthworks/build/fixture").toString()));

  @TempDir Path temp;

  private interface Condition {
    boolean holds() throws Exception;
  }

  private static void await(Condition condition, String what) throws Exception {
    long deadline = System.nanoTime() + 90_000_000_000L;
    while (!condition.holds()) {
      SwingUtilities.invokeAndWait(() -> {});
      if (System.nanoTime() > deadline) throw new AssertionError("Timed out waiting for " + what);
      Thread.sleep(25);
    }
  }

  private static <T> T ui(java.util.function.Supplier<T> read) throws Exception {
    var out = new AtomicReference<T>();
    SwingUtilities.invokeAndWait(() -> out.set(read.get()));
    return out.get();
  }

  private static String copyInput(Path site, String directory) throws Exception {
    var source = EARTHWORKS.resolve(".ae").resolve(directory);
    assertTrue(
        Files.isDirectory(source),
        "Build the Earthworks fixture with ./gradlew build fixtureSite: " + source);
    try (var files = Files.list(source)) {
      var inputs =
          files.filter(p -> p.getFileName().toString().matches("[0-9a-f]{64}\\.json")).toList();
      assertEquals(1, inputs.size(), "Expected one " + directory + " input");
      var target = Files.createDirectories(site.resolve(".ae").resolve(directory));
      Files.copy(inputs.getFirst(), target.resolve(inputs.getFirst().getFileName()));
      return inputs.getFirst().getFileName().toString().substring(0, 64);
    }
  }

  @Test
  void anEditToThePieceShowsAsChangedCellsAndARejectPutsTheFileBack() throws Exception {
    assertTrue(Files.isExecutable(AE), "Build the pinned Engine runtime at " + AE);
    assertTrue(
        Files.isRegularFile(SITE.resolve("ae.lock")),
        "Build the test extension fixture at " + SITE);
    var site = temp.resolve("test-extension-site");
    var copy =
        new ProcessBuilder("cp", "-cR", SITE.toString(), site.toString()).inheritIO().start();
    assertEquals(0, copy.waitFor(), "cp -cR");
    var real = site.toRealPath();
    var snapshot = copyInput(real, "snapshots");
    var registry = copyInput(real, "registry");
    var original = Files.readString(real.resolve("piece.ae"), StandardCharsets.UTF_8);
    var preferences = new StudioPreferences(temp.resolve("config/preferences.properties"));
    // Declined, so the window starts no service of its own; this test connects one.
    preferences.setSiteTrust(real, false);
    var local = DemoSite.openLocal(real);
    var session = (LanguageServerSession) local.lsp();
    var holder = new WorkspaceView[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      holder[0] = new WorkspaceView(local, path -> {}, theme -> {}, null, preferences);
      holder[0].proposals().confirmationForTest((plan, unsaved) -> true);
      holder[0].proposals().noticeForTest(text -> {});
    });
    var view = holder[0];
    try {
      session.connect(List.of(AE.toString(), "serve"), real);
      await(
          () ->
              session.state() == LanguageServer.State.READY
                  || session.state() == LanguageServer.State.PAUSED,
          "the service");
      session
          .setContext(
              LanguageContext.Change.select(snapshot), LanguageContext.Change.select(registry))
          .get(120, TimeUnit.SECONDS);
      var scene = new SceneClient(ServeChannel.over(session));
      var everything =
          new Span(
              new Point(-30_000_000L, -64, -30_000_000L), new Point(30_000_000L, 319, 30_000_000L));
      await(
          () -> {
            if (session.elementsSnapshot().isEmpty()) return false;
            try {
              scene
                  .designCells(session.elementsSnapshot().get(), everything)
                  .get(30, TimeUnit.SECONDS);
              return true;
            } catch (java.util.concurrent.ExecutionException notYet) {
              return false;
            }
          },
          "the design to lower");
      await(() -> ui(() -> view.proposals().proposal()) != null, "the proposal");

      SwingUtilities.invokeAndWait(() -> view.run("checkpoint.save"));
      await(
          () -> ui(() -> view.proposals().proposal().manualCheckpoint()), "the checkpoint to save");

      // Extending the box adds two rows of five cells.
      var edited = original.replace("max = [6, 3, 8]", "max = [6, 3, 10]");
      assertFalse(original.equals(edited), "the fixture contains the original box");
      Files.writeString(real.resolve("piece.ae"), edited);
      SwingUtilities.invokeAndWait(() -> view.run("proposal.review"));
      await(
          () -> {
            SwingUtilities.invokeAndWait(() -> view.run("proposal.refresh"));
            var review = ui(() -> view.proposals().review());
            return review != null && review.design().map(d -> !d.isEmpty()).orElse(false);
          },
          "the changed cells");

      var review = ui(() -> view.proposals().review());
      var checkpoint = ui(() -> view.proposals().proposal().checkpoint()).orElseThrow();
      assertTrue(checkpoint.hasDesignCells(), "the Engine's design cells were kept");
      assertFalse(checkpoint.designCells().orElseThrow().runs().isEmpty());
      assertEquals(List.of("piece.ae"), review.files().stream().map(f -> f.path()).toList());
      var changed = review.design().orElseThrow().elements();
      assertEquals(List.of("sample"), changed.stream().map(e -> e.name()).toList());
      assertEquals(10, changed.getFirst().cellsAdded());

      SwingUtilities.invokeAndWait(() -> view.run("proposal.reject"));
      await(() -> !ui(() -> view.proposals().isOpen()), "the reject");
      assertEquals(original, Files.readString(real.resolve("piece.ae"), StandardCharsets.UTF_8));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }
}
