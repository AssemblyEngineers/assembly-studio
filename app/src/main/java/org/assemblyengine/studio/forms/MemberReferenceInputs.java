package org.assemblyengine.studio.forms;

import java.awt.Component;
import java.awt.Container;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import javax.swing.JComponent;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.ui.kit.PicturePicker;
import org.assemblyengine.studio.ui.kit.ReferenceList;

/// Owns reference candidates, the keyboard target and the current viewport pick for these rows.
final class MemberReferenceInputs {
  record Options(
      List<String> elements,
      Map<String, ReferenceList.Reference> details,
      MemberForm.SettingPictures pictures,
      BiFunction<Consumer<String>, Runnable, Registration> picker) {}

  private final Options options;
  private ReferenceList active;
  private Pick pick;
  private boolean open = true;

  private static final class Pick {
    final ReferenceList target;
    Registration registration;

    Pick(ReferenceList target) {
      this.target = target;
    }
  }

  MemberReferenceInputs(Options options) {
    this.options = options;
  }

  ReferenceList active() {
    return active;
  }

  void clearTarget() {
    active = null;
  }

  void close() {
    open = false;
    clearTarget();
    releasePick();
  }

  JComponent element(MemberInputs.Binding binding) {
    var field = binding.field;
    var images = options.pictures().forSetting(field.member().name()).orElse(null);
    if (images == null || options.elements().isEmpty()) return list(binding);
    var value = field.referenceValue();
    String current =
        value instanceof MemberValue.TextValue text && !text.text().isEmpty() ? text.text() : null;
    var choices = new ArrayList<PicturePicker.Choice>();
    for (var element : options.elements())
      choices.add(new PicturePicker.Choice(element, element, images.apply(element)));
    // Keep a missing written element selected and marked, just as the reference list does.
    if (current != null && !options.elements().contains(current))
      choices.add(new PicturePicker.Choice(current, current, Optional.empty(), true));
    var picker = new PicturePicker(field.presentation().label(), choices, current);
    picker.setName(field.name());
    if (binding.disabledReason() != null) picker.setDisabledReason(binding.disabledReason());
    picker.onCommit(valueToSave -> {
      if (!binding.isOpen()) return;
      binding.edited(picker);
      binding.submit(null, picker, new MemberValue.TextValue(valueToSave));
    });
    return picker;
  }

  ReferenceList list(MemberInputs.Binding binding) {
    var field = binding.field;
    var references = new ReferenceList(field.presentation().label());
    references.setName(field.name());
    references.setPickPrompt(pickPrompt(field.presentation()));
    references.setCandidates(options.elements().stream().map(this::reference).toList());
    references.setReferences(names(field.referenceValue()).stream().map(this::reference).toList());
    if (binding.disabledReason() != null) references.setDisabledReason(binding.disabledReason());
    references.setPickDisabledReason(options.picker() == null ? "The view is unavailable." : null);
    references.onCommit(values -> submit(binding, references, values));
    references.onPick(picking -> {
      if (binding.isOpen()) setPicking(references, picking);
    });
    return references;
  }

  private static List<String> names(MemberValue value) {
    return switch (value) {
      case MemberValue.ElementsValue list -> list.names();
      case MemberValue.TextValue text when !text.text().isEmpty() -> List.of(text.text());
      case null, default -> List.of();
    };
  }

  private static void submit(
      MemberInputs.Binding binding,
      ReferenceList references,
      List<ReferenceList.Reference> values) {
    if (!binding.isOpen()) return;
    binding.edited(references);
    var field = binding.field;
    boolean multiple = field.written() instanceof MemberValue.ElementsValue;
    var nextNames = values.stream().map(ReferenceList.Reference::name).toList();
    MemberValue next =
        multiple
            ? new MemberValue.ElementsValue(nextNames)
            : nextNames.isEmpty()
                ? field.optional() ? null : new MemberValue.TextValue("")
                : new MemberValue.TextValue(nextNames.getLast());
    var shown = multiple || values.isEmpty() ? values : List.of(values.getLast());
    references.putClientProperty(
        "studio.acceptReference", (Runnable) () -> references.setReferences(shown));
    binding.submit(null, references, next);
    if (binding.staged() && binding.isOpen()) references.setReferences(shown);
  }

  private void setPicking(ReferenceList target, boolean picking) {
    if (!picking) {
      if (pick != null && pick.target == target) releasePick();
      return;
    }
    if (options.picker() == null) return;
    if (pick != null && pick.target == target) return;
    if (pick != null) pick.target.setPicking(false);
    startPick(target);
  }

  private void startPick(ReferenceList target) {
    // The provider may complete or trigger a rebuild before returning its registration.
    var requested = new Pick(target);
    pick = requested;
    var registration =
        options
            .picker()
            .apply(
                name -> {
                  if (pick == requested) target.acceptPicked(reference(name));
                },
                () -> {
                  if (pick == requested) target.setPicking(false);
                });
    if (pick == requested) requested.registration = registration;
    else if (registration != null) registration.close();
  }

  private void releasePick() {
    var previous = pick;
    pick = null;
    if (previous != null && previous.registration != null) previous.registration.close();
  }

  private ReferenceList.Reference reference(String name) {
    var detail = options.details().get(name);
    return detail != null
        ? detail
        : new ReferenceList.Reference(name, "", "", !options.elements().contains(name));
  }

  void trackTarget(Component component, ReferenceList references) {
    component.addFocusListener(
        new FocusAdapter() {
          @Override
          public void focusGained(FocusEvent event) {
            if (open) active = references;
          }
        });
    component.addMouseListener(
        new MouseAdapter() {
          @Override
          public void mousePressed(MouseEvent event) {
            if (open) active = references;
          }
        });
    if (component instanceof Container container)
      for (var child : container.getComponents()) trackTarget(child, references);
  }

  private static String pickPrompt(MemberPresentation presentation) {
    String kind =
        presentation.singular().filter(value -> !value.isBlank()).orElse("element").strip();
    String noun = kind.toLowerCase(Locale.ROOT);
    boolean vowel = "aeiou".indexOf(noun.charAt(0)) >= 0;
    return "Pick " + (vowel ? "an " : "a ") + noun + ".";
  }
}
