package org.assemblyengine.studio.editor;

import com.formdev.flatlaf.util.UIScale;
import java.awt.Cursor;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.Shape;
import java.awt.event.ActionEvent;
import java.awt.event.HierarchyEvent;
import java.awt.event.InputEvent;
import java.awt.event.InputMethodEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Rectangle2D;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiFunction;
import java.util.function.BiPredicate;
import javax.accessibility.Accessible;
import javax.accessibility.AccessibleContext;
import javax.swing.AbstractAction;
import javax.swing.Icon;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPopupMenu;
import javax.swing.JViewport;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.event.ChangeListener;
import javax.swing.text.BadLocationException;
import javax.swing.text.DefaultEditorKit;
import javax.swing.text.Document;
import javax.swing.text.EditorKit;
import javax.swing.text.Element;
import javax.swing.text.JTextComponent;
import javax.swing.text.Position;
import javax.swing.text.Segment;
import javax.swing.text.TabExpander;
import javax.swing.text.View;
import org.assemblyengine.studio.editor.AeEditor.FindingMark;
import org.assemblyengine.studio.theme.StudioTheme;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextAreaEditorKit;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextAreaUI;
import org.fife.ui.rsyntaxtextarea.RSyntaxUtilities;
import org.fife.ui.rsyntaxtextarea.SyntaxView;
import org.fife.ui.rsyntaxtextarea.Token;
import org.fife.ui.rsyntaxtextarea.TokenPainter;
import org.fife.ui.rsyntaxtextarea.WrappedSyntaxView;
import org.fife.ui.rtextarea.IconRowHeader;
import org.fife.ui.rtextarea.LineNumberList;
import org.fife.ui.rtextarea.RTextArea;
import org.fife.ui.rtextarea.RTextAreaUI;
import org.fife.ui.rtextarea.RTextScrollPane;
import org.fife.ui.rtextarea.RUndoManager;
import org.jspecify.annotations.Nullable;

/// Keeps a single component between two source lines without inserting text or splitting the
/// buffer.
class InlineSourceArea extends OffscreenTextArea {
  private static final String CLOSE_CARD = "finding.close";
  // Leading whitespace is read this far at most; a deeper indent is capped at half a row anyway.
  private static final int MAX_INDENT_COLUMNS = 256;
  private static final EditorKit EDITOR_KIT =
      new RSyntaxTextAreaEditorKit() {
        @Override
        public IconRowHeader createIconRowHeader(RTextArea text) {
          return new SourceMarks((InlineSourceArea) text);
        }

        @Override
        public LineNumberList createLineNumberList(RTextArea area) {
          return new GapLineNumbers((InlineSourceArea) area);
        }
      };

  private final int sourceRightInset = getRightHandSideCorrection();
  private Map<Integer, FindingMark> findingMarks = Map.of();
  private int selectedFirst = -1;
  private int selectedLast = -1;
  private @Nullable List<JLabel> accessibleMarks;
  private @Nullable JComponent card;
  // The card is pinned to the visible left edge. Layout alone placed it only when something else
  // relaid the editor, so a horizontal scroll moved it one way and left it behind the other way.
  private final ChangeListener viewMoved = event -> pinCard();
  private @Nullable JViewport scrolledBy;
  private @Nullable Position anchor;
  private int cardHeight;
  private Runnable layoutChanged = () -> {};
  private @Nullable BiFunction<Integer, Point, JPopupMenu> contextMenu;
  private boolean locked;
  private Runnable wordTyped = () -> {};
  private boolean entering;
  private BiPredicate<Boolean, Runnable> deferredHistory = (redo, step) -> false;

  void onWordTyped(Runnable listener) {
    wordTyped = listener;
  }

  // Only the typing binding runs here, after Swing has updated the document and caret. A load,
  // paste, undo or completion insertion can produce the same document events as a keystroke.
  @Override
  protected boolean processKeyBinding(
      KeyStroke stroke, KeyEvent event, int condition, boolean pressed) {
    char key = event.getKeyChar();
    boolean typing =
        event.getID() == KeyEvent.KEY_TYPED
            && (Character.isLetterOrDigit(key) || key == '_')
            && isEditable()
            && isEnabled();
    int before = getCaretPosition();
    boolean replacedSelection = getSelectionStart() != getSelectionEnd();
    boolean handled;
    entering = pressed && event.getKeyCode() == KeyEvent.VK_ENTER;
    try {
      handled = super.processKeyBinding(stroke, event, condition, pressed);
    } finally {
      entering = false;
    }
    if (handled && typing && (replacedSelection || getCaretPosition() != before)) wordTyped.run();
    return handled;
  }

  /// The popup uses the same action for Enter and Tab. Only Enter can start a new line.
  boolean entering() {
    return entering;
  }

  /// Use the editor's normal break action, including its indentation behavior.
  void insertLineBreak() {
    var action = getActionMap().get(DefaultEditorKit.insertBreakAction);
    action.actionPerformed(new ActionEvent(this, ActionEvent.ACTION_PERFORMED, "\n"));
  }

  /// Keeps the text from ever being typed into, whatever later makes editors editable again.
  void lockReadOnly() {
    locked = true;
    super.setEditable(false);
  }

  @Override
  public void setEditable(boolean editable) {
    super.setEditable(editable && !locked);
  }

  @Nullable FindingMark findingMarkAt(int line) {
    return findingMarks.get(line);
  }

  void contextMenu(BiFunction<Integer, Point, JPopupMenu> contextMenu) {
    this.contextMenu = contextMenu;
  }

  @Nullable JPopupMenu prepareContextMenu(Point point) {
    int offset = viewToModel2D(point);
    if (offset < 0 || contextMenu == null) return null;
    int character = characterAt(point);
    if (character < getSelectionStart() || character >= getSelectionEnd()) setCaretPosition(offset);
    return contextMenu.apply(character < 0 ? offset : character, point);
  }

  /// Unlike viewToModel2D, this does not snap blank space to the nearest character or line.
  int characterAt(Point point) {
    int offset = viewToModel2D(point);
    if (offset < 0) return -1;
    try {
      var caret = modelToView2D(offset);
      if (caret == null || point.y < caret.getY() || point.y >= caret.getMaxY()) return -1;
      if (point.x < caret.getX()) return precedingCharacterAt(point, offset, caret);
      if (offset == getDocument().getLength()) return -1;
      var next = modelToView2D(offset + 1);
      if (next == null) return -1;
      double right =
          next.getY() == caret.getY() ? next.getX() : wrappedCharacterRight(offset, caret);
      return point.x < right ? offset : -1;
    } catch (BadLocationException impossible) {
      throw new IllegalStateException(impossible);
    }
  }

  private int precedingCharacterAt(Point point, int offset, Rectangle2D caret)
      throws BadLocationException {
    if (offset == 0) return -1;
    var previous = modelToView2D(offset - 1);
    return previous != null && previous.getY() == caret.getY() && point.x >= previous.getX()
        ? offset - 1
        : -1;
  }

  private double wrappedCharacterRight(int offset, Rectangle2D caret) {
    // The next caret belongs to another row, so use this character's width instead.
    var token = modelToToken(offset);
    if (token == null) return caret.getX();
    return caret.getX()
        + getFontMetricsForTokenType(token.getType())
            .charWidth(token.charAt(offset - token.getOffset()));
  }

  void onGapChanged(Runnable listener) {
    layoutChanged = listener;
  }

  boolean hasCard() {
    return card != null;
  }

  InlineSourceArea(String text) {
    super(text);
    // The library's shared undo actions replace their titles as the undo history changes.
    // Studio owns the menu and its stable action names.
    setPopupMenu(null);
    setLayout(null);
    addHierarchyListener(event -> {
      if ((event.getChangeFlags() & HierarchyEvent.PARENT_CHANGED) != 0) followViewport();
    });
    getInputMap(WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
        .put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), CLOSE_CARD);
    // The library binds Home and End to the ends of the whole document on macOS, so End on a
    // line put the text after the file's last brace. They move along the line, as in other code
    // editors there; the library's line start is smart, first to the indent and then column 0.
    // Command with the arrows keeps the library's macOS meaning: the line with Left and Right,
    // the document with Up and Down.
    var keys = getInputMap(WHEN_FOCUSED);
    keys.put(KeyStroke.getKeyStroke(KeyEvent.VK_HOME, 0), DefaultEditorKit.beginLineAction);
    keys.put(KeyStroke.getKeyStroke(KeyEvent.VK_END, 0), DefaultEditorKit.endLineAction);
    keys.put(
        KeyStroke.getKeyStroke(KeyEvent.VK_HOME, InputEvent.SHIFT_DOWN_MASK),
        DefaultEditorKit.selectionBeginLineAction);
    keys.put(
        KeyStroke.getKeyStroke(KeyEvent.VK_END, InputEvent.SHIFT_DOWN_MASK),
        DefaultEditorKit.selectionEndLineAction);
    getActionMap()
        .put(
            CLOSE_CARD,
            new AbstractAction() {
              @Override
              public boolean isEnabled() {
                return gapHeight() != 0;
              }

              @Override
              public void actionPerformed(ActionEvent event) {
                closeCard();
              }
            });
  }

  /// Brings the caret into view from the start of its line while the caret is in the line's
  /// indentation.
  ///
  /// The caret asks for its own thin rectangle, and the view scrolls only as far as that. After a
  /// line wider than the editor had scrolled it right, the caret back in a line's indentation, as
  /// after Enter or a `}` that goes back a level, stopped the view a column or two short of the
  /// left edge, and every line lost its first characters until the builder scrolled by hand.
  @Override
  public void scrollRectToVisible(Rectangle wanted) {
    var port = SwingUtilities.getAncestorOfClass(javax.swing.JViewport.class, this);
    if (port instanceof javax.swing.JViewport viewport
        && wanted.x > 0
        && wanted.x + wanted.width <= viewport.getExtentSize().width
        && caretInIndentation(wanted))
      wanted = new Rectangle(0, wanted.y, wanted.x + wanted.width, wanted.height);
    super.scrollRectToVisible(wanted);
  }

  /// Whether `wanted` is the caret's own rectangle and the caret is at or within the whitespace
  /// that starts its line.
  private boolean caretInIndentation(Rectangle wanted) {
    try {
      int caret = getCaretPosition();
      int start = getLineStartOffset(getLineOfOffset(caret));
      if (!getText(start, caret - start).isBlank()) return false;
      var at = modelToView2D(caret);
      return at != null && Math.abs(at.getX() - wanted.x) < 1;
    } catch (BadLocationException outside) {
      return false;
    }
  }

  @Override
  protected Document createDefaultModel() {
    return new SourceDocument();
  }

  @Override
  protected void processInputMethodEvent(InputMethodEvent event) {
    var document = (SourceDocument) getDocument();
    if (event.getID() != InputMethodEvent.INPUT_METHOD_TEXT_CHANGED
        || event.isConsumed()
        || !isEditable()) {
      super.processInputMethodEvent(event);
      return;
    }
    var previousDraft = document.composition();
    var text = event.getText();
    if (previousDraft != null
        || text != null
            && text.getEndIndex() - text.getBeginIndex() > event.getCommittedCharacterCount()) {
      linkedUndo().sealTyping();
    }
    boolean wasUpdating = document.setUpdatingComposition(true);
    try {
      document.finishEmptyComposition();
      super.processInputMethodEvent(event);
    } finally {
      document.setUpdatingComposition(wasUpdating);
      if (previousDraft != document.composition()) {
        linkedUndo().compositionChanged();
      }
    }
  }

  @Override
  protected boolean saveComposedText(int position) {
    var document = (SourceDocument) getDocument();
    boolean wasUpdating = document.setUpdatingComposition(true);
    try {
      return super.saveComposedText(position);
    } finally {
      document.setUpdatingComposition(wasUpdating);
    }
  }

  @Override
  protected void restoreComposedText() {
    var document = (SourceDocument) getDocument();
    boolean wasUpdating = document.setUpdatingComposition(true);
    try {
      super.restoreComposedText();
    } finally {
      document.setUpdatingComposition(wasUpdating);
      linkedUndo().compositionChanged();
    }
  }

  /// Sets who may take an undo or redo off the area's hands to run later: `deferred` is told
  /// whether it is a redo and given the step, and answers true when it has taken it.
  void deferHistory(BiPredicate<Boolean, Runnable> deferred) {
    deferredHistory = deferred;
  }

  @Override
  public void undoLastAction() {
    if (!deferredHistory.test(false, super::undoLastAction)) super.undoLastAction();
  }

  @Override
  public void redoLastAction() {
    if (!deferredHistory.test(true, super::redoLastAction)) super.redoLastAction();
  }

  @Override
  protected RUndoManager createUndoManager() {
    return new LinkedUndo(this);
  }

  LinkedUndo linkedUndo() {
    return (LinkedUndo) getUndoManager();
  }

  void showAfter(int line, JComponent component) throws BadLocationException {
    var position = getDocument().createPosition(getLineStartOffset(line));
    if (card != null) remove(card);
    cardHeight = component.getPreferredSize().height;
    card = component;
    anchor = position;
    add(card);
    refreshGap();
  }

  void closeCard() {
    if (card == null) return;
    removeCard();
    requestFocusInWindow();
  }

  void removeCard() {
    if (card == null) return;
    remove(card);
    card = null;
    cardHeight = 0;
    anchor = null;
    refreshGap();
  }

  /// Marks the lines of the element selected on the site, so its text shows the color its cells
  /// have in the views. `first` and `last` are zero-based and inclusive; a negative `first` marks
  /// none.
  void selectedLines(int first, int last) {
    if (selectedFirst == first && selectedLast == last) return;
    selectedFirst = first;
    selectedLast = last;
    var pane = SwingUtilities.getAncestorOfClass(RTextScrollPane.class, this);
    if (pane != null) pane.repaint();
  }

  boolean selectedLine(int line) {
    return selectedFirst >= 0 && line >= selectedFirst && line <= selectedLast;
  }

  void findingMarks(Map<Integer, FindingMark> marks) {
    findingMarks = marks;
    accessibleMarks = null;
    if (accessibleContext != null)
      accessibleContext.firePropertyChange(
          AccessibleContext.ACCESSIBLE_VISIBLE_DATA_PROPERTY, false, true);
    int correction = sourceRightInset;
    if (!marks.isEmpty()) {
      var metrics = getFontMetrics(StudioTheme.font("ui-small"));
      int gap = titleGap();
      for (var mark : marks.values())
        correction = Math.max(correction, gap + metrics.stringWidth(mark.title()));
    }
    // The unwrapped editor can scroll to titles beyond the longest source line.
    if (getRightHandSideCorrection() != correction) {
      setRightHandSideCorrection(correction);
      revalidate();
    }
    var gutter = RSyntaxUtilities.getGutter(this);
    if (gutter != null) gutter.repaint();
    repaint();
  }

  @Override
  public AccessibleContext getAccessibleContext() {
    if (accessibleContext == null) accessibleContext = new AccessibleSourceArea();
    return accessibleContext;
  }

  private final class AccessibleSourceArea extends AccessibleJTextArea {
    @Override
    public int getAccessibleChildrenCount() {
      return super.getAccessibleChildrenCount() + findingMarks.size();
    }

    @Override
    public @Nullable Accessible getAccessibleChild(int index) {
      int children = super.getAccessibleChildrenCount();
      if (index < children) return super.getAccessibleChild(index);
      int marker = index - children;
      if (marker >= findingMarks.size()) return null;
      if (accessibleMarks == null)
        accessibleMarks =
            findingMarks.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(entry -> {
                  var text = new JLabel(entry.getValue().title());
                  var context = text.getAccessibleContext();
                  context.setAccessibleName(entry.getValue().description());
                  context.setAccessibleParent(InlineSourceArea.this);
                  return text;
                })
                .toList();
      return accessibleMarks.get(marker);
    }
  }

  @Override
  protected void paintComponent(Graphics graphics) {
    super.paintComponent(graphics);
    if (findingMarks.isEmpty()) return;
    var clip = graphics.getClipBounds();
    if (clip == null) clip = getVisibleRect();
    graphics.setFont(StudioTheme.font("ui-small"));
    graphics.setColor(StudioTheme.color("text-muted"));
    var metrics = graphics.getFontMetrics();
    int last = lineAt(clip.y + clip.height);
    for (int line = lineAt(clip.y); line <= last; line++) {
      var mark = findingMarks.get(line);
      if (mark == null) continue;
      var bounds = titleBounds(line, mark, metrics);
      if (bounds != null && bounds.intersects(clip))
        graphics.drawString(mark.title(), bounds.x, bounds.y + metrics.getAscent());
    }
  }

  @Override
  protected void processMouseEvent(MouseEvent event) {
    if (contextMenu != null && event.isPopupTrigger()) {
      var popup = prepareContextMenu(event.getPoint());
      if (popup != null && isShowing()) {
        requestFocusInWindow();
        popup.show(this, event.getX(), event.getY());
      }
      event.consume();
      return;
    }
    if (event.getID() == MouseEvent.MOUSE_CLICKED && SwingUtilities.isLeftMouseButton(event)) {
      var mark = titleAt(event.getPoint());
      if (mark != null) {
        mark.open().run();
        return;
      }
    }
    super.processMouseEvent(event);
  }

  @Override
  protected void processMouseMotionEvent(MouseEvent event) {
    super.processMouseMotionEvent(event);
    if (event.getID() == MouseEvent.MOUSE_MOVED)
      setCursor(
          Cursor.getPredefinedCursor(
              titleAt(event.getPoint()) == null ? Cursor.TEXT_CURSOR : Cursor.HAND_CURSOR));
  }

  @Override
  public String getToolTipText(MouseEvent event) {
    var mark = titleAt(event.getPoint());
    return mark == null
        ? super.getToolTipText(event)
        : "<html>" + org.assemblyengine.studio.ui.Html.escape(mark.description()) + "</html>";
  }

  private @Nullable FindingMark titleAt(Point point) {
    if (findingMarks.isEmpty()) return null;
    int line = lineAt(point.y);
    var mark = findingMarks.get(line);
    if (mark == null) return null;
    var bounds = titleBounds(line, mark, getFontMetrics(StudioTheme.font("ui-small")));
    return bounds != null && bounds.contains(point) ? mark : null;
  }

  private @Nullable Rectangle titleBounds(int line, FindingMark mark, FontMetrics metrics) {
    try {
      int end = Math.min(getDocument().getLength(), getLineEndOffset(line) - 1);
      var caret = modelToView2D(end);
      if (caret == null) return null;
      int x = (int) caret.getX() + titleGap();
      int y = (int) caret.getY() + getMaxAscent() - metrics.getAscent();
      return new Rectangle(x, y, metrics.stringWidth(mark.title()), metrics.getHeight());
    } catch (BadLocationException impossible) {
      throw new IllegalStateException(impossible);
    }
  }

  private static int titleGap() {
    return UIScale.scale(StudioTheme.px("space-12"));
  }

  private int lineAt(int y) {
    int offset = viewToModel2D(new Point(0, y));
    return getDocument().getDefaultRootElement().getElementIndex(offset);
  }

  private int visualRowsHeight(int line, int top) {
    if (!getLineWrap()) return getLineHeight();
    try {
      int end = Math.min(getDocument().getLength(), getLineEndOffset(line) - 1);
      var last = modelToView2D(end);
      return last == null ? getLineHeight() : (int) last.getMaxY() - top;
    } catch (BadLocationException impossible) {
      throw new IllegalStateException(impossible);
    }
  }

  private void refreshGap() {
    doLayout();
    possiblyUpdateCurrentLineHighlightLocation();
    revalidate();
    var gutter = RSyntaxUtilities.getGutter(this);
    if (gutter != null) gutter.repaint();
    repaint();
    layoutChanged.run();
  }

  @Override
  public void doLayout() {
    super.doLayout();
    if (card == null) return;
    card.setVisible(gapHeight() != 0);
    if (!card.isVisible()) return;
    var insets = getInsets();
    int x = insets.left + padding();
    int width = Math.max(1, getVisibleRect().width - x - insets.right - padding());
    if (width <= 1) width = Math.max(1, getWidth() - x - insets.right - padding());
    card.setSize(width, cardHeight);
    int height = card.getPreferredSize().height;
    if (height != cardHeight) {
      cardHeight = height;
      revalidate();
    }
    card.setBounds(getVisibleRect().x + x, gapStart(insets.top) + padding(), width, height);
  }

  /// Follows the viewport the area is in, so a scroll in either direction keeps the card pinned.
  private void followViewport() {
    var now = getParent() instanceof JViewport viewport ? viewport : null;
    if (now == scrolledBy) return;
    if (scrolledBy != null) scrolledBy.removeChangeListener(viewMoved);
    scrolledBy = now;
    if (now != null) now.addChangeListener(viewMoved);
  }

  private void pinCard() {
    if (card == null || !card.isVisible()) return;
    int x = getVisibleRect().x + getInsets().left + padding();
    if (card.getX() != x) card.setLocation(x, card.getY());
  }

  private int gapLine() {
    // Only asked while a card shows, and the card and its anchor are set and cleared together.
    var anchor = Objects.requireNonNull(this.anchor);
    return getDocument().getDefaultRootElement().getElementIndex(anchor.getOffset());
  }

  private int gapHeight() {
    return card == null || isCodeFoldingEnabled() ? 0 : cardHeight + 2 * padding();
  }

  private int gapStart(int editorTop) {
    if (getLineWrap()) {
      try {
        int line = gapLine();
        var last =
            modelToView2D(
                Math.max(
                    getLineStartOffset(line),
                    Math.min(getDocument().getLength(), getLineEndOffset(line) - 1)));
        if (last != null) return (int) last.getMaxY();
      } catch (BadLocationException impossible) {
        throw new IllegalStateException(impossible);
      }
    }
    return editorTop + (gapLine() + 1) * getLineHeight();
  }

  private static int padding() {
    return UIScale.scale(StudioTheme.px("space-6"));
  }

  @Override
  protected RTextAreaUI createRTextAreaUI() {
    return new RSyntaxTextAreaUI(this) {
      @Override
      public View create(Element element) {
        return getLineWrap()
            ? new WrappedGapView(element)
            : new GapView(element, InlineSourceArea.this);
      }

      @Override
      public EditorKit getEditorKit(JTextComponent component) {
        return EDITOR_KIT;
      }
    };
  }

  // WrappedSyntaxView uses the child span for drawing, mouse hits and gutter numbers.
  // Extending the anchor's span moves all three, including when only the lower rows repaint.
  //
  // A continuation row starts at its line's indent, as in JetBrains, so wrapped text stays under
  // the line it belongs to: rows are measured narrower by the indent, painted at it, and placed
  // there by modelToView, which the caret, highlights and line titles all read.
  private final class WrappedGapView extends WrappedSyntaxView {
    private final Segment leading = new Segment();

    WrappedGapView(Element element) {
      super(element);
    }

    @Override
    protected int getSpan(int axis, int index) {
      return super.getSpan(axis, index)
          + (axis == Y_AXIS && card != null && index == gapLine() ? gapHeight() : 0);
    }

    @Override
    public float getPreferredSpan(int axis) {
      return super.getPreferredSpan(axis) + (axis == Y_AXIS ? gapHeight() : 0);
    }

    @Override
    public int viewToModel(float x, float y, Shape allocation, Position.Bias[] bias) {
      if (gapHeight() != 0) {
        int start = gapStart(allocation.getBounds().y);
        if (y >= start && y < start + gapHeight()) {
          bias[0] = Position.Bias.Forward;
          return Math.min(
              getDocument().getLength(), getElement().getElement(gapLine()).getEndOffset() - 1);
        }
      }
      int offset = super.viewToModel(x, y, allocation, bias);
      var line = lineOf(offset);
      int indent = indent(line);
      if (indent == 0 || onFirstRow(line, y, allocation)) return offset;
      return super.viewToModel(x - indent, y, allocation, bias);
    }

    @Override
    public @Nullable Shape modelToView(int pos, Shape allocation, Position.Bias bias)
        throws BadLocationException {
      var shape = super.modelToView(pos, allocation, bias);
      if (shape == null) return null;
      // A backward position belongs to the row of the character before it.
      var line = lineOf(bias == Position.Bias.Backward ? Math.max(0, pos - 1) : pos);
      int indent = indent(line);
      var bounds = shape.getBounds2D();
      if (indent == 0 || onFirstRow(line, (float) bounds.getY(), allocation)) return shape;
      if (shape instanceof Rectangle rectangle) {
        rectangle.x += indent;
        return rectangle;
      }
      bounds.setRect(bounds.getX() + indent, bounds.getY(), bounds.getWidth(), bounds.getHeight());
      return bounds;
    }

    private boolean onFirstRow(Element line, float y, Shape allocation) {
      try {
        var first = super.modelToView(line.getStartOffset(), allocation, Position.Bias.Forward);
        return first == null || y < first.getBounds2D().getMaxY();
      } catch (BadLocationException stale) {
        return true;
      }
    }

    @Override
    protected void drawView(
        TokenPainter painter,
        Graphics2D g,
        Rectangle r,
        View view,
        int fontHeight,
        int y,
        int line) {
      super.drawView(indented(painter, r, view), g, r, view, fontHeight, y, line);
    }

    @Override
    protected void drawViewWithSelection(
        TokenPainter painter,
        Graphics2D g,
        Rectangle r,
        View view,
        int fontHeight,
        int y,
        int selStart,
        int selEnd) {
      super.drawViewWithSelection(
          indented(painter, r, view), g, r, view, fontHeight, y, selStart, selEnd);
    }

    private TokenPainter indented(TokenPainter painter, Rectangle r, View view) {
      int indent = indent(view.getElement());
      return indent == 0
          ? painter
          : new ContinuationPainter(painter, r.x, view.getStartOffset(), indent);
    }

    /// How far the line's continuation rows start from the left: the width of its own leading
    /// whitespace, at most half the row, so a deeply indented line keeps room for its text.
    private int indent(Element line) {
      int start = line.getStartOffset();
      int length = Math.min(line.getEndOffset() - 1 - start, MAX_INDENT_COLUMNS);
      if (length <= 0) return 0;
      try {
        getDocument().getText(start, length, leading);
      } catch (BadLocationException stale) {
        return 0;
      }
      var area = (RSyntaxTextArea) getContainer();
      int tab = Math.max(1, area.getTabSize());
      int columns = 0;
      int count = 0;
      for (; count < leading.count; count++) {
        char c = leading.array[leading.offset + count];
        if (c == ' ') columns++;
        else if (c == '\t') columns += tab - columns % tab;
        else break;
      }
      if (columns == 0 || count == leading.count) return 0;
      int width = columns * area.getFontMetrics(area.getFont()).charWidth(' ');
      int row = getWidth();
      return row <= 0 || row == Integer.MAX_VALUE ? width : Math.min(width, row / 2);
    }

    private Element lineOf(int offset) {
      var root = getDocument().getDefaultRootElement();
      return root.getElement(root.getElementIndex(offset));
    }

    // RSyntaxTextArea adds the allocation's top twice when it places a line and takes back only
    // the margin, assuming the insets are the margin. Studio's border makes the insets larger, so
    // without this the caret, highlights and line titles sat below the text they belong to.
    @Override
    public Shape getChildAllocation(int index, Shape allocation) {
      var child = super.getChildAllocation(index, allocation);
      if (child instanceof Rectangle rectangle) rectangle.y -= doubledTop(allocation.getBounds().y);
      return child;
    }

    @Override
    protected View getViewAtPoint(int x, int y, Rectangle allocation) {
      int top = allocation.y;
      var view = super.getViewAtPoint(x, y, allocation);
      allocation.y -= doubledTop(top);
      return view;
    }

    private int doubledTop(int top) {
      var margin = getMargin();
      return top - (margin == null ? 0 : margin.top);
    }

    // A row never starts with the punctuation that closes the value before it, such as ", -56",
    // "]]" or "} level", or with the "=" that binds a value to its name: such a break, or one
    // inside a word, moves back to the last space that is followed by the start of a value.
    @Override
    protected int calculateBreakPosition(int start, Token tokens, float x) {
      int fits = fits(start, tokens, x);
      var document = getDocument();
      int lineEnd = lineOf(start).getEndOffset();
      if (fits <= start + 1 || fits >= lineEnd - 1) return fits;
      try {
        var row = document.getText(start, fits - start + 1);
        int split = fits - start;
        if (!continues(row.charAt(split))
            && (Character.isWhitespace(row.charAt(split - 1))
                || Character.isWhitespace(row.charAt(split)))) return fits;
        for (int at = split - 1; at > 0; at--) {
          char next = row.charAt(at);
          if (Character.isWhitespace(row.charAt(at - 1))
              && !Character.isWhitespace(next)
              && !continues(next)) return row.substring(0, at).isBlank() ? fits : start + at;
        }
      } catch (BadLocationException stale) {
        return fits;
      }
      return fits;
    }

    // WrappedSyntaxView's own measure, with a continuation row narrower by its indent.
    private int fits(int start, Token tokens, float x) {
      var area = (RSyntaxTextArea) getContainer();
      float room = getWidth();
      if (room == Integer.MAX_VALUE) room = getPreferredSpan(X_AXIS);
      var line = lineOf(start);
      if (start > line.getStartOffset()) room -= indent(line);
      // At least one character fits, so a row always moves on, however narrow the editor.
      room = Math.max(room, area.getFontMetrics(area.getFont()).charWidth('m'));
      int at = start;
      for (var token = tokens; token != null && token.isPaintable(); token = token.getNextToken()) {
        float width = token.getWidth(area, this, x);
        if (width > room) {
          if (at == start) return token.getOffsetBeforeX(area, this, 0, room);
          // The next row starts after the whitespace the break falls in, not with it.
          return token.isWhitespace() ? at + token.length() : at;
        }
        room -= width;
        x += width;
        at += token.length();
      }
      return at + 1;
    }

    private static boolean continues(char c) {
      return ",;)]}=".indexOf(c) >= 0;
    }
  }

  /// Paints a continuation row's first token at the line's indent; the tokens after it follow from
  /// the x it returns.
  private record ContinuationPainter(
      TokenPainter painter, float rowStart, int lineStart, int indent) implements TokenPainter {
    private float at(Token token, float x) {
      return x == rowStart && token.getOffset() > lineStart ? x + indent : x;
    }

    @Override
    public float nextX(Token token, int charCount, float x, RSyntaxTextArea host, TabExpander e) {
      return painter.nextX(token, charCount, at(token, x), host, e);
    }

    @Override
    public float paint(
        Token token, Graphics2D g, float x, float y, RSyntaxTextArea host, TabExpander e) {
      return painter.paint(token, g, at(token, x), y, host, e);
    }

    @Override
    public float paint(
        Token token,
        Graphics2D g,
        float x,
        float y,
        RSyntaxTextArea host,
        TabExpander e,
        float clipStart) {
      return painter.paint(token, g, at(token, x), y, host, e, clipStart);
    }

    @Override
    public float paint(
        Token token,
        Graphics2D g,
        float x,
        float y,
        RSyntaxTextArea host,
        TabExpander e,
        float clipStart,
        boolean paintBG) {
      return painter.paint(token, g, at(token, x), y, host, e, clipStart, paintBG);
    }

    @Override
    public float paintSelected(
        Token token,
        Graphics2D g,
        float x,
        float y,
        RSyntaxTextArea host,
        TabExpander e,
        boolean useSTC) {
      return painter.paintSelected(token, g, at(token, x), y, host, e, useSTC);
    }

    @Override
    public float paintSelected(
        Token token,
        Graphics2D g,
        float x,
        float y,
        RSyntaxTextArea host,
        TabExpander e,
        float clipStart,
        boolean useSTC) {
      return painter.paintSelected(token, g, at(token, x), y, host, e, clipStart, useSTC);
    }
  }

  private static final class GapView extends SyntaxView {
    private final InlineSourceArea area;
    private final Rectangle lowerAllocation = new Rectangle();

    GapView(Element element, InlineSourceArea area) {
      super(element);
      this.area = area;
    }

    @Override
    public float getPreferredSpan(int axis) {
      return super.getPreferredSpan(axis) + (axis == Y_AXIS ? area.gapHeight() : 0);
    }

    @Override
    protected Rectangle2D lineToRect(Shape allocation, int line) {
      var rect = super.lineToRect(allocation, line);
      int height = area.gapHeight();
      if (rect != null && height != 0 && allocation != lowerAllocation && line > area.gapLine()) {
        rect.setRect(rect.getX(), rect.getY() + height, rect.getWidth(), rect.getHeight());
      }
      return rect;
    }

    @Override
    public int yForLine(Rectangle allocation, int line) {
      int y = super.yForLine(allocation, line);
      int height = area.gapHeight();
      return y >= 0 && height != 0 && line > area.gapLine() ? y + height : y;
    }

    @Override
    public int viewToModel(float x, float y, Shape allocation, Position.Bias[] bias) {
      int height = area.gapHeight();
      if (height != 0) {
        int start = area.gapStart(allocation.getBounds().y);
        if (y >= start + height) y -= height;
        else if (y >= start) {
          // A selection dragged past the card can cross it, but cannot put a caret inside it.
          bias[0] = Position.Bias.Forward;
          return getElement().getElement(area.gapLine()).getEndOffset() - 1;
        }
      }
      return super.viewToModel(x, y, allocation, bias);
    }

    @Override
    public void paint(Graphics graphics, Shape allocation) {
      int height = area.gapHeight();
      if (height == 0) {
        super.paint(graphics, allocation);
        return;
      }
      lowerAllocation.setBounds(allocation.getBounds());
      int start = area.gapStart(lowerAllocation.y);
      var clip = graphics.getClipBounds();
      if (clip.y < start) {
        var upper = clipped(graphics, clip, clip.y, start);
        try {
          super.paint(upper, allocation);
        } finally {
          upper.dispose();
        }
      }
      if (clip.y + clip.height > start + height) {
        var lower = clipped(graphics, clip, start + height, clip.y + clip.height);
        try {
          // SyntaxView walks fixed-height rows. Moving its allocation, not the graphics, also
          // keeps the rectangle cached by layered highlights in real component coordinates.
          lowerAllocation.y += height;
          lowerAllocation.height -= height;
          super.paint(lower, lowerAllocation);
        } finally {
          lower.dispose();
        }
      }
    }
  }

  private static Graphics clipped(Graphics graphics, Rectangle clip, int top, int bottom) {
    var copy = graphics.create();
    copy.clipRect(clip.x, top, clip.width, bottom - top);
    return copy;
  }

  private static final class SourceMarks extends IconRowHeader {
    private final InlineSourceArea area;

    SourceMarks(InlineSourceArea area) {
      super(area);
      this.area = area;
      var mouse =
          new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent event) {
              var mark = markAt(event.getY());
              if (mark != null && SwingUtilities.isLeftMouseButton(event)) mark.open().run();
            }

            @Override
            public void mouseMoved(MouseEvent event) {
              setCursor(
                  markAt(event.getY()) == null
                      ? Cursor.getDefaultCursor()
                      : Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            }
          };
      addMouseListener(mouse);
      addMouseMotionListener(mouse);
    }

    @Override
    public String getToolTipText(MouseEvent event) {
      var mark = markAt(event.getY());
      return mark == null ? super.getToolTipText(event) : mark.description();
    }

    private @Nullable FindingMark markAt(int y) {
      int line = area.lineAt(y);
      var mark = area.findingMarks.get(line);
      if (mark == null) return null;
      int top = lineY(line);
      return y >= top && y < top + area.getLineHeight() ? mark : null;
    }

    private int lineY(int line) {
      try {
        return area.yForLine(line);
      } catch (BadLocationException impossible) {
        throw new IllegalStateException(impossible);
      }
    }

    private @Nullable Icon iconAt(int line) {
      var mark = area.findingMarks.get(line);
      if (mark != null) return mark.icon();
      try {
        var icons = getTrackingIcons(line);
        return icons.length == 0 ? null : icons[icons.length - 1].getIcon();
      } catch (BadLocationException impossible) {
        throw new IllegalStateException(impossible);
      }
    }

    @Override
    protected void paintComponent(Graphics g) {
      var clip = g.getClipBounds();
      paintBackgroundImpl(g, clip);
      int last = area.lineAt(clip.y + clip.height);
      for (int line = area.lineAt(clip.y); line <= last; line++) {
        if (area.selectedLine(line)) {
          int top = lineY(line);
          g.setColor(StudioTheme.color("cad-selection"));
          g.fillRect(0, top, StudioTheme.px("stroke-selection"), area.visualRowsHeight(line, top));
        }
        var icon = iconAt(line);
        if (icon == null) continue;
        int x = (getWidth() - icon.getIconWidth()) / 2;
        int y = lineY(line);
        if (icon instanceof AeEditor.RangeMark range) {
          range.paintRows(g, x, y, area.visualRowsHeight(line, y));
        } else {
          icon.paintIcon(this, g, x, y + (area.getLineHeight() - icon.getIconHeight()) / 2);
        }
      }
    }
  }

  private static final class GapLineNumbers extends LineNumberList {
    private final InlineSourceArea area;

    GapLineNumbers(InlineSourceArea area) {
      super(area);
      this.area = area;
    }

    @Override
    protected void paintComponent(Graphics graphics) {
      int height = area.gapHeight();
      if (height == 0 || area.getLineWrap()) {
        super.paintComponent(graphics);
        return;
      }
      int start = area.gapStart(area.getInsets().top);
      var clip = graphics.getClipBounds();
      if (clip.y < start) {
        var upper = clipped(graphics, clip, clip.y, start);
        try {
          super.paintComponent(upper);
        } finally {
          upper.dispose();
        }
      }
      graphics.setColor(getGutter().getBackground());
      graphics.fillRect(0, start, getWidth(), height);
      if (clip.y + clip.height > start + height) {
        var lower = clipped(graphics, clip, start + height, clip.y + clip.height);
        try {
          // Unlike SyntaxView, the stock line-number painter only uses its graphics coordinates.
          lower.translate(0, height);
          super.paintComponent(lower);
        } finally {
          lower.dispose();
        }
      }
    }
  }
}
