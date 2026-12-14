package org.assemblyengine.studio.testkit;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongConsumer;
import java.util.function.Predicate;
import javax.swing.ButtonGroup;
import javax.swing.DefaultComboBoxModel;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.JToggleButton;
import org.assemblyengine.studio.api.Controls;
import org.assemblyengine.studio.api.Registration;

/// A small Swing-backed implementation for extensions tested without the Studio application.
final class FakeControls implements Controls {
  private final Runnable requireUi;
  private final Function<Controls.PickRequest, Registration> picker;

  FakeControls(Runnable requireUi, Function<Controls.PickRequest, Registration> picker) {
    this.requireUi = Objects.requireNonNull(requireUi);
    this.picker = Objects.requireNonNull(picker);
  }

  @Override
  public Controls.NumberField number(String name, long value, String unit) {
    requireUi.run();
    return new WholeNumber(name, value, unit);
  }

  @Override
  public Controls.RatioField ratio(String name, String value, String unit) {
    requireUi.run();
    return new RatioNumber(name, value, unit);
  }

  @Override
  public Controls.CoordinateField coordinate(String name, long x, long y, long z) {
    requireUi.run();
    return new Coordinates(name, x, y, z);
  }

  @Override
  public Controls.BoxField box(
      String name, Controls.Coordinate minimum, Controls.Coordinate maximum) {
    requireUi.run();
    return new Box(name, minimum, maximum);
  }

  @Override
  public Controls.ValueSource valueSource(
      JComponent field, Controls.Source source, Runnable reset) {
    requireUi.run();
    return new SourceMarker(field, source, reset);
  }

  @Override
  public <T> Controls.SegmentedChoice<T> segmented(
      String name, List<Controls.Option<T>> options, T value) {
    requireUi.run();
    return new Segmented<>(name, options, value);
  }

  @Override
  public <T> Controls.DescribedMenu<T> menu(
      String name, List<Controls.Option<T>> options, T value) {
    requireUi.run();
    return new Menu<>(name, options, value);
  }

  @Override
  public Controls.ReferenceList referenceList(String name) {
    requireUi.run();
    return new ReferenceControl(name);
  }

  @Override
  public Controls.FormRow row(String label, JComponent field) {
    requireUi.run();
    return new Row(label, field);
  }

  private abstract class NumericState {
    final JTextField input;
    private String invalid;
    private String disabled;
    private String rangeText = "";
    private boolean pending;
    private boolean mixed;
    private boolean inherited;

    NumericState(String name, String unit) {
      input = new JTextField();
      input.getAccessibleContext().setAccessibleName(name);
      if (unit != null && !unit.isEmpty()) input.setToolTipText(unit);
    }

    public JComponent component() {
      check();
      return input;
    }

    public void setUnset() {
      check();
      mixed = false;
      input.setText("");
      input.putClientProperty("JTextField.placeholderText", "Not set");
    }

    public void setInvalidMessage(String message) {
      check();
      invalid = message;
      input.putClientProperty("JComponent.outline", message == null ? null : "error");
      input.getAccessibleContext().setAccessibleDescription(message);
    }

    public String invalidMessage() {
      check();
      return invalid;
    }

    public void setDisabledReason(String reason) {
      check();
      disabled = reason;
      input.setEnabled(reason == null);
      input.setToolTipText(reason);
    }

    public String disabledReason() {
      check();
      return disabled;
    }

    public void setPending(boolean pending) {
      check();
      this.pending = pending;
      input.setEditable(!pending);
    }

    public boolean pending() {
      check();
      return pending;
    }

    public void setMixed(boolean mixed) {
      check();
      this.mixed = mixed;
      input.putClientProperty("JTextField.placeholderText", mixed ? "Mixed" : null);
      if (mixed) input.setText("");
    }

    public void setInherited(boolean inherited) {
      check();
      this.inherited = inherited;
      input.putClientProperty("kit.inherited", inherited);
    }

    public void setRangeText(String value) {
      rangeText = value;
    }

    public String rangeText() {
      check();
      return rangeText;
    }

    public void clearRange() {
      check();
      rangeText = "";
    }

    void check() {
      requireUi.run();
    }

    void accepted() {
      mixed = false;
      invalid = null;
      input.putClientProperty("JTextField.placeholderText", null);
      input.putClientProperty("JComponent.outline", null);
    }
  }

  private final class WholeNumber extends NumericState implements Controls.NumberField {
    private long accepted;
    private Long minimum;
    private Long maximum;
    private LongConsumer commit = ignored -> {};

    WholeNumber(String name, long value, String unit) {
      super(name, unit);
      accepted = value;
      input.setText(Long.toString(value));
      input.addActionListener(event -> submit());
    }

    @Override
    public long value() {
      check();
      return accepted;
    }

    @Override
    public void onCommit(LongConsumer listener) {
      check();
      commit = Objects.requireNonNull(listener);
    }

    @Override
    public void setValue(long value) {
      check();
      accepted = value;
      accepted();
      input.setText(Long.toString(value));
    }

    @Override
    public void setRange(long minimum, long maximum) {
      check();
      if (minimum > maximum) throw new IllegalArgumentException("Minimum exceeds maximum");
      this.minimum = minimum;
      this.maximum = maximum;
      setRangeText(minimum + " to " + maximum);
    }

    @Override
    public void setRange(org.assemblyengine.studio.api.Contributions.LevelRange range) {
      Objects.requireNonNull(range);
      setRange(range.lowest(), range.highest());
    }

    private void submit() {
      check();
      try {
        long value = Long.parseLong(input.getText().strip());
        if ((minimum != null && value < minimum) || (maximum != null && value > maximum))
          throw new NumberFormatException();
        accepted = value;
        accepted();
        commit.accept(value);
      } catch (NumberFormatException invalid) {
        setInvalidMessage("Enter a whole number in the allowed range.");
      }
    }
  }

  private record Fraction(BigInteger numerator, BigInteger denominator)
      implements Comparable<Fraction> {
    static Fraction parse(String text) {
      String value = text.strip();
      String[] parts = value.split("/", -1);
      if (parts.length == 2) {
        BigInteger numerator = new BigInteger(parts[0].strip());
        BigInteger denominator = new BigInteger(parts[1].strip());
        if (denominator.signum() == 0) throw new NumberFormatException();
        return denominator.signum() < 0
            ? new Fraction(numerator.negate(), denominator.negate())
            : new Fraction(numerator, denominator);
      }
      if (parts.length != 1) throw new NumberFormatException();
      BigDecimal decimal = new BigDecimal(value);
      int scale = decimal.scale();
      return scale < 0
          ? new Fraction(
              decimal.unscaledValue().multiply(BigInteger.TEN.pow(-scale)), BigInteger.ONE)
          : new Fraction(decimal.unscaledValue(), BigInteger.TEN.pow(scale));
    }

    @Override
    public int compareTo(Fraction other) {
      return numerator.multiply(other.denominator).compareTo(other.numerator.multiply(denominator));
    }
  }

  private final class RatioNumber extends NumericState implements Controls.RatioField {
    private String accepted;
    private Fraction minimum;
    private Fraction maximum;
    private Consumer<String> commit = ignored -> {};

    RatioNumber(String name, String value, String unit) {
      super(name, unit);
      Fraction.parse(value);
      accepted = value.strip();
      input.setText(accepted);
      input.addActionListener(event -> submit());
    }

    @Override
    public String value() {
      check();
      return accepted;
    }

    @Override
    public void onCommit(Consumer<String> listener) {
      check();
      commit = Objects.requireNonNull(listener);
    }

    @Override
    public void setValue(String value) {
      check();
      Fraction.parse(value);
      accepted = value.strip();
      accepted();
      input.setText(accepted);
    }

    @Override
    public void setRange(String minimum, String maximum) {
      check();
      Fraction low = Fraction.parse(minimum);
      Fraction high = Fraction.parse(maximum);
      if (low.compareTo(high) > 0) throw new IllegalArgumentException("Minimum exceeds maximum");
      this.minimum = low;
      this.maximum = high;
      setRangeText(minimum + " to " + maximum);
    }

    private void submit() {
      check();
      try {
        String next = input.getText().strip();
        Fraction value = Fraction.parse(next);
        if ((minimum != null && value.compareTo(minimum) < 0)
            || (maximum != null && value.compareTo(maximum) > 0)) throw new NumberFormatException();
        accepted = next;
        accepted();
        commit.accept(next);
      } catch (NumberFormatException invalid) {
        setInvalidMessage("Enter a rise/run value in the allowed range.");
      }
    }
  }

  private final class Coordinates implements Controls.CoordinateField {
    private final JPanel panel = new JPanel(new java.awt.GridLayout(1, 3));
    private final WholeNumber[] axes = new WholeNumber[3];
    private BiConsumer<Integer, Long> commit = (axis, value) -> {};

    Coordinates(String name, long x, long y, long z) {
      long[] values = {x, y, z};
      for (int axis = 0; axis < axes.length; axis++) {
        int index = axis;
        axes[axis] = new WholeNumber(name + " " + "XYZ".charAt(axis), values[axis], "");
        axes[axis].onCommit(value -> commit.accept(index, value));
        panel.add(axes[axis].component());
      }
      panel.getAccessibleContext().setAccessibleName(name);
    }

    @Override
    public JComponent component() {
      requireUi.run();
      return panel;
    }

    @Override
    public Controls.Coordinate value() {
      requireUi.run();
      return new Controls.Coordinate(axes[0].value(), axes[1].value(), axes[2].value());
    }

    @Override
    public Controls.NumberField axis(int index) {
      requireUi.run();
      return axes[index];
    }

    @Override
    public void onCommit(BiConsumer<Integer, Long> listener) {
      requireUi.run();
      commit = Objects.requireNonNull(listener);
    }

    @Override
    public void setValues(long x, long y, long z) {
      requireUi.run();
      axes[0].setValue(x);
      axes[1].setValue(y);
      axes[2].setValue(z);
    }

    @Override
    public void setDisabledReason(String reason) {
      requireUi.run();
      for (var axis : axes) axis.setDisabledReason(reason);
    }

    @Override
    public void setPending(boolean pending) {
      requireUi.run();
      for (var axis : axes) axis.setPending(pending);
    }
  }

  private final class Box implements Controls.BoxField {
    private final JPanel panel = new JPanel(new java.awt.GridLayout(0, 1));
    private final Coordinates minimumField;
    private final Coordinates maximumField;
    private Controls.Coordinate minimum;
    private Controls.Coordinate maximum;
    private BiConsumer<Controls.Coordinate, Controls.Coordinate> commit = (low, high) -> {};
    private String invalid;

    Box(String name, Controls.Coordinate minimum, Controls.Coordinate maximum) {
      this.minimum = Objects.requireNonNull(minimum);
      this.maximum = Objects.requireNonNull(maximum);
      minimumField = new Coordinates(name + " Min", minimum.x(), minimum.y(), minimum.z());
      maximumField = new Coordinates(name + " Max", maximum.x(), maximum.y(), maximum.z());
      minimumField.onCommit((axis, value) -> update(true, axis, value));
      maximumField.onCommit((axis, value) -> update(false, axis, value));
      panel.add(minimumField.component());
      panel.add(maximumField.component());
      panel.getAccessibleContext().setAccessibleName(name);
    }

    private void update(boolean low, int axis, long value) {
      long[] lo = {minimum.x(), minimum.y(), minimum.z()};
      long[] hi = {maximum.x(), maximum.y(), maximum.z()};
      (low ? lo : hi)[axis] = value;
      if (lo[axis] > hi[axis]) {
        setInvalidMessage("Maximum must be at least minimum on each axis.");
        return;
      }
      minimum = new Controls.Coordinate(lo[0], lo[1], lo[2]);
      maximum = new Controls.Coordinate(hi[0], hi[1], hi[2]);
      setInvalidMessage(null);
      commit.accept(minimum, maximum);
    }

    @Override
    public JComponent component() {
      requireUi.run();
      return panel;
    }

    @Override
    public Controls.Coordinate minimum() {
      requireUi.run();
      return minimum;
    }

    @Override
    public Controls.Coordinate maximum() {
      requireUi.run();
      return maximum;
    }

    @Override
    public void onCommit(BiConsumer<Controls.Coordinate, Controls.Coordinate> listener) {
      requireUi.run();
      commit = Objects.requireNonNull(listener);
    }

    @Override
    public void setValues(Controls.Coordinate minimum, Controls.Coordinate maximum) {
      requireUi.run();
      this.minimum = Objects.requireNonNull(minimum);
      this.maximum = Objects.requireNonNull(maximum);
      minimumField.setValues(minimum.x(), minimum.y(), minimum.z());
      maximumField.setValues(maximum.x(), maximum.y(), maximum.z());
      setInvalidMessage(null);
    }

    @Override
    public void setDisabledReason(String reason) {
      requireUi.run();
      minimumField.setDisabledReason(reason);
      maximumField.setDisabledReason(reason);
    }

    @Override
    public void setPending(boolean pending) {
      requireUi.run();
      minimumField.setPending(pending);
      maximumField.setPending(pending);
    }

    @Override
    public String sizeText() {
      requireUi.run();
      return size(maximum.x(), minimum.x())
          + " × "
          + size(maximum.y(), minimum.y())
          + " × "
          + size(maximum.z(), minimum.z());
    }

    @Override
    public void setInvalidMessage(String message) {
      requireUi.run();
      invalid = message;
      panel.putClientProperty("JComponent.outline", message == null ? null : "error");
      panel.getAccessibleContext().setAccessibleDescription(message);
    }

    private String size(long high, long low) {
      return BigInteger.valueOf(high)
          .subtract(BigInteger.valueOf(low))
          .add(BigInteger.ONE)
          .toString();
    }
  }

  private final class SourceMarker implements Controls.ValueSource {
    private final JPanel panel = new JPanel(new java.awt.BorderLayout());
    private final JLabel label = new JLabel();
    private final JButton reset = new JButton("Reset to site value");
    private Controls.Source source;

    SourceMarker(JComponent field, Controls.Source source, Runnable resetAction) {
      panel.add(Objects.requireNonNull(field), java.awt.BorderLayout.CENTER);
      panel.add(label, java.awt.BorderLayout.WEST);
      panel.add(reset, java.awt.BorderLayout.EAST);
      reset.addActionListener(event -> Objects.requireNonNull(resetAction).run());
      reset.getAccessibleContext().setAccessibleName("Reset to site value");
      setSource(source);
    }

    @Override
    public JComponent component() {
      requireUi.run();
      return panel;
    }

    @Override
    public Controls.Source source() {
      requireUi.run();
      return source;
    }

    @Override
    public void setSource(Controls.Source source) {
      requireUi.run();
      this.source = Objects.requireNonNull(source);
      label.setText(
          switch (source) {
            case SITE -> "Site";
            case HERE -> "Here";
            case MIXED -> "Mixed";
          });
      reset.setVisible(source == Controls.Source.HERE);
    }

    @Override
    public void setSiteValueDescription(String value) {
      requireUi.run();
      reset.setToolTipText(value == null || value.isEmpty() ? "Reset to site value" : value);
    }

    @Override
    public void setResetEnabled(boolean enabled) {
      requireUi.run();
      reset.setEnabled(enabled);
    }
  }

  private final class Segmented<T> implements Controls.SegmentedChoice<T> {
    private final JPanel panel = new JPanel();
    private final List<Controls.Option<T>> options;
    private final List<JToggleButton> buttons = new ArrayList<>();
    private final ButtonGroup group = new ButtonGroup();
    private Consumer<T> commit = ignored -> {};
    private T value;
    private String disabled;
    private boolean mixed;
    private boolean pending;

    Segmented(String name, List<Controls.Option<T>> options, T value) {
      this.options = List.copyOf(options);
      panel.getAccessibleContext().setAccessibleName(name);
      for (var option : this.options) {
        var button = new JToggleButton(option.label());
        button.setToolTipText(option.description());
        button.getAccessibleContext().setAccessibleName(option.label());
        button.addActionListener(event -> {
          this.value = option.value();
          mixed = false;
          commit.accept(this.value);
        });
        buttons.add(button);
        group.add(button);
        panel.add(button);
      }
      setValue(value);
    }

    @Override
    public JComponent component() {
      requireUi.run();
      return panel;
    }

    @Override
    public T value() {
      requireUi.run();
      return mixed ? null : value;
    }

    @Override
    public void onCommit(Consumer<T> listener) {
      requireUi.run();
      commit = Objects.requireNonNull(listener);
    }

    @Override
    public void setValue(T value) {
      requireUi.run();
      int index = indexOf(value);
      if (index < 0) throw new IllegalArgumentException("Unknown choice");
      this.value = value;
      mixed = false;
      buttons.get(index).setSelected(true);
    }

    @Override
    public void setUnset() {
      setMixed(true);
    }

    @Override
    public void setDisabledReason(String reason) {
      requireUi.run();
      disabled = reason;
      updateEnabled();
    }

    @Override
    public void setPending(boolean pending) {
      requireUi.run();
      this.pending = pending;
      updateEnabled();
    }

    @Override
    public void setMixed(boolean mixed) {
      requireUi.run();
      this.mixed = mixed;
      if (mixed) group.clearSelection();
      else buttons.get(indexOf(value)).setSelected(true);
    }

    @Override
    public void setInherited(boolean inherited) {
      requireUi.run();
      panel.putClientProperty("kit.inherited", inherited);
    }

    private int indexOf(T value) {
      for (int i = 0; i < options.size(); i++)
        if (Objects.equals(options.get(i).value(), value)) return i;
      return -1;
    }

    private void updateEnabled() {
      for (var button : buttons) button.setEnabled(disabled == null && !pending);
    }
  }

  private final class Menu<T> implements Controls.DescribedMenu<T> {
    private final JPanel panel = new JPanel(new java.awt.BorderLayout());
    private final JComboBox<Controls.Option<T>> combo;
    private final JLabel description = new JLabel();
    private Consumer<T> commit = ignored -> {};
    private boolean updating;

    Menu(String name, List<Controls.Option<T>> options, T value) {
      var model = new DefaultComboBoxModel<Controls.Option<T>>();
      List.copyOf(options).forEach(model::addElement);
      combo = new JComboBox<>(model);
      combo.getAccessibleContext().setAccessibleName(name);
      combo.setRenderer((list, option, index, selected, focus) ->
          new JLabel(option == null ? "" : option.label()));
      combo.addActionListener(event -> {
        if (!updating && combo.getSelectedItem() instanceof Controls.Option<?> option) {
          description.setText(option.description());
          @SuppressWarnings("unchecked")
          T next = (T) option.value();
          commit.accept(next);
        }
      });
      panel.add(combo, java.awt.BorderLayout.CENTER);
      panel.add(description, java.awt.BorderLayout.SOUTH);
      setValue(value);
    }

    @Override
    public JComponent component() {
      requireUi.run();
      return panel;
    }

    @Override
    public T value() {
      requireUi.run();
      Object selected = combo.getSelectedItem();
      if (!(selected instanceof Controls.Option<?> option)) return null;
      @SuppressWarnings("unchecked")
      T result = (T) option.value();
      return result;
    }

    @Override
    public void onCommit(Consumer<T> listener) {
      requireUi.run();
      commit = Objects.requireNonNull(listener);
    }

    @Override
    public void setValue(T value) {
      requireUi.run();
      updating = true;
      try {
        for (int i = 0; i < combo.getItemCount(); i++) {
          if (Objects.equals(combo.getItemAt(i).value(), value)) {
            combo.setSelectedIndex(i);
            description.setText(combo.getItemAt(i).description());
            return;
          }
        }
        throw new IllegalArgumentException("Unknown choice");
      } finally {
        updating = false;
      }
    }

    @Override
    public void setSearchable(boolean searchable) {
      requireUi.run();
      combo.putClientProperty("kit.searchable", searchable);
    }

    @Override
    public void setDisabledReason(String reason) {
      requireUi.run();
      combo.setEnabled(reason == null);
      combo.setToolTipText(reason);
    }

    @Override
    public void setPending(boolean pending) {
      requireUi.run();
      combo.setEditable(false);
      combo.putClientProperty("kit.pending", pending);
    }

    @Override
    public void setMixed(boolean mixed) {
      requireUi.run();
      if (mixed) combo.setSelectedIndex(-1);
    }

    @Override
    public void setUnset() {
      setMixed(true);
      description.setText("Not set.");
    }

    @Override
    public void setInherited(boolean inherited) {
      requireUi.run();
      combo.putClientProperty("kit.inherited", inherited);
    }

    @Override
    public void setInvalidMessage(String message) {
      requireUi.run();
      panel.putClientProperty("JComponent.outline", message == null ? null : "error");
      panel.setToolTipText(message);
    }
  }

  private final class ReferenceControl implements Controls.ReferenceList {
    private final JPanel panel = new JPanel(new java.awt.BorderLayout());
    private final DefaultListModel<Controls.Reference> model = new DefaultListModel<>();
    private final JList<Controls.Reference> list = new JList<>(model);
    private final JComboBox<Controls.Reference> candidate = new JComboBox<>();
    private final JButton add = new JButton("Add element");
    private final JButton remove = new JButton("Remove element");
    private final JToggleButton pick = new JToggleButton("Pick from view");
    private final JPanel banner = new JPanel(new java.awt.BorderLayout());
    private final JLabel promptLabel = new JLabel();
    private final JLabel message = new JLabel();
    private List<Controls.Reference> value = List.of();
    private List<Controls.Reference> candidates = List.of();
    private Consumer<List<Controls.Reference>> commit = ignored -> {};
    private Consumer<Boolean> pickListener = ignored -> {};
    private Predicate<Controls.Reference> accepts = ignored -> true;
    private String prompt = "Pick an element. Use the arrow keys, then Enter.";
    private String disabled;
    private String pickDisabled;
    private boolean pending;
    private boolean picking;
    private Registration pickRegistration;

    ReferenceControl(String name) {
      list.getAccessibleContext().setAccessibleName(name);
      candidate.getAccessibleContext().setAccessibleName("Find an element");
      candidate.setRenderer((choices, reference, index, selected, focus) ->
          new JLabel(reference == null ? "" : reference.name()));
      var actions = new JPanel();
      actions.add(candidate);
      actions.add(add);
      actions.add(remove);
      actions.add(pick);
      panel.add(new javax.swing.JScrollPane(list), java.awt.BorderLayout.CENTER);
      panel.add(actions, java.awt.BorderLayout.SOUTH);
      panel.getAccessibleContext().setAccessibleName(name);
      banner.add(promptLabel, java.awt.BorderLayout.CENTER);
      var cancel = new JButton("Cancel");
      cancel.addActionListener(event -> setPicking(false));
      banner.add(cancel, java.awt.BorderLayout.EAST);
      banner.setVisible(false);
      panel.add(banner, java.awt.BorderLayout.NORTH);
      panel.add(message, java.awt.BorderLayout.WEST);
      add.addActionListener(event -> addCandidate());
      remove.addActionListener(event -> removeSelected());
      pick.addActionListener(event -> setPicking(pick.isSelected()));
    }

    @Override
    public JComponent component() {
      requireUi.run();
      return panel;
    }

    @Override
    public JComponent pickBanner() {
      requireUi.run();
      return banner;
    }

    @Override
    public List<Controls.Reference> value() {
      requireUi.run();
      return value;
    }

    @Override
    public void onCommit(Consumer<List<Controls.Reference>> listener) {
      requireUi.run();
      commit = Objects.requireNonNull(listener);
    }

    @Override
    public void onPick(Consumer<Boolean> listener) {
      requireUi.run();
      pickListener = Objects.requireNonNull(listener);
    }

    @Override
    public void setReferences(List<Controls.Reference> references) {
      requireUi.run();
      value = List.copyOf(references);
      model.clear();
      value.forEach(model::addElement);
      message.setVisible(value.isEmpty());
      updateEnabled();
    }

    @Override
    public void setCandidates(List<Controls.Reference> candidates) {
      requireUi.run();
      this.candidates = List.copyOf(candidates);
      candidate.removeAllItems();
      this.candidates.forEach(candidate::addItem);
    }

    @Override
    public void setPickPrompt(String prompt) {
      requireUi.run();
      this.prompt = Objects.requireNonNull(prompt);
      promptLabel.setText(prompt);
    }

    @Override
    public void setPickFilter(Predicate<Controls.Reference> accepts) {
      requireUi.run();
      this.accepts = Objects.requireNonNull(accepts);
    }

    @Override
    public void setPicking(boolean picking) {
      requireUi.run();
      this.picking = picking;
      pick.setSelected(picking);
      banner.setVisible(picking);
      if (picking) startPick();
      else closePick();
      pickListener.accept(picking);
    }

    @Override
    public void acceptPicked(Controls.Reference reference) {
      requireUi.run();
      if (!picking || !accepts.test(reference)) return;
      var next = new ArrayList<>(value);
      next.add(reference);
      setReferences(next);
      commit.accept(value);
      setPicking(false);
    }

    @Override
    public void setEmptyMessage(String message) {
      requireUi.run();
      this.message.setText(message);
    }

    @Override
    public void setInvalidMessage(String message) {
      requireUi.run();
      this.message.setText(message == null ? "" : message);
      this.message.setVisible(message != null);
    }

    @Override
    public void setDisabledReason(String reason) {
      requireUi.run();
      disabled = reason;
      updateEnabled();
    }

    @Override
    public void setPickDisabledReason(String reason) {
      requireUi.run();
      pickDisabled = reason;
      updateEnabled();
    }

    @Override
    public void setPending(boolean pending) {
      requireUi.run();
      this.pending = pending;
      updateEnabled();
    }

    private void startPick() {
      var request =
          new Controls.PickRequest(
              prompt,
              reference -> disabled == null && !pending && accepts.test(reference),
              this::acceptPicked,
              () -> {
                if (picking) setPicking(false);
              });
      Registration registration = Objects.requireNonNull(picker.apply(request));
      if (picking) pickRegistration = registration;
      else registration.close();
    }

    private void closePick() {
      var registration = pickRegistration;
      pickRegistration = null;
      if (registration != null) registration.close();
    }

    private void addCandidate() {
      if (disabled != null || pending || candidate.getSelectedItem() == null) return;
      var next = new ArrayList<>(value);
      next.add((Controls.Reference) candidate.getSelectedItem());
      setReferences(next);
      commit.accept(value);
    }

    private void removeSelected() {
      if (disabled != null || pending || list.getSelectedIndex() < 0) return;
      var next = new ArrayList<>(value);
      next.remove(list.getSelectedIndex());
      setReferences(next);
      commit.accept(value);
    }

    private void updateEnabled() {
      boolean enabled = disabled == null && !pending;
      list.setEnabled(enabled);
      candidate.setEnabled(enabled && !candidates.isEmpty());
      add.setEnabled(enabled && !candidates.isEmpty());
      remove.setEnabled(enabled);
      pick.setEnabled(enabled && pickDisabled == null);
      add.setToolTipText(disabled);
      pick.setToolTipText(disabled == null ? pickDisabled : disabled);
    }
  }

  private final class Row implements Controls.FormRow {
    private final JPanel panel = new JPanel(new java.awt.BorderLayout());
    private final JLabel label;
    private final JLabel message = new JLabel();
    private JComponent meta;

    Row(String name, JComponent field) {
      label = new JLabel(name);
      panel.add(label, java.awt.BorderLayout.WEST);
      panel.add(Objects.requireNonNull(field), java.awt.BorderLayout.CENTER);
      panel.add(message, java.awt.BorderLayout.SOUTH);
      panel.getAccessibleContext().setAccessibleName(name);
    }

    @Override
    public JComponent component() {
      requireUi.run();
      return panel;
    }

    @Override
    public void setMeta(JComponent component) {
      requireUi.run();
      if (meta != null) panel.remove(meta);
      meta = component;
      if (component != null) panel.add(component, java.awt.BorderLayout.EAST);
    }

    @Override
    public void setMessage(String message) {
      requireUi.run();
      this.message.setText(message == null ? "" : message);
    }
  }
}
