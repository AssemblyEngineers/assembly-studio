package org.assemblyengine.studio.view3d;

import java.awt.Dimension;
import java.util.function.IntSupplier;
import javax.swing.JButton;
import javax.swing.JLabel;
import org.assemblyengine.studio.lsp.DesignState;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.PaneContent;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.jspecify.annotations.Nullable;

/// The warning above a scene that still shows geometry from an earlier check.
final class OlderPreviewNotice extends StudioPanel {
  record Caption(String text, String help) {
    static Caption describing(boolean cells, boolean shapes, boolean starting, DesignState state) {
      String subject = shapes ? cells ? "Shapes and cells" : "Shapes" : "Cells";
      // Restarting the engine doesn't change the design.
      return starting
          ? new Caption(
              subject + " from the last check while the engine starts",
              subject + " update when the engine is ready.")
          : new Caption(subject + " from before your last change", state.olderTooltip(subject));
    }
  }

  enum FindingLink {
    BLOCKING("scene.open-blocking-finding", "Show finding"),
    ALL("view.findings", "Show findings");

    private final String id;
    private final String label;

    FindingLink(String id, String label) {
      this.id = id;
      this.label = label;
    }
  }

  private final JLabel icon =
      new JLabel(Icons.get("warning", StudioTheme.px("icon-md"), "warning-text"));
  private final Prose caption = Prose.small("", "warning-text");
  private final JButton source = Buttons.link(FindingLink.BLOCKING.label, Buttons.Height.COMPACT);
  private final int iconGap = StudioTheme.px("space-6");
  private final int linkGap = StudioTheme.px("space-8");
  private final int rowGap = StudioTheme.px("space-4");
  private final IntSupplier headerWidth;

  OlderPreviewNotice(IntSupplier headerWidth, Runnable showFinding) {
    super(null);
    this.headerWidth = headerWidth;
    setName("previewOlderBar");
    StudioTheme.bg(this, "warning-bg");
    setBorder(Ui.pad(rowGap, PaneContent.inset(), rowGap, PaneContent.inset()));
    caption.setName("previewOlderCaption");
    caption.setFont(StudioTheme.font("ui-caption"));
    source.setName("previewOlderSource");
    source.addActionListener(event -> showFinding.run());
    add(icon);
    add(caption);
    add(source);
    setVisible(false);
  }

  void present(@Nullable Caption copy, @Nullable FindingLink link) {
    if (copy == null) {
      setVisible(false);
      return;
    }
    if (!caption.getText().equals(copy.text())) {
      caption.setText(copy.text());
      caption.getAccessibleContext().setAccessibleName(copy.text());
    }
    caption.setToolTipText(copy.help());
    caption.getAccessibleContext().setAccessibleDescription(copy.help());
    if (link != null) {
      source.setText(link.label);
      source.putClientProperty("studio.actionId", link.id);
    }
    source.setVisible(link != null);
    setVisible(true);
  }

  @Override
  public Dimension getPreferredSize() {
    var edge = getInsets();
    // The header reserves height before laying out its children. The pane already has the next
    // width at that point, even during a resize when this row still has its previous bounds.
    int width = headerWidth.getAsInt();
    if (width <= 0) width = naturalWidth() + edge.left + edge.right;
    var placement = fit(width - edge.left - edge.right);
    return new Dimension(width, placement.height() + edge.top + edge.bottom);
  }

  private int naturalWidth() {
    int textWidth = caption.getFontMetrics(caption.getFont()).stringWidth(caption.getText());
    return icon.getPreferredSize().width
        + iconGap
        + textWidth
        + (source.isVisible() ? linkGap + source.getPreferredSize().width : 0);
  }

  private record Placement(
      Dimension text, Dimension link, int captionRow, int height, boolean stacked) {}

  private Placement fit(int width) {
    var link = source.isVisible() ? source.getPreferredSize() : new Dimension();
    int textRoom = width - icon.getPreferredSize().width - iconGap;
    if (link.width == 0) return measure(textRoom, link, false);
    int inlineRoom = textRoom - linkGap - link.width;
    if (inlineRoom <= 0) return measure(textRoom, link, true);
    var inline = measure(inlineRoom, link, false);
    // Keep the familiar trailing link unless putting it below the caption saves height.
    if (inline.height()
        <= Math.max(lineHeight(), icon.getPreferredSize().height) + rowGap + link.height)
      return inline;
    var stacked = measure(textRoom, link, true);
    return stacked.height() < inline.height() ? stacked : inline;
  }

  private Placement measure(int width, Dimension link, boolean stacked) {
    caption.setWidthHint(Math.max(1, width));
    var text = caption.getPreferredSize();
    int row = Math.max(text.height, icon.getPreferredSize().height);
    int height = stacked ? row + rowGap + link.height : Math.max(row, link.height);
    return new Placement(text, link, row, height, stacked);
  }

  private int lineHeight() {
    return caption.getFontMetrics(caption.getFont()).getHeight();
  }

  @Override
  public void doLayout() {
    var edge = getInsets();
    var placement = fit(getWidth() - edge.left - edge.right);
    var symbol = icon.getPreferredSize();
    var text = placement.text();
    int top =
        edge.top + (placement.stacked() ? 0 : (placement.height() - placement.captionRow()) / 2);
    int textY = top + (placement.captionRow() - text.height) / 2;
    int iconY = Math.max(top, textY + (lineHeight() - symbol.height) / 2);
    icon.setBounds(edge.left, iconY, symbol.width, symbol.height);
    caption.setWidthHint(text.width);
    caption.setBounds(edge.left + symbol.width + iconGap, textY, text.width, text.height);
    if (source.isVisible()) {
      var link = placement.link();
      int linkY =
          placement.stacked()
              ? edge.top + placement.captionRow() + rowGap
              : edge.top + (placement.height() - link.height) / 2;
      source.setBounds(getWidth() - edge.right - link.width, linkY, link.width, link.height);
    }
  }
}
