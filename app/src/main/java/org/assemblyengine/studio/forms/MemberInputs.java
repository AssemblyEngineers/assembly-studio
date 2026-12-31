package org.assemblyengine.studio.forms;

import java.awt.Component;
import java.awt.Container;
import java.awt.event.ItemEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JTextField;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.kit.DataFileField;
import org.assemblyengine.studio.ui.kit.DescribedMenu;
import org.assemblyengine.studio.ui.kit.NumberField;
import org.assemblyengine.studio.ui.kit.PicturePicker;
import org.assemblyengine.studio.ui.kit.ReferenceList;
import org.assemblyengine.studio.ui.kit.SegmentedChoice;
import org.jspecify.annotations.Nullable;

/// Owns the input bindings for one set of Inspector rows. Closing it detaches the callbacks before
/// a rebuild can deliver focus or document events from the outgoing Swing controls.
final class MemberInputs {
  record Field(
      Member member,
      ShapeId address,
      MemberPresentation presentation,
      MemberType type,
      List<String> words,
      @Nullable MemberValue written,
      Optional<MemberValue> siteDefault,
      boolean optional,
      boolean enabled) {

    static Field scalar(
        Member member,
        MemberPresentation presentation,
        @Nullable MemberValue written,
        Optional<MemberValue> siteDefault,
        boolean enabled) {
      return new Field(
          member,
          new ShapeId(member.name(), -1, null),
          presentation,
          member.type(),
          member.words(),
          written,
          siteDefault,
          written == null,
          enabled);
    }

    static Field record(
        Member member,
        int row,
        Member.Field field,
        MemberPresentation presentation,
        @Nullable MemberValue written,
        boolean enabled) {
      return new Field(
          member,
          new ShapeId(member.name(), row, field.name()),
          presentation,
          field.type(),
          field.words(),
          written,
          Optional.empty(),
          !field.required(),
          enabled);
    }

    String name() {
      return fieldName(address);
    }

    boolean vertical() {
      return presentation.coordinate().filter("y"::equals).isPresent();
    }

    @Nullable MemberValue effective() {
      return Optional.ofNullable(written)
          .or(presentation::inheritedValue)
          .or(() -> siteDefault)
          .or(presentation::defaultValue)
          .orElse(null);
    }

    @Nullable MemberValue referenceValue() {
      return Optional.ofNullable(written).or(presentation::inheritedValue).orElse(null);
    }
  }

  record Edit(
      ShapeId address,
      @Nullable JTextField text,
      @Nullable JComponent kit,
      @Nullable MemberValue value,
      boolean unchecked) {
    static Edit setting(Member member, @Nullable MemberValue value) {
      return new Edit(new ShapeId(member.name(), -1, null), null, null, value, false);
    }

    Edit withValue(MemberValue next) {
      return new Edit(address, text, kit, next, unchecked);
    }
  }

  interface Observer {
    void edited(Member member, Component component);

    /// Whether the form has a write in flight.
    boolean writing();

    void refused(ShapeId address, @Nullable String message);

    void stageValidity(String name, boolean valid);
  }

  private final boolean staged;
  private final Function<Member, @Nullable String> unavailable;
  private final Consumer<String> actions;
  private final Observer observer;
  private final MemberNumberInputs numbers;
  private final MemberShapeInputs shapes;
  final MemberReferenceInputs references;
  final MemberFileInputs files;
  private boolean open = true;

  MemberInputs(
      boolean staged,
      Function<Member, @Nullable String> unavailable,
      Consumer<String> actions,
      Observer observer,
      MemberNumberInputs numbers,
      MemberShapeInputs shapes,
      MemberForm.References references) {
    this.staged = staged;
    this.unavailable = unavailable;
    this.actions = actions;
    this.observer = observer;
    this.numbers = numbers;
    this.shapes = shapes;
    this.references = new MemberReferenceInputs(references);
    files = new MemberFileInputs(references.files(), observer::writing);
  }

  boolean isOpen() {
    return open;
  }

  void close() {
    open = false;
    references.close();
    files.close();
  }

  JComponent create(Field field, Supplier<MemberValue> written, Consumer<Edit> save) {
    return create(field, written, save, false);
  }

  JComponent create(
      Field field, Supplier<MemberValue> written, Consumer<Edit> save, boolean copyable) {
    var binding = new Binding(field, save);
    var control =
        switch (field.type()) {
          case INTEGER, NUMBER -> numbers.create(binding);
          case CHOICE -> choice(binding);
          case ELEMENT -> references.element(binding);
          case ELEMENTS -> references.list(binding);
          default ->
              ValueControl.create(
                  field.name(),
                  field.presentation(),
                  field.type(),
                  field.written(),
                  field.optional(),
                  binding.disabledReason() == null
                      ? ValueControl.Mode.EDIT
                      : copyable ? ValueControl.Mode.COPY : ValueControl.Mode.DISPLAY,
                  staged,
                  (text, next) -> {
                    if (field.type() == MemberType.DATA_FILE
                        && !files.takes(field.member().name(), next, written.get())) return;
                    binding.submit(text, null, next);
                  },
                  binding::refuse);
        };
    if (field.type() == MemberType.DATA_FILE) control = files.around(binding, control);
    if (!(control instanceof ReferenceList)) trackEdits(control, field.member());
    bindText(control, binding, written);
    return control;
  }

  /// A box's or point list's coordinate editor. Its commits stop when these inputs close.
  JComponent shape(
      MemberShapeInputs.Shape shape, MemberShapeInputs.Rows rows, Consumer<Edit> save) {
    return shapes.create(shape, rows, this::isOpen, save);
  }

  ReferenceList referenceList(Field field, Consumer<Edit> save) {
    return references.list(new Binding(field, save));
  }

  @Nullable JComponent bindLevel(
      JComponent editor, Field field, boolean indent, Consumer<Runnable> refreshOnAvailability) {
    var level = numbers.levelField(editor, field, indent);
    if (level == null) return null;
    refreshOnAvailability.accept(() -> {
      if (open) level.refresh().run();
    });
    return level.note();
  }

  JComponent repairChoice(Field field, MemberForm.ChoiceRepair repair) {
    var menu = choiceMenu(field, field.words(), null);
    menu.setInvalidMessage(repair.message());
    menu.onCommit(value -> {
      if (open && field.words().contains(value)) repair.choose().accept(value);
    });
    return menu;
  }

  private JComponent choice(Binding binding) {
    var field = binding.field;
    String selected = field.effective() instanceof MemberValue.TextValue text ? text.text() : null;
    var words = new ArrayList<>(field.words());
    if (selected != null && !words.contains(selected)) words.add(selected);
    if (shortChoice(field.presentation(), words)) {
      var options =
          words.stream()
              .map(word ->
                  new SegmentedChoice.Option<>(
                      word, field.presentation().choiceLabel(word), description(field, word)))
              .toList();
      var choice =
          new SegmentedChoice<>(
              field.presentation().label(),
              options,
              selected == null ? words.getFirst() : selected);
      choice.setName(field.name());
      if (selected == null) choice.setUnset();
      if (binding.disabledReason() != null) choice.setDisabledReason(binding.disabledReason());
      choice.onCommit(value -> binding.submit(null, choice, new MemberValue.TextValue(value)));
      return choice;
    }
    var menu = choiceMenu(field, words, selected);
    if (binding.disabledReason() != null) menu.setDisabledReason(binding.disabledReason());
    menu.onCommit(value -> binding.submit(null, menu, new MemberValue.TextValue(value)));
    return menu;
  }

  private static boolean shortChoice(MemberPresentation presentation, List<String> words) {
    if (words.size() < 2 || words.size() > 3) return false;
    var metrics = new JLabel().getFontMetrics(StudioTheme.font("ui-body"));
    int width =
        words.stream().map(presentation::choiceLabel).mapToInt(metrics::stringWidth).sum()
            + words.size() * StudioTheme.px("space-16");
    return width <= StudioTheme.px("inspector-label-max-width");
  }

  private static DescribedMenu<String> choiceMenu(
      Field field, List<String> words, @Nullable String selected) {
    var options =
        words.stream()
            .map(word ->
                new DescribedMenu.Option<>(
                    word, field.presentation().choiceLabel(word), description(field, word)))
            .toList();
    var menu =
        new DescribedMenu<>(
            field.presentation().label(), options, selected == null ? words.getFirst() : selected);
    menu.setName(field.name());
    menu.combo().setName(field.name());
    if (selected == null) menu.setUnset();
    return menu;
  }

  private static String description(Field field, String word) {
    return field
        .presentation()
        .choice(word)
        .flatMap(MemberPresentation.Choice::description)
        .orElse("");
  }

  void trackEdits(Component component, Member member) {
    if (component instanceof SegmentedChoice<?> choice) {
      choice.addPropertyChangeListener("kit.edit", event -> edited(member, choice));
    } else if (component instanceof JTextField text) {
      ValueControl.listenText(text, () -> edited(member, text));
    } else if (component instanceof JComboBox<?> choice) {
      choice.addItemListener(event -> {
        if (event.getStateChange() == ItemEvent.SELECTED) edited(member, choice);
      });
    } else if (component instanceof Container container) {
      for (var child : container.getComponents()) trackEdits(child, member);
    }
  }

  private void edited(Member member, Component component) {
    if (open) observer.edited(member, component);
  }

  private void bindText(JComponent component, Binding binding, Supplier<MemberValue> written) {
    if (staged || !(focusTarget(component) instanceof JTextField text)) return;
    ValueControl.designUndo(
        text,
        () -> {
          return ValueControl.text(written.get());
        },
        action -> {
          if (open) actions.accept(action);
        });
    if (component instanceof NumberField number) {
      number.onEdit(() -> {
        if (open) number.validateDraft();
      });
    } else if (binding.field.vertical()) {
      ValueControl.listenText(
          text,
          () -> {
            if (!open) return;
            var value = LevelConstraints.parseInput(binding.field.type(), text.getText());
            report(
                binding.field.address(),
                value == null ? null : numbers.check(binding.field, value).refusal());
          });
    }
  }

  void report(ShapeId address, @Nullable String message) {
    if (open) observer.refused(address, message);
  }

  static String suffix(ShapeId address) {
    return address.member() + "-" + address.row() + "-" + address.field();
  }

  static String fieldName(ShapeId address) {
    return "field-" + (address.field() == null ? address.member() : suffix(address));
  }

  /// The name of the control for one block property of a cells element.
  static String fieldName(String property) {
    return "field-properties-" + property;
  }

  /// Where focus that Studio moves into `control` goes. Unlike [#focusTarget], it never stands on a
  /// tile that was not picked, where Return would write its element.
  static @Nullable JComponent landing(@Nullable JComponent control) {
    if (control == null) return null;
    return control instanceof PicturePicker picker ? picker.landing() : focusTarget(control);
  }

  static JComponent focusTarget(JComponent field) {
    if (field instanceof DataFileField file) return file.input();
    if (field instanceof NumberField number) return number.input();
    if (field instanceof DescribedMenu<?> menu) return menu.combo();
    if (field instanceof SegmentedChoice<?> choice) return choice.focusTarget();
    if (field instanceof ReferenceList references) return references.focusTarget();
    if (field instanceof PicturePicker picker) return picker.focusTarget();
    if (field instanceof BlockPropertyRows rows) return rows.focusTarget();
    return field;
  }

  static void pending(@Nullable JComponent field, boolean pending) {
    if (field instanceof SegmentedChoice<?> choice) choice.setPending(pending);
    else if (field instanceof DescribedMenu<?> menu) menu.setPending(pending);
    else if (field instanceof ReferenceList references) references.setPending(pending);
    else if (field instanceof PicturePicker picker) picker.setPending(pending);
    else if (field instanceof BlockPropertyRows rows) rows.setPending(pending);
  }

  final class Binding {
    final Field field;
    private final Consumer<Edit> save;

    private Binding(Field field, Consumer<Edit> save) {
      this.field = field;
      this.save = save;
    }

    boolean isOpen() {
      return open;
    }

    boolean staged() {
      return staged;
    }

    @Nullable String disabledReason() {
      var disabledReason = unavailable.apply(field.member());
      return field.enabled()
          ? disabledReason
          : disabledReason == null ? "This setting cannot be edited now." : disabledReason;
    }

    void edited(Component component) {
      MemberInputs.this.edited(field.member(), component);
    }

    void refuse(String message) {
      if (!open) return;
      report(field.address(), message);
      stageValidity(false);
    }

    void clearRefusal() {
      report(field.address(), null);
    }

    void stageValidity(boolean valid) {
      if (open && staged) observer.stageValidity(field.name(), valid);
    }

    void submit(@Nullable JTextField text, @Nullable JComponent kit, @Nullable MemberValue next) {
      if (!open) return;
      var validation = next != null && field.vertical() ? numbers.check(field, next) : null;
      if (validation != null && validation.refusal() != null) {
        if (text != null
            && text.getClientProperty("studio.numberField") instanceof NumberField number)
          number.refuseRange(validation.refusal());
        report(field.address(), validation.refusal());
        return;
      }
      save.accept(
          new Edit(field.address(), text, kit, next, validation != null && validation.unchecked()));
    }
  }
}
