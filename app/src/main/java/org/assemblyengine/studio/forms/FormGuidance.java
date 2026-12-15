package org.assemblyengine.studio.forms;

import java.awt.Component;
import java.awt.Container;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import javax.swing.JComponent;
import javax.swing.JLabel;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Html;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.ui.kit.DescribedMenu;
import org.assemblyengine.studio.ui.kit.NumberField;

/// Presents persistent notes and the supplementary help shared by hover and keyboard focus.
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

  static Optional<Prose> description(MemberPresentation presentation, String field) {
    return presentation
        .description()
        .filter(text -> !text.isBlank())
        .map(text -> {
          var description = note(text);
          description.setName("description-" + field);
          return description;
        });
  }

  static void addFieldDescription(
      Consumer<JComponent> add, MemberPresentation presentation, ShapeId field) {
    description(presentation, MemberInputs.suffix(field))
        .ifPresent(note -> {
          note.setBorder(Ui.pad(0, StudioTheme.px("space-24"), 0, 0));
          add.accept(note);
        });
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

  /// A row with a persistent description only adds its declared default to the footer.
  static String besideDescription(MemberPresentation presentation) {
    return presentation.defaultValue().map(value -> defaultHint(presentation, value)).orElse("");
  }

  private static String defaultHint(MemberPresentation presentation, MemberValue value) {
    String display =
        value instanceof MemberValue.TextValue text
            ? presentation.choiceLabel(text.text())
            : value.toJson().toString();
    return "Default " + display + presentation.unit().map(unit -> " " + unit).orElse("") + ".";
  }
}
