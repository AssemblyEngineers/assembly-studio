package org.assemblyengine.studio.agent;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import org.assemblyengine.studio.json.Json;

/// A reduced, scrubbed agent recording. Notifications and permissions use the live ACP parser.
public final class AgentRecording {
  private AgentRecording() {}

  public static void replay(
      Consumer<String> user,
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
            var params = Json.object(message.get("params"));
            for (var block : (java.util.List<?>) params.get("prompt"))
              user.accept(AgentProtocol.string(Json.object(block), "text"));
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
}
