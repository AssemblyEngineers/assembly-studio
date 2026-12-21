package org.assemblyengine.studio.forms;

import java.awt.Component;
import java.awt.Container;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import javax.swing.JComponent;
import javax.swing.JLabel;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.ui.Html;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.ui.kit.DescribedMenu;
import org.assemblyengine.studio.ui.kit.NumberField;

/// Presents persistent notes and the help that hover and keyboard focus share.
final class FormGuidance {
  private final Set<String> hints = new LinkedHashSet<>();
  private final JLabel strip = Ui.small(" ", "text-secondary");
  private Consumer<String> display =
      text -> strip.setText(text.isEmpty() ? " " : Html.literal(text));

  FormGuidance() {
    strip.setName("settingHelp");
  }

  JLabel strip() {
    return strip;
  }

  void showIn(Consumer<String> listener) {
    display = listener;
    strip.setVisible(false);
  }

  void show(String text) {
    display.accept(text);
  }

  void reserve(String hint) {
    if (!hint.isBlank()) hints.add(hint);
  }

  List<String> hints() {
    return List.copyOf(hints);
  }

  void resetHints() {
    hints.clear();
  }

  static Prose note(String text) {
    var note = Prose.small(text, "text-secondary");
    note.setFocusable(false);
    return note;
  }

  /// The same declaration help is available when exploring the form or focusing its editor.
  static void describeControl(JComponent control, MemberPresentation presentation) {
    String help = presentation.help();
    if (help.isBlank()) return;
    if (control instanceof NumberField number) number.setGuidance(help);
    else if (control instanceof DescribedMenu<?> menu) menu.setGuidance(help);
  }

  /// A coordinate can take focus independently of its shape, so it needs the declaration too.
  static void describeShape(JComponent row, JComponent editor, MemberPresentation presentation) {
    String help = presentation.help();
    if (help.isBlank()) return;
    row.getAccessibleContext().setAccessibleDescription(help);
    describeCoordinates(editor, help);
  }

  private static void describeCoordinates(Component component, String help) {
    if (component instanceof NumberField number) {
      number.setGuidance(help);
    } else if (component instanceof Container container) {
      for (var child : container.getComponents()) describeCoordinates(child, help);
    }
  }

  /// What hovering or focusing a row shows in the footer: its description, then its default.
  ///
  /// A description is not printed under its row. The label names the setting, and a sentence under
  /// every row made the pane read as documentation, so the description waits for the pointer or
  /// focus, and stays in the control's tooltip and accessible description.
  static String rowHelp(MemberPresentation presentation) {
    var description = presentation.description().filter(text -> !text.isBlank()).orElse("");
    var defaultHint =
        presentation.defaultValue().map(value -> defaultHint(presentation, value)).orElse("");
    if (description.isEmpty() || defaultHint.isEmpty()) return description + defaultHint;
    return description + " " + defaultHint;
  }

  private static String defaultHint(MemberPresentation presentation, MemberValue value) {
    String display =
        value instanceof MemberValue.TextValue text
            ? presentation.choiceLabel(text.text())
            : value.toJson().toString();
    return "Default " + display + presentation.unit().map(unit -> " " + unit).orElse("") + ".";
  }
}
