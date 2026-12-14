package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.concurrent.atomic.AtomicReference;
import javax.imageio.ImageIO;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.findings.Findings;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// The review pane in each theme: with no proposal, with the demo's edit under review on each of
/// its tabs, and in a window on a local site that has a proposal open. The images are for looking
/// at; the assertions say each one painted something.
class ReviewScreenshotTest {
  private static final Path OUT =
      Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
  private static final Path DEMO = Path.of("..", "demo", "sites", "neotrains-east");
  private static final Path CHANGES = Path.of("..", "demo", "changes", "neotrains-east");

  @TempDir Path temporary;

  static void shoot(String name, Theme theme, Component screen, Dimension size) throws Exception {
    shoot(name, theme, screen, size, () -> {});
  }

  /// @param afterLayout runs once the screen has its first layout, for what needs a size to act on
  static void shoot(
      String name, Theme theme, Component screen, Dimension size, Runnable afterLayout)
      throws Exception {
    var image = new BufferedImage(size.width, size.height, BufferedImage.TYPE_INT_RGB);
    SwingUtilities.invokeAndWait(() -> {
      screen.setSize(size);
      // Wrapped text and wrapped rows settle over a few passes, as they do through the
      // revalidation a window runs; a picture taken after fewer is not what the app shows.
      for (int pass = 0; pass < 6; pass++) layout(screen);
      afterLayout.run();
      layout(screen);
      var graphics = image.createGraphics();
      screen.printAll(graphics);
      graphics.dispose();
    });
    Files.createDirectories(OUT);
    ImageIO.write(image, "png", OUT.resolve(name + "-" + theme.id() + ".png").toFile());
    var colors = new HashSet<Integer>();
    for (int y = 0; y < image.getHeight(); y += 5)
      for (int x = 0; x < image.getWidth(); x += 5) colors.add(image.getRGB(x, y));
    assertTrue(colors.size() > 8, name + " in " + theme.id() + " painted almost nothing");
  }

  /// Shoots `screen` in every theme and leaves it in the theme it was in. A live test checks its
  /// behaviour once, since that does not depend on the theme, and still records how each theme
  /// draws the state it reached.
  static void shootEveryTheme(String name, Component screen, Dimension size) throws Exception {
    var start = StudioTheme.current();
    try {
      for (var theme : Theme.values()) {
        retheme(screen, theme);
        shoot(name, theme, screen, size);
      }
    } finally {
      retheme(screen, start);
    }
  }

  // switchTo refreshes windows; a live test's workspace often has none, so its tree is refreshed
  // from the top as the app does for a detached tree.
  private static void retheme(Component screen, Theme theme) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.switchTo(theme);
      if (SwingUtilities.getWindowAncestor(screen) != null) return;
      var top = screen;
      while (top.getParent() != null) top = top.getParent();
      if (top instanceof javax.swing.JComponent root) StudioTheme.refreshTree(root);
    });
  }

  /// Lays out a tree with no window, top down, clearing what a label's new text left cached.
  private static void layout(Component component) {
    component.invalidate();
    component.doLayout();
    if (component instanceof Container container)
      for (var child : container.getComponents()) layout(child);
  }

  static ReviewPane pane() throws Exception {
    return pane(null);
  }

  /// A pane whose Accept is blocked by `acceptNotice`, as an open design file blocks a review set,
  /// or an ordinary one when it is null.
  static ReviewPane pane(String acceptNotice) throws Exception {
    var out = new AtomicReference<ReviewPane>();
    SwingUtilities.invokeAndWait(() -> {
      var context =
          new org.assemblyengine.studio.actions.ActionContext() {
            @Override
            public void run(String id) {}

            @Override
            public String commandLine(String id) {
              return null;
            }

            @Override
            public void status(String text) {}

            @Override
            public String unavailableReason(String id) {
              return ProposalController.ACCEPT.equals(id) ? acceptNotice : null;
            }
          };
      var pane =
          new ReviewPane(
              context,
              new ReviewPane.Host() {
                public void changeSelected(org.assemblyengine.studio.review.ChangeTree.Target t) {}

                public void changeActivated(org.assemblyengine.studio.review.ChangeTree.Target t) {}

                public void fileActivated(
                    org.assemblyengine.studio.proposal.Review.FileDiff file, int line) {}

                public void findingActivated(Findings.Finding finding) {}

                public void viewChosen(ReviewView view) {}

                public void addressSelected(
                    org.assemblyengine.studio.shapes.AddressChanges.Change change) {}

                @Override
                public String setAcceptNotice() {
                  return acceptNotice;
                }
              });
      out.set(pane);
    });
    return out.get();
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void noProposal(Theme theme) throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(theme));
    var pane = pane();
    SwingUtilities.invokeAndWait(() -> pane.showNone(false));
    shoot("review-none", theme, pane, new Dimension(460, 320));
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void changesFilesAndFindingsOfTheDemoEdit(Theme theme) throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(theme));
    var pane = pane();
    var findings = Findings.of(DemoSite.open(DEMO), Findings.Source.LIVE_AND_PLAN);
    SwingUtilities.invokeAndWait(() -> {
      try {
        pane.showReview(ReviewPaneTest.demoReview(), ReviewPane.Source.AGENT);
      } catch (Exception e) {
        throw new IllegalStateException(e);
      }
      pane.setFindings(findings);
      pane.changeTree().expand("east_approach");
      pane.changeTree().expand("platform_deck");
      pane.changeTree().select("platform_deck");
      pane.commentArea().setText("Keep the deck one block lower, and check the signal post.");
    });
    shoot("review-changes", theme, pane, new Dimension(460, 700));

    SwingUtilities.invokeAndWait(() -> {
      pane.tabs().setSelectedIndex(1);
      pane.selectFile("plots/east.ae");
    });
    shoot("review-files", theme, pane, new Dimension(460, 760));

    SwingUtilities.invokeAndWait(() -> pane.tabs().setSelectedIndex(2));
    shoot("review-findings", theme, pane, new Dimension(460, 700));

    var checkpoint = ReviewPaneTest.demoReview();
    SwingUtilities.invokeAndWait(() -> {
      pane.showReview(checkpoint, ReviewPane.Source.CHECKPOINT);
      pane.tabs().setSelectedIndex(1);
    });
    shoot("review-checkpoint", theme, pane, new Dimension(380, 520));
  }

  /// The check of the proposed files stopped, so its line says so and the step that checks them
  /// again is under it, at the pane's usual width and at a narrow one. The step stays inside the
  /// pane and clear of the line above it and of the decision buttons below.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void aStoppedCheckWithItsStep(Theme theme) throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(theme));
    var pane = pane();
    var stop =
        new org.assemblyengine.studio.lsp.LanguageServer.CheckStop(
            "Design checks stopped because they took too long.", "time_limit", false);
    var line = ProposalController.checkText(false, false, true, 0, 0, null, stop);
    var review = ReviewPaneTest.demoReview();
    SwingUtilities.invokeAndWait(() ->
        pane.showAgent(
            review,
            2,
            java.util.Map.of(),
            line,
            ProposalController.checkAction(false, false, stop),
            false,
            false));
    for (var size : java.util.List.of(new Dimension(460, 760), new Dimension(300, 760))) {
      shoot("review-check-stopped-" + size.width, theme, pane, size);
      SwingUtilities.invokeAndWait(() -> {
        var step = named(pane, "agentCheckStep");
        var bounds = SwingUtilities.convertRectangle(step.getParent(), step.getBounds(), pane);
        assertTrue(
            bounds.x >= 0 && bounds.x + bounds.width <= size.width,
            "the step runs out of the pane at " + size.width + ": " + bounds);
        assertTrue(bounds.height > 0 && bounds.width > 0, "the step has no size: " + bounds);
        for (var other : texts(pane)) {
          if (other == step || SwingUtilities.isDescendingFrom(other, step)) continue;
          var there = SwingUtilities.convertRectangle(other.getParent(), other.getBounds(), pane);
          // The list above the footer scrolls under it, so only the footer is compared.
          if (!SwingUtilities.isDescendingFrom(other, step.getParent().getParent().getParent()))
            continue;
          assertTrue(
              !bounds.intersects(there),
              "the step overlaps " + other.getClass().getSimpleName() + " at " + size.width);
        }
      });
    }
  }

  private static Component named(Container root, String name) {
    for (var child : root.getComponents()) {
      if (name.equals(child.getName())) return child;
      if (child instanceof Container inner) {
        var found = named(inner, name);
        if (found != null) return found;
      }
    }
    return null;
  }

  /// Every label, text and button that shows something.
  private static java.util.List<Component> texts(Container root) {
    var found = new java.util.ArrayList<Component>();
    for (var child : root.getComponents()) {
      if (!child.isVisible()) continue;
      if (child instanceof javax.swing.JLabel
          || child instanceof javax.swing.text.JTextComponent
          || child instanceof javax.swing.AbstractButton) found.add(child);
      else if (child instanceof Container inner) found.addAll(texts(inner));
    }
    return found;
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void aWindowWithAProposalOpen(Theme theme) throws Exception {
    var site = Files.createDirectories(temporary.resolve("gate")).toRealPath();
    Files.writeString(
        site.resolve("site.ae"), "site gate {\n  language = 1\n}\n", StandardCharsets.UTF_8);
    Files.writeString(
        site.resolve("gate.ae"),
        "block deck {\n  box = [0, 0, 0]\n}\nblock rail {\n  box = [1, 1, 1]\n}\n",
        StandardCharsets.UTF_8);
    Files.createDirectories(site.resolve(".ae/scene/cells"));
    var before = ".ae/scene/cells/" + "aa".repeat(32) + ".json";
    var after = ".ae/scene/cells/" + "bb".repeat(32) + ".json";
    Files.copy(CHANGES.resolve("before.json"), site.resolve(before));
    Files.copy(CHANGES.resolve("after.json"), site.resolve(after));
    var preferences = new StudioPreferences(temporary.resolve("config/preferences.properties"));
    preferences.setSiteTrust(site, false);
    var path = new AtomicReference<>(before);
    var holder = new WorkspaceView[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      holder[0] = new WorkspaceView(DemoSite.openLocal(site), p -> {}, t -> {}, null, preferences);
      holder[0].proposals().cellsForTest(path::get);
      holder[0].view3dPane().setSize(800, 520);
    });
    var view = holder[0];
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      awaitProposalLoaded(view);
      var turn =
          onEdt(() -> view.proposals().prepareAgentTurn())
              .get(20, java.util.concurrent.TimeUnit.SECONDS);
      Files.writeString(
          site.resolve("gate.ae"),
          "block deck {\n  box = [0, 0, 0]\n}\nblock rail {\n  box = [2, 2, 2]\n}\n",
          StandardCharsets.UTF_8);
      Files.writeString(
          site.resolve("signal.ae"),
          "block post {\n  box = [9, 9, 9]\n}\n",
          StandardCharsets.UTF_8);
      path.set(after);
      onEdt(() -> view.proposals().finishAgentTurn(turn))
          .get(20, java.util.concurrent.TimeUnit.SECONDS);
      var size = new Dimension(1440, 900);
      var paint = new BufferedImage(size.width, size.height, BufferedImage.TYPE_INT_RGB);
      var deadline = System.nanoTime() + 20_000_000_000L;
      while (System.nanoTime() < deadline) {
        if (onEdt(
            () -> {
              view.setSize(size);
              layout(view);
              var g = paint.createGraphics();
              try {
                view.printAll(g);
              } finally {
                g.dispose();
              }
              return view.view3dPane().comparisonDrawn();
            })) break;
        Thread.sleep(20);
      }
      assertTrue(onEdt(() -> view.view3dPane().comparisonDrawn()));
      shoot("review-workspace", theme, view, size);
      var confirm =
          onEdt(() ->
              view.proposals()
                  .rejectDialog(
                      new org.assemblyengine.studio.checkpoint.CheckpointStore.Restoration(
                          java.util.List.of("gate.ae"), java.util.List.of()),
                      java.util.List.of(),
                      () -> {}));
      shoot("review-reject-file", theme, confirm, onEdt(confirm::getPreferredSize));
      var bulk =
          onEdt(() ->
              view.proposals()
                  .rejectDialog(
                      new org.assemblyengine.studio.checkpoint.CheckpointStore.Restoration(
                          java.util.List.of("gate.ae"), java.util.List.of("signal.ae")),
                      java.util.List.of(),
                      () -> {}));
      shoot("review-reject-all", theme, bulk, onEdt(bulk::getPreferredSize));
      SwingUtilities.invokeAndWait(() -> view.run("view.agent"));
      SwingUtilities.invokeAndWait(() -> {});
      org.junit.jupiter.api.Assertions.assertFalse(
          onEdt(() -> view.view3dPane().comparisonDrawn()));
      SwingUtilities.invokeAndWait(() -> {
        view.run("view.review");
        view.run("proposal.accept-file");
      });
      long until = System.nanoTime() + 10_000_000_000L;
      while (System.nanoTime() < until
          && !onEdt(() -> view.proposals().pane().proposalFiles.pending().size() == 1))
        Thread.sleep(10);
      org.junit.jupiter.api.Assertions.assertEquals(
          1, onEdt(() -> view.proposals().pane().proposalFiles.pending().size()));
      shoot("review-file-decided", theme, view.proposals().pane(), new Dimension(460, 620));
      SwingUtilities.invokeAndWait(() -> assertDecisionLabels(view.proposals().pane()));
      SwingUtilities.invokeAndWait(() -> {
        view.proposals()
            .confirmationForTest((restore, unsaved) ->
                restore.written().isEmpty()
                    && restore.deleted().equals(java.util.List.of("signal.ae")));
        view.run("proposal.reject");
      });
      until = System.nanoTime() + 10_000_000_000L;
      while (System.nanoTime() < until && onEdt(() -> view.proposals().isOpen())) Thread.sleep(10);
      org.junit.jupiter.api.Assertions.assertFalse(onEdt(() -> view.proposals().isOpen()));
      org.junit.jupiter.api.Assertions.assertFalse(Files.exists(site.resolve("signal.ae")));
      assertTrue(Files.readString(site.resolve("gate.ae")).contains("[2, 2, 2]"));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static void assertDecisionLabels(Container pane) {
    if (pane instanceof javax.swing.JList<?> list && "proposalFiles".equals(list.getName())) {
      assertDecisionLabelsIn(list);
      return;
    }
    for (Component child : pane.getComponents())
      if (child instanceof Container c) assertDecisionLabels(c);
  }

  private static <T> void assertDecisionLabelsIn(javax.swing.JList<T> list) {
    var row =
        (Container)
            list.getCellRenderer()
                .getListCellRendererComponent(
                    list, list.getModel().getElementAt(0), 0, true, false);
    for (String wanted : java.util.List.of("gate.ae", "Kept", "+1", "−1")) {
      var label =
          java.util.Arrays.stream(row.getComponents())
              .filter(javax.swing.JLabel.class::isInstance)
              .map(javax.swing.JLabel.class::cast)
              .filter(l -> wanted.equals(l.getText()))
              .findFirst()
              .orElseThrow();
      assertTrue(
          label.getWidth() >= label.getPreferredSize().width
              && label.getX() >= 0
              && label.getX() + label.getWidth() <= row.getWidth(),
          wanted + " is clipped");
    }
  }

  private static void awaitProposalLoaded(WorkspaceView view) throws Exception {
    long deadline = System.nanoTime() + 20_000_000_000L;
    while (onEdt(() -> view.proposals().proposal()) == null && System.nanoTime() < deadline)
      Thread.sleep(10);
  }

  private static <T> T onEdt(java.util.function.Supplier<T> read) throws Exception {
    var out = new AtomicReference<T>();
    SwingUtilities.invokeAndWait(() -> out.set(read.get()));
    return out.get();
  }
}
