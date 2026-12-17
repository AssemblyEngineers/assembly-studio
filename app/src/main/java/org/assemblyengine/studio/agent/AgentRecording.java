package org.assemblyengine.studio.agent;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import org.assemblyengine.studio.json.Json;

/// A reduced, scrubbed agent recording. Notifications and permissions use the live ACP parser.
public final class AgentRecording {
  private AgentRecording() {}

  /// Replays the recording in order.
  ///
  /// A prompt block with an `attachment` label is a note the builder attached to the message:
  /// `attachment` hears the label and what was sent for it, and `user` hears only the words.
  public static void replay(
      Consumer<String> user,
      Consumer<String> attachment,
      Consumer<AgentProtocol.Update> update,
      BiConsumer<AgentProtocol.PermissionRequest, AgentProtocol.PermissionDecision> permission) {
    var waiting = new LinkedHashMap<Object, AgentProtocol.PermissionRequest>();
    try (var input = AgentRecording.class.getResourceAsStream("demo-session.jsonl")) {
      if (input == null) throw new IllegalStateException("Missing recorded agent session");
      try (var lines = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8))) {
        String line;
        while ((line = lines.readLine()) != null) {
          var entry = Json.object(Json.parse(line));
          var message = Json.object(entry.get("msg"));
          var method = message.get("method");
          if ("session/prompt".equals(method)) {
            prompt(Json.object(message.get("params")), user, attachment);
          } else if ("session/update".equals(method)) {
            update.accept(AgentProtocol.update(message.get("params")));
          } else if ("session/request_permission".equals(method)) {
            waiting.put(message.get("id"), AgentProtocol.permission(message.get("params")));
          } else if ("client->agent".equals(entry.get("dir")) && message.containsKey("result")) {
            var request = waiting.remove(message.get("id"));
            if (request == null) continue;
            var outcome = Json.object(Json.object(message.get("result")).get("outcome"));
            var decision =
                "selected".equals(outcome.get("outcome"))
                    ? AgentProtocol.PermissionDecision.select(
                        AgentProtocol.string(outcome, "optionId"))
                    : AgentProtocol.PermissionDecision.cancel();
            if (decision.optionId().isPresent()
                && request.options().stream()
                    .noneMatch(option -> option.id().equals(decision.optionId().get())))
              throw new IllegalArgumentException("Recorded permission option was not offered");
            permission.accept(request, decision);
          }
        }
      }
      if (!waiting.isEmpty()) throw new IllegalArgumentException("Unanswered recorded permission");
    } catch (IOException failure) {
      throw new IllegalStateException("Cannot read recorded agent session", failure);
    }
  }

  /// The words come first, then what went with them, as the thread shows them.
  private static void prompt(Map<?, ?> params, Consumer<String> user, Consumer<String> attachment) {
    var attached = new ArrayList<String>();
    for (var block : (List<?>) params.get("prompt")) {
      var fields = Json.object(block);
      var text = AgentProtocol.string(fields, "text");
      if (fields.get("attachment") instanceof String label) attached.add(label + " · " + text);
      else user.accept(text);
    }
    attached.forEach(attachment);
  }
}
