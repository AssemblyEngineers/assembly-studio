package org.assemblyengine.studio.ui;

import java.awt.Dimension;
import java.awt.Font;
import java.awt.Insets;
import java.awt.RenderingHints;
import java.util.List;
import javax.swing.JTextPane;
import javax.swing.text.AbstractDocument;
import javax.swing.text.BadLocationException;
import javax.swing.text.BoxView;
import javax.swing.text.ComponentView;
import javax.swing.text.DefaultCaret;
import javax.swing.text.DefaultStyledDocument;
import javax.swing.text.Element;
import javax.swing.text.IconView;
import javax.swing.text.LabelView;
import javax.swing.text.ParagraphView;
import javax.swing.text.SimpleAttributeSet;
import javax.swing.text.StyleConstants;
import javax.swing.text.StyledEditorKit;
import javax.swing.text.View;
import javax.swing.text.ViewFactory;
import org.assemblyengine.studio.theme.StudioTheme;

/// A reply written in Markdown, shown as styled text: paragraphs, lists, code, bold and italics.
///
/// It is read by [Markdown] and laid out as styled runs of plain text. No part of it is ever handed
/// to an HTML renderer, so a tag in a reply shows as the characters it is.
///
/// Its height follows the width it has, as a paragraph's does.
public final class MarkdownPane extends JTextPane {
  private String source = "";
  private boolean plain;
  private boolean slantStrong;

  public MarkdownPane() {
    setEditorKit(new Kit());
    setEditable(false);
    setFocusable(false);
    setOpaque(false);
    setBorder(null);
    setMargin(new Insets(0, 0, 0, 0));
    // Reserving a caret during paint changes the line breaks and triggers another layout.
    putClientProperty("caretWidth", 0);
    setFont(StudioTheme.font("ui-body"));
    StudioTheme.fg(this, "text-primary");
    setComponentOrientation(java.awt.ComponentOrientation.LEFT_TO_RIGHT);
    // A reply that grows must not scroll the conversation to its end.
    var caret = new DefaultCaret();
    caret.setUpdatePolicy(DefaultCaret.NEVER_UPDATE);
    setCaret(caret);
  }

  /// Draws strong text and headings slanted as well as bold, for text that is not Studio's own:
  /// bold in the body face is the face of Studio's titles, and a reply must not be able to draw
  /// one.
  public void setSlantStrong(boolean slant) {
    slantStrong = slant;
  }

  /// Shows `markdown`, replacing what was shown. A reply longer than [Markdown#LIMIT] is shown as
  /// the plain text it is.
  public void setMarkdown(String markdown) {
    source = markdown;
    plain = markdown.length() > Markdown.LIMIT;
    render();
  }

  /// Shows `text` exactly as written, with no marker read: for a reply too long to lay out as
  /// styled text, or one that could not be.
  public void setPlain(String text) {
    source = text;
    plain = true;
    render();
  }

  /// Adds to the plain text being shown, without laying out again what is already there.
  ///
  /// @throws IllegalStateException if the pane is showing Markdown
  public void appendPlain(String more) {
    if (!plain) throw new IllegalStateException("The pane is not showing plain text");
    source += more;
    try {
      getDocument().insertString(getDocument().getLength(), more, run(body(), false, false));
    } catch (BadLocationException impossible) {
      throw new IllegalStateException("Cannot add to the reply", impossible);
    }
    revalidate();
    repaint();
  }

  /// Whether the text is shown as written, and not as Markdown.
  public boolean plain() {
    return plain;
  }

  private static Font body() {
    return StudioTheme.font("ui-body");
  }

  /// The Markdown being shown, as it was written.
  public String markdown() {
    return source;
  }

  @Override
  public void updateUI() {
    super.updateUI();
    setBorder(null);
    // Subpixel text is drawn heavier than the labels around it wherever a row mixes two faces,
    // so this pane asks for the plain smoothing the rest of Studio's painted text uses.
    putClientProperty(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

    // The runs carry the theme's colors and faces, so a new theme lays them out again.
    if (source != null && !source.isEmpty()) render();
  }

  private void render() {
    var body = StudioTheme.font("ui-body");
    var mono = StudioTheme.font("code-small");
    int gap = StudioTheme.px("space-8");
    int step = StudioTheme.px("space-12");
    // The document is filled before the pane sees it, so no view is built from half a reply.
    var document = new DefaultStyledDocument();
    var blocks =
        plain
            ? List.of(
                new Markdown.Block(
                    Markdown.Kind.PARAGRAPH,
                    0,
                    "",
                    List.of(new Markdown.Span(source, false, false, false))))
            : Markdown.read(source);
    try {
      for (int index = 0; index < blocks.size(); index++) {
        var block = blocks.get(index);
        boolean last = index == blocks.size() - 1;
        int start = document.getLength();
        var paragraph = new SimpleAttributeSet();
        var next = last ? null : blocks.get(index + 1);
        // Rows of a table and items of a list sit together. Other blocks stand apart.
        boolean together =
            next != null
                && next.kind() == block.kind()
                && (block.kind() == Markdown.Kind.ITEM || block.kind() == Markdown.Kind.ROW);
        StyleConstants.setSpaceBelow(paragraph, last ? 0 : together ? gap / 2f : gap);
        switch (block.kind()) {
          case ITEM -> {
            // A nested item steps in. Its later lines start under its marker: a first line set
            // back to hang the marker makes the text view paint the line twice.
            StyleConstants.setLeftIndent(paragraph, block.depth() * step);
            document.insertString(
                document.getLength(), block.marker() + " ", run(body, false, false));
          }
          case QUOTE, CODE -> StyleConstants.setLeftIndent(paragraph, step);
          default -> {}
        }
        for (var span : block.spans()) {
          // A heading is bold in the body face, never the face of Studio's own titles: a reply
          // must not be able to draw a line that reads as Studio speaking, or as the next turn.
          boolean heading = block.kind() == Markdown.Kind.HEADING;
          document.insertString(
              document.getLength(),
              span.text(),
              run(span.code() ? mono : body, span.bold() || heading, span.italic()));
        }
        if (!last) document.insertString(document.getLength(), "\n", run(body, false, false));
        document.setParagraphAttributes(start, document.getLength() - start, paragraph, false);
        // Each line of a code block is a paragraph of its own. Only the last stands apart.
        int lastLine = start + block.text().lastIndexOf('\n');
        if (block.kind() == Markdown.Kind.CODE && lastLine > start) {
          var close = new SimpleAttributeSet();
          StyleConstants.setSpaceBelow(close, 0);
          document.setParagraphAttributes(start, lastLine - start + 1, close, false);
        }
      }
    } catch (BadLocationException impossible) {
      throw new IllegalStateException("Cannot lay out the reply", impossible);
    }
    setDocument(document);
    revalidate();
    repaint();
  }

  private SimpleAttributeSet run(Font face, boolean bold, boolean italic) {
    var attributes = new SimpleAttributeSet();
    StyleConstants.setFontFamily(attributes, face.getFamily());
    StyleConstants.setFontSize(attributes, face.getSize());
    StyleConstants.setBold(attributes, bold || face.isBold());
    StyleConstants.setItalic(attributes, italic || slantStrong && (bold || face.isBold()));
    StyleConstants.setForeground(attributes, StudioTheme.color("text-primary"));
    return attributes;
  }

  @Override
  public Dimension getPreferredSize() {
    int width = getWidth();
    if (width <= 0 && getParent() != null) {
      var around = getParent().getInsets();
      width = getParent().getWidth() - around.left - around.right;
    }
    if (width <= 0 || getUI() == null) return super.getPreferredSize();
    var view = getUI().getRootView(this);
    var insets = getInsets();
    view.setSize(Math.max(1, width - insets.left - insets.right), Float.MAX_VALUE);
    int height = (int) Math.ceil(view.getPreferredSpan(View.Y_AXIS));
    return new Dimension(width, height + insets.top + insets.bottom);
  }

  /// The styled kit, except that a word wider than the pane breaks inside itself. Without this a
  /// long path or command with no spaces would run out of the pane's side and be cut off.
  private static final class Kit extends StyledEditorKit {
    private static final ViewFactory VIEWS =
        element ->
            switch (String.valueOf(element.getName())) {
              case AbstractDocument.ContentElementName -> new BreakingLabel(element);
              case AbstractDocument.ParagraphElementName -> new ParagraphView(element);
              case AbstractDocument.SectionElementName -> new BoxView(element, View.Y_AXIS);
              case StyleConstants.ComponentElementName -> new ComponentView(element);
              case StyleConstants.IconElementName -> new IconView(element);
              default -> new LabelView(element);
            };

    @Override
    public ViewFactory getViewFactory() {
      return VIEWS;
    }
  }

  private static final class BreakingLabel extends LabelView {
    BreakingLabel(Element element) {
      super(element);
    }

    @Override
    public float getMinimumSpan(int axis) {
      return axis == View.X_AXIS ? 0 : super.getMinimumSpan(axis);
    }
  }
}
