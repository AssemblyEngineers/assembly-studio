package org.assemblyengine.studio.workspace.review;

import static org.assemblyengine.studio.workspace.ReviewScreenshotTest.shoot;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.findings.Findings;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// The review pane on its own in each theme: with no proposal, with the demo's edit under review on
/// each of its tabs, and with a stopped check of the proposed files. The images are for looking at;
/// the assertions say each one painted something.
public class ReviewPaneScreenshotTest {
  private static final Path DEMO = Path.of("..", "demo", "sites", "neotrains-east");

  static ReviewPane pane() throws Exception {
    return pane(null);
  }

  /// A pane whose Accept is blocked by `acceptNotice`, as an open design file blocks a review set,
  /// or an ordinary one when it is null.
  static ReviewPane pane(String acceptNotice) throws Exception {
    var out = new AtomicReference<ReviewPane>();
    SwingUtilities.invokeAndWait(() -> out.set(ReviewTestHooks.newPane(acceptNotice)));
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
    var check =
        ProposedFileCheck.evaluate(
            new ProposedFileCheck.EngineState(false, false, true, stop), 0, 0, null);
    var review = ReviewPaneTest.demoReview();
    SwingUtilities.invokeAndWait(() ->
        pane.showAgent(
            review, 2, java.util.Map.of(), check.message(), check.action(), false, false));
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
}
