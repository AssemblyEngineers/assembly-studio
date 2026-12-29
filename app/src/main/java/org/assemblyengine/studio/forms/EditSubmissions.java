package org.assemblyengine.studio.forms;

import java.awt.Component;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;
import javax.swing.JComponent;
import javax.swing.JTextField;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.ui.kit.DescribedMenu;
import org.assemblyengine.studio.ui.kit.NumberField;
import org.assemblyengine.studio.ui.kit.ReferenceList;
import org.jspecify.annotations.Nullable;

/// One setting's save, from the edit a control submits to the host's answer.
///
/// An edit is first decided: declined, staged for required setup, unchanged, or sent. Only a sent
/// edit starts a write. The host may answer inside [MemberForm.Submit#change], so the write, its
/// address and its submitted text are recorded before the host is called. An answer that arrives
/// after [#close] still ends the write, clears the controls' pending state, tells the host about an
/// applied unchecked level and settles the edit; it changes nothing else.
final class EditSubmissions {
  /// What the form does with a decided or answered edit.
  interface Outcome {
    /// Whether the form takes edits to this setting now, apart from a write in flight.
    boolean accepting(Member member, @Nullable MemberValue next);

    /// A write has started or ended, so what the controls offer meanwhile changes.
    void writingChanged();

    /// Whether edits are staged for the site's required setup instead of sent.
    boolean staging();

    void staged(MemberInputs.Edit edit, Member member, boolean structural);

    void accepted(Accepted accepted);

    /// The host answered; the form decides whether its inherited-setting request continues.
    void settled(MemberInputs.Edit edit, boolean applied);

    void refused(String message);
  }

  /// An applied edit, with the spelling that was saved when a text field submitted it.
  record Accepted(
      Member member,
      ShapeId address,
      @Nullable MemberValue value,
      boolean structural,
      @Nullable JTextField field,
      @Nullable String text) {}

  private enum Decision {
    DECLINED,
    STAGED,
    UNCHANGED,
    SENT
  }

  /// The submitted spelling identifies a save even when a relayout replaces its text field.
  private static final class SubmittedInput {
    final RenderedControls.@Nullable FocusTarget target;
    final String text;
    JTextField field;

    SubmittedInput(RenderedControls.@Nullable FocusTarget target, JTextField field) {
      this.target = target;
      this.field = field;
      text = field.getText();
    }

    void rebind(JTextField replacement, BooleanSupplier lifetime) {
      var previous = field;
      boolean focused = previous.isFocusOwner();
      // Replace the target before copying the text. Its document events belong to this save.
      field = replacement;
      var selection = ValueControl.restoreSaveInput(previous, replacement);
      if (focused && selection != null)
        selection.restoreOnFocus(
            replacement, () -> lifetime.getAsBoolean() && field == replacement);
    }

    void cancelWith(@Nullable Runnable cancel) {
      ValueControl.cancelPendingSave(field, text, cancel);
    }

    boolean isCurrent() {
      return text.equals(field.getText());
    }
  }

  private final MemberForm.Submit submit;
  private final FormValues values;
  private final PendingWrite write;
  private final FieldRefusals refusals;
  private final Supplier<RenderedControls> controls;
  private final Outcome outcome;
  private Runnable uncheckedLevel = () -> {};
  private @Nullable ShapeId changeAddress;
  private @Nullable SubmittedInput submittedInput;
  private boolean closed;

  /// @param controls the current tree's controls, read when a save needs them
  EditSubmissions(
      MemberForm.Submit submit,
      FormValues values,
      PendingWrite write,
      FieldRefusals refusals,
      Supplier<RenderedControls> controls,
      Outcome outcome) {
    this.submit = submit;
    this.values = values;
    this.write = write;
    this.refusals = refusals;
    this.controls = controls;
    this.outcome = outcome;
  }

  void onUncheckedLevel(Runnable listener) {
    uncheckedLevel = listener;
  }

  /// The address of the latest sent edit, or null before the first.
  @Nullable ShapeId changeAddress() {
    return changeAddress;
  }

  /// Whether `field` is the text field of the save in flight.
  boolean submits(@Nullable Component field) {
    return submittedInput != null && field == submittedInput.field;
  }

  /// Rebinds the save in flight to the field that replaced its own in a new tree.
  void rebind(
      Function<RenderedControls.@Nullable FocusTarget, @Nullable JComponent> destination,
      BooleanSupplier life) {
    if (submittedInput != null
        && destination.apply(submittedInput.target) instanceof JTextField field
        && field.isEnabled()
        && field.isEditable()) submittedInput.rebind(field, life);
  }

  /// Offers or withdraws Escape on the field of the save in flight.
  void cancelWith(@Nullable Runnable cancel) {
    if (submittedInput != null) submittedInput.cancelWith(cancel);
  }

  /// Later answers end their write and settle their edit, and change nothing else.
  void close() {
    closed = true;
    cancelWith(null);
  }

  void submit(Member m, MemberInputs.Edit edit, boolean structural) {
    switch (decide(m, edit.value())) {
      case DECLINED -> {
        var number = numberOf(edit.text());
        if (number != null) number.submissionDeclined();
      }
      case STAGED -> outcome.staged(edit, m, structural);
      case UNCHANGED -> {
        if (edit.text() != null) ValueControl.accept(edit.text(), edit.text().getText());
        refusals.clear(edit.address());
      }
      case SENT -> send(m, edit, structural);
    }
  }

  private Decision decide(Member m, @Nullable MemberValue next) {
    if (!outcome.accepting(m, next) || write.pending()) return Decision.DECLINED;
    if (outcome.staging()) return Decision.STAGED;
    if (unchanged(m, next)) return Decision.UNCHANGED;
    return Decision.SENT;
  }

  private boolean unchanged(Member member, @Nullable MemberValue next) {
    return (next == null && values.isDraft(member))
        || (Objects.equals(values.value(member), next) && !values.isDraft(member));
  }

  private void send(Member m, MemberInputs.Edit edit, boolean structural) {
    // The host may answer inside change, so everything the answer reads is set first.
    write.begin();
    outcome.writingChanged();
    changeAddress = edit.address();
    var input =
        edit.text() == null
            ? null
            : new SubmittedInput(controls.get().focusTarget(edit.text()), edit.text());
    present(input == null ? null : numberOf(input.field), edit.kit(), true);
    submittedInput = input;
    int version = write.version(m.name());
    BooleanSupplier current =
        () ->
            !closed
                && write.version(m.name()) == version
                && (input == null || controls.get().owns(input.field) && input.isCurrent());
    submit.change(
        m.name(),
        Optional.ofNullable(edit.value()),
        current,
        result -> finish(m, edit, structural, input, current.getAsBoolean(), result));
  }

  private void finish(
      Member m,
      MemberInputs.Edit edit,
      boolean structural,
      @Nullable SubmittedInput input,
      boolean current,
      MemberForm.Submission result) {
    write.end();
    outcome.writingChanged();
    var number = input == null ? null : numberOf(input.field);
    present(number, edit.kit(), false);
    if (edit.unchecked() && result.applied()) uncheckedLevel.run();
    outcome.settled(edit, result.applied());
    if (closed) return;
    if (!result.applied()) {
      if (result.inlineError() != null && (input == null || current))
        refuse(edit, input, number, result.inlineError());
      return;
    }
    accept(number, edit.kit());
    applied(m, edit, structural, input);
  }

  private void applied(
      Member m, MemberInputs.Edit edit, boolean structural, @Nullable SubmittedInput input) {
    // A text save can change the rows while the writer is finishing. Keep its field through that
    // render so a later draft and selection survive alongside the now-accepted spelling.
    if (submittedInput == input
        && (!structural || input == null || !ValueControl.tracksText(input.field)))
      submittedInput = null;
    outcome.accepted(
        new Accepted(
            m,
            edit.address(),
            edit.value(),
            structural,
            input == null ? null : input.field,
            input == null ? null : input.text));
    if (submittedInput == input) submittedInput = null;
  }

  private void refuse(
      MemberInputs.Edit edit,
      @Nullable SubmittedInput input,
      @Nullable NumberField number,
      String message) {
    if (number != null) number.setInvalidMessage(message);
    if (edit.kit() instanceof DescribedMenu<?> menu) menu.setInvalidMessage(message);
    if (edit.kit() instanceof ReferenceList references) references.setInvalidMessage(message);
    refusals.showSubmission(edit.address(), message, input == null ? null : input.field);
    outcome.refused(message);
  }

  /// Shows or clears the pending state of the controls that submitted a save.
  private static void present(
      @Nullable NumberField number, @Nullable JComponent kit, boolean pending) {
    if (number != null) number.setPending(pending);
    MemberInputs.pending(kit, pending);
  }

  private static void accept(@Nullable NumberField number, @Nullable JComponent kit) {
    if (number != null) number.acceptInput();
    if (kit instanceof ReferenceList references
        && references.getClientProperty("studio.acceptReference") instanceof Runnable accept)
      accept.run();
  }

  static @Nullable NumberField numberOf(@Nullable JTextField field) {
    return field != null
            && field.getClientProperty("studio.numberField") instanceof NumberField number
        ? number
        : null;
  }
}
