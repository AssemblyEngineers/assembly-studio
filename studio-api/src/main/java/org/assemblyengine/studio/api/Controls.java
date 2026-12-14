package org.assemblyengine.studio.api;

import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.LongConsumer;
import java.util.function.Predicate;
import javax.swing.JComponent;

/// The shared, theme-aware Inspector control kit. Create and update controls on the EDT; each
/// control returns the Swing component to place in a pane or contribution.
public interface Controls {
  NumberField number(String name, long value, String unit);

  RatioField ratio(String name, String value, String unit);

  CoordinateField coordinate(String name, long x, long y, long z);

  BoxField box(String name, Coordinate minimum, Coordinate maximum);

  ValueSource valueSource(JComponent field, Source source, Runnable reset);

  <T> SegmentedChoice<T> segmented(String name, List<Option<T>> options, T value);

  <T> DescribedMenu<T> menu(String name, List<Option<T>> options, T value);

  ReferenceList referenceList(String name);

  FormRow row(String label, JComponent field);

  /// A whole-number editor. Null range and disabled messages clear those states.
  interface NumberField {
    JComponent component();

    long value();

    void onCommit(LongConsumer listener);

    void setValue(long value);

    void setUnset();

    void setRange(long minimum, long maximum);

    void setRange(Contributions.LevelRange range);

    void clearRange();

    String rangeText();

    void setInvalidMessage(String message);

    String invalidMessage();

    void setDisabledReason(String reason);

    String disabledReason();

    void setPending(boolean pending);

    boolean pending();

    void setMixed(boolean mixed);

    void setInherited(boolean inherited);
  }

  /// A numeric editor using the Engine's exact-number spelling for a rise/run value.
  interface RatioField {
    JComponent component();

    String value();

    void onCommit(Consumer<String> listener);

    void setValue(String value);

    void setUnset();

    void setRange(String minimum, String maximum);

    void clearRange();

    String rangeText();

    void setInvalidMessage(String message);

    String invalidMessage();

    void setDisabledReason(String reason);

    String disabledReason();

    void setPending(boolean pending);

    boolean pending();

    void setMixed(boolean mixed);

    void setInherited(boolean inherited);
  }

  /// Three independently editable whole-block coordinates in X, Y, Z order.
  interface CoordinateField {
    JComponent component();

    Coordinate value();

    NumberField axis(int index);

    void onCommit(BiConsumer<Integer, Long> listener);

    void setValues(long x, long y, long z);

    void setDisabledReason(String reason);

    void setPending(boolean pending);
  }

  /// A pair of coordinates whose maximum cannot be below its minimum on any axis.
  interface BoxField {
    JComponent component();

    Coordinate minimum();

    Coordinate maximum();

    void onCommit(BiConsumer<Coordinate, Coordinate> listener);

    void setValues(Coordinate minimum, Coordinate maximum);

    void setDisabledReason(String reason);

    void setPending(boolean pending);

    String sizeText();

    void setInvalidMessage(String message);
  }

  /// Marks a field as inherited from the site, set here, or mixed across a selection.
  interface ValueSource {
    JComponent component();

    Source source();

    void setSource(Source source);

    void setSiteValueDescription(String value);

    void setResetEnabled(boolean enabled);
  }

  /// A short set of mutually exclusive choices and their effects.
  interface SegmentedChoice<T> {
    JComponent component();

    T value();

    void onCommit(Consumer<T> listener);

    void setValue(T value);

    void setUnset();

    void setDisabledReason(String reason);

    void setPending(boolean pending);

    void setMixed(boolean mixed);

    void setInherited(boolean inherited);
  }

  /// A choice menu whose options describe their effects.
  interface DescribedMenu<T> {
    JComponent component();

    T value();

    void onCommit(Consumer<T> listener);

    void setValue(T value);

    void setUnset();

    void setSearchable(boolean searchable);

    void setDisabledReason(String reason);

    void setPending(boolean pending);

    void setMixed(boolean mixed);

    void setInherited(boolean inherited);

    void setInvalidMessage(String message);
  }

  /// A list of named elements, with search, removal and optional view picking.
  interface ReferenceList {
    JComponent component();

    JComponent pickBanner();

    List<Reference> value();

    void onCommit(Consumer<List<Reference>> listener);

    void onPick(Consumer<Boolean> listener);

    void setReferences(List<Reference> references);

    void setCandidates(List<Reference> candidates);

    void setPickPrompt(String prompt);

    void setPickFilter(Predicate<Reference> accepts);

    void setPicking(boolean picking);

    void acceptPicked(Reference reference);

    void setEmptyMessage(String message);

    void setInvalidMessage(String message);

    void setDisabledReason(String reason);

    void setPickDisabledReason(String reason);

    void setPending(boolean pending);
  }

  /// An aligned form row with an optional meta value and message.
  interface FormRow {
    JComponent component();

    void setMeta(JComponent component);

    void setMessage(String message);
  }

  /// A host viewport pick requested by a reference list. Studio closes the registration when the
  /// pick is accepted, cancelled or its owning control closes.
  record PickRequest(
      String prompt,
      Predicate<Reference> accepts,
      Consumer<Reference> picked,
      Runnable cancelled) {}

  enum Source {
    SITE,
    HERE,
    MIXED
  }

  /// An immutable three-axis whole-block position.
  record Coordinate(long x, long y, long z) {}

  /// A labeled choice and the effect shown with it.
  record Option<T>(T value, String label, String description) {}

  /// A named element shown in a reference list.
  record Reference(String name, String kind, String description, boolean missing) {}
}
