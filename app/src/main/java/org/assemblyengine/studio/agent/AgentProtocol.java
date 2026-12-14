package org.assemblyengine.studio.agent;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.studio.json.Json;

/// ACP version 1 boundary values. Unknown update kinds remain available without reparsing JSON.
///
/// This is where an agent's messages become Studio's values, and the agent is not trusted. So every
/// text an agent chose is an [AgentSaid] here, cut at its limit from [AgentLimits], and the fields
/// of a call are an [AgentFields]. The only strings are ids, which are answered with and never
/// shown, and words that are checked against the ones Studio knows.
public final class AgentProtocol {
  public static final int VERSION = 1;

  private AgentProtocol() {}

  public record AgentInfo(AgentSaid name, AgentSaid title, AgentSaid version) {}

  public record Initialized(int protocolVersion, Optional<AgentInfo> agent) {}

  public record Session(String id, long generation) {}

  /// @param stopReason one of the protocol's reasons, or an empty string for any other word
  public record PromptResult(String stopReason) {
    public PromptResult {
      stopReason =
          List.of("end_turn", "max_tokens", "max_turn_requests", "refusal", "cancelled")
                  .contains(stopReason)
              ? stopReason
              : "";
    }
  }

  public record ToolCall(
      String id, AgentSaid name, AgentSaid title, Optional<AgentSaid> command, AgentFields fields) {
    /// A call from the fields it was sent with, as [#tool] reads one from a message.
    public static ToolCall of(Map<String, ?> sent) {
      return tool(Json.object(sent));
    }
  }

  /// @param kind one of the protocol's four kinds, or an empty string for any other word
  public record PermissionOption(String id, AgentSaid name, String kind) {
    public PermissionOption {
      kind =
          List.of("allow_once", "allow_always", "reject_once", "reject_always").contains(kind)
              ? kind
              : "";
    }
  }

  /// @param moreOptions how many choices past [AgentLimits#OPTIONS] the agent sent, which are not
  ///   offered
  /// @param sameIds whether two choices had the same id. Such a request has no choices: an answer
  ///   to it would not say which one was meant, so Studio refuses it and says so.
  /// @param permanent how many choices to allow from now on the agent sent, which are not offered.
  ///   Such a choice writes a rule into the site that later sessions would read, and Studio never
  ///   grants one: what the agent may do is Studio's, for each session.
  public record PermissionRequest(
      String sessionId,
      ToolCall tool,
      List<PermissionOption> options,
      int moreOptions,
      boolean sameIds,
      int permanent) {
    public PermissionRequest {
      options = List.copyOf(options);
    }

    public PermissionRequest(String sessionId, ToolCall tool, List<PermissionOption> options) {
      this(sessionId, tool, options, 0, false, 0);
    }

    /// Whether Claude Code asks this for a sandboxed command that tries to reach a host. Its
    /// sandbox has no host allowed, so every such attempt is a request.
    public boolean network() {
      return tool.name().code().equals("SandboxNetworkAccess");
    }

    /// Whether allowing was offered only for good, so Studio can only deny the request.
    public boolean onlyPermanent() {
      return permanent > 0 && options.stream().noneMatch(o -> o.kind().equals("allow_once"));
    }
  }

  /// An absent option cancels the request; selection is checked against the offered options.
  public record PermissionDecision(Optional<String> optionId) {
    public static PermissionDecision select(String id) {
      return new PermissionDecision(Optional.of(id));
    }

    public static PermissionDecision cancel() {
      return new PermissionDecision(Optional.empty());
    }
  }

  public sealed interface Update permits TextUpdate, ToolUpdate, OtherUpdate {
    String sessionId();
  }

  /// @param kind `agent_message_chunk`, `agent_thought_chunk` or `user_message_chunk`
  public record TextUpdate(String sessionId, String kind, AgentSaid text) implements Update {}

  /// @param kind `tool_call` or `tool_call_update`
  public record ToolUpdate(String sessionId, String kind, ToolCall tool) implements Update {}

  public record OtherUpdate(String sessionId, AgentSaid kind, AgentFields details)
      implements Update {}

  public static final class Refusal extends RuntimeException {
    private final long code;
    private final Object data;

    Refusal(long code, String message, Object data) {
      // The message is the agent's. It is cut here and shown through [AgentSaid#code(String)].
      super(message == null || message.length() <= AgentLimits.TEXT ? message : cut(message));
      this.code = code;
      this.data = immutable(data);
    }

    public long code() {
      return code;
    }

    public Object data() {
      return data;
    }
  }

  private static String cut(String message) {
    int end = AgentLimits.TEXT;
    if (Character.isHighSurrogate(message.charAt(end - 1))) end--;
    return message.substring(0, end) + " …";
  }

  static Initialized initialized(Object result) {
    var value = object(result);
    var version = value.get("protocolVersion");
    if (!(version instanceof Long n) || n != VERSION)
      throw new IllegalArgumentException("Agent does not support ACP protocol version 1");
    Optional<AgentInfo> info = Optional.empty();
    if (value.get("agentInfo") != null) {
      var agent = object(value.get("agentInfo"));
      info =
          Optional.of(
              new AgentInfo(
                  label(string(agent, "name")),
                  label(optional(agent, "title").orElse("")),
                  label(string(agent, "version"))));
    }
    return new Initialized(VERSION, info);
  }

  static Update update(Object params) {
    var value = object(params);
    var id = id(value, "sessionId");
    var update = object(value.get("update"));
    var kind = string(update, "sessionUpdate");
    if (kind.equals("agent_message_chunk")
        || kind.equals("agent_thought_chunk")
        || kind.equals("user_message_chunk")) {
      var content = object(update.get("content"));
      if ("text".equals(content.get("type")))
        return new TextUpdate(
            id, kind, AgentSaid.cut(string(content, "text"), AgentLimits.CHUNK, Integer.MAX_VALUE));
    }
    if (kind.equals("tool_call") || kind.equals("tool_call_update"))
      return new ToolUpdate(id, kind, tool(update));
    return new OtherUpdate(id, label(kind), AgentFields.of(update));
  }

  static PermissionRequest permission(Object params) {
    var value = object(params);
    var options = new ArrayList<PermissionOption>();
    if (!(value.get("options") instanceof List<?> items))
      throw new IllegalArgumentException("Permission options must be an array");
    boolean sameIds = false;
    int permanent = 0;
    int read = 0;
    var ids = new java.util.HashSet<String>();
    for (var item : items) {
      if (options.size() == AgentLimits.OPTIONS) break;
      read++;
      var option = object(item);
      var id = id(option, "optionId");
      sameIds |= !ids.add(id);
      if ("allow_always".equals(option.get("kind"))) {
        permanent++;
        continue;
      }
      // Studio names each choice by its kind in its own words, so a label that is missing or is
      // not text costs the choice nothing. Only the id, which is what is answered with, must be
      // there.
      options.add(
          new PermissionOption(
              id,
              AgentSaid.cut(optional(option, "name").orElse(""), AgentLimits.OPTION_LABEL, 1),
              optional(option, "kind").orElse("")));
    }
    return new PermissionRequest(
        id(value, "sessionId"),
        tool(object(value.get("toolCall"))),
        sameIds ? List.of() : options,
        items.size() - read,
        sameIds,
        permanent);
  }

  private static ToolCall tool(Map<String, Object> value) {
    var fields = AgentFields.of(value);
    return new ToolCall(
        id(value, "toolCallId"),
        label(optional(value, "name").orElse("")),
        label(optional(value, "title").orElse("")),
        AgentToolText.commandOf(fields),
        fields);
  }

  private static AgentSaid label(String text) {
    return AgentSaid.cut(text, AgentLimits.TITLE, Integer.MAX_VALUE);
  }

  /// An id, which is answered with and compared, so it is taken whole or not at all.
  private static String id(Map<String, Object> value, String key) {
    var id = string(value, key);
    if (id.length() > AgentLimits.ID) throw new IllegalArgumentException("ACP id too long: " + key);
    return id;
  }

  static Map<String, Object> object(Object value) {
    if (!(value instanceof Map<?, ?>)) throw new IllegalArgumentException("Expected an ACP object");
    return Json.object(value);
  }

  static String string(Map<String, Object> value, String key) {
    if (!(value.get(key) instanceof String text) || text.isEmpty())
      throw new IllegalArgumentException("Missing ACP string: " + key);
    return text;
  }

  /// The text under `key`, or nothing when there is none or it is not text. What an agent puts in a
  /// field that only describes its call, such as a title or a command, never stops the call from
  /// being shown: a command that is a number or a list is shown by [AgentToolText] as what it is.
  private static Optional<String> optional(Map<String, Object> value, String key) {
    return value.get(key) instanceof String text ? Optional.of(text) : Optional.empty();
  }

  private static Map<String, Object> freeze(Map<String, Object> value) {
    var copy = new LinkedHashMap<String, Object>();
    value.forEach((key, item) -> copy.put(key, immutable(item)));
    return Collections.unmodifiableMap(copy);
  }

  private static Object immutable(Object value) {
    if (value instanceof Map<?, ?>) return freeze(object(value));
    if (value instanceof List<?> items)
      return items.stream().map(AgentProtocol::immutable).toList();
    return value;
  }
}
