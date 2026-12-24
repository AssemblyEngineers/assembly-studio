package org.assemblyengine.studio.workspace.review;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.proposal.Proposal;
import org.assemblyengine.studio.proposal.SolverAcceptance;
import org.assemblyengine.studio.proposal.SolverOffer;
import org.assemblyengine.studio.serve.JobClient;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.BlockedButtons;
import org.assemblyengine.studio.workspace.JobSite;
import org.assemblyengine.studio.workspace.ReviewScreenshotTest;
import org.assemblyengine.studio.workspace.run.JobReport;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// The review pane over solver job results in all three themes.
class JobResultScreenshotTest {
  @TempDir Path temporary;
  private static final Instant RECEIVED = Instant.parse("2026-11-20T08:24:00Z");
  private static final ReviewPane.Source SOURCE =
      new ReviewPane.Source("Solve crossing", "Example solver");

  @ParameterizedTest
  @EnumSource(Theme.class)
  void aResultUnderReview(Theme theme) throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(theme));
    var site = JobSite.create(temporary);
    var channel = JobSite.channel(site, false);
    var result = new JobClient(channel).result(JobSite.DONE).get();
    shoot(theme, site, result, "review-job-result");
    Files.delete(site.resolve(JobSite.SOLUTION));
    shoot(theme, site, result, "review-missing-solve-file");
    Files.write(site.resolve(JobSite.SOLUTION), JobSite.BYTES);
    var acceptedPane = ReviewPaneScreenshotTest.pane();
    SwingUtilities.invokeAndWait(() ->
        acceptedPane.showAcceptedSolve(
            new Proposal.AcceptedSolve(Path.of(JobSite.DATA), false, RECEIVED)));
    ReviewScreenshotTest.shoot(
        "review-accepted-solve", theme, acceptedPane, new Dimension(460, 620));
    var previous = site.resolve(JobSite.DATA);
    Files.createDirectories(previous.getParent());
    Files.write(previous, new byte[4096]);
    var kept = site.resolve("data/stores/org.example.solver/crossing/ground.bin");
    Files.createDirectories(kept.getParent());
    byte[] unchanged = new byte[1_200_000];
    Files.write(kept, unchanged);
    var longPath = "crossing/ground_profile_samples_for_the_northern_approach.bin";
    channel.enableStore(site, Map.of("crossing/ground.bin", unchanged, longPath, new byte[8200]));
    shoot(theme, site, new JobClient(channel).result(JobSite.DONE).get(), "review-solver-store");
  }

  /// The proposals of one solve of everything out of date, listed in solve order with one Accept
  /// and one Reject for them all.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void aReviewSetUnderReview(Theme theme) throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(theme));
    var entries = setEntries();
    var pane = ReviewPaneScreenshotTest.pane();
    SwingUtilities.invokeAndWait(() -> pane.showStoreSet(entries));
    ReviewScreenshotTest.shoot("review-solve-set", theme, pane, new Dimension(460, 620));
    SwingUtilities.invokeAndWait(() -> {
      var labels = new ArrayList<JLabel>();
      collectLabels(pane, labels);
      // Plant: listing the entries in any other order than the run's fails this.
      Assertions.assertEquals(
          List.of("1. trunk", "2. bridge", "3. cut"),
          labels.stream()
              .filter(label -> "reviewSetElement".equals(label.getName()))
              .map(JLabel::getText)
              .toList());
      var buttons = new ArrayList<javax.swing.JButton>();
      collectButtons(pane, buttons);
      // One Accept and one Reject decide the whole set; no proposal has its own.
      Assertions.assertEquals(
          1L, buttons.stream().filter(b -> "reviewSolveAccept".equals(b.getName())).count());
      Assertions.assertEquals(
          1L, buttons.stream().filter(b -> "reviewSolveReject".equals(b.getName())).count());
      Assertions.assertFalse(
          named(pane, "reviewSetAcceptBlocked").isVisible(), "nothing blocks Accept here");
    });
  }

  /// A review set whose Accept waits for the builder to close a design file says so beside the
  /// buttons, not only in Accept's tooltip.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void aReviewSetBlockedByAnOpenDesignFile(Theme theme) throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(theme));
    var entries = setEntries();
    var notice = "Close design.ae to accept. These solves were made from the saved file.";
    var pane = ReviewPaneScreenshotTest.pane(notice);
    SwingUtilities.invokeAndWait(() -> pane.showStoreSet(entries));
    ReviewScreenshotTest.shoot("review-solve-set-blocked", theme, pane, new Dimension(460, 620));
    SwingUtilities.invokeAndWait(() -> {
      // Plant: hiding the notice leaves the reason only in a tooltip.
      var shown = named(pane, "reviewSetAcceptBlocked");
      for (Component c = shown; c != null && c != pane; c = c.getParent())
        Assertions.assertTrue(c.isVisible(), "hidden by " + c);
      var at = SwingUtilities.convertRectangle(shown.getParent(), shown.getBounds(), pane);
      Assertions.assertTrue(
          at.y >= 0 && at.y + at.height <= pane.getHeight(), "inside the pane: " + at);
      Assertions.assertEquals(notice, ((javax.swing.text.JTextComponent) shown).getText());
      Assertions.assertTrue(shown.getHeight() > 0, "the notice has room to be read");
      var buttons = new ArrayList<javax.swing.JButton>();
      collectButtons(pane, buttons);
      var accept =
          buttons.stream().filter(b -> "reviewSolveAccept".equals(b.getName())).findFirst();
      BlockedButtons.assertInert(accept.orElseThrow());
    });
  }

  private static Component named(Component root, String name) {
    if (name.equals(root.getName())) return root;
    if (root instanceof Container container)
      for (var child : container.getComponents()) {
        var found = named(child, name);
        if (found != null) return found;
      }
    return null;
  }

  private List<ReviewPane.SetEntry> setEntries() throws Exception {
    var site = Files.createDirectories(temporary.resolve("chain")).toRealPath();
    var chain = List.of("trunk", "bridge", "cut");
    var set =
        (org.assemblyengine.studio.serve.StaleSolveEvents.ReviewSet)
            org.assemblyengine.studio.serve.StaleSolveEvents.parse(
                org.assemblyengine.studio.StaleSetSite.create(site, chain).stdout(), 0);
    var entries = new ArrayList<ReviewPane.SetEntry>();
    for (var job : set.jobs()) {
      var result = job.result().orElseThrow();
      var offer =
          SolverOffer.decode(
              site,
              job.id(),
              job.component(),
              new JobClient.Binding("design.ae", job.element(), java.util.Set.of("solved")),
              result);
      entries.add(
          new ReviewPane.SetEntry(
              job.element(),
              new ReviewPane.Source(job.element(), job.component()),
              JobReport.of(result, RECEIVED),
              offer.store(),
              new SolverAcceptance(site).preview(offer),
              new SolverAcceptance(site).designTexts(List.of(offer)).getFirst()));
    }
    return entries;
  }

  private static void collectButtons(Component c, List<javax.swing.JButton> found) {
    // Only what is on screen: a card the pane does not show keeps its own buttons.
    if (!c.isVisible()) return;
    if (c instanceof javax.swing.JButton button) found.add(button);
    if (c instanceof Container parent)
      for (var child : parent.getComponents()) collectButtons(child, found);
  }

  private void shoot(Theme theme, Path site, JobClient.Result result, String name)
      throws Exception {
    var offer =
        SolverOffer.decode(site, JobSite.DONE, "org.example.solver", JobSite.BINDING, result);
    var files = new SolverAcceptance(site).preview(offer);
    var designs = new SolverAcceptance(site).designTexts(List.of(offer)).getFirst();
    var pane = ReviewPaneScreenshotTest.pane();
    SwingUtilities.invokeAndWait(() ->
        pane.showStore(SOURCE, JobReport.of(result, RECEIVED), offer, files, designs, null, false));
    ReviewScreenshotTest.shoot(name, theme, pane, new Dimension(460, 620));
    if (name.equals("review-solver-store"))
      SwingUtilities.invokeAndWait(() -> {
        var labels = new ArrayList<JLabel>();
        collectLabels(pane, labels);
        var states =
            labels.stream().filter(label -> "solveFileStatus".equals(label.getName())).toList();
        Assertions.assertEquals(
            List.of("Replaces existing file", "Unchanged", "New"),
            states.stream().map(JLabel::getText).toList());
        Assertions.assertEquals(
            List.of(
                "Before 4.1 KB · Proposed 6 B",
                "Before 1.2 MB · Proposed 1.2 MB",
                "Proposed 8.2 KB"),
            labels.stream()
                .filter(label -> "solveFileSizes".equals(label.getName()))
                .map(JLabel::getText)
                .toList());
        Assertions.assertEquals(
            1L, states.stream().map(label -> label.getX() + label.getWidth()).distinct().count());
        var paths = new ArrayList<javax.swing.text.JTextComponent>();
        collectPaths(pane, paths);
        var longName =
            paths.stream()
                .filter(text ->
                    "solveFilePath".equals(text.getName())
                        && text.getToolTipText().endsWith("northern_approach.bin"))
                .findFirst()
                .orElseThrow();
        // A file's name is never cut: a long one wraps onto a second line.
        Assertions.assertFalse(longName.getText().contains("…"), longName.getText());
        Assertions.assertEquals(
            "ground_profile_samples_for_the_northern_approach.bin",
            longName.getText().replace("crossing/", "").replace("\n", ""));
      });
  }

  private static void collectPaths(Component c, List<javax.swing.text.JTextComponent> found) {
    if (c instanceof javax.swing.text.JTextComponent text) found.add(text);
    if (c instanceof Container parent)
      for (var child : parent.getComponents()) collectPaths(child, found);
  }

  private static void collectLabels(Component c, List<JLabel> labels) {
    if (c instanceof JLabel label) labels.add(label);
    if (c instanceof Container parent)
      for (var child : parent.getComponents()) collectLabels(child, labels);
  }
}
