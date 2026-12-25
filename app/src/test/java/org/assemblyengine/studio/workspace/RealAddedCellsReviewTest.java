package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.assemblyengine.studio.workspace.review.ReviewTestHooks.proposals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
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
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.workspace.review.ReviewTestHooks;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// An agent adds a file of two plain cells elements, a stone platform and the air above it, to a
/// site with no extension and a tiled snapshot of real terrain, through the proposal path and the
/// real engine. The review draws the platform in After and frames it, and when no block list is
/// chosen it says so in both views and catches up once one is chosen.
class RealAddedCellsReviewTest {
  private static final String REGISTRY =
      "48098cc59c49d36195f4988719fa7fb487378eb5559c9213c2b2874927a255de";
  private static final String NO_BLOCK_LIST =
      "No block list is chosen for design checks, so the engine has placed no cells."
          + " Choose a block list to see them.";
  @TempDir Path temporary;

  private interface Condition {
    boolean ready() throws Exception;
  }

  // A tiled snapshot of real terrain takes a while to compile, twice over when the checkpoint's
  // cells are read again by a second engine, and the machine may be busy.
  private static void await(Condition condition, Supplier<String> message) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(180);
    while (!condition.ready()) {
      if (System.nanoTime() >= deadline) fail(message.get());
      Thread.sleep(100);
    }
  }

  @Test
  void anAgentsAddedPlatformIsDrawnAndFramedAfter() throws Exception {
    try (var review = open(true)) {
      review.platformIsDrawnAndFramed();
      assertEquals(
          "",
          edt(() -> review.pane.reviewSaysForTest(true)),
          () ->
              "the checkpoint kept cells: "
                  + proposals(review.view.proposals()).review().beforeUnread());
      review.selectingAnElementFramesItInBothViews();
    }
    noEngineLeftRunning();
  }

  @Test
  void withNoBlockListBothViewsSayWhyAndCatchUpOnceOneIsChosen() throws Exception {
    try (var review = open(false)) {
      var pane = review.pane;
      await(
          () -> edt(() -> pane.reviewSaysForTest(false)).endsWith(NO_BLOCK_LIST),
          () -> "After never said why: " + review.state());
      // Each side is read on its own, so Before can still be checking when After has its answer.
      await(
          () ->
              ("Studio couldn’t read the cells when this checkpoint was saved. " + NO_BLOCK_LIST)
                  .equals(edt(() -> pane.reviewSaysForTest(true))),
          () -> "Before never said why: " + review.state());
      for (boolean was : List.of(true, false)) {
        var details = edt(() -> pane.reviewDetailsForTest(was));
        assertTrue(
            details.startsWith("ae/scene/designCells: Invalid params (code -32602)")
                && details.contains("\"cause\":\"no_design\"")
                && details.contains("\"code\":\"AE7006\""),
            "the engine's refusal is under Details: " + details);
      }
      assertTrue(edt(() -> named(pane, "reviewCellsRetry").isVisible()), "Retry stays");
      String unchecked =
          "No findings in the changed files, but their cells were not checked: no block list is"
              + " chosen.";
      await(
          () -> unchecked.equals(edt(review::check)),
          () -> "The check never reported the missing block list: " + review.state());

      // The builder chooses the block list with the review still open.
      var registry = review.site.resolve(".ae/registry");
      try (var files = Files.list(review.terrain.resolve("registry"))) {
        for (var file : files.toList()) share(registry.resolve(file.getFileName()), file);
      }
      review
          .engine
          .setContext(LanguageContext.Change.KEEP, LanguageContext.Change.select(REGISTRY))
          .get(60, TimeUnit.SECONDS);
      review.platformIsDrawnAndFramed();
      assertEquals(
          "Read from the checkpoint’s files with the world snapshot and block list chosen now.",
          edt(() -> pane.reviewSaysForTest(true)));
      assertEquals("", edt(() -> pane.reviewDetailsForTest(true)));
      assertEquals("", edt(() -> pane.reviewDetailsForTest(false)));
      assertTrue(!edt(() -> named(pane, "reviewCellsRetry").isVisible()));
    }
    noEngineLeftRunning();
  }

  /// Closing the window ends every engine it started, the second engine that read the checkpoint's
  /// cells among them, so no later test meets them. The agent adds a file whose element has the
  /// name of one in a file it did not touch. The engine reports the name at both, so the file the
  /// agent never changed now stops a plan. The review, driven by the real controller and the real
  /// engine, counts that finding, offers the way to it and does not recommend Keep.
  @Test
  void aFileTheAgentBrokeWithoutChangingItIsCountedAndKeepIsNotRecommended() throws Exception {
    var untouched =
        """
        cells platform_clearance {
          box = { min = [10, 200, 10] max = [12, 200, 12] }
          block = "minecraft:air"
        }
        """;
    try (var review = open(true, java.util.Map.of("other.ae", untouched))) {
      var view = review.view();
      await(
          () ->
              edt(() ->
                  named(view, "agentFindingsElsewhere") != null
                      && named(view, "agentFindingsElsewhere").getParent().isVisible()),
          () -> "The review never counted a finding outside the changed files: " + review.state());
      var elsewhere =
          edt(() ->
              ((javax.swing.text.JTextComponent) named(view, "agentFindingsElsewhere")).getText());
      var outside =
          review.engine().diagnostics().stream()
              .filter(d -> d.severity() == 1 && !d.file().equals("platform.ae"))
              .toList();
      assertFalse(outside.isEmpty(), "the engine reports the untouched file: " + review.state());
      assertTrue(outside.stream().allMatch(d -> d.file().equals("other.ae")), outside.toString());
      assertEquals(ReviewTestHooks.elsewhereText(outside.size()), elsewhere, review.state());
      edt(() -> {
        var listed = new java.util.ArrayList<String>();
        for (var row : ((java.awt.Container) named(view, "agentFindings")).getComponents())
          if (row instanceof java.awt.Container held && named(held, "agentFinding") != null)
            listed.add(((javax.swing.JButton) named(held, "agentFinding")).getText());
        assertTrue(
            listed.stream().noneMatch(place -> place.contains("other.ae")),
            "the list is of the changed files: " + listed);
        assertTrue(
            listed.stream().anyMatch(place -> place.startsWith("AE2005 · platform.ae:")),
            listed.toString());
        var meaning = (javax.swing.text.JTextComponent) named(view, "agentKeepMeaning");
        assertTrue(meaning.isVisible());
        assertEquals(
            "1 finding in these files and 1 outside them stop a plan."
                + " You can still keep the changes. Fix the findings before planning the site.",
            meaning.getText());
        var all = (javax.swing.JButton) named(view, "agentFindingsAll");
        assertTrue(all.isShowing() || all.getParent().isVisible());
        javax.swing.JButton keep = null;
        for (var c : everything(view))
          if (c instanceof javax.swing.JButton button && "Keep changes".equals(button.getText()))
            keep = button;
        assertNotNull(keep);
        assertTrue(keep.isEnabled(), "keeping is still the builder's to choose");
        assertEquals(
            org.assemblyengine.studio.ui.Buttons.Role.SECONDARY,
            org.assemblyengine.studio.ui.Buttons.role(keep));
        return null;
      });
    }
    noEngineLeftRunning();
  }

  private static List<java.awt.Component> everything(java.awt.Container root) {
    var found = new java.util.ArrayList<java.awt.Component>();
    for (var child : root.getComponents()) {
      found.add(child);
      if (child instanceof java.awt.Container inner) found.addAll(everything(inner));
    }
    return found;
  }

  private static void noEngineLeftRunning() throws Exception {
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

  private static Path runtime() {
    return TestEngine.runtime();
  }

  private Review open(boolean blockList) throws Exception {
    return open(blockList, java.util.Map.of());
  }

  /// Puts a cached terrain file in a site. A link is instant and takes no room, but cannot reach
  /// the cache from a temporary folder on another disk.
  private static void share(Path target, Path cached) throws IOException {
    try {
      Files.createLink(target, cached);
    } catch (FileSystemException otherDisk) {
      Files.copy(cached, target);
    }
  }

  /// @param others design files the site has before the turn, which the agent does not change
  private Review open(boolean blockList, java.util.Map<String, String> others) throws Exception {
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
      var turn = edt(() -> view.proposals().prepareAgentTurn()).get(4, TimeUnit.MINUTES);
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
      edt(() -> proposals(view.proposals()).finishAgentTurn(turn)).get(4, TimeUnit.MINUTES);
      await(() -> edt(review.pane::comparisonShowing), () -> "The review never showed");
      return review;
    } catch (Exception | Error failed) {
      review.close();
      throw failed;
    }
  }

  private record Review(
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
      assertTrue(listed.getFirst().startsWith("AE4090 · platform.ae:"), listed.toString());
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

  private static String text(java.awt.Component root, String part) {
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
