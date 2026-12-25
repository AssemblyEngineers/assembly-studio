package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.assemblyengine.studio.workspace.review.ReviewTestHooks.proposals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.RealTerrainFixture;
import org.assemblyengine.studio.SharedEngine;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.workspace.review.ProposalController;
import org.junit.jupiter.api.io.TempDir;

/// A review of cells an agent added to a site with real terrain. Its tests are in several classes
/// because each compiles that terrain and Gradle gives a whole class to one process.
@SharedEngine.LargeTerrain
abstract class RealAddedCellsReviewSupport {
  static final String REGISTRY = "48098cc59c49d36195f4988719fa7fb487378eb5559c9213c2b2874927a255de";

  static final String NO_BLOCK_LIST =
      "No block list is chosen for design checks, so the engine has placed no cells."
          + " Choose a block list to see them.";

  @TempDir Path temporary;

  interface Condition {
    boolean ready() throws Exception;
  }

  // A tiled snapshot of real terrain takes a while to compile, twice over when the checkpoint's
  // cells are read again by a second engine, and the machine may be busy.
  static void await(Condition condition, Supplier<String> message) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(180);
    while (!condition.ready()) {
      if (System.nanoTime() >= deadline) fail(message.get());
      Thread.sleep(100);
    }
  }

  static List<java.awt.Component> everything(java.awt.Container root) {
    var found = new java.util.ArrayList<java.awt.Component>();
    for (var child : root.getComponents()) {
      found.add(child);
      if (child instanceof java.awt.Container inner) found.addAll(everything(inner));
    }
    return found;
  }

  static void noEngineLeftRunning() throws Exception {
    var runtime = runtime().toAbsolutePath().normalize().toString();
    java.util.function.Supplier<List<ProcessHandle>> left =
        () ->
            ProcessHandle.current()
                .descendants()
                .filter(process ->
                    process.isAlive()
                        && process.info().command().map(c -> c.startsWith(runtime)).orElse(false))
                .toList();
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
    while (!left.get().isEmpty()) {
      if (System.nanoTime() >= deadline) fail("Engines still running: " + left.get());
      Thread.sleep(100);
    }
  }

  static Path runtime() {
    return TestEngine.runtime();
  }

  Review open(boolean blockList) throws Exception {
    return open(blockList, java.util.Map.of());
  }

  /// Puts a cached terrain file in a site. A link is instant and takes no room, but cannot reach
  /// the cache from a temporary folder on another disk.
  static void share(Path target, Path cached) throws IOException {
    try {
      Files.createLink(target, cached);
    } catch (FileSystemException otherDisk) {
      Files.copy(cached, target);
    }
  }

  /// @param others design files the site has before the turn, which the agent does not change
  Review open(boolean blockList, java.util.Map<String, String> others) throws Exception {
    var ae = runtime().resolve("ae").toAbsolutePath().normalize();
    var terrain = RealTerrainFixture.regionSite().resolve(".ae");
    assumeTrue(
        Files.isExecutable(ae) && Files.isDirectory(terrain.resolve("manifests")),
        "Use the pinned engine and " + RealTerrainFixture.instructions());
    var site = Files.createDirectories(temporary.resolve("site"));
    Files.writeString(
        site.resolve("site.ae"),
        """
        site site {
          language = 1
          dimension = "minecraft:overworld"
          bounds = { min = [0, -64, 0] max = [255, 319, 255] }
        }
        """);
    for (var other : others.entrySet())
      Files.writeString(site.resolve(other.getKey()), other.getValue());
    for (var store : List.of("manifests", "snapshots", "registry")) {
      var target = Files.createDirectories(site.resolve(".ae").resolve(store));
      if (store.equals("registry") && !blockList) continue;
      try (var files = Files.list(terrain.resolve(store))) {
        for (var file : files.toList())
          if (Files.isRegularFile(file)) share(target.resolve(file.getFileName()), file);
      }
    }
    site = site.toRealPath();
    var model = DemoSite.openLocal(site);
    var engine = (LanguageServerSession) model.lsp();
    var preferences =
        new StudioPreferences(
            Files.createDirectories(temporary.resolve("state")).resolve("preferences.properties"));
    preferences.setSiteTrust(site, true);
    preferences.setEnginePath(ae);
    var view =
        edt(() -> {
          StudioTheme.install(Theme.DARK);
          return WorkspaceView.of(model).changeTheme(t -> {}).preferences(preferences).build();
        });
    var review = new Review(site, terrain, engine, view);
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      // A checkpoint is otherwise saved without its cells after 30 seconds.
      edt(() -> {
        proposals(view.proposals()).cellsWaitForTest(Duration.ofMinutes(3));
        return null;
      });
      var turn = beginTurn(engine, view);
      // A late report of the site's own files can start another check just as the checkpoint is
      // saved, which then keeps no cells. Ending the unchanged turn discards that checkpoint.
      for (int again = 0; savedDuringACheck(view, turn); again++) {
        assertTrue(again < 20, "Every checkpoint was saved during a check");
        endTurn(view, turn);
        turn = beginTurn(engine, view);
      }
      // The agent writes the file itself, as the real one does.
      Files.writeString(
          site.resolve("platform.ae"),
          """
          # A platform the agent adds.
          cells platform {
            box = { min = [122, 69, 116] max = [130, 69, 124] }
            block = "minecraft:stone"
          }
          cells platform_clearance {
            box = { min = [122, 70, 116] max = [130, 70, 124] }
            block = "minecraft:air"
          }
          """);
      endTurn(view, turn);
      await(() -> edt(review.pane::comparisonShowing), () -> "The review never showed");
      return review;
    } catch (Exception | Error failed) {
      review.close();
      throw failed;
    }
  }

  private static ProposalController.AgentTurn beginTurn(
      LanguageServerSession engine, WorkspaceView view) throws Exception {
    await(
        () ->
            engine.elementsSnapshot().isPresent()
                && !engine.checkingDesign()
                && !engine.selectingSavedInputs()
                && engine.checkedWithChosenInputs(),
        () -> "The engine did not settle: " + engine.state() + engine.diagnostics());
    await(
        () -> edt(() -> proposals(view.proposals()).agentTurnUnavailableReason()) == null,
        () -> "The workspace never allowed an agent turn");
    return edt(() -> view.proposals().prepareAgentTurn()).get(4, TimeUnit.MINUTES);
  }

  private static boolean savedDuringACheck(WorkspaceView view, ProposalController.AgentTurn turn)
      throws Exception {
    return edt(() -> proposals(view.proposals()).savedDuringACheckForTest(turn.checkpoint()));
  }

  private static void endTurn(WorkspaceView view, ProposalController.AgentTurn turn)
      throws Exception {
    edt(() -> proposals(view.proposals()).finishAgentTurn(turn)).get(4, TimeUnit.MINUTES);
  }

  record Review(
      Path site, Path terrain, LanguageServerSession engine, WorkspaceView view, View3dPane pane)
      implements AutoCloseable {
    Review(Path site, Path terrain, LanguageServerSession engine, WorkspaceView view) {
      this(site, terrain, engine, view, view.view3dPane());
    }

    String check() {
      return text(view, "changed files");
    }

    String state() {
      try {
        return stateOnEdt();
      } catch (Exception unreadable) {
        return unreadable.toString();
      }
    }

    private String stateOnEdt() throws Exception {
      return edt(() ->
          "before="
              + pane.reviewSaysForTest(true)
              + " after="
              + pane.reviewSaysForTest(false)
              + " runs="
              + pane.reviewCellsForTest(false)
              + " camera="
              + pane.reviewCameraForTest()
              + " counts="
              + ((JLabel) named(pane, "reviewCellResult")).getText()
              + " check="
              + check()
              + " diagnostics="
              + engine.diagnostics());
    }

    /// The platform's 18 runs are drawn in After, the counts are known, the views look at it, and
    /// the check reports the platform floating over the terrain.
    void platformIsDrawnAndFramed() throws Exception {
      await(
          () ->
              edt(() ->
                  pane.reviewCellsForTest(false) == 18
                      && "".equals(pane.reviewSaysForTest(false))
                      && !"Cell counts are not known yet"
                          .equals(((JLabel) named(pane, "reviewCellResult")).getText())),
          () -> "After never drew the platform with its counts: " + state());
      assertEquals("+162 added", edt(() -> text(pane, "added")), state());
      var camera = edt(pane::reviewCameraForTest);
      assertTrue(
          Math.abs(camera.x() - 126.5) < 2
              && Math.abs(camera.z() - 120.5) < 2
              && camera.distance() < 100,
          "the views frame the platform: " + camera);
      await(
          () -> "1 finding in the changed files.".equals(edt(this::check)),
          () -> "The check never reported the floating platform: " + state());
      // The sentence counts the finding and the list under it says which one it is.
      var listed =
          edt(() -> {
            var out = new java.util.ArrayList<String>();
            for (var row : ((java.awt.Container) named(view, "agentFindings")).getComponents())
              out.add(
                  ((javax.swing.JButton) named((java.awt.Container) row, "agentFinding"))
                      .getText());
            return out;
          });
      assertEquals(1, listed.size(), "the review lists the finding it counts: " + listed);
      var code = TestEngine.floatingBuildCode();
      assertTrue(listed.getFirst().startsWith(code + " · platform.ae:"), listed.toString());
    }

    /// Selecting a changed element frames it in both views, after the reviewer has looked away.
    void selectingAnElementFramesItInBothViews() throws Exception {
      SwingUtilities.invokeAndWait(() -> {
        view.selectElementForTest(null);
        pane.frameReview(new double[] {0, 60, 0}, new double[] {10, 70, 10});
      });
      assertTrue(edt(pane::reviewCameraForTest).x() < 20, "looked away");
      SwingUtilities.invokeAndWait(() -> view.selectElementForTest("platform_clearance"));
      var camera = edt(pane::reviewCameraForTest);
      assertTrue(
          Math.abs(camera.x() - 126) < 2 && Math.abs(camera.z() - 120) < 2,
          "selecting the element frames it: " + camera);
    }

    @Override
    public void close() throws java.lang.reflect.InvocationTargetException {
      try {
        SwingUtilities.invokeAndWait(view::dispose);
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
      }
    }
  }

  static String text(java.awt.Component root, String part) {
    String text =
        root instanceof javax.swing.text.JTextComponent field
            ? field.getText()
            : root instanceof JLabel label ? label.getText() : null;
    if (root.isVisible() && text != null && text.contains(part)) return text;
    if (root instanceof java.awt.Container container)
      for (var child : container.getComponents()) {
        var found = text(child, part);
        if (found != null) return found;
      }
    return null;
  }
}
