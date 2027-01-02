package org.assemblyengine.studio.workspace.review;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.event.ActionEvent;
import java.awt.event.MouseEvent;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JTextArea;
import javax.swing.JToggleButton;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.checkpoint.FileChange;
import org.assemblyengine.studio.demo.DemoChanges;
import org.assemblyengine.studio.findings.Findings;
import org.assemblyengine.studio.findings.Findings.Finding;
import org.assemblyengine.studio.lsp.FindingPlace;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic;
import org.assemblyengine.studio.proposal.Review;
import org.assemblyengine.studio.review.ChangeTree;
import org.assemblyengine.studio.shapes.AddressChanges;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.BlockedButtons;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Dates;
import org.assemblyengine.studio.ui.ListRows;
import org.assemblyengine.studio.ui.PaneContent;
import org.assemblyengine.studio.workspace.ReviewScreenshotTest;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// The review pane on its own: what it shows of a review, what a click or a key in it tells its
/// owner, and what its buttons say about the commands they run.
public class ReviewPaneTest {
  private static final Path SITE = Path.of("../demo/sites/neotrains-east").toAbsolutePath();

  private static final class Context implements ActionContext {
    final List<String> ran = new ArrayList<>();
    final Map<String, String> reasons = new HashMap<>();

    @Override
    public void run(String id) {
      ran.add(id);
    }

    @Override
    public String commandLine(String id) {
      return null;
    }

    @Override
    public void status(String text) {}

    @Override
    public String unavailableReason(String id) {
      return reasons.get(id);
    }
  }

  private static final class Heard implements ReviewPane.Host {
    @Override
    public void openProposedKit(java.nio.file.Path file) {}

    final List<ChangeTree.Target> selected = new ArrayList<>();
    final List<ChangeTree.Target> activated = new ArrayList<>();
    final List<String> files = new ArrayList<>();
    final List<Integer> lines = new ArrayList<>();
    final List<Finding> findings = new ArrayList<>();
    final Map<Diagnostic, FindingPlace> related = new HashMap<>();
    final List<ReviewView> views = new ArrayList<>();
    final List<AddressChanges.Change> addresses = new ArrayList<>();

    @Override
    public void changeSelected(ChangeTree.Target target) {
      selected.add(target);
    }

    @Override
    public void changeActivated(ChangeTree.Target target) {
      activated.add(target);
    }

    @Override
    public void fileActivated(Review.FileDiff file, int line) {
      files.add(file.path());
      lines.add(line);
    }

    @Override
    public void findingActivated(Finding finding) {
      findings.add(finding);
    }

    @Override
    public void relatedActivated(Diagnostic diagnostic, FindingPlace place) {
      related.put(diagnostic, place);
    }

    @Override
    public void viewChosen(ReviewView view) {
      views.add(view);
    }

    @Override
    public void addressSelected(AddressChanges.Change change) {
      addresses.add(change);
    }
  }

  private static void onEdt(Body body) throws Exception {
    var failure = new Throwable[1];
    SwingUtilities.invokeAndWait(() -> {
      try {
        StudioTheme.install(Theme.DARK);
        body.run();
      } catch (Throwable thrown) {
        failure[0] = thrown;
      }
    });
    if (failure[0] instanceof Exception e) throw e;
    if (failure[0] instanceof Error e) throw e;
  }

  private interface Body {
    void run() throws Exception;
  }

  static String resource(String name) throws IOException {
    try (var in =
        ReviewPaneTest.class.getResourceAsStream("/org/assemblyengine/studio/diff/" + name)) {
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  /// A review of the demo site: two changed design files, one added and one deleted, and the demo's
  /// design cells before and after.
  public static Review demoReview() throws Exception {
    var files =
        List.of(
            new Review.FileDiff(
                "plots/east.ae",
                FileChange.Kind.CHANGED,
                false,
                true,
                resource("east-before.ae"),
                resource("east-after.ae")),
            new Review.FileDiff(
                "plots/signal.ae",
                FileChange.Kind.ADDED,
                false,
                true,
                null,
                "signal_post lamp {\n  at = [96, 64, -30]\n}\n"),
            new Review.FileDiff(
                "plots/fence.ae",
                FileChange.Kind.DELETED,
                false,
                true,
                "fence rent_line {\n  from = [92, 64, -42]\n}\n",
                null),
            new Review.FileDiff(
                "data/roads/curve.bin", FileChange.Kind.CHANGED, true, false, null, null));
    return new Review(
        3,
        Instant.parse("2026-11-14T10:15:00Z"),
        files,
        Optional.of(DemoChanges.changes(SITE)),
        "",
        Optional.of(DemoChanges.before(SITE)),
        Optional.of(DemoChanges.after(SITE)),
        List.of());
  }

  private static Finding finding(String severity, String code, String message, int line) {
    return new Finding(
        "plots/east.ae", severity, code, null, null, message, "plots/east.ae:" + line + ":3", null);
  }

  @Test
  void aSharedFindingOpensItsChangedPlaceWithoutDuplicatingTheOutsideCount() throws Exception {
    var review = demoReview();
    var changed =
        new FindingPlace(
            Path.of("plots/signal.ae"),
            new Diagnostic.SourceRange(0, 12, 16),
            "Also named lamp.",
            null);
    var unconfirmed =
        new FindingPlace(Path.of("plots/old.ae"), changed.range(), "Earlier link.", null, false);
    var diagnostic =
        new Diagnostic(
            "plots/west.ae",
            2,
            6,
            10,
            1,
            "AE2005",
            "lamp",
            "duplicate_name",
            "Name used twice.",
            null,
            "",
            "",
            null,
            true,
            null,
            null,
            null,
            new Diagnostic.Evidence(2, "First name.", List.of(unconfirmed, changed), null));
    var finding = Findings.fromDiagnostic(diagnostic);
    var reviewed = new ProposedFileCheck.Publication(null, List.of(finding)).forReview(review);
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var heard = new Heard();
      var pane = new ReviewPane(new Context(), heard);
      pane.showAgent(review, 2, Map.of(), "1 finding in the changed files.", null, false, false);
      pane.proposalFiles.setFindings(reviewed, ProposedFileCheck.Standing.CURRENT);
      var row = rows((Container) find(pane, "agentFindings")).getFirst();
      var related = (JButton) find(row, "agentFindingRelated");
      assertEquals("plots/signal.ae:1:13", related.getText());
      related.doClick();
      assertEquals(Map.of(diagnostic, changed), heard.related);
      ((JButton) find(row, "agentFinding")).doClick();
      assertEquals(List.of(finding), heard.findings);
      assertEquals("Findings  1", ((JLabel) find(pane, "agentFindingsTitle")).getText());
      assertEquals(
          "1 finding here also points outside these files.",
          ((JTextComponent) find(pane, "agentFindingsElsewhere")).getText());
      assertEquals(Buttons.Role.SECONDARY, role((JButton) action(pane, "proposal.accept")));
      pane.proposalFiles.setFindings(List.of(finding), 0, ProposedFileCheck.Standing.HELD);
      assertFalse(find(pane, "agentFindingsElsewhere").getParent().isVisible());
    });
  }

  @Test
  void removingADeclarationWithdrawsCleanKeepWhenAnUntouchedFileStillNamesIt() throws Exception {
    var review = demoReview();
    // The deletion of plots/fence.ae leaves a protection in another file naming rent_line.
    var missing =
        Findings.fromDiagnostic(
            new Diagnostic(
                "plots/guard.ae",
                2,
                12,
                21,
                1,
                "AE2490",
                "guard",
                "unknown_element",
                "The protection names a missing element."));
    var failed = new ProposedFileCheck.Publication(null, List.of(missing)).forReview(review);
    var settled = new ProposedFileCheck.EngineState(false, true, false, null);
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = new ReviewPane(new Context(), new Heard());
      pane.showAgent(review, 2, Map.of(), "No findings in the changed files.", null, false, false);
      var keep = (JButton) action(pane, "proposal.accept");
      pane.proposalFiles.setFindings(List.of(), 0, ProposedFileCheck.Standing.CURRENT);
      assertEquals(Buttons.Role.PRIMARY, role(keep));

      var check = ProposedFileCheck.evaluate(settled, failed, null, true);
      pane.proposalFiles.setFindings(failed, check.standing());
      assertEquals(Buttons.Role.SECONDARY, role(keep));
      assertTrue(Buttons.acts(keep));
      assertEquals(
          "1 more outside these files stops a plan.",
          ((JTextComponent) find(pane, "agentFindingsElsewhere")).getText());
      assertFalse(find(pane, "agentFindingsStanding").isVisible());
      assertEquals(
          "No findings in the changed files. Their cells were not checked.", check.message());
      assertEquals(
          ProposalFiles.keepMeaning(0, 1),
          ((JTextComponent) find(pane, "agentKeepMeaning")).getText());
    });
  }

  @Test
  void aKitsErrorInTheChangedFilesLeavesKeepAsTheStep() throws Exception {
    var review = demoReview();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = new ReviewPane(new Context(), new Heard());
      pane.showAgent(review, 2, Map.of(), "1 finding in the changed files.", null, false, false);
      var kit =
          Findings.fromDiagnostic(
              new LanguageServer.Diagnostic(
                  "data/kits/wall.aekit", 0, 0, 1, 1, "AE2602", "", "", "An undeclared role."));

      pane.proposalFiles.setFindings(List.of(kit), 0, ProposedFileCheck.Standing.CURRENT);

      assertEquals(Buttons.Role.PRIMARY, role((JButton) action(pane, "proposal.accept")));
      assertFalse(find(pane, "agentKeepMeaning").isVisible());
    });
  }

  /// An agent's review lists each finding of its files with its code, message and place, and a
  /// click on one opens it. While one stops a plan, Keep changes is offered but not recommended,
  /// and the footer says what keeping does.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void anAgentReviewListsItsFindingsAndStopsRecommendingKeepWhileOneStopsAPlan(Theme theme)
      throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(theme));
    var heard = new Heard();
    var made = new AtomicReference<ReviewPane>();
    var review = demoReview();
    var floating =
        finding(
            "error",
            "AE4090",
            "platform_east is not supported: 21 of its blocks have nothing under them.",
            14);
    var unused = finding("warning", "AE2104", "signal_mast is not used by any element.", 31);
    SwingUtilities.invokeAndWait(() -> {
      var pane = new ReviewPane(new Context(), heard);
      made.set(pane);
      pane.showAgent(review, 2, Map.of(), "2 findings in the changed files.", null, false, false);
      var keep = (JButton) action(pane, "proposal.accept");
      assertFalse(find(pane, "agentFindingSection").isVisible(), "no findings, no list");
      assertEquals(Buttons.Role.SECONDARY, role(keep), "no check is in yet");
      pane.proposalFiles.setFindings(List.of(), 0, ProposedFileCheck.Standing.CURRENT);
      assertEquals(
          Buttons.Role.PRIMARY,
          role(keep),
          "the first current check with nothing that stops a plan recommends Keep");
      assertFalse(find(pane, "agentKeepMeaning").isVisible());

      pane.proposalFiles.setFindings(List.of(unused), 0, ProposedFileCheck.Standing.CURRENT);
      assertTrue(find(pane, "agentFindingSection").isVisible());
      assertEquals(
          Buttons.Role.PRIMARY,
          role(keep),
          "a warning does not stop a plan, so Keep is still the step");
      assertFalse(find(pane, "agentKeepMeaning").isVisible());

      pane.proposalFiles.setFindings(
          List.of(floating, unused), 0, ProposedFileCheck.Standing.CURRENT);
      assertEquals("Findings  2", ((JLabel) find(pane, "agentFindingsTitle")).getText());
      assertEquals(
          Buttons.Role.SECONDARY,
          role(keep),
          "Keep is not the pane's main action while a finding stops a plan");
      assertTrue(Buttons.acts(keep), "and it is still there to choose");
      assertEquals("Keep changes", keep.getText());
      var meaning = (JTextComponent) find(pane, "agentKeepMeaning");
      assertTrue(meaning.isVisible());
      assertEquals(ProposalFiles.keepMeaning(1, 0), meaning.getText());
      assertTrue(meaning.getText().startsWith("1 finding in these files stops a plan."));
    });
    for (var size : List.of(new Dimension(460, 760), new Dimension(300, 760))) {
      ReviewScreenshotTest.shoot("review-agent-findings-" + size.width, theme, made.get(), size);
      SwingUtilities.invokeAndWait(() -> assertFindingsFit(made.get(), size));
    }
    SwingUtilities.invokeAndWait(() -> {
      var pane = made.get();
      var list = (Container) find(pane, "agentFindings");
      var second = rows(list).get(1);
      ((JButton) find(second, "agentFinding")).doClick();
      assertEquals(List.of(unused), heard.findings, "its line opens the finding");
      var message = find(rows(list).get(0), "agentFindingMessage");
      message.dispatchEvent(
          new MouseEvent(message, MouseEvent.MOUSE_CLICKED, 0, 0, 4, 4, 1, false));
      assertEquals(List.of(unused, floating), heard.findings, "and so does its message");

      pane.proposalFiles.setFindings(List.of(unused), 0, ProposedFileCheck.Standing.CURRENT);
      assertEquals(
          Buttons.Role.PRIMARY,
          role((JButton) action(pane, "proposal.accept")),
          "once nothing stops a plan, Keep is the step again");
      assertFalse(find(pane, "agentKeepMeaning").isVisible());
    });
  }

  private static void assertFindingsFit(ReviewPane pane, Dimension size) {
    var list = (Container) find(pane, "agentFindings");
    assertEquals(2, rows(list).size());
    var first = rows(list).get(0);
    var open = (JButton) find(first, "agentFinding");
    var message = (JTextComponent) find(first, "agentFindingMessage");
    assertEquals("AE4090 · plots/east.ae:14:3", open.getText(), "the code and the place");
    assertEquals(
        "platform_east is not supported: 21 of its blocks have nothing under them.",
        message.getText());
    for (var part : List.of(open, message)) {
      var bounds = SwingUtilities.convertRectangle(part.getParent(), part.getBounds(), pane);
      assertTrue(
          bounds.width > 0 && bounds.x >= 0 && bounds.x + bounds.width <= size.width,
          "a finding runs out of the pane at " + size.width + ": " + bounds);
    }
    assertTrue(
        open.getPreferredSize().width <= open.getWidth(),
        "the code and place are not cut short at " + size.width);
    int line = message.getFontMetrics(message.getFont()).getHeight();
    int lines =
        message.getFontMetrics(message.getFont()).stringWidth(message.getText())
                > message.getWidth()
            ? 2
            : 1;
    assertTrue(
        message.getHeight() >= lines * line,
        "the message has the lines it needs at " + size.width + ": " + message.getBounds());
    var keep = find(pane, "agentKeepMeaning");
    var buttons = action(pane, "proposal.accept");
    assertTrue(
        keep.getY() + keep.getHeight() <= buttons.getParent().getY() && keep.getHeight() > 0,
        "what keeping means is whole and above the decision at " + size.width);
  }

  /// The rows of a list of findings, without the gaps between them.
  private static List<Container> rows(Container list) {
    var rows = new ArrayList<Container>();
    for (var child : list.getComponents())
      if (find((Container) child, "agentFinding") != null) rows.add((Container) child);
    return rows;
  }

  /// A change to one file can break another the agent never touched. The review counts the findings
  /// there that stop a plan, offers the way to them, and stops recommending Keep.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void findingsInFilesTheAgentDidNotChangeAreCountedAndStopKeepBeingRecommended(Theme theme)
      throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(theme));
    var context = new Context();
    var made = new AtomicReference<ReviewPane>();
    var review = demoReview();
    SwingUtilities.invokeAndWait(() -> {
      var pane = new ReviewPane(context, new Heard());
      made.set(pane);
      pane.showAgent(review, 2, Map.of(), "No findings in the changed files.", null, false, false);
      pane.proposalFiles.setFindings(List.of(), 2, ProposedFileCheck.Standing.CURRENT);
      assertTrue(find(pane, "agentFindingSection").isVisible());
      assertEquals("Findings  0", ((JLabel) find(pane, "agentFindingsTitle")).getText());
      assertEquals(
          "2 more outside these files stop a plan.",
          ((JTextComponent) find(pane, "agentFindingsElsewhere")).getText());
      var keep = (JButton) action(pane, "proposal.accept");
      assertEquals(Buttons.Role.SECONDARY, role(keep));
      assertTrue(Buttons.acts(keep));
      assertEquals(
          "2 findings outside these files stop a plan. You can still keep the changes. Fix the"
              + " findings before planning the site.",
          ((JTextComponent) find(pane, "agentKeepMeaning")).getText());
      var all = (JButton) find(pane, "agentFindingsAll");
      assertEquals(Actions.get("view.findings").name(), all.getText());
      all.doClick();
      assertEquals(List.of("view.findings"), context.ran, "the way to the other findings");
    });
    for (var size : List.of(new Dimension(460, 760), new Dimension(300, 760)))
      ReviewScreenshotTest.shoot(
          "review-agent-findings-elsewhere-" + size.width, theme, made.get(), size);
    SwingUtilities.invokeAndWait(() -> {
      var pane = made.get();
      var all = find(pane, "agentFindingsAll");
      var box = SwingUtilities.convertRectangle(all.getParent(), all.getBounds(), pane);
      assertTrue(
          box.width > 0 && box.height > 0 && box.x >= 0 && box.x + box.width <= 300,
          "the way to them is inside the pane at 300: " + box);
      pane.proposalFiles.setFindings(List.of(), 0, ProposedFileCheck.Standing.CURRENT);
      assertFalse(find(pane, "agentFindingSection").isVisible());
      assertEquals(Buttons.Role.PRIMARY, role((JButton) action(pane, "proposal.accept")));
    });
    assertEquals("", ProposalFiles.keepMeaning(0, 0));
    assertEquals("1 more outside these files stops a plan.", ProposalFiles.elsewhereText(1));
    assertTrue(
        ProposalFiles.keepMeaning(0, 1).startsWith("1 finding outside these files stops a plan."));
    assertTrue(
        ProposalFiles.keepMeaning(1, 2)
            .startsWith("1 finding in these files and 2 outside them stop a plan."));
    assertTrue(
        ProposalFiles.keepMeaning(3, 1)
            .startsWith("3 findings in these files and 1 outside them stop a plan."));
  }

  /// Most sections of the page are hidden most of the time. They leave no band of empty gaps
  /// between the findings and what the agent saved, and at 300 px the decision under the page
  /// leaves most of the pane to the page.
  @Test
  void hiddenSectionsLeaveNoGapAndTheDecisionLeavesThePageMostOfANarrowPane() throws Exception {
    var made = new AtomicReference<ReviewPane>();
    var review = demoReview();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var pane = new ReviewPane(new Context(), new Heard());
      made.set(pane);
      pane.showAgent(review, 2, Map.of(), "2 findings in the changed files.", null, false, false);
      pane.proposalFiles.setFindings(
          List.of(
              finding("error", "AE4090", "platform_east is not supported.", 14),
              finding("warning", "AE2104", "signal_mast is not used by any element.", 31)),
          0,
          ProposedFileCheck.Standing.CURRENT);
    });
    for (int width : new int[] {300, 460}) {
      ReviewScreenshotTest.shoot(
          "review-agent-layout-" + width, Theme.DARK, made.get(), new Dimension(width, 760));
      SwingUtilities.invokeAndWait(() -> {
        var pane = made.get();
        var section = find(pane, "agentFindingSection");
        var saved = find(pane, "agentApplied");
        assertTrue(saved.isVisible() && saved.getHeight() > 0);
        int under =
            SwingUtilities.convertPoint(saved, 0, 0, pane).y
                - SwingUtilities.convertPoint(section, 0, section.getHeight(), pane).y;
        assertEquals(StudioTheme.px("space-8"), under, "one gap under the findings at " + width);
        var decision = find(pane, "agentDecision");
        assertTrue(
            decision.getHeight() * 5 <= 760 * 2,
            "the decision takes " + decision.getHeight() + " of 760 at " + width);
      });
    }
  }

  /// A check that is running, stopped or of other text takes nothing back: the findings it last
  /// gave stay, with a line saying they may not be current, and Keep stays where it stood. A held
  /// review has no findings to show, and says so.
  @Test
  void aCheckThatIsNotCurrentHoldsWhatWasKnownAndAHeldReviewSaysFindingsAreLeftOut()
      throws Exception {
    onEdt(() -> {
      var pane = new ReviewPane(new Context(), new Heard());
      var floating = finding("error", "AE4090", "platform_east is not supported.", 14);
      pane.showAgent(demoReview(), 2, Map.of(), "Checking the proposed files…", null, false, false);
      var keep = (JButton) action(pane, "proposal.accept");
      var files = pane.proposalFiles;

      files.setFindings(List.of(floating), 3, ProposedFileCheck.Standing.STALE);
      assertFalse(
          find(pane, "agentFindingSection").isVisible(),
          "what a check that is not current says is not shown as known");
      assertEquals(
          Buttons.Role.SECONDARY,
          role(keep),
          "Keep is not recommended before the first check is current");

      files.setFindings(List.of(floating), 1, ProposedFileCheck.Standing.CURRENT);
      assertEquals(Buttons.Role.SECONDARY, role(keep));
      assertFalse(find(pane, "agentFindingsStanding").isVisible());

      // The check starts again and for a moment has nothing to say.
      files.setFindings(List.of(), 0, ProposedFileCheck.Standing.STALE);
      assertEquals(
          Buttons.Role.SECONDARY,
          role(keep),
          "Keep is not recommended again because a check is running");
      assertTrue(find(pane, "agentKeepMeaning").isVisible());
      assertEquals(
          ProposalFiles.keepMeaning(1, 1),
          ((JTextComponent) find(pane, "agentKeepMeaning")).getText());
      assertTrue(find(pane, "agentFindingSection").isVisible());
      assertEquals(1, rows((Container) find(pane, "agentFindings")).size());
      var standing = (JTextComponent) find(pane, "agentFindingsStanding");
      assertTrue(standing.isVisible());
      assertEquals(ProposalFiles.STALE_NOTE, standing.getText());
      assertTrue(standing.getText().contains("some may already be fixed"), standing.getText());

      files.setFindings(List.of(), 0, ProposedFileCheck.Standing.CURRENT);
      assertEquals(
          Buttons.Role.PRIMARY,
          role(keep),
          "a current check with nothing found is what recommends Keep again");
      assertFalse(find(pane, "agentFindingSection").isVisible());

      files.setFindings(List.of(floating), 2, ProposedFileCheck.Standing.HELD);
      assertTrue(find(pane, "agentFindingSection").isVisible());
      assertEquals(ProposalFiles.HELD_NOTE, standing.getText());
      Assertions.assertNotEquals(
          Buttons.Role.PRIMARY,
          role(keep),
          "nothing is known while the changes are held, so Keep is not recommended");
      assertTrue(standing.isVisible());
      assertEquals(0, rows((Container) find(pane, "agentFindings")).size());
      assertFalse(find(pane, "agentFindingsElsewhere").getParent().isVisible());
      assertEquals("Findings", ((JLabel) find(pane, "agentFindingsTitle")).getText());
      assertFalse(find(pane, "agentKeepMeaning").isVisible());
    });
  }

  @Test
  void anAgentRefreshKeepsFindingsForItsCheckpointAndTheNextCheckpointWaitsForItsOwnCheck()
      throws Exception {
    onEdt(() -> {
      var pane = new ReviewPane(new Context(), new Heard());
      var floating = finding("error", "AE4090", "platform_east is not supported.", 14);
      var next = demoReview();
      pane.showAgent(next, 2, Map.of(), "1 finding.", null, false, false);
      var keep = (JButton) action(pane, "proposal.accept");
      var files = pane.proposalFiles;
      files.setFindings(List.of(floating), 0, ProposedFileCheck.Standing.CURRENT);

      pane.showAgent(demoReview(), 2, Map.of(), "Checking the proposed files…", null, false, false);
      files.setFindings(List.of(), 0, ProposedFileCheck.Standing.STALE);
      assertTrue(find(pane, "agentFindingSection").isVisible());
      assertEquals(1, rows((Container) find(pane, "agentFindings")).size());
      assertEquals(Buttons.Role.SECONDARY, role(keep));

      pane.showAgent(
          new Review(
              next.checkpoint() + 1,
              next.created(),
              next.compared(),
              next.design(),
              next.designNote(),
              next.before(),
              next.after(),
              next.annotations(),
              next.beforeUnread(),
              next.afterUnread(),
              next.beforeReadAgain(),
              next.beforeAgain()),
          2,
          Map.of(),
          "Checking the proposed files…",
          null,
          false,
          false);
      files.setFindings(List.of(), 0, ProposedFileCheck.Standing.STALE);
      assertFalse(find(pane, "agentFindingSection").isVisible());
      assertEquals(
          Buttons.Role.SECONDARY, role(keep), "a new review waits for its own first check");
      files.setFindings(List.of(), 0, ProposedFileCheck.Standing.CURRENT);
      assertEquals(Buttons.Role.PRIMARY, role(keep));
    });
  }

  private static Buttons.Role role(JButton button) {
    return Buttons.role(button);
  }

  /// The button of an action in the agent's review.
  private static Component action(Container root, String id) {
    for (var child : root.getComponents()) {
      if (child instanceof JButton button
          && id.equals(button.getClientProperty("studio.actionId"))
          && SwingUtilities.getAncestorOfClass(ProposalFiles.class, button) != null) return child;
      if (child instanceof Container inner) {
        var found = action(inner, id);
        if (found != null) return found;
      }
    }
    return null;
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void newReferencesExplainWhatUndoLeavesAloneInBothReviews(Theme theme) throws Exception {
    var sample = demoReview();
    String path = "data/roads/existing.txt";
    var inputs = new Review.ComparedFiles(sample.files(), Map.of(path, "a".repeat(64)));
    var review =
        new Review(
            sample.checkpoint(),
            sample.created(),
            inputs,
            sample.design(),
            sample.designNote(),
            sample.before(),
            sample.after(),
            sample.annotations());
    var shown = new AtomicReference<ReviewPane>();
    onEdt(() -> {
      StudioTheme.install(theme);
      var pane = new ReviewPane(new Context(), new Heard());
      pane.showReview(review, new ReviewPane.Source("Fit a road", "Paths"));
      var note = (JTextArea) find(pane, "reviewDesignNote");
      assertTrue(note.isVisible());
      assertTrue(note.getText().contains(path));
      pane.showAgent(review, 2, Map.of(), "No findings.", null, false, false);
      var applied = (JTextArea) find(pane, "agentApplied");
      assertTrue(applied.getText().contains(path));
      assertTrue(applied.getText().contains("Undo leaves this existing file in place"));
      shown.set(pane);
    });
    ReviewScreenshotTest.shoot("review-existing-data", theme, shown.get(), new Dimension(340, 760));
  }

  @Test
  void aJobReviewNamesTheSourceAndHidesAgentControls() throws Exception {
    onEdt(() -> {
      var pane = new ReviewPane(new Context(), new Heard());
      pane.showReview(demoReview(), ReviewPane.Source.AGENT);
      assertTrue(find(pane, "reviewAgentControls").isVisible());

      pane.showReview(demoReview(), new ReviewPane.Source("Solve grade", "Earthworks"));

      assertEquals("Solve grade", ((JLabel) find(pane, "reviewSourceTitle")).getText());
      assertEquals("Earthworks", ((JLabel) find(pane, "reviewSourceExtension")).getText());
      assertFalse(find(pane, "reviewAgentControls").isVisible());
      assertEquals("Accept", pane.button("proposal.accept").getText());
      assertEquals("Reject…", pane.button("proposal.reject").getText());
    });
  }

  @Test
  void actionCaptionsFollowTheDecisionsShownInReview() throws Exception {
    var changed = demoReview();
    var unchanged =
        new Review(
            2,
            Instant.EPOCH,
            List.of(),
            Optional.empty(),
            "",
            Optional.empty(),
            Optional.empty(),
            List.of());
    onEdt(() -> {
      var pane = new ReviewPane(new Context(), new Heard());
      pane.showReview(changed, ReviewPane.Source.CHECKPOINT);
      assertEquals("Keep changes", pane.actionCaption("proposal.accept"));
      assertEquals("Restore checkpoint…", pane.actionCaption("proposal.reject"));

      pane.showReview(unchanged, ReviewPane.Source.CHECKPOINT);
      assertEquals("", pane.actionCaption("proposal.reject"));

      pane.showAgent(changed, 2, Map.of(), "", null, false, false);
      assertEquals("Keep changes", pane.actionCaption("proposal.accept"));
      assertEquals("Undo changes…", pane.actionCaption("proposal.reject"));

      pane.showAgent(changed, 2, Map.of(), "", null, true, false);
      assertEquals("Undo changes", pane.actionCaption("proposal.reject"));

      pane.showAgent(unchanged, 2, Map.of(), "", null, false, false);
      assertEquals("", pane.actionCaption("proposal.accept"));
      assertEquals("", pane.actionCaption("proposal.reject"));

      pane.showReview(changed, ReviewPane.Source.JOB);
      assertEquals("", pane.actionCaption("proposal.accept"));
      assertEquals("", pane.actionCaption("proposal.reject"));
    });
  }

  /// A stopped check has its next step as a button under the line, and each button runs the action
  /// it is named for. A line about anything else has no button, and no room kept for one.
  @Test
  void aStoppedCheckHasTheButtonThatChecksAgainBesideItsLine() throws Exception {
    onEdt(() -> {
      var context = new Context();
      var pane = new ReviewPane(context, new Heard());
      pane.showAgent(demoReview(), 2, Map.of(), "Design checks stopped.", null, false, false);
      assertNull(find(pane, "agentCheckStep"));

      pane.showAgent(
          demoReview(),
          2,
          Map.of(),
          "Design checks stopped.",
          "language.retry-design-checks",
          false,
          false);
      var step = (JButton) find(pane, "agentCheckStep");
      assertEquals("Retry design checks", step.getText());
      step.doClick();

      pane.showAgent(
          demoReview(), 2, Map.of(), "Design checks stopped.", "language.restart", false, false);
      assertSame(step, find(pane, "agentCheckStep"));
      assertEquals("Restart engine", step.getText());
      step.doClick();
      assertEquals(List.of("language.retry-design-checks", "language.restart"), context.ran);

      pane.showAgent(demoReview(), 2, Map.of(), "Checking the proposed files…", null, false, false);
      assertNull(find(pane, "agentCheckStep"));
    });
  }

  @Test
  void theButtonsFollowTheActionsAndSayWhyWhenOneIsUnavailable() throws Exception {
    onEdt(() -> {
      var context = new Context();
      context.reasons.put("proposal.accept", "Save the open files first.");
      var pane = new ReviewPane(context, new Heard());
      pane.showReview(demoReview(), ReviewPane.Source.AGENT);

      var accept = pane.button("proposal.accept");
      BlockedButtons.assertInert(accept);
      assertEquals("Save the open files first.", accept.getToolTipText());
      accept.doClick();
      assertEquals(List.of(), context.ran);

      context.reasons.clear();
      pane.refreshActions();
      assertTrue(Buttons.acts(accept));
      assertNull(accept.getToolTipText());
      accept.doClick();
      pane.button("proposal.send-back").doClick();
      pane.button("proposal.reject").doClick();
      assertEquals(
          List.of("proposal.accept", "proposal.send-back", "proposal.reject"), context.ran);
      assertEquals("Keep changes", accept.getText());
      assertEquals("Send back", pane.button("proposal.send-back").getText());
      assertEquals("Undo changes…", pane.button("proposal.reject").getText());
    });
  }

  @Test
  void theResumeBarShowsTheReviewFilesActionWhenRequested() throws Exception {
    onEdt(() -> {
      var context = new Context();
      var pane = new ReviewPane(context, new Heard());
      pane.showReview(demoReview(), ReviewPane.Source.CHECKPOINT);
      var button = (JButton) find(pane, "resumeComparison");
      var bar = SwingUtilities.getAncestorOfClass(PaneContent.class, button);
      assertFalse(bar.isVisible());

      pane.showResumeBar(true);
      assertTrue(bar.isVisible());
      assertEquals("Resume comparison", button.getText());
      assertEquals("proposal.review-files", button.getClientProperty("studio.actionId"));
      button.doClick(0);
      assertEquals(List.of("proposal.review-files"), context.ran);

      pane.showResumeBar(false);
      assertFalse(bar.isVisible());
    });
  }

  @Test
  void showsTheChangesTheFilesAndTheCheckpointOfAReview() throws Exception {
    onEdt(() -> {
      var pane = new ReviewPane(new Context(), new Heard());

      pane.showReview(demoReview(), ReviewPane.Source.CHECKPOINT);

      assertEquals(4, pane.fileList().getModel().getSize());
      assertEquals("Files 4", pane.tabs().getTitleAt(1));
      assertEquals(ListRows.height(), pane.fileList().getFixedCellHeight());
      assertTrue(pane.fileList().getScrollableTracksViewportWidth());
      var files = pane.fileList();
      var row =
          (JComponent)
              files
                  .getCellRenderer()
                  .getListCellRendererComponent(
                      files, files.getModel().getElementAt(0), 0, true, false);
      assertEquals("plots/east.ae · Changed", row.getToolTipText());
      assertEquals(
          "4 files: 2 changed, 1 added, 1 deleted.",
          ((JLabel) find(pane, "reviewSummary")).getText());
      var checkpoint = (JLabel) find(pane, "reviewCheckpoint");
      assertEquals("Checkpoint 3", checkpoint.getText());
      var savedAt = (JLabel) find(pane, "reviewCheckpointSavedAt");
      assertEquals("Saved " + Dates.dayAndTime(pane.review().created()), savedAt.getText());
      var fullDate = "Saved " + Dates.format(pane.review().created());
      assertEquals(fullDate, savedAt.getAccessibleContext().getAccessibleName());
      assertEquals("Checkpoint 3 · " + fullDate, checkpoint.getToolTipText());
      // The first file is ready when the reviewer opens Files.
      assertEquals("plots/east.ae", pane.fileList().getSelectedValue().path());
      assertNull(pane.checkpointComparison());
      pane.tabs().setSelectedIndex(1);
      assertSame(pane.diffView(), pane.checkpointComparison());
      assertNull(find(pane, "reviewDiff"));
      assertTrue(pane.diffView().changeCount() > 0);
      pane.changeTree().select("platform_deck");
      assertEquals("platform_deck", pane.changeTree().selected().orElseThrow().element());
    });
  }

  @Test
  void aFileThatWasAddedOrDeletedShowsAsAllAddedOrAllRemovedAndANonTextFileSaysSo()
      throws Exception {
    onEdt(() -> {
      var pane = new ReviewPane(new Context(), new Heard());
      pane.showReview(demoReview(), ReviewPane.Source.CHECKPOINT);
      pane.tabs().setSelectedIndex(1);

      pane.selectFile("plots/signal.ae");
      assertEquals(1, pane.diffView().changeCount());
      pane.selectFile("plots/fence.ae");
      assertEquals(1, pane.diffView().changeCount());
      pane.selectFile("data/roads/curve.bin");
      assertNull(pane.diffView());
      assertNull(find(pane, "reviewNoDiff"));
      assertTrue(
          ((JTextArea) find((Container) pane.checkpointComparison(), "reviewNoDiff"))
              .getText()
              .contains("isn’t text, so Studio can’t show a line-by-line comparison."));
    });
  }

  @Test
  void activatingAFileTellsItsOwnerWhereItsFirstChangeIs() throws Exception {
    onEdt(() -> {
      var heard = new Heard();
      var pane = new ReviewPane(new Context(), heard);
      pane.showReview(demoReview(), ReviewPane.Source.CHECKPOINT);
      pane.selectFile("plots/east.ae");

      pane.fileList()
          .getActionMap()
          .get("activateFile")
          .actionPerformed(new ActionEvent(pane.fileList(), 0, "activateFile"));

      assertEquals(List.of("plots/east.ae"), heard.files);
      assertEquals(
          ReviewPane.firstChangedLine(pane.review().files().getFirst()), heard.lines.getFirst());
      assertTrue(heard.lines.getFirst() > 1);
    });
  }

  @Test
  void theFirstChangedLineIsInTheFileAsItIsNow() {
    var changed =
        new Review.FileDiff(
            "a.ae",
            FileChange.Kind.CHANGED,
            false,
            true,
            "one\ntwo\nthree\n",
            "one\ntwo\n3\nfour\n");
    var removedOnly =
        new Review.FileDiff(
            "a.ae", FileChange.Kind.CHANGED, false, true, "one\ntwo\nthree\n", "one\nthree\n");
    var added = new Review.FileDiff("a.ae", FileChange.Kind.ADDED, false, true, null, "x\ny\n");
    var deleted = new Review.FileDiff("a.ae", FileChange.Kind.DELETED, false, true, "x\n", null);

    assertEquals(3, ReviewPane.firstChangedLine(changed));
    assertEquals(2, ReviewPane.firstChangedLine(removedOnly));
    assertEquals(1, ReviewPane.firstChangedLine(added));
    assertEquals(1, ReviewPane.firstChangedLine(deleted));
  }

  @Test
  void aClickOnAChangeIsHeardAndAProgrammaticSelectionIsNot() throws Exception {
    onEdt(() -> {
      var heard = new Heard();
      var pane = new ReviewPane(new Context(), heard);
      pane.showReview(demoReview(), ReviewPane.Source.CHECKPOINT);
      heard.selected.clear();

      pane.changeTree().select("platform_deck");
      assertEquals(1, heard.selected.size());
      assertEquals("platform_deck", heard.selected.getFirst().element());

      // A click in the 3D view selects the row without moving the camera back to it.
      pane.selectElementQuietly("east_approach");
      assertEquals(1, heard.selected.size());
      assertEquals("east_approach", pane.changeTree().selected().orElseThrow().element());
    });
  }

  @Test
  void theCommentIsAboutWhatIsSelectedInTheTabThatShowsAndEmptyWhenBlank() throws Exception {
    onEdt(() -> {
      var pane = new ReviewPane(new Context(), new Heard());
      pane.showReview(demoReview(), ReviewPane.Source.AGENT);
      assertTrue(pane.comment().isEmpty(), "no text, no comment");

      pane.commentArea().setText("  Lower the deck.  ");
      pane.changeTree().select("platform_deck");
      pane.tabs().setSelectedIndex(0);
      var onElement = pane.comment().orElseThrow();
      assertEquals("Lower the deck.", onElement.text());
      assertEquals(Optional.of("platform_deck"), onElement.element());
      assertEquals(Optional.empty(), onElement.file());
      assertEquals(
          "About element platform_deck", ((JTextComponent) find(pane, "reviewAbout")).getText());

      pane.tabs().setSelectedIndex(1);
      pane.selectFile("plots/east.ae");
      var onFile = pane.comment().orElseThrow();
      assertEquals(Optional.empty(), onFile.element());
      assertEquals(Optional.of("plots/east.ae"), onFile.file());
      assertTrue(onFile.line().orElseThrow() > 1);
      assertEquals("About plots/east.ae", ((JTextComponent) find(pane, "reviewAbout")).getText());

      pane.tabs().setSelectedIndex(2);
      var whole = pane.comment().orElseThrow();
      assertEquals(Optional.empty(), whole.element());
      assertEquals(Optional.empty(), whole.file());
      assertEquals(
          "About the whole proposal", ((JTextComponent) find(pane, "reviewAbout")).getText());

      pane.clearComment();
      assertTrue(pane.comment().isEmpty());
    });
  }

  @Test
  void aNewReviewKeepsTheSelectedFileTheTabAndTheCommentWhereTheyWere() throws Exception {
    onEdt(() -> {
      var pane = new ReviewPane(new Context(), new Heard());
      pane.showReview(demoReview(), ReviewPane.Source.AGENT);
      pane.tabs().setSelectedIndex(1);
      pane.selectFile("plots/fence.ae");
      pane.commentArea().setText("keep me");

      pane.showReview(demoReview(), ReviewPane.Source.AGENT);

      assertEquals("plots/fence.ae", pane.fileList().getSelectedValue().path());
      assertEquals(1, pane.tabs().getSelectedIndex());
      assertEquals("keep me", pane.commentArea().getText());
    });
  }

  @Test
  void checkpointRefreshKeepsTheSelectedHunkAndFallsBackWhenItsFileDisappears() throws Exception {
    onEdt(() -> {
      var pane = new ReviewPane(new Context(), new Heard());
      var review = demoReview();
      pane.showReview(review, ReviewPane.Source.CHECKPOINT);
      pane.tabs().setSelectedIndex(1);
      pane.selectFile("plots/signal.ae");
      var diff = pane.diffView();
      assertTrue(diff.nextChange());

      pane.showReview(demoReview(), ReviewPane.Source.CHECKPOINT);

      assertSame(diff, pane.diffView());
      assertEquals(1, diff.currentChange());
      var updated =
          new Review(
              review.checkpoint(),
              review.created(),
              List.of(review.files().getFirst()),
              review.design(),
              review.designNote(),
              review.before(),
              review.after(),
              List.of());
      pane.showReview(updated, ReviewPane.Source.CHECKPOINT);
      assertEquals("plots/east.ae", pane.fileList().getSelectedValue().path());
      assertNotNull(pane.diffView());
    });
  }

  @Test
  void checkpointDefaultsToFilesAndKeepsAnExplicitTabWhenCellEvidenceArrives() throws Exception {
    onEdt(() -> {
      var pane = new ReviewPane(new Context(), new Heard());
      pane.showNone(true);
      assertEquals("Checkpoint saved", ((JLabel) find(pane, "reviewNoneTitle")).getText());
      assertEquals("Review changes", ((JButton) find(pane, "reviewEmptyNext")).getText());
      var review = demoReview();
      String reason = "No world snapshot is chosen for design checks.";
      pane.showReview(
          review.withDesign(Optional.empty(), reason, Optional.empty()),
          ReviewPane.Source.CHECKPOINT);
      assertEquals(1, pane.tabs().getSelectedIndex());
      assertSame(pane.diffView(), pane.checkpointComparison());
      var note = (JTextComponent) find(pane, "reviewDesignNote");
      assertEquals(reason, note.getText());
      assertFalse(pane.changeTree().isVisible());
      assertEquals(reason, pane.tabs().getToolTipTextAt(0));

      pane.tabs().setSelectedIndex(0);
      pane.showReview(review, ReviewPane.Source.CHECKPOINT);
      assertEquals(0, pane.tabs().getSelectedIndex());
      assertTrue(pane.changeTree().isVisible());
      pane.showReview(
          review.withDesign(Optional.empty(), reason, Optional.empty()),
          ReviewPane.Source.CHECKPOINT);
      assertEquals(0, pane.tabs().getSelectedIndex());
      assertEquals(reason, note.getText());
      assertFalse(pane.changeTree().isVisible());
    });
  }

  @Test
  void theViewButtonsChooseTheViewAndAreOffWhenThereAreNoCellsToShow() throws Exception {
    onEdt(() -> {
      var heard = new Heard();
      var context = new Context();
      var pane = new ReviewPane(context, heard);
      pane.showReview(demoReview(), ReviewPane.Source.CHECKPOINT);

      pane.chooseView(ReviewView.BEFORE);
      pane.chooseView(ReviewView.AFTER);
      pane.chooseView(ReviewView.CHANGES);
      assertEquals(List.of(ReviewView.BEFORE, ReviewView.AFTER, ReviewView.CHANGES), heard.views);

      var noCheckpointCells =
          new Review(
              3,
              Instant.parse("2026-11-14T10:15:00Z"),
              List.of(),
              Optional.empty(),
              "The engine has not provided cells yet.",
              Optional.empty(),
              Optional.empty(),
              List.of());
      heard.views.clear();
      pane.showReview(noCheckpointCells, ReviewPane.Source.CHECKPOINT);
      pane.chooseView(ReviewView.BEFORE);
      pane.chooseView(ReviewView.AFTER);

      assertEquals(List.of(), heard.views, "nothing to show, so nothing is chosen");
      assertEquals(ReviewView.CHANGES, pane.view());
      assertFalse(((JToggleButton) find(pane, "reviewViewBefore")).isEnabled());
      assertFalse(((JToggleButton) find(pane, "reviewViewAfter")).isEnabled());
      assertTrue(((JTextArea) find(pane, "reviewDesignNote")).isVisible());
      assertEquals("No design file has changed.", ((JLabel) find(pane, "reviewSummary")).getText());
      var files = (JButton) find(pane, "reviewFilesButton");
      assertFalse(files.isVisible(), "The Files tab is the checkpoint's file navigator.");
      var engine = (JButton) find(pane, "reviewEngineSettings");
      assertTrue(engine.isVisible());
      assertTrue(Buttons.acts(engine));
      engine.doClick();
      assertEquals(List.of("engine.settings"), context.ran);
    });
  }

  private static Component find(Container root, String name) {
    for (var child : root.getComponents()) {
      if (name.equals(child.getName())) return child;
      if (child instanceof Container container) {
        var found = find(container, name);
        if (found != null) return found;
      }
    }
    return null;
  }
}
