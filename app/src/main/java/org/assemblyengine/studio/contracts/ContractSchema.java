package org.assemblyengine.studio.contracts;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import org.assemblyengine.studio.json.Json;
import org.jspecify.annotations.Nullable;

/// A schema the Engine publishes for `ae serve`, vendored under `serve/schemas` in the resources,
/// and the check of a parsed JSON value against one of its definitions.
///
/// Only the keywords the vendored schemas use are understood. A schema that uses another assertion
/// keyword fails the check outright instead of passing values unchecked, so updating a vendored
/// file cannot quietly weaken the validation. The same check runs on a recorded demo reply and on a
/// live one.
public final class ContractSchema {
  /// A value that does not satisfy a schema, with where in the value the first failure is.
  public static final class Violation extends IllegalArgumentException {
    Violation(String message) {
      super(message);
    }
  }

  private static final String RESOURCES = "/org/assemblyengine/studio/serve/schemas/";

  /// Keywords that describe a schema and assert nothing.
  private static final Set<String> ANNOTATIONS = Set.of("$schema", "$defs", "title", "description");

  private static final Set<String> ASSERTIONS =
      Set.of(
          "type",
          "enum",
          "const",
          "properties",
          "required",
          "dependentRequired",
          "dependentSchemas",
          "additionalProperties",
          "propertyNames",
          "minProperties",
          "maxProperties",
          "items",
          "prefixItems",
          "minItems",
          "maxItems",
          "uniqueItems",
          "contains",
          "minContains",
          "maxContains",
          "minLength",
          "maxLength",
          "pattern",
          "minimum",
          "maximum",
          "$ref",
          "allOf",
          "anyOf",
          "oneOf",
          "not",
          "if",
          "then",
          "else");

  private static final Map<String, ContractSchema> LOADED = new ConcurrentHashMap<>();
  private static final Map<String, Pattern> PATTERNS = new ConcurrentHashMap<>();

  private final String name;
  private final Map<String, @Nullable Object> root;

  private ContractSchema(String name, Map<String, @Nullable Object> root) {
    this.name = name;
    this.root = root;
  }

  /// The vendored schema in `<file>.schema.json`.
  public static ContractSchema named(String file) {
    return LOADED.computeIfAbsent(file, ContractSchema::load);
  }

  private static ContractSchema load(String file) {
    String resource = RESOURCES + file + ".schema.json";
    try (InputStream in = ContractSchema.class.getResourceAsStream(resource)) {
      if (in == null) throw new IllegalStateException("Missing vendored schema " + resource);
      var text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
      var root = Json.object(Objects.requireNonNull(Json.parse(text)));
      vet(file, root);
      return new ContractSchema(file, root);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /// Fails on any keyword in the schema, in any subschema, that the check does not understand, so a
  /// vendored update that adds one is found when the schema loads and not by a value it should have
  /// refused.
  private static void vet(String file, @Nullable Object schema) {
    if (!(schema instanceof Map<?, ?>)) return;
    for (var entry : Json.object(schema).entrySet()) {
      String keyword = entry.getKey();
      var value = entry.getValue();
      if (!ANNOTATIONS.contains(keyword) && !ASSERTIONS.contains(keyword))
        throw new IllegalStateException(file + " uses the unsupported keyword " + keyword);
      switch (keyword) {
        case "properties", "dependentSchemas", "$defs" ->
            Json.object(Objects.requireNonNull(value)).values().forEach(s -> vet(file, s));
        case "prefixItems", "allOf", "anyOf", "oneOf" ->
            Json.array(Objects.requireNonNull(value)).forEach(s -> vet(file, s));
        case "items",
            "contains",
            "additionalProperties",
            "propertyNames",
            "not",
            "if",
            "then",
            "else" ->
            vet(file, value);
        default -> {}
      }
    }
  }

  /// Upgrade parsed events before validating the envelope, including nested root findings.
  public static void upgradeLegacyFinding(@Nullable Object value) {
    if (!(value instanceof Map<?, ?> finding)
        || !(finding.get("explanation") instanceof Map<?, ?> raw)) return;
    var explanation = Json.object(raw);
    explanation.putIfAbsent("primary", null);
    upgradeLegacyFinding(explanation.get("root"));
  }

  /// Terminal findings share the solve contract, including nested root findings.
  public static void validateFindingExplanation(@Nullable Object value) {
    // A saved finding can predate the primary place. Keep every other member subject to the
    // pinned schema, including nested edits and links.
    if (value instanceof Map<?, ?> old && !old.containsKey("primary")) {
      var explanation = new HashMap<>(Json.object(old));
      explanation.put("primary", null);
      value = explanation;
    }
    named("solve-events").validate(value, "explanation");
  }

  /// Checks `value` against the whole schema.
  ///
  /// @throws Violation if the value does not satisfy it
  public void validate(@Nullable Object value) {
    String failure = check(root, value, "");
    if (failure != null) throw new Violation(name + ": " + failure);
  }

  /// Checks `value` against one entry of the schema's `$defs`.
  ///
  /// @throws Violation if the value does not satisfy it
  public void validate(@Nullable Object value, String definition) {
    var defs = Json.object(Objects.requireNonNull(root.get("$defs")));
    if (!defs.containsKey(definition))
      throw new IllegalStateException(name + " has no definition " + definition);
    String failure = check(defs.get(definition), value, "");
    if (failure != null) throw new Violation(name + "#" + definition + ": " + failure);
  }

  /// The first reason `value` fails `schema`, or null when it satisfies it. `at` says where the
  /// value is, as a JSON pointer.
  private @Nullable String check(@Nullable Object schema, @Nullable Object value, String at) {
    if (schema instanceof Boolean allowed) return allowed ? null : at + " is not allowed";
    var rules = Json.object(Objects.requireNonNull(schema));
    // A reference and its sibling assertions all apply. Report the first failure in that order.
    String failure = checkValueRules(rules, value, at);
    if (failure != null) return failure;
    if ((failure = checkNumber(rules, value, at)) != null) return failure;
    if ((failure = checkString(rules, value, at)) != null) return failure;
    if (value instanceof Map<?, ?>
        && (failure = checkObject(rules, Json.object(value), at)) != null) return failure;
    if (value instanceof List<?> list && (failure = checkArray(rules, list, at)) != null)
      return failure;
    return checkCombinations(rules, value, at);
  }

  private @Nullable String checkValueRules(
      Map<String, @Nullable Object> rules, @Nullable Object value, String at) {
    if (rules.get("$ref") instanceof String ref) {
      String failure = check(resolve(ref), value, at);
      if (failure != null) return failure;
    }
    if (rules.containsKey("type") && !typeMatches(rules.get("type"), value))
      return at + " is not of type " + rules.get("type");
    if (rules.containsKey("enum")
        && !Json.array(Objects.requireNonNull(rules.get("enum"))).contains(value))
      return at + " is not one of " + rules.get("enum");
    if (rules.containsKey("const") && !Objects.equals(rules.get("const"), value))
      return at + " is not " + rules.get("const");
    return null;
  }

  private @Nullable String checkNumber(
      Map<String, @Nullable Object> rules, @Nullable Object value, String at) {
    if (!(value instanceof Long) && !(value instanceof BigDecimal)) return null;
    var number = new BigDecimal(value.toString());
    if (rules.containsKey("minimum")
        && number.compareTo(new BigDecimal(Objects.requireNonNull(rules.get("minimum")).toString()))
            < 0) return at + " is below " + rules.get("minimum");
    if (rules.containsKey("maximum")
        && number.compareTo(new BigDecimal(Objects.requireNonNull(rules.get("maximum")).toString()))
            > 0) return at + " is above " + rules.get("maximum");
    return null;
  }

  private @Nullable String checkString(
      Map<String, @Nullable Object> rules, @Nullable Object value, String at) {
    if (!(value instanceof String text)) return null;
    int length = text.codePointCount(0, text.length());
    if (rules.containsKey("minLength") && length < count(rules, "minLength"))
      return at + " is shorter than " + rules.get("minLength");
    if (rules.containsKey("maxLength") && length > count(rules, "maxLength"))
      return at + " is longer than " + rules.get("maxLength");
    if (rules.get("pattern") instanceof String pattern
        && !PATTERNS.computeIfAbsent(pattern, ContractSchema::compilePattern).matcher(text).find())
      return at + " does not match " + pattern;
    return null;
  }

  private static Pattern compilePattern(String pattern) {
    // ECMAScript's end anchor does not match before a final line break. Java's does.
    var translated = new StringBuilder(pattern.length());
    boolean inClass = false;
    for (int i = 0; i < pattern.length(); i++) {
      char c = pattern.charAt(i);
      if (c == '\\') {
        translated.append(c).append(pattern.charAt(++i));
      } else {
        if (c == '[') inClass = true;
        else if (c == ']') inClass = false;
        if (c == '$' && !inClass) translated.append("\\z");
        else translated.append(c);
      }
    }
    return Pattern.compile(translated.toString());
  }

  private @Nullable String checkObject(
      Map<String, @Nullable Object> rules, Map<String, @Nullable Object> object, String at) {
    String shapeFailure = checkObjectShape(rules, object, at);
    if (shapeFailure != null) return shapeFailure;
    // A dependent schema checks the whole object, not just the triggering member.
    if (rules.get("dependentSchemas") instanceof Map<?, ?> dependencies) {
      for (var dependency : dependencies.entrySet()) {
        if (!object.containsKey(dependency.getKey())) continue;
        String failure = check(dependency.getValue(), object, at);
        if (failure != null) return failure;
      }
    }
    var properties =
        rules.get("properties") instanceof Map<?, ?> declared ? Json.object(declared) : null;
    for (var member : object.entrySet()) {
      String path = at + "/" + member.getKey();
      if (rules.containsKey("propertyNames")) {
        String failure = check(rules.get("propertyNames"), member.getKey(), path + " (name)");
        if (failure != null) return failure;
      }
      @Nullable Object schema;
      if (properties != null && properties.containsKey(member.getKey()))
        schema = properties.get(member.getKey());
      else if (rules.containsKey("additionalProperties"))
        schema = rules.get("additionalProperties");
      else continue;
      String failure = check(schema, member.getValue(), path);
      if (failure != null) return failure;
    }
    return null;
  }

  private static @Nullable String checkObjectShape(
      Map<String, @Nullable Object> rules, Map<String, @Nullable Object> object, String at) {
    if (rules.containsKey("minProperties") && object.size() < count(rules, "minProperties"))
      return at + " has fewer than " + rules.get("minProperties") + " members";
    if (rules.containsKey("maxProperties") && object.size() > count(rules, "maxProperties"))
      return at + " has more than " + rules.get("maxProperties") + " members";
    // Explicit null satisfies presence; the member schema decides whether null is a valid value.
    if (rules.get("required") instanceof List<?> required)
      for (Object key : required) if (!object.containsKey(key)) return at + " lacks " + key;
    if (rules.get("dependentRequired") instanceof Map<?, ?> dependencies) {
      for (var dependency : dependencies.entrySet()) {
        if (!object.containsKey(dependency.getKey())) continue;
        for (var key : Json.array(Objects.requireNonNull(dependency.getValue())))
          if (!object.containsKey(key))
            return at + " lacks " + key + " required by " + dependency.getKey();
      }
    }
    return null;
  }

  private @Nullable String checkArray(
      Map<String, @Nullable Object> rules, List<?> list, String at) {
    if (rules.containsKey("minItems") && list.size() < count(rules, "minItems"))
      return at + " has fewer than " + rules.get("minItems") + " items";
    if (rules.containsKey("maxItems") && list.size() > count(rules, "maxItems"))
      return at + " has more than " + rules.get("maxItems") + " items";
    if (Boolean.TRUE.equals(rules.get("uniqueItems")) && new HashSet<>(list).size() != list.size())
      return at + " repeats an item";
    String counted = checkContains(rules, list, at);
    if (counted != null) return counted;
    var prefix = rules.get("prefixItems") instanceof List<?> p ? p : List.of();
    for (int i = 0; i < list.size(); i++) {
      @Nullable Object schema;
      if (i < prefix.size()) schema = prefix.get(i);
      else if (rules.containsKey("items")) schema = rules.get("items");
      else continue;
      String failure = check(schema, list.get(i), at + "/" + i);
      if (failure != null) return failure;
    }
    return null;
  }

  /// `minContains` and `maxContains` count the items that satisfy `contains`, and mean nothing
  /// without it. At least one has to unless `minContains` says otherwise.
  private @Nullable String checkContains(
      Map<String, @Nullable Object> rules, List<?> list, String at) {
    if (!rules.containsKey("contains")) return null;
    var wanted = rules.get("contains");
    long matching = list.stream().filter(item -> check(wanted, item, at) == null).count();
    if (matching < (rules.containsKey("minContains") ? count(rules, "minContains") : 1L))
      return at + " has too few items of the kind it must contain";
    if (rules.containsKey("maxContains") && matching > count(rules, "maxContains"))
      return at + " has too many items of the kind it may contain";
    return null;
  }

  private @Nullable String checkCombinations(
      Map<String, @Nullable Object> rules, @Nullable Object value, String at) {
    if (rules.get("allOf") instanceof List<?> all)
      for (Object schema : all) {
        String failure = check(schema, value, at);
        if (failure != null) return failure;
      }
    if (rules.get("anyOf") instanceof List<?> any
        && any.stream().noneMatch(schema -> check(schema, value, at) == null))
      return at + " matches none of the alternatives";
    if (rules.get("oneOf") instanceof List<?> one) {
      long matching = one.stream().filter(schema -> check(schema, value, at) == null).count();
      if (matching != 1) return at + " matches " + matching + " of the exclusive alternatives";
    }
    if (rules.containsKey("not") && check(rules.get("not"), value, at) == null)
      return at + " matches what the schema forbids";
    if (rules.containsKey("if")) {
      boolean holds = check(rules.get("if"), value, at) == null;
      if (holds && rules.containsKey("then")) return check(rules.get("then"), value, at);
      if (!holds && rules.containsKey("else")) return check(rules.get("else"), value, at);
    }
    return null;
  }

  private @Nullable Object resolve(String ref) {
    if (!ref.startsWith("#/")) throw new IllegalStateException("Unsupported reference " + ref);
    Object target = root;
    for (String step : ref.substring(2).split("/")) {
      if (!(target instanceof Map<?, ?> map) || !map.containsKey(step))
        throw new IllegalStateException(name + " has no " + ref);
      target = map.get(step);
    }
    return target;
  }

  /// The value of a keyword that counts something.
  private static long count(Map<String, @Nullable Object> rules, String keyword) {
    return (Long) Objects.requireNonNull(rules.get(keyword));
  }

  private static boolean typeMatches(@Nullable Object type, @Nullable Object value) {
    if (type instanceof List<?> alternatives)
      return alternatives.stream().anyMatch(t -> typeMatches(t, value));
    return switch ((String) Objects.requireNonNull(type)) {
      case "object" -> value instanceof Map<?, ?>;
      case "array" -> value instanceof List<?>;
      case "string" -> value instanceof String;
      case "boolean" -> value instanceof Boolean;
      case "null" -> value == null;
      // The protocol's numbers are integers alone, so a value the engine wrote with a fraction or
      // exponent is not one even when it is whole.
      case "integer" -> value instanceof Long;
      case "number" -> value instanceof Long || value instanceof BigDecimal;
      default -> throw new IllegalStateException("Unsupported type " + type);
    };
  }
}
