package org.assemblyengine.studio.forms;

import java.awt.BorderLayout;
import java.awt.Component;
import java.util.function.Consumer;
import java.util.function.LongFunction;
import java.util.function.Supplier;
import javax.swing.JComponent;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.shapes.ElementShapes.LevelId;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.shapes.LevelValidation;
import org.assemblyengine.studio.shapes.ShapeDrawing;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.ui.kit.NumberField;
import org.jspecify.annotations.Nullable;

/// Translates declaration bounds and level checks into the numeric kit's display and validation.
final class MemberNumberInputs {
  private final @Nullable ShapeDrawing drawing;
  private final Supplier<@Nullable Span> bounds;
  private final boolean staged;

  MemberNumberInputs(
      @Nullable ShapeDrawing drawing, Supplier<@Nullable Span> bounds, boolean staged) {
    this.drawing = drawing;
    this.bounds = bounds;
    this.staged = staged;
  }

  NumberField create(MemberInputs.Binding binding) {
    var field = binding.field;
    var presentation = field.presentation();
    var value = field.effective();
    var unit = presentation.unit().orElse("");
    var number =
        field.type() == MemberType.INTEGER
            ? new NumberField(
                presentation.label(),
                value instanceof MemberValue.IntegerValue n ? n.value() : 0,
                unit)
            : NumberField.ratio(
                presentation.label(),
                value instanceof MemberValue.NumberValue n ? n.spelling() : "0",
                unit);
    var input = number.input();
    input.setName(field.name());
    input.putClientProperty("studio.numberField", number);
    if (value == null) number.setUnset();
    if (binding.disabledReason() != null) number.setDisabledReason(binding.disabledReason());
    applyDeclaredRange(number, field);
    configureSubmission(number, binding);
    return number;
  }

  private static void applyDeclaredRange(NumberField number, MemberInputs.Field field) {
    var presentation = field.presentation();
    var minimum = presentation.minimum().orElse(null);
    var maximum = presentation.maximum().orElse(null);
    if (minimum == null || maximum == null) return;
    if (field.type() == MemberType.INTEGER) {
      long low = ((MemberValue.IntegerValue) minimum).value();
      long high = ((MemberValue.IntegerValue) maximum).value();
      number.setRange(low, high, openRangeRefusal(low, high));
    } else {
      number.setRatioRange(
          ((MemberValue.NumberValue) minimum).spelling(),
          ((MemberValue.NumberValue) maximum).spelling());
    }
  }

  /// A kind often declares the integer storage limit as its other bound. The row's hint then reads
  /// "At least 1", so the refusal names the same single bound instead of 2147483647. A number past
  /// the storage limit is told only which way to go.
  ///
  /// @return null when both bounds are real, so the field's own "from … to …" refusal stands
  private static @Nullable LongFunction<String> openRangeRefusal(long low, long high) {
    boolean noFloor = low == Integer.MIN_VALUE || low == Long.MIN_VALUE;
    boolean noCeiling = high == Integer.MAX_VALUE || high == Long.MAX_VALUE;
    if (noFloor == noCeiling) return null;
    String tooSmall = noFloor ? "Enter a larger number." : "Enter at least " + low + ".";
    String tooLarge = noCeiling ? "Enter a smaller number." : "Enter at most " + high + ".";
    return value -> value < low ? tooSmall : tooLarge;
  }

  private static void configureSubmission(NumberField number, MemberInputs.Binding binding) {
    Consumer<MemberValue> submit =
        next -> {
          if (!binding.isOpen()) return;
          if (next != null
              && ValueControl.outsideLimits(
                  next,
                  binding.field.presentation(),
                  reason -> {
                    number.setInvalidMessage(reason);
                    binding.refuse(reason);
                  })) return;
          binding.submit(number.input(), null, next);
        };
    number.onCommit(value -> submit.accept(new MemberValue.IntegerValue(value)));
    number.onRatioCommit(value -> submit.accept(new MemberValue.NumberValue(value)));
    if (binding.field.optional()) number.onEmpty(() -> submit.accept(null));
    number.addPropertyChangeListener("kit.restore", event -> binding.clearRefusal());
    if (binding.staged()) {
      number.addPropertyChangeListener(
          "kit.invalidMessage", event -> binding.stageValidity(number.invalidMessage() == null));
      number.onEdit(() -> {
        if (binding.isOpen()) number.commit();
      });
    }
  }

  LevelConstraints.Result check(MemberInputs.Field field, MemberValue value) {
    return LevelConstraints.check(value, bounds.get(), field.address(), drawing, staged);
  }

  @Nullable LevelField levelField(JComponent editor, MemberInputs.Field field, boolean indent) {
    if (!field.vertical()) return null;
    var number = editor instanceof NumberField input ? input : null;
    var note =
        field.written() != null && drawing != null && !staged
            ? LevelNote.create(field.address(), indent)
            : null;
    if (number == null && note == null) return null;
    var address = field.address();
    var id = new LevelId(address.member(), address.row(), address.field());
    return new LevelField(
        note == null ? null : note.row(),
        () -> {
          // The display range, draft refusal and note share this answer. Submission checks again.
          var check =
              drawing != null && !staged
                  ? drawing.reachableLevels(id)
                  : new ShapeDrawing.LevelCheck(false, null);
          if (note != null) note.show(check);
          if (number != null) publishLevelRange(number, field, bounds.get(), check);
        });
  }

  record LevelField(@Nullable JComponent note, Runnable refresh) {}

  private static void publishLevelRange(
      NumberField number,
      MemberInputs.Field field,
      @Nullable Span bounds,
      ShapeDrawing.LevelCheck check) {
    var range =
        field.type() == MemberType.INTEGER
            ? LevelConstraints.range(bounds, field.presentation(), check)
            : null;
    number.setRangeValidation(
        range == null ? null : new NumberField.WholeRange(range.low(), range.high()),
        text -> publishedRefusal(field.type(), text, bounds, check));
  }

  private static @Nullable String publishedRefusal(
      MemberType type, String text, @Nullable Span bounds, ShapeDrawing.LevelCheck check) {
    if (type == MemberType.INTEGER) {
      long level;
      try {
        level = NumberField.parse(text);
      } catch (IllegalArgumentException incomplete) {
        return null;
      }
      return LevelConstraints.outsideRange(level, bounds, check);
    }
    var level = LevelConstraints.parseInput(type, text.strip());
    if (level == null) return null;
    String outside = ShapeNumbers.outsideY(level, bounds);
    return outside != null ? outside : LevelValidation.refusal(level, check.reach());
  }

  private record LevelNote(StudioPanel row, Prose unchecked, Prose none) {
    static LevelNote create(ShapeId address, boolean indent) {
      var unchecked = Prose.small("", "text-secondary");
      unchecked.setFocusable(false);
      unchecked.setName("unchecked-" + MemberInputs.suffix(address));
      var none = Prose.small("", "danger-text");
      none.setFocusable(false);
      none.setName("no-level-" + MemberInputs.suffix(address));
      var holder = new StudioPanel(new BorderLayout());
      holder.setOpaque(false);
      holder.add(unchecked, BorderLayout.NORTH);
      holder.add(none, BorderLayout.SOUTH);
      if (indent) holder.setBorder(Ui.pad(0, StudioTheme.px("space-24"), 0, 0));
      holder.setAlignmentX(Component.LEFT_ALIGNMENT);
      return new LevelNote(holder, unchecked, none);
    }

    void show(ShapeDrawing.LevelCheck check) {
      String reason =
          check.reach() instanceof Contributions.UncheckedLevel unverified
              ? unverified.reason()
              : check.hasProvider() && check.reach() == null ? LevelValidation.UNCHECKED : "";
      String noLevel =
          check.reach() instanceof Contributions.NoLevel ? LevelValidation.text(check.reach()) : "";
      showText(unchecked, reason);
      showText(none, noLevel);
      row.setVisible(!reason.isEmpty() || !noLevel.isEmpty());
    }

    private static void showText(Prose note, String message) {
      note.setText(message);
      note.getAccessibleContext().setAccessibleName(message);
      note.setVisible(!message.isEmpty());
    }
  }
}
