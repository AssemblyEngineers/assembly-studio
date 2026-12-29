package org.assemblyengine.studio.agent;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import org.assemblyengine.studio.json.Json;
import org.jspecify.annotations.Nullable;

/// A reduced, scrubbed agent recording. Notifications and permissions use the live ACP parser.
public final class AgentRecording {
  private AgentRecording() {}

  /// Replays the recording in order.
  ///
  /// Each message is as Studio sent it. ACP's text blocks have no field for a note the builder
  /// attached, so a prompt's entry lists its notes in `attached`, beside the message, and they were
  /// sent as its first blocks, as Studio sends them. `attachment` hears each note's label and
  /// words, and `user` hears only the blocks after them.
  public static void replay(
      Consumer<String> user,
      Consumer<String> attachment,
      Consumer<AgentProtocol.Update> update,
      BiConsumer<AgentProtocol.PermissionRequest, AgentProtocol.PermissionDecision> permission) {
    var waiting = new LinkedHashMap<@Nullable Object, AgentProtocol.PermissionRequest>();
    try (var input = AgentRecording.class.getResourceAsStream("demo-session.jsonl")) {
      if (input == null) throw new IllegalStateException("Missing recorded agent session");
      try (var lines = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8))) {
        String line;
        while ((line = lines.readLine()) != null) {
          var entry = Json.object(Objects.requireNonNull(Json.parse(line)));
          var message = Json.object(Objects.requireNonNull(entry.get("msg")));
          var method = message.get("method");
          if ("session/prompt".equals(method)) {
            prompt(
                entry,
                Json.object(Objects.requireNonNull(message.get("params"))),
                user,
                attachment);
          } else if ("session/update".equals(method)) {
            update.accept(AgentProtocol.update(message.get("params")));
          } else if ("session/request_permission".equals(method)) {
            waiting.put(message.get("id"), AgentProtocol.permission(message.get("params")));
          } else if ("client->agent".equals(entry.get("dir")) && message.containsKey("result")) {
            var request = waiting.remove(message.get("id"));
            if (request == null) continue;
            var result = Json.object(Objects.requireNonNull(message.get("result")));
            var outcome = Json.object(Objects.requireNonNull(result.get("outcome")));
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
  private static void prompt(
      Map<?, ?> entry, Map<?, ?> params, Consumer<String> user, Consumer<String> attachment) {
    var notes = entry.get("attached") instanceof List<?> listed ? listed : List.of();
    var blocks = (List<?>) Objects.requireNonNull(params.get("prompt"));
    if (notes.size() > blocks.size())
      throw new IllegalArgumentException("Recorded prompt lists more notes than it sent");
    for (var block : blocks.subList(notes.size(), blocks.size()))
      user.accept(AgentProtocol.string(Json.object(block), "text"));
    for (var listed : notes) {
      var note = Json.object(listed);
      attachment.accept(
          AgentProtocol.string(note, "label") + " · " + AgentProtocol.string(note, "note"));
    }
  }
}
