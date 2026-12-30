package org.assemblyengine.studio.lsp;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;
import org.assemblyengine.studio.json.Json;
import org.jspecify.annotations.Nullable;

/// An error reply from `ae serve`, kept as the code, message and data the contract gives so that a
/// caller can tell a stopped compile from a stale request and show each as what it is.
public final class ServeRefusal extends IOException {
  private static final long CONTENT_MODIFIED = -32801;
  private static final String CONTENT_MODIFIED_MESSAGE = "Content modified";

  private final long code;
  private final Map<String, Object> data;

  /// A refusal with the code, message and data of an `ae serve` error. Public for a caller that
  /// replays recorded replies and so builds the refusal the connection would have.
  public ServeRefusal(long code, String message, Map<String, ? extends @Nullable Object> data) {
    super(message);
    this.code = code;
    // A null member says nothing, and an unmodifiable map cannot hold one.
    this.data =
        data.entrySet().stream()
            .filter(member -> member.getValue() != null)
            .collect(
                Collectors.toUnmodifiableMap(
                    Map.Entry::getKey, member -> Objects.requireNonNull(member.getValue())));
  }

  /// Reads the `error` member of a response, tolerating members the contract does not give.
  static ServeRefusal of(@Nullable Object error) {
    if (!(error instanceof Map<?, ?>)) return new ServeRefusal(0, String.valueOf(error), Map.of());
    var map = Json.object(error);
    long code = map.get("code") instanceof Long n ? n : 0;
    String message = map.get("message") instanceof String s ? s : "Unknown error";
    Map<String, @Nullable Object> data =
        map.get("data") instanceof Map<?, ?> ? Json.object(map.get("data")) : Map.of();
    return new ServeRefusal(code, message, data);
  }

  /// The JSON-RPC error code.
  public long code() {
    return code;
  }

  /// The members of the error's `data`, empty when it has none.
  public Map<String, Object> data() {
    return data;
  }

  /// Whether the service says its compile was stopped, so retained results are stale.
  public boolean compileStopped() {
    return code == -32803 && message().equals("Compile stopped");
  }

  /// The constructors are only given a message, so there is one to compare.
  private String message() {
    return Objects.requireNonNull(getMessage());
  }

  static ServeRefusal superseded() {
    return new ServeRefusal(CONTENT_MODIFIED, CONTENT_MODIFIED_MESSAGE, Map.of());
  }

  /// Whether the request was made for state that has since changed. Asking again is the answer.
  public boolean contentModified() {
    return code == CONTENT_MODIFIED && message().equals(CONTENT_MODIFIED_MESSAGE);
  }

  /// A sentence for the user, by the code and message that `ae serve` documents.
  public String describe() {
    if (compileStopped()) return compileStopped(data.get("reason"));
    if (contentModified()) return "The site changed before the engine could finish.";
    return switch ((int) code) {
      case -32803 -> refused();
      case -32602 -> invalidParams();
      case -32002 -> "The engine is still starting.";
      case -32800 -> "The task was cancelled.";
      case -32600 -> "The engine is stopping.";
      case -32601 -> "This engine can’t do this task.";
      default -> "The engine couldn’t finish this task.";
    };
  }

  /// The message of an error written for people, such as why the engine won't serve this folder. A
  /// fault in the protocol or inside the engine has none.
  Optional<String> messageForPeople() {
    if (code == 0 || code == -32700 || code == -32600 || code == -32601 || code == -32603) {
      return Optional.empty();
    }
    // The protocol answers bad parameters under -32602 too, in a bare phrase such as "Invalid
    // params", so with that code only a whole sentence, ending in a period, was written for people.
    return Optional.of(message())
        .filter(said -> !said.isBlank() && !said.equals("Unknown error"))
        .filter(said -> code != -32602 || said.endsWith("."));
  }

  /// Verbatim engine reason and structured data, for copyable Details only.
  public String details() {
    var text = getMessage() + " (code " + code + ")";
    return data.isEmpty() ? text : text + "\n" + Json.encode(data);
  }

  /// What Details keep where the message is already shown in full.
  String codeAndData() {
    var text = "Error code " + code;
    return data.isEmpty() ? text : text + "\n" + Json.encode(data);
  }

  /// The failed input in a saved-file selection, only when all problems name the same input. The
  /// returned name is the protocol's `snapshot` or `registry`, not display text.
  public @Nullable String failedInput() {
    if (code != -32803
        || !"Context rejected".equals(getMessage())
        || !(data.get("problems") instanceof List<?> problems)) return null;
    String input = null;
    for (var problem : problems) {
      if (!(problem instanceof Map<?, ?> row)
          || !(row.get("input") instanceof String name)
          || !(name.equals("snapshot") || name.equals("registry"))) return null;
      if (input != null && !Objects.equals(input, name)) return null;
      input = name;
    }
    return input;
  }

  private String refused() {
    if ("AE8027".equals(data.get("code")))
      return "The solver’s files are saved in the old location.";
    if ("AE8028".equals(data.get("code")))
      return "The engine couldn’t use the solver’s saved files.";
    return switch (message()) {
      case "Context rejected" -> {
        var input = failedInput();
        yield input == null
            ? "The engine couldn’t use the selected world snapshot or block list."
            : "The engine couldn’t use the selected "
                + (input.equals("registry") ? "block list." : "world snapshot.");
      }
      case "Worker stopped" -> workerStopped(data.get("reason"));
      case "Job running" -> "Another task is running.";
      case "Response too large" -> "The engine returned more data than Studio can show.";
      case "Locked library" ->
          data.get("path") instanceof String path
              ? path + " is part of a locked library and can’t be edited."
              : "This design file is part of a locked library and can’t be edited.";
      case "Session open" -> "Another edit is already open.";
      default -> "The engine couldn’t finish this task.";
    };
  }

  private String invalidParams() {
    return switch (message()) {
      case "Unknown element" -> "The engine can’t find that element in this site.";
      case "Unknown file" -> "The engine can’t find that design file in this site.";
      case "Unknown group" -> "The engine can’t find that group in this site.";
      case "Unknown job" -> "This task is no longer available.";
      case "Unknown session" -> "Studio can’t continue this edit because it’s no longer open.";
      default -> "The engine couldn’t finish this task.";
    };
  }

  /// The sentence for `ae/compile/stopped` and a `Compile stopped` refusal, by the stop's reason.
  static String compileStopped(@Nullable Object reason) {
    return CompileStop.of(reason).sentence();
  }

  /// The sentence for `ae/worker/stopped` and a `Worker stopped` refusal, by the stop's reason. The
  /// engine starts a new worker for the next task, and the stopped one's tool sessions and jobs are
  /// gone.
  static String workerStopped(@Nullable Object reason) {
    return switch (String.valueOf(reason)) {
      case "overflow" ->
          "The engine stopped this task because too many requests arrived at once. Start it again.";
      case "exited" -> "The engine stopped this task because its worker ended. Start it again.";
      case "tool_failure" ->
          "The engine stopped this task because the tool failed. Start it again.";
      case "unresponsive" ->
          "The engine stopped this task because the tool didn’t respond. Start it again.";
      case "cancel_timeout" ->
          "The engine ended the solve after it didn’t respond to cancellation.";
      default -> "The engine stopped this task. Start it again.";
    };
  }
}
