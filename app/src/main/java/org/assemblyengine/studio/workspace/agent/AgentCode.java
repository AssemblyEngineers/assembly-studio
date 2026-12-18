package org.assemblyengine.studio.workspace.agent;

import java.awt.ComponentOrientation;
import java.awt.Graphics2D;
import java.awt.Insets;
import java.awt.font.TextAttribute;
import javax.swing.JTextArea;
import javax.swing.plaf.basic.BasicTextAreaUI;
import javax.swing.text.BadLocationException;
import javax.swing.text.DefaultCaret;
import javax.swing.text.Element;
import javax.swing.text.Segment;
import javax.swing.text.Utilities;
import javax.swing.text.View;
import javax.swing.text.WrappedPlainView;
import org.assemblyengine.studio.theme.StudioTheme;

/// A text area for an agent's text in code mode: mono, wrapped, and drawn left to right.
///
/// A line too long for the pane wraps, and the agent chooses where: it can pad a line so that words
/// of its choosing start the next row. So every row after the first of a line is set in from the
/// left edge. Only the start of a line the text really has is at the edge, and nothing an agent
/// wraps there can pass for a line of its own, such as the mark of a diff line or a heading.
class AgentCode extends JTextArea {
  /// How many characters wide the rows after the first of a wrapped line are set in.
  static final int HANG = 4;

  // The builder's own message wraps to the edge, as other prose does: no agent chose its rows.
  private final boolean hangs;

  AgentCode() {
    this(true);
  }

  /// @param hangs whether the rows after the first of a wrapped line are set in
  AgentCode(boolean hangs) {
    this.hangs = hangs;
    setEditable(false);
    setLineWrap(true);
    // At a word where there is one. A long word with no space in it wraps in its middle.
    setWrapStyleWord(true);
    setOpaque(false);
    setBorder(null);
    setMargin(new Insets(0, 0, 0, 0));
    setFont(StudioTheme.font("code-small"));
    StudioTheme.fg(this, "text-primary");
    setComponentOrientation(ComponentOrientation.LEFT_TO_RIGHT);
    getDocument().putProperty(TextAttribute.RUN_DIRECTION, TextAttribute.RUN_DIRECTION_LTR);
    // New text must not scroll the conversation this sits in to the caret.
    ((DefaultCaret) getCaret()).setUpdatePolicy(DefaultCaret.NEVER_UPDATE);
  }

  /// The width the rows after the first of a wrapped line are set in by.
  int hang() {
    if (!hangs) return 0;
    return getFontMetrics(getFont()).charWidth(' ') * HANG;
  }

  // The look and feel's own view of a text area wraps to the left edge, so this keeps its own
  // whatever look and feel is installed.
  @Override
  public void updateUI() {
    setUI(new Ui());
    invalidate();
  }

  private static final class Ui extends BasicTextAreaUI {
    @Override
    public View create(Element element) {
      return new Hanging(element);
    }
  }

  private static final class Hanging extends WrappedPlainView {
    Hanging(Element element) {
      super(element, true);
    }

    /// Whether `offset` starts a row that is not the first of its line.
    private boolean continues(int offset) {
      var lines = getDocument().getDefaultRootElement();
      return offset > lines.getElement(lines.getElementIndex(offset)).getStartOffset();
    }

    private int hang() {
      return getContainer() instanceof AgentCode area ? area.hang() : 0;
    }

    @Override
    protected int calculateBreakPosition(int from, int to) {
      if (!continues(from)) return super.calculateBreakPosition(from, to);
      int width = getWidth();
      if (width == Integer.MAX_VALUE) return super.calculateBreakPosition(from, to);
      var area = getContainer();
      var metrics = area.getFontMetrics(area.getFont());
      var text = new Segment();
      try {
        getDocument().getText(from, to - from, text);
      } catch (BadLocationException gone) {
        return super.calculateBreakPosition(from, to);
      }
      // A row that is set in has that much less room.
      float room = Math.max(metrics.charWidth('m'), width - hang());
      return from + Utilities.getBreakLocation(text, metrics, 0f, room, this, from);
    }

    @Override
    protected void drawLine(int from, int to, Graphics2D g, float x, float y) {
      super.drawLine(from, to, g, continues(from) ? x + hang() : x, y);
    }
  }
}
