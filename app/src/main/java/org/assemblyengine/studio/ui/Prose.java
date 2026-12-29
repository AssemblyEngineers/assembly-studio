package org.assemblyengine.studio.ui;

import com.formdev.flatlaf.ui.FlatTextAreaUI;
import java.awt.Dimension;
import javax.swing.JComponent;
import javax.swing.JTextArea;
import javax.swing.plaf.ComponentUI;
import javax.swing.plaf.UIResource;
import javax.swing.text.BadLocationException;
import javax.swing.text.DefaultCaret;
import javax.swing.text.Element;
import javax.swing.text.View;
import javax.swing.text.WrappedPlainView;
import org.assemblyengine.studio.theme.StudioTheme;
import org.jspecify.annotations.Nullable;

/// A paragraph the builder can select and copy but not edit.
///
/// A read-only text area still shows a blinking caret once it has focus, which reads as an input
/// that is waiting for typing. Prose never shows its caret. It stays focusable and keeps its
/// selection, so a screen reader reads it and a path or a message can be copied from it.
///
/// Its height follows the width it has: its own once laid out, the width a `widthHint` gives, or
/// the dialog column it sits in before its first layout.
public final class Prose extends JTextArea implements WidthAware {
  private int widthHint;
  private boolean measuring;
  private boolean separatorWrap;

  /// Whether the paragraph says anything. An empty one, such as a refusal that has not happened,
  /// has no place in what a screen reader reads.
  boolean speaks() {
    return !getText().isBlank();
  }

  @Override
  public javax.accessibility.AccessibleContext getAccessibleContext() {
    if (accessibleContext == null) accessibleContext = new Spoken();
    return accessibleContext;
  }

  /// The text area's accessible context, with no name or description while the text is empty.
  private final class Spoken extends AccessibleJTextArea {
    @Override
    public @Nullable String getAccessibleName() {
      return speaks() ? super.getAccessibleName() : null;
    }

    @Override
    public @Nullable String getAccessibleDescription() {
      return speaks() ? super.getAccessibleDescription() : null;
    }
  }

  private Prose(@Nullable String text) {
    super(text);
    setEditable(false);
    setLineWrap(true);
    setWrapStyleWord(true);
    setOpaque(false);
    setBorder(null);
    // A hidden caret needs no paint margin; measurement and painting use the same width.
    putClientProperty("caretWidth", 0);
    setCaret(new HiddenCaret());
    // A caret starts with its selection hidden until the field first has focus.
    getCaret().setSelectionVisible(true);
  }

  /// A paragraph in body text, colored with a token.
  public static Prose of(@Nullable String text, String token) {
    var prose = new Prose(text);
    prose.setFont(StudioTheme.font("ui-body"));
    StudioTheme.fg(prose, token);
    prose.getAccessibleContext().setAccessibleName(text);
    return prose;
  }

  /// A paragraph in the small style, for hints and notes under a control.
  public static Prose small(@Nullable String text, String token) {
    var prose = of(text, token);
    prose.setFont(StudioTheme.font("ui-small"));
    return prose;
  }

  /// A paragraph of exact text, such as a path, in the mono face.
  public static Prose mono(String text, String token) {
    var prose = of(text, token);
    prose.setFont(StudioTheme.font("code-small"));
    prose.separatorWrap = true;
    prose.updateUI();
    return prose;
  }

  @Override
  public void updateUI() {
    var given = getBorder();
    super.updateUI();
    // Exact text wraps after a separator, so a path or a file name never splits inside a word.
    if (separatorWrap && getUI() instanceof FlatTextAreaUI) setUI(new SeparatorWrapUI());
    // Installing either look puts the text area's default margin back, which would set the text in
    // from the labels around it. A border the surface gave is not the look's, so it stays.
    setBorder(given instanceof UIResource ? null : given);
  }

  /// The text area look that breaks lines after a separator.
  private static final class SeparatorWrapUI extends FlatTextAreaUI {
    @SuppressWarnings("unused")
    public static ComponentUI createUI(JComponent component) {
      return new SeparatorWrapUI();
    }

    @Override
    public View create(Element element) {
      return getComponent() instanceof JTextArea area && area.getLineWrap()
          ? new SeparatorWrappedView(element)
          : super.create(element);
    }
  }

  /// A wrapped view that prefers to end a line after one of these characters. A word wider than the
  /// line still breaks where it must, since a line cannot hold it.
  private static final class SeparatorWrappedView extends WrappedPlainView {
    private static final String SEPARATORS = " /\\-_.:,;=";

    SeparatorWrappedView(Element element) {
      super(element, false);
    }

    @Override
    protected int calculateBreakPosition(int start, int end) {
      int fits = super.calculateBreakPosition(start, end);
      if (fits >= end) return fits;
      try {
        var text = getDocument().getText(start, fits - start);
        for (int at = text.length(); at > 1; at--) {
          if (SEPARATORS.indexOf(text.charAt(at - 1)) >= 0) return start + at;
        }
      } catch (BadLocationException e) {
        return fits;
      }
      return fits;
    }
  }

  @Override
  public void setWidthHint(int width) {
    widthHint = width;
  }

  @Override
  public Dimension getPreferredSize() {
    int width = widthHint > 0 ? widthHint : Focus.available(this, 0);

    // WrappedPlainView revalidates when measured at a different width. That would invalidate
    // the parent's BoxLayout while it is still collecting its children's sizes.
    measuring = true;
    try {
      if (width <= 0 || getUI() == null) return super.getPreferredSize();
      var insets = getInsets();
      View root = getUI().getRootView(this);
      root.setSize(Math.max(1, width - insets.left - insets.right), Float.MAX_VALUE);
      int height = (int) Math.ceil(root.getPreferredSpan(View.Y_AXIS)) + insets.top + insets.bottom;
      return new Dimension(width, height);
    } finally {
      measuring = false;
    }
  }

  @Override
  public void revalidate() {
    if (!measuring) super.revalidate();
  }

  /// Text a caret never visits: the selection still paints, the insertion bar never does.
  private static final class HiddenCaret extends DefaultCaret {
    HiddenCaret() {
      setBlinkRate(0);
      setUpdatePolicy(NEVER_UPDATE);
    }

    @Override
    public void setVisible(boolean visible) {
      super.setVisible(false);
    }
  }
}
