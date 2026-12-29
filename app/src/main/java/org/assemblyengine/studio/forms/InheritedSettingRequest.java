package org.assemblyengine.studio.forms;

import com.formdev.flatlaf.FlatClientProperties;
import java.awt.Component;
import java.awt.Container;
import java.util.Objects;
import javax.swing.JComponent;
import javax.swing.JTextField;
import org.assemblyengine.studio.forms.FormValues.TextBinding;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.jspecify.annotations.Nullable;

/// Keeps the picker handoff through a rebuild or a members reply. The request can carry a draft
/// across the change from inherited to written once. After that, both forms must agree on the
/// accepted binding, just as they must for any focused edit.
final class InheritedSettingRequest {
  record Input(@Nullable TextBinding binding, @Nullable FieldSelection selection) {}

  private enum Phase {
    INHERITED,
    WRITTEN,
    RETIRED
  }

  private final Member member;
  private final MemberInputs.Edit submission;
  private Phase phase = Phase.INHERITED;
  private @Nullable String inheritedSpelling;
  private @Nullable FieldSelection unmountedDraft;
  private @Nullable SettingFocusHandoff focus;
  private boolean selectOnArrival = true;
  private @Nullable JTextField prepared;
  private @Nullable Object focusPolicy;

  InheritedSettingRequest(Member member, MemberInputs.Edit submission) {
    this.member = member;
    this.submission = submission;
  }

  void focusFrom(@Nullable Component origin) {
    focus = new SettingFocusHandoff(origin, this::leave);
  }

  ShapeId address() {
    return submission.address();
  }

  boolean isWritten() {
    return phase == Phase.WRITTEN;
  }

  boolean keepAfter(MemberInputs.Edit edit, boolean applied) {
    // A subsequent write of this setting ends the picker handoff, even if it kept the same field.
    if (edit == submission
        ? !applied
        : applied && address().member().equals(edit.address().member())) retire();
    return phase != Phase.RETIRED;
  }

  Input capture(@Nullable JComponent target, @Nullable TextBinding binding) {
    var selection =
        target instanceof JTextField field && field.isEditable()
            ? new FieldSelection(field)
            : unmountedDraft;
    return new Input(binding, selection);
  }

  boolean bind(@Nullable JComponent target, @Nullable TextBinding next, @Nullable Input previous) {
    if (phase == Phase.RETIRED) return false;
    if (next == null || !continues(next)) {
      retire();
      return false;
    }
    boolean firstWrite = phase == Phase.INHERITED && next.written() != null;
    var placeholder = inheritedSpelling;
    if (firstWrite) {
      // Consume the transition even when the reply has no editable field to receive the draft.
      phase = Phase.WRITTEN;
      inheritedSpelling = null;
    }
    var selection = compatibleSelection(previous, next, firstWrite);
    boolean keepSpelling =
        selection != null && (!firstWrite || !selection.spelling().equals(placeholder));
    mountInput(target, selection, keepSpelling);
    return true;
  }

  private boolean continues(@Nullable TextBinding next) {
    if (next == null || !member.sameDeclarationAs(next.member())) return false;
    return next.written() == null
        ? phase == Phase.INHERITED
        : // An inherited setting is written with a value.
        Objects.requireNonNull(submission.value()).equals(next.written());
  }

  private static @Nullable FieldSelection compatibleSelection(
      @Nullable Input previous, @Nullable TextBinding next, boolean firstWrite) {
    if (previous == null || previous.binding() == null) return null;
    var before = previous.binding();
    return before.matches(next)
            || firstWrite && before.written() == null && before.sameControl(next)
        ? previous.selection()
        : null;
  }

  private void mountInput(
      @Nullable JComponent target, @Nullable FieldSelection selection, boolean keepSpelling) {
    if (!(target instanceof JTextField field) || !field.isEditable()) {
      // A temporarily unavailable editor can return with the same accepted binding.
      unmountedDraft = keepSpelling ? selection : null;
      return;
    }
    unmountedDraft = null;
    if (phase == Phase.INHERITED) inheritedSpelling = field.getText();
    if (selection == null) return;
    if (keepSpelling && !selection.matches(field)) field.setText(selection.spelling());
    selection.apply(field);
  }

  boolean canTakeFocus() {
    if (focus != null && !focus.permitsRestore()) leave();
    return focus != null;
  }

  boolean wantsFocus() {
    return focus != null;
  }

  void replacing(@Nullable JComponent field, @Nullable Component owner, Container subtree) {
    if (focus == null && isWritten() && field != null && owner == field) {
      selectOnArrival = false;
      focusFrom(owner);
    }
    removing(subtree);
  }

  void removing(Container subtree) {
    if (focus != null) focus.removing(subtree);
  }

  void requesting(Component target) {
    if (focus != null) focus.requesting(target);
  }

  void leave() {
    if (focus != null) {
      focus.close();
      focus = null;
    }
    restoreFocusPolicy();
  }

  void retire() {
    phase = Phase.RETIRED;
    inheritedSpelling = null;
    unmountedDraft = null;
    leave();
  }

  @Nullable JTextField prepared() {
    return prepared;
  }

  void prepare(JTextField field) {
    if (focus != null && selectOnArrival) field.selectAll();
    if (field == prepared || field.isFocusOwner()) return;
    restoreFocusPolicy();
    prepared = field;
    var policy = FlatClientProperties.SELECT_ALL_ON_FOCUS_POLICY;
    focusPolicy = field.getClientProperty(policy);
    // The caret is already set. FlatLaf's deferred select-all can split successive keystrokes.
    field.putClientProperty(policy, FlatClientProperties.SELECT_ALL_ON_FOCUS_POLICY_NEVER);
  }

  void restoreFocusPolicy() {
    if (prepared == null) return;
    prepared.putClientProperty(FlatClientProperties.SELECT_ALL_ON_FOCUS_POLICY, focusPolicy);
    prepared = null;
    focusPolicy = null;
  }
}
