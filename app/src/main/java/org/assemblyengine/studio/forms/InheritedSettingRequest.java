package org.assemblyengine.studio.forms;

import com.formdev.flatlaf.FlatClientProperties;
import java.awt.Component;
import javax.swing.JComponent;
import javax.swing.JTextField;
import org.assemblyengine.studio.forms.MemberForm.TextBinding;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;

/// Keeps the picker handoff through a rebuild or a members reply. The request can carry a draft
/// across the change from inherited to written once. After that, both forms must agree on the
/// accepted binding, just as they must for any focused edit.
final class InheritedSettingRequest {
  record Input(TextBinding binding, FieldSelection selection) {}

  private enum Phase {
    INHERITED,
    WRITTEN,
    RETIRED
  }

  private final Member member;
  private final MemberInputs.Edit submission;
  private Phase phase = Phase.INHERITED;
  private String inheritedSpelling;
  private FieldSelection unmountedDraft;
  private Component origin;
  private boolean wantsFocus = true;
  private JTextField prepared;
  private Object focusPolicy;

  InheritedSettingRequest(Member member, MemberInputs.Edit submission, Component origin) {
    this.member = member;
    this.submission = submission;
    this.origin = origin;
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

  Input capture(JComponent target, TextBinding binding) {
    var selection =
        target instanceof JTextField field && field.isEditable()
            ? new FieldSelection(field)
            : unmountedDraft;
    return new Input(binding, selection);
  }

  boolean bind(JComponent target, TextBinding next, Input previous) {
    if (phase == Phase.RETIRED) return false;
    if (!continues(next)) {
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

  private boolean continues(TextBinding next) {
    if (next == null || !member.sameDeclarationAs(next.member())) return false;
    return next.written() == null
        ? phase == Phase.INHERITED
        : submission.value().equals(next.written());
  }

  private static FieldSelection compatibleSelection(
      Input previous, TextBinding next, boolean firstWrite) {
    if (previous == null || previous.binding() == null) return null;
    var before = previous.binding();
    return before.matches(next)
            || firstWrite && before.written() == null && before.sameControl(next)
        ? previous.selection()
        : null;
  }

  private void mountInput(JComponent target, FieldSelection selection, boolean keepSpelling) {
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
    if (wantsFocus && !MemberForm.canRestoreFocus(origin)) leave();
    return wantsFocus;
  }

  boolean wantsFocus() {
    return wantsFocus;
  }

  void leave() {
    wantsFocus = false;
    origin = null;
    restoreFocusPolicy();
  }

  void retire() {
    phase = Phase.RETIRED;
    inheritedSpelling = null;
    unmountedDraft = null;
    leave();
  }

  JTextField prepared() {
    return prepared;
  }

  void prepare(JTextField field) {
    if (wantsFocus) field.selectAll();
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
