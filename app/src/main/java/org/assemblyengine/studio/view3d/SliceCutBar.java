package org.assemblyengine.studio.view3d;

import java.awt.Dimension;
import java.awt.event.ActionEvent;
import java.util.function.IntConsumer;
import javax.swing.AbstractAction;
import javax.swing.DefaultBoundedRangeModel;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JSlider;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.schematic.SchematicView.Mode;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.PaneContent;
import org.assemblyengine.studio.ui.Popover;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;

/// Keeps the exact cut and the layer filters in one row, even beside a labeled tool rail.
final class SliceCutBar extends StudioPanel {
  private static final String LAYERS = "Layers";
  private final int inset = PaneContent.inset();
  private final int gap = StudioTheme.px("space-4");
  private final DefaultBoundedRangeModel cut = new DefaultBoundedRangeModel();
  private final JLabel axis = Ui.small("Layer Y", "text-secondary");
  private final JLabel value = numericLabel();
  private final JSlider slider = slider();
  private final JButton adjust = Buttons.secondary("", Buttons.Height.COMPACT);
  private final JButton layers = Buttons.secondary(LAYERS, Buttons.Height.COMPACT);
  private final JLabel adjustmentAxis = Ui.small("", "text-secondary");
  private final JLabel adjustmentValue = numericLabel();
  private final JSlider adjustmentSlider = slider();
  private final Popover adjustment =
      new Popover(
          PaneContent.fill(
              Ui.column(gap, Ui.row(gap, adjustmentAxis, adjustmentValue), adjustmentSlider)));
  private boolean syncing;

  SliceCutBar(Popover filters, JComponent firstFilter, IntConsumer changed) {
    super(null);
    StudioTheme.bg(this, "surface-header");
    axis.setLabelFor(slider);
    adjustmentAxis.setLabelFor(adjustmentSlider);
    slider.setName("previewCutSlider");
    value.setName("previewCutValue");
    value.setHorizontalAlignment(JLabel.RIGHT);
    adjust.setName("previewAdjustCut");
    adjust.setFont(StudioTheme.font("numeric"));
    adjust.addActionListener(event -> adjustment.showAt(adjust, adjustmentSlider));
    bindStep("LEFT", -1);
    bindStep("RIGHT", 1);
    layers.setName("previewLayers");
    layers.setIcon(Icons.get("inspect", StudioTheme.px("icon-sm"), "text-secondary"));
    layers.setToolTipText("Choose which layers to show");
    layers.getAccessibleContext().setAccessibleName("Show or hide slice layers");
    layers.addActionListener(event -> filters.showAt(layers, firstFilter));
    add(axis);
    add(slider);
    add(value);
    add(adjust);
    add(layers);
    cut.addChangeListener(event -> {
      if (!syncing) changed.accept(cut.getValue());
    });
  }

  private JSlider slider() {
    var control = new JSlider(cut);
    control.setOpaque(false);
    return control;
  }

  private static JLabel numericLabel() {
    var label = Ui.small("", "text-secondary");
    label.setFont(StudioTheme.font("numeric"));
    return label;
  }

  private void bindStep(String key, int step) {
    adjust.getInputMap(WHEN_FOCUSED).put(KeyStroke.getKeyStroke(key), key);
    adjust
        .getActionMap()
        .put(
            key,
            new AbstractAction() {
              @Override
              public void actionPerformed(ActionEvent event) {
                int next =
                    Math.clamp((long) cut.getValue() + step, cut.getMinimum(), cut.getMaximum());
                cut.setValue(next);
              }
            });
  }

  void sync(Mode mode, int low, int high, int at) {
    boolean top = mode == Mode.PLAN;
    String label = top ? "Layer Y" : "Section Z";
    String number = Integer.toString(at);
    axis.setText(label);
    adjustmentAxis.setText(label);
    slider.getAccessibleContext().setAccessibleName(label);
    adjustmentSlider.getAccessibleContext().setAccessibleName(label);
    value.setText(number);
    adjustmentValue.setText(number);
    adjust.setText((top ? "Y " : "Z ") + number);
    adjust.getAccessibleContext().setAccessibleName(label + " " + number);
    adjust.setToolTipText("Use Left or Right to adjust. Press Space to open the slider.");
    int min = Math.min(low, at);
    int max = Math.max(high, at);
    boolean rangeChanged = cut.getMinimum() != min || cut.getMaximum() != max;
    syncing = true;
    try {
      // A new extent can leave the cut outside the design. Keep that cut in the shared range.
      cut.setRangeProperties(at, 0, min, max, cut.getValueIsAdjusting());
    } finally {
      syncing = false;
    }
    if (rangeChanged) revalidate();
  }

  void close() {
    adjustment.dismiss();
  }

  @Override
  public Dimension getPreferredSize() {
    var track = slider.getPreferredSize();
    var filter = layers.getPreferredSize();
    return new Dimension(
        2 * inset + readoutWidth() + labeledFilterWidth() + track.width,
        Math.max(track.height, Math.max(filter.height, adjust.getPreferredSize().height)));
  }

  private int valueWidth() {
    // Reserve the widest endpoint, so crossing a digit boundary cannot move a track under drag.
    var digits = value.getFontMetrics(value.getFont());
    return Math.max(
        digits.stringWidth(Integer.toString(cut.getMinimum())),
        digits.stringWidth(Integer.toString(cut.getMaximum())));
  }

  private int readoutWidth() {
    return axis.getPreferredSize().width + valueWidth() + 3 * gap;
  }

  private int labeledFilterWidth() {
    int filterWidth = layers.getPreferredSize().width;
    if (layers.getText().isEmpty())
      filterWidth +=
          SwingUtilities.computeStringWidth(layers.getFontMetrics(layers.getFont()), LAYERS)
              + layers.getIconTextGap();
    return filterWidth;
  }

  @Override
  public void doLayout() {
    int trackAndReadout = readoutWidth() + slider.getMinimumSize().width;
    int filterSide = layers.getPreferredSize().height;
    boolean labeled = getWidth() >= 2 * inset + trackAndReadout + labeledFilterWidth();
    boolean inline = labeled || getWidth() >= 2 * gap + trackAndReadout + filterSide;
    switchLayout(inline);
    layers.setText(labeled ? LAYERS : "");
    if (labeled) layoutInline(inset, layers.getPreferredSize().width);
    else if (inline) layoutInline(gap, filterSide);
    else layoutCompact(filterSide);
  }

  private void switchLayout(boolean inline) {
    var leaving = inline ? adjust : slider;
    var entering = inline ? slider : adjust;
    entering.setVisible(true);
    if (leaving.isFocusOwner()) entering.requestFocusInWindow();
    leaving.setVisible(false);
    axis.setVisible(inline);
    value.setVisible(inline);
  }

  private void layoutInline(int edge, int filterWidth) {
    int right = getWidth() - edge - filterWidth;
    place(layers, right, filterWidth);
    int digits = valueWidth();
    right -= gap + digits;
    place(value, right, digits);
    int axisWidth = axis.getPreferredSize().width;
    place(axis, edge, axisWidth);
    int x = edge + axisWidth + gap;
    place(slider, x, right - x - gap);
  }

  private void layoutCompact(int filterSide) {
    int adjustWidth = adjust.getPreferredSize().width;
    int reserved = adjustWidth + gap + filterSide;
    int edge = reserved <= getWidth() - 2 * inset ? inset : gap;
    int right = Math.max(0, getWidth() - edge - filterSide);
    place(layers, right, filterSide);
    place(adjust, edge, Math.min(adjustWidth, right - edge - gap));
  }

  private void place(JComponent component, int x, int width) {
    int height = component.getPreferredSize().height;
    component.setBounds(x, getHeight() / 2 - height / 2, Math.max(0, width), height);
  }
}
