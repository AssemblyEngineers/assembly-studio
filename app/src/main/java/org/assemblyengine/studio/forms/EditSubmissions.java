package org.assemblyengine.studio.forms;

import java.awt.Component;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;
import javax.swing.JComponent;
import javax.swing.JTextField;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.ui.kit.DescribedMenu;
import org.assemblyengine.studio.ui.kit.NumberField;
import org.assemblyengine.studio.ui.kit.ReferenceList;
import org.jspecify.annotations.Nullable;

/// One setting's save, from the edit a control submits to the host's answer.
///
/// An edit is first decided: declined, staged for required setup, held in a draft, unchanged, or
/// sent. Only a sent edit starts a write. An edit is held while a row lacks something it requires,
/// because the engine would refuse the whole list. The host may answer inside
/// [MemberForm.Submit#change], so the write, its address and its submitted text are recorded before
/// the host is called. An answer that arrives after [#close] still ends the write, clears the
/// controls' pending state, tells the host about an applied unchecked level and settles the edit;
/// it changes nothing else.
///
/// Rows, points, coordinates and properties are parts of one setting, and an edit of a part is
/// built on what the design has. While a save of the setting is on its way, another part's edit
/// would either drop that change or be dropped itself, so it is refused aloud.
///
/// A save that waited for a design check and was then not made leaves typed text in its field, so
/// the person can send it again, and puts every other control back to the design's value.
final class EditSubmissions {
  /// What the form does with a decided or answered edit.
  interface Outcome {
    /// Whether the form takes edits to this setting now, apart from a write in flight.
    boolean accepting(Member member, @Nullable MemberValue next);

    /// A write has started or ended, so what the controls offer meanwhile changes.
    void writingChanged();

    /// Whether edits are staged for the site's required setup instead of sent.
    boolean staging();

    /// Whether the host takes another edit while a write is in flight.
    boolean queues();

    void staged(MemberInputs.Edit edit, Member member, boolean structural);

    /// The edit leaves a list that cannot be saved yet, or back at what the draft started from, or
    /// it adds or removes a row of an open draft and is about to be sent.
    void held(MemberInputs.Edit edit, Member member, boolean structural);

    void accepted(Accepted accepted);

    /// The host answered; the form decides whether its inherited-setting request continues.
    void settled(MemberInputs.Edit edit, boolean applied);

    void refused(String message);

    /// A control shows a value that was never saved, so the form has to show the design's again.
    void reverted();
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
    BUSY,
    DECLINED,
    STAGED,
    HELD,
    UNCHANGED,
    SENT
  }

  /// The submitted spelling identifies a save even when a relayout replaces its text field.
  private static final class SubmittedInput {
    final RenderedControls.@Nullable FocusTarget target;
    final String text;

    /// Whether the person typed the value, as opposed to dragging it.
    final boolean typed;

    JTextField field;

    SubmittedInput(RenderedControls.@Nullable FocusTarget target, JTextField field) {
      this.target = target;
      this.field = field;
      text = field.getText();
      typed = !Boolean.TRUE.equals(field.getClientProperty(NumberField.SCRUBBED));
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

  /// Typed text whose save was refused, which outlasts the field it was typed in.
  private record Kept(RenderedControls.FocusTarget target, String text) {}

  /// A control that shows a save as pending.
  private record Shown(@Nullable SubmittedInput input, @Nullable JComponent kit) {}

  private final MemberForm.Submit submit;
  private final FormValues values;
  private final PendingWrite write;
  private final FieldRefusals refusals;
  private final Supplier<RenderedControls> controls;
  private final Outcome outcome;
  private Runnable uncheckedLevel = () -> {};
  private final Map<String, ShapeId> changeAddresses = new HashMap<>();
  private final Map<String, SubmittedInput> submitted = new HashMap<>();
  private final Map<String, List<Shown>> shown = new HashMap<>();
  private final Map<String, Kept> kept = new HashMap<>();
  private boolean reverting;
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

  /// The address of the setting's latest sent edit, or null before the first.
  @Nullable ShapeId changeAddress(String member) {
    return changeAddresses.get(member);
  }

  /// Whether `field` is the text field of a save in flight.
  boolean submits(@Nullable Component field) {
    return submitted.values().stream().anyMatch(input -> field == input.field);
  }

  /// Rebinds the saves in flight to the fields that replaced their own in a new tree.
  void rebind(
      Function<RenderedControls.@Nullable FocusTarget, @Nullable JComponent> destination,
      BooleanSupplier life) {
    for (var input : submitted.values())
      if (destination.apply(input.target) instanceof JTextField field
          && field.isEnabled()
          && field.isEditable()) input.rebind(field, life);
  }

  /// Offers or withdraws Escape on the field of the setting's save.
  void cancelWith(String member, @Nullable Runnable cancel) {
    var input = submitted.get(member);
    if (input != null) input.cancelWith(cancel);
  }

  /// Later answers end their write and settle their edit, and change nothing else.
  void close() {
    closed = true;
    submitted.values().forEach(input -> input.cancelWith(null));
  }

  /// Drops kept text the person has changed since; called while its field is still the tree's.
  void forgetChanged(
      Function<RenderedControls.@Nullable FocusTarget, @Nullable JComponent> destination) {
    kept.values()
        .removeIf(entry ->
            destination.apply(entry.target) instanceof JTextField field
                && !field.getText().equals(entry.text));
  }

  /// Puts kept text back into the fields of a new tree.
  void restoreKept(
      Function<RenderedControls.@Nullable FocusTarget, @Nullable JComponent> destination) {
    for (var entry : kept.values())
      if (destination.apply(entry.target) instanceof JTextField field
          && field.isEnabled()
          && field.isEditable()) {
        if (!field.getText().equals(entry.text)) field.setText(entry.text);
        ValueControl.holdDraft(field);
      }
  }

  /// Takes over the text a predecessor of this form kept.
  void carry(
      EditSubmissions previous,
      Function<RenderedControls.@Nullable FocusTarget, @Nullable JComponent> destination) {
    previous.forgetChanged(destination);
    kept.putAll(previous.kept);
  }

  void submit(Member m, MemberInputs.Edit edit, boolean structural) {
    switch (decide(m, edit)) {
      case BUSY -> refuseBusy(m, edit);
      case DECLINED -> {
        var number = numberOf(edit.text());
        if (number != null) number.submissionDeclined();
      }
      case STAGED -> outcome.staged(edit, m, structural);
      case HELD -> {
        if (edit.text() != null) ValueControl.accept(edit.text(), edit.text().getText());
        refusals.clear(edit.address());
        if (movesRows(edit, structural)) forgetTyped(m.name());
        outcome.held(edit, m, structural);
      }
      case UNCHANGED -> {
        if (edit.text() != null) ValueControl.accept(edit.text(), edit.text().getText());
        refusals.clear(edit.address());
      }
      case SENT -> {
        var draft = values.draft(m);
        boolean list = MemberCollections.isList(edit.value());
        // The draft keeps what was entered, so a refusal loses none of it and the next edit builds
        // on it.
        if (draft != null && list) {
          // Rows are added and removed on screen now, not when the save succeeds. A later edit
          // names its row by the place on screen, which has to be the draft's also after a refusal.
          if (movesRows(edit, structural)) {
            forgetTyped(m.name());
            outcome.held(edit, m, true);
          } else values.startDraft(draft.showing(edit.value()));
        }
        // Saving a drafted list also takes away its note and its Cancel button.
        send(m, edit, structural || draft != null && list);
      }
    }
  }

  /// Whether the edit came from a button that adds or removes rows, not from a field or a choice.
  private static boolean movesRows(MemberInputs.Edit edit, boolean structural) {
    return structural && edit.text() == null && edit.kit() == null;
  }

  /// Refused text is remembered by its row number. Once rows move, putting it back would show it on
  /// another row and hide that row's own value.
  private void forgetTyped(String member) {
    submitted.remove(member);
    kept.remove(member);
  }

  private Decision decide(Member m, MemberInputs.Edit edit) {
    var next = edit.value();
    if (!outcome.accepting(m, next)) return Decision.DECLINED;
    if (losesAnEdit(m, edit)) return Decision.BUSY;
    if (write.pending() && !outcome.queues()) return Decision.DECLINED;
    if (outcome.staging()) return Decision.STAGED;
    if (held(m, next)) return write.pending(m.name()) ? Decision.DECLINED : Decision.HELD;
    // A save still waiting will change the value, so going back to today's is an edit too.
    if (!write.pending(m.name()) && unchanged(m, next)) return Decision.UNCHANGED;
    return Decision.SENT;
  }

  /// Whether a setting is edited a row, point, coordinate or property at a time.
  private static boolean inParts(Member member) {
    return member.type() == MemberType.PROPERTIES || !FormValues.scalar(member.type());
  }

  /// Whether typing in the setting leaves its save in flight current. Another part's edit is
  /// refused until that save ends, so typing it must not make the save out of date too.
  boolean keepsSave(Member member) {
    return inParts(member)
        && write.pending(member.name())
        && (!outcome.queues() || values.draft(member) == null);
  }

  private boolean losesAnEdit(Member m, MemberInputs.Edit edit) {
    var next = edit.value();
    // Taking a whole setting away is meant to replace what waits. Unsetting a property is not that.
    if (!inParts(m) || next == null && !(edit.kit() instanceof BlockPropertyRows)) return false;
    if (!outcome.queues()) return write.pending();
    if (!write.pending(m.name())) return false;
    // An open draft already has the earlier change, so only a row it would hold back is lost.
    if (values.draft(m) != null) return held(m, next);
    // The same field again replaces only its own change.
    var earlier = submitted.get(m.name());
    return edit.text() == null || earlier == null || earlier.field != edit.text();
  }

  private void refuseBusy(Member m, MemberInputs.Edit edit) {
    var number = numberOf(edit.text());
    if (number != null) number.submissionDeclined();
    refuse(
        edit,
        null,
        number,
        values.p(m).label()
            + " wasn’t updated because another edit is still saving. Try again when it finishes.");
    // A choice has nothing typed to keep, so it goes back once the saves end.
    if (edit.text() == null) reverting = true;
  }

  /// A row that was already incomplete in the design does not hold back an edit beside it.
  private boolean held(Member member, @Nullable MemberValue next) {
    var draft = values.draft(member);
    if (next == null || !MemberCollections.isList(next)) return false;
    if (draft != null
        && (next.equals(draft.base()) || draft.base() == null && FormValues.rowCount(next) == 0))
      return true;
    var base = draft != null ? draft.base() : values.written(member);
    return values.missing(member, next) > values.missing(member, base);
  }

  private boolean unchanged(Member member, @Nullable MemberValue next) {
    return (next == null && values.isDraft(member))
        || (Objects.equals(values.value(member), next) && !values.isDraft(member));
  }

  private void send(Member m, MemberInputs.Edit edit, boolean structural) {
    // A refused field is followed across relayouts only until the next save.
    submitted.keySet().removeIf(name -> name.equals(m.name()) || !write.pending(name));
    kept.remove(m.name());
    // The host may answer inside change, so everything the answer reads is set first.
    write.begin(m.name());
    outcome.writingChanged();
    changeAddresses.put(m.name(), edit.address());
    var input =
        edit.text() == null
            ? null
            : new SubmittedInput(controls.get().focusTarget(edit.text()), edit.text());
    var presented = new Shown(input, edit.kit());
    present(presented, true);
    shown.computeIfAbsent(m.name(), name -> new ArrayList<>()).add(presented);
    if (input != null) submitted.put(m.name(), input);
    int version = write.version(m.name());
    // A closed form's fields are gone; only a newer input makes its held save stale.
    BooleanSupplier current =
        () ->
            write.version(m.name()) == version
                && (input == null
                    || closed
                    || controls.get().owns(input.field) && input.isCurrent());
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
    write.end(m.name());
    outcome.writingChanged();
    var number = input == null ? null : numberOf(input.field);
    if (!write.pending(m.name())) {
      var presented = shown.remove(m.name());
      if (presented != null) presented.forEach(each -> present(each, false));
    }
    if (edit.unchecked() && result.applied()) uncheckedLevel.run();
    outcome.settled(edit, result.applied());
    if (closed) return;
    if (!result.applied()) {
      if (result.inlineError() != null && (input == null || current))
        refuse(edit, input, number, result.inlineError());
      else if (result.waited()) keepOrRevert(m.name(), input, current);
    } else {
      accept(number, edit.kit());
      applied(m, edit, structural, input);
    }
    // Rebuilding the controls now would take the pending state from a save still waiting.
    if (reverting && !write.pending()) {
      reverting = false;
      outcome.reverted();
    }
  }

  private void keepOrRevert(String member, @Nullable SubmittedInput input, boolean current) {
    if (input == null || !input.typed) {
      submitted.remove(member);
      reverting = true;
    } else if (current && input.target != null) {
      submitted.remove(member);
      kept.put(member, new Kept(input.target, input.field.getText()));
      ValueControl.holdDraft(input.field);
    }
  }

  private void applied(
      Member m, MemberInputs.Edit edit, boolean structural, @Nullable SubmittedInput input) {
    // A text save can change the rows while the writer is finishing. Keep its field through that
    // render so a later draft and selection survive alongside the now-accepted spelling.
    if (input != null && (!structural || !ValueControl.tracksText(input.field)))
      submitted.remove(m.name(), input);
    outcome.accepted(
        new Accepted(
            m,
            edit.address(),
            edit.value(),
            structural,
            input == null ? null : input.field,
            input == null ? null : input.text));
    if (input != null) submitted.remove(m.name(), input);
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
  private static void present(Shown shown, boolean pending) {
    // A relayout can have moved the save to another field.
    var number = shown.input == null ? null : numberOf(shown.input.field);
    if (number != null) number.setPending(pending);
    MemberInputs.pending(shown.kit, pending);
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
