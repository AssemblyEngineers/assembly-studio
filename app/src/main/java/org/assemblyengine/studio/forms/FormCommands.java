package org.assemblyengine.studio.forms;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiPredicate;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.shapes.ShapeDrawing;
import org.assemblyengine.studio.ui.kit.ReferenceList;
import org.jspecify.annotations.Nullable;

/// The palette commands of a form's settings, and the selection they act on.
///
/// A command acts on the Inspector's exact selection, which may be a setting, a row or a record
/// field. A shorter list can reuse the index of a removed row, so shortening a list moves a row
/// selection in it back to the whole setting.
final class FormCommands {
  /// What a command changes in the form.
  interface Edits {
    /// Sends a new value for the whole setting.
    void change(Member member, @Nullable MemberValue next);

    /// Sends a record list with one field of the target's row changed; null removes the field.
    void changeField(ActionTarget target, @Nullable MemberValue next);

    void endDraft(SettingDraft.Ending ending);

    /// The reference list that commands act on now, or null.
    @Nullable ReferenceList activeReference();

    /// The command `id` of the data file control of `member`, or null when it has none now.
    @Nullable Runnable fileCommand(Member member, String id);

    /// The person chose what commands act on.
    void targeted();
  }

  /// The address is the Inspector's exact selection. Its preview geometry may have another address.
  record ActionTarget(Member member, ShapeId address) {
    int row() {
      return address.row();
    }

    boolean existsIn(@Nullable MemberValue value) {
      if (row() < 0) return row() == -1 && address.field() == null;
      return hasRow(value) && (address.field() == null || field() != null);
    }

    boolean hasRow(@Nullable MemberValue value) {
      return row() >= 0 && row() < FormValues.rowCount(value);
    }

    Member.@Nullable Field removableField(@Nullable MemberValue value) {
      var field = field();
      return field != null
              && !field.required()
              && FormValues.recordAt(value, row()).containsKey(field.name())
          ? field
          : null;
    }

    Member.@Nullable Field missingShapeField(@Nullable MemberValue value) {
      var field = field();
      return field != null
              && ShapeAddresses.spatial(field.type())
              && value instanceof MemberValue.RecordsValue
              && hasRow(value)
              && !FormValues.recordAt(value, row()).containsKey(field.name())
          ? field
          : null;
    }

    private Member.@Nullable Field field() {
      return address.field() == null ? null : FormValues.declaredField(member, address.field());
    }
  }

  /// A choice lives for one query or dispatch. Reading its label never checks the view or builds
  /// the next collection value.
  record FormAction(@Nullable String label, Supplier<Runnable> resolve) {
    static FormAction ready(Runnable command) {
      return ready(null, command);
    }

    static FormAction ready(@Nullable String label, Runnable command) {
      return new FormAction(label, () -> command);
    }

    static FormAction deferred(Supplier<Runnable> resolve) {
      return new FormAction(null, resolve);
    }

    FormAction when(BooleanSupplier available) {
      return new FormAction(label, () -> available.getAsBoolean() ? resolve.get() : null);
    }
  }

  private final FormValues values;
  private final ShapeAddresses addresses;
  private final @Nullable ShapeDrawing drawing;
  private final MemberForm.EditAvailability availability;
  private final BooleanSupplier canEditValues;
  private final RequiredSetup setup;
  private final Supplier<List<String>> elements;
  private final Edits edits;
  private @Nullable ActionTarget activeTarget;

  /// @param drawing the drawing tool, or null when the form has none
  /// @param elements the elements a reference list can name
  FormCommands(
      FormValues values,
      ShapeAddresses addresses,
      @Nullable ShapeDrawing drawing,
      MemberForm.EditAvailability availability,
      BooleanSupplier canEditValues,
      RequiredSetup setup,
      Supplier<List<String>> elements,
      Edits edits) {
    this.values = values;
    this.addresses = addresses;
    this.drawing = drawing;
    this.availability = availability;
    this.canEditValues = canEditValues;
    this.setup = setup;
    this.elements = elements;
    this.edits = edits;
  }

  /// Sets what commands act on; null leaves them nothing selected.
  void target(@Nullable ActionTarget selection) {
    edits.targeted();
    activeTarget = selection;
  }

  /// The target at an address that exists in the current values, or null.
  @Nullable ActionTarget at(@Nullable ShapeId address) {
    var member = values.member(address);
    if (address == null || member == null) return null;
    var target = new ActionTarget(member, address);
    return target.existsIn(values.value(member)) ? target : null;
  }

  /// Carries the selection over from the form this one replaces, when it still means the same.
  void restore(FormCommands previous, FormValues previousValues) {
    var selection = previous.activeTarget;
    if (selection == null) return;
    var member = values.matchingMember(selection.member());
    if (member == null || !(values.visible(member) || setup.staging() && setup.requires(member)))
      return;
    var address = selection.address();
    // A replacement cannot prove which row an index now denotes if the list changed.
    if (selection.row() >= 0
        && !Objects.requireNonNull(previousValues.textBinding(address)) // It had this member.
            .matches(values.textBinding(address))) address = new ShapeId(member.name(), -1, null);
    activeTarget = new ActionTarget(member, address);
  }

  void expireShortenedList(Member member, @Nullable MemberValue next) {
    // A shorter list can reuse the index of a removed row. The next row command needs a selection.
    if (activeTarget != null
        && activeTarget.member() == member
        && activeTarget.row() >= 0
        && FormValues.rowCount(next) < values.rowCount(member))
      target(new ActionTarget(member, new ShapeId(member.name(), -1, null)));
  }

  boolean canSet(@Nullable Member member) {
    return member != null
        && canEditTarget(member)
        && availability.unavailable(member.name(), false) == null;
  }

  private boolean canEditTarget(@Nullable Member member) {
    return member != null
        && canEditValues.getAsBoolean()
        && (!setup.staging() || setup.requires(member));
  }

  private boolean canRemove(Member member) {
    return canEditTarget(member) && availability.unavailable(member.name(), true) == null;
  }

  /// The command `id` on the current selection, or null when no setting command has that id.
  @Nullable FormAction choice(String id) {
    var target = activeTarget;
    return switch (id) {
      case "inspector.addReference",
          "inspector.removeReference",
          "inspector.pickReference",
          "inspector.cancelPick" ->
          referenceChoice(id, target);
      case "inspector.chooseFile", "inspector.openFile", "inspector.browseFile" ->
          fileChoice(id, target);
      case "inspector.cancelSettingDraft" -> cancelDraftChoice(target);
      case "inspector.removeSetting" -> removeSettingChoice(target, false);
      case "inspector.removeSiteSetting" -> removeSettingChoice(target, true);
      case "inspector.removeField" -> removeFieldChoice(target, true);
      case "inspector.resetToSite" -> resetToSiteChoice(target);
      case "inspector.removeRow" -> removeRowChoice(target);
      case "inspector.addRow" -> addRowChoice(target);
      case "inspector.addShape" -> addShapeChoice(target);
      default -> spatialChoice(id, target);
    };
  }

  private FormAction referenceChoice(String id, @Nullable ActionTarget target) {
    return FormAction.deferred(() -> {
      if (!(target == null ? canEditValues.getAsBoolean() : canSet(target.member()))) return null;
      var reference = edits.activeReference();
      return reference != null && reference.canRunAction(id) ? () -> reference.runAction(id) : null;
    });
  }

  private @Nullable FormAction fileChoice(String id, @Nullable ActionTarget target) {
    if (target == null) return null;
    return FormAction.deferred(() -> edits.fileCommand(target.member(), id));
  }

  private @Nullable FormAction cancelDraftChoice(@Nullable ActionTarget target) {
    if (target == null || !values.isDraft(target.member())) return null;
    // The target is the draft's member, so there is a draft.
    var cancelled = Objects.requireNonNull(values.draft());
    return FormAction.ready(
            () -> {
              if (values.draft() == cancelled) edits.endDraft(SettingDraft.Ending.CANCELED);
            })
        .when(() -> canSet(cancelled.member()));
  }

  private @Nullable FormAction removeSettingChoice(
      @Nullable ActionTarget target, boolean fromSite) {
    if (target == null || values.isDraft(target.member())) return null;
    var member = target.member();
    var current = values.value(member);
    boolean rows =
        (current instanceof MemberValue.RecordsValue
                || current instanceof MemberValue.ElementsValue)
            && FormValues.rowCount(current) > 0;
    return FormAction.ready(values.resetLabel(member), () -> edits.change(member, null))
        .when(() ->
            values.siteSettings() == fromSite
                && current != null
                && !member.required()
                && canRemove(member)
                && (fromSite || !rows || !values.applies(member)));
  }

  private @Nullable FormAction resetToSiteChoice(@Nullable ActionTarget target) {
    if (target == null) return null;
    if (target.row() >= 0) return removeFieldChoice(target, false);
    var member = target.member();
    return FormAction.ready(() -> edits.change(member, null))
        .when(() -> !member.required() && values.value(member) != null && canRemove(member));
  }

  private @Nullable FormAction removeFieldChoice(
      @Nullable ActionTarget target, boolean nameInPalette) {
    if (target == null) return null;
    var member = target.member();
    var field = target.removableField(values.value(member));
    if (field == null) return null;
    var label =
        nameInPalette ? FormValues.settingVerb(values.p(member).field(field.name()), false) : null;
    // Removing a field replaces the written record list, so it uses the setting's set permission.
    return FormAction.ready(label, () -> edits.changeField(target, null))
        .when(() -> canSet(member));
  }

  private @Nullable FormAction removeRowChoice(@Nullable ActionTarget target) {
    if (target == null || target.row() < 0) return null;
    var member = target.member();
    var current = values.value(member);
    var label =
        member.type() == MemberType.POSITIONS ? "Remove point" : values.rowRemoveLabel(member);
    return FormAction.ready(label, () -> editList(member, current, target.row(), false))
        .when(() -> target.hasRow(current) && canSet(member));
  }

  private @Nullable FormAction addRowChoice(@Nullable ActionTarget target) {
    if (target == null) return null;
    var member = target.member();
    var current = values.value(member);
    var p = values.p(member);
    boolean first = setup.staging() && current == null && !FormValues.scalar(member.type());
    var label = first ? "Set " + lower(p.label()) : values.listAddLabel(member);
    return FormAction.ready(
            label,
            first
                ? () -> edits.change(member, p.initial(member.type(), member.words()))
                : () -> editList(member, current, target.row(), true))
        .when(() ->
            (first || isRowList(current))
                && canSet(member)
                && (drawing == null || !ShapeAddresses.draws(member)));
  }

  private static boolean isRowList(@Nullable MemberValue value) {
    return value instanceof MemberValue.RecordsValue
        || value instanceof MemberValue.ElementsValue
        || value instanceof MemberValue.PositionsValue;
  }

  private void editList(Member member, @Nullable MemberValue current, int row, boolean add) {
    var defaults =
        add && current instanceof MemberValue.RecordsValue
            ? values.p(member).recordDefaults(member)
            : Map.<String, MemberValue>of();
    edits.change(member, MemberCollections.editRow(current, row, add, defaults, elements.get()));
  }

  private @Nullable FormAction addShapeChoice(@Nullable ActionTarget target) {
    if (target == null) return null;
    var member = target.member();
    var field = target.missingShapeField(values.value(member));
    if (field != null) {
      var address = target.address();
      var presentation = values.p(member).field(field.name());
      return FormAction.ready(
              "Add " + lower(presentation.label()),
              drawing == null
                  ? () ->
                      edits.changeField(target, presentation.initial(field.type(), field.words()))
                  : () -> drawing.redraw(address))
          .when(() -> canSet(member) && (drawing == null || drawing.pickReason(address) == null));
    }
    var label =
        member.type() == MemberType.RECORDS
            ? values.listAddLabel(member)
            : "Add " + lower(values.p(member).label());
    // The condition below offers this only with a drawing tool.
    return FormAction.ready(label, () -> Objects.requireNonNull(drawing).add(member.name()))
        .when(() ->
            drawing != null
                && canSet(member)
                && ShapeAddresses.draws(member)
                && drawing.addReason(member.name()) == null);
  }

  private @Nullable FormAction spatialChoice(String id, @Nullable ActionTarget selection) {
    if (drawing == null) return null;
    return switch (id) {
      case "inspector.redraw" ->
          shapeChoice(
              selection,
              (member, shape) -> drawing.pickReason(shape.id()) == null,
              drawing::redraw);
      case "inspector.changeHeight" ->
          shapeChoice(selection, this::canChangeHeight, drawing::changeHeight);
      case "inspector.addPoint" ->
          shapeChoice(
              selection,
              (member, shape) -> drawing.addPointReason(shape.id()) == null,
              drawing::addPoint);
      case "inspector.pickLevel" -> FormAction.deferred(() -> levelCommand(selection));
      default -> null;
    };
  }

  private FormAction shapeChoice(
      @Nullable ActionTarget selection,
      BiPredicate<Member, ElementShapes.Shape> allowed,
      Consumer<ShapeId> draw) {
    return FormAction.deferred(() -> {
      var target = spatialTarget(selection);
      if (target == null || !canSet(target.member())) return null;
      var member = target.member();
      var address = target.address();
      boolean recordLevel = address.field() != null && values.levelAt(member, address) != null;
      var shape = addresses.geometryAt(member, address, recordLevel);
      return shape != null && allowed.test(member, shape) ? () -> draw.accept(shape.id()) : null;
    });
  }

  private boolean canChangeHeight(Member member, ElementShapes.Shape geometry) {
    return !(geometry.kind() == ElementShapes.ShapeKind.BOX
            && addresses.boxFootprint(member, geometry.id()))
        && !addresses.horizontalPath(member)
        // Only spatialChoice asks, and it has a drawing tool.
        && Objects.requireNonNull(drawing).changeHeightReason(geometry.id()) == null;
  }

  private @Nullable Runnable levelCommand(@Nullable ActionTarget selection) {
    var target = spatialTarget(selection);
    if (target == null || !canSet(target.member())) return null;
    var member = target.member();
    var level = values.levelAt(member, target.address());
    if (level == null && selection != null) {
      var geometry = addresses.geometryAt(member, target.address(), false);
      if (geometry != null) level = values.rowLevel(member, geometry.id());
    }
    if (level == null) return null;
    var id = level.id();
    if (!id.member().equals(member.name()) && !canSet(values.member(id.address()))) return null;
    // Only spatialChoice asks, and it has a drawing tool.
    var tool = Objects.requireNonNull(drawing);
    return tool.pickLevelReason(id) == null ? () -> tool.pickLevel(id) : null;
  }

  private @Nullable ActionTarget spatialTarget(@Nullable ActionTarget selection) {
    return selection == null ? at(addresses.current().orElse(null)) : selection;
  }

  private static String lower(String name) {
    return name.toLowerCase(Locale.ROOT);
  }
}
