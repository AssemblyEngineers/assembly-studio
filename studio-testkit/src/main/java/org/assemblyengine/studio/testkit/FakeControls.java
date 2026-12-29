package org.assemblyengine.studio.testkit;

import java.awt.Component;
import java.awt.Container;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.MouseListener;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongConsumer;
import java.util.function.Predicate;
import javax.swing.ButtonGroup;
import javax.swing.ComboBoxModel;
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
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.plaf.basic.BasicComboBoxUI;
import javax.swing.plaf.basic.BasicComboPopup;
import javax.swing.plaf.basic.ComboPopup;
import org.assemblyengine.studio.api.Controls;
import org.assemblyengine.studio.api.Registration;
import org.jspecify.annotations.Nullable;

/// A small Swing-backed implementation for extensions tested without the Studio application.
final class FakeControls implements Controls {
  // The client property under which a field keeps the invalid message it shows.
  private static final String INVALID = "testkit.invalidMessage";

  private final Runnable requireUi;
  private final BooleanSupplier open;
  private final Function<Controls.PickRequest, Registration> picker;
  // Runs after what a field shows changes, as Studio asks an open question again.
  private final Runnable changed;

  FakeControls(
      Runnable requireUi,
      BooleanSupplier open,
      Function<Controls.PickRequest, Registration> picker,
      Runnable changed) {
    this.requireUi = Objects.requireNonNull(requireUi);
    this.open = Objects.requireNonNull(open);
    this.picker = Objects.requireNonNull(picker);
    this.changed = Objects.requireNonNull(changed);
  }

  // The message of the first field under `component` that shows one, as Studio reads a question's
  // content.
  static Optional<String> invalidMessage(Component component) {
    if (!component.isVisible()) return Optional.empty();
    if (component instanceof JComponent field
        && field.getClientProperty(INVALID) instanceof String message
        && !message.isBlank()) return Optional.of(message);
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var message = invalidMessage(child);
        if (message.isPresent()) return message;
      }
    return Optional.empty();
  }

  private void showInvalid(JComponent field, @Nullable String message) {
    var before = field.getClientProperty(INVALID);
    field.putClientProperty(INVALID, message);
    if (!Objects.equals(before, message)) changed.run();
  }

  // Typed or set, before and without a commit.
  private void watch(JTextField input) {
    input
        .getDocument()
        .addDocumentListener(
            new DocumentListener() {
              @Override
              public void insertUpdate(DocumentEvent event) {
                changed.run();
              }

              @Override
              public void removeUpdate(DocumentEvent event) {
                changed.run();
              }

              @Override
              public void changedUpdate(DocumentEvent event) {
                changed.run();
              }
            });
  }

  private <T> void commit(Consumer<T> listener, T value) {
    listener.accept(value);
    changed.run();
  }

  @Override
  public Controls.NumberField number(String name, long value, @Nullable String unit) {
    requireUi.run();
    return new WholeNumber(name, value, unit);
  }

  @Override
  public Controls.RatioField ratio(String name, String value, @Nullable String unit) {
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
  public Controls.TextField text(String name, String value) {
    requireUi.run();
    return new Line(name, value);
  }

  @Override
  public Controls.FormRow row(String label, JComponent field) {
    requireUi.run();
    return new Row(label, field);
  }

  private abstract class NumericState {
    final JTextField input;
    private @Nullable String invalid;
    private @Nullable String disabled;
    private String rangeText = "";
    private boolean pending;
    private boolean mixed;
    private boolean unset;
    private @Nullable String submittedText;

    NumericState(String name, @Nullable String unit) {
      input = new JTextField();
      input.getAccessibleContext().setAccessibleName(name);
      if (unit != null && !unit.isEmpty()) input.setToolTipText(unit);
      input.addActionListener(event -> submit());
      input.registerKeyboardAction(
          event -> {
            if (open.getAsBoolean() && input.isEnabled() && !pending) restore();
          },
          KeyStroke.getKeyStroke("ESCAPE"),
          JComponent.WHEN_FOCUSED);
      watch(input);
    }

    public JComponent component() {
      check();
      return input;
    }

    public void setUnset() {
      check();
      mixed = false;
      unset = true;
      restore();
      input.putClientProperty("JTextField.placeholderText", "Not set");
    }

    public void setInvalidMessage(@Nullable String message) {
      check();
      invalid = message;
      if (message != null) submittedText = null;
      input.putClientProperty("JComponent.outline", message == null ? null : "error");
      input.getAccessibleContext().setAccessibleDescription(message);
      showInvalid(input, message);
    }

    public @Nullable String invalidMessage() {
      check();
      return invalid;
    }

    public void setDisabledReason(@Nullable String reason) {
      check();
      disabled = reason;
      input.setEnabled(reason == null);
      input.setToolTipText(reason);
    }

    public @Nullable String disabledReason() {
      check();
      return disabled;
    }

    public void setPending(boolean pending) {
      check();
      if (this.pending && !pending) submittedText = null;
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
      unset = false;
      input.putClientProperty("JTextField.placeholderText", mixed ? "Mixed" : null);
      input.setText(displayedValue());
      submittedText = null;
    }

    public void setInherited(boolean inherited) {
      check();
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
      unset = false;
      input.putClientProperty("JTextField.placeholderText", null);
      restore();
    }

    private void restore() {
      input.setText(displayedValue());
      submittedText = null;
      setInvalidMessage(null);
    }

    private String displayedValue() {
      return mixed || unset ? "" : acceptedText();
    }

    boolean canSubmit() {
      if (!open.getAsBoolean()) return false;
      check();
      String text = input.getText();
      return input.isEnabled()
          && !pending
          && !text.equals(submittedText)
          && !text.equals(displayedValue());
    }

    void markSubmitted() {
      setInvalidMessage(null);
      submittedText = input.getText();
    }

    abstract String acceptedText();

    abstract void submit();
  }

  private final class WholeNumber extends NumericState implements Controls.NumberField {
    private long accepted;
    private @Nullable Long minimum;
    private @Nullable Long maximum;
    private LongConsumer commit = ignored -> {};

    WholeNumber(String name, long value, @Nullable String unit) {
      super(name, unit);
      accepted = value;
      accepted();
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

    @Override
    String acceptedText() {
      return Long.toString(accepted);
    }

    @Override
    void submit() {
      if (!canSubmit()) return;
      long value;
      try {
        value = Long.parseLong(input.getText().strip());
        if ((minimum != null && value < minimum) || (maximum != null && value > maximum))
          throw new NumberFormatException();
      } catch (NumberFormatException invalid) {
        setInvalidMessage("Enter a whole number in the allowed range.");
        return;
      }
      markSubmitted();
      FakeControls.this.commit(commit::accept, value);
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
    private @Nullable Fraction minimum;
    private @Nullable Fraction maximum;
    private Consumer<String> commit = ignored -> {};

    RatioNumber(String name, String value, @Nullable String unit) {
      super(name, unit);
      Fraction.parse(value);
      accepted = value.strip();
      accepted();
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

    @Override
    String acceptedText() {
      return accepted;
    }

    @Override
    void submit() {
      if (!canSubmit()) return;
      String next = input.getText().strip();
      try {
        Fraction value = Fraction.parse(next);
        if ((minimum != null && value.compareTo(minimum) < 0)
            || (maximum != null && value.compareTo(maximum) > 0)) throw new NumberFormatException();
      } catch (NumberFormatException invalid) {
        setInvalidMessage("Enter a rise/run value in the allowed range.");
        return;
      }
      markSubmitted();
      FakeControls.this.commit(commit, next);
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
    public void setDisabledReason(@Nullable String reason) {
      requireUi.run();
      for (var axis : axes) axis.setDisabledReason(reason);
    }

    @Override
    public void setPending(boolean pending) {
      requireUi.run();
      for (var axis : axes) axis.setPending(pending);
    }
  }

  private record Corners(Controls.Coordinate minimum, Controls.Coordinate maximum) {
    Corners {
      Objects.requireNonNull(minimum, "minimum");
      Objects.requireNonNull(maximum, "maximum");
      if (minimum.x() > maximum.x() || minimum.y() > maximum.y() || minimum.z() > maximum.z())
        throw new IllegalArgumentException("Minimum exceeds maximum");
    }
  }

  private final class Box implements Controls.BoxField {
    private final JPanel panel = new JPanel(new java.awt.GridLayout(0, 1));
    private final Coordinates minimumField;
    private final Coordinates maximumField;
    private Corners accepted;
    private BiConsumer<Controls.Coordinate, Controls.Coordinate> commit = (low, high) -> {};

    Box(String name, Controls.Coordinate minimum, Controls.Coordinate maximum) {
      accepted = new Corners(minimum, maximum);
      minimumField = new Coordinates(name + " Min", minimum.x(), minimum.y(), minimum.z());
      maximumField = new Coordinates(name + " Max", maximum.x(), maximum.y(), maximum.z());
      minimumField.onCommit((axis, value) -> update(true, axis, value));
      maximumField.onCommit((axis, value) -> update(false, axis, value));
      panel.add(minimumField.component());
      panel.add(maximumField.component());
      panel.getAccessibleContext().setAccessibleName(name);
    }

    private void update(boolean low, int axis, long value) {
      for (int index = 0; index < 3; index++) {
        if (minimumField.axis(index).invalidMessage() != null
            || maximumField.axis(index).invalidMessage() != null) return;
      }
      var minimum = accepted.minimum();
      var maximum = accepted.maximum();
      long[] lo = {minimum.x(), minimum.y(), minimum.z()};
      long[] hi = {maximum.x(), maximum.y(), maximum.z()};
      (low ? lo : hi)[axis] = value;
      if (lo[axis] > hi[axis]) {
        String letter = "XYZ".substring(axis, axis + 1);
        (low ? minimumField : maximumField)
            .axis(axis)
            .setInvalidMessage(
                "Max " + letter + " must be at least min " + letter + " (" + lo[axis] + ").");
        return;
      }
      setInvalidMessage(null);
      commit.accept(
          new Controls.Coordinate(lo[0], lo[1], lo[2]),
          new Controls.Coordinate(hi[0], hi[1], hi[2]));
    }

    @Override
    public JComponent component() {
      requireUi.run();
      return panel;
    }

    @Override
    public Controls.Coordinate minimum() {
      requireUi.run();
      return accepted.minimum();
    }

    @Override
    public Controls.Coordinate maximum() {
      requireUi.run();
      return accepted.maximum();
    }

    @Override
    public void onCommit(BiConsumer<Controls.Coordinate, Controls.Coordinate> listener) {
      requireUi.run();
      commit = Objects.requireNonNull(listener);
    }

    @Override
    public void setValues(Controls.Coordinate minimum, Controls.Coordinate maximum) {
      requireUi.run();
      accepted = new Corners(minimum, maximum);
      minimumField.setValues(minimum.x(), minimum.y(), minimum.z());
      maximumField.setValues(maximum.x(), maximum.y(), maximum.z());
      setInvalidMessage(null);
    }

    @Override
    public void setDisabledReason(@Nullable String reason) {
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
      var minimum = accepted.minimum();
      var maximum = accepted.maximum();
      return size(maximum.x(), minimum.x())
          + " × "
          + size(maximum.y(), minimum.y())
          + " × "
          + size(maximum.z(), minimum.z());
    }

    @Override
    public void setInvalidMessage(@Nullable String message) {
      requireUi.run();
      panel.putClientProperty("JComponent.outline", message == null ? null : "error");
      panel.getAccessibleContext().setAccessibleDescription(message);
      showInvalid(panel, message);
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
    private boolean resetEnabled = true;

    SourceMarker(JComponent field, Controls.Source source, Runnable resetAction) {
      Objects.requireNonNull(resetAction);
      panel.add(Objects.requireNonNull(field), java.awt.BorderLayout.CENTER);
      panel.add(label, java.awt.BorderLayout.WEST);
      panel.add(reset, java.awt.BorderLayout.EAST);
      reset.addActionListener(event -> {
        if (!open.getAsBoolean() || !reset.isEnabled() || this.source != Controls.Source.HERE)
          return;
        resetAction.run();
        changed.run();
      });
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
      updateResetEnabled();
    }

    @Override
    public void setSiteValueDescription(@Nullable String value) {
      requireUi.run();
      reset.setToolTipText(value == null || value.isEmpty() ? "Reset to site value" : value);
    }

    @Override
    public void setResetEnabled(boolean enabled) {
      requireUi.run();
      resetEnabled = enabled;
      updateResetEnabled();
    }

    private void updateResetEnabled() {
      reset.setEnabled(resetEnabled && source == Controls.Source.HERE);
    }
  }

  private final class Segmented<T> implements Controls.SegmentedChoice<T> {
    private final JPanel panel = new JPanel();
    private final List<Controls.Option<T>> options;
    private final List<JToggleButton> buttons = new ArrayList<>();
    private final ButtonGroup group = new ButtonGroup();
    private Consumer<T> commit = ignored -> {};
    private T value;
    private @Nullable String disabled;
    private boolean mixed;
    private boolean pending;

    Segmented(String name, List<Controls.Option<T>> options, T value) {
      this.options = List.copyOf(options);
      panel.getAccessibleContext().setAccessibleName(name);
      for (var option : this.options) {
        var button = new JToggleButton(option.label());
        button.setToolTipText(option.description());
        button.getAccessibleContext().setAccessibleName(option.label());
        button.addActionListener(event -> choose(option.value()));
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
    public @Nullable T value() {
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
    public void setDisabledReason(@Nullable String reason) {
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

    private void choose(T value) {
      if (!open.getAsBoolean()) return;
      if (disabled != null || pending) {
        setMixed(mixed);
        return;
      }
      this.value = value;
      mixed = false;
      FakeControls.this.commit(commit, value);
    }
  }

  private final class Menu<T> implements Controls.DescribedMenu<T> {
    private final JPanel panel = new JPanel(new java.awt.BorderLayout());
    private final JComboBox<Controls.Option<T>> combo;
    private final JLabel description = new JLabel();
    private Consumer<T> commit = ignored -> {};
    private boolean updating;
    private boolean pending;
    private @Nullable String disabled;
    private int beforeMixed = -1;

    Menu(String name, List<Controls.Option<T>> options, T value) {
      var model = new DefaultComboBoxModel<Controls.Option<T>>();
      List.copyOf(options).forEach(model::addElement);
      combo =
          new ChoiceCombo<>(model) {
            @Override
            public void setSelectedItem(Object item) {
              if (updating || isEnabled()) super.setSelectedItem(item);
            }
          };
      combo.getAccessibleContext().setAccessibleName(name);
      combo.setRenderer((list, option, index, selected, focus) ->
          new JLabel(option == null ? "" : option.label()));
      combo.addActionListener(event -> choose());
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
    public @Nullable T value() {
      requireUi.run();
      int index = combo.getSelectedIndex();
      return index < 0 ? null : combo.getItemAt(index).value();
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
            beforeMixed = -1;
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
    public void setDisabledReason(@Nullable String reason) {
      requireUi.run();
      disabled = reason;
      updateEnabled();
    }

    @Override
    public void setPending(boolean pending) {
      requireUi.run();
      this.pending = pending;
      updateEnabled();
      combo.putClientProperty("kit.pending", pending);
    }

    @Override
    public void setMixed(boolean mixed) {
      requireUi.run();
      updating = true;
      try {
        if (mixed) {
          if (combo.getSelectedIndex() >= 0) beforeMixed = combo.getSelectedIndex();
          combo.setSelectedIndex(-1);
          description.setText("Mixed values. Choosing sets all.");
        } else if (beforeMixed >= 0) {
          combo.setSelectedIndex(beforeMixed);
          description.setText(combo.getItemAt(beforeMixed).description());
          beforeMixed = -1;
        }
      } finally {
        updating = false;
      }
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
    public void setInvalidMessage(@Nullable String message) {
      requireUi.run();
      panel.putClientProperty("JComponent.outline", message == null ? null : "error");
      panel.setToolTipText(message);
      showInvalid(panel, message);
    }

    private void updateEnabled() {
      combo.setEnabled(disabled == null && !pending);
      if (!combo.isEnabled()) combo.hidePopup();
      combo.setToolTipText(disabled);
    }

    private void choose() {
      if (updating || !combo.isEnabled() || !open.getAsBoolean()) return;
      int index = combo.getSelectedIndex();
      if (index < 0) return;
      beforeMixed = -1;
      var option = combo.getItemAt(index);
      description.setText(option.description());
      FakeControls.this.commit(commit, option.value());
    }
  }

  private static class ChoiceCombo<T> extends JComboBox<T> {
    ChoiceCombo(ComboBoxModel<T> model) {
      super(model);
    }

    @Override
    public void updateUI() {
      setUI(
          new BasicComboBoxUI() {
            @Override
            protected ComboPopup createPopup() {
              return new ChoicePopup(comboBox);
            }
          });
    }
  }

  private static final class ChoicePopup extends BasicComboPopup {
    private long opening;

    ChoicePopup(JComboBox<Object> combo) {
      super(combo);
    }

    @Override
    public void setVisible(boolean visible) {
      if (!visible) opening++;
      super.setVisible(visible);
    }

    @Override
    protected MouseListener createMouseListener() {
      return pickWithinOpening(super.createMouseListener());
    }

    @Override
    protected MouseListener createListMouseListener() {
      return pickWithinOpening(super.createListMouseListener());
    }

    private MouseListener pickWithinOpening(MouseListener delegate) {
      // Swing's list can deliver a mouse release after its combo popup has closed or reopened.
      return new MouseAdapter() {
        private long pressedIn = -1;

        @Override
        public void mousePressed(MouseEvent event) {
          delegate.mousePressed(event);
          pressedIn = SwingUtilities.isLeftMouseButton(event) && isVisible() ? opening : -1;
        }

        @Override
        public void mouseReleased(MouseEvent event) {
          long pressed = pressedIn;
          pressedIn = -1;
          if (pressed == opening && isVisible() && comboBox.isEnabled())
            delegate.mouseReleased(event);
        }
      };
    }
  }

  private final class ReferenceControl implements Controls.ReferenceList {
    private final JPanel panel = new JPanel(new java.awt.BorderLayout());
    private final DefaultListModel<Controls.Reference> model = new DefaultListModel<>();
    private final JList<Controls.Reference> list = new JList<>(model);
    private final JComboBox<Controls.Reference> candidate =
        new ChoiceCombo<>(new DefaultComboBoxModel<>());
    private final JButton add = new JButton("Add element");
    private final JButton remove = new JButton("Remove element");
    private final JToggleButton pick = new JToggleButton("Pick from view");
    private final JButton cancel = new JButton("Cancel");
    private final JPanel banner = new JPanel(new java.awt.BorderLayout());
    private final JLabel promptLabel = new JLabel();
    private final JLabel message = new JLabel();
    private List<Controls.Reference> value = List.of();
    private List<Controls.Reference> candidates = List.of();
    private Consumer<List<Controls.Reference>> commit = ignored -> {};
    private Consumer<Boolean> pickListener = ignored -> {};
    private Predicate<Controls.Reference> accepts = ignored -> true;
    private String prompt = "Pick an element. Use the arrow keys, then Enter.";
    private @Nullable String disabled;
    private @Nullable String pickDisabled;
    private boolean pending;
    private @Nullable ViewPick viewPick;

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
      cancel.setEnabled(false);
      cancel.addActionListener(event -> endPick());
      banner.add(cancel, java.awt.BorderLayout.EAST);
      banner.setVisible(false);
      panel.add(banner, java.awt.BorderLayout.NORTH);
      panel.add(message, java.awt.BorderLayout.WEST);
      add.addActionListener(event -> addCandidate());
      remove.addActionListener(event -> removeSelected());
      pick.addActionListener(event -> {
        if (open.getAsBoolean()) setPicking(pick.isSelected());
      });
      updateEnabled();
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
      showInvalid(
          panel,
          value.stream()
              .filter(Controls.Reference::missing)
              .findFirst()
              .map(r ->
                  "No element named " + r.name() + " in this site. Choose another or remove it.")
              .orElse(null));
    }

    @Override
    public void setCandidates(List<Controls.Reference> candidates) {
      requireUi.run();
      this.candidates = List.copyOf(candidates);
      candidate.removeAllItems();
      this.candidates.forEach(candidate::addItem);
      updateEnabled();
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
      if (!picking) endPick();
      else if (pick.isEnabled()) startPick();
      else pick.setSelected(false);
    }

    @Override
    public void acceptPicked(Controls.Reference reference) {
      requireUi.run();
      Objects.requireNonNull(reference);
      if (viewPick != null) viewPick.picked(reference);
    }

    @Override
    public void setEmptyMessage(String message) {
      requireUi.run();
      this.message.setText(message);
    }

    @Override
    public void setInvalidMessage(@Nullable String message) {
      requireUi.run();
      this.message.setText(message == null ? "" : message);
      this.message.setVisible(message != null);
      showInvalid(panel, message);
    }

    @Override
    public void setDisabledReason(@Nullable String reason) {
      requireUi.run();
      disabled = reason;
      updateEnabled();
    }

    @Override
    public void setPickDisabledReason(@Nullable String reason) {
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
      if (viewPick != null) return;
      var session = new ViewPick();
      viewPick = session;
      pick.setSelected(true);
      cancel.setEnabled(true);
      banner.setVisible(true);
      var request =
          new Controls.PickRequest(prompt, session::accepts, session::picked, session::cancel);
      Registration registration;
      try {
        registration = Objects.requireNonNull(picker.apply(request));
      } catch (RuntimeException | Error failure) {
        if (viewPick == session) new Failures(failure).run(this::endPick);
        throw failure;
      }
      if (viewPick == session) {
        session.registration = registration;
        session.announceStart();
      } else registration.close();
    }

    private void endPick() {
      var previous = viewPick;
      viewPick = null;
      pick.setSelected(false);
      cancel.setEnabled(false);
      banner.setVisible(false);
      if (previous == null) return;
      if (previous.registration != null) previous.registration.close();
      if (previous.announced && open.getAsBoolean()) pickListener.accept(false);
    }

    private final class ViewPick {
      private @Nullable Registration registration;
      private boolean announced;
      private boolean delivering;

      boolean accepts(Controls.Reference reference) {
        return canDeliver() && accepts.test(reference) && canDeliver();
      }

      private boolean canDeliver() {
        return viewPick == this && open.getAsBoolean() && pick.isEnabled() && !delivering;
      }

      void picked(Controls.Reference reference) {
        if (!canDeliver()) return;
        announceStart();
        if (!accepts(reference)) return;
        delivering = true;
        try {
          addReference(reference);
        } finally {
          cancel();
        }
      }

      void cancel() {
        if (viewPick != this) return;
        if (open.getAsBoolean()) announceStart();
        if (viewPick == this) endPick();
      }

      void announceStart() {
        // The host can cancel or complete a pick before returning its registration.
        if (announced) return;
        announced = true;
        pickListener.accept(true);
      }
    }

    private void addCandidate() {
      if (!open.getAsBoolean() || !add.isEnabled() || candidate.getSelectedIndex() < 0) return;
      addReference(candidate.getItemAt(candidate.getSelectedIndex()));
    }

    private void addReference(Controls.Reference reference) {
      var next = new ArrayList<>(value);
      next.add(reference);
      setReferences(next);
      FakeControls.this.commit(commit, value);
    }

    private void removeSelected() {
      if (!open.getAsBoolean() || !remove.isEnabled() || list.getSelectedIndex() < 0) return;
      var next = new ArrayList<>(value);
      next.remove(list.getSelectedIndex());
      setReferences(next);
      FakeControls.this.commit(commit, value);
    }

    private void updateEnabled() {
      boolean enabled = disabled == null && !pending;
      list.setEnabled(enabled);
      candidate.setEnabled(enabled && !candidates.isEmpty());
      if (!candidate.isEnabled()) candidate.hidePopup();
      add.setEnabled(enabled && !candidates.isEmpty());
      remove.setEnabled(enabled);
      pick.setEnabled(enabled && pickDisabled == null);
      add.setToolTipText(disabled);
      pick.setToolTipText(disabled == null ? pickDisabled : disabled);
      if (!pick.isEnabled()) endPick();
    }
  }

  private final class Line implements Controls.TextField {
    private final JTextField input = new JTextField();
    private Consumer<String> commit = ignored -> {};
    private @Nullable String committed;
    private @Nullable String invalid;
    private @Nullable String disabled;

    Line(String name, String value) {
      input.getAccessibleContext().setAccessibleName(name);
      input.setText(Objects.requireNonNull(value));
      committed = input.getText();
      input.addActionListener(event -> submit());
      watch(input);
    }

    private void submit() {
      if (!open.getAsBoolean() || !input.isEnabled() || input.getText().equals(committed)) return;
      setInvalidMessage(null);
      committed = input.getText();
      FakeControls.this.commit(commit, committed);
    }

    @Override
    public JComponent component() {
      requireUi.run();
      return input;
    }

    @Override
    public String value() {
      requireUi.run();
      return input.getText();
    }

    @Override
    public void onCommit(Consumer<String> listener) {
      requireUi.run();
      commit = Objects.requireNonNull(listener);
    }

    @Override
    public void setValue(String value) {
      requireUi.run();
      input.setText(Objects.requireNonNull(value));
      committed = input.getText();
      setInvalidMessage(null);
    }

    @Override
    public void setInvalidMessage(@Nullable String message) {
      requireUi.run();
      invalid = message;
      if (message != null) committed = null;
      input.putClientProperty("JComponent.outline", message == null ? null : "error");
      input.getAccessibleContext().setAccessibleDescription(message);
      showInvalid(input, message);
    }

    @Override
    public @Nullable String invalidMessage() {
      requireUi.run();
      return invalid;
    }

    @Override
    public void setDisabledReason(@Nullable String reason) {
      requireUi.run();
      disabled = reason;
      input.setEnabled(reason == null);
      input.setToolTipText(reason);
    }

    @Override
    public @Nullable String disabledReason() {
      requireUi.run();
      return disabled;
    }
  }

  private final class Row implements Controls.FormRow {
    private final JPanel panel = new JPanel(new java.awt.BorderLayout());
    private final JLabel label;
    private final JLabel message = new JLabel();
    private @Nullable JComponent meta;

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
    public void setMeta(@Nullable JComponent component) {
      requireUi.run();
      if (meta != null) panel.remove(meta);
      meta = component;
      if (component != null) panel.add(component, java.awt.BorderLayout.EAST);
    }

    @Override
    public void setMessage(@Nullable String message) {
      requireUi.run();
      this.message.setText(message == null ? "" : message);
    }
  }
}
