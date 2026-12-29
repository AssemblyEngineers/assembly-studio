package org.assemblyengine.studio.ui;

import static org.assemblyengine.studio.theme.StudioTheme.px;

import com.formdev.flatlaf.FlatClientProperties;
import com.formdev.flatlaf.util.UIScale;
import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Insets;
import java.awt.Point;
import java.awt.RenderingHints;
import java.awt.event.ActionEvent;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.awt.font.TextAttribute;
import java.awt.geom.RoundRectangle2D;
import java.util.Map;
import javax.accessibility.AccessibleContext;
import javax.accessibility.AccessibleRole;
import javax.swing.AbstractButton;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JRadioButton;
import javax.swing.JToggleButton;
import javax.swing.KeyStroke;
import org.assemblyengine.studio.theme.StudioTheme;
import org.jspecify.annotations.Nullable;

/// Every button in Studio, in three roles and two heights.
///
/// - [Role#PRIMARY]: filled with the accent, the one main action of its place.
/// - [Role#SECONDARY]: outlined, for the actions beside a primary one and for empty states.
/// - [Role#QUIET]: text or icon with no outline, for toolbars and inline actions.
///
/// A button is at the control height unless it is built [Height#COMPACT], for inspectors, headers
/// and blocks that sit inside another box. Buttons are as wide as their content; a form row that
/// needs aligned buttons sets that itself. No pane stretches a button to its full width.
///
/// The code in `studio.quality` rejects a button created anywhere else.
public final class Buttons {
  /// How much emphasis a button has.
  public enum Role {
    PRIMARY,
    SECONDARY,
    QUIET
  }

  /// The two button heights, named by the size token each reads.
  public enum Height {
    CONTROL("control-height"),
    COMPACT("control-height-compact");

    private final String token;

    Height(String token) {
      this.token = token;
    }

    /// The height in pixels at 100% scale.
    public int pixels() {
      return StudioTheme.px(token);
    }
  }

  private static final String ROLE = "studio.button.role";
  private static final String BLOCKED = "studio.button.blocked";
  private static final float BLOCKED_ALPHA = 0.5f;

  private Buttons() {}

  /// The same focus and selection treatment applies to rail icons and inline workspace actions.
  ///
  /// Selected is a quiet fill with an accent icon, so the current pane reads at a glance without
  /// outweighing its content. The saturated fill stays for a focused selection in a list. Focus is
  /// always the ring, and never only a fill.
  public abstract static class WorkspaceButton extends PushButton {
    private final boolean vertical;
    // Made by presentation, since a subclass is not yet built while this constructor runs.
    private Motion.@Nullable Value pointer;
    private String selectedFill = "surface-selected";

    protected WorkspaceButton(boolean vertical) {
      super(null);
      this.vertical = vertical;
    }

    protected final void presentation(String name, String icon) {
      if (pointer == null) pointer = Motion.pointer(this);
      setText(Html.literal(name));
      getAccessibleContext().setAccessibleName(name);
      putClientProperty(ROLE, Role.QUIET);
      setFocusable(true);
      setOpaque(false);
      setContentAreaFilled(false);
      setFocusPainted(false);
      setRolloverEnabled(true);
      setBorder(Ui.pad(px("space-6"), px("space-8"), px("space-6"), px("space-8")));
      setIconTextGap(px("space-4"));
      icon(icon);
      setFont(StudioTheme.font(vertical ? "ui-small" : "ui-body"));
      StudioTheme.fg(this, "text-primary");
      if (vertical) {
        setBorder(Ui.pad(px("space-8"), px("space-6"), px("space-8"), px("space-6")));
        setHorizontalTextPosition(CENTER);
        setVerticalTextPosition(BOTTOM);
        setAlignmentX(CENTER_ALIGNMENT);
      }
      getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "pressed");
      getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0, true), "released");
    }

    /// For a button that sits on the window's base and not on a pane, where the usual selected fill
    /// would nearly match the surface behind it in Light.
    public final void onBase() {
      selectedFill = "surface-selected-base";
      repaint();
    }

    /// Swaps the icon for one that shows what the next press does.
    public final void icon(String name) {
      int size = px(vertical ? "icon-lg" : "icon-md");
      setIcon(Icons.get(name, size, "text-secondary"));
      setSelectedIcon(Icons.get(name, size, "accent-text"));
    }

    @Override
    public Dimension getMaximumSize() {
      var size = getPreferredSize();
      if (vertical) size.width = Integer.MAX_VALUE;
      return size;
    }

    @Override
    protected void paintComponent(Graphics graphics) {
      var brush = (Graphics2D) graphics.create();
      brush.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
      int radius = px("radius-md") * 2;
      int stroke = px("stroke-focus");
      var face = new RoundRectangle2D.Float(0, 0, getWidth(), getHeight(), radius, radius);
      if (isSelected()) {
        brush.setColor(StudioTheme.color(selectedFill));
        brush.fill(face);
      } else {
        Motion.fill(brush, pointer == null ? 0f : pointer.get(), face, false);
      }
      if (isFocusOwner()) {
        brush.setStroke(new BasicStroke(stroke));
        brush.setColor(StudioTheme.color("focus-ring"));
        brush.drawRoundRect(
            stroke / 2, stroke / 2, getWidth() - stroke, getHeight() - stroke, radius, radius);
      }
      brush.dispose();
      super.paintComponent(graphics);
    }
  }

  /// A button that says its verb, filled with the accent: the one main action of its place.
  public static JButton primary(String text) {
    return primary(text, Height.CONTROL);
  }

  /// A primary button at a given height.
  public static JButton primary(String text, Height height) {
    var button = new ControlButton(text, height);
    // A style class the theme defines, so the button follows theme switches.
    button.putClientProperty(FlatClientProperties.STYLE_CLASS, "primary");
    button.putClientProperty(ROLE, Role.PRIMARY);
    return button;
  }

  /// An icon-only primary button, square at the size of the given height. It keeps the keyboard,
  /// unlike the quiet icon buttons: it is the main action of its place, so Tab reaches it.
  public static JButton primary(Icon icon, String accessibleName, Height height) {
    var button = new ControlButton(null, height);
    button.setIcon(icon);
    button.putClientProperty(FlatClientProperties.STYLE_CLASS, "primary");
    button.putClientProperty(ROLE, Role.PRIMARY);
    iconOnly(button, accessibleName, height);
    button.setFocusable(true);
    return button;
  }

  /// Makes a button the main action of its place, or one of the actions beside it. For an action
  /// that stays where it is but stops being what the place recommends, such as keeping changes that
  /// have a finding which stops a plan. Only for a button made by [#primary] or [#secondary]: a
  /// quiet or link button has no outline to fill, and would become an outlined one here.
  public static void main(JButton button, boolean main) {
    button.putClientProperty(FlatClientProperties.STYLE_CLASS, main ? "primary" : null);
    button.putClientProperty(ROLE, main ? Role.PRIMARY : Role.SECONDARY);
  }

  /// An outlined button, for the actions beside a primary one.
  public static JButton secondary(String text) {
    return secondary(text, Height.CONTROL);
  }

  /// A secondary button at a given height.
  public static JButton secondary(String text, Height height) {
    var button = new ControlButton(text, height);
    button.putClientProperty(ROLE, Role.SECONDARY);
    return button;
  }

  /// A text button with no outline, for toolbars and inline actions.
  public static JButton quiet(String text) {
    return quiet(text, Height.CONTROL);
  }

  /// A quiet text button at a given height.
  public static JButton quiet(String text, Height height) {
    var button = new ControlButton(text, height);
    quietStyle(button);
    return button;
  }

  /// An unbordered accent action that underlines its label on hover or keyboard focus.
  public static JButton link(String text, Height height) {
    var button = quiet(text, height);
    linkStyle(button);
    return button;
  }

  public static JToggleButton linkToggle(String text, Height height) {
    var button = quietToggle(text, height);
    linkStyle(button);
    return button;
  }

  private static void linkStyle(AbstractButton button) {
    StudioTheme.fg(button, "accent-text");
    button.setBorderPainted(false);
    button.setContentAreaFilled(false);
    button.setRolloverEnabled(true);
    var font = button.getFont();
    var underlined = font.deriveFont(Map.of(TextAttribute.UNDERLINE, TextAttribute.UNDERLINE_ON));
    Runnable refresh =
        () ->
            button.setFont(button.hasFocus() || button.getModel().isRollover() ? underlined : font);
    button.getModel().addChangeListener(event -> refresh.run());
    button.addFocusListener(
        new FocusAdapter() {
          @Override
          public void focusGained(FocusEvent event) {
            refresh.run();
          }

          @Override
          public void focusLost(FocusEvent event) {
            refresh.run();
          }
        });
  }

  /// An icon-only quiet button, square at the toolbar button size.
  ///
  /// The name is the button's tooltip and its accessible name, since an icon alone says nothing to
  /// a screen reader. Like the buttons of an IDE toolbar it takes no keyboard focus, so a click
  /// leaves no focus ring that reads as a second kind of selected; the command it runs has its own
  /// keyboard path.
  public static JButton quiet(Icon icon, String accessibleName) {
    return quiet(icon, accessibleName, Height.CONTROL);
  }

  /// An icon-only quiet button at the square size of the given height.
  public static JButton quiet(Icon icon, String accessibleName, Height height) {
    var button = new ControlButton(null, height);
    button.setIcon(icon);
    quietStyle(button);
    iconOnly(button, accessibleName, height);
    return button;
  }

  /// A quiet toggle with a text label, for a filter or a view that is on or off.
  public static JToggleButton quietToggle(String text) {
    return quietToggle(text, Height.CONTROL);
  }

  /// A quiet text toggle at a given height.
  public static JToggleButton quietToggle(String text, Height height) {
    var button = new ControlToggle(text, height);
    quietStyle(button);
    return button;
  }

  /// An icon-only quiet toggle, square at the toolbar button size.
  public static JToggleButton quietToggle(Icon icon, String accessibleName) {
    return quietToggle(icon, accessibleName, Height.CONTROL);
  }

  /// An icon-only quiet toggle, square at the size of the given height.
  public static JToggleButton quietToggle(Icon icon, String accessibleName, Height height) {
    var button = new ControlToggle(null, height);
    button.setIcon(icon);
    quietStyle(button);
    iconOnly(button, accessibleName, height);
    return button;
  }

  /// A toggle drawn as a tab of an underlined strip. See [Tabs#strip].
  static JToggleButton tab(String text) {
    // The strip is as tall as a pane header, whatever the control height is.
    var button = new ControlToggle(text, StudioTheme.px("header-height"));
    button.putClientProperty(
        FlatClientProperties.BUTTON_TYPE, FlatClientProperties.BUTTON_TYPE_TAB);
    button.putClientProperty(ROLE, Role.QUIET);
    button.setFont(StudioTheme.font("ui-small"));
    button.setMargin(new Insets(0, StudioTheme.px("space-8"), 0, StudioTheme.px("space-8")));
    return button;
  }

  /// Cancels a pending mouse or keyboard activation and preserves the button's selection.
  ///
  /// Call on the event dispatch thread before changing the button's target. Studio buttons ignore
  /// repeated Space presses until key-up, even if focus moves within the window.
  public static void cancelPress(AbstractButton button) {
    if (button instanceof PushButton push) push.gesture.cancelSpace();
    else if (button instanceof ToggleButton toggle) toggle.gesture.cancelSpace();
    else if (button instanceof RadioButton radio) radio.gesture.cancelSpace();
    ButtonGesture.disarm(button);
  }

  /// Blocks a button for a reason, or unblocks it when `reason` is null or blank.
  ///
  /// A blocked button stays focusable, so a keyboard user reaches it and hears why. It does not act
  /// on a click, Space or Enter, it looks blocked, and it carries the reason as its tooltip and
  /// accessible description. Unblocking gives back the tooltip and description the button had
  /// before it was blocked, such as an icon button's name. Use it in place of `setEnabled(false)`
  /// wherever a reason exists; a button with no reason to give can still be disabled. Only for a
  /// button made by this class.
  ///
  /// Code that asks whether a button would act asks [#acts], not `isEnabled()`.
  public static void block(JButton button, @Nullable String reason) {
    boolean blocked = reason != null && !reason.isBlank();
    var accessible = button.getAccessibleContext();
    var own = button.getClientProperty(BLOCKED) instanceof Blocked was ? was.own() : null;
    if (blocked) {
      if (own == null)
        own = new Own(button.getToolTipText(), accessible.getAccessibleDescription());
      button.putClientProperty(BLOCKED, new Blocked(reason, own));
      button.setToolTipText(reason);
      accessible.setAccessibleDescription(reason);
    } else if (own != null) {
      button.putClientProperty(BLOCKED, null);
      button.setToolTipText(own.tooltip());
      accessible.setAccessibleDescription(own.description());
    }
    button.repaint();
  }

  /// What a blocked button says, and what it said before, to give back when it is unblocked.
  private record Blocked(@Nullable String reason, Own own) {}

  private record Own(@Nullable String tooltip, @Nullable String description) {}

  /// Whether a button is blocked by [#block].
  public static boolean isBlocked(AbstractButton button) {
    return button.getClientProperty(BLOCKED) != null;
  }

  /// Whether pressing a button would run its action: it is enabled and not blocked. Ask this, not
  /// `isEnabled()`, before choosing a button to press, offer or focus as the next step.
  public static boolean acts(AbstractButton button) {
    return button.isEnabled() && !isBlocked(button);
  }

  /// The role a button was built with.
  ///
  /// A button from outside this class, such as a dock's own tab buttons, is quiet when styled as a
  /// toolbar button and secondary otherwise.
  public static Role role(AbstractButton button) {
    if (button.getClientProperty(ROLE) instanceof Role role) {
      return role;
    }
    return FlatClientProperties.BUTTON_TYPE_TOOLBAR_BUTTON.equals(
            button.getClientProperty(FlatClientProperties.BUTTON_TYPE))
        ? Role.QUIET
        : Role.SECONDARY;
  }

  private static void quietStyle(AbstractButton button) {
    button.putClientProperty(
        FlatClientProperties.BUTTON_TYPE, FlatClientProperties.BUTTON_TYPE_TOOLBAR_BUTTON);
    button.putClientProperty(ROLE, Role.QUIET);
    if (button instanceof QuietFill.Owner owner) owner.quietFill().take();
  }

  private static void iconOnly(AbstractButton button, String accessibleName, Height height) {
    int side =
        UIScale.scale(
            height == Height.CONTROL ? StudioTheme.px("toolbar-button") : height.pixels());
    button.setFocusable(false);
    button.getAccessibleContext().setAccessibleName(accessibleName);
    button.setToolTipText(accessibleName);
    button.setMargin(new Insets(0, 0, 0, 0));
    button.setPreferredSize(new Dimension(side, side));
  }

  /// The minimum a button needs, so box layouts keep it at its content size and no smaller than its
  /// height.
  private static Dimension atLeast(Dimension size, int height) {
    return new Dimension(size.width, Math.max(size.height, UIScale.scale(height)));
  }

  /// Control buttons pad their text by `space-8` and compact ones by `space-6`, so a row of compact
  /// buttons in a header or filter bar stays on one line.
  private static Insets inset(int height) {
    var side = StudioTheme.px(height == Height.COMPACT.pixels() ? "space-6" : "space-8");
    return new Insets(0, side, 0, side);
  }

  private abstract static class PushButton extends JButton {
    private final ButtonGesture gesture = new ButtonGesture();

    PushButton(@Nullable String text) {
      super(text);
    }

    /// Under the pointer unless the button asked for a side with [AnchorPlacement#tipOn].
    @Override
    public @Nullable Point getToolTipLocation(MouseEvent event) {
      return AnchorPlacement.tip(this, event);
    }

    @Override
    protected boolean processKeyBinding(
        KeyStroke stroke, KeyEvent event, int condition, boolean pressed) {
      return gesture.consumeSpaceBinding(this, stroke, condition, pressed)
          || super.processKeyBinding(stroke, event, condition, pressed);
    }

    @Override
    protected void processFocusEvent(FocusEvent event) {
      gesture.beforeFocusEvent(this, event);
      super.processFocusEvent(event);
    }

    /// A blocked button does nothing, whatever way it was pressed.
    @Override
    protected void fireActionPerformed(ActionEvent event) {
      if (!isBlocked(this)) super.fireActionPerformed(event);
    }

    /// A blocked button is drawn faded, with its focus ring at full strength.
    @Override
    public void paint(Graphics graphics) {
      if (!isBlocked(this)) {
        super.paint(graphics);
        return;
      }
      var faded = (Graphics2D) graphics.create();
      try {
        faded.setComposite(AlphaComposite.SrcOver.derive(BLOCKED_ALPHA));
        super.paint(faded);
      } finally {
        faded.dispose();
      }
      if (isFocusOwner()) {
        var ring = (Graphics2D) graphics.create();
        try {
          ring.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
          int stroke = px("stroke-focus");
          int arc = px("radius-lg") * 2;
          ring.setStroke(new BasicStroke(stroke));
          ring.setColor(StudioTheme.color("focus-ring"));
          ring.drawRoundRect(
              stroke, stroke, getWidth() - 2 * stroke, getHeight() - 2 * stroke, arc, arc);
        } finally {
          ring.dispose();
        }
      }
    }
  }

  private abstract static class ToggleButton extends JToggleButton {
    private final ButtonGesture gesture = new ButtonGesture();

    ToggleButton(@Nullable String text) {
      super(text);
    }

    @Override
    protected boolean processKeyBinding(
        KeyStroke stroke, KeyEvent event, int condition, boolean pressed) {
      return gesture.consumeSpaceBinding(this, stroke, condition, pressed)
          || super.processKeyBinding(stroke, event, condition, pressed);
    }

    @Override
    protected void processFocusEvent(FocusEvent event) {
      gesture.beforeFocusEvent(this, event);
      super.processFocusEvent(event);
    }
  }

  /// A radio button with Swing's radio accessibility and Studio's press cancellation.
  public abstract static class RadioButton extends JRadioButton {
    private final ButtonGesture gesture = new ButtonGesture();

    protected RadioButton(String text) {
      super(text);
    }

    @Override
    protected final boolean processKeyBinding(
        KeyStroke stroke, KeyEvent event, int condition, boolean pressed) {
      return gesture.consumeSpaceBinding(this, stroke, condition, pressed)
          || super.processKeyBinding(stroke, event, condition, pressed);
    }

    @Override
    protected final void processFocusEvent(FocusEvent event) {
      gesture.beforeFocusEvent(this, event);
      super.processFocusEvent(event);
    }
  }

  /// A button at one of the two heights, which box layouts keep at its own size.
  ///
  /// The height is a minimum: a button whose content needs more is taller. Box layouts would
  /// otherwise stretch a button to fill the strip it sits in.
  private static final class ControlButton extends PushButton implements QuietFill.Owner {
    private final int height;
    private @Nullable QuietFill fill;

    ControlButton(@Nullable String text, Height height) {
      super(text);
      this.height = height.pixels();
      setMargin(inset(this.height));
      // FlatLaf keeps a global minimum at the control height; a compact button lowers its own.
      putClientProperty(FlatClientProperties.MINIMUM_HEIGHT, this.height);
    }

    @Override
    public QuietFill quietFill() {
      if (fill == null) fill = new QuietFill(this);
      return fill;
    }

    @Override
    public void setContentAreaFilled(boolean filled) {
      if (fill != null) fill.release();
      super.setContentAreaFilled(filled);
    }

    @Override
    protected void paintComponent(Graphics graphics) {
      if (fill != null) fill.paint(graphics);
      super.paintComponent(graphics);
    }

    @Override
    public Dimension getPreferredSize() {
      return isPreferredSizeSet()
          ? super.getPreferredSize()
          : atLeast(super.getPreferredSize(), height);
    }

    @Override
    public Dimension getMinimumSize() {
      return isMinimumSizeSet() ? super.getMinimumSize() : atLeast(super.getMinimumSize(), height);
    }

    /// The preferred size unless a maximum was set, so box layouts do not stretch the button.
    @Override
    public Dimension getMaximumSize() {
      return isMaximumSizeSet() ? super.getMaximumSize() : getPreferredSize();
    }
  }

  /// How a drawn toggle sizes and paints its face.
  public interface Face {
    Dimension preferredSize(JToggleButton button);

    void paint(JToggleButton button, Graphics2D g);
  }

  /// A toggle whose face the caller draws, for a choice that is shown as a picture rather than a
  /// word. It keeps the text for screen readers and reports `role`, so a set of them can read as
  /// radio buttons.
  public static JToggleButton drawnToggle(String text, AccessibleRole role, Face face) {
    return new DrawnToggle(text, role, face);
  }

  private static final class DrawnToggle extends ToggleButton {
    private final AccessibleRole role;
    private final Face face;

    DrawnToggle(String text, AccessibleRole role, Face face) {
      super(text);
      this.role = role;
      this.face = face;
      setOpaque(false);
      setContentAreaFilled(false);
      setBorderPainted(false);
      setFocusPainted(false);
      setRolloverEnabled(true);
    }

    @Override
    public Dimension getPreferredSize() {
      return isPreferredSizeSet() ? super.getPreferredSize() : face.preferredSize(this);
    }

    @Override
    protected void paintComponent(Graphics graphics) {
      var g = (Graphics2D) graphics.create();
      try {
        face.paint(this, g);
      } finally {
        g.dispose();
      }
    }

    @Override
    public AccessibleContext getAccessibleContext() {
      if (accessibleContext == null)
        accessibleContext =
            new AccessibleJToggleButton() {
              @Override
              public AccessibleRole getAccessibleRole() {
                return role;
              }
            };
      return accessibleContext;
    }
  }

  /// A toggle button sized like [ControlButton].
  private static final class ControlToggle extends ToggleButton implements QuietFill.Owner {
    private final int height;
    private @Nullable QuietFill fill;

    ControlToggle(@Nullable String text, Height height) {
      this(text, height.pixels());
    }

    ControlToggle(@Nullable String text, int height) {
      super(text);
      this.height = height;
      setMargin(inset(this.height));
      putClientProperty(FlatClientProperties.MINIMUM_HEIGHT, this.height);
    }

    @Override
    public QuietFill quietFill() {
      if (fill == null) fill = new QuietFill(this);
      return fill;
    }

    @Override
    public void setContentAreaFilled(boolean filled) {
      if (fill != null) fill.release();
      super.setContentAreaFilled(filled);
    }

    @Override
    protected void paintComponent(Graphics graphics) {
      if (fill != null) fill.paint(graphics);
      super.paintComponent(graphics);
    }

    @Override
    public Dimension getPreferredSize() {
      return isPreferredSizeSet()
          ? super.getPreferredSize()
          : atLeast(super.getPreferredSize(), height);
    }

    @Override
    public Dimension getMinimumSize() {
      return isMinimumSizeSet() ? super.getMinimumSize() : atLeast(super.getMinimumSize(), height);
    }

    @Override
    public Dimension getMaximumSize() {
      return isMaximumSizeSet() ? super.getMaximumSize() : getPreferredSize();
    }
  }
}
