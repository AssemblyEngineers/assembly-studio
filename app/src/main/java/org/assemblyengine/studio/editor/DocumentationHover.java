package org.assemblyengine.studio.editor;

import com.formdev.flatlaf.util.UIScale;
import java.awt.KeyEventDispatcher;
import java.awt.KeyboardFocusManager;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.Toolkit;
import java.awt.event.HierarchyEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.IntFunction;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import javax.swing.JToolTip;
import javax.swing.JViewport;
import javax.swing.MenuSelectionManager;
import javax.swing.PopupFactory;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.ToolTipManager;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import org.assemblyengine.studio.editor.AeEditor.HoverRequest;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Html;
import org.fife.ui.rsyntaxtextarea.Token;

/// One non-focusing presentation for pointer documentation and the registered hover command.
final class DocumentationHover extends MouseAdapter implements DocumentListener {
  @FunctionalInterface
  interface Presentation {
    Runnable show(JToolTip tip, Point anchor);
  }

  private final InlineSourceArea area;
  private final Presentation presentation;
  private final Timer delay;
  private final LongSupplier connectionGeneration;
  private final KeyEventDispatcher dismissOnKey = this::keyPressed;
  private IntFunction<HoverRequest> request;
  private HoverRequest pending;
  private MouseEvent pointer;
  private Runnable hidePopup;
  private boolean watchingKeys;

  DocumentationHover(InlineSourceArea area, JViewport viewport, LongSupplier connectionGeneration) {
    this(area, viewport, connectionGeneration, (tip, anchor) -> popup(area, tip, anchor));
  }

  DocumentationHover(
      InlineSourceArea area,
      JViewport viewport,
      LongSupplier connectionGeneration,
      Presentation presentation) {
    this.area = area;
    this.presentation = presentation;
    this.connectionGeneration = connectionGeneration;
    delay = new Timer(ToolTipManager.sharedInstance().getInitialDelay(), event -> pointerSettled());
    delay.setRepeats(false);
    area.addMouseListener(this);
    area.addMouseMotionListener(this);
    area.getDocument().addDocumentListener(this);
    area.addHierarchyListener(event -> {
      if ((event.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) != 0 && !area.isShowing())
        dismiss();
    });
    viewport.addChangeListener(
        new javax.swing.event.ChangeListener() {
          private int x = area.getX();
          private int y = area.getY();

          @Override
          public void stateChanged(javax.swing.event.ChangeEvent event) {
            if (x == area.getX() && y == area.getY()) return;
            x = area.getX();
            y = area.getY();
            dismiss();
          }
        });
  }

  void requests(IntFunction<CompletableFuture<Object>> request) {
    guardedRequests(
        request == null
            ? null
            : offset -> {
              var reply = request.apply(offset);
              return reply == null ? null : new HoverRequest(reply, () -> true);
            });
  }

  void guardedRequests(IntFunction<HoverRequest> request) {
    this.request = request;
  }

  @Override
  public void mouseMoved(MouseEvent event) {
    dismiss();
    if (request == null) return;
    pointer = event;
    delay.setInitialDelay(ToolTipManager.sharedInstance().getInitialDelay());
    delay.restart();
    watchKeys();
  }

  void pointerSettled() {
    var event = pointer;
    dismiss();
    if (event == null || MenuSelectionManager.defaultManager().getSelectedPath().length != 0)
      return;
    var point = event.getPoint();
    int offset = area.characterAt(point);
    if (offset < 0) return;
    var token = area.modelToToken(offset);
    // A squiggle already has a finding tooltip. Keep the two surfaces from covering one another.
    if (token != null
        && token.isPaintable()
        && !token.isCommentOrWhitespace()
        && token.getType() != Token.SEPARATOR
        && area.getToolTipText(event) == null) ask(offset, point);
  }

  void ask(int offset, Point point) {
    ask(point, () -> request == null ? null : request.apply(offset));
  }

  void ask(Point point, Supplier<HoverRequest> query) {
    dismiss();
    long generation = connectionGeneration.getAsLong();
    var requested = query.get();
    if (requested == null) return;
    pending = requested;
    watchKeys();
    requested
        .reply()
        .whenComplete((value, failure) ->
            SwingUtilities.invokeLater(() -> {
              if (pending != requested) return;
              if (failure == null
                  && connectionGeneration.getAsLong() == generation
                  && requested.current().getAsBoolean()) show(value, point);
              else dismiss();
            }));
  }

  void show(Object value, Point point) {
    var text = text(value);
    dismiss();
    if (text == null) return;
    var tip = new JToolTip();
    tip.setComponent(area);
    tip.setFocusable(false);
    tip.getAccessibleContext().setAccessibleName("Hover information");
    tip.setFont(StudioTheme.font("ui-small"));
    int width = StudioTheme.px("editor-soft-wrap-width");
    int padding = StudioTheme.px("space-6");
    tip.setTipText(
        "<html><body style='width: "
            + width
            + "px; padding: "
            + padding
            + "px'>"
            + Html.escape(text).replace("\n", "<br>")
            + "</body></html>");
    hidePopup = presentation.show(tip, point);
    if (hidePopup != null) watchKeys();
  }

  static String text(Object value) {
    Object contents = value instanceof Map<?, ?> map ? map.get("contents") : null;
    if (contents instanceof Map<?, ?> markup) contents = markup.get("value");
    return contents instanceof String text && !text.isBlank() ? text : null;
  }

  private static Runnable popup(InlineSourceArea area, JToolTip tip, Point anchor) {
    if (!area.isShowing()) return null;
    var point = new Point(anchor);
    SwingUtilities.convertPointToScreen(point, area);
    var config = area.getGraphicsConfiguration();
    var screen = new Rectangle(config.getBounds());
    var insets = Toolkit.getDefaultToolkit().getScreenInsets(config);
    screen.x += insets.left;
    screen.y += insets.top;
    screen.width -= insets.left + insets.right;
    screen.height -= insets.top + insets.bottom;
    var size = tip.getPreferredSize();
    int gap = UIScale.scale(StudioTheme.px("space-12"));
    int x = Math.max(screen.x, Math.min(point.x, screen.x + screen.width - size.width));
    int y =
        Math.max(
            screen.y,
            point.y + gap + size.height <= screen.y + screen.height
                ? point.y + gap
                : point.y - gap - size.height);
    var popup = PopupFactory.getSharedInstance().getPopup(area, tip, x, y);
    popup.show();
    return popup::hide;
  }

  @Override
  public void mouseDragged(MouseEvent event) {
    dismiss();
  }

  @Override
  public void mouseExited(MouseEvent event) {
    dismiss();
  }

  @Override
  public void mousePressed(MouseEvent event) {
    dismiss();
  }

  @Override
  public void insertUpdate(DocumentEvent event) {
    dismiss();
  }

  @Override
  public void removeUpdate(DocumentEvent event) {
    dismiss();
  }

  @Override
  public void changedUpdate(DocumentEvent event) {
    dismiss();
  }

  private boolean keyPressed(KeyEvent event) {
    if (event.getID() != KeyEvent.KEY_PRESSED) return false;
    boolean handled =
        event.getKeyCode() == KeyEvent.VK_ESCAPE && (hidePopup != null || pending != null);
    dismiss();
    return handled;
  }

  private void watchKeys() {
    if (watchingKeys) return;
    watchingKeys = true;
    KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(dismissOnKey);
  }

  void dismiss() {
    delay.stop();
    pointer = null;
    var reply = pending;
    pending = null;
    if (reply != null) reply.reply().cancel(false);
    if (hidePopup != null) hidePopup.run();
    hidePopup = null;
    if (watchingKeys) {
      KeyboardFocusManager.getCurrentKeyboardFocusManager().removeKeyEventDispatcher(dismissOnKey);
      watchingKeys = false;
    }
  }
}
