package org.assemblyengine.studio.forms;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.shapes.MemberNames;
import org.jspecify.annotations.Nullable;

/// Builder-facing facts, separate from the declaration names and values sent to the printer.
public record MemberPresentation(
    String label,
    Optional<String> singular,
    Optional<String> description,
    Optional<String> unit,
    Optional<MemberValue> defaultValue,
    Optional<String> group,
    Optional<MemberValue> minimum,
    Optional<MemberValue> maximum,
    List<Choice> choices,
    Map<String, MemberPresentation> fields,
    Optional<String> coordinate,
    Optional<String> inherits,
    Optional<MemberValue> inheritedValue,
    Optional<WorkspaceClient.ChoiceCondition> appliesWhen,
    boolean footprint) {
  public MemberPresentation {
    choices = List.copyOf(choices);
    fields = Map.copyOf(fields);
  }

  public MemberPresentation(
      String label,
      Optional<String> singular,
      Optional<String> description,
      Optional<String> unit,
      Optional<MemberValue> defaultValue,
      Optional<String> group,
      Optional<MemberValue> minimum,
      Optional<MemberValue> maximum,
      List<Choice> choices,
      Map<String, MemberPresentation> fields,
      Optional<String> coordinate,
      Optional<String> inherits,
      Optional<MemberValue> inheritedValue) {
    this(
        label,
        singular,
        description,
        unit,
        defaultValue,
        group,
        minimum,
        maximum,
        choices,
        fields,
        coordinate,
        inherits,
        inheritedValue,
        Optional.empty(),
        false);
  }

  public record Choice(String word, String label, Optional<String> description) {}

  public record Group(String id, String label) {}

  public interface Provider {
    MemberPresentation member(Member member);

    default ElementShapes.LevelFields levelFields(Member member) {
      return member(member)::level;
    }

    default List<Group> groups() {
      return List.of();
    }
  }

  public static Provider from(WorkspaceClient.Members reply) {
    return from(reply.presentation(), reply.groups());
  }

  public static Provider from(WorkspaceClient.SettingsGroup reply) {
    return from(reply.presentation(), reply.groups());
  }

  private static Provider from(
      Map<String, WorkspaceClient.MemberFacts> factsByMember,
      List<WorkspaceClient.PresentationGroup> headings) {
    if (factsByMember.isEmpty() && headings.isEmpty()) return MemberPresentation::fallback;
    var groups = headings.stream().map(g -> new Group(g.id(), g.label())).toList();
    return new Provider() {
      @Override
      public MemberPresentation member(Member member) {
        var facts = factsByMember.get(member.name());
        return facts == null ? fallback(member) : resolve(member.name(), facts);
      }

      @Override
      public List<Group> groups() {
        return groups;
      }
    };
  }

  private static MemberPresentation resolve(String name, WorkspaceClient.MemberFacts facts) {
    Map<String, MemberPresentation> fields = Map.of();
    if (!facts.fields().isEmpty()) {
      fields = new LinkedHashMap<>();
      for (var field : facts.fields().entrySet())
        fields.put(field.getKey(), resolve(field.getKey(), field.getValue()));
    }
    return new MemberPresentation(
        MemberNames.label(name, facts.label()),
        facts.singular(),
        facts.description(),
        facts.unit(),
        facts.defaultValue(),
        facts.group(),
        facts.minimum(),
        facts.maximum(),
        facts.choices().stream()
            .map(c -> new Choice(c.word(), MemberNames.label(c.word(), c.label()), c.description()))
            .toList(),
        fields,
        facts.coordinate(),
        facts.inherits(),
        facts.inheritedValue(),
        facts.appliesWhen(),
        facts.footprint());
  }

  public static MemberPresentation fallback(Member member) {
    return fallback(member.name());
  }

  public static MemberPresentation fallback(String name) {
    return new MemberPresentation(
        MemberNames.label(name),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        List.of(),
        Map.of(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty());
  }

  public MemberPresentation field(String name) {
    var field = fields.get(name);
    return field == null ? fallback(name) : field;
  }

  public Optional<ElementShapes.LevelPresentation> level(@Nullable String field) {
    var p = field == null ? this : fields.get(field);
    if (p == null || p.coordinate().filter("y"::equals).isEmpty()) return Optional.empty();
    return Optional.of(
        new ElementShapes.LevelPresentation(p.label(), p.inheritedValue().or(p::defaultValue)));
  }

  public String singularLabel() {
    return MemberNames.singular(label, singular);
  }

  public String rowName(int index) {
    return singularLabel() + " " + (index + 1);
  }

  public Map<String, MemberValue> recordDefaults(Member member) {
    var row = new LinkedHashMap<String, MemberValue>();
    for (var field : member.fields()) {
      var p = field(field.name());
      if (field.required() || p.defaultValue().isPresent())
        row.put(field.name(), p.initial(field.type(), field.words()));
    }
    return row;
  }

  MemberValue initial(MemberType type, List<String> words) {
    return defaultValue.orElseGet(() ->
        switch (type) {
          case INTEGER -> minimum.orElseGet(() -> new MemberValue.IntegerValue(0));
          case NUMBER -> minimum.orElseGet(() -> new MemberValue.NumberValue("0"));
          case RECORDS -> new MemberValue.RecordsValue(List.of());
          case ELEMENTS -> new MemberValue.ElementsValue(List.of());
          case POSITIONS -> new MemberValue.PositionsValue(List.of());
          case INTEGERS -> new MemberValue.IntegersValue(List.of());
          case PROPERTIES -> new MemberValue.PropertiesValue(Map.of());
          case BOX -> {
            var origin = new Point(0, 0, 0);
            yield new MemberValue.BoxValue(new Span(origin, origin));
          }
          case CHOICE -> new MemberValue.TextValue(words.getFirst());
          default -> new MemberValue.TextValue("");
        });
  }

  String help(MemberType type) {
    String hint = description.orElse("");
    var shown = defaultSentence(type);
    if (shown.isEmpty()) return hint;
    return (hint.isEmpty() ? "" : hint + "  ") + shown;
  }

  /// "Default x." for a member of `type`, or empty when it has no default. Only a choice reads by
  /// its label: a default element or file is a name, shown as the design would write it.
  String defaultSentence(MemberType type) {
    return defaultValue
        .map(value -> "Default " + display(type, value) + unit.map(u -> " " + u).orElse("") + ".")
        .orElse("");
  }

  Optional<Choice> choice(String word) {
    return choices.stream().filter(c -> c.word().equals(word)).findFirst();
  }

  String choiceLabel(String word) {
    return choice(word).map(Choice::label).orElseGet(() -> MemberNames.label(word));
  }

  String display(MemberType type, MemberValue value) {
    if (type == MemberType.CHOICE) return choiceLabel(((MemberValue.TextValue) value).text());
    if (value instanceof MemberValue.BoxValue || value instanceof MemberValue.PositionsValue)
      return ShapeNumbers.summary(value);
    if (value instanceof MemberValue.PropertiesValue properties) return properties.text();
    return String.valueOf(value.toJson());
  }
}
