package org.assemblyengine.studio.forms;

import java.util.Objects;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberValue;
import org.jspecify.annotations.Nullable;

/// An optional setting the person opened and has not yet written to the element.
///
/// A draft is read against the element it was opened on. `member` is the declaration as read then
/// and `presentation` is how it was described, so a later read can tell whether the draft still
/// means what the person opened. The field's typed text is not part of the draft: the field commits
/// it, and the form that shows the field owns saving it.
///
/// A draft has exactly one ending, and the ending says what happens next:
///
/// - [Ending#SAVED]: the value reached the element. The field stays where it is, keeps focus and
///   its caret, and now shows the written value.
/// - [Ending#CANCELED]: the person chose Cancel. Nothing was written, the field closes and focus
///   moves to Add setting.
/// - [Ending#SUPERSEDED]: a newer read of the element writes the setting, describes it differently
///   or no longer uses it. The newer read wins, the form says so, and focus stays where it was.
/// - [Ending#ELEMENT_GONE]: the read no longer declares the setting, or the form is not replaced by
///   one for the same element. Nothing carries over and nothing is said, because the person moved
///   on.
///
/// @param member the declaration the draft was opened on
/// @param initial the value shown while open, or null for an empty field
/// @param presentation how the declaration was described when opened
record SettingDraft(Member member, @Nullable MemberValue initial, MemberPresentation presentation) {
  enum Ending {
    SAVED,
    CANCELED,
    SUPERSEDED,
    ELEMENT_GONE
  }

  /// What a newer read of the element decides for a draft.
  sealed interface Carry {
    /// The draft continues on the newer read's declaration.
    record Continues(SettingDraft draft) implements Carry {}

    /// The draft ended without the person asking.
    record Ended(Ending ending) implements Carry {}
  }

  /// Decides the draft's fate on a newer read.
  ///
  /// @param successor the same declaration in the newer read, or null if it is no longer declared
  /// @param described how the newer read describes it
  /// @param unwritten whether the newer read leaves the setting without a value
  /// @param used whether the setting applies given the newer read's other values
  Carry carry(
      @Nullable Member successor,
      @Nullable MemberPresentation described,
      boolean unwritten,
      boolean used) {
    if (successor == null) return new Carry.Ended(Ending.ELEMENT_GONE);
    // An engine reply that now writes the setting takes precedence over a local addition.
    if (!unwritten || !used || !presentation.equals(described))
      return new Carry.Ended(Ending.SUPERSEDED);
    // described equals this draft's presentation, so there is one.
    return new Carry.Continues(
        new SettingDraft(successor, initial, Objects.requireNonNull(described)));
  }
}
