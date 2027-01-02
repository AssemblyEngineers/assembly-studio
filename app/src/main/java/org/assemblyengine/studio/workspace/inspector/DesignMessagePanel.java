package org.assemblyengine.studio.workspace.inspector;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.event.FocusListener;
import java.nio.file.Path;
import java.util.Objects;
import javax.swing.AbstractButton;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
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
import org.jspecify.annotations.Nullable;

/// The same compact message can sit in the Inspector, the preview notice or the source card.
public final class DesignMessagePanel extends StudioPanel {
  public static final String DETAILS = "design.message-details";
  private final Prose title;
  private final JTextArea raw;
  private final JComponent rawDetails;
  private final JLabel icon;
  private final WrapRow controls;
  private final JToggleButton details;
  private final @Nullable JButton primary;
  private final @Nullable AbstractButton secondary;
  private final AbstractButton copy;
  private DesignMessage.@Nullable Action primaryAction;
  private final @Nullable String stopActionId;
  private final int gap = StudioTheme.px("space-6");
  private int widthHint;

  public DesignMessagePanel(DesignMessage message) {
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
    icon = messageIcon(message.kind());
    raw = detailsText(message.details());
    copy = copyButton();
    rawDetails = detailsBody();
    details = Buttons.linkToggle("Details", Buttons.Height.COMPACT);
    details.setName("designMessageDetails");
    details.setActionCommand(DETAILS);
    details.setVisible(!message.details().isBlank());
    details.addActionListener(e -> showDetails(details.isSelected()));
    var action = message.action();
    stopActionId = message.kind().stop() && action != null ? action.id() : null;
    primary = action == null ? null : primaryButton(action);
    secondary =
        primary == null || message.secondary() == null
            ? null
            : secondaryButton(message.secondary());
    controls = actionRow();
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

  void stopSource(String reason, Path file, Runnable open) {
    var link = Buttons.link("Go to source", Buttons.Height.COMPACT);
    link.setActionCommand(DesignMessages.GO_TO_SOURCE);
    link.setToolTipText(Html.literal(reason + " (" + file + ")"));
    link.addActionListener(e -> open.run());
    rawDetails.add(link);
  }

  private static JLabel messageIcon(DesignMessage.Kind kind) {
    var icon = new JLabel(Icons.get(kind.icon, StudioTheme.px("icon-sm"), kind.token));
    icon.setVerticalAlignment(JLabel.TOP);
    icon.getAccessibleContext()
        .setAccessibleName(
            switch (kind) {
              case STATE -> "State";
              case FINDING, WARNING -> "Design finding";
              case PROBLEM -> "Problem";
              case STOP -> "Solve stop";
              case EARLIER_STOP -> "Previous solve stop";
            });
    return icon;
  }

  private static JTextArea detailsText(String text) {
    var raw = new JTextArea(text);
    raw.setEditable(false);
    raw.setLineWrap(true);
    raw.setWrapStyleWord(true);
    raw.setOpaque(false);
    // A null border is the look and feel's to fill, so a theme change would pad the text.
    raw.setBorder(BorderFactory.createEmptyBorder());
    raw.setFont(StudioTheme.font("ui-small"));
    StudioTheme.fg(raw, "text-secondary");
    raw.setCaretPosition(0);
    raw.getAccessibleContext().setAccessibleName("Details output");
    raw.setName("designMessageRaw");
    raw.setVisible(false);
    return raw;
  }

  private AbstractButton copyButton() {
    var copy = Buttons.link("Copy", Buttons.Height.COMPACT);
    copy.setName("designMessageCopy");
    copy.setActionCommand("edit.copy");
    copy.getAccessibleContext().setAccessibleName("Copy details");
    copy.addActionListener(event -> {
      raw.selectAll();
      raw.copy();
    });
    return copy;
  }

  private JComponent detailsBody() {
    var body = Ui.column(StudioTheme.px("space-4"), raw, Ui.row(0, copy));
    body.setVisible(false);
    return body;
  }

  private JButton primaryButton(DesignMessage.Action action) {
    var button = Buttons.secondary(action.label(), Buttons.Height.COMPACT);
    button.setName("designMessageAction");
    button.addActionListener(e -> Objects.requireNonNull(primaryAction).invoke());
    updatePrimary(button, action);
    return button;
  }

  /// An inline finding stays open across checks. Keep its button and keyboard focus in place.
  public void refreshMove(DesignMessage.@Nullable Action action) {
    if (primary != null
        && primaryAction != null
        && DesignMessages.MOVE_BLOCK.equals(primaryAction.id())
        && action != null
        && DesignMessages.MOVE_BLOCK.equals(action.id())) updatePrimary(primary, action);
  }

  private void updatePrimary(JButton button, DesignMessage.Action action) {
    primaryAction = action;
    button.setText(action.label());
    button.setActionCommand(action.id());
    Buttons.block(button, action.unavailable());
    if (action.unavailable() == null) {
      button.setToolTipText(action.description());
      button.getAccessibleContext().setAccessibleDescription(action.description());
    }
  }

  private WrapRow actionRow() {
    if (primary == null) return new WrapRow(0, details);
    int actionGap = StudioTheme.px("space-2");
    if (secondary == null) return new WrapRow(actionGap, primary, details);
    return new WrapRow(actionGap, primary, secondary, details);
  }

  private static AbstractButton secondaryButton(DesignMessage.Action action) {
    var link = Buttons.link(action.label(), Buttons.Height.COMPACT);
    link.setName("designMessageSecondary");
    link.setActionCommand(action.id());
    link.addActionListener(e -> action.invoke());
    return link;
  }

  /// Binds the host's focus handling to the actions this message creates.
  public void addActionFocusListener(FocusListener listener) {
    details.addFocusListener(listener);
    copy.addFocusListener(listener);
    if (primary != null) primary.addFocusListener(listener);
    if (secondary != null) secondary.addFocusListener(listener);
  }

  /// Tells the message the width its host gives it, when the host shares its own width with
  /// something else. The message otherwise takes the whole of the narrowest container above it, and
  /// a height measured for that width is too short once the text wraps in a narrower one.
  ///
  /// @param width the width in pixels, or 0 to measure from the containers above
  public void widthHint(int width) {
    widthHint = width;
  }

  /// Supplies the column width before the scroll pane asks for the height of wrapped output.
  /// Returns whether the host's cached preferred height needs to be measured again.
  public boolean fitScrollWidth(int width) {
    if (widthHint == width) return false;
    widthHint(width);
    // Swing uses the text area's width for wrapping only after it has a positive height.
    raw.setSize(width, Math.max(1, raw.getHeight()));
    rawDetails.invalidate();
    invalidate();
    return true;
  }

  void addressHint(String address) {
    title.setToolTipText(Html.literal(address));
  }

  @Nullable String stopActionId() {
    return stopActionId;
  }

  boolean hasDetails() {
    return details.isVisible();
  }

  /// A source finding sends its first Tab to the repair, or to Details for a state message.
  public void focusFirstAction() {
    (primary == null || !Buttons.acts(primary) ? details : primary).requestFocusInWindow();
  }

  public void toggleDetails() {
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

  /// Shows `component` alone in `area`, or empties it for null.
  static void replace(JPanel area, @Nullable Component component) {
    area.removeAll();
    if (component != null) area.add(component, BorderLayout.CENTER);
    area.revalidate();
    area.repaint();
  }

  /// The message in `area` when it has details to show, or null.
  static @Nullable DesignMessagePanel detailsOf(JPanel area) {
    return area.getComponentCount() > 0
            && area.getComponent(0) instanceof DesignMessagePanel panel
            && panel.hasDetails()
        ? panel
        : null;
  }

  /// A recovery command that sits beside a settings message and runs `run`.
  static JButton recoveryButton(String id, String label, Runnable run) {
    var button = Buttons.secondary(label, Buttons.Height.COMPACT);
    button.setActionCommand(id);
    button.addActionListener(event -> run.run());
    return button;
  }
}
