package org.assemblyengine.studio.agent;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.studio.json.Json;
import org.jspecify.annotations.Nullable;

/// The fields of a tool call as an agent sent them, taken in within the limits of [AgentLimits].
///
/// This is where a call's JSON becomes Studio's values. Every text in it is held as [AgentSaid] and
/// cut at the limit for its place, every list and object is cut at its limit with a count of what
/// was cut, and nothing nests deeper than [AgentLimits#DEPTH]. The code that shows a call reads it
/// through [AgentToolText] and never sees the JSON.
public final class AgentFields {
  /// What stands in a list or an object for the values cut from it.
  record Cut(int more) {}

  // The fields that say what a request asks for. The others, such as the status, say how the
  // call is going.
  private static final Set<String> ASKS =
      Set.of("kind", "title", "rawInput", "locations", "content");

  // The fields Studio reads. They are taken in before any other, so a call cannot spend its limits
  // on fields of its own making and leave these out.
  private static final List<String> READ =
      List.of("kind", "status", "title", "rawInput", "locations", "content", "rawOutput", "_meta");

  private static final AgentFields NONE = new AgentFields(Map.of());

  private final Map<String, @Nullable Object> tree;
  private final int characters;

  private AgentFields(Map<String, @Nullable Object> tree) {
    this.tree = tree;
    this.characters = count(tree);
  }

  private static int count(@Nullable Object value) {
    if (value instanceof AgentSaid said) return said.length();
    int sum = 0;
    if (value instanceof Map<?, ?> map)
      for (var entry : map.entrySet())
        sum += String.valueOf(entry.getKey()).length() + count(entry.getValue());
    if (value instanceof List<?> items) for (var item : items) sum += count(item);
    return sum;
  }

  /// How many characters of an agent's text these fields hold.
  public int characters() {
    return characters;
  }

  public static AgentFields none() {
    return NONE;
  }

  /// Takes in the fields of a call.
  public static AgentFields of(Map<String, ?> sent) {
    return new AgentFields(object(sent, "", 0, budget()));
  }

  // What is left for one call: values, then characters.
  private static int[] budget() {
    return new int[] {AgentLimits.VALUES, AgentLimits.CALL};
  }

  private static Iterable<? extends Map.Entry<?, ?>> ordered(Map<?, ?> sent, int depth) {
    if (depth > 0) return sent.entrySet();
    var first = new ArrayList<Map.Entry<?, ?>>();
    var rest = new ArrayList<Map.Entry<?, ?>>();
    for (var entry : sent.entrySet())
      (READ.contains(String.valueOf(entry.getKey())) ? first : rest).add(entry);
    first.addAll(rest);
    return first;
  }

  private static Map<String, @Nullable Object> object(
      Map<?, ?> sent, String path, int depth, int[] budget) {
    var copy = new LinkedHashMap<String, @Nullable Object>();
    int limit = AgentLimits.ENTRIES;
    int taken = 0;
    // What was cut from these fields before stays counted, and takes no place of its own.
    int cutBefore = sent.get("…") instanceof Cut cut ? cut.more() : 0;
    for (var entry : ordered(sent, depth)) {
      if (taken == limit || budget[0] <= 0) break;
      if (entry.getValue() instanceof Cut && "…".equals(entry.getKey())) continue;
      var name = String.valueOf(entry.getKey());
      // The name of a field is the agent's too. A long one is cut, and a cut name that is
      // already there is not written over.
      var key =
          name.length() > AgentLimits.KEY ? AgentSaid.cut(name, AgentLimits.KEY, 1).code() : name;
      if (copy.containsKey(key)) continue;
      budget[1] -= key.length();
      copy.put(
          key, value(entry.getValue(), path.isEmpty() ? key : path + "." + key, depth, budget));
      taken++;
    }
    int given = sent.size() - (sent.get("…") instanceof Cut ? 1 : 0);
    if (given > taken || cutBefore > 0) copy.put("…", new Cut(given - taken + cutBefore));
    return Collections.unmodifiableMap(copy);
  }

  private static @Nullable Object value(
      @Nullable Object sent, String path, int depth, int[] budget) {
    budget[0]--;
    if (sent instanceof String text) return within(text(text, path), budget);
    if (sent instanceof AgentSaid said) return within(said, budget);
    if (sent instanceof Map<?, ?> map)
      return depth >= AgentLimits.DEPTH
          ? new Cut(map.size())
          : object(map, path, depth + 1, budget);
    if (sent instanceof List<?> items) {
      if (depth >= AgentLimits.DEPTH) return new Cut(items.size());
      int limit =
          switch (path) {
            case "content" -> AgentLimits.CONTENT_BLOCKS;
            case "locations" -> AgentLimits.LOCATIONS;
            default -> AgentLimits.ENTRIES;
          };
      var copy = new ArrayList<@Nullable Object>();
      int more = 0;
      int given = 0;
      for (var item : items) {
        // What was cut from this list before stays counted.
        if (item instanceof Cut cut) {
          more += cut.more();
          continue;
        }
        given++;
        if (copy.size() == limit || budget[0] <= 0) continue;
        copy.add(value(item, path + "[]", depth + 1, budget));
      }
      more += given - copy.size();
      if (more > 0) copy.add(new Cut(more));
      return Collections.unmodifiableList(copy);
    }
    return sent;
  }

  /// The text, cut to what the call has left for all of its texts, or to [AgentLimits#KEPT]
  /// characters when nothing is left.
  private static AgentSaid within(AgentSaid said, int[] budget) {
    // A text always keeps a short start, so a path or a word is there to be read and what was cut
    // is marked on it, however much came before it.
    var kept = said.shortened(Math.max(AgentLimits.KEPT, budget[1]));
    budget[1] -= kept.length();
    return kept;
  }

  private static AgentSaid text(String text, String path) {
    return switch (path) {
      case "title", "name" -> AgentSaid.cut(text, AgentLimits.TITLE, Integer.MAX_VALUE);
      case "rawInput.command" ->
          AgentSaid.cut(text, AgentLimits.COMMAND, AgentLimits.COMMAND_LINES);
      case "content[].oldText", "content[].newText" ->
          AgentSaid.cut(text, AgentLimits.DIFF, AgentLimits.DIFF_LINES);
      default -> AgentSaid.of(text);
    };
  }

  /// These fields with `later` ones over them, as an agent fills a call in over several updates.
  public AgentFields merged(AgentFields later) {
    if (later.tree.isEmpty()) return this;
    var merged = new LinkedHashMap<>(tree);
    merged.putAll(later.tree);
    // The limits of one message hold for the whole call: an agent that adds fields with every
    // update gets no more entries, values or characters than one that sends them at once.
    return new AgentFields(object(merged, "", 0, budget()));
  }

  /// These fields without their long texts, for a call whose texts the conversation no longer has
  /// room for. Each long text is cut to [AgentLimits#KEPT] characters and says that it is cut.
  public AgentFields shed() {
    return new AgentFields(shed(tree));
  }

  @SuppressWarnings("unchecked")
  private static <T> T shed(T value) {
    if (value instanceof AgentSaid said) return (T) said.shortened(AgentLimits.KEPT);
    if (value instanceof Map<?, ?> map) {
      var copy = new LinkedHashMap<Object, Object>();
      map.forEach((key, item) -> copy.put(key, shed(item)));
      return (T) Collections.unmodifiableMap(copy);
    }
    if (value instanceof List<?> items)
      return (T) Collections.unmodifiableList(items.stream().map(AgentFields::shed).toList());
    return value;
  }

  /// These fields with a title, when they have none.
  public AgentFields titled(AgentSaid title) {
    if (title.isBlank() || tree.containsKey("title")) return this;
    var titled = new LinkedHashMap<>(tree);
    titled.put("title", title.shortened(AgentLimits.TITLE));
    return new AgentFields(Collections.unmodifiableMap(titled));
  }

  /// Whether `other` asks for the same thing: the same kind, title, input, places and content. The
  /// status of a call and its output are not part of what it asks.
  public boolean asksTheSameAs(AgentFields other) {
    for (var key : ASKS)
      if (!java.util.Objects.equals(tree.get(key), other.tree.get(key))) return false;
    return true;
  }

  /// The word under `key` when it is one of `known`, and an empty string otherwise. A word Studio
  /// acts on, such as a kind or a status, is only ever one it knows.
  public String word(String key, String... known) {
    if (tree.get(key) instanceof AgentSaid said)
      for (var word : known) if (word.equals(said.raw())) return word;
    return "";
  }

  /// Whether every field that says what the call asks for is here whole. It is not when a list or
  /// an object in them was cut at a limit, or when a field was left out of the call for want of
  /// room. Studio decides by what it has read, so a call with more than it read is a call it cannot
  /// be sure of: a 21st location, or a path dropped because the input spent the call's values, may
  /// be the one that matters.
  public boolean whole() {
    if (tree.get("…") instanceof Cut) return false;
    for (var key : ASKS) if (cutIn(tree.get(key))) return false;
    return true;
  }

  private static boolean cutIn(@Nullable Object value) {
    if (value instanceof Cut) return true;
    if (value instanceof Map<?, ?> map) return map.values().stream().anyMatch(AgentFields::cutIn);
    if (value instanceof List<?> items) return items.stream().anyMatch(AgentFields::cutIn);
    return false;
  }

  /// All the fields as JSON, for the details of a row.
  public AgentSaid json() {
    return AgentSaid.cut(Json.encode(plain(tree)), AgentLimits.DIFF, Integer.MAX_VALUE);
  }

  private static @Nullable Object plain(@Nullable Object value) {
    if (value instanceof AgentSaid said) return said.raw() + (said.isCut() ? " (cut)" : "");
    if (value instanceof Cut cut) return cut.more() + " more not shown";
    if (value instanceof Map<?, ?> map) {
      var copy = new LinkedHashMap<String, @Nullable Object>();
      map.forEach((key, item) -> copy.put(String.valueOf(key), plain(item)));
      return copy;
    }
    if (value instanceof List<?> items) return items.stream().map(AgentFields::plain).toList();
    return value;
  }

  Map<String, @Nullable Object> tree() {
    return tree;
  }

  @Override
  public boolean equals(Object other) {
    return other instanceof AgentFields fields && tree.equals(fields.tree);
  }

  @Override
  public int hashCode() {
    return tree.hashCode();
  }

  @Override
  public String toString() {
    return json().code();
  }
}
