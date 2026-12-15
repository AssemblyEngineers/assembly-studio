package org.assemblyengine.studio.forms;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import javax.swing.JComponent;
import javax.swing.JLabel;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Html;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.Ui;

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

  static Optional<Prose> description(MemberPresentation presentation) {
    return presentation.description().filter(text -> !text.isBlank()).map(FormGuidance::note);
  }

  static void addFieldDescription(Consumer<JComponent> add, MemberPresentation presentation) {
    description(presentation)
        .ifPresent(note -> {
          note.setBorder(Ui.pad(0, StudioTheme.px("space-24"), 0, 0));
          add.accept(note);
        });
  }

  /// A described row already has accessible prose. Its help strip only adds the declared default.
  /// Controls without that prose can still use the full member help.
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
