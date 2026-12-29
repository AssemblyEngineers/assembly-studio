package org.assemblyengine.studio.ui;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import javax.swing.Icon;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.ListCellRenderer;
import javax.swing.ListSelectionModel;
import javax.swing.SwingConstants;
import javax.swing.ToolTipManager;
import org.assemblyengine.studio.theme.StudioTheme;
import org.jspecify.annotations.Nullable;

/// One row look for lists and pickers: the tree's.
///
/// A row is `row-height` tall with its text `space-8` in from the edge. A selected row is filled
/// with a rounded selection bar inset `space-4` on each side, as a selected tree row is. The text
/// on the left is primary; text on the right, such as a path or shortcut, is secondary and right
/// aligned. A row that cannot be used dims its primary text. Rows never scroll sideways: text that
/// does not fit is cut with an ellipsis.
public final class ListRows {
  private ListRows() {}

  /// What a row shows and announces. The accessible name starts with the primary and trailing text.
  ///
  /// @param text the primary text
  /// @param detail secondary text, right aligned, or null
  /// @param icon an icon before the text, or null
  /// @param dimmed whether the row cannot be used at the moment
  /// @param tooltip full text for the tooltip, or null to use the primary and trailing text
  /// @param secondLine supporting text below the primary label, or null. The accessible description
  ///   uses this line when present and otherwise uses the tooltip.
  /// @param monoDetail whether the trailing text uses the code font
  /// @param wordTruncateTitle whether the primary text truncates at a word boundary
  /// @param unavailableReason the reason to add to a dimmed row's name, or null. Give only the
  ///   reason here, since the primary and trailing text are already in the name.
  public record Cell(
      String text,
      @Nullable String detail,
      @Nullable Icon icon,
      boolean dimmed,
      @Nullable String tooltip,
      @Nullable String secondLine,
      boolean monoDetail,
      boolean wordTruncateTitle,
      @Nullable String unavailableReason) {
    public Cell(
        String text,
        @Nullable String detail,
        @Nullable Icon icon,
        boolean dimmed,
        @Nullable String tooltip,
        @Nullable String secondLine,
        boolean monoDetail,
        boolean wordTruncateTitle) {
      this(text, detail, icon, dimmed, tooltip, secondLine, monoDetail, wordTruncateTitle, null);
    }

    public Cell(
        String text,
        @Nullable String detail,
        @Nullable Icon icon,
        boolean dimmed,
        @Nullable String tooltip,
        @Nullable String secondLine,
        boolean monoDetail) {
      this(text, detail, icon, dimmed, tooltip, secondLine, monoDetail, false);
    }

    public Cell(
        String text,
        @Nullable String detail,
        @Nullable Icon icon,
        boolean dimmed,
        @Nullable String tooltip) {
      this(text, detail, icon, dimmed, tooltip, null, false, false);
    }

    public Cell(
        String text,
        @Nullable String detail,
        @Nullable Icon icon,
        boolean dimmed,
        @Nullable String tooltip,
        @Nullable String secondLine) {
      this(text, detail, icon, dimmed, tooltip, secondLine, false, false);
    }

    /// Dims the row when there is a reason it cannot be used.
    public Cell(
        String text,
        @Nullable String detail,
        @Nullable Icon icon,
        @Nullable String unavailableReason,
        @Nullable String tooltip,
        @Nullable String secondLine) {
      this(
          text,
          detail,
          icon,
          unavailableReason != null,
          tooltip,
          secondLine,
          false,
          false,
          unavailableReason);
    }

    public Cell(String text, @Nullable String detail) {
      this(text, detail, null, false, null, null, false, false);
    }
  }

  /// Gives a list the row look.
  public static <T> void install(JList<T> list, Function<T, Cell> cells) {
    install(list, cells, () -> false);
  }

  /// Gives a list the row look when the keys are in another control, such as a filter field above
  /// it: `proxyFocus` says whether that control has them, so the selection shows as focused.
  public static <T> void install(
      JList<T> list, Function<T, Cell> cells, BooleanSupplier proxyFocus) {
    list.setCellRenderer(new Renderer<>(cells, proxyFocus));
    list.setFixedCellHeight(height());
    list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
    ToolTipManager.sharedInstance().registerComponent(list);
  }

  /// The renderer, for a list that builds its own.
  public static <T> ListCellRenderer<T> renderer(Function<T, Cell> cells) {
    return new Renderer<>(cells, () -> false);
  }

  public static int height() {
    return StudioTheme.px("row-height");
  }

  public static Color selectionColor(boolean focused) {
    return StudioTheme.color(focused ? "surface-selected-focus" : "surface-selected");
  }

  /// Draws selection behind a structured row that cannot use the list renderer.
  public static void paintSelection(Graphics g, int width, int height, boolean focused) {
    var graphics = (Graphics2D) g.create();
    graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
    graphics.setColor(selectionColor(focused));
    int inset = StudioTheme.px("space-4");
    int arc = StudioTheme.px("radius-md") * 2;
    graphics.fillRoundRect(inset, 0, width - 2 * inset, height, arc, arc);
    graphics.dispose();
  }

  private static final class Renderer<T> extends StudioPanel implements ListCellRenderer<T> {
    private final Function<T, Cell> cells;
    private final BooleanSupplier proxyFocus;
    private final JLabel text = new JLabel();
    private final JLabel detail = new JLabel();
    private String primaryText = "";
    private boolean wordTruncateTitle;
    private final JLabel secondary = new JLabel();
    private boolean selected;
    private boolean focusRing;
    private boolean activeSelection;

    Renderer(Function<T, Cell> cells, BooleanSupplier proxyFocus) {
      super(null);
      this.cells = cells;
      this.proxyFocus = proxyFocus;
      setOpaque(false);
      text.putClientProperty("html.disable", true);
      detail.putClientProperty("html.disable", true);
      secondary.putClientProperty("html.disable", true);
      detail.setFont(StudioTheme.font("ui-small"));
      detail.setHorizontalAlignment(SwingConstants.TRAILING);
      secondary.setFont(StudioTheme.font("ui-small"));
      add(text);
      add(detail);
      add(secondary);
    }

    @Override
    public Component getListCellRendererComponent(
        JList<? extends T> list, T value, int index, boolean isSelected, boolean focused) {
      var cell = cells.apply(value);
      selected = isSelected;
      focusRing = focused;
      activeSelection = list.hasFocus() || proxyFocus.getAsBoolean();
      primaryText = cell.text();
      wordTruncateTitle = cell.wordTruncateTitle();
      text.setText(primaryText);
      text.setIcon(cell.icon());
      text.setIconTextGap(StudioTheme.px("space-8"));
      text.setForeground(StudioTheme.color(cell.dimmed() ? "text-muted" : "text-primary"));
      detail.setText(cell.detail() == null ? "" : cell.detail());
      detail.setFont(StudioTheme.font(cell.monoDetail() ? "code-small" : "ui-small"));
      detail.setForeground(StudioTheme.color("text-secondary"));
      detail.setVisible(cell.detail() != null && !cell.detail().isBlank());
      secondary.setText(cell.secondLine());
      secondary.setForeground(
          StudioTheme.color(isSelected && cell.dimmed() ? "text-primary" : "text-secondary"));
      secondary.setVisible(cell.secondLine() != null);
      describeRow(cell);
      // One renderer paints every row, and a list validates it only when it was invalidated: lay
      // the row out now, so a short detail on the row before cannot cut the next row's.
      setBounds(0, 0, Math.max(list.getWidth(), 1), rowHeight());
      doLayout();
      return this;
    }

    private void describeRow(Cell cell) {
      var label = detail.isVisible() ? cell.text() + ", " + cell.detail() : cell.text();
      setToolTipText(Html.literal(cell.tooltip() == null ? label : cell.tooltip()));
      var accessible = getAccessibleContext();
      var reason = cell.dimmed() ? cell.unavailableReason() : null;
      // macOS may speak only a list row's name, even when it has a description.
      accessible.setAccessibleName(reason == null ? label : label + ", " + reason);
      accessible.setAccessibleDescription(
          cell.secondLine() == null ? cell.tooltip() : cell.secondLine());
    }

    /// Reserve the trailing detail width before the primary text uses the rest.
    @Override
    public void doLayout() {
      int pad = StudioTheme.px("space-8") + StudioTheme.px("space-4");
      int gap = StudioTheme.px("space-8");
      int topHeight = secondary.isVisible() ? height() : getHeight();
      int available = Math.max(0, getWidth() - 2 * pad);
      int detailWidth =
          detail.isVisible() ? Math.min(available / 2, detail.getPreferredSize().width) : 0;
      int textWidth =
          Math.min(
              Math.max(0, available - detailWidth - (detailWidth > 0 ? gap : 0)),
              text.getPreferredSize().width);
      int leading =
          text.getIcon() == null ? 0 : text.getIcon().getIconWidth() + text.getIconTextGap();
      text.setText(
          wordTruncateTitle
              ? fitAtWord(primaryText, Math.max(0, textWidth - leading))
              : primaryText);
      text.setBounds(pad, 0, textWidth, topHeight);
      detail.setBounds(getWidth() - pad - detailWidth, 0, detailWidth, topHeight);
      if (secondary.isVisible()) {
        secondary.setBounds(
            pad + leading,
            topHeight - StudioTheme.px("space-4"),
            Math.max(0, available - leading),
            secondary.getPreferredSize().height);
      }
    }

    private String fitAtWord(String value, int width) {
      var metrics = text.getFontMetrics(text.getFont());
      if (metrics.stringWidth(value) <= width) return value;
      var ellipsis = "…";
      for (int end = value.length(); end > 0; ) {
        end = value.lastIndexOf(' ', end - 1);
        if (end <= 0) break;
        var candidate = value.substring(0, end) + ellipsis;
        if (metrics.stringWidth(candidate) <= width) return candidate;
      }
      // Not even the first word fits, so cut inside it: a title of one long word must still show
      // how it begins, not an ellipsis alone.
      for (int end = value.offsetByCodePoints(value.length(), -1); end > 0; ) {
        var candidate = value.substring(0, end).stripTrailing() + ellipsis;
        if (metrics.stringWidth(candidate) <= width) return candidate;
        end = value.offsetByCodePoints(end, -1);
      }
      return metrics.stringWidth(ellipsis) <= width ? ellipsis : "";
    }

    @Override
    public Dimension getPreferredSize() {
      int pad = 2 * (StudioTheme.px("space-8") + StudioTheme.px("space-4"));
      return new Dimension(
          text.getPreferredSize().width + detail.getPreferredSize().width + pad, rowHeight());
    }

    private int rowHeight() {
      return height() + (secondary.isVisible() ? secondary.getPreferredSize().height : 0);
    }

    @Override
    protected void paintComponent(Graphics g) {
      if (selected) paintSelection(g, getWidth(), getHeight(), activeSelection);
      if (focusRing) {
        var graphics = (Graphics2D) g.create();
        try {
          graphics.setRenderingHint(
              RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
          int ring = Focus.width();
          int inset = StudioTheme.px("space-4");
          int arc = StudioTheme.px("radius-md") * 2;
          graphics.setColor(StudioTheme.color("focus-ring"));
          graphics.setStroke(new BasicStroke(ring));
          graphics.drawRoundRect(
              inset - ring / 2,
              ring / 2,
              getWidth() - 2 * inset + ring,
              getHeight() - ring,
              arc,
              arc);
        } finally {
          graphics.dispose();
        }
      }
      super.paintComponent(g);
    }
  }
}
