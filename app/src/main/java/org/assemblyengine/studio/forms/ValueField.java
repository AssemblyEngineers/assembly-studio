package org.assemblyengine.studio.forms;

import java.awt.Point;
import java.awt.event.MouseEvent;
import javax.accessibility.AccessibleContext;
import javax.swing.JTextField;
import org.assemblyengine.studio.ui.AnchorPlacement;
import org.jspecify.annotations.Nullable;

/// A value field of the Inspector, and any other field whose placeholder says what it holds.
///
/// A setting that the field leaves unset shows the value it inherits as a placeholder, in muted
/// text. A text field's accessible text is its document, which is empty then, so a screen reader
/// would read an empty field next to a value a sighted builder sees. While the field is empty, its
/// accessible text is what shows in it.
///
/// Its help opens under it rather than under the pointer, which would put it on the field.
public final class ValueField extends JTextField {
  static final String PLACEHOLDER = "JTextField.placeholderText";

  public ValueField(String text, int columns) {
    super(text, columns);
    AnchorPlacement.tipOn(this, AnchorPlacement.Side.BELOW);
  }

  @Override
  public @Nullable Point getToolTipLocation(MouseEvent event) {
    return AnchorPlacement.tip(this, event);
  }

  /// What the field shows: its text, or the placeholder while it has none.
  String shown() {
    if (!getText().isEmpty()) return getText();
    return getClientProperty(PLACEHOLDER) instanceof String placeholder ? placeholder : "";
  }

  private boolean showsPlaceholder() {
    return getText().isEmpty() && !shown().isEmpty();
  }

  @Override
  public AccessibleContext getAccessibleContext() {
    if (accessibleContext == null) accessibleContext = new Shown();
    return accessibleContext;
  }

  private final class Shown extends AccessibleJTextField {
    @Override
    public int getCharCount() {
      return showsPlaceholder() ? shown().length() : super.getCharCount();
    }

    @Override
    public @Nullable String getAtIndex(int part, int index) {
      if (!showsPlaceholder()) return super.getAtIndex(part, index);
      var text = shown();
      if (index < 0 || index >= text.length()) return null;
      return part == CHARACTER ? text.substring(index, index + 1) : text;
    }

    @Override
    public @Nullable String getAfterIndex(int part, int index) {
      return showsPlaceholder() ? null : super.getAfterIndex(part, index);
    }

    @Override
    public @Nullable String getBeforeIndex(int part, int index) {
      return showsPlaceholder() ? null : super.getBeforeIndex(part, index);
    }

    @Override
    public String getTextRange(int start, int end) {
      if (!showsPlaceholder()) return super.getTextRange(start, end);
      var text = shown();
      int from = Math.clamp(Math.min(start, end), 0, text.length());
      int to = Math.clamp(Math.max(start, end), 0, text.length());
      return text.substring(from, to);
    }
  }
}
