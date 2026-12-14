package org.assemblyengine.studio.workspace;

import java.awt.BorderLayout;
import java.awt.Dimension;
import javax.swing.AbstractButton;
import javax.swing.BorderFactory;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JTextArea;
import javax.swing.JToggleButton;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Html;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.ui.WrapRow;

/// The same compact message can sit in the Inspector, the preview notice or the source card.
final class DesignMessagePanel extends StudioPanel {
  static final String DETAILS = "design.message-details";
  private final Prose title;
  private final JTextArea raw;
  private final JComponent rawDetails;
  private final JLabel icon;
  private final WrapRow controls;
  private final JToggleButton details;
  private final AbstractButton primary;
  private final String stopActionId;
  private final int gap = StudioTheme.px("space-6");
  private int widthHint;

  DesignMessagePanel(DesignMessage message) {
    super(new BorderLayout(0, StudioTheme.px("space-4")));
    setName("designMessage");
    setOpaque(false);
    setBorder(
        BorderFactory.createCompoundBorder(
            Ui.line(StudioTheme.px("stroke-hairline"), 0, 0, 0),
            Ui.pad(StudioTheme.px("space-4"), 0, StudioTheme.px("space-4"), 0)));
    title =
        Prose.small(
            message.text(),
            message.kind() == DesignMessage.Kind.EARLIER_STOP ? "text-secondary" : "text-primary");
    title.setName("designMessageText");
    title.setFocusable(false);
    icon =
        new JLabel(Icons.get(message.kind().icon, StudioTheme.px("icon-sm"), message.kind().token));
    icon.setVerticalAlignment(JLabel.TOP);
    icon.getAccessibleContext()
        .setAccessibleName(
            switch (message.kind()) {
              case STATE -> "State";
              case FINDING, WARNING -> "Design finding";
              case PROBLEM -> "Problem";
              case STOP -> "Solve stop";
              case EARLIER_STOP -> "Previous solve stop";
            });
    raw = new JTextArea(message.details());
    raw.setEditable(false);
    raw.setLineWrap(true);
    raw.setWrapStyleWord(true);
    raw.setOpaque(false);
    // A null border is the look and feel's to fill, so a theme change would pad the text.
    raw.setBorder(javax.swing.BorderFactory.createEmptyBorder());
    raw.setFont(StudioTheme.font("ui-small"));
    StudioTheme.fg(raw, "text-secondary");
    raw.setCaretPosition(0);
    raw.getAccessibleContext().setAccessibleName("Details output");
    raw.setName("designMessageRaw");
    raw.setVisible(false);
    var copy = Buttons.link("Copy", Buttons.Height.COMPACT);
    copy.setName("designMessageCopy");
    copy.setActionCommand("edit.copy");
    copy.getAccessibleContext().setAccessibleName("Copy details");
    copy.addActionListener(event -> {
      raw.selectAll();
      raw.copy();
    });
    rawDetails = Ui.column(StudioTheme.px("space-4"), raw, Ui.row(0, copy));
    rawDetails.setVisible(false);
    details = Buttons.linkToggle("Details", Buttons.Height.COMPACT);
    details.setName("designMessageDetails");
    details.setActionCommand(DETAILS);
    details.setVisible(!message.details().isBlank());
    details.addActionListener(e -> showDetails(details.isSelected()));
    var action = message.action();
    var secondary = message.secondary();
    stopActionId = message.kind().stop() && action != null ? action.id() : null;
    if (action == null) {
      primary = null;
      controls = new WrapRow(0, details);
    } else {
      primary = Buttons.secondary(action.label(), Buttons.Height.COMPACT);
      primary.setName("designMessageAction");
      primary.setActionCommand(action.id());
      primary.addActionListener(e -> action.run().run());
      primary.setToolTipText(action.description());
      primary.getAccessibleContext().setAccessibleDescription(action.description());
      int actionGap = StudioTheme.px("space-2");
      if (secondary == null) controls = new WrapRow(actionGap, primary, details);
      else {
        var link = Buttons.link(secondary.label(), Buttons.Height.COMPACT);
        link.setName("designMessageSecondary");
        link.setActionCommand(secondary.id());
        link.addActionListener(e -> secondary.run().run());
        controls = new WrapRow(actionGap, primary, link, details);
      }
    }
    var row =
        new StudioPanel(null) {
          @Override
          public Dimension getPreferredSize() {
            var insets = DesignMessagePanel.this.getInsets();
            return arrange(availableWidth() - insets.left - insets.right, false);
          }

          @Override
          public void doLayout() {
            arrange(getWidth(), true);
          }
        };
    row.setOpaque(false);
    row.add(icon);
    row.add(title);
    row.add(controls);
    add(row, BorderLayout.NORTH);
    add(rawDetails, BorderLayout.CENTER);
  }

  /// Tells the message the width its host gives it, when the host shares its own width with
  /// something else. The message otherwise takes the whole of the narrowest container above it, and
  /// a height measured for that width is too short once the text wraps in a narrower one.
  ///
  /// @param width the width in pixels, or 0 to measure from the containers above
  void widthHint(int width) {
    widthHint = width;
  }

  void addressHint(String address) {
    title.setToolTipText(Html.literal(address));
  }

  String stopActionId() {
    return stopActionId;
  }

  boolean hasDetails() {
    return details.isVisible();
  }

  /// A source finding sends its first Tab to the repair, or to Details for a state message.
  void focusFirstAction() {
    (primary == null ? details : primary).requestFocusInWindow();
  }

  void toggleDetails() {
    if (details.isVisible()) showDetails(!details.isSelected());
  }

  private void showDetails(boolean open) {
    details.setSelected(open);
    raw.setVisible(open);
    rawDetails.setVisible(open);
    for (var at = (java.awt.Container) this; at != null; at = at.getParent()) at.invalidate();
    revalidate();
    repaint();
  }

  @Override
  public Dimension getPreferredSize() {
    return new Dimension(availableWidth(), super.getPreferredSize().height);
  }

  private Dimension arrange(int width, boolean place) {
    var symbol = icon.getPreferredSize();
    var buttons = controls.preferredSizeAt(Integer.MAX_VALUE);
    int labelX = symbol.width + gap;
    int full = Math.max(1, width - labelX);
    int beside = buttons.width == 0 ? full : full - gap - buttons.width;
    boolean below = buttons.width > 0 && beside < buttons.width;
    boolean wraps = buttons.width > width;
    if (wraps) buttons = controls.preferredSizeAt(width);
    title.setWidthHint(below ? full : Math.max(1, beside));
    var text = title.getPreferredSize();
    int height = Math.max(symbol.height, text.height);
    if (place) {
      icon.setBounds(0, 0, symbol.width, symbol.height);
      title.setBounds(labelX, 0, text.width, text.height);
      controls.setBounds(
          wraps ? 0 : Math.max(0, width - buttons.width),
          below ? height : (Math.max(height, buttons.height) - buttons.height) / 2,
          wraps ? width : buttons.width,
          buttons.height);
    }
    return new Dimension(width, below ? height + buttons.height : Math.max(height, buttons.height));
  }

  private int availableWidth() {
    if (widthHint > 0) return widthHint;
    int available = Integer.MAX_VALUE;
    int padding = 0;
    for (var parent = getParent(); parent != null; parent = parent.getParent()) {
      var insets = parent.getInsets();
      padding += insets.left + insets.right;
      if (parent.getWidth() > 0)
        available = Math.min(available, Math.max(1, parent.getWidth() - padding));
    }
    if (available < Integer.MAX_VALUE) return available;
    return getWidth() > 0 ? getWidth() : StudioTheme.px("dock-navigation-min-width");
  }
}
