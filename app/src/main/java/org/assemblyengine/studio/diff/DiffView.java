package org.assemblyengine.studio.diff;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.KeyboardFocusManager;
import java.awt.Rectangle;
import java.awt.event.ActionEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.OptionalInt;
import java.util.Set;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.text.BadLocationException;
import javax.swing.text.DefaultHighlighter;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.StudioAction;
import org.assemblyengine.studio.editor.AeEditor;
import org.assemblyengine.studio.editor.OffscreenTextArea;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Chip;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.fife.ui.rsyntaxtextarea.AbstractTokenMakerFactory;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.fife.ui.rsyntaxtextarea.TokenMakerFactory;

/// A unified diff of one file: what its text was and what it is now.
///
/// The view takes two texts and a file name and knows nothing of where they came from, so a review
/// of a checkpoint can embed it the same as a comparison of any two versions. A text that is null
/// is a file that did not exist: a null `before` shows the file as added and a null `after` as
/// deleted, each as all added or all removed lines under a label that says so.
///
/// Each line shows its number in both versions and a + or - sign, and a changed line has a tinted
/// background with the words that differ marked. A `.ae` file is colored as the editor colors it.
/// Runs of unchanged lines far from a change are folded into one line that says how many it hides;
/// a click, or Enter on that line, shows them.
///
/// The text takes focus like a read-only editor. While the view has focus, the keys of the
/// `diff.next-change` and `diff.prev-change` actions move to the next and previous change.
public final class DiffView extends StudioPanel {
  /// The action id of moving to the next change.
  public static final String NEXT_CHANGE = "diff.next-change";

  /// The action id of moving to the previous change.
  public static final String PREVIOUS_CHANGE = "diff.prev-change";

  private static final String AE_EXTENSION = ".ae";
  // The lines above and below a change that scrolling to it keeps in view.
  private static final int SCROLL_MARGIN_LINES = 2;

  static {
    // RSyntaxTextArea finds a token maker by its style name, so the diff's makers are registered
    // once for every view.
    var factory = (AbstractTokenMakerFactory) TokenMakerFactory.getDefaultInstance();
    factory.putMapping(AeDiffTokenMaker.STYLE, AeDiffTokenMaker.class.getName());
    factory.putMapping(PlainDiffTokenMaker.STYLE, PlainDiffTokenMaker.class.getName());
  }

  /// What a line of the text area stands for.
  private sealed interface Item {}

  /// A row of the diff, by its index in [TextDiff#rows].
  private record RowItem(int row) implements Item {}

  /// A placeholder for the unchanged rows of a fold.
  private record FoldItem(TextDiff.Fold fold) implements Item {}

  /// A line that is in neither text.
  private record NoteItem() implements Item {}

  /// How the file differs, which picks the label.
  private enum State {
    ADDED,
    DELETED,
    CHANGED,
    UNCHANGED
  }

  private final String fileName;
  private final boolean designFile;
  private final RSyntaxTextArea area;
  private final DiffViewport viewport;
  private final JScrollPane scroll;
  private final DiffGutter gutter;
  private final JPanel leading = strip();
  private final JPanel trailing = strip();
  private final Header header = new Header(leading, trailing);
  private final JLabel positionLabel = Ui.small("", "text-secondary");
  private final JButton previous = Buttons.quiet("Previous change", Buttons.Height.COMPACT);
  private final JButton next = Buttons.quiet("Next change", Buttons.Height.COMPACT);
  private final List<Item> items = new ArrayList<>();
  private final Set<Integer> expanded = new HashSet<>();
  private Runnable removeThemeListener = () -> {};

  private State state;
  private TextDiff diff;
  private int[] lineOfRow = new int[0];
  private int currentChange = -1;
  private boolean touched;
  private boolean rebuilding;

  /// Shows how a file changed.
  ///
  /// @param fileName the file's name, which picks the coloring and names it in the label
  /// @param before the file's text before, or null if the file did not exist
  /// @param after the file's text after, or null if the file no longer exists
  /// @throws IllegalArgumentException if both texts are null
  public DiffView(String fileName, String before, String after) {
    super(new BorderLayout());
    this.fileName = fileName;
    this.designFile = fileName.endsWith(AE_EXTENSION);

    area = new OffscreenTextArea("");
    area.setSyntaxEditingStyle(designFile ? AeDiffTokenMaker.STYLE : PlainDiffTokenMaker.STYLE);
    area.setEditable(false);
    area.setCodeFoldingEnabled(false);
    area.setAntiAliasingEnabled(true);
    area.setTabSize(2);
    area.setLineWrap(false);
    area.getAccessibleContext().setAccessibleName("Changes to " + fileName);

    gutter = new DiffGutter(area, this::entryAt, this::onCurrentChange);
    viewport = new DiffViewport(area, this::readingAnchor);
    scroll = new JScrollPane();
    scroll.setViewport(viewport);
    scroll.setBorder(null);
    scroll.setRowHeaderView(gutter);

    setName("diff");
    add(header, BorderLayout.NORTH);
    add(scroll, BorderLayout.CENTER);
    installHeader();
    installInput();

    setTexts(before, after);
  }

  /// Shows a different pair of texts for the same file, with every fold closed again.
  ///
  /// @throws IllegalArgumentException if both texts are null
  public void setTexts(String before, String after) {
    if (before == null && after == null) {
      throw new IllegalArgumentException("a diff needs a text before or after");
    }

    diff = TextDiff.of(before == null ? "" : before, after == null ? "" : after);
    state =
        before == null
            ? State.ADDED
            : after == null ? State.DELETED : diff.unchanged() ? State.UNCHANGED : State.CHANGED;
    expanded.clear();
    rebuild(-1);
  }

  /// The differences the view shows.
  public TextDiff diff() {
    return diff;
  }

  /// How many changes the file has: runs of added or removed lines with unchanged lines or an end
  /// of the file around them.
  public int changeCount() {
    return diff.changes().size();
  }

  /// The change the caret is in, counted from 1, or 0 when it is outside every change.
  public int currentChange() {
    return currentChange + 1;
  }

  /// Whether a change lies after the caret.
  public boolean canGoToNextChange() {
    return nextIndex() >= 0;
  }

  /// Whether a change lies before the caret.
  public boolean canGoToPreviousChange() {
    return previousIndex() >= 0;
  }

  /// Moves to the first line of the next change and scrolls it into view.
  ///
  /// @return whether there was a next change; the caret stays put when there was not
  public boolean nextChange() {
    int index = nextIndex();
    if (index < 0) {
      return false;
    }
    goTo(index);
    return true;
  }

  /// Moves to the first line of the previous change and scrolls it into view.
  ///
  /// @return whether there was a previous change; the caret stays put when there was not
  public boolean previousChange() {
    int index = previousIndex();
    if (index < 0) {
      return false;
    }
    goTo(index);
    return true;
  }

  /// The 1-based line in the after text for the caret, or for the first change before the reader
  /// has moved it. Removed rows use the next surviving line, or the last line at end of file. A
  /// different file or a deleted file has no destination in this comparison.
  public OptionalInt afterLine(String file) {
    if (!fileName.equals(file) || state == State.DELETED) return OptionalInt.empty();
    int anchor =
        touched ? caretRow() : diff.changes().isEmpty() ? 0 : diff.changes().getFirst().start();
    var rows = diff.rows();
    for (int i = anchor; i < rows.size(); i++) {
      int number = rows.get(i).afterNumber();
      if (number > 0) return OptionalInt.of(number);
    }
    for (int i = anchor - 1; i >= 0; i--) {
      int number = rows.get(i).afterNumber();
      if (number > 0) return OptionalInt.of(number);
    }
    return OptionalInt.of(1);
  }

  private int caretRow() {
    int line = caretLine();
    return switch (items.get(line)) {
      case RowItem row -> row.row();
      case FoldItem fold -> fold.fold().start();
      // A note either follows its source row or represents the entire empty file.
      case NoteItem _ -> line == 0 ? 0 : ((RowItem) items.get(line - 1)).row();
    };
  }

  /// The source whose line numbers identify a place in the comparison.
  public enum Side {
    BEFORE,
    AFTER
  }

  /// Reveals the first changed hunk in an inclusive, 1-based source range. If the range has no
  /// changed line on that side, reveals its first line of context, expanding a fold if necessary.
  public boolean revealLines(Side side, int first, int last) {
    if (first < 1 || last < first) return false;
    int context = -1;
    var rows = diff.rows();
    for (int index = 0; index < rows.size(); index++) {
      var row = rows.get(index);
      int number = side == Side.BEFORE ? row.beforeNumber() : row.afterNumber();
      if (number > last) break;
      if (number < first) continue;
      if (row.kind() != TextDiff.Kind.CONTEXT) {
        revealHunkAt(index);
        return true;
      }
      if (context < 0) context = index;
    }
    if (context < 0) return false;
    revealContext(context);
    return true;
  }

  private void revealHunkAt(int row) {
    var hunks = diff.changes();
    for (int index = 0; index < hunks.size(); index++) {
      if (row < hunks.get(index).end()) {
        goTo(index);
        return;
      }
    }
    throw new IllegalStateException("No change contains diff row " + row);
  }

  private void revealContext(int row) {
    int line = lineOfRow[row];
    if (items.get(line) instanceof FoldItem fold) {
      expanded.add(fold.fold().start());
      rebuild(row);
      line = lineOfRow[row];
    }
    area.setCaretPosition(lineStart(line));
    scrollLines(line, line);
  }

  /// The view that has keyboard focus, or null when focus is not in a diff.
  public static DiffView focused() {
    var owner = KeyboardFocusManager.getCurrentKeyboardFocusManager().getPermanentFocusOwner();
    return owner == null
        ? null
        : (DiffView) SwingUtilities.getAncestorOfClass(DiffView.class, owner);
  }

  @Override
  public boolean requestFocusInWindow() {
    return area.requestFocusInWindow();
  }

  @Override
  public void addNotify() {
    super.addNotify();
    // A view that was off screen through a theme switch has not been recolored.
    restyle();
    removeThemeListener.run();
    removeThemeListener = StudioTheme.onSwitch(this::restyle);
  }

  @Override
  public void removeNotify() {
    removeThemeListener.run();
    removeThemeListener = () -> {};
    super.removeNotify();
  }

  RSyntaxTextArea area() {
    return area;
  }

  /// The text the view shows, one line per displayed row, fold and note.
  String shownText() {
    return area.getText();
  }

  /// Shows the rows a fold hides, as a click on its line does.
  ///
  /// @param line the fold's line in the shown text
  /// @return whether the line is a fold
  boolean expandAt(int line) {
    if (line < 0 || line >= items.size() || !(items.get(line) instanceof FoldItem fold)) {
      return false;
    }
    expanded.add(fold.fold().start());
    rebuild(fold.fold().start());
    return true;
  }

  private void installInput() {
    bind(Actions.get(NEXT_CHANGE), this::nextChange);
    bind(Actions.get(PREVIOUS_CHANGE), this::previousChange);

    next.addActionListener(event -> nextChange());
    previous.addActionListener(event -> previousChange());
    next.setToolTipText(tooltip(Actions.get(NEXT_CHANGE)));
    previous.setToolTipText(tooltip(Actions.get(PREVIOUS_CHANGE)));

    area.addCaretListener(event -> {
      if (!rebuilding) {
        touched = true;
        updatePosition();
        viewport.revealCaret();
      }
    });

    var enter = KeyStroke.getKeyStroke("ENTER");
    area.getInputMap().put(enter, "diff.expand");
    area.getActionMap()
        .put(
            "diff.expand",
            new AbstractAction() {
              @Override
              public void actionPerformed(ActionEvent event) {
                expandAt(caretLine());
              }
            });

    var click =
        new MouseAdapter() {
          @Override
          public void mouseClicked(MouseEvent event) {
            expandAt(lineAt(event));
          }

          @Override
          public void mouseMoved(MouseEvent event) {
            int line = lineAt(event);
            boolean fold = line >= 0 && line < items.size() && items.get(line) instanceof FoldItem;
            ((Component) event.getSource())
                .setCursor(
                    Cursor.getPredefinedCursor(fold ? Cursor.HAND_CURSOR : Cursor.DEFAULT_CURSOR));
          }
        };
    area.addMouseListener(click);
    area.addMouseMotionListener(click);
    gutter.addMouseListener(click);
    gutter.addMouseMotionListener(click);
  }

  /// Binds an action's key for as long as focus is anywhere inside the view.
  private void bind(StudioAction action, Runnable run) {
    var key = action.keyStroke();
    if (key == null) {
      return;
    }
    getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).put(key, action.id());
    getActionMap()
        .put(
            action.id(),
            new AbstractAction() {
              @Override
              public void actionPerformed(ActionEvent event) {
                run.run();
              }
            });
  }

  private static String tooltip(StudioAction action) {
    var keys = action.keyText();
    return keys.isEmpty() ? action.name() : action.name() + " (" + keys + ")";
  }

  private int lineAt(MouseEvent event) {
    return DiffViewport.LineMetrics.of(area).lineAt(event.getY());
  }

  private int caretLine() {
    try {
      return area.getLineOfOffset(area.getCaretPosition());
    } catch (BadLocationException e) {
      throw new IllegalStateException("caret outside its text", e);
    }
  }

  private void installHeader() {
    header.setName("diffHeader");
    StudioTheme.bg(header, "surface-header");
    int gap = StudioTheme.px("space-12");
    header.setBorder(
        BorderFactory.createCompoundBorder(Ui.line(0, 0, 1, 0), Ui.pad(0, gap, 0, gap)));

    // The movement between changes never changes with the state, so it is built once.
    trailing.add(positionLabel);
    trailing.add(Box.createHorizontalStrut(gap));
    trailing.add(previous);
    trailing.add(Box.createHorizontalStrut(StudioTheme.px("space-8")));
    trailing.add(next);
  }

  private static JPanel strip() {
    var panel = new StudioPanel();
    panel.setOpaque(false);
    panel.setLayout(new BoxLayout(panel, BoxLayout.X_AXIS));
    return panel;
  }

  /// Lays the left of the header out again for the current state: the file, its label and the
  /// counts of added and removed lines.
  private void refreshHeader() {
    int gap = StudioTheme.px("space-12");
    int small = StudioTheme.px("space-8");
    leading.removeAll();

    var name = Ui.mono(fileName, "text-primary", 12f);
    name.setToolTipText(fileName);
    // The name gives way first when the header is narrow and ends in an ellipsis. Everything after
    // it keeps its own width.
    name.setMinimumSize(
        new Dimension(StudioTheme.px("control-height"), name.getMinimumSize().height));
    leading.add(name);
    leading.add(Box.createHorizontalStrut(gap));
    leading.add(new Chip(label(), chipKind()));
    if (diff.added() > 0) {
      leading.add(Box.createHorizontalStrut(gap));
      leading.add(Ui.mono("+" + diff.added(), "success-text", 12f));
    }
    if (diff.removed() > 0) {
      leading.add(Box.createHorizontalStrut(diff.added() > 0 ? small : gap));
      leading.add(Ui.mono("-" + diff.removed(), "danger-text", 12f));
    }
    header.revalidate();
    header.repaint();
    updatePosition();
  }

  private String label() {
    var noun = designFile ? "Design file" : "File";
    return switch (state) {
      case ADDED -> noun + " added";
      case DELETED -> noun + " deleted";
      case CHANGED -> noun + " changed";
      case UNCHANGED -> "No changes";
    };
  }

  private Chip.Kind chipKind() {
    return switch (state) {
      case ADDED -> Chip.Kind.OK;
      case DELETED -> Chip.Kind.ERROR;
      case CHANGED -> Chip.Kind.INFO;
      case UNCHANGED -> Chip.Kind.PLAIN;
    };
  }

  /// Rebuilds the shown text from the diff and the folds that are open.
  ///
  /// @param anchorRow the row to put the caret on, or -1 to start at the top with no position
  private void rebuild(int anchorRow) {
    int oldLine = anchorRow < 0 ? -1 : lineOfRow[anchorRow];
    var oldItem = oldLine < 0 ? null : items.get(oldLine);
    rebuilding = true;
    try {
      items.clear();
      var text = new StringBuilder();
      var rows = diff.rows();
      lineOfRow = new int[rows.size()];

      var folds = new HashMap<Integer, TextDiff.Fold>();
      for (var fold : diff.folds()) {
        folds.put(fold.start(), fold);
      }

      int index = 0;
      while (index < rows.size()) {
        var fold = folds.get(index);
        if (fold != null && !expanded.contains(fold.start())) {
          var count = fold.size();
          append(
              text,
              new FoldItem(fold),
              "… " + count + " unchanged " + (count == 1 ? "line" : "lines"));
          Arrays.fill(lineOfRow, fold.start(), fold.end(), items.size() - 1);
          index = fold.end();
          continue;
        }
        var row = rows.get(index);
        lineOfRow[index] = items.size();
        append(text, new RowItem(index), row.text());
        if (row.noNewline()) {
          append(text, new NoteItem(), "… No newline at end of file");
        }
        index++;
      }
      if (items.isEmpty()) {
        append(text, new NoteItem(), "… Empty file");
      }

      area.setText(text.toString());
      area.discardAllEdits();
      int line = anchorRow >= 0 ? lineOfRow[anchorRow] : 0;
      area.setCaretPosition(lineStart(line));
      touched = anchorRow >= 0;
    } finally {
      rebuilding = false;
    }

    int widest = 0;
    for (var row : diff.rows()) {
      widest = Math.max(widest, Math.max(row.beforeNumber(), row.afterNumber()));
    }
    gutter.setDigits(Integer.toString(widest).length());
    restyle();
    refreshHeader();
    if (anchorRow < 0) {
      viewport.reset();
    } else if (oldItem instanceof FoldItem fold) {
      viewport.foldExpanded(oldLine, fold.fold().size());
    }
  }

  private void append(StringBuilder text, Item item, String line) {
    if (!items.isEmpty()) {
      text.append('\n');
    }
    items.add(item);
    text.append(line);
  }

  private int lineStart(int line) {
    try {
      return area.getLineStartOffset(line);
    } catch (BadLocationException e) {
      throw new IllegalStateException("no line " + line + " in the diff", e);
    }
  }

  /// Applies the theme's colors to the text, the line tints and the marked words.
  private void restyle() {
    AeEditor.style(area);
    area.setHighlightCurrentLine(false);
    var scheme = area.getSyntaxScheme();
    var note = scheme.getStyle(DiffTokenMaker.NOTE_TOKEN);
    note.foreground = StudioTheme.color("text-muted");
    note.background = null;
    note.font = StudioTheme.font("code").deriveFont(Font.ITALIC);
    area.setSyntaxScheme(scheme);
    scroll.getViewport().setBackground(StudioTheme.color("surface-editor"));
    applyHighlights();
    gutter.revalidate();
    gutter.repaint();
  }

  private void applyHighlights() {
    area.removeAllLineHighlights();
    var highlighter = area.getHighlighter();
    highlighter.removeAllHighlights();

    var addedWord = new DefaultHighlighter.DefaultHighlightPainter(color("diff-added-word-bg"));
    var removedWord = new DefaultHighlighter.DefaultHighlightPainter(color("diff-removed-word-bg"));
    try {
      for (int line = 0; line < items.size(); line++) {
        switch (items.get(line)) {
          case FoldItem _ -> area.addLineHighlight(line, color("surface-header"));
          case NoteItem _ -> {}
          case RowItem rowItem -> {
            var row = diff.rows().get(rowItem.row());
            if (row.kind() == TextDiff.Kind.CONTEXT) {
              continue;
            }
            boolean added = row.kind() == TextDiff.Kind.ADDED;
            area.addLineHighlight(line, color(added ? "diff-added-bg" : "diff-removed-bg"));
            int start = lineStart(line);
            for (var word : row.words()) {
              highlighter.addHighlight(
                  start + word.start(), start + word.end(), added ? addedWord : removedWord);
            }
          }
        }
      }
    } catch (BadLocationException e) {
      throw new IllegalStateException("a mark lies outside the shown text", e);
    }
  }

  private static Color color(String token) {
    return StudioTheme.color(token);
  }

  private DiffViewport.Anchor readingAnchor() {
    int line = position();
    if (line < 0) {
      return null;
    }
    return currentChange < 0
        ? new DiffViewport.Anchor(line, line, line)
        : new DiffViewport.Anchor(line, startLine(currentChange), endLine(currentChange));
  }

  private DiffGutter.Entry entryAt(int line) {
    if (line < 0 || line >= items.size()) {
      return new DiffGutter.Entry(DiffGutter.Type.NOTE, null, 0, 0);
    }
    return switch (items.get(line)) {
      case FoldItem _ -> new DiffGutter.Entry(DiffGutter.Type.FOLD, null, 0, 0);
      case NoteItem _ -> new DiffGutter.Entry(DiffGutter.Type.NOTE, null, 0, 0);
      case RowItem rowItem -> {
        var row = diff.rows().get(rowItem.row());
        yield new DiffGutter.Entry(
            DiffGutter.Type.ROW, row.kind(), row.beforeNumber(), row.afterNumber());
      }
    };
  }

  private boolean onCurrentChange(int line) {
    return currentChange >= 0 && line >= startLine(currentChange) && line <= endLine(currentChange);
  }

  private int startLine(int change) {
    return lineOfRow[diff.changes().get(change).start()];
  }

  private int endLine(int change) {
    return lineOfRow[diff.changes().get(change).end() - 1];
  }

  /// The line the caret is on, or -1 before the reader has moved it: the start of the text is not a
  /// place the reader chose, so a change on the first line is still ahead of it.
  private int position() {
    return touched ? caretLine() : -1;
  }

  private int nextIndex() {
    int position = position();
    for (int i = 0; i < changeCount(); i++) {
      if (startLine(i) > position) {
        return i;
      }
    }
    return -1;
  }

  private int previousIndex() {
    int position = position();
    for (int i = changeCount() - 1; i >= 0; i--) {
      if (endLine(i) < position) {
        return i;
      }
    }
    return -1;
  }

  private void goTo(int change) {
    int start = startLine(change);
    int end = endLine(change);
    touched = true;
    area.setCaretPosition(lineStart(start));
    scrollLines(start, end);
    updatePosition();
  }

  private void scrollLines(int start, int end) {
    int height = area.getLineHeight();
    int top = area.getInsets().top;
    int first = Math.max(0, start - SCROLL_MARGIN_LINES);
    int last = Math.min(items.size() - 1, end + SCROLL_MARGIN_LINES);
    area.scrollRectToVisible(
        new Rectangle(0, top + first * height, 1, (last - first + 1) * height));
  }

  /// Finds the change the caret is in, and says where the reader is among the changes.
  private void updatePosition() {
    int position = position();
    currentChange = -1;
    for (int i = 0; i < changeCount(); i++) {
      if (position >= startLine(i) && position <= endLine(i)) {
        currentChange = i;
      }
    }

    int count = changeCount();
    positionLabel.setText(
        count == 0
            ? ""
            : currentChange >= 0
                ? "Change " + (currentChange + 1) + " of " + count
                : count + (count == 1 ? " change" : " changes"));
    previous.setEnabled(canGoToPreviousChange());
    next.setEnabled(canGoToNextChange());
    gutter.repaint();
  }

  /// The strip above the text: the file, its label and its counts at the left, and the position and
  /// the buttons that move between changes at the right.
  ///
  /// Where both do not fit on one row, the movement drops to a second row below the file, still at
  /// the right, so no label or button is clipped or runs into another.
  private static final class Header extends StudioPanel {
    private final JPanel leading;
    private final JPanel trailing;

    Header(JPanel leading, JPanel trailing) {
      super(null);
      this.leading = leading;
      this.trailing = trailing;
      add(leading);
      add(trailing);
    }

    private boolean wraps(int width) {
      var insets = getInsets();
      int inner = width - insets.left - insets.right;
      int needed =
          leading.getPreferredSize().width
              + StudioTheme.px("space-12")
              + trailing.getPreferredSize().width;
      return needed > inner;
    }

    /// The height of one row of content, so that a header of one row is the header height.
    private int rowHeight() {
      var insets = getInsets();
      return StudioTheme.px("header-height") - insets.top - insets.bottom;
    }

    /// The width the header is about to have: its parent's. A size taken from the header's own
    /// width would trail a resize by one layout.
    private int expectedWidth() {
      var parent = getParent();
      return parent != null && parent.getWidth() > 0 ? parent.getWidth() : getWidth();
    }

    @Override
    public Dimension getPreferredSize() {
      var insets = getInsets();
      int rows = wraps(expectedWidth()) ? 2 : 1;
      return new Dimension(10, rows * rowHeight() + insets.top + insets.bottom);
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
      int inner = getWidth() - insets.left - insets.right;
      int row = rowHeight();
      var lead = leading.getPreferredSize();
      var trail = trailing.getPreferredSize();
      boolean wrapped = wraps(getWidth());

      int leadWidth = Math.min(lead.width, inner);
      int trailWidth = Math.min(trail.width, inner);
      int leadTop = insets.top + (row - lead.height) / 2;
      int trailTop = insets.top + (wrapped ? row : 0) + (row - trail.height) / 2;
      leading.setBounds(insets.left, leadTop, leadWidth, lead.height);
      trailing.setBounds(insets.left + inner - trailWidth, trailTop, trailWidth, trail.height);
    }
  }
}
