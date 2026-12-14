package org.assemblyengine.studio.serve;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import org.assemblyengine.studio.demo.RecordedServe;
import org.assemblyengine.studio.json.Json;

/// A channel that answers every request with one prepared reply and records what was sent, for
/// tests of how the clients read a reply or what they send.
final class StubChannel implements ServeChannel {
  record Sent(String method, Map<String, Object> params) {}

  record Notified(String method, Map<String, Object> params, Object key) {}

  final List<Sent> requests = new ArrayList<>();
  final List<Notified> notifications = new ArrayList<>();
  final List<Consumer<Map<String, Object>>> listeners = new CopyOnWriteArrayList<>();
  private final CompletableFuture<Object> reply;

  private StubChannel(CompletableFuture<Object> reply) {
    this.reply = reply;
  }

  static StubChannel answering(Object result) {
    return new StubChannel(CompletableFuture.completedFuture(result));
  }

  static StubChannel failing(Throwable failure) {
    return new StubChannel(CompletableFuture.failedFuture(failure));
  }

  /// The recordings of `demo/serve`, from the repository root Gradle passes to the tests.
  static RecordedServe recordings() {
    return new RecordedServe(root().resolve("demo/serve"));
  }

  static Path root() {
    return Path.of(System.getProperty("studio.root", "."));
  }

  /// The `result` of the first recording of `method` whose `params` are the given ones, as parsed
  /// JSON, for a test that changes a good reply into a bad one.
  static Object recorded(String file, String method, Map<String, Object> params) {
    try {
      for (String line :
          java.nio.file.Files.readAllLines(root().resolve("demo/serve").resolve(file))) {
        var recording = Json.object(Json.parse(line));
        if (method.equals(recording.get("method"))
            && params.equals(recording.getOrDefault("params", Map.of())))
          return recording.get("result");
      }
    } catch (java.io.IOException e) {
      throw new java.io.UncheckedIOException(e);
    }
    throw new IllegalArgumentException("No recording of " + method);
  }

  @Override
  public CompletableFuture<Object> request(String method, Map<String, Object> params) {
    requests.add(new Sent(method, params));
    return reply;
  }

  @Override
  public boolean notify(String method, Map<String, Object> params, Object coalesceKey) {
    notifications.add(new Notified(method, params, coalesceKey));
    return true;
  }

  @Override
  public Runnable subscribe(String method, Consumer<Map<String, Object>> listener) {
    listeners.add(listener);
    return () -> listeners.remove(listener);
  }
}
