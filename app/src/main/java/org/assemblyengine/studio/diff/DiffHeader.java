package org.assemblyengine.studio.diff;

import com.formdev.flatlaf.util.UIScale;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.util.Objects;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Chip;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.jspecify.annotations.Nullable;

/// The file summary and change navigation above a comparison.
final class DiffHeader extends StudioPanel {
  private enum SummaryRows {
    TOGETHER(0, 0),
    PATH_ABOVE(1, 1),
    COUNTS_BELOW(0, 1),
    SEPARATE(1, 2);

    final int statusRow;
    final int countsRow;

    SummaryRows(int statusRow, int countsRow) {
      this.statusRow = statusRow;
      this.countsRow = countsRow;
    }
  }

  private record Layout(
      SummaryRows summary, String statusText, int positionRow, int buttonsRow, boolean compact) {}

  private final int gap = StudioTheme.px("space-12");
  private final int smallGap = StudioTheme.px("space-8");
  private final JLabel path;
  private final JLabel position = Ui.small("", "text-secondary");
  private final JPanel counts = Ui.row(smallGap);
  private final NavigationButton previous;
  private final NavigationButton next;
  private @Nullable Chip status;
  private String fullStatus = "";
  private String compactStatus = "";

  DiffHeader(String fileName, Runnable movePrevious, Runnable moveNext) {
    super(null);
    path = codeLabel(fileName, "text-primary");
    path.setToolTipText(fileName);
    previous = NavigationButton.create(DiffView.PREVIOUS_CHANGE, movePrevious);
    next = NavigationButton.create(DiffView.NEXT_CHANGE, moveNext);
    add(path);
    add(counts);
    add(position);
    add(previous.button());
    add(next.button());
    setName("diffHeader");
    StudioTheme.bg(this, "surface-header");
    setBorder(
        BorderFactory.createCompoundBorder(
            Ui.line(0, 0, StudioTheme.px("stroke-hairline"), 0), Ui.pad(0, gap, 0, gap)));
  }

  void setSummary(Chip chip, String shortStatus, int added, int removed) {
    if (status != null) remove(status);
    status = chip;
    fullStatus = chip.getText();
    compactStatus = shortStatus;
    chip.getAccessibleContext().setAccessibleName(fullStatus);
    add(chip, 1);
    counts.removeAll();
    if (added > 0) counts.add(codeLabel("+" + added, "success-text"));
    if (added > 0 && removed > 0) counts.add(Box.createHorizontalStrut(smallGap));
    if (removed > 0) counts.add(codeLabel("-" + removed, "danger-text"));
    revalidate();
    repaint();
  }

  void setPosition(String text, boolean canGoBack, boolean canGoForward) {
    position.setText(text);
    previous.button().setEnabled(canGoBack);
    next.button().setEnabled(canGoForward);
  }

  /// DiffView sets the summary as soon as it has built the header, before anything measures it.
  private Chip shownStatus() {
    return Objects.requireNonNull(status);
  }

  private static JLabel codeLabel(String text, String color) {
    var label = Ui.label(text, color);
    label.setFont(StudioTheme.font("code-small"));
    return label;
  }

  private static int preferredWidth(Component component) {
    return component.getPreferredSize().width;
  }

  private static int textWidth(JComponent component, String text) {
    var insets = component.getInsets();
    return component.getFontMetrics(component.getFont()).stringWidth(text)
        + insets.left
        + insets.right;
  }

  private int countsWithGap() {
    int width = preferredWidth(counts);
    return width == 0 ? 0 : gap + width;
  }

  private SummaryRows summaryRows(int inner, int minimumPath, int statusWidth) {
    int metadataWidth = statusWidth + countsWithGap();
    // Keep the status and counts together when the path can yield enough space or take its own row.
    if (minimumPath + gap + metadataWidth <= inner) return SummaryRows.TOGETHER;
    if (metadataWidth <= inner || counts.getComponentCount() == 0) return SummaryRows.PATH_ABOVE;
    if (minimumPath + gap + statusWidth <= inner) return SummaryRows.COUNTS_BELOW;
    return SummaryRows.SEPARATE;
  }

  private Layout layoutFor(int inner) {
    int minimumPath = Math.min(preferredWidth(path), StudioTheme.px("control-height"));
    String statusText = statusTextFor(inner - minimumPath - gap - countsWithGap());
    int statusWidth = textWidth(shownStatus(), statusText);
    var summary = summaryRows(inner, minimumPath, statusWidth);
    int positionWidth = preferredWidth(position) + gap;
    int navigationWidth = positionWidth + previous.textWidth() + smallGap + next.textWidth();
    int summaryWidth = preferredWidth(path) + gap + statusWidth + countsWithGap();
    int positionRow = summaryWidth + gap + navigationWidth <= inner ? 0 : summary.countsRow + 1;
    boolean compact = navigationWidth > inner;
    boolean separatePosition = compact && positionWidth + compactButtonsWidth() > inner;
    return new Layout(
        summary, statusText, positionRow, positionRow + (separatePosition ? 1 : 0), compact);
  }

  /// The path identifies the file, so the state can omit its noun when that saves a reading row.
  private String statusTextFor(int available) {
    if (textWidth(shownStatus(), fullStatus) > available
        && textWidth(shownStatus(), compactStatus) <= available) {
      return compactStatus;
    }
    return fullStatus;
  }

  private int compactButtonsWidth() {
    return 2 * NavigationButton.compactSide() + smallGap;
  }

  /// Each of these groups can have a row of its own, so only the widest sets the width floor.
  private int minimumInnerWidth() {
    int summaryWidth = Math.max(textWidth(shownStatus(), fullStatus), preferredWidth(counts));
    int navigationWidth = Math.max(preferredWidth(position), compactButtonsWidth());
    return Math.max(summaryWidth, navigationWidth);
  }

  private int rowHeight() {
    var insets = getInsets();
    return Math.max(
        StudioTheme.px("header-height") - insets.top - insets.bottom,
        NavigationButton.compactSide());
  }

  /// BorderLayout asks for the height before setting our bounds, so measure the incoming width.
  private int expectedWidth() {
    var parent = getParent();
    if (parent == null || parent.getWidth() <= 0) return getWidth();
    var insets = parent.getInsets();
    return Math.max(0, parent.getWidth() - insets.left - insets.right);
  }

  @Override
  public Dimension getPreferredSize() {
    var insets = getInsets();
    int width = expectedWidth();
    int rows = width > 0 ? layoutFor(width - insets.left - insets.right).buttonsRow() + 1 : 2;
    return new Dimension(
        minimumInnerWidth() + insets.left + insets.right,
        rows * rowHeight() + insets.top + insets.bottom);
  }

  @Override
  public Dimension getMinimumSize() {
    return getPreferredSize();
  }

  @Override
  public Dimension getMaximumSize() {
    return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
  }

  @Override
  public void doLayout() {
    var insets = getInsets();
    int inner = Math.max(0, getWidth() - insets.left - insets.right);
    var layout = layoutFor(inner);
    showStatus(layout.statusText());
    layoutSummary(layout.summary(), insets.left, inner);
    layoutNavigation(layout, insets.left + inner);
  }

  private void showStatus(String text) {
    var status = shownStatus();
    if (text.equals(status.getText())) return;
    status.setText(text);
    status.setToolTipText(text.equals(fullStatus) ? null : fullStatus);
  }

  private void layoutSummary(SummaryRows rows, int left, int inner) {
    int statusWidth = preferredWidth(shownStatus());
    int pathRoom = inner;
    if (rows.statusRow == 0) pathRoom -= gap + statusWidth;
    if (rows.countsRow == 0) pathRoom -= countsWithGap();
    int pathWidth = Math.min(preferredWidth(path), Math.max(0, pathRoom));
    int statusLeft = rows.statusRow == 0 ? left + pathWidth + gap : left;
    int countsLeft = rows.countsRow == rows.statusRow ? statusLeft + statusWidth + gap : left;
    place(path, left, 0, pathWidth);
    place(shownStatus(), statusLeft, rows.statusRow, statusWidth);
    place(counts, countsLeft, rows.countsRow, preferredWidth(counts));
  }

  private void layoutNavigation(Layout layout, int right) {
    // Keep the buttons in place in the component tree. Resize only changes their presentation.
    previous.present(layout.compact() ? Chevron.UP : null);
    next.present(layout.compact() ? Chevron.DOWN : null);
    int nextWidth = preferredWidth(next.button());
    int previousWidth = preferredWidth(previous.button());
    int previousLeft = right - nextWidth - smallGap - previousWidth;
    int positionRight = layout.positionRow() == layout.buttonsRow() ? previousLeft - gap : right;
    int positionWidth = preferredWidth(position);
    place(position, positionRight - positionWidth, layout.positionRow(), positionWidth);
    place(previous.button(), previousLeft, layout.buttonsRow(), previousWidth);
    place(next.button(), right - nextWidth, layout.buttonsRow(), nextWidth);
  }

  private void place(Component component, int x, int row, int width) {
    int height = component.getPreferredSize().height;
    int y = getInsets().top + row * rowHeight() + (rowHeight() - height) / 2;
    component.setBounds(x, y, width, height);
  }

  private record NavigationButton(JButton button, String text) {
    static NavigationButton create(String actionId, Runnable move) {
      var action = Actions.get(actionId);
      var text = action.name();
      var button = Buttons.quiet(text, Buttons.Height.COMPACT);
      button.getAccessibleContext().setAccessibleName(text);
      var keys = action.keyText();
      button.setToolTipText(keys.isEmpty() ? text : text + " (" + keys + ")");
      button.addActionListener(event -> move.run());
      return new NavigationButton(button, text);
    }

    static int compactSide() {
      return UIScale.scale(Buttons.Height.COMPACT.pixels());
    }

    /// Measure the text face even when the icon face is showing, so the breakpoint is reversible.
    int textWidth() {
      return DiffHeader.textWidth(button, text);
    }

    void present(@Nullable Icon icon) {
      if (button.getIcon() == icon) return;
      button.setText(icon == null ? text : null);
      button.setIcon(icon);
      button.setDisabledIcon(icon);
      button.setPreferredSize(icon == null ? null : new Dimension(compactSide(), compactSide()));
    }
  }

  /// Both directions use the same token-sized chevron and the same disabled treatment.
  private record Chevron(boolean up) implements Icon {
    static final Icon UP = new Chevron(true);
    static final Icon DOWN = new Chevron(false);
    private static final Icon ENABLED = Icons.get("chevron-down");
    private static final Icon DISABLED =
        Icons.get("chevron-down", StudioTheme.px("icon-md"), "text-disabled");

    @Override
    public int getIconWidth() {
      return ENABLED.getIconWidth();
    }

    @Override
    public int getIconHeight() {
      return ENABLED.getIconHeight();
    }

    @Override
    public void paintIcon(Component component, Graphics graphics, int x, int y) {
      var icon = component.isEnabled() ? ENABLED : DISABLED;
      if (!up) {
        icon.paintIcon(component, graphics, x, y);
        return;
      }
      var brush = (Graphics2D) graphics.create(x, y, getIconWidth(), getIconHeight());
      try {
        brush.translate(getIconWidth(), getIconHeight());
        brush.scale(-1, -1);
        icon.paintIcon(component, brush, 0, 0);
      } finally {
        brush.dispose();
      }
    }
  }
}
