package org.assemblyengine.studio.editor;

import java.awt.KeyEventDispatcher;
import java.awt.KeyboardFocusManager;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.HierarchyBoundsAdapter;
import java.awt.event.HierarchyEvent;
import java.awt.event.HierarchyListener;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.beans.PropertyChangeEvent;
import java.beans.PropertyChangeListener;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import java.util.function.IntFunction;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import javax.swing.JViewport;
import javax.swing.MenuSelectionManager;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.ToolTipManager;
import javax.swing.event.CaretListener;
import javax.swing.event.ChangeListener;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.text.BadLocationException;
import javax.swing.text.Document;
import org.assemblyengine.studio.editor.AeEditor.HoverRequest;
import org.fife.ui.rsyntaxtextarea.Token;
import org.jspecify.annotations.Nullable;

/// Owns one documentation interaction on the event thread, from the first request to dismissal.
/// Incidental pointer movement can replace a preview, but cannot take over a details command.
final class DocumentationHover extends MouseAdapter implements DocumentListener {
  enum Mode {
    PREVIEW,
    DETAILS
  }

  @FunctionalInterface
  interface Presentation {
    @Nullable Runnable show(
        LanguageDocumentation content, Rectangle anchor, Mode mode, BooleanSupplier dismiss);
  }

  private final InlineSourceArea area;
  private final JViewport viewport;
  private final Presentation presentation;
  private final Timer delay;
  private final LongSupplier connectionGeneration;
  private final KeyEventDispatcher dismissOnKey = this::keyPressed;
  private final CaretListener caretMoved = event -> dismiss();
  private final PropertyChangeListener documentReplaced = this::documentReplaced;
  private final HierarchyListener visibilityChanged = this::visibilityChanged;
  private final ChangeListener viewportChanged = event -> viewportChanged();
  private final ChangeListener menuChanged =
      event -> {
        if (menuOpen()) dismiss();
      };
  private final FocusAdapter sourceFocus =
      new FocusAdapter() {
        @Override
        public void focusLost(FocusEvent event) {
          // Transferring focus to the reader is part of opening it.
          if (mode != Mode.DETAILS || pending != null) dismiss();
        }
      };
  private final HierarchyBoundsAdapter anchorMoved =
      new HierarchyBoundsAdapter() {
        @Override
        public void ancestorMoved(HierarchyEvent event) {
          dismiss();
        }
      };

  private @Nullable IntFunction<@Nullable HoverRequest> request;
  private @Nullable HoverRequest pending;
  private @Nullable MouseEvent pointer;
  private @Nullable Mode mode;
  private @Nullable VisiblePopup visible;
  private Rectangle view;
  private boolean watching;
  private boolean disposed;

  DocumentationHover(InlineSourceArea area, JViewport viewport, LongSupplier connectionGeneration) {
    this(
        area,
        viewport,
        connectionGeneration,
        (content, anchor, mode, dismiss) ->
            DocumentationPopup.show(area, content, anchor, mode, dismiss));
  }

  DocumentationHover(
      InlineSourceArea area,
      JViewport viewport,
      LongSupplier connectionGeneration,
      Presentation presentation) {
    this.area = area;
    this.viewport = viewport;
    this.presentation = presentation;
    this.connectionGeneration = connectionGeneration;
    delay = new Timer(ToolTipManager.sharedInstance().getInitialDelay(), event -> pointerSettled());
    delay.setRepeats(false);
    area.addMouseListener(this);
    area.addMouseMotionListener(this);
    area.addCaretListener(caretMoved);
    area.addFocusListener(sourceFocus);
    area.getDocument().addDocumentListener(this);
    area.addPropertyChangeListener("document", documentReplaced);
    area.addHierarchyListener(visibilityChanged);
    area.addHierarchyBoundsListener(anchorMoved);
    view = viewport.getViewRect();
    viewport.addChangeListener(viewportChanged);
  }

  void requests(@Nullable IntFunction<@Nullable CompletableFuture<Object>> request) {
    guardedRequests(
        request == null
            ? null
            : offset -> {
              var reply = request.apply(offset);
              return reply == null ? null : new HoverRequest(reply, () -> true);
            });
  }

  void guardedRequests(@Nullable IntFunction<@Nullable HoverRequest> request) {
    this.request = request;
  }

  @Override
  public void mouseMoved(MouseEvent event) {
    if (mode == Mode.DETAILS) return;
    dismiss();
    if (request == null || disposed) return;
    mode = Mode.PREVIEW;
    pointer = event;
    delay.setInitialDelay(ToolTipManager.sharedInstance().getInitialDelay());
    delay.restart();
    watch();
  }

  void pointerSettled() {
    var event = pointer;
    if (event == null) return;
    dismiss();
    if (menuOpen()) return;
    var point = event.getPoint();
    int offset = area.characterAt(point);
    if (offset < 0) return;
    var token = area.modelToToken(offset);
    // A squiggle already has a finding tooltip. Keep the two surfaces from covering one another.
    if (token != null
        && token.isPaintable()
        && !token.isCommentOrWhitespace()
        && token.getType() != Token.SEPARATOR
        && area.getToolTipText(event) == null) {
      ask(Mode.PREVIEW, () -> pointBounds(point), () -> query(offset));
    }
  }

  void askDetails(int offset, @Nullable Supplier<@Nullable HoverRequest> request) {
    // A scroll to reveal the command's caret belongs before the request, which scrolling cancels.
    if (area.isShowing()) {
      var caret = caretBounds(offset);
      if (caret != null && !area.getVisibleRect().contains(caret)) area.scrollRectToVisible(caret);
    }
    ask(Mode.DETAILS, () -> caretBounds(offset), request == null ? () -> query(offset) : request);
  }

  void showDetails(@Nullable Object reply, Point point) {
    present(reply, pointBounds(point), Mode.DETAILS);
  }

  private @Nullable HoverRequest query(int offset) {
    return request == null ? null : request.apply(offset);
  }

  private void ask(
      Mode mode, Supplier<@Nullable Rectangle> anchor, Supplier<@Nullable HoverRequest> query) {
    dismiss();
    if (disposed) return;
    var document = area.getDocument();
    long generation = connectionGeneration.getAsLong();
    var requested = query.get();
    if (requested == null) return;
    this.mode = mode;
    pending = requested;
    watch();
    requested
        .reply()
        .whenComplete((value, failure) ->
            SwingUtilities.invokeLater(() -> {
              if (pending != requested) return;
              pending = null;
              // Cancellation cannot retract a reply already queued on the event thread.
              if (failure == null
                  && area.getDocument() == document
                  && connectionGeneration.getAsLong() == generation
                  && requested.current().getAsBoolean()) present(value, anchor.get(), mode);
              else dismiss();
            }));
  }

  private void present(@Nullable Object value, @Nullable Rectangle anchor, Mode mode) {
    dismiss();
    if (disposed || anchor == null || menuOpen()) return;
    var content = LanguageDocumentation.read(value);
    if (content == null) return;
    var popup = new VisiblePopup();
    visible = popup;
    this.mode = mode;
    popup.hide = presentation.show(content, anchor, mode, popup::dismissIfCurrent);
    if (visible != popup) popup.hide();
    else if (popup.hide == null) dismiss();
    else watch();
  }

  private final class VisiblePopup {
    private @Nullable Runnable hide;

    boolean dismissIfCurrent() {
      // A close signal queued by a replaced popup must not close or take focus from its successor.
      if (visible != this) return false;
      dismiss();
      return true;
    }

    void hide() {
      if (hide != null) hide.run();
    }
  }

  private @Nullable Rectangle caretBounds(int offset) {
    try {
      var shape = area.modelToView2D(offset);
      if (shape == null) return null;
      var bounds = shape.getBounds();
      bounds.width = Math.max(1, bounds.width);
      return bounds;
    } catch (BadLocationException invalidPosition) {
      return null;
    }
  }

  private static Rectangle pointBounds(Point point) {
    return new Rectangle(point.x, point.y, 1, 1);
  }

  private void viewportChanged() {
    var current = viewport.getViewRect();
    if (current.equals(view)) return;
    view = current;
    dismiss();
  }

  private void visibilityChanged(HierarchyEvent event) {
    if ((event.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) != 0 && !area.isShowing()) {
      dismiss();
    }
  }

  private void documentReplaced(PropertyChangeEvent event) {
    dismiss();
    if (event.getOldValue() instanceof Document previous) previous.removeDocumentListener(this);
    if (event.getNewValue() instanceof Document current) current.addDocumentListener(this);
  }

  @Override
  public void mouseDragged(MouseEvent event) {
    if (mode == Mode.PREVIEW) dismiss();
  }

  @Override
  public void mouseExited(MouseEvent event) {
    if (mode == Mode.PREVIEW) dismiss();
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
    if (event.getID() != KeyEvent.KEY_PRESSED
        || SwingUtilities.getWindowAncestor(event.getComponent())
            != SwingUtilities.getWindowAncestor(area)) return false;
    boolean handled =
        event.getKeyCode() == KeyEvent.VK_ESCAPE && (visible != null || pending != null);
    dismiss();
    return handled;
  }

  private static boolean menuOpen() {
    return MenuSelectionManager.defaultManager().getSelectedPath().length != 0;
  }

  private void watch() {
    if (watching) return;
    watching = true;
    KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(dismissOnKey);
    MenuSelectionManager.defaultManager().addChangeListener(menuChanged);
  }

  void dismiss() {
    delay.stop();
    pointer = null;
    mode = null;
    if (watching) {
      KeyboardFocusManager.getCurrentKeyboardFocusManager().removeKeyEventDispatcher(dismissOnKey);
      MenuSelectionManager.defaultManager().removeChangeListener(menuChanged);
      watching = false;
    }
    var reply = pending;
    var popup = visible;
    pending = null;
    visible = null;
    if (reply != null) reply.reply().cancel(false);
    if (popup != null) popup.hide();
  }

  void dispose() {
    disposed = true;
    dismiss();
    request = null;
    area.removeMouseListener(this);
    area.removeMouseMotionListener(this);
    area.removeCaretListener(caretMoved);
    area.removeFocusListener(sourceFocus);
    area.getDocument().removeDocumentListener(this);
    area.removePropertyChangeListener("document", documentReplaced);
    area.removeHierarchyListener(visibilityChanged);
    area.removeHierarchyBoundsListener(anchorMoved);
    viewport.removeChangeListener(viewportChanged);
  }
}
