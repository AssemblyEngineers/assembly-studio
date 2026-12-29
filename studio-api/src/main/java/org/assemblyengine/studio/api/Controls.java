package org.assemblyengine.studio.api;

import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.LongConsumer;
import java.util.function.Predicate;
import javax.swing.JComponent;
import org.jspecify.annotations.Nullable;

/// Theme-aware Swing controls for extension panes and forms. Obtain the kit from
/// [StudioContext#controls()] and use the kit, its controls and their callbacks on the Swing event
/// dispatch thread (EDT). Calls to the kit or its controls after the context closes throw
/// [IllegalStateException]. The context ends active viewport picks on close.
///
/// Place each control's component in one Swing container at a time. Use the control's setters to
/// refresh it from your model. Commit listeners receive edit requests. The caller applies or
/// refuses the edit and refreshes the control as needed. Each `onCommit` call replaces the previous
/// listener and requires a non-null callback. Keep callbacks short and use [Background] for work
/// that would block the EDT.
public interface Controls {
  /// Creates a whole-number editor.
  ///
  /// @param name accessible name of the editor
  /// @param value initial accepted number
  /// @param unit suffix beside the number, or null or empty for none
  /// @return an editor ready to place in a form
  NumberField number(String name, long value, @Nullable String unit);

  /// Creates an exact-number editor for rise over run.
  ///
  /// @param name accessible name of the editor
  /// @param value initial accepted number in [RatioField] spelling
  /// @param unit suffix beside the value, or null or empty for none. `blocks per block` is shown as
  ///   `rise/run`
  /// @return an editor ready to place in a form
  /// @throws IllegalArgumentException if the spelling or magnitude is invalid
  RatioField ratio(String name, String value, @Nullable String unit);

  /// Creates a whole-number editor for each axis.
  ///
  /// @param name accessible name, also used to name the individual axis fields
  /// @param x initial position along the X axis in blocks
  /// @param y initial height in blocks
  /// @param z initial position along the Z axis in blocks
  /// @return a composite editor with its axes in X, Y, Z order
  CoordinateField coordinate(String name, long x, long y, long z);

  /// Creates an editor for two inclusive corners of a box.
  ///
  /// @param name accessible name of the box and the basis for its corner names
  /// @param minimum lower corner on all three axes
  /// @param maximum upper corner, at least as high as the minimum on each axis
  /// @return an editor for the supplied corners
  /// @throws NullPointerException if either corner is null
  /// @throws IllegalArgumentException if the minimum exceeds the maximum on any axis
  BoxField box(String name, Coordinate minimum, Coordinate maximum);

  /// Creates a source indicator to place beside a field, for example as the [meta
  /// component][FormRow#setMeta(JComponent)] of a row.
  ///
  /// @param field existing component whose source is shown
  /// @param source initial origin of the field's value
  /// @param reset callback that requests removal of the local override. Refresh the field and its
  ///   source from the resulting model state
  /// @return an indicator with a reset action when the source is [Source#HERE]
  ValueSource valueSource(JComponent field, Source source, Runnable reset);

  /// Creates a row of mutually exclusive choices.
  ///
  /// @param <T> value type shared by the choices and their commit listener
  /// @param name accessible name of the group
  /// @param options nonempty list in display order
  /// @param value initial selection, matched using [java.util.Objects#equals(Object, Object)]
  /// @return a choice control with the first matching option selected
  /// @throws IllegalArgumentException if the list is empty or no option matches the value
  <T> SegmentedChoice<T> segmented(String name, List<Option<T>> options, T value);

  /// Creates a menu that shows each option's effect.
  ///
  /// @param <T> value type shared by the options and their commit listener
  /// @param name accessible name of the menu
  /// @param options options in menu order
  /// @param value initial selection, matched using [java.util.Objects#equals(Object, Object)]
  /// @return a menu with the first matching option selected
  /// @throws IllegalArgumentException if no option matches the value
  <T> DescribedMenu<T> menu(String name, List<Option<T>> options, T value);

  /// Creates an empty editor for references to named elements.
  ///
  /// @param name accessible name of the list
  /// @return a list that can be populated with current references and search candidates
  ReferenceList referenceList(String name);

  /// Creates an editor for one line of text. Line breaks in a value become spaces.
  ///
  /// @param name accessible name of the editor
  /// @param value initial text, which may be empty
  /// @return an editor ready to place in a form
  /// @throws UnsupportedOperationException if this Studio has no text field
  default TextField text(String name, String value) {
    throw new UnsupportedOperationException("This version of Studio has no text field.");
  }

  /// Places a field next to its label. For numeric fields, the label supports dragging to adjust
  /// the value, and the row shows the range and the field's validation or save status.
  ///
  /// @param label visible label associated with the field's input
  /// @param field component to mount in the row
  /// @return the row that contains the field
  FormRow row(String label, JComponent field);

  /// An editor for signed 64-bit integers. Builders may enter sums and differences of integers.
  /// Enter submits a valid draft. Leaving a changed field on a non-temporary focus change or
  /// releasing a drag on its label in a [FormRow] can also submit it. Escape restores the accepted
  /// display.
  ///
  /// A submission leaves the accepted value in place. Call [#setValue(long)] with the value your
  /// model accepts, [#setInvalidMessage(String)] to explain a refusal, or [#setPending(boolean)]
  /// while a save is outstanding. Setting a value replaces the draft even while the field has
  /// focus, without submitting an edit.
  interface NumberField {
    /// {@return the Swing editor to place in a form}
    JComponent component();

    /// {@return the last value supplied by the owner, also retained while unset or mixed}
    long value();

    /// Installs the listener for valid numeric submissions.
    ///
    /// @param listener receives the evaluated number after parsing and range checks
    void onCommit(LongConsumer listener);

    /// Replaces the draft and clears mixed, unset and invalid state.
    ///
    /// @param value accepted model value, which may be outside the edit range
    void setValue(long value);

    /// Shows an empty field labeled “Not set” and clears validation. The accepted value is
    /// retained.
    void setUnset();

    /// Sets inclusive bounds for submissions and stepping. The accepted value and draft stay in
    /// place. Existing range feedback is checked against the new bounds.
    ///
    /// @param minimum lowest allowed value
    /// @param maximum highest allowed value
    /// @throws IllegalArgumentException if the minimum exceeds the maximum
    void setRange(long minimum, long maximum);

    /// Applies a checked level range as inclusive edit bounds.
    ///
    /// @param range non-null bounds supplied by a level check
    void setRange(Contributions.LevelRange range);

    /// Removes the bounds and any range refusal, preserving other validation messages.
    void clearRange();

    /// {@return display text for both bounds, or the empty string when unbounded}
    String rangeText();

    /// Shows feedback for a refused edit.
    ///
    /// @param message explanation for the builder, or null to clear validation
    void setInvalidMessage(@Nullable String message);

    /// {@return the current parse, range or owner-supplied error, or null when clear}
    @Nullable String invalidMessage();

    /// Controls whether the input is enabled independently of its pending state.
    ///
    /// @param reason explanation for making the field unavailable, or null to enable it
    void setDisabledReason(@Nullable String reason);

    /// {@return the supplied explanation, or null when no disabled reason is set}
    @Nullable String disabledReason();

    /// Shows save progress and blocks edits and submissions while a save is pending.
    ///
    /// @param pending whether a submitted edit is awaiting a result
    void setPending(boolean pending);

    /// {@return whether the field is waiting for a save to finish}
    boolean pending();

    /// Replaces the draft with an empty mixed display or restores the accepted number.
    ///
    /// @param mixed whether the selected elements have different values
    void setMixed(boolean mixed);

    /// Changes the visual treatment of the value while leaving its editability unchanged.
    ///
    /// @param inherited whether the displayed value comes from site settings
    void setInherited(boolean inherited);
  }

  /// One line of text. Enter commits it, and so does leaving the changed field on a non-temporary
  /// focus change. [#value()] is what the field shows now, committed or not, so that a check such
  /// as [Contributions.Question#refusal()] can judge what is being typed. In a
  /// [question][StudioContext#ask], Enter also confirms once the text is committed.
  interface TextField {
    /// {@return the Swing editor to place in a form}
    JComponent component();

    /// {@return the text the field shows now}
    String value();

    /// Installs the listener for committed text.
    ///
    /// @param listener receives the text as the builder committed it
    void onCommit(Consumer<String> listener);

    /// Replaces the text and clears validation without committing.
    ///
    /// @param value the text to show
    void setValue(String value);

    /// Shows feedback for a refused edit. The same text can then be committed again.
    ///
    /// @param message explanation for the builder, or null to clear validation
    void setInvalidMessage(@Nullable String message);

    /// {@return the owner-supplied error, or null when clear}
    @Nullable String invalidMessage();

    /// Controls whether the input is enabled.
    ///
    /// @param reason explanation for making the field unavailable, or null to enable it
    void setDisabledReason(@Nullable String reason);

    /// {@return the supplied explanation, or null when no disabled reason is set}
    @Nullable String disabledReason();
  }

  /// A rise/run editor with the same draft and submission lifecycle as [NumberField]. Values use
  /// the Engine's exact spelling, such as `-2`, `0.25` or `1/4`. Use decimal digits, an optional
  /// leading minus and a positive denominator for fractions. Leading zeroes in integer parts,
  /// negative zero and exponents are invalid. Whole numbers must fit a signed `long`. Decimals and
  /// fractions may have up to 256 digits per part, with a signed `long` numerator and a positive
  /// `long` denominator after reduction. Range comparisons use exact arithmetic.
  interface RatioField {
    /// {@return the Swing editor to place in a form}
    JComponent component();

    /// {@return the last accepted spelling, with outer whitespace stripped, even if unset or mixed}
    String value();

    /// Installs the listener for valid numeric submissions.
    ///
    /// @param listener receives the submitted spelling with outer whitespace stripped
    void onCommit(Consumer<String> listener);

    /// Replaces the draft and clears mixed, unset and invalid state.
    ///
    /// @param value accepted model value in exact-number spelling, which may be outside the edit
    ///   range
    /// @throws IllegalArgumentException if the spelling or magnitude is invalid
    void setValue(String value);

    /// Shows an empty field labeled “Not set” and clears validation. The accepted value is
    /// retained.
    void setUnset();

    /// Sets inclusive bounds for submissions and stepping. The accepted value and draft stay in
    /// place. Existing range feedback is checked against the new bounds.
    ///
    /// @param minimum lowest allowed value in exact-number spelling
    /// @param maximum highest allowed value in exact-number spelling
    /// @throws IllegalArgumentException if an endpoint is invalid or the minimum exceeds the
    ///   maximum
    void setRange(String minimum, String maximum);

    /// Removes the bounds and any range refusal, preserving other validation messages.
    void clearRange();

    /// {@return bounds displayed as fractions, or the empty string when unbounded}
    String rangeText();

    /// Shows feedback for a refused edit.
    ///
    /// @param message explanation for the builder, or null to clear validation
    void setInvalidMessage(@Nullable String message);

    /// {@return the current parse, range or owner-supplied error, or null when clear}
    @Nullable String invalidMessage();

    /// Controls whether the input is enabled independently of its pending state.
    ///
    /// @param reason explanation for making the field unavailable, or null to enable it
    void setDisabledReason(@Nullable String reason);

    /// {@return the supplied explanation, or null when no disabled reason is set}
    @Nullable String disabledReason();

    /// Shows save progress and blocks edits and submissions while a save is pending.
    ///
    /// @param pending whether a submitted edit is awaiting a result
    void setPending(boolean pending);

    /// {@return whether the field is waiting for a save to finish}
    boolean pending();

    /// Replaces the draft with an empty mixed display or restores the accepted spelling.
    ///
    /// @param mixed whether the selected elements have different values
    void setMixed(boolean mixed);

    /// Changes the visual treatment of the value while leaving its editability unchanged.
    ///
    /// @param inherited whether the displayed value comes from site settings
    void setInherited(boolean inherited);
  }

  /// Three independently editable whole-block coordinates in X, Y, Z order.
  interface CoordinateField {
    /// {@return the Swing editor containing all three axis fields}
    JComponent component();

    /// {@return a snapshot of the accepted axis values, excluding unaccepted drafts}
    Coordinate value();

    /// Exposes an axis for per-axis ranges, validation and state. Installing a commit listener on
    /// the returned field takes over that axis's submissions from the coordinate listener.
    ///
    /// @param index axis index, with 0 for X, 1 for Y and 2 for Z
    /// @return the live editor for that axis
    /// @throws IndexOutOfBoundsException if the index is outside 0 through 2
    NumberField axis(int index);

    /// Installs the listener for submissions forwarded by the axis fields.
    ///
    /// @param listener receives the zero-based axis index and submitted value. Use [#axis(int)] or
    ///   [#setValues(long, long, long)] to publish accepted values
    void onCommit(BiConsumer<Integer, Long> listener);

    /// Replaces the accepted values and drafts without submitting an edit.
    ///
    /// @param x accepted X coordinate in blocks
    /// @param y accepted height in blocks
    /// @param z accepted Z coordinate in blocks
    void setValues(long x, long y, long z);

    /// Sets the disabled reason on all three axes.
    ///
    /// @param reason explanation shown while editing is unavailable, or null to clear it
    void setDisabledReason(@Nullable String reason);

    /// Sets the save state on all three axes.
    ///
    /// @param pending whether a coordinate edit is awaiting a result
    void setPending(boolean pending);
  }

  /// Edits two inclusive corners. Each submission proposes a change to one axis of the accepted
  /// box. An edit that crosses the opposite corner on that axis stays in the field with validation
  /// feedback. Each axis follows the draft and submission lifecycle of [NumberField].
  ///
  /// Only construction and [#setValues(Coordinate, Coordinate)] publish the accepted corners and
  /// dimensions. Call the setter in the callback or after saving. Use [#setPending(boolean)] to
  /// suspend submissions while saving and [#setInvalidMessage(String)] to explain a refusal. A
  /// proposal left unanswered stays a draft.
  interface BoxField {
    /// {@return the Swing editor containing both corners}
    JComponent component();

    /// {@return the accepted lower corner}
    Coordinate minimum();

    /// {@return the accepted upper corner}
    Coordinate maximum();

    /// Installs the listener for valid corner edits.
    ///
    /// @param listener receives the proposed minimum and maximum, in that order
    void onCommit(BiConsumer<Coordinate, Coordinate> listener);

    /// Replaces both accepted corners and their drafts, and clears validation without submitting an
    /// edit. If validation of the supplied corners fails, the current box, drafts and feedback stay
    /// in place.
    ///
    /// @param minimum accepted lower corner on all three axes
    /// @param maximum accepted upper corner, at least as high as the minimum on each axis
    /// @throws NullPointerException if either corner is null
    /// @throws IllegalArgumentException if the minimum exceeds the maximum on any axis
    void setValues(Coordinate minimum, Coordinate maximum);

    /// Makes both corners unavailable while a disabled reason is present, preserving drafts.
    ///
    /// @param reason explanation shown while editing is unavailable, or null to clear it
    void setDisabledReason(@Nullable String reason);

    /// Blocks submissions for both corners while saving, preserving drafts.
    ///
    /// @param pending whether a corner edit is awaiting a result
    void setPending(boolean pending);

    /// {@return the exact inclusive dimensions of the accepted box, in X, Y, Z order}
    ///
    /// Each dimension is the upper coordinate minus the lower coordinate plus one, even when the
    /// result exceeds a signed 64-bit integer.
    String sizeText();

    /// Shows feedback that applies to the box as a whole.
    ///
    /// @param message explanation for the builder, or null or empty to hide it
    void setInvalidMessage(@Nullable String message);
  }

  /// Marks a field as inherited from the site, set here, or mixed across a selection. Numeric
  /// drafts and user choices can change the indicator to [Source#HERE] before the model accepts an
  /// edit. Refresh the source from the model alongside the field's value.
  interface ValueSource {
    /// {@return the separate Swing indicator to place beside the field}
    JComponent component();

    /// {@return the source currently shown, which can reflect a draft}
    Source source();

    /// Refreshes the indicator and the associated field's accessible description or inherited
    /// styling.
    ///
    /// @param source source to display, independent of the field's value
    void setSource(Source source);

    /// Adds site value details to the reset tooltip and its accessible name.
    ///
    /// @param value formatted site value, or null or empty to restore the generic reset label
    void setSiteValueDescription(@Nullable String value);

    /// Controls the reset action while the indicator shows a local override.
    ///
    /// @param enabled whether the builder can request a reset
    void setResetEnabled(boolean enabled);
  }

  /// A short set of mutually exclusive choices and their effects. A user choice is selected before
  /// the callback runs. Use [setValue][#setValue(Object)] to restore the model's choice if needed.
  ///
  /// @param <T> model value associated with each segment
  interface SegmentedChoice<T> {
    /// {@return the Swing control containing the segments and their feedback area}
    JComponent component();

    /// {@return the selected option's value, or null when the selection is unset or mixed}
    @Nullable T value();

    /// Installs the listener for user selections.
    ///
    /// @param listener receives the chosen option's model value
    void onCommit(Consumer<T> listener);

    /// Selects the first matching option and clears mixed or unset state without calling the
    /// listener.
    ///
    /// @param value option value, compared using [java.util.Objects#equals(Object, Object)]
    /// @throws IllegalArgumentException if no option matches
    void setValue(T value);

    /// Clears the visible selection and shows “Not set” without calling the listener.
    void setUnset();

    /// Makes the segments unavailable while a disabled reason is present.
    ///
    /// @param reason explanation for the builder, or null to clear it
    void setDisabledReason(@Nullable String reason);

    /// Shows save progress and prevents committing a choice while pending.
    ///
    /// @param pending whether a selected option is awaiting a save result
    void setPending(boolean pending);

    /// Clears the visible selection or restores the prior choice without calling the listener.
    ///
    /// @param mixed whether the selection contains different values
    void setMixed(boolean mixed);

    /// Changes the visual treatment of the selection independently of its value and editability.
    ///
    /// @param inherited whether the displayed choice comes from site settings
    void setInherited(boolean inherited);
  }

  /// A choice menu whose options describe their effects. Opening the menu and browsing its options
  /// leave the selection in place. A confirmed choice is selected before its callback.
  ///
  /// @param <T> model value associated with each option
  interface DescribedMenu<T> {
    /// {@return the Swing menu and its feedback area}
    JComponent component();

    /// {@return the selected option's value, or null when the selection is unset or mixed}
    @Nullable T value();

    /// Installs the listener for user selections.
    ///
    /// @param listener receives the chosen option's model value
    void onCommit(Consumer<T> listener);

    /// Selects the first matching option and clears mixed or unset state without calling the
    /// listener.
    ///
    /// @param value option value, compared using [java.util.Objects#equals(Object, Object)]
    /// @throws IllegalArgumentException if no option matches
    void setValue(T value);

    /// Clears the visible selection and shows “Not set” without calling the listener.
    void setUnset();

    /// Configures search for the next time the menu opens.
    ///
    /// @param searchable whether to offer search by option label and description
    void setSearchable(boolean searchable);

    /// Makes the menu unavailable while a disabled reason is present and closes any open popup.
    ///
    /// @param reason explanation for the builder, or null to clear it
    void setDisabledReason(@Nullable String reason);

    /// Shows save progress, closes any open popup and prevents further choices while pending.
    ///
    /// @param pending whether a selected option is awaiting a save result
    void setPending(boolean pending);

    /// Clears the visible selection or restores the prior choice without calling the listener.
    ///
    /// @param mixed whether the selection contains different values
    void setMixed(boolean mixed);

    /// Changes the visual treatment of the selection independently of its value and editability.
    ///
    /// @param inherited whether the displayed choice comes from site settings
    void setInherited(boolean inherited);

    /// Shows feedback below the menu for a refused edit.
    ///
    /// @param message explanation for the builder, or null to clear validation
    void setInvalidMessage(@Nullable String message);
  }

  /// A list of named elements with search, removal and viewport picking. A commit contains the
  /// whole proposed list. Call [#setReferences(List)] with the model's accepted list so later edits
  /// start from the correct rows. Use an empty list to remove all rows.
  interface ReferenceList {
    /// {@return the Swing list with add, remove and pick controls}
    JComponent component();

    /// {@return a separate prompt and cancel control, visible only during a pick}
    JComponent pickBanner();

    /// {@return an unmodifiable snapshot of the most recent proposal or supplied list}
    List<Reference> value();

    /// Installs the listener for additions and removals, including accepted viewport picks.
    ///
    /// @param listener receives the unmodifiable proposed list in row order
    void onCommit(Consumer<List<Reference>> listener);

    /// Replaces the listener for pick state requests. Studio manages the viewport registration.
    ///
    /// @param listener non-null callback receiving true for a start and false for an end, including
    ///   changes requested through [#setPicking(boolean)]
    void onPick(Consumer<Boolean> listener);

    /// Replaces the displayed rows without submitting an edit. Missing references remain visible
    /// and the first missing entry provides the validation message.
    ///
    /// @param references current references in row order, copied by the control
    void setReferences(List<Reference> references);

    /// Replaces the search choices. A builder can also enter an unmatched name as a missing
    /// reference.
    ///
    /// @param candidates searchable references, copied by the control
    void setCandidates(List<Reference> candidates);

    /// Overrides the default pick prompt, which Studio may derive from the eligible element kind.
    ///
    /// @param prompt instruction to show during viewport picking
    void setPickPrompt(String prompt);

    /// Sets the viewport eligibility check. Search still uses the candidate list. The predicate can
    /// run repeatedly as the pointer moves, so use current in-memory data and return quickly.
    ///
    /// @param accepts non-null predicate returning true for references the viewport may pick
    void setPickFilter(Predicate<Reference> accepts);

    /// Requests a viewport pick transition. Starting is available only while picking is enabled.
    /// Repeating the current state leaves the existing session in place.
    ///
    /// @param picking true to request a pick, false to end it
    void setPicking(boolean picking);

    /// Submits an addition and ends the pick if the session is active, picking is available and the
    /// reference passes its filter.
    ///
    /// @param reference element selected in the viewport
    void acceptPicked(Reference reference);

    /// Changes the placeholder for a list with no references.
    ///
    /// @param message text to show in place of the empty rows
    void setEmptyMessage(String message);

    /// Shows validation feedback below the list.
    ///
    /// @param message explanation for the builder, or null or empty to hide it
    void setInvalidMessage(@Nullable String message);

    /// Makes add, remove and pick controls unavailable while a reason is present. Closes any open
    /// search popup and ends an active pick.
    ///
    /// @param reason explanation for the builder, or null to clear it
    void setDisabledReason(@Nullable String reason);

    /// Makes viewport picking unavailable independently of adding and removing references. Ends an
    /// active pick when given a reason.
    ///
    /// @param reason explanation for the builder, or null to clear it
    void setPickDisabledReason(@Nullable String reason);

    /// Shows save progress and blocks edits while pending. Closes any open search popup and ends an
    /// active pick.
    ///
    /// @param pending whether a proposed list is awaiting a save result
    void setPending(boolean pending);
  }

  /// An aligned form row with an optional meta value and message.
  interface FormRow {
    /// {@return the Swing row containing the label and field}
    JComponent component();

    /// Replaces the component beside the field's label. For numeric rows this replaces the default
    /// range display.
    ///
    /// @param component annotation or source indicator to mount, or null to clear the slot
    void setMeta(@Nullable JComponent component);

    /// Shows a message below the field. For numeric rows, subsequent field feedback can replace it.
    ///
    /// @param message text to show, or null or empty to hide it
    void setMessage(@Nullable String message);
  }

  /// A viewport pick supplied by a reference list to the host. Studio ends the pick on acceptance
  /// or cancellation and closes its registration when the owning context closes. The predicate and
  /// callbacks run on the EDT.
  ///
  /// @param prompt instruction shown during the pick
  /// @param accepts eligibility check for each candidate, which can run repeatedly during hover
  /// @param picked receives the eligible reference confirmed by the builder
  /// @param cancelled signals that the pick ended without a confirmed reference
  record PickRequest(
      String prompt,
      Predicate<Reference> accepts,
      Consumer<Reference> picked,
      Runnable cancelled) {}

  /// Origin shown next to a field by [ValueSource].
  enum Source {
    /// The field displays an inherited site value.
    SITE,
    /// The field displays a local value or is being edited locally.
    HERE,
    /// The selection spans more than one value source.
    MIXED
  }

  /// An immutable three-axis whole-block position.
  ///
  /// @param x position along the X axis
  /// @param y height along the Y axis
  /// @param z position along the Z axis
  record Coordinate(long x, long y, long z) {}

  /// A labeled choice and the effect shown with it.
  ///
  /// @param <T> model value type used to match selections
  /// @param value value reported when the choice is selected
  /// @param label visible name of the choice
  /// @param description effect shown alongside the choice and included in menu search
  record Option<T>(T value, String label, String description) {}

  /// A named element shown in a reference list.
  ///
  /// @param name element name as stored by the model, also shown in the list and search
  /// @param kind element kind used to describe and filter candidates, or empty if unknown
  /// @param description context shown in search results, or empty if unavailable
  /// @param missing whether the name fails to resolve in the site and needs repair
  record Reference(String name, String kind, String description, boolean missing) {}
}
