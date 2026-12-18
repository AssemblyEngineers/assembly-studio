package org.assemblyengine.studio.workspace.findings;

import java.util.List;
import java.util.function.Consumer;
import javax.swing.JButton;
import javax.swing.JComponent;
import org.assemblyengine.studio.findings.Findings.Finding;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.inspector.DesignMessage;

/// The findings package's test seams, for tests of the window and its panes in other packages. The
/// seams stay package-private in the findings package, so main code outside it cannot reach them.
public final class FindingsTestHooks {
  private FindingsTestHooks() {}

  /// The fix review's action ids.
  public static final String REVIEW = FindingFixPresenter.REVIEW;

  public static final String APPLY = FindingFixPresenter.APPLY;
  public static final String SOURCE = FindingFixPresenter.SOURCE;
  public static final String CLOSE = FindingFixPresenter.CLOSE;

  /// The class of an inline finding card, for finding one in a window.
  public static final Class<? extends JComponent> CARD = FindingCard.class;

  /// The class of the fix review's comparison, for finding one in a window.
  public static final Class<? extends JComponent> COMPARISON = FindingFixComparison.class;

  /// What a test reads from a row of the findings list.
  public record RowView(
      Finding finding, String source, LocalCommandRuns.Entry run, boolean live, String place) {}

  public static boolean isRow(Object value) {
    return value instanceof AllFindings.Row;
  }

  public static RowView row(Object value) {
    var row = (AllFindings.Row) value;
    return new RowView(row.finding(), row.source(), row.run(), row.live(), row.place());
  }

  public static JComponent surface(AllFindings findings) {
    return findings.surface();
  }

  public static List<Finding> live(AllFindings findings) {
    return findings.live();
  }

  public static List<Finding> navigable(AllFindings findings) {
    return findings.navigable();
  }

  public static Finding selectedLiveFinding(AllFindings findings) {
    return findings.selectedLiveFinding();
  }

  public static List<String> countChips(AllFindings findings) {
    return findings.countChips();
  }

  public static JComponent listFocusTarget(AllFindings findings) {
    return findings.listFocusTarget();
  }

  public static boolean dismissIfOpen(boolean open, Runnable dismiss) {
    return AllFindings.dismissIfOpen(open, dismiss);
  }

  public static JComponent card(DesignMessage message, Runnable close, Consumer<String> run) {
    var card = new FindingCard(message, close);
    card.bindFindingKeys(run);
    return card;
  }

  public static JButton controlsFocusTarget(JComponent comparison) {
    return ((FindingFixComparison) comparison).controlsFocusTarget();
  }
}
