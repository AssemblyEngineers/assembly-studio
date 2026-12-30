package org.assemblyengine.studio.workspace.annotations;

import java.awt.BorderLayout;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.assemblyengine.studio.proposal.Annotation;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.ui.Messages;
import org.assemblyengine.studio.ui.ProblemDetails;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.jspecify.annotations.Nullable;

/// The add and edit dialog. It submits a snapshot and handles its own validation and retry. The
/// caller owns the save, including its completion on the Swing event thread.
final class AnnotationForm {
  private static final List<String> POINT_AXES = List.of("X", "Y", "Z");
  private static final List<String> BOX_AXES =
      List.of("Min X", "Min Y", "Min Z", "Max X", "Max Y", "Max Z");
  private static final String COORDINATE_HINT = "Whole number, for example 64.";
  private static final String NOTE_HINT = "Describe what needs attention here.";

  record Draft(Optional<Annotation.Position> position, Optional<Annotation.Box> box, String text) {
    Draft(Optional<Annotation.Position> position, String text) {
      this(position, Optional.empty(), text);
    }
  }

  private record CoordinateInput(int[] values, @Nullable JTextField firstInvalid) {
    Optional<Annotation.Position> position() {
      return values.length == 3
          ? Optional.of(new Annotation.Position(values[0], values[1], values[2]))
          : Optional.empty();
    }

    Optional<Annotation.Box> box() {
      return values.length == 6
          ? Optional.of(
              new Annotation.Box(
                  new Annotation.Position(values[0], values[1], values[2]),
                  new Annotation.Position(values[3], values[4], values[5])))
          : Optional.empty();
    }
  }

  private final List<JTextField> coordinates;
  private final JTextArea note;
  private final JScrollPane noteScroll;
  private final DialogScaffold scaffold;
  private final FormLayout.Form form = FormLayout.form();
  private final StudioPanel failureDetails = new StudioPanel(new BorderLayout());
  private final JButton primary;
  private final BooleanSupplier siteOpen;
  private final Function<Draft, CompletableFuture<?>> save;
  private final String openingNote;
  private BooleanSupplier discardQuestion = this::askDiscard;
  private boolean saving;
  private boolean saved;

  AnnotationForm(
      List<JTextField> coordinates,
      JTextArea note,
      boolean editing,
      String address,
      boolean freeLocation,
      BooleanSupplier siteOpen,
      Function<Draft, CompletableFuture<?>> save) {
    this.coordinates = coordinates;
    this.note = note;
    this.siteOpen = siteOpen;
    this.save = save;
    openingNote = note.getText();
    note.setLineWrap(true);
    note.setWrapStyleWord(true);
    note.getAccessibleContext().setAccessibleName("Annotation note");
    noteScroll = new JScrollPane(note);
    outlineNote(false);
    scaffold =
        new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.ORDINARY) {
          @Override
          protected boolean canDismiss() {
            return mayClose();
          }
        }.heading(editing ? "Update this note." : "Leave a note at these coordinates.")
            .initialFocus(editing ? note : coordinates.getFirst())
            .closeLabel("Cancel");
    if (freeLocation) {
      scaffold.intro(
          address.isEmpty() ? "Free location." : address + ". Choose a location for this address.");
    } else if (!address.isEmpty()) scaffold.intro(address);
    var axes = axesFor(coordinates.size());
    for (int i = 0; i < coordinates.size(); i++)
      form.field(axes.get(i), coordinates.get(i), COORDINATE_HINT);
    form.field("Note", noteScroll, NOTE_HINT);
    Objects.requireNonNull(form.labelAt(coordinates.size(), 0)).setLabelFor(note);
    scaffold.body(form);
    failureDetails.setOpaque(false);
    failureDetails.setVisible(false);
    form.full(failureDetails);
    primary = scaffold.primary(editing ? "Save changes" : "Add annotation");
    primary.setActionCommand(editing ? "annotations.edit" : "annotations.add-at");
    primary.addActionListener(event -> submit());
  }

  DialogScaffold scaffold() {
    return scaffold;
  }

  void discardQuestionForTest(BooleanSupplier question) {
    discardQuestion = question;
  }

  /// Whether closing may drop the form. A note typed since the form opened is a draft, so Escape,
  /// Cancel and the close box ask first. A save in flight or finished, or a closed site, has
  /// nothing left here to lose.
  private boolean mayClose() {
    if (saving || saved || !siteOpen.getAsBoolean()) return true;
    if (note.getText().equals(openingNote)) return true;
    return discardQuestion.getAsBoolean();
  }

  private boolean askDiscard() {
    var discard = new boolean[1];
    Messages.choicePanel(
            "Discard this note?\nThe text you typed hasn’t been saved.",
            List.of("Discard note"),
            DialogScaffold.Risk.LOCAL_DESTRUCTIVE,
            choice -> discard[0] = choice == 0)
        .showModal(scaffold, "Discard note");
    return discard[0];
  }

  private void submit() {
    if (!siteOpen.getAsBoolean()) return;
    var input = validateCoordinates();
    boolean missingNote = validateNote();
    var firstInvalid = input.firstInvalid();
    if (firstInvalid != null || missingNote) {
      (firstInvalid == null ? note : firstInvalid).requestFocusInWindow();
      return;
    }
    primary.setEnabled(false);
    scaffold.closeButton().setEnabled(false);
    enableInput(false);
    failureDetails.setVisible(false);
    saving = true;
    save.apply(new Draft(input.position(), input.box(), note.getText()))
        .whenComplete((saved, failure) -> saveFinished(failure));
  }

  private static List<String> axesFor(int count) {
    return count == 6 ? BOX_AXES : POINT_AXES;
  }

  private CoordinateInput validateCoordinates() {
    var axes = axesFor(coordinates.size());
    var values = new int[coordinates.size()];
    JTextField firstInvalid = null;
    for (int i = 0; i < values.length; i++) {
      var field = coordinates.get(i);
      var text = field.getText().strip();
      String error = null;
      try {
        values[i] = Integer.parseInt(text);
      } catch (NumberFormatException invalid) {
        error = invalidCoordinateMessage(axes.get(i), text);
        if (firstInvalid == null) firstInvalid = field;
      }
      fieldFeedback(field, hint(i), COORDINATE_HINT, error);
    }
    if (firstInvalid == null && values.length == 6) {
      firstInvalid = validateBoxOrder(values);
    }
    return new CoordinateInput(values, firstInvalid);
  }

  private @Nullable JTextField validateBoxOrder(int[] values) {
    JTextField firstInvalid = null;
    for (int axis = 0; axis < 3; axis++) {
      if (values[axis] <= values[axis + 3]) continue;
      String name = POINT_AXES.get(axis);
      String error = "Max " + name + " must be at least Min " + name + ".";
      fieldFeedback(coordinates.get(axis + 3), hint(axis + 3), COORDINATE_HINT, error);
      if (firstInvalid == null) firstInvalid = coordinates.get(axis + 3);
    }
    return firstInvalid;
  }

  private static String invalidCoordinateMessage(String axis, String text) {
    if (!hasWholeNumberSyntax(text)) return "Enter a whole number for " + axis + ", such as 64.";
    return text.charAt(0) == '-'
        ? String.format(Locale.ROOT, "%s is too low. The minimum is %,d.", axis, Integer.MIN_VALUE)
        : String.format(
            Locale.ROOT, "%s is too high. The maximum is %,d.", axis, Integer.MAX_VALUE);
  }

  private static boolean hasWholeNumberSyntax(String text) {
    // Match parseInt's sign and digit rules so a failed parse of this shape means overflow.
    int start = text.startsWith("-") || text.startsWith("+") ? 1 : 0;
    if (text.length() == start) return false;
    for (int i = start; i < text.length(); i++) {
      if (Character.digit(text.charAt(i), 10) < 0) return false;
    }
    return true;
  }

  private boolean validateNote() {
    boolean missing = note.getText().isBlank();
    String error = missing ? "Enter a note." : null;
    fieldFeedback(noteScroll, hint(coordinates.size()), NOTE_HINT, error);
    outlineNote(missing);
    note.getAccessibleContext().setAccessibleDescription(error);
    return missing;
  }

  private void saveFinished(@Nullable Throwable failure) {
    // A completed write belongs to the site even when its dialog can no longer show the result.
    saving = false;
    if (scaffold.dismissed() || !siteOpen.getAsBoolean()) return;
    if (failure == null) {
      saved = true;
      scaffold.dismiss();
      return;
    }
    enableInput(true);
    primary.setText("Retry");
    primary.setEnabled(true);
    scaffold.closeButton().setEnabled(true);
    failureDetails.removeAll();
    failureDetails.add(
        Ui.column(
            StudioTheme.px("space-4"),
            Prose.small(
                NewerWorld.words(failure, "Studio couldn’t save the annotation.", null).line(),
                "danger-text"),
            ProblemDetails.disclosure("annotationSaveDetails", failure.toString())));
    failureDetails.setVisible(true);
    scaffold.fit();
  }

  private void enableInput(boolean enabled) {
    coordinates.forEach(field -> field.setEnabled(enabled));
    note.setEditable(enabled);
  }

  /// The hint under a row. Every row the constructor adds with a field has one.
  private Prose hint(int row) {
    return Objects.requireNonNull(form.hintAt(row, 0));
  }

  private static void fieldFeedback(
      JComponent field, Prose hint, String example, @Nullable String error) {
    field.putClientProperty("JComponent.outline", error == null ? null : "error");
    field.getAccessibleContext().setAccessibleDescription(error);
    StudioTheme.fg(hint, error == null ? "text-muted" : "danger-text");
    var message = error == null ? example : error;
    hint.setText(message);
    hint.getAccessibleContext().setAccessibleName(message);
  }

  private void outlineNote(boolean invalid) {
    noteScroll.setBorder(
        Ui.outline(
            invalid ? "danger-text" : "border-control", StudioTheme.px("stroke-hairline"), true));
  }
}
