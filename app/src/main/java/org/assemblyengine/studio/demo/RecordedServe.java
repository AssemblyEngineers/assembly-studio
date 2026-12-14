package org.assemblyengine.studio.demo;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.ServeRefusal;
import org.assemblyengine.studio.serve.ServeChannel;

/// The `ae serve` namespaces `workspace`, `tool`, `job` and `scene`, answered from replies the
/// Engine's conformance fixtures record, as the demo shows them.
///
/// A recording is one JSON object per line in `demo/serve/*.jsonl`: a `method` with the `params` it
/// was asked with and the `result` or `error` it was answered with, or a `notification` the service
/// sent with its `params`. Each line names its `source`, the fixture it was taken from. A request
/// is answered by the first recording of its method whose parameters equal the request's, so the
/// demo answers the questions its recordings were made for and refuses every other with an
/// `IOException`, rather than inventing a reply.
///
/// The replies go through the same [ServeChannel] the namespace clients use on a live connection,
/// so they are checked against the same schemas. A replay is stateless: asking twice gives the same
/// answer, whatever was begun or cancelled between.
///
/// Futures complete, and listeners run, on the calling thread. [#replay] is how the demo sends the
/// recorded notifications.
public final class RecordedServe implements ServeChannel {
  private record Exchange(
      String method, Map<String, Object> params, Object result, ServeRefusal error) {}

  private record Announcement(String method, Map<String, Object> params) {}

  private final Path dir;
  private final List<Exchange> exchanges = new ArrayList<>();
  private final List<Announcement> announcements = new ArrayList<>();
  private final Map<String, CopyOnWriteArrayList<Consumer<Map<String, Object>>>> listeners =
      new ConcurrentHashMap<>();

  /// Reads every recording in `dir`, which is `demo/serve`.
  public RecordedServe(Path dir) {
    this.dir = dir;
    try (Stream<Path> files = Files.list(dir)) {
      for (Path file : files.filter(f -> f.toString().endsWith(".jsonl")).sorted().toList())
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8))
          if (!line.isBlank()) record(Json.object(Json.parse(line)));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private void record(Map<String, Object> line) {
    var params =
        line.get("params") instanceof Map<?, ?>
            ? Json.object(line.get("params"))
            : Map.<String, Object>of();
    if (line.get("notification") instanceof String method) {
      announcements.add(new Announcement(method, params));
      return;
    }
    ServeRefusal error = null;
    if (line.get("error") instanceof Map<?, ?> failure) {
      var object = Json.object(failure);
      error =
          new ServeRefusal(
              (Long) object.get("code"),
              (String) object.get("message"),
              object.get("data") instanceof Map<?, ?> ? Json.object(object.get("data")) : Map.of());
    }
    exchanges.add(new Exchange((String) line.get("method"), params, line.get("result"), error));
  }

  /// The site directory the recorded scene files are under, which a tile's path is relative to.
  public Path siteRoot() {
    return dir.resolve("scene");
  }

  @Override
  public CompletableFuture<Object> request(String method, Map<String, Object> params) {
    var asked = params == null ? Map.<String, Object>of() : params;
    for (var exchange : exchanges) {
      if (!exchange.method().equals(method) || !exchange.params().equals(asked)) continue;
      return exchange.error() == null
          ? CompletableFuture.completedFuture(exchange.result())
          : CompletableFuture.failedFuture(exchange.error());
    }
    return CompletableFuture.failedFuture(new MissingRecording(method));
  }

  public static final class MissingRecording extends IOException {
    private final String method;

    private MissingRecording(String method) {
      super("This demo doesn’t include that engine action.");
      this.method = method;
    }

    public String details() {
      return method;
    }
  }

  @Override
  public boolean notify(String method, Map<String, Object> params, Object coalesceKey) {
    // The recordings answer a move with the preview they hold, which the demo sends with replay.
    return true;
  }

  @Override
  public Runnable subscribe(String method, Consumer<Map<String, Object>> listener) {
    var list = listeners.computeIfAbsent(method, m -> new CopyOnWriteArrayList<>());
    list.add(listener);
    return () -> list.remove(listener);
  }

  /// Sends the recorded notifications of `method` to the listeners, in the order they were
  /// recorded, on the calling thread. Returns how many were sent.
  public int replay(String method) {
    int sent = 0;
    for (var announcement : announcements) {
      if (!announcement.method().equals(method)) continue;
      sent++;
      for (var listener : listeners.getOrDefault(method, new CopyOnWriteArrayList<>()))
        listener.accept(announcement.params());
    }
    return sent;
  }
}
