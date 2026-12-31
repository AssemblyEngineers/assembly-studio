package org.assemblyengine.studio.serve;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.Workspace.SolveState;
import org.assemblyengine.studio.contracts.ContractSchema;
import org.assemblyengine.studio.json.Json;
import org.jspecify.annotations.Nullable;

/// The `ae/workspace/` namespace of `ae serve`: the members of an element and of the settings
/// groups, and the text a value prints as with the edit that writes it.
///
/// Requests inherit the connection's timeouts and restart behavior. The futures complete on the
/// thread that reads the connection, not the event dispatch thread. A refusal fails a future with a
/// [ServeError], and a reply that breaks the schema with a [MalformedReply].
public final class WorkspaceClient {
  private static final ContractSchema MEMBERS = ContractSchema.named("serve-members");
  private static final ContractSchema SETTINGS = ContractSchema.named("serve-settings");
  private static final ContractSchema PRINT = ContractSchema.named("serve-print");
  private static final String SETTINGS_METHOD = "ae/workspace/settings";
  public static final String PRINT_METHOD = "ae/workspace/print";

  private final ServeChannel channel;
  private final PrintAvailability available;

  public WorkspaceClient(ServeChannel channel) {
    this(channel, (params, anySetValue) -> true);
  }

  public WorkspaceClient(ServeChannel channel, PrintAvailability available) {
    this.channel = channel;
    this.available = available;
  }

  /// A host that can only answer specific print requests supplies its availability here. With
  /// `anySetValue`, the value is unknown and a successful removal alone is insufficient.
  @FunctionalInterface
  public interface PrintAvailability {
    boolean supports(Map<String, Object> params, boolean anySetValue);
  }

  /// The element a members reply is about.
  public record ElementRef(String name, String kind, String component) {}

  /// The result of `ae/workspace/members`.
  ///
  /// @param members the writable members in declaration order
  /// @param solved states by solved member name; empty when the reply omits `solved`
  /// @param presentation builder-facing facts by member name; empty when none are declared
  /// @param groups the kind's presentation groups in display order
  public record Members(
      Retained retained,
      ElementRef element,
      List<Member> members,
      Map<String, SolveState> solved,
      Map<String, MemberFacts> presentation,
      List<PresentationGroup> groups) {
    public Members {
      members = List.copyOf(members);
      solved = Map.copyOf(solved);
      presentation = Map.copyOf(presentation);
      groups = List.copyOf(groups);
    }

    /// The element overrides any inherited setting, which in turn overrides a declared default.
    /// Inheritance depends on the retained site, so read it from this reply's presentation facts.
    public Optional<MemberValue> effective(Member member) {
      var written = member.written().map(Member.Written::value);
      var facts = presentation.get(member.name());
      return facts == null ? written : written.or(facts::inheritedValue).or(facts::defaultValue);
    }

    static Members of(Object json) {
      var element = Wire.object(json, "element");
      var declarations = Declarations.of(json);
      return new Members(
          Retained.of(json),
          new ElementRef(
              Wire.string(element, "name"),
              Wire.string(element, "kind"),
              Wire.string(element, "component")),
          declarations.members(),
          readSolved(json),
          declarations.presentation(),
          readGroups(json));
    }

    private static Map<String, SolveState> readSolved(Object json) {
      var fact = Json.object(json).get("solved");
      if (fact == null) return Map.of();
      var solved = new LinkedHashMap<String, SolveState>();
      for (var member : Json.object(fact).entrySet()) {
        var state =
            switch ((String) member.getValue()) {
              case "absent" -> SolveState.ABSENT;
              case "current" -> SolveState.CURRENT;
              case "stale" -> SolveState.STALE;
              case "invalid" -> SolveState.INVALID;
              default -> throw new IllegalArgumentException("Unknown solved state: " + member);
            };
        solved.put(member.getKey(), state);
      }
      return solved;
    }
  }

  private static List<PresentationGroup> readGroups(Object json) {
    if (!Json.object(json).containsKey("groups")) return List.of();
    return Wire.array(json, "groups").stream()
        .map(group -> new PresentationGroup(Wire.string(group, "id"), Wire.string(group, "label")))
        .toList();
  }

  private record Declarations(List<Member> members, Map<String, MemberFacts> presentation) {
    static Declarations of(Object json) {
      var declarations = Wire.array(json, "members");
      var members = new ArrayList<Member>(declarations.size());
      Map<String, MemberFacts> presentation = Map.of();
      for (var declaration : declarations) {
        var member = Member.of(declaration);
        members.add(member);
        var facts = MemberFacts.read(declaration);
        if (facts != null) {
          if (presentation.isEmpty()) presentation = new LinkedHashMap<>();
          presentation.put(member.name(), facts);
        }
      }
      return new Declarations(members, presentation);
    }
  }

  /// A kind's display heading, distinct from the member names used in source.
  public record PresentationGroup(String id, String label) {}

  /// A condition on the written or declared default word of a sibling choice.
  public record ChoiceCondition(String member, List<String> words) {
    public ChoiceCondition {
      words = List.copyOf(words);
    }

    public boolean matches(@Nullable MemberValue value) {
      return value instanceof MemberValue.TextValue choice && words.contains(choice.text());
    }

    private static Optional<ChoiceCondition> read(
        Map<String, @Nullable Object> declaration, String key) {
      var value = declaration.get(key);
      if (value == null) return Optional.empty();
      return Optional.of(
          new ChoiceCondition(Wire.string(value, "member"), Wire.strings(value, "words")));
    }
  }

  /// Optional display facts for one member or record field, before applying any UI fallbacks.
  public record MemberFacts(
      Optional<String> label,
      Optional<String> singular,
      Optional<String> description,
      Optional<String> unit,
      Optional<MemberValue> defaultValue,
      Optional<String> group,
      Optional<MemberValue> minimum,
      Optional<MemberValue> maximum,
      List<ChoiceFacts> choices,
      Map<String, MemberFacts> fields,
      Optional<String> coordinate,
      Optional<String> inherits,
      Optional<MemberValue> inheritedValue,
      Optional<ChoiceCondition> appliesWhen,
      Optional<ChoiceCondition> closedWhen,
      boolean footprint) {
    private static final List<String> KEYS =
        List.of(
            "label",
            "singular",
            "description",
            "unit",
            "default",
            "group",
            "minimum",
            "maximum",
            "choices",
            "coordinate",
            "inherits",
            "inheritedValue",
            "appliesWhen",
            "closedWhen",
            "footprint");

    public MemberFacts {
      choices = List.copyOf(choices);
      fields = Map.copyOf(fields);
    }

    private static @Nullable MemberFacts read(Object declaration) {
      var json = Json.object(declaration);
      var fields = readFields(json);
      if (!fields.isEmpty()) return of(json, fields);
      for (String key : KEYS) if (json.containsKey(key)) return of(json, fields);
      return null;
    }

    private static Map<String, MemberFacts> readFields(Map<String, @Nullable Object> json) {
      Map<String, MemberFacts> fields = Map.of();
      if (json.get("fields") instanceof List<?> declarations)
        for (var declaration : declarations) {
          var facts = read(declaration);
          if (facts != null) {
            if (fields.isEmpty()) fields = new LinkedHashMap<>();
            fields.put(Wire.string(declaration, "name"), facts);
          }
        }
      return fields;
    }

    private static MemberFacts of(
        Map<String, @Nullable Object> json, Map<String, MemberFacts> fields) {
      var type = MemberType.of(Wire.string(json, "type"));
      var choices =
          json.containsKey("choices")
              ? Wire.array(json, "choices").stream().map(ChoiceFacts::of).toList()
              : List.<ChoiceFacts>of();
      return new MemberFacts(
          Wire.optionalString(json, "label"),
          Wire.optionalString(json, "singular"),
          Wire.optionalString(json, "description"),
          Wire.optionalString(json, "unit"),
          scalar(json, type, "default"),
          Wire.optionalString(json, "group"),
          scalar(json, type, "minimum"),
          scalar(json, type, "maximum"),
          choices,
          fields,
          Wire.optionalString(json, "coordinate"),
          Wire.optionalString(json, "inherits"),
          scalar(json, type, "inheritedValue"),
          ChoiceCondition.read(json, "appliesWhen"),
          ChoiceCondition.read(json, "closedWhen"),
          Boolean.TRUE.equals(json.get("footprint")));
    }

    private static Optional<MemberValue> scalar(
        Map<String, @Nullable Object> json, MemberType type, String fact) {
      var value = json.get(fact);
      // A bound of an integers member is a bound of each entry, so it is one integer.
      var factType = type == MemberType.INTEGERS ? MemberType.INTEGER : type;
      return value == null
          ? Optional.empty()
          : Optional.of(MemberValue.of(factType, List.of(), value));
    }
  }

  /// Display facts for one declared choice word. Even the label may be omitted.
  public record ChoiceFacts(String word, Optional<String> label, Optional<String> description) {
    private static ChoiceFacts of(Object json) {
      return new ChoiceFacts(
          Wire.string(json, "word"),
          Wire.optionalString(json, "label"),
          Wire.optionalString(json, "description"));
    }
  }

  /// Where the site writes a settings group.
  public record SettingsBlock(String path, WorkspaceEdit.Range range) {}

  /// One group of settings a used component registered.
  ///
  /// @param block where the site writes the group, or empty when it uses only engine defaults
  /// @param supportsCreation the reply uses the settings contract that can write a missing block
  public record SettingsGroup(
      String group,
      String component,
      List<Member> members,
      Optional<SettingsBlock> block,
      Map<String, MemberFacts> presentation,
      List<PresentationGroup> groups,
      Map<String, SettingValue> effective,
      boolean supportsCreation) {
    public SettingsGroup {
      members = List.copyOf(members);
      presentation = Map.copyOf(presentation);
      groups = List.copyOf(groups);
      effective = Map.copyOf(effective);
    }

    private static SettingsGroup of(Object json) {
      var declarations = Declarations.of(json);
      var block = Json.object(json).get("block");
      var membersOnWire = Wire.array(json, "members");
      var values = new LinkedHashMap<String, SettingValue>();
      boolean supportsCreation = !membersOnWire.isEmpty();
      for (int i = 0; i < membersOnWire.size(); i++) {
        var member = declarations.members().get(i);
        var declaration = Json.object(membersOnWire.get(i));
        supportsCreation &= SettingValue.hasEffectiveFacts(declaration);
        values.put(
            member.name(),
            SettingValue.of(declaration, member, declarations.presentation().get(member.name())));
      }
      return new SettingsGroup(
          Wire.string(json, "group"),
          Wire.string(json, "component"),
          declarations.members(),
          block == null
              ? Optional.empty()
              : Optional.of(
                  new SettingsBlock(
                      Wire.string(block, "path"),
                      WorkspaceEdit.Range.of(Wire.value(block, "range")))),
          declarations.presentation(),
          readGroups(json),
          values,
          supportsCreation);
    }
  }

  public enum ValueSource {
    WRITTEN,
    DEFAULT,
    UNSET
  }

  public record SettingValue(Optional<MemberValue> value, ValueSource source) {
    private static boolean hasEffectiveFacts(Map<String, @Nullable Object> json) {
      return json.containsKey("effectiveValue") && json.containsKey("valueSource");
    }

    private static SettingValue of(
        Map<String, @Nullable Object> fields, Member member, @Nullable MemberFacts facts) {
      if (hasEffectiveFacts(fields)) {
        var raw = fields.get("effectiveValue");
        return new SettingValue(
            raw == null
                ? Optional.empty()
                : Optional.of(MemberValue.of(member.type(), member.fields(), raw)),
            switch (Wire.string(fields, "valueSource")) {
              case "written" -> ValueSource.WRITTEN;
              case "default" -> ValueSource.DEFAULT;
              case "unset" -> ValueSource.UNSET;
              default -> throw new IllegalArgumentException("Unknown setting value source");
            });
      }
      if (member.written().isPresent())
        return new SettingValue(member.written().map(Member.Written::value), ValueSource.WRITTEN);
      var defaultValue = facts == null ? Optional.<MemberValue>empty() : facts.defaultValue();
      return new SettingValue(
          defaultValue, defaultValue.isPresent() ? ValueSource.DEFAULT : ValueSource.UNSET);
    }
  }

  /// The result of `ae/workspace/settings`.
  ///
  /// @param groups the groups in code point order of their names
  /// @param protections the site's inclusive boxes in code point name order. Omission means
  ///   unknown, while a present empty list means known absence
  public record Settings(
      Retained retained, List<SettingsGroup> groups, Optional<List<Jobs.Box>> protections) {
    public Settings {
      groups = List.copyOf(groups);
      protections = protections.map(List::copyOf);
    }

    public Settings(Retained retained, List<SettingsGroup> groups) {
      this(retained, groups, Optional.empty());
    }

    static Settings of(Object json) {
      return new Settings(
          Retained.of(json),
          Wire.array(json, "groups").stream().map(SettingsGroup::of).toList(),
          readProtections(json));
    }

    private static Optional<List<Jobs.Box>> readProtections(Object json) {
      if (!Json.object(json).containsKey("protections")) return Optional.empty();
      return Optional.of(
          Wire.array(json, "protections").stream().map(Settings::protectionBox).toList());
    }

    private static Jobs.Box protectionBox(Object json) {
      var span = Span.of(json);
      var min = span.min();
      var max = span.max();
      if (min.x() > max.x() || min.y() > max.y() || min.z() > max.z())
        throw new IllegalArgumentException("A protection box has inverted corners.");
      return new Jobs.Box(
          new Jobs.Cell(min.x(), min.y(), min.z()), new Jobs.Cell(max.x(), max.y(), max.z()));
    }
  }

  /// What a print request rewrites the block of.
  public sealed interface PrintTarget permits ElementTarget, GroupTarget {
    /// The `target` object of the request.
    Map<String, Object> toJson();
  }

  /// An element, named as `ae/workspace/members` names one.
  public record ElementTarget(String path, WorkspaceEdit.Position start) implements PrintTarget {
    @Override
    public Map<String, Object> toJson() {
      return Map.of("path", path, "start", position(start));
    }
  }

  /// The site's block of a settings group.
  public record GroupTarget(String group) implements PrintTarget {
    @Override
    public Map<String, Object> toJson() {
      return Map.of("group", group);
    }
  }

  /// A print request: set a member to a value, or leave it out.
  ///
  /// @param value the new value, or empty to leave the member out of the block
  /// @param snapshot the retained snapshot the request is made for, or empty for whichever is
  ///   retained
  public record PrintRequest(
      PrintTarget target, String member, Optional<MemberValue> value, Optional<String> snapshot) {
    /// Sets `member` to `value`.
    public static PrintRequest set(PrintTarget target, String member, MemberValue value) {
      return new PrintRequest(target, member, Optional.of(value), Optional.empty());
    }

    /// Leaves `member` out of its block.
    public static PrintRequest remove(PrintTarget target, String member) {
      return new PrintRequest(target, member, Optional.empty(), Optional.empty());
    }

    /// The same request made for one snapshot, so a changed site is refused as `Content modified`
    /// instead of printed against.
    public PrintRequest at(String snapshot) {
      return new PrintRequest(target, member, value, Optional.of(snapshot));
    }

    Map<String, Object> toJson() {
      var json = new LinkedHashMap<String, Object>();
      json.put("target", target.toJson());
      json.put("member", member);
      json.put("value", value.map(MemberValue::toJson).orElse(null));
      snapshot.ifPresent(s -> json.put("snapshot", s));
      return json;
    }
  }

  /// The result of `ae/workspace/print`.
  ///
  /// @param text the value as the engine writes it, or empty when the request left the member out
  /// @param edit the edit that rewrites the block in canonical form
  public record PrintResult(Retained retained, Optional<String> text, WorkspaceEdit edit) {
    static PrintResult of(Object json) {
      return new PrintResult(
          Retained.of(json),
          Wire.optionalString(json, "text"),
          readPrintEdit(Wire.object(json, "edit")));
    }
  }

  private static WorkspaceEdit readPrintEdit(Map<String, @Nullable Object> edit) {
    var documents = Wire.array(edit, "documentChanges");
    if (documents.size() == 1) return WorkspaceEdit.of(edit);
    var create = documents.getFirst();
    var tail = WorkspaceEdit.of(Map.of("documentChanges", List.of(documents.getLast())));
    var insert = (WorkspaceEdit.FileEdit) tail.changes().getFirst();
    var replacement = insert.edits().getFirst();
    var origin = new WorkspaceEdit.Position(0, 0);
    if (!Wire.string(create, "uri").equals(insert.uri())
        || insert.version() != null
        || !replacement.range().equals(new WorkspaceEdit.Range(origin, origin)))
      throw new IllegalArgumentException("The new settings file must start empty.");
    return new WorkspaceEdit(
        List.of(
            new WorkspaceEdit.LocalFile(insert.uri(), null, null, null, replacement.newText())));
  }

  private static Map<String, Object> position(WorkspaceEdit.Position position) {
    var json = new LinkedHashMap<String, Object>();
    json.put("line", position.line());
    json.put("character", position.character());
    return json;
  }

  /// The members of the element that starts at `start` in `path`, answered from the retained
  /// snapshot.
  public CompletableFuture<Members> members(String path, WorkspaceEdit.Position start) {
    return members(path, start, null);
  }

  /// As above for one snapshot, which is refused as `Content modified` once it is not the retained
  /// one.
  public CompletableFuture<Members> members(
      String path, WorkspaceEdit.Position start, @Nullable String snapshot) {
    var params = new LinkedHashMap<String, Object>();
    params.put("path", path);
    params.put("start", position(start));
    if (snapshot != null) params.put("snapshot", snapshot);
    return Calls.request(channel, "ae/workspace/members", params, MEMBERS, null, Members::of);
  }

  /// Every settings group a used component registered, with the site's block of it and any
  /// authoritative site protections.
  public CompletableFuture<Settings> settings() {
    return settings(null);
  }

  /// As above for one snapshot. An older engine that refuses the protections option is asked once
  /// for effective settings alone.
  public CompletableFuture<Settings> settings(@Nullable String snapshot) {
    var plain = new LinkedHashMap<String, Object>();
    plain.put("effective", true);
    if (snapshot != null) plain.put("snapshot", snapshot);
    var withProtections = new LinkedHashMap<>(plain);
    withProtections.put("protections", true);
    // A compatibility read belongs to the same connection as the attempt that prompted it.
    var pinned = ServeChannel.pinned(channel, channel.generation(), () -> {});
    var result = new CompletableFuture<Settings>();
    var first = readSettings(pinned, withProtections);
    cancelSettingsReadWith(result, first);
    first
        .exceptionallyCompose(failure -> {
          if (result.isDone() || !protectionsRefused(failure))
            return CompletableFuture.failedFuture(failure);
          var fallback = readSettings(pinned, plain);
          cancelSettingsReadWith(result, fallback);
          return fallback;
        })
        .whenComplete((reply, failure) -> {
          if (failure == null) result.complete(reply);
          else result.completeExceptionally(failure);
        });
    return result;
  }

  private static CompletableFuture<Settings> readSettings(
      ServeChannel channel, Map<String, Object> params) {
    return Calls.request(channel, SETTINGS_METHOD, params, SETTINGS, null, Settings::of);
  }

  private static boolean protectionsRefused(Throwable failure) {
    var cause = failure instanceof CompletionException wrapped ? wrapped.getCause() : failure;
    return cause instanceof ServeError error
        && error.code() == -32602
        && "Invalid params".equals(error.getMessage());
  }

  private static void cancelSettingsReadWith(
      CompletableFuture<Settings> result, CompletableFuture<Settings> read) {
    result.whenComplete((reply, failure) -> {
      if (result.isCancelled()) read.cancel(false);
    });
  }

  /// Prints a value as the engine writes it and gives the edit that writes it. Nothing is changed
  /// until the caller applies the edit.
  public CompletableFuture<PrintResult> print(PrintRequest request) {
    return Calls.request(channel, PRINT_METHOD, request.toJson(), PRINT, null, PrintResult::of);
  }

  /// Whether the host can attempt this exact print, including the value or its removal.
  public boolean canPrint(PrintRequest request) {
    return available.supports(request.toJson(), false);
  }

  /// Whether the host can attempt at least one non-null value for this member and snapshot.
  public boolean canPrintSet(ElementTarget target, String member, String snapshot) {
    return available.supports(PrintRequest.remove(target, member).at(snapshot).toJson(), true);
  }

  /// Prints a new settings block as one edit. No member is written by itself.
  public CompletableFuture<PrintResult> printInitialSettings(
      GroupTarget target, Map<String, MemberValue> members, String snapshot) {
    var values = new LinkedHashMap<String, Object>();
    members.forEach((name, value) -> values.put(name, value.toJson()));
    var params = new LinkedHashMap<String, Object>();
    params.put("target", target.toJson());
    params.put("members", values);
    if (snapshot != null) params.put("snapshot", snapshot);
    return Calls.request(channel, PRINT_METHOD, params, PRINT, null, PrintResult::of);
  }
}
