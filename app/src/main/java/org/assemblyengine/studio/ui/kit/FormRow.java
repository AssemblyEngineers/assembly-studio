package org.assemblyengine.studio.ui.kit;

import java.awt.Component;
import java.awt.Container;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.util.Objects;
import java.util.function.Consumer;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.jspecify.annotations.Nullable;

/// A label, value and optional meta and message, aligned with other inspector rows.
public final class FormRow extends StudioPanel {
  private static final String LIMITS_APPLY = "Limits apply";

  private final JLabel label;
  private final JComponent field;
  private final JLabel message = new JLabel();
  private final @Nullable JLabel rangeHint;
  private final boolean stackedChoice;
  private final javax.swing.Icon errorIcon =
      org.assemblyengine.studio.ui.Icons.get("error", StudioTheme.px("icon-sm"), "danger-text");
  private final StudioPanel meta = new StudioPanel(new java.awt.BorderLayout());

  private int fieldWidthHint = -1;
  private int alignedWidth;

  public FormRow(String title, JComponent field) {
    this(title, field, null);
  }

  /// A form with an addressed error area can show numeric validation there alongside other
  /// refusals. Standalone rows show the same validation directly beneath the control.
  public FormRow(String title, JComponent field, @Nullable Consumer<String> reportInvalid) {
    super(new GridBagLayout());
    setOpaque(false);
    this.field = field;
    stackedChoice =
        field instanceof SegmentedChoice<?>
            || field instanceof DescribedMenu<?>
            || field instanceof DataFileField;
    label = StudioTheme.fg(new JLabel(title), "text-secondary");
    var number = field instanceof NumberField editor ? editor : null;
    rangeHint = number == null ? null : StudioTheme.fg(new JLabel(""), "text-muted");
    setLabelWidth(label.getPreferredSize().width + scrubAdornment());
    var line = field instanceof TextField editor ? editor : null;
    var target = number != null ? number.input() : line != null ? line.input() : field;
    label.setLabelFor(target);
    if (target.getAccessibleContext().getAccessibleName() == null)
      target.getAccessibleContext().setAccessibleName(title);
    meta.setOpaque(false);
    StudioTheme.fg(message, "danger-text");
    message.setFont(StudioTheme.font("ui-small"));
    message.setIconTextGap(StudioTheme.px("space-4"));
    message.setVisible(false);
    var c = new GridBagConstraints();
    c.anchor = GridBagConstraints.FIRST_LINE_START;
    c.fill = GridBagConstraints.HORIZONTAL;
    c.insets = new Insets(0, 0, 0, StudioTheme.px("space-8"));
    c.gridx = 0;
    c.gridy = 0;
    add(label, c);
    c.gridx = 1;
    c.weightx = 1;
    c.fill = GridBagConstraints.HORIZONTAL;
    if (stackedChoice) {
      c.gridx = 0;
      c.gridy = 1;
      c.gridwidth = 3;
      c.insets = new Insets(StudioTheme.px("space-4"), 0, StudioTheme.px("space-6"), 0);
    }
    add(field, c);
    c.gridy = 0;
    c.gridwidth = 1;
    c.gridx = 2;
    c.weightx = 0;
    c.fill = GridBagConstraints.HORIZONTAL;
    c.insets = new Insets(0, 0, 0, 0);
    add(meta, c);
    if (number != null) bindNumber(number, reportInvalid);
    if (line != null) bindText(line);
  }

  private void bindText(TextField line) {
    Runnable refreshMessage =
        () -> {
          String invalid = line.invalidMessage();
          StudioTheme.fg(message, invalid != null ? "danger-text" : "text-secondary");
          setMessage(invalid != null ? invalid : line.disabledReason());
          message.setIcon(invalid == null ? null : errorIcon);
        };
    refreshMessage.run();
    line.addPropertyChangeListener("kit.invalidMessage", e -> refreshMessage.run());
    line.addPropertyChangeListener("kit.disabledReason", e -> refreshMessage.run());
  }

  /// The constructor makes a range hint for every row with a number, and only those rows ask.
  private JLabel numberHint() {
    return Objects.requireNonNull(rangeHint);
  }

  private void bindNumber(NumberField number, @Nullable Consumer<String> reportInvalid) {
    var rangeHint = numberHint();
    number.setScrubHandle(label);
    rangeHint.setFont(StudioTheme.font("ui-small"));
    rangeHint.setVisible(false);
    setMeta(rangeHint);
    rangeHint.setToolTipText(number.input().getToolTipText());
    number
        .input()
        .addPropertyChangeListener(
            JComponent.TOOL_TIP_TEXT_KEY,
            e -> rangeHint.setToolTipText(number.input().getToolTipText()));
    number.addPropertyChangeListener("kit.rangeText", e -> fitNumberRow(number));
    fitNumberRow(number);
    Runnable refreshMessage =
        () -> {
          String invalid = reportInvalid == null ? number.invalidMessage() : null;
          StudioTheme.fg(message, invalid != null ? "danger-text" : "text-secondary");
          setMessage(
              invalid != null
                  ? invalid
                  : number.disabledReason() != null
                      ? number.disabledReason()
                      : number.isPending() ? "Saving…" : null);
          message.setIcon(invalid == null ? null : errorIcon);
        };
    refreshMessage.run();
    number.addPropertyChangeListener(
        "kit.invalidMessage",
        e -> {
          if (reportInvalid != null) reportInvalid.accept(number.invalidMessage());
          refreshMessage.run();
        });
    number.addPropertyChangeListener("kit.disabledReason", e -> refreshMessage.run());
    number.addPropertyChangeListener("kit.pending", e -> refreshMessage.run());
  }

  /// Aligns a set of rows without forcing narrow forms to reserve the maximum column width.
  public static void alignLabels(java.util.List<FormRow> rows) {
    int width = 0;
    for (var row : rows) {
      row.label.setPreferredSize(null);
      width = Math.max(width, row.label.getPreferredSize().width + row.scrubAdornment());
    }
    for (var row : rows) row.setLabelWidth(width);
  }

  private int scrubAdornment() {
    // Reserve the grab icon even before hover so it cannot displace the hint during a drag.
    return rangeHint != null && label.getIcon() == null
        ? StudioTheme.px("icon-sm") + StudioTheme.px("space-4")
        : 0;
  }

  /// Sets the common column width, bounded by the inspector's label token.
  public void setLabelWidth(int width) {
    var size = label.getPreferredSize();
    size.width = Math.min(width, StudioTheme.px("inspector-label-max-width"));
    alignedWidth = size.width;
    label.setPreferredSize(size);
    revalidate();
  }

  /// Keeps wrapped notes inside a field within the width left after its aligned label and gaps.
  public void setFieldWidthHint(int width) {
    int used =
        getInsets().left
            + getInsets().right
            + label.getPreferredSize().width
            + 2 * StudioTheme.px("space-8")
            + meta.getPreferredSize().width;
    int hint =
        stackedChoice
            ? Math.max(1, width - getInsets().left - getInsets().right)
            : field.getWidth() > 0 ? field.getWidth() : Math.max(1, width - used);
    if (fieldWidthHint == hint) return;
    fieldWidthHint = hint;
    setWidthHint(field, hint);
    invalidateLayoutMeasurements(field);
    revalidate();
  }

  @Override
  public void doLayout() {
    if (field instanceof NumberField number) fitNumberRow(number);
    super.doLayout();
    setFieldWidthHint(getWidth());
    alignToFieldText();
  }

  /// The grid puts the label and meta at the top of the row, which leaves a short label several
  /// pixels above the text of the taller field beside it. They move down onto that text's baseline.
  /// A field with no text line to read keeps them at the top.
  private void alignToFieldText() {
    if (stackedChoice) return;
    // The field's own children are laid out after this row, so their places are found early.
    layOut(field);
    layOut(meta);
    int baseline = fieldBaseline();
    if (baseline < 0) return;
    onBaseline(label, label, baseline);
    // A text meta, such as a range hint, reads as part of the same line.
    if (meta.getComponentCount() == 1 && meta.getComponent(0) instanceof JLabel text)
      onBaseline(meta, text, baseline);
  }

  private static void layOut(Component component) {
    if (!(component instanceof Container container)) return;
    container.doLayout();
    for (var child : container.getComponents()) layOut(child);
  }

  private int fieldBaseline() {
    var text = firstTextLine(field);
    if (text == null || text.getHeight() <= 0) return -1;
    int baseline = text.getBaseline(text.getWidth(), text.getHeight());
    if (baseline < 0) return -1;
    return SwingUtilities.convertPoint(text, 0, baseline, this).y;
  }

  private static @Nullable JComponent firstTextLine(Component component) {
    if (!component.isVisible()) return null;
    if (component instanceof JTextField || component instanceof JComboBox<?>)
      return (JComponent) component;
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var found = firstTextLine(child);
        if (found != null) return found;
      }
    return null;
  }

  /// Moves `moved`, a child of this row, so the baseline of `text` inside it sits at `baseline`.
  private void onBaseline(JComponent moved, JLabel text, int baseline) {
    if (!text.isVisible() || text.getHeight() <= 0) return;
    int own = text.getBaseline(text.getWidth(), text.getHeight());
    if (own < 0) return;
    int offset = SwingUtilities.convertPoint(text, 0, own, moved).y;
    int y = Math.clamp(baseline - offset, 0, Math.max(0, getHeight() - moved.getHeight()));
    moved.setLocation(moved.getX(), y);
  }

  private void fitNumberRow(NumberField number) {
    int width = getWidth() > 0 ? getWidth() : StudioTheme.px("dock-properties-min-width");
    var insets = getInsets();
    int room =
        width
            - insets.left
            - insets.right
            - number.getPreferredSize().width
            - 2 * StudioTheme.px("space-8");
    // The hint can use spare label padding. The editable value and unit get their space first.
    var rangeHint = numberHint();
    if (rangeHint.getParent() == meta) {
      int labelWidth = Math.min(alignedWidth, label.getMinimumSize().width + scrubAdornment());
      String hint = fittingRangeHint(number, room - labelWidth);
      if (!hint.equals(rangeHint.getText())) {
        rangeHint.setText(hint);
        rangeHint.setVisible(!hint.isEmpty());
        ((GridBagLayout) getLayout()).invalidateLayout(this);
      }
    }
    var size = label.getPreferredSize();
    int labelWidth = Math.clamp(room - meta.getPreferredSize().width, 0, alignedWidth);
    if (labelWidth != size.width) {
      size.width = labelWidth;
      label.setPreferredSize(size);
      ((GridBagLayout) getLayout()).invalidateLayout(this);
    }
  }

  private String fittingRangeHint(NumberField number, int width) {
    String hint = rangeHintText(number);
    if (hint.isEmpty()) return hint;
    var font = numberHint().getFont();
    var metrics = numberHint().getFontMetrics(font);
    if (metrics.stringWidth(hint) <= width) return hint;
    return metrics.stringWidth(LIMITS_APPLY) <= width ? LIMITS_APPLY : "";
  }

  private static String rangeHintText(NumberField number) {
    var range = number.wholeRange();
    if (range == null) return number.rangeText();
    // Signed integer endpoints may describe storage limits. The tooltip keeps both exact bounds.
    boolean minimumAtLimit =
        range.minimum() == Integer.MIN_VALUE || range.minimum() == Long.MIN_VALUE;
    boolean maximumAtLimit =
        range.maximum() == Integer.MAX_VALUE || range.maximum() == Long.MAX_VALUE;
    if (minimumAtLimit && maximumAtLimit) return LIMITS_APPLY;
    if (minimumAtLimit) return "At most " + range.maximum();
    if (maximumAtLimit) return "At least " + range.minimum();
    return number.rangeText();
  }

  private static void setWidthHint(Component component, int width) {
    // Its line stands beside a mark, so it is narrower than the field.
    if (component instanceof DataFileField file) {
      file.setWidthHint(width);
      return;
    }
    if (component instanceof Prose prose) prose.setWidthHint(width);
    if (component instanceof Container container)
      for (var child : container.getComponents()) setWidthHint(child, width);
  }

  private static void invalidateLayoutMeasurements(Component component) {
    if (component instanceof Container container) {
      if (container.getLayout() instanceof javax.swing.BoxLayout layout)
        layout.invalidateLayout(container);
      for (var child : container.getComponents()) invalidateLayoutMeasurements(child);
    }
  }

  public JLabel label() {
    return label;
  }

  public void setMeta(@Nullable JComponent component) {
    meta.removeAll();
    if (component != null) meta.add(component);
    meta.revalidate();
    meta.repaint();
  }

  public void setMessage(@Nullable String text) {
    boolean visible = text != null && !text.isEmpty();
    if (visible != (message.getParent() == this)) {
      if (visible) {
        var constraints = new GridBagConstraints();
        constraints.anchor = GridBagConstraints.FIRST_LINE_START;
        constraints.fill = GridBagConstraints.HORIZONTAL;
        constraints.gridx = stackedChoice ? 0 : 1;
        constraints.gridy = stackedChoice ? 2 : 1;
        constraints.gridwidth = stackedChoice ? 3 : 2;
        add(message, constraints);
      } else {
        remove(message);
      }
    }
    message.setText(text == null ? "" : org.assemblyengine.studio.ui.Html.literal(text));
    message.getAccessibleContext().setAccessibleName(text);
    message.setIcon(visible ? errorIcon : null);
    message.setVisible(visible);
    revalidate();
  }
}
