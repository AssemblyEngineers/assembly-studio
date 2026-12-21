package org.assemblyengine.studio.ui;

import com.formdev.flatlaf.util.ColorFunctions;
import com.formdev.flatlaf.util.UIScale;
import java.awt.AWTEvent;
import java.awt.AlphaComposite;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.KeyEventDispatcher;
import java.awt.KeyboardFocusManager;
import java.awt.MouseInfo;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.event.AWTEventListener;
import java.awt.event.HierarchyEvent;
import java.awt.event.HierarchyListener;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.geom.RoundRectangle2D;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.LookAndFeel;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import javax.swing.border.EmptyBorder;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Tokens;

/// A rounded floating surface anchored to a Studio control. It can be laid out and painted without
/// a display; showing it uses the same modeless window as the quick picker.
public final class Popover extends StudioPanel {
  private final String widthToken;
  private final String heightToken;
  private final RoundRectangle2D.Float contentClip = new RoundRectangle2D.Float();
  private Tokens.Shadow elevation;
  private LookAndFeel lookAndFeel;
  private JDialog window;
  private JComponent suppressedAnchor;
  private final Motion.Value appear = new Motion.Value(this, Motion.FAST, 1f);

  public Popover(String widthToken, JComponent content) {
    this(widthToken, null, content);
  }

  public Popover(String widthToken, String heightToken, JComponent content) {
    super(new BorderLayout());
    this.widthToken = widthToken;
    this.heightToken = heightToken;
    setOpaque(false);
    add(content, BorderLayout.CENTER);
    // A popup window fades in. The event arrives while the window is being shown, before its first
    // paint, so the surface never shows at full strength and then drops back.
    addHierarchyListener(event -> {
      if ((event.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) != 0
          && isShowing()
          && getRootPane() != null
          && getRootPane().getContentPane() == this) {
        appear.jump(0f);
        appear.animateTo(1f);
      }
    });
  }

  @Override
  public void paint(Graphics graphics) {
    float alpha = appear.get();
    if (alpha >= 1f) {
      super.paint(graphics);
      return;
    }
    var faded = (Graphics2D) graphics.create();
    try {
      faded.setComposite(AlphaComposite.SrcOver.derive(Math.max(0f, alpha)));
      super.paint(faded);
    } finally {
      faded.dispose();
    }
  }

  /// Sizes a short set of choices from its content, rather than from a dialog width.
  public Popover(JComponent content) {
    this(null, null, content);
  }

  /// Shows information without taking focus away from the owner window or changing Tab traversal.
  public void showAt(JComponent anchor) {
    showAt(anchor, null);
  }

  /// Shows choices and gives the first control focus. Escape always returns to the anchor.
  public void showAt(JComponent anchor, JComponent firstControl) {
    if (suppressedAnchor == anchor) return;
    dismiss();
    var owner = SwingUtilities.getWindowAncestor(anchor);
    var focus = DialogFocus.capture(owner, anchor);
    var popup = DialogScaffold.popupWindow(owner, this);
    // The window must be see-through outside the rounded surface and its shadow. Fading the
    // surface's own color keeps its hue, so nothing tinted can show at the corners.
    popup.setBackground(ColorFunctions.fade(StudioTheme.color("surface-raised"), 0f));
    popup.setFocusableWindowState(firstControl != null);
    popup.pack();
    locate(popup, anchor, owner);
    finishOnDismissal(popup, anchor, owner, firstControl != null, focus);
    window = popup;
    popup.setVisible(true);
    if (firstControl != null) {
      SwingUtilities.invokeLater(firstControl::requestFocusInWindow);
    }
  }

  /// A press on the anchor closes the popover. The click that follows would open it again, so the
  /// anchor stays quiet until that press has been released and handled.
  private void reopenSuppressedFor(JComponent anchor) {
    suppressedAnchor = anchor;
    var toolkit = Toolkit.getDefaultToolkit();
    toolkit.addAWTEventListener(
        new AWTEventListener() {
          @Override
          public void eventDispatched(AWTEvent event) {
            if (event.getID() != MouseEvent.MOUSE_RELEASED) return;
            toolkit.removeAWTEventListener(this);
            SwingUtilities.invokeLater(() -> suppressedAnchor = null);
          }
        },
        AWTEvent.MOUSE_EVENT_MASK);
  }

  public void dismiss() {
    if (window != null) {
      window.dispose();
    }
  }

  /// Fits changed content without opening a new window or taking focus back from its controls.
  public void refit(JComponent anchor) {
    if (window == null || !window.isShowing() || !anchor.isShowing()) return;
    window.pack();
    locate(window, anchor, window.getOwner());
  }

  public boolean isOpen() {
    return window != null && window.isShowing();
  }

  private void finishOnDismissal(
      JDialog popup, JComponent anchor, Window owner, boolean choices, Component focus) {
    var keys = KeyboardFocusManager.getCurrentKeyboardFocusManager();
    var escape = dismissOnEscape(anchor, popup, popup::dispose);
    keys.addKeyEventDispatcher(escape);
    HierarchyListener anchorVisibility =
        event -> {
          if ((event.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) != 0
              && !anchor.isShowing()) {
            popup.dispose();
          }
        };
    anchor.addHierarchyListener(anchorVisibility);
    AWTEventListener outsidePress =
        event ->
            dismissOnOutsidePress(
                event, popup, anchor, () -> reopenSuppressedFor(anchor), popup::dispose);
    Toolkit.getDefaultToolkit().addAWTEventListener(outsidePress, AWTEvent.MOUSE_EVENT_MASK);
    var lifecycle =
        new WindowAdapter() {
          @Override
          public void windowLostFocus(WindowEvent event) {
            // On macOS a press in the owner moves focus before the press itself arrives, so the
            // popover is already gone when its anchor hears it. A press on the anchor closes it.
            if (pointerOver(anchor)) reopenSuppressedFor(anchor);
            dismissOnFocusLoss(popup::dispose).windowLostFocus(event);
          }

          @Override
          public void windowClosed(WindowEvent event) {
            Toolkit.getDefaultToolkit().removeAWTEventListener(outsidePress);
            keys.removeKeyEventDispatcher(escape);
            anchor.removeHierarchyListener(anchorVisibility);
            if (owner != null) owner.removeWindowFocusListener(this);
            if (window == popup) window = null;
            DialogFocus.restore(owner, focus);
          }
        };
    popup.addWindowListener(lifecycle);
    if (choices) {
      popup.addWindowFocusListener(lifecycle);
    } else if (owner != null) {
      owner.addWindowFocusListener(lifecycle);
    }
  }

  static boolean dismissOnOutsidePress(
      AWTEvent event, Window popup, JComponent anchor, Runnable suppressAnchor, Runnable dismiss) {
    if (event.getID() != MouseEvent.MOUSE_PRESSED
        || !(event.getSource() instanceof Component pressed)) {
      return false;
    }
    for (var at = SwingUtilities.getWindowAncestor(pressed); at != null; at = at.getOwner()) {
      if (at == popup) return false;
    }
    if (pressed instanceof Window inside && inside == popup) return false;
    if (SwingUtilities.isDescendingFrom(pressed, anchor)) suppressAnchor.run();
    dismiss.run();
    return true;
  }

  private static boolean pointerOver(JComponent anchor) {
    var pointer = MouseInfo.getPointerInfo();
    if (pointer == null || !anchor.isShowing()) return false;
    var at = pointer.getLocation();
    SwingUtilities.convertPointFromScreen(at, anchor);
    return anchor.contains(at);
  }

  static WindowAdapter dismissOnFocusLoss(Runnable dismiss) {
    return new WindowAdapter() {
      @Override
      public void windowLostFocus(WindowEvent event) {
        dismiss.run();
      }
    };
  }

  // An informational popup does not receive keys; Escape must also work in its owner.
  static KeyEventDispatcher dismissOnEscape(JComponent anchor, Window popup, Runnable close) {
    var owner = SwingUtilities.getWindowAncestor(anchor);
    return event -> {
      if (event.getID() != KeyEvent.KEY_PRESSED || event.getKeyCode() != KeyEvent.VK_ESCAPE) {
        return false;
      }
      var source = SwingUtilities.getWindowAncestor(event.getComponent());
      if (source != owner && source != popup) return false;
      close.run();
      DialogFocus.restoreExplicitly(owner, anchor);
      return true;
    };
  }

  private void locate(JDialog popup, JComponent anchor, Window owner) {
    var anchorBounds = new Rectangle(anchor.getLocationOnScreen(), anchor.getSize());
    var screen = anchor.getGraphicsConfiguration();
    var bounds = screen.getBounds();
    var screenInsets = Toolkit.getDefaultToolkit().getScreenInsets(screen);
    bounds.x += screenInsets.left;
    bounds.y += screenInsets.top;
    bounds.width -= screenInsets.left + screenInsets.right;
    bounds.height -= screenInsets.top + screenInsets.bottom;

    var shadow = getInsets();
    int gap = UIScale.scale(StudioTheme.px("space-4"));
    int above = anchorBounds.y - popup.getHeight() - gap + shadow.bottom;
    int below = anchorBounds.y + anchorBounds.height + gap - shadow.top;
    boolean preferAbove = anchorBounds.getCenterY() > owner.getBounds().getCenterY();
    boolean fitsAbove = above >= bounds.y;
    boolean fitsBelow = below + popup.getHeight() <= bounds.y + bounds.height;
    int y = fitsAbove && (preferAbove || !fitsBelow) ? above : below;
    int x = anchorBounds.x + anchorBounds.width - popup.getWidth() + shadow.right;
    popup.setLocation(
        Math.clamp(x, bounds.x, Math.max(bounds.x, bounds.x + bounds.width - popup.getWidth())),
        Math.clamp(y, bounds.y, Math.max(bounds.y, bounds.y + bounds.height - popup.getHeight())));
  }

  @Override
  public Dimension getPreferredSize() {
    var size = super.getPreferredSize();
    var shadow = getInsets();
    if (widthToken != null) {
      size.width = UIScale.scale(StudioTheme.px(widthToken)) + shadow.left + shadow.right;
    }
    if (heightToken != null) {
      size.height =
          Math.min(
              size.height, UIScale.scale(StudioTheme.px(heightToken)) + shadow.top + shadow.bottom);
    }
    return size;
  }

  @Override
  public void addNotify() {
    if (lookAndFeel != UIManager.getLookAndFeel()) StudioTheme.refreshTree(this);
    super.addNotify();
  }

  @Override
  public void updateUI() {
    super.updateUI();
    lookAndFeel = UIManager.getLookAndFeel();
    elevation = Tokens.get().shadow("shadow-popup", StudioTheme.current());
    int reach = elevation.blur() + elevation.spread();
    // The border only reserves room: paintComponent draws the shadow, rounded like the surface.
    // A drop shadow border is rectangular, so its corners stood out past the rounded surface.
    setBorder(
        elevation.blur() == 0
            ? null
            : new EmptyBorder(
                UIScale.scale(reach - elevation.y()),
                UIScale.scale(reach - elevation.x()),
                UIScale.scale(reach + elevation.y()),
                UIScale.scale(reach + elevation.x())));
  }

  @Override
  protected void paintComponent(Graphics graphics) {
    var shadow = getInsets();
    int width = getWidth() - shadow.left - shadow.right;
    int height = getHeight() - shadow.top - shadow.bottom;
    int arc = UIScale.scale(StudioTheme.px("radius-lg")) * 2;
    boolean outlined = elevation.blur() == 0;
    int edge = outlineWidth();
    var g = (Graphics2D) graphics.create();
    try {
      g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
      if (!outlined) paintShadow(g, shadow.left, shadow.top, width, height, arc);
      g.setColor(outlined ? elevation.color() : StudioTheme.color("border-subtle"));
      g.fillRoundRect(shadow.left, shadow.top, width, height, arc, arc);
      g.setColor(StudioTheme.color("surface-raised"));
      g.fillRoundRect(
          shadow.left + edge,
          shadow.top + edge,
          width - 2 * edge,
          height - 2 * edge,
          arc - 2 * edge,
          arc - 2 * edge);
    } finally {
      g.dispose();
    }
  }

  @Override
  protected void paintChildren(Graphics graphics) {
    // Opaque child panels may fill the surface, but not the outline or its rounded corners.
    var shadow = getInsets();
    int edge = outlineWidth();
    int arc = UIScale.scale(StudioTheme.px("radius-lg")) * 2 - edge * 2;
    contentClip.setRoundRect(
        shadow.left + edge,
        shadow.top + edge,
        getWidth() - shadow.left - shadow.right - edge * 2,
        getHeight() - shadow.top - shadow.bottom - edge * 2,
        arc,
        arc);
    var g = (Graphics2D) graphics.create();
    try {
      g.clip(contentClip);
      super.paintChildren(g);
    } finally {
      g.dispose();
    }
  }

  /// Approximates a blurred shadow with rings that grow one pixel at a time. Each ring adds a
  /// little opacity, so the stack is darkest at the surface's edge and fades to nothing at the
  /// blur's reach, and every ring keeps the surface's corner radius.
  private void paintShadow(Graphics2D g, int x, int y, int width, int height, int arc) {
    int reach = UIScale.scale(elevation.blur() + elevation.spread());
    if (reach <= 0) return;
    var color = elevation.color();
    int ring = Math.max(1, Math.round(color.getAlpha() * 0.6f / reach));
    g.setColor(new Color(color.getRed(), color.getGreen(), color.getBlue(), Math.min(255, ring)));
    int left = x + UIScale.scale(elevation.x()), top = y + UIScale.scale(elevation.y());
    for (int grow = reach; grow > 0; grow--)
      g.fillRoundRect(
          left - grow,
          top - grow,
          width + 2 * grow,
          height + 2 * grow,
          arc + 2 * grow,
          arc + 2 * grow);
  }

  private int outlineWidth() {
    return UIScale.scale(
        elevation.blur() == 0 ? elevation.spread() : StudioTheme.px("stroke-hairline"));
  }
}
