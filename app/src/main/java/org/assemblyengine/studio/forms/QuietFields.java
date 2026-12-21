package org.assemblyengine.studio.forms;

import java.awt.Component;
import java.awt.Container;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import javax.swing.JTextField;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.kit.NumberField;

/// Gives the value fields of an Inspector group their quiet look.
///
/// A field rests as a recessed fill with a soft edge, because a full control border on every value
/// made the pane read as a stack of boxes. Hover brings back the strong border and focus the focus
/// ring, so a field still shows where it starts and ends as soon as it is in play. The edge token
/// keeps the full control border in high contrast.
///
/// FlatLaf has no hover border for text fields, so the hover edge swaps the field's style. The
/// style names colors by value, so a theme switch, which installs a new UI, styles it again.
public final class QuietFields {
  private static final String STYLED = "inspector.quietField";
  private static final String STYLE = "FlatLaf.style";

  private QuietFields() {}

  /// Styles every text field under `root` once. Fields added later need another call.
  public static void apply(Component root) {
    if (root instanceof JTextField field) {
      style(field);
    } else if (root instanceof Container container) {
      for (var child : container.getComponents()) apply(child);
    }
  }

  private static void style(JTextField field) {
    if (field.getClientProperty(STYLED) != null) return;
    field.putClientProperty(STYLED, Boolean.TRUE);
    // Numbers line up on their last digit, as in a table, and the axis letter keeps the start.
    if (field.getParent() instanceof NumberField) field.setHorizontalAlignment(JTextField.TRAILING);
    restyle(field, false);
    field.addMouseListener(
        new MouseAdapter() {
          @Override
          public void mouseEntered(MouseEvent event) {
            restyle(field, true);
          }

          @Override
          public void mouseExited(MouseEvent event) {
            // The axis letter and unit are children of the field, so the pointer can leave the
            // text while it is still over the field.
            restyle(field, field.contains(event.getPoint()));
          }
        });
    field.addPropertyChangeListener("UI", event -> restyle(field, false));
    field.addPropertyChangeListener("editable", event -> restyle(field, false));
  }

  /// A read-only value has no edge at rest, so it reads as the value itself and the pane says once
  /// why nothing here can change. High contrast keeps every control outlined.
  private static boolean outlined() {
    return StudioTheme.current() == Theme.HIGH_CONTRAST;
  }

  private static void restyle(JTextField field, boolean hovered) {
    String fill = StudioTheme.hex("inspector-field");
    // A value that can be selected but not typed into rests like a disabled one.
    String rest = field.isEditable() || outlined() ? StudioTheme.hex("inspector-field-edge") : fill;
    String edge = hovered ? StudioTheme.hex("border-strong") : rest;
    String style =
        "background: "
            + fill
            + "; focusedBackground: "
            + fill
            + "; inactiveBackground: "
            + fill
            + "; disabledBackground: "
            + fill
            + "; borderColor: "
            + edge
            + "; focusedBorderColor: "
            + StudioTheme.hex("focus-ring")
            + "; disabledBorderColor: "
            + (outlined() ? StudioTheme.hex("inspector-field-edge") : fill);
    if (!style.equals(field.getClientProperty(STYLE))) field.putClientProperty(STYLE, style);
    // A read-only value stays legible. The field's tooltip and the pane's notice give the reason.
    field.setDisabledTextColor(StudioTheme.color("text-secondary"));
  }
}
