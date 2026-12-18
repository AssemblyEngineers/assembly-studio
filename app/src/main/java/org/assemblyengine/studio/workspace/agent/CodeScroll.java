package org.assemblyengine.studio.workspace.agent;

import java.awt.Container;
import java.awt.Dimension;
import javax.swing.JLabel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.text.View;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;

/// Text an agent says it will run or write, in the mono face. It wraps to the pane's width, is as
/// tall as its lines up to a limit, and scrolls past that, so a long command neither hides behind
/// its first word nor pushes the choices under it out of the pane.
///
/// The agent is not trusted and this is where the builder reads what a permission is for, so the
/// block never lets part of the text go unnoticed:
///
/// - The text is given in code mode ([org.assemblyengine.studio.agent.AgentSaid#code]), so no
///   character in it hides or reorders the others, and the block draws left to right whatever the
///   text holds.
/// - A long line wraps, in the middle of a word when it has no space. Nothing scrolls sideways.
/// - Whenever lines are below the fold, a line under the block says how many, and the end of the
///   text is shown under that, so the last line cannot hide below the fold.
/// - A run of blank lines, or of spaces inside a line, is folded to a note of how many there were.
///   Left as they are they would push the rest of a command out of sight, below the fold or onto
///   wrapped lines that look empty. In code mode a line that draws nothing holds only spaces.
final class CodeScroll extends StudioPanel {
  /// Blank lines in a row from which they are folded to one note.
  static final int BLANK_LINES = 3;

  /// Spaces in a row inside a line from which they are folded to one note. Indentation at the start
  /// of a line is left as it is up to this many.
  static final int SPACES = 40;

  /// The most characters of the end of the text shown under a block that is cut.
  static final int TAIL = 120;

  private final JTextArea area = code();
  private final JScrollPane scroll =
      new JScrollPane(
          area, JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED, JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
  private final JLabel more = Ui.small("", "text-primary");
  private final JTextArea tail = code();
  private final int maxLines;

  /// @param name the component name of the text
  /// @param says what a screen reader calls the text
  /// @param maxLines the most lines the block takes before the text scrolls
  CodeScroll(String name, String says, int maxLines) {
    super(null);
    this.maxLines = maxLines;
    area.setName(name);
    area.getAccessibleContext().setAccessibleName(says);
    scroll.setBorder(null);
    scroll.setOpaque(false);
    scroll.getViewport().setOpaque(false);
    more.setName(name + "More");
    more.setVisible(false);
    tail.setName(name + "End");
    tail.getAccessibleContext().setAccessibleName("The end of the text");
    tail.setVisible(false);
    setOpaque(false);
    add(scroll);
    add(more);
    add(tail);
    setAlignmentX(LEFT_ALIGNMENT);
  }

  /// A text area for an agent's text in code mode ([AgentCode]).
  static JTextArea code() {
    return new AgentCode();
  }

  /// Shows `shown`, an agent's text already in code mode, with its runs of blank space folded.
  void setText(String shown) {
    var text = folded(shown);
    if (area.getText().equals(text)) return;
    area.setText(text);
    area.setCaretPosition(0);
    // From the text before its blank lines were folded: a note of blank lines is not its end.
    tail.setText(end(folded(end(shown))));
    revalidate();
  }

  /// The end of `text`: its last line that is not blank, or the words in the last [#TAIL]
  /// characters of it. A cut starts at a word, not inside one: half a hash, such as "…hot 260e",
  /// read as garbage. Only a word longer than all of them is cut.
  static String end(String text) {
    int end = text.length();
    while (end > 0 && Character.isWhitespace(text.charAt(end - 1))) end--;
    int start = text.lastIndexOf('\n', end - 1) + 1;
    if (end - start > TAIL) {
      start = end - TAIL;
      if (!Character.isWhitespace(text.charAt(start - 1))) {
        int word = start;
        while (word < end && !Character.isWhitespace(text.charAt(word))) word++;
        while (word < end && Character.isWhitespace(text.charAt(word))) word++;
        if (word < end) start = word;
      }
      if (Character.isLowSurrogate(text.charAt(start))) start++;
      return "…" + text.substring(start, end);
    }
    return text.substring(start, end);
  }

  /// `text` with each run of [#BLANK_LINES] or more blank lines, and each run of [#SPACES] or more
  /// spaces or tabs inside a line, replaced by a note of how many there were. A line that holds
  /// only the mark of a diff line, `+` or `-`, is blank too.
  static String folded(String text) {
    var out = new StringBuilder(text.length());
    var lines = text.split("\n", -1);
    for (int at = 0; at < lines.length; ) {
      int end = at;
      while (end < lines.length && blank(lines[end])) end++;
      if (end - at >= BLANK_LINES) {
        if (!out.isEmpty()) out.append('\n');
        out.append("… ").append(end - at).append(" blank lines …");
        at = end;
        continue;
      }
      if (end == at) end = at + 1;
      for (; at < end; at++) {
        if (at > 0) out.append('\n');
        spaces(lines[at], out);
      }
    }
    return out.toString();
  }

  private static boolean blank(String line) {
    var words = line.strip();
    return words.isEmpty() || words.equals("+") || words.equals("-");
  }

  private static void spaces(String line, StringBuilder out) {
    for (int at = 0; at < line.length(); ) {
      char c = line.charAt(at);
      if (c != ' ' && c != '\t') {
        out.append(c);
        at++;
        continue;
      }
      int end = at;
      while (end < line.length() && (line.charAt(end) == ' ' || line.charAt(end) == '\t')) end++;
      if (end - at >= SPACES) out.append(" … ").append(end - at).append(" spaces … ");
      else out.append(line, at, end);
      at = end;
    }
  }

  JTextArea area() {
    return area;
  }

  /// The scrolling view of the text, which is as tall as the lines shown.
  JScrollPane view() {
    return scroll;
  }

  /// The line under the block that says how many lines are below the fold. Hidden when none are.
  JLabel more() {
    return more;
  }

  /// The end of the text, shown under a block that is cut. Hidden when it is not.
  JTextArea tail() {
    return tail;
  }

  /// How many lines the text takes at the width it wraps to. A block that is cut scrolls, and the
  /// scroll bar takes some of the pane's width, so the lines are counted in what is left: counted
  /// at the full width they could come out fewer than are really there.
  int lines() {
    int whole = lines(area, width());
    if (whole <= maxLines) return whole;
    int bar = scroll.getVerticalScrollBar().getPreferredSize().width;
    return Math.max(whole, lines(area, Math.max(1, width() - bar)));
  }

  private int lines(JTextArea text) {
    return lines(text, width());
  }

  private int lines(JTextArea text, int width) {
    int line = text.getFontMetrics(text.getFont()).getHeight();
    if (width <= 0 || text.getUI() == null) return Math.max(1, text.getLineCount());
    View root = text.getUI().getRootView(text);
    root.setSize(width, Float.MAX_VALUE);
    return Math.max(1, (int) Math.ceil(root.getPreferredSpan(View.Y_AXIS) / line));
  }

  private int width() {
    if (getWidth() > 0) return getWidth();
    for (Container up = getParent(); up != null; up = up.getParent()) {
      if (up.getWidth() > 0) {
        var insets = up.getInsets();
        return Math.max(1, up.getWidth() - insets.left - insets.right);
      }
    }
    return 0;
  }

  private boolean cut() {
    return lines() > maxLines;
  }

  /// The lines the end of the text takes under a block that is cut, which come out of the lines the
  /// block may take.
  private int tailLines() {
    return cut() ? Math.min(lines(tail), Math.max(1, maxLines / 3)) : 0;
  }

  /// The lines of the text shown above the fold.
  private int shownLines() {
    return cut() ? Math.max(1, maxLines - tailLines() - 1) : lines();
  }

  private static String moreText(int below) {
    return (below == 1 ? "1 more line" : below + " more lines") + ", scroll to read. It ends:";
  }

  private int lineHeight() {
    return area.getFontMetrics(area.getFont()).getHeight();
  }

  private int moreHeight() {
    return more.getFontMetrics(more.getFont()).getHeight() + StudioTheme.px("space-4");
  }

  @Override
  public Dimension getPreferredSize() {
    int width = width();
    int height = shownLines() * lineHeight();
    if (cut()) height += moreHeight() + tailLines() * lineHeight();
    return new Dimension(width > 0 ? width : super.getPreferredSize().width, height);
  }

  /// The text is as tall as the lines shown, and whenever it is cut the line saying how many more
  /// there are and the end of the text are under it. Asking the block its size changes nothing in
  /// it: that is done here.
  @Override
  public void doLayout() {
    boolean cut = cut();
    int shown = Math.min(shownLines() * lineHeight(), getHeight());
    scroll.setBounds(0, 0, getWidth(), shown);
    more.setText(cut ? moreText(lines() - shownLines()) : "");
    more.setVisible(cut);
    tail.setVisible(cut);
    int note = cut ? moreHeight() : 0;
    more.setBounds(
        0,
        shown + StudioTheme.px("space-4"),
        getWidth(),
        Math.max(0, note - StudioTheme.px("space-4")));
    tail.setBounds(0, shown + note, getWidth(), cut ? tailLines() * lineHeight() : 0);
  }

  /// The column asks for a height before it knows the width. Once the width is known and it wraps
  /// the text onto a different number of lines, the column is asked again.
  @Override
  public void setBounds(int x, int y, int width, int height) {
    boolean resized = width != getWidth();
    super.setBounds(x, y, width, height);
    if (resized && getPreferredSize().height != height) revalidate();
  }

  @Override
  public Dimension getMaximumSize() {
    return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
  }
}
