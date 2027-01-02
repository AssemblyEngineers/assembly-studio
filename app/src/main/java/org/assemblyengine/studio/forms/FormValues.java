package org.assemblyengine.studio.forms;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.WorkspaceClient.SettingValue;
import org.assemblyengine.studio.serve.WorkspaceClient.ValueSource;
import org.assemblyengine.studio.shapes.ElementShapes.LevelId;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.jspecify.annotations.Nullable;

/// The values one form shows, and every fact the form derives from them.
///
/// Only a value the host accepted, or one staged for required site setup, enters the written
/// values. A drafted setting displays its draft's value, not a written one, until the draft ends. A
/// form for an element has no site values; a site form's site values say where each effective value
/// comes from.
final class FormValues {
  /// A level shown in a row or a summary, with the value the form displays for it.
  record RowLevel(
      ShapeId address,
      MemberType type,
      MemberPresentation presentation,
      @Nullable MemberValue value) {
    LevelId id() {
      return new LevelId(address.member(), address.row(), address.field());
    }
  }

  /// A row that lacks fields it requires.
  record RowGap(int row, List<Member.Field> fields) {}

  /// What a text control was bound to when it was built, so a rebuilt control can tell whether it
  /// still edits the same thing.
  record TextBinding(
      Member member,
      MemberPresentation presentation,
      @Nullable MemberValue written,
      Optional<MemberValue> siteDefault) {
    boolean matches(@Nullable TextBinding next) {
      // Row indexes are positional. A row edit depends on the complete written list.
      return next != null && sameControl(next) && Objects.equals(written, next.written);
    }

    boolean sameControl(@Nullable TextBinding next) {
      return next != null
          && member.sameDeclarationAs(next.member)
          && presentation.equals(next.presentation)
          && siteDefault.equals(next.siteDefault);
    }
  }

  private final List<Member> members;
  private final Map<String, MemberValue> values = new LinkedHashMap<>();
  private final Map<String, MemberPresentation> labels = new HashMap<>();
  private final @Nullable Map<String, SettingValue> siteValues;
  final boolean assembly;
  private final Map<String, SettingDraft> drafts = new LinkedHashMap<>();

  /// @param siteValues the site's effective values, or null for an element's settings
  FormValues(
      List<Member> members,
      MemberPresentation.Provider presentation,
      @Nullable Map<String, SettingValue> siteValues) {
    this(members, presentation, siteValues, false);
  }

  FormValues(
      List<Member> members,
      MemberPresentation.Provider presentation,
      @Nullable Map<String, SettingValue> siteValues,
      boolean assembly) {
    this.assembly = assembly;
    this.members = members;
    this.siteValues = siteValues;
    for (Member m : members) labels.put(m.name(), presentation.member(m));
    if (siteValues == null) {
      for (Member member : members)
        member.written().ifPresent(w -> values.put(member.name(), w.value()));
    } else {
      for (var entry : siteValues.entrySet()) {
        if (entry.getValue().source() == ValueSource.WRITTEN)
          entry.getValue().value().ifPresent(value -> values.put(entry.getKey(), value));
      }
    }
  }

  List<Member> members() {
    return members;
  }

  MemberPresentation p(Member member) {
    // The constructor describes every member of the form.
    return Objects.requireNonNull(labels.get(member.name()));
  }

  /// The value displayed for a setting: its draft's value, or the written one.
  @Nullable MemberValue value(Member m) {
    var draft = draft(m);
    return draft != null ? draft.initial() : values.get(m.name());
  }

  /// The written or staged value, ignoring any draft.
  @Nullable MemberValue written(Member m) {
    return values.get(m.name());
  }

  /// Records an accepted or staged value; null removes it.
  void put(Member m, @Nullable MemberValue next) {
    if (next == null) values.remove(m.name());
    else values.put(m.name(), next);
  }

  boolean isDraft(Member member) {
    return draft(member) != null;
  }

  /// The setting's open draft, or null.
  @Nullable SettingDraft draft(Member member) {
    var draft = drafts.get(member.name());
    return draft != null && draft.member() == member ? draft : null;
  }

  List<SettingDraft> drafts() {
    return List.copyOf(drafts.values());
  }

  /// Opens a draft, replaces the setting's own, or carries one over from the form this one
  /// replaces. An empty draft of another setting closes, since nothing in it would be lost.
  void startDraft(SettingDraft next) {
    if (!isDraft(next.member())) drafts.values().removeIf(SettingDraft::untouched);
    drafts.put(next.member().name(), next);
  }

  /// Ends the setting's draft and returns it.
  @Nullable SettingDraft takeDraft(Member member) {
    return isDraft(member) ? drafts.remove(member.name()) : null;
  }

  /// Whether the settings shown here still match `declarations`, so a new reply can keep them.
  boolean displays(List<Member> declarations) {
    if (declarations.size() != members.size()) return false;
    for (int i = 0; i < declarations.size(); i++) {
      var old = members.get(i);
      var current = declarations.get(i);
      if (!old.sameDeclarationAs(current)
          || !Objects.equals(
              values.get(old.name()), current.written().map(Member.Written::value).orElse(null)))
        return false;
    }
    return true;
  }

  /// The declarations with the values this form shows written into them, for local shapes.
  List<Member> declarations() {
    return members.stream()
        .map(m ->
            new Member(
                m.name(),
                m.type(),
                m.required(),
                m.words(),
                m.fields(),
                Optional.ofNullable(value(m))
                    .map(v ->
                        new Member.Written(
                            v, m.written().map(Member.Written::range).orElse(null)))))
        .toList();
  }

  static boolean scalar(MemberType type) {
    return switch (type) {
      case BOX, POSITIONS, RECORDS, ELEMENTS -> false;
      default -> true;
    };
  }

  boolean siteSettings() {
    return siteValues != null;
  }

  Optional<MemberValue> siteDefault(Member member) {
    if (siteValues == null || isDraft(member) || value(member) != null) return Optional.empty();
    var effective = siteValues.get(member.name());
    return effective == null
        ? p(member).defaultValue()
        : switch (effective.source()) {
          case DEFAULT -> effective.value();
          case WRITTEN -> p(member).defaultValue();
          case UNSET -> Optional.empty();
        };
  }

  boolean visible(Member m) {
    var written = value(m);
    return written != null
        || (applies(m)
            && (isDraft(m)
                || namesKitByDefault(m)
                || siteDefault(m).isPresent()
                || (!siteSettings() && inherited(p(m), null).isPresent())));
  }

  /// An element setting that takes a kit is shown before it is written, so the kit the element will
  /// take, and what is wrong with it, are in sight.
  boolean namesKitByDefault(Member m) {
    return !siteSettings() && m.type() == MemberType.DATA_FILE && takesKit(p(m), null);
  }

  /// Whether a data file setting takes only kits. A member's description says no such thing, but
  /// the engine refuses a kit setting a default that is not a `.aekit` and reads any `.aekit` as a
  /// kit, so the default or the written value tells. A kit setting with neither is not told apart.
  static boolean takesKit(MemberPresentation p, @Nullable MemberValue written) {
    return kitPath(p.defaultValue().orElse(null)) || kitPath(written);
  }

  private static boolean kitPath(@Nullable MemberValue value) {
    return value instanceof MemberValue.TextValue text && text.text().endsWith(".aekit");
  }

  boolean applies(Member member) {
    return unusedWhen(p(member)) == null;
  }

  /// Why a setting with this presentation is not used given the written values, or null.
  @Nullable String unusedWhen(MemberPresentation target) {
    return unusedWhen(target, labels::get, values::get);
  }

  @Nullable String unusedWhen(Member member, Member.Field field, Map<String, MemberValue> row) {
    return unusedWhen(p(member).field(field.name()), p(member).fields()::get, row::get);
  }

  private static @Nullable String unusedWhen(
      MemberPresentation target,
      Function<String, @Nullable MemberPresentation> siblingPresentation,
      Function<String, @Nullable MemberValue> siblingValue) {
    var when = target.appliesWhen().orElse(null);
    if (when == null) return null;
    var sibling = siblingPresentation.apply(when.member());
    if (sibling == null) sibling = MemberPresentation.fallback(when.member());
    var effective = siblingValue.apply(when.member());
    if (effective == null) effective = sibling.defaultValue().orElse(null);
    if (when.matches(effective)) return null;
    return effective instanceof MemberValue.TextValue choice
        ? "Not used while " + sibling.label() + " is " + sibling.choiceLabel(choice.text())
        : "Not used while " + sibling.label() + " is unset";
  }

  /// What the rows of `value` still require, one entry for each incomplete row, in order.
  List<RowGap> gaps(Member member, @Nullable MemberValue value) {
    if (!(value instanceof MemberValue.RecordsValue records)) return List.of();
    var gaps = new ArrayList<RowGap>();
    for (int i = 0; i < records.rows().size(); i++) {
      var row = records.rows().get(i);
      var fields =
          member.fields().stream()
              .filter(field ->
                  field.required()
                      && MemberCollections.empty(row.get(field.name()))
                      && unusedWhen(member, field, row) == null)
              .toList();
      if (!fields.isEmpty()) gaps.add(new RowGap(i, fields));
    }
    return List.copyOf(gaps);
  }

  /// How many required fields the rows of `value` lack.
  int missing(Member member, @Nullable MemberValue value) {
    return gaps(member, value).stream().mapToInt(gap -> gap.fields().size()).sum();
  }

  static Optional<String> inherited(MemberPresentation p, @Nullable MemberValue written) {
    return written == null && p.inheritedValue().isPresent() ? p.inherits() : Optional.empty();
  }

  Map<String, MemberValue> record(Member member, int row) {
    return recordAt(value(member), row);
  }

  static Map<String, MemberValue> recordAt(@Nullable MemberValue value, int row) {
    if (row >= 0
        && value instanceof MemberValue.RecordsValue records
        && row < records.rows().size()) return records.rows().get(row);
    return Map.of();
  }

  @Nullable Member member(@Nullable ShapeId address) {
    if (address == null) return null;
    return members.stream().filter(m -> m.name().equals(address.member())).findFirst().orElse(null);
  }

  /// The same declaration in this form as `previous` was in the form this one replaces.
  @Nullable Member matchingMember(Member previous) {
    return members.stream().filter(previous::sameDeclarationAs).findFirst().orElse(null);
  }

  @Nullable MemberValue valueAt(Member member, ShapeId address) {
    return address.field() == null
        ? value(member)
        : record(member, address.row()).get(address.field());
  }

  static Member.@Nullable Field declaredField(Member member, @Nullable String name) {
    for (var field : member.fields()) if (field.name().equals(name)) return field;
    return null;
  }

  int rowCount(Member member) {
    return rowCount(value(member));
  }

  static int rowCount(@Nullable MemberValue value) {
    return switch (value) {
      case MemberValue.RecordsValue records -> records.rows().size();
      case MemberValue.ElementsValue references -> references.names().size();
      case MemberValue.PositionsValue positions -> positions.points().size();
      case null, default -> 0;
    };
  }

  @Nullable TextBinding textBinding(@Nullable ShapeId address) {
    var member = member(address);
    return member == null
        ? null
        : new TextBinding(member, p(member), value(member), siteDefault(member));
  }

  boolean levelDisplayedInRow(Member member, ShapeId shape, RowLevel level) {
    if (shape.row() < 0) return false;
    if (level.address().member().equals(shape.member()) && level.address().row() == shape.row())
      return true;
    var row = record(member, shape.row());
    for (var field : member.fields()) {
      if (!row.containsKey(field.name())) continue;
      var presentation = p(member).field(field.name());
      if (presentation.label().equals(level.presentation().label())
          && Objects.equals(row.get(field.name()), level.value())) return true;
    }
    return false;
  }

  /// The level a row shows: a level field of its own record first, then a setting's level.
  @Nullable RowLevel rowLevel(Member member, ShapeId shape) {
    if (shape.row() >= 0) {
      for (var field : member.fields()) {
        var level = levelAt(member, new ShapeId(member.name(), shape.row(), field.name()));
        if (level != null) return level;
      }
    }
    for (var candidate : members) {
      var level = levelAt(candidate, new ShapeId(candidate.name(), -1, null));
      if (level != null) return level;
    }
    return null;
  }

  @Nullable RowLevel levelAt(@Nullable ShapeId id) {
    var member = member(id);
    return id == null || member == null ? null : levelAt(member, id);
  }

  @Nullable RowLevel levelAt(Member member, ShapeId id) {
    if (!applies(member)) return null;
    if (id.field() == null && id.row() < 0)
      return level(id, member.type(), p(member), value(member));
    var field = declaredField(member, id.field());
    if (field == null || id.row() >= rowCount(member)) return null;
    var row = record(member, id.row());
    if (unusedWhen(member, field, row) != null) return null;
    return level(id, field.type(), p(member).field(field.name()), row.get(field.name()));
  }

  private static @Nullable RowLevel level(
      ShapeId id, MemberType type, MemberPresentation p, @Nullable MemberValue value) {
    if (p.coordinate().filter("y"::equals).isEmpty()) return null;
    var effective =
        Optional.ofNullable(value).or(p::inheritedValue).or(p::defaultValue).orElse(null);
    return new RowLevel(id, type, p, effective);
  }

  /// A level with no value says so, so a summary never ends on a bare label ("Bowl floor not set").
  static String levelText(RowLevel level) {
    var p = level.presentation();
    if (level.value() == null) return p.label() + " not set";
    return p.label() + " " + p.display(level.type(), level.value());
  }

  String settingName() {
    return assembly ? "assembly" : "site";
  }

  String resetLabel(Member member) {
    if (isDraft(member)) return "Cancel";
    var effective = siteValues != null ? siteValues.get(member.name()) : null;
    return settingVerb(p(member), effective != null && effective.source() == ValueSource.DEFAULT);
  }

  /// What removing a written setting returns to, in the engine's own values and the member's label.
  /// A member with neither a site value nor a default it declares says what the act does and then
  /// the member's own description from the engine, which says what an unwritten value means; Studio
  /// never words a result itself.
  String removalResult(Member member) {
    var p = p(member);
    if (p.inherits().isPresent())
      return p.inheritedValue()
          .map(site ->
              "Removes this value. "
                  + p.label()
                  + " then uses the "
                  + settingName()
                  + " value, "
                  + p.display(member.type(), site)
                  + ".")
          .orElse(
              "Removes this value. " + p.label() + " then uses the " + settingName() + " value.");
    var effective = siteValues != null ? siteValues.get(member.name()) : null;
    var fallback =
        p.defaultValue()
            .or(() ->
                effective != null && effective.source() == ValueSource.DEFAULT
                    ? effective.value()
                    : Optional.empty());
    if (fallback.isPresent())
      return "Removes this value. "
          + p.label()
          + " then uses the default, "
          + p.display(member.type(), fallback.get())
          + ".";
    return p.description()
        .map(String::strip)
        .filter(description -> !description.isEmpty())
        .map(description ->
            "Removes this value. " + description + (description.matches(".*[.!?]$") ? "" : "."))
        .orElse("Removes this value.");
  }

  String rowRemoveLabel(Member member) {
    return "Remove " + p(member).singularLabel().toLowerCase(Locale.ROOT);
  }

  String settingVerb(MemberPresentation p, boolean observedDefault) {
    if (p.inherits().isPresent()) return assembly ? "Use assembly value" : "Use site value";
    if (observedDefault || p.defaultValue().isPresent()) return "Use default";
    return "Remove";
  }

  String listAddLabel(Member member) {
    return "Add "
        + (member.type() == MemberType.POSITIONS
            ? "points"
            : p(member).singularLabel().toLowerCase(Locale.ROOT));
  }
}
