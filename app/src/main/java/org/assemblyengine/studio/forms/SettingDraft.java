package org.assemblyengine.studio.forms;

import java.util.Objects;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberValue;
import org.jspecify.annotations.Nullable;

/// A value the person opened and has not yet written to the element: an optional setting, or a list
/// with a row that still lacks something it requires.
///
/// A list is a draft as a whole, because the engine takes it as one value and refuses it while a
/// row is incomplete. `base` is the value the element had when the draft was opened, which is null
/// for a setting nobody has written yet.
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
///   moves to Add setting. A list that was written before shows its written rows again.
/// - [Ending#SUPERSEDED]: a newer read of the element changes the value, describes it differently
///   or no longer uses it. The newer read wins, the form says so, and focus stays where it was.
/// - [Ending#ELEMENT_GONE]: the read no longer declares the setting, or the form is not replaced by
///   one for the same element. Nothing carries over and nothing is said, because the person moved
///   on.
///
/// @param member the declaration the draft was opened on
/// @param base the written value the draft started from, or null if there was none
/// @param initial the value shown while open, or null for an empty field
/// @param presentation how the declaration was described when opened
record SettingDraft(
    Member member,
    @Nullable MemberValue base,
    @Nullable MemberValue initial,
    MemberPresentation presentation) {
  enum Ending {
    SAVED,
    CANCELED,
    SUPERSEDED,
    ELEMENT_GONE
  }

  /// The same draft showing another value.
  SettingDraft showing(@Nullable MemberValue next) {
    return new SettingDraft(member, base, next, presentation);
  }

  /// Whether the person has put nothing into it yet, so dropping it loses nothing.
  boolean untouched() {
    return base == null
        && (initial == null
            || MemberCollections.isList(initial) && FormValues.rowCount(initial) == 0);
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
  /// @param written the value the newer read holds, or null for none
  /// @param used whether the setting applies given the newer read's other values
  Carry carry(
      @Nullable Member successor,
      @Nullable MemberPresentation described,
      @Nullable MemberValue written,
      boolean used) {
    if (successor == null) return new Carry.Ended(Ending.ELEMENT_GONE);
    // The draft's own save can reach the design before its answer reaches the form.
    if (initial != null && initial.equals(written)) return new Carry.Ended(Ending.SAVED);
    // An engine reply that now writes another value takes precedence over a local addition.
    if (!Objects.equals(written, base) || !used || !presentation.equals(described))
      return new Carry.Ended(Ending.SUPERSEDED);
    // described equals this draft's presentation, so there is one.
    return new Carry.Continues(
        new SettingDraft(successor, base, initial, Objects.requireNonNull(described)));
  }
}
