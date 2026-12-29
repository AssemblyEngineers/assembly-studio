package org.assemblyengine.studio.ui.kit;

import java.awt.BorderLayout;
import java.awt.Point;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.MouseEvent;
import java.util.Objects;
import java.util.function.Consumer;
import javax.swing.JTextField;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.AnchorPlacement;
import org.assemblyengine.studio.ui.Html;
import org.assemblyengine.studio.ui.StudioPanel;
import org.jspecify.annotations.Nullable;

/// A one-line text editor. The owner hears the text when it is committed, with Enter or by leaving
/// the field, and can read what is typed at any time.
public final class TextField extends StudioPanel implements Refusable {
  private static final int COLUMNS = 16;

  // Its help opens under the field rather than under the pointer, which would put it on the value.
  private final JTextField input =
      new JTextField(COLUMNS) {
        @Override
        public @Nullable Point getToolTipLocation(MouseEvent event) {
          return AnchorPlacement.tip(this, event);
        }
      };
  private Consumer<String> commit = text -> {};
  // The text the owner last gave or heard, so that leaving an unchanged field commits nothing.
  private @Nullable String committed;
  private @Nullable String invalidMessage;
  private @Nullable String disabledReason;

  public TextField(String name, String value) {
    super(new BorderLayout());
    setOpaque(false);
    input.setText(Objects.requireNonNull(value));
    committed = input.getText();
    AnchorPlacement.tipOn(input, AnchorPlacement.Side.BELOW);
    input.setFont(StudioTheme.font("ui-body"));
    input.getAccessibleContext().setAccessibleName(name);
    input.addActionListener(event -> commit());
    input.addFocusListener(
        new FocusAdapter() {
          @Override
          public void focusLost(FocusEvent event) {
            if (!event.isTemporary()) commit();
          }
        });
    add(input, BorderLayout.CENTER);
  }

  public JTextField input() {
    return input;
  }

  /// The text the field shows now, committed or not.
  public String value() {
    return input.getText();
  }

  public void onCommit(Consumer<String> listener) {
    commit = listener;
  }

  /// Replaces the text without committing it.
  public void setValue(String value) {
    input.setText(Objects.requireNonNull(value));
    committed = input.getText();
    setInvalidMessage(null);
  }

  @Override
  public @Nullable String invalidMessage() {
    return invalidMessage;
  }

  public void setInvalidMessage(@Nullable String message) {
    var previous = invalidMessage;
    invalidMessage = message;
    // The owner refused the text, so committing it again asks again.
    if (message != null) committed = null;
    input.putClientProperty("JComponent.outline", message == null ? null : "error");
    describe();
    firePropertyChange("kit.invalidMessage", previous, message);
    repaint();
  }

  public @Nullable String disabledReason() {
    return disabledReason;
  }

  public void setDisabledReason(@Nullable String reason) {
    var previous = disabledReason;
    disabledReason = reason;
    input.setEnabled(reason == null);
    input.setToolTipText(reason == null ? null : Html.literal(reason));
    describe();
    firePropertyChange("kit.disabledReason", previous, reason);
  }

  private void commit() {
    var text = input.getText();
    if (!input.isEnabled() || text.equals(committed)) return;
    // Cleared first, since the owner may refuse the text from its listener.
    setInvalidMessage(null);
    committed = text;
    commit.accept(text);
  }

  private void describe() {
    var reason = disabledReason == null ? invalidMessage : disabledReason;
    input.getAccessibleContext().setAccessibleDescription(reason);
  }
}
