package org.assemblyengine.studio.view3d;

import java.awt.BorderLayout;
import java.util.Optional;
import javax.swing.JComponent;
import org.assemblyengine.studio.proposal.Review;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.PaneContent;
import org.assemblyengine.studio.ui.ProblemDetails;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;

/// What there is to say about the cells of one side of a review, such as why they are missing. It
/// takes no room while there is nothing to say, and shows whichever side the view is on.
final class ReviewSideNote extends StudioPanel {
  private final String name;
  private final Prose explanation = Prose.small("", "text-secondary");
  // The exact answer behind missing cells, under Details; empty while there is none.
  private final JComponent details = new StudioPanel(new BorderLayout());
  private Optional<Review.Unread> shownUnread = Optional.empty();

  /// @param name starts the names of this note's components
  ReviewSideNote(String title, String name) {
    super(new BorderLayout());
    this.name = name;
    setName(name + "Note");
    details.setOpaque(false);
    details.setVisible(false);
    var content =
        PaneContent.header(
            Ui.stack(StudioTheme.px("space-4"), Ui.title(title), explanation, details));
    StudioTheme.bg(content, "surface-header");
    add(content);
    setVisible(false);
  }

  /// @param cellsKnown whether the side's cells were read
  /// @param missing why they were not
  /// @param caution what to know about cells that were, or blank
  /// @param unread the exact answer behind missing cells
  void show(boolean cellsKnown, String missing, String caution, Optional<Review.Unread> unread) {
    var say = cellsKnown ? caution : missing;
    explanation.setText(say);
    explanation.setToolTipText(say.isBlank() ? null : say);
    showDetails(
        cellsKnown
            ? Optional.empty()
            : unread.filter(u -> !u.detail().isBlank() && !u.detail().equals(u.reason())));
    setVisible(!say.isBlank());
  }

  private void showDetails(Optional<Review.Unread> unread) {
    if (unread.equals(shownUnread)) return;
    shownUnread = unread;
    details.removeAll();
    unread.ifPresent(u -> details.add(ProblemDetails.prose(name + "CellsDetails", u.detail())));
    details.setVisible(unread.isPresent());
    details.revalidate();
  }

  /// What the note says, or empty while it says nothing.
  String says() {
    return isVisible() ? explanation.getText() : "";
  }

  /// The exact answer under Details, or empty when there is none.
  String detailsText() {
    return shownUnread.map(Review.Unread::detail).orElse("");
  }
}
