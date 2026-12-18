package org.assemblyengine.studio.workspace.worldchange;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.SiteActions;
import org.assemblyengine.studio.actions.SiteActions.SiteAction;
import org.assemblyengine.studio.serve.RollbackComparison;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.StatusBar;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.Phase;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.State;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// A finished Apply or Roll back is kept in the status bar as a result only once nothing more can
/// settle it. Until then it says what is still uncertain and offers what settles it.
class OperationNoticesTest {
  private static final String VERIFY = OperationVerificationCommand.ID;
  private static final String TEXT = "Applied on sandbox. 1 of 2 receipts were not checked.";

  @BeforeAll
  static void installTheme() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
  }

  @ParameterizedTest
  @EnumSource(
      value = Phase.class,
      names = {"DEFERRED", "INCOMPLETE", "DIFFERENCES", "REFRESHING", "VERIFYING"})
  void anOutcomeACheckCouldStillSettleIsNeverKept(Phase phase) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var bar = new Bar();
      bar.notices.changed(new State(null, phase, null, List.of("r-2"), TEXT));
      assertEquals(TEXT, bar.status.message());
      assertFalse(bar.status.hasAction(StatusBar.DISMISS), phase + " must not read as settled");
      switch (phase) {
        case DIFFERENCES -> assertEquals("Open Run", bar.status.actionLabel("view.runs"));
        case REFRESHING, VERIFYING -> assertFalse(bar.status.hasAction(VERIFY));
        default -> {
          assertEquals("Check completed operation", bar.status.actionLabel(VERIFY));
          bar.status.runAction(VERIFY);
          assertEquals(List.of(VERIFY), bar.ran);
        }
      }
    });
  }

  @Test
  void aFailedReadCheckOrComparisonIsAProblemWithItsRetry() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var bar = new Bar();
      bar.notices.changed(new State(null, Phase.READ_FAILED, null, List.of(), TEXT));
      assertEquals("Check completed operation", bar.status.actionLabel(VERIFY));
      bar.notices.changed(new State(null, Phase.COMPARISON_FAILED, null, List.of(), TEXT));
      assertEquals("Retry rollback comparison", bar.status.actionLabel(VERIFY));
      assertFalse(bar.status.hasAction(StatusBar.DISMISS));
    });
  }

  @Test
  void onlyAMatchOrAnOutcomeNothingCanCheckFurtherIsKept() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var bar = new Bar();
      bar.notices.changed(new State(null, Phase.MATCH, null, List.of(), "All 2 receipts match."));
      assertTrue(bar.status.hasAction(StatusBar.DISMISS));
      var unchecked = "Applied on sandbox. Nothing more can be checked.";
      bar.notices.changed(new State(null, Phase.INCOMPLETE, null, List.of(), unchecked));
      assertEquals(unchecked, bar.status.message());
      assertTrue(bar.status.hasAction(StatusBar.DISMISS));
    });
  }

  @Test
  void aRollbackIsKeptOnlyWhenItsComparisonMatchedInFull() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var bar = new Bar();
      bar.notices.changed(
          rolledBack(new RollbackComparison.Compared("a:b", 1, 2, 0, 1, List.of())));
      assertFalse(bar.status.hasAction(StatusBar.DISMISS), "positions were left alone");
      assertFalse(bar.status.hasAction("studio.results"));

      bar.actions.register(SiteAction.of("studio.results", "Results", () -> {}));
      bar.notices.changed(rolledBack(null));
      assertFalse(bar.status.hasAction(StatusBar.DISMISS), "no comparison was made");
      assertEquals("Results", bar.status.actionLabel("studio.results"));

      bar.notices.changed(
          rolledBack(new RollbackComparison.Compared("a:b", 1, 2, 0, 0, List.of())));
      assertTrue(bar.status.hasAction(StatusBar.DISMISS));
    });
  }

  private static State rolledBack(RollbackComparison.Compared compared) {
    return new State(
        null,
        Phase.ROLLED_BACK,
        null,
        List.of(),
        List.of(),
        "Rolled back on sandbox.",
        Optional.ofNullable(compared));
  }

  /// A status bar the notices write to, and the commands they run.
  private static final class Bar {
    private final StatusBar status = new StatusBar();
    private final SiteActions actions = new SiteActions();
    private final List<String> ran = new ArrayList<>();
    private final OperationNotices notices = new OperationNotices(status, null, actions, ran::add);
  }
}
