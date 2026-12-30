package org.assemblyengine.studio.extensions;

import java.awt.event.HierarchyEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongConsumer;
import java.util.function.Predicate;
import javax.swing.JComponent;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import org.assemblyengine.studio.api.Contributions.InspectorSection;
import org.assemblyengine.studio.api.Controls;
import org.assemblyengine.studio.api.Registration;
import org.jspecify.annotations.Nullable;

/// Adapts the public extension control interfaces to Studio's shared Inspector kit.
final class ExtensionControls implements Controls {
  private static final String DEFAULT_PICK_PROMPT = "Pick an element.";
  private final Runnable requireActiveEdt;
  private final BooleanSupplier active;
  private final String componentId;
  private final Function<Controls.PickRequest, Registration> picker;
  // Runs after a field of the module's is changed or committed, so an open question checks again.
  private final Runnable changed;
  private final List<ReferenceControl> referenceControls = new ArrayList<>();
  private boolean disposed;

  ExtensionControls(
      Runnable requireActiveEdt,
      BooleanSupplier active,
      String componentId,
      Function<Controls.PickRequest, Registration> picker,
      Runnable changed) {
    this.requireActiveEdt = Objects.requireNonNull(requireActiveEdt);
    this.active = Objects.requireNonNull(active);
    this.componentId = Objects.requireNonNull(componentId);
    this.picker = Objects.requireNonNull(picker);
    this.changed = Objects.requireNonNull(changed);
  }

  @Override
  public Controls.NumberField number(String name, long value, @Nullable String unit) {
    check();
    return new WholeNumber(new org.assemblyengine.studio.ui.kit.NumberField(name, value, unit));
  }

  @Override
  public Controls.RatioField ratio(String name, String value, @Nullable String unit) {
    check();
    return new RatioNumber(org.assemblyengine.studio.ui.kit.NumberField.ratio(name, value, unit));
  }

  @Override
  public Controls.CoordinateField coordinate(String name, long x, long y, long z) {
    check();
    return new Coordinates(new org.assemblyengine.studio.ui.kit.CoordinateField(name, x, y, z));
  }

  @Override
  public Controls.BoxField box(
      String name, Controls.Coordinate minimum, Controls.Coordinate maximum) {
    check();
    return new Box(name, minimum, maximum);
  }

  @Override
  public Controls.ValueSource valueSource(
      JComponent field, Controls.Source source, Runnable reset) {
    check();
    var control =
        new org.assemblyengine.studio.ui.kit.ValueSource(
            Objects.requireNonNull(field),
            org.assemblyengine.studio.ui.kit.ValueSource.Source.valueOf(
                Objects.requireNonNull(source).name()),
            then(guarded("reset to site value", Objects.requireNonNull(reset))));
    return new SourceMarker(control);
  }

  @Override
  public <T> Controls.SegmentedChoice<T> segmented(
      String name, List<Controls.Option<T>> options, T value) {
    check();
    var kitOptions =
        options.stream()
            .map(option ->
                new org.assemblyengine.studio.ui.kit.SegmentedChoice.Option<>(
                    option.value(), option.label(), option.description()))
            .toList();
    return new Segmented<>(
        new org.assemblyengine.studio.ui.kit.SegmentedChoice<>(name, kitOptions, value));
  }

  @Override
  public <T> Controls.DescribedMenu<T> menu(
      String name, List<Controls.Option<T>> options, T value) {
    check();
    var kitOptions =
        options.stream()
            .map(option ->
                new org.assemblyengine.studio.ui.kit.DescribedMenu.Option<>(
                    option.value(), option.label(), option.description()))
            .toList();
    return new Menu<>(
        new org.assemblyengine.studio.ui.kit.DescribedMenu<>(name, kitOptions, value));
  }

  @Override
  public Controls.ReferenceList referenceList(String name) {
    check();
    var control = new ReferenceControl(name);
    referenceControls.add(control);
    return control;
  }

  @Override
  public Controls.TextField text(String name, String value) {
    check();
    return new Line(new org.assemblyengine.studio.ui.kit.TextField(name, value));
  }

  @Override
  public Controls.FormRow row(String label, JComponent field) {
    check();
    return new Row(new org.assemblyengine.studio.ui.kit.FormRow(label, field));
  }

  void close() {
    if (disposed) return;
    disposed = true;
    for (var control : referenceControls) control.field.setPicking(false);
    referenceControls.clear();
  }

  private void check() {
    if (disposed || !active.getAsBoolean())
      throw new IllegalStateException("The extension is closed.");
    requireActiveEdt.run();
  }

  private boolean isActive() {
    return !disposed && active.getAsBoolean();
  }

  private Runnable guarded(String name, Runnable callback) {
    return () -> {
      if (!isActive()) return;
      check();
      ExtensionCalls.run(componentId, name, callback);
    };
  }

  private <T> Consumer<T> guarded(String name, Consumer<T> callback) {
    return value -> {
      if (!isActive()) return;
      check();
      ExtensionCalls.run(componentId, name, () -> callback.accept(value));
    };
  }

  private LongConsumer guardedLong(String name, LongConsumer callback) {
    return value -> {
      if (!isActive()) return;
      check();
      ExtensionCalls.run(componentId, name, () -> callback.accept(value));
    };
  }

  private <T, U> BiConsumer<T, U> guardedPair(String name, BiConsumer<T, U> callback) {
    return (first, second) -> {
      if (!isActive()) return;
      check();
      ExtensionCalls.run(componentId, name, () -> callback.accept(first, second));
    };
  }

  private Runnable then(Runnable commit) {
    return () -> {
      commit.run();
      changed();
    };
  }

  private <T> Consumer<T> then(Consumer<T> commit) {
    return value -> {
      commit.accept(value);
      changed();
    };
  }

  private <T, U> BiConsumer<T, U> then(BiConsumer<T, U> commit) {
    return (first, second) -> {
      commit.accept(first, second);
      changed();
    };
  }

  private void changed() {
    if (isActive()) changed.run();
  }

  // A field's message can be set at any time, by the field or by the module.
  private void watchMessage(org.assemblyengine.studio.ui.kit.Refusable field) {
    ((JComponent) field)
        .addPropertyChangeListener(
            "kit.invalidMessage",
            event -> {
              // Swing also reports a message cleared where there was none.
              if (!Objects.equals(event.getOldValue(), event.getNewValue())) changed();
            });
  }

  // Every change of what a field shows, typed or set, before and without a commit.
  private void watch(javax.swing.text.JTextComponent input) {
    input
        .getDocument()
        .addDocumentListener(
            new DocumentListener() {
              @Override
              public void insertUpdate(DocumentEvent event) {
                changed();
              }

              @Override
              public void removeUpdate(DocumentEvent event) {
                changed();
              }

              @Override
              public void changedUpdate(DocumentEvent event) {
                changed();
              }
            });
  }

  private <T> List<T> snapshot(List<T> values) {
    return List.copyOf(Objects.requireNonNull(values));
  }

  private static org.assemblyengine.studio.ui.kit.BoxField.Point toKit(Controls.Coordinate point) {
    Objects.requireNonNull(point);
    return new org.assemblyengine.studio.ui.kit.BoxField.Point(point.x(), point.y(), point.z());
  }

  private static Controls.Coordinate fromKit(
      org.assemblyengine.studio.ui.kit.BoxField.Point point) {
    return new Controls.Coordinate(point.x(), point.y(), point.z());
  }

  private static org.assemblyengine.studio.ui.kit.ReferenceList.Reference toKit(
      Controls.Reference reference) {
    return new org.assemblyengine.studio.ui.kit.ReferenceList.Reference(
        reference.name(), reference.kind(), reference.description(), reference.missing());
  }

  private static Controls.Reference fromKit(
      org.assemblyengine.studio.ui.kit.ReferenceList.Reference reference) {
    return new Controls.Reference(
        reference.name(), reference.kind(), reference.description(), reference.missing());
  }

  private static <T> List<org.assemblyengine.studio.ui.kit.ReferenceList.Reference> toKitReferences(
      List<Controls.Reference> references) {
    return references.stream().map(ExtensionControls::toKit).toList();
  }

  private static List<Controls.Reference> fromKitReferences(
      List<org.assemblyengine.studio.ui.kit.ReferenceList.Reference> references) {
    return references.stream().map(ExtensionControls::fromKit).toList();
  }

  private abstract class NumericState {
    final org.assemblyengine.studio.ui.kit.NumberField field;

    NumericState(org.assemblyengine.studio.ui.kit.NumberField field) {
      this.field = field;
      watch(field.input());
      watchMessage(field);
    }

    public JComponent component() {
      check();
      return field;
    }

    public void setUnset() {
      check();
      field.setUnset();
    }

    public void setInvalidMessage(String message) {
      check();
      field.setInvalidMessage(message);
    }

    public @Nullable String invalidMessage() {
      check();
      return field.invalidMessage();
    }

    public void setDisabledReason(String reason) {
      check();
      field.setDisabledReason(reason);
    }

    public @Nullable String disabledReason() {
      check();
      return field.disabledReason();
    }

    public void setPending(boolean pending) {
      check();
      field.setPending(pending);
    }

    public boolean pending() {
      check();
      return field.isPending();
    }

    public void setMixed(boolean mixed) {
      check();
      field.setMixed(mixed);
    }

    public void setInherited(boolean inherited) {
      check();
      field.setInherited(inherited);
    }

    public String rangeText() {
      check();
      return field.rangeText();
    }

    public void clearRange() {
      check();
      field.clearRange();
    }
  }

  private final class WholeNumber extends NumericState implements Controls.NumberField {
    WholeNumber(org.assemblyengine.studio.ui.kit.NumberField field) {
      super(field);
    }

    @Override
    public long value() {
      check();
      return field.value();
    }

    @Override
    public void onCommit(LongConsumer listener) {
      check();
      var commit = guardedLong("number field commit", Objects.requireNonNull(listener));
      field.onCommit(value -> {
        commit.accept(value);
        changed();
      });
    }

    @Override
    public void setValue(long value) {
      check();
      field.setValue(value);
    }

    @Override
    public void setRange(long minimum, long maximum) {
      check();
      field.setRange(minimum, maximum);
    }

    @Override
    public void setRange(org.assemblyengine.studio.api.Contributions.LevelRange range) {
      check();
      Objects.requireNonNull(range);
      field.setRange(range.lowest(), range.highest());
    }
  }

  private final class RatioNumber extends NumericState implements Controls.RatioField {
    RatioNumber(org.assemblyengine.studio.ui.kit.NumberField field) {
      super(field);
    }

    @Override
    public String value() {
      check();
      // Only a field made for whole numbers has no ratio.
      return Objects.requireNonNull(field.ratioValue());
    }

    @Override
    public void onCommit(Consumer<String> listener) {
      check();
      field.onRatioCommit(then(guarded("ratio field commit", Objects.requireNonNull(listener))));
    }

    @Override
    public void setValue(String value) {
      check();
      field.setRatio(value);
    }

    @Override
    public void setRange(String minimum, String maximum) {
      check();
      field.setRatioRange(minimum, maximum);
    }
  }

  private final class Coordinates implements Controls.CoordinateField {
    private final org.assemblyengine.studio.ui.kit.CoordinateField field;
    private final WholeNumber[] axes = new WholeNumber[3];

    Coordinates(org.assemblyengine.studio.ui.kit.CoordinateField field) {
      this.field = field;
      for (int i = 0; i < axes.length; i++) axes[i] = new WholeNumber(field.axis(i));
    }

    @Override
    public JComponent component() {
      check();
      return field;
    }

    @Override
    public Controls.Coordinate value() {
      check();
      return new Controls.Coordinate(axes[0].value(), axes[1].value(), axes[2].value());
    }

    @Override
    public Controls.NumberField axis(int index) {
      check();
      return axes[index];
    }

    @Override
    public void onCommit(BiConsumer<Integer, Long> listener) {
      check();
      field.onCommit(
          then(guardedPair("coordinate field commit", Objects.requireNonNull(listener))));
    }

    @Override
    public void setValues(long x, long y, long z) {
      check();
      field.setValues(x, y, z);
    }

    @Override
    public void setDisabledReason(@Nullable String reason) {
      check();
      field.setDisabledReason(reason);
    }

    @Override
    public void setPending(boolean pending) {
      check();
      field.setPending(pending);
    }
  }

  private final class Box implements Controls.BoxField {
    private final org.assemblyengine.studio.ui.kit.BoxField field;

    Box(String name, Controls.Coordinate minimum, Controls.Coordinate maximum) {
      field = new org.assemblyengine.studio.ui.kit.BoxField(name, toKit(minimum), toKit(maximum));
      watchMessage(field);
      for (var corner : List.of(field.minimum(), field.maximum()))
        for (int axis = 0; axis < 3; axis++) {
          watch(corner.axis(axis).input());
          watchMessage(corner.axis(axis));
        }
    }

    @Override
    public JComponent component() {
      check();
      return field;
    }

    @Override
    public Controls.Coordinate minimum() {
      check();
      return fromKit(field.minimumValue());
    }

    @Override
    public Controls.Coordinate maximum() {
      check();
      return fromKit(field.maximumValue());
    }

    @Override
    public void onCommit(BiConsumer<Controls.Coordinate, Controls.Coordinate> listener) {
      check();
      var commit = then(guardedPair("box field commit", Objects.requireNonNull(listener)));
      field.onCommit((low, high) -> commit.accept(fromKit(low), fromKit(high)));
    }

    @Override
    public void setValues(Controls.Coordinate minimum, Controls.Coordinate maximum) {
      check();
      field.setValues(toKit(minimum), toKit(maximum));
    }

    @Override
    public void setDisabledReason(@Nullable String reason) {
      check();
      field.setDisabledReason(reason);
    }

    @Override
    public void setPending(boolean pending) {
      check();
      field.setPending(pending);
    }

    @Override
    public String sizeText() {
      check();
      return field.sizeText();
    }

    @Override
    public void setInvalidMessage(@Nullable String message) {
      check();
      field.setInvalidMessage(message);
    }
  }

  private final class SourceMarker implements Controls.ValueSource {
    private final org.assemblyengine.studio.ui.kit.ValueSource field;

    SourceMarker(org.assemblyengine.studio.ui.kit.ValueSource field) {
      this.field = field;
    }

    @Override
    public JComponent component() {
      check();
      return field;
    }

    @Override
    public Controls.Source source() {
      check();
      return Controls.Source.valueOf(field.source().name());
    }

    @Override
    public void setSource(Controls.Source source) {
      check();
      field.setSource(
          org.assemblyengine.studio.ui.kit.ValueSource.Source.valueOf(
              Objects.requireNonNull(source).name()));
    }

    @Override
    public void setSiteValueDescription(@Nullable String value) {
      check();
      field.setSiteValueDescription(value);
    }

    @Override
    public void setResetEnabled(boolean enabled) {
      check();
      field.setResetEnabled(enabled);
    }
  }

  private final class Segmented<T> implements Controls.SegmentedChoice<T> {
    private final org.assemblyengine.studio.ui.kit.SegmentedChoice<T> field;

    Segmented(org.assemblyengine.studio.ui.kit.SegmentedChoice<T> field) {
      this.field = field;
      field.onCommit(value -> changed());
    }

    @Override
    public JComponent component() {
      check();
      return field;
    }

    @Override
    public @Nullable T value() {
      check();
      return field.value();
    }

    @Override
    public void onCommit(Consumer<T> listener) {
      check();
      field.onCommit(then(guarded("segmented choice commit", Objects.requireNonNull(listener))));
    }

    @Override
    public void setValue(T value) {
      check();
      field.setValue(value);
    }

    @Override
    public void setUnset() {
      check();
      field.setUnset();
    }

    @Override
    public void setDisabledReason(@Nullable String reason) {
      check();
      field.setDisabledReason(reason);
    }

    @Override
    public void setPending(boolean pending) {
      check();
      field.setPending(pending);
    }

    @Override
    public void setMixed(boolean mixed) {
      check();
      field.setMixed(mixed);
    }

    @Override
    public void setInherited(boolean inherited) {
      check();
      field.setInherited(inherited);
    }
  }

  private final class Menu<T> implements Controls.DescribedMenu<T> {
    private final org.assemblyengine.studio.ui.kit.DescribedMenu<T> field;

    Menu(org.assemblyengine.studio.ui.kit.DescribedMenu<T> field) {
      this.field = field;
      field.onCommit(value -> changed());
      watchMessage(field);
    }

    @Override
    public JComponent component() {
      check();
      return field;
    }

    @Override
    public @Nullable T value() {
      check();
      Object selected = field.combo().getSelectedItem();
      if (!(selected instanceof org.assemblyengine.studio.ui.kit.DescribedMenu.Option<?> option))
        return null;
      @SuppressWarnings("unchecked")
      @Nullable T value = (T) option.value();
      return value;
    }

    // The kit reports null only for an option that the module itself gave a null value.
    @SuppressWarnings("NullAway")
    @Override
    public void onCommit(Consumer<T> listener) {
      check();
      field.onCommit(then(guarded("described menu commit", Objects.requireNonNull(listener))));
    }

    @Override
    public void setValue(T value) {
      check();
      field.setValue(value);
    }

    @Override
    public void setUnset() {
      check();
      field.setUnset();
    }

    @Override
    public void setSearchable(boolean searchable) {
      check();
      field.setSearchable(searchable);
    }

    @Override
    public void setDisabledReason(@Nullable String reason) {
      check();
      field.setDisabledReason(reason);
    }

    @Override
    public void setPending(boolean pending) {
      check();
      field.setPending(pending);
    }

    @Override
    public void setMixed(boolean mixed) {
      check();
      field.setMixed(mixed);
    }

    @Override
    public void setInherited(boolean inherited) {
      check();
      field.setInherited(inherited);
    }

    @Override
    public void setInvalidMessage(@Nullable String message) {
      check();
      field.setInvalidMessage(message);
    }
  }

  private final class ReferenceControl implements Controls.ReferenceList {
    private final org.assemblyengine.studio.ui.kit.ReferenceList field;
    private List<Controls.Reference> value = List.of();
    private List<Controls.Reference> candidates = List.of();
    private Consumer<List<Controls.Reference>> commit = ignored -> {};
    private Consumer<Boolean> pickListener = ignored -> {};
    private Predicate<Controls.Reference> accepts = ignored -> true;
    private String prompt = DEFAULT_PICK_PROMPT;
    private boolean customPrompt;
    private boolean wasMountedInInspector;
    private @Nullable ViewPick viewPick;

    ReferenceControl(String name) {
      field = new org.assemblyengine.studio.ui.kit.ReferenceList(name);
      field.onCommit(this::commit);
      field.onPick(this::pickChanged);
      watchMessage(field);
      field.addHierarchyListener(this::inspectorMountChanged);
    }

    @Override
    public JComponent component() {
      check();
      return field;
    }

    @Override
    public JComponent pickBanner() {
      check();
      return field.pickBanner();
    }

    @Override
    public List<Controls.Reference> value() {
      check();
      return value;
    }

    @Override
    public void onCommit(Consumer<List<Controls.Reference>> listener) {
      check();
      commit = guarded("reference list commit", Objects.requireNonNull(listener));
    }

    @Override
    public void onPick(Consumer<Boolean> listener) {
      check();
      pickListener = guarded("reference list pick", Objects.requireNonNull(listener));
    }

    @Override
    public void setReferences(List<Controls.Reference> references) {
      check();
      value = snapshot(references);
      field.setReferences(toKitReferences(value));
    }

    public void setCandidates(List<Controls.Reference> candidates) {
      check();
      this.candidates = snapshot(candidates);
      field.setCandidates(toKitReferences(this.candidates));
    }

    @Override
    public void setPickPrompt(String prompt) {
      check();
      customPrompt = true;
      this.prompt = Objects.requireNonNull(prompt);
      field.setPickPrompt(prompt);
    }

    @Override
    public void setPickFilter(Predicate<Controls.Reference> accepts) {
      check();
      this.accepts = Objects.requireNonNull(accepts);
    }

    @Override
    public void setPicking(boolean picking) {
      check();
      field.setPicking(picking);
    }

    @Override
    public void acceptPicked(Controls.Reference reference) {
      check();
      Objects.requireNonNull(reference);
      if (viewPick != null) viewPick.picked(reference);
    }

    @Override
    public void setEmptyMessage(String message) {
      check();
      field.setEmptyMessage(message);
    }

    @Override
    public void setInvalidMessage(@Nullable String message) {
      check();
      field.setInvalidMessage(message);
    }

    @Override
    public void setDisabledReason(@Nullable String reason) {
      check();
      field.setDisabledReason(reason);
    }

    @Override
    public void setPickDisabledReason(@Nullable String reason) {
      check();
      field.setPickDisabledReason(reason);
    }

    @Override
    public void setPending(boolean pending) {
      check();
      field.setPending(pending);
    }

    private void commit(List<org.assemblyengine.studio.ui.kit.ReferenceList.Reference> next) {
      value = fromKitReferences(next);
      commit.accept(value);
      changed();
    }

    private void pickChanged(boolean active) {
      if (active) startPick();
      else closePick();
    }

    private void inspectorMountChanged(HierarchyEvent event) {
      if ((event.getChangeFlags() & HierarchyEvent.PARENT_CHANGED) == 0) return;
      if (mountedInInspector()) wasMountedInInspector = true;
      else if (wasMountedInInspector) field.setPicking(false);
    }

    private boolean mountedInInspector() {
      for (var parent = field.getParent(); parent != null; parent = parent.getParent())
        if (parent instanceof JComponent component
            && Boolean.TRUE.equals(component.getClientProperty(InspectorSection.class))) {
          return true;
        }
      return false;
    }

    private boolean canPickInView() {
      // A contributed field may outlive its mount. It can pick again once Studio remounts it.
      return isActive() && (!wasMountedInInspector || mountedInInspector());
    }

    private String pickPrompt() {
      if (customPrompt) return prompt;
      var references = candidates.isEmpty() ? value : candidates;
      String kind = null;
      for (var reference : references) {
        if (!accepts.test(reference)) continue;
        String next = reference.kind().strip();
        if (next.isEmpty()) continue;
        if (kind != null && !kind.equalsIgnoreCase(next)) return DEFAULT_PICK_PROMPT;
        kind = next;
      }
      if (kind == null) return DEFAULT_PICK_PROMPT;
      String noun = kind.toLowerCase(java.util.Locale.ROOT);
      boolean vowel = "aeiou".indexOf(noun.charAt(0)) >= 0;
      return "Pick " + (vowel ? "an " : "a ") + noun + ".";
    }

    private void startPick() {
      if (!canPickInView()) {
        field.setPicking(false);
        return;
      }
      var session = new ViewPick();
      viewPick = session;
      String lead = pickPrompt();
      if (!session.current()) return;
      field.setPickPrompt(lead);
      var request =
          new Controls.PickRequest(lead, session::accepts, session::picked, session::cancel);
      Registration registration;
      try {
        registration = Objects.requireNonNull(picker.apply(request));
      } catch (RuntimeException | LinkageError failure) {
        if (session.current()) field.setPicking(false);
        ExtensionCalls.report(componentId, "reference list view picker", failure);
        return;
      }
      if (session.current()) {
        session.registration = registration;
        session.announceStart();
      } else registration.close();
    }

    private void closePick() {
      // A registration can report cancellation during close. Its callbacks must already be stale.
      var previous = viewPick;
      viewPick = null;
      if (previous == null) return;
      if (previous.registration != null) previous.registration.close();
      if (previous.announced) pickListener.accept(false);
    }

    private final class ViewPick {
      private @Nullable Registration registration;
      private boolean announced;

      boolean current() {
        return viewPick == this && canPickInView();
      }

      private boolean canDeliver() {
        return current() && field.canAcceptPick();
      }

      boolean accepts(Controls.Reference reference) {
        return canDeliver() && accepts.test(reference) && canDeliver();
      }

      void picked(Controls.Reference reference) {
        if (!canDeliver()) return;
        announceStart();
        if (accepts(reference)) field.acceptPicked(toKit(reference));
      }

      void cancel() {
        if (!current()) return;
        announceStart();
        if (current()) field.setPicking(false);
      }

      void announceStart() {
        // A host can complete the pick before it returns the registration.
        if (announced) return;
        announced = true;
        pickListener.accept(true);
      }
    }
  }

  private final class Line implements Controls.TextField {
    private final org.assemblyengine.studio.ui.kit.TextField field;

    Line(org.assemblyengine.studio.ui.kit.TextField field) {
      this.field = field;
      watch(field.input());
      watchMessage(field);
      field.onCommit(text -> changed());
    }

    @Override
    public JComponent component() {
      check();
      return field;
    }

    @Override
    public String value() {
      check();
      return field.value();
    }

    @Override
    public void onCommit(Consumer<String> listener) {
      check();
      field.onCommit(then(guarded("text field commit", Objects.requireNonNull(listener))));
    }

    @Override
    public void setValue(String value) {
      check();
      field.setValue(value);
    }

    @Override
    public void setInvalidMessage(@Nullable String message) {
      check();
      field.setInvalidMessage(message);
    }

    @Override
    public @Nullable String invalidMessage() {
      check();
      return field.invalidMessage();
    }

    @Override
    public void setDisabledReason(@Nullable String reason) {
      check();
      field.setDisabledReason(reason);
    }

    @Override
    public @Nullable String disabledReason() {
      check();
      return field.disabledReason();
    }
  }

  private final class Row implements Controls.FormRow {
    private final org.assemblyengine.studio.ui.kit.FormRow field;

    Row(org.assemblyengine.studio.ui.kit.FormRow field) {
      this.field = field;
    }

    @Override
    public JComponent component() {
      check();
      return field;
    }

    @Override
    public void setMeta(@Nullable JComponent component) {
      check();
      field.setMeta(component);
    }

    @Override
    public void setMessage(@Nullable String message) {
      check();
      field.setMessage(message);
    }
  }
}
