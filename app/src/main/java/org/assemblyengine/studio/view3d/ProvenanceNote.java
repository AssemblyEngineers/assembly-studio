package org.assemblyengine.studio.view3d;

import java.awt.Dimension;
import javax.swing.JLabel;
import org.assemblyengine.studio.theme.StudioTheme;

/// Where the scene's data comes from, in the readout's trailing corner.
///
/// It is always true and rarely news, so it stands with the coordinates rather than over the view.
/// It says the whole sentence only where the readout keeps its own room.
final class ProvenanceNote extends JLabel {
  private String brief = "";
  private String full = "";

  ProvenanceNote() {
    setName("previewProvenance");
    setFont(StudioTheme.font("ui-small"));
    StudioTheme.fg(this, "text-muted");
    setVisible(false);
  }

  void say(String brief, String full) {
    this.brief = brief;
    this.full = full;
    setToolTipText(full);
    getAccessibleContext().setAccessibleName(full);
    setText(brief);
    setVisible(!full.isEmpty());
  }

  // The parent asks for this before it places the row, so the choice is made here. Making it once
  // the row has bounds would leave the text of the previous width until something else laid it out.
  @Override
  public Dimension getPreferredSize() {
    var row = getParent();
    int room =
        row == null ? 0 : row.getWidth() - StudioTheme.px("layout-preview-compact-min-width");
    String next = getFontMetrics(getFont()).stringWidth(full) <= room ? full : brief;
    if (!next.equals(getText())) setText(next);
    return super.getPreferredSize();
  }
}
