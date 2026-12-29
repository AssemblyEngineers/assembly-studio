package org.assemblyengine.studio.ui;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.LayoutManager;
import java.util.function.IntConsumer;
import javax.swing.Box;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.plaf.basic.BasicHTML;
import javax.swing.text.View;
import org.assemblyengine.studio.theme.StudioTheme;
import org.jspecify.annotations.Nullable;

/// Keeps the explanation and its next step together when a pane has nothing to show.
///
/// The stack of icon, heading, explanation and action is centered across the pane and sits in its
/// upper third, never at the vertical middle of a tall column, where it reads as a message lost in
/// empty space. Its action is a secondary button unless it is the toolbar's current next step: an
/// empty pane does not shout over the toolbar.
public final class EmptyState extends StudioPanel {
  private final JLabel glyph = new JLabel();
  private final JPanel stack = new StudioPanel();
  private @Nullable String iconName;
  private @Nullable String iconToken;

  /// An empty state whose action, if any, is not the toolbar's current next step.
  ///
  /// @throws IllegalArgumentException if the action is a primary button
  public EmptyState(
      String icon, @Nullable JLabel title, @Nullable JLabel message, @Nullable JButton action) {
    this(icon, title, message, action, false);
  }

  /// An empty state whose heading is the link to more information.
  public EmptyState(String icon, JButton heading) {
    this(icon, null, null, null, false, heading);
  }

  /// @param currentStep whether the action is what the toolbar currently offers as the next step;
  ///   only then may it be a primary button
  public EmptyState(
      String icon,
      @Nullable JLabel title,
      @Nullable JLabel message,
      @Nullable JButton action,
      boolean currentStep) {
    this(icon, title, message, action, currentStep, null);
  }

  private EmptyState(
      String icon,
      @Nullable JLabel title,
      @Nullable JLabel message,
      @Nullable JButton action,
      boolean currentStep,
      @Nullable JButton heading) {
    super(null);
    if (action != null && !currentStep && Buttons.role(action) == Buttons.Role.PRIMARY) {
      throw new IllegalArgumentException(
          "An empty state’s action is a secondary button unless it is the toolbar’s next step.");
    }
    setLayout(new UpperThird(message, this::fit));
    setOpaque(false);
    setMinimumSize(new Dimension(0, 0));
    int inset = StudioTheme.px("space-32");
    setBorder(Ui.pad(inset, inset, inset, inset));
    if (title != null) {
      title.setFont(StudioTheme.font("ui-heading"));
      StudioTheme.fg(title, "text-primary");
    }
    if (message != null) {
      message.setFont(StudioTheme.font("ui-small"));
      StudioTheme.fg(message, "text-secondary");
      message.setToolTipText(message.getText());
      message.addPropertyChangeListener("text", event -> message.setToolTipText(message.getText()));
    }
    setIcon(icon, "text-secondary");
    stack.setOpaque(false);
    stack.setLayout(new GridBagLayout());
    var row = new GridBagConstraints();
    row.gridx = 0;
    row.gridy = 0;
    row.weightx = 1;
    row.fill = GridBagConstraints.HORIZONTAL;
    for (var child : new JLabel[] {glyph, title, message}) {
      if (child == null) continue;
      child.setHorizontalAlignment(JLabel.CENTER);
      int height =
          child == glyph
              ? glyph.getPreferredSize().height
              : child.getFontMetrics(child.getFont()).getHeight();
      child.setMinimumSize(new Dimension(0, height));
      if (stack.getComponentCount() > 0) {
        stack.add(Box.createVerticalStrut(StudioTheme.px("space-8")), row);
        row.gridy++;
      }
      stack.add(child, row);
      row.gridy++;
    }
    if (heading != null) {
      stack.add(Box.createVerticalStrut(StudioTheme.px("space-8")), row);
      row.gridy++;
      row.fill = GridBagConstraints.NONE;
      stack.add(heading, row);
    }
    if (action != null) {
      stack.add(Box.createVerticalStrut(StudioTheme.px("space-12")), row);
      row.gridy++;
      row.fill = GridBagConstraints.NONE;
      stack.add(action, row);
    }
    add(stack);
  }

  public void setIcon(String name, String token) {
    if (name.equals(iconName) && token.equals(iconToken)) return;
    iconName = name;
    iconToken = token;
    glyph.setIcon(Icons.get(name, StudioTheme.px("space-32"), token));
  }

  /// A short pane, such as the drawer at its starting height, drops the icon before it would clip
  /// the action, which is the only part the builder can use.
  private void fit(int free) {
    if (stack.getComponentCount() < 2 || stack.getComponent(0) != glyph) return;
    var gap = stack.getComponent(1);
    int full = stack.getPreferredSize().height;
    if (!glyph.isVisible()) full += glyph.getPreferredSize().height + gap.getPreferredSize().height;
    boolean room = full <= free;
    // Only a change may touch visibility: each change revalidates, and this runs during layout.
    if (glyph.isVisible() == room) return;
    glyph.setVisible(room);
    gap.setVisible(room);
  }

  /// The stack of icon, heading, explanation and action, for tests.
  public JPanel stack() {
    return stack;
  }

  /// Places the stack across the whole width inside the insets, with its top a third of the free
  /// height from the inset, so on a tall pane it sits above the middle and on a short one it starts
  /// at the inset.
  private static final class UpperThird implements LayoutManager {
    private final @Nullable JLabel message;
    private final IntConsumer fit;

    private UpperThird(@Nullable JLabel message, IntConsumer fit) {
      this.message = message;
      this.fit = fit;
    }

    @Override
    public void addLayoutComponent(String name, Component component) {}

    @Override
    public void removeLayoutComponent(Component component) {}

    @Override
    public Dimension preferredLayoutSize(Container parent) {
      var insets = parent.getInsets();
      if (parent.getWidth() > 0)
        wrapMessage(Math.max(0, parent.getWidth() - insets.left - insets.right));
      var size = parent.getComponent(0).getPreferredSize();
      return new Dimension(
          size.width + insets.left + insets.right, size.height + insets.top + insets.bottom);
    }

    @Override
    public Dimension minimumLayoutSize(Container parent) {
      var insets = parent.getInsets();
      return new Dimension(insets.left + insets.right, insets.top + insets.bottom);
    }

    @Override
    public void layoutContainer(Container parent) {
      var insets = parent.getInsets();
      var stack = parent.getComponent(0);
      int width = Math.max(0, parent.getWidth() - insets.left - insets.right);
      wrapMessage(width);
      int free = Math.max(0, parent.getHeight() - insets.top - insets.bottom);
      fit.accept(free);
      int height = Math.min(stack.getPreferredSize().height, free);
      stack.setBounds(insets.left, insets.top + (free - height) / 3, width, height);
    }

    private void wrapMessage(int width) {
      if (message == null) return;
      String text = message.getText();
      if (!message.isVisible()) return;
      int oldHeight = message.getPreferredSize().height;
      if (text == null || text.isEmpty()) {
        updateMessageHeight(message, oldHeight);
        return;
      }
      var view = (View) message.getClientProperty(BasicHTML.propertyKey);
      boolean html = BasicHTML.isHTMLString(text);
      if (!html && message.getFontMetrics(message.getFont()).stringWidth(text) <= width) {
        if (view != null) message.putClientProperty(BasicHTML.propertyKey, null);
        updateMessageHeight(message, oldHeight);
        return;
      }
      // Keep the original label text (and tooltip) while letting Swing lay out a paragraph.
      if (view == null) {
        view =
            BasicHTML.createHTMLView(message, "<html><center>" + Html.escape(text) + "</center>");
        message.putClientProperty(BasicHTML.propertyKey, view);
      }
      int span = Math.max(1, width);
      // Preferred X is not the width at which the HTML view was last laid out. In particular,
      // updating the look and feel replaces that view while leaving the label's width unchanged.
      view.setSize(span, Float.MAX_VALUE);
      updateMessageHeight(message, oldHeight);
    }

    private static void updateMessageHeight(JLabel message, int oldHeight) {
      int preferredHeight = message.getPreferredSize().height;
      int height = Math.max(preferredHeight, message.getFontMetrics(message.getFont()).getHeight());
      // GridBagLayout falls back to minimum sizes when another child is wider than the pane.
      // The explanation must still keep its full wrapped height in that case.
      var minimum = message.getMinimumSize();
      boolean changed = minimum.width != 0 || minimum.height != height;
      if (changed) message.setMinimumSize(new Dimension(0, height));
      message.getParent().invalidate();
      if (changed || preferredHeight != oldHeight) message.revalidate();
    }
  }
}
