package org.assemblyengine.studio.demo;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.ServeRefusal;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.SceneClient.TilesRequest;
import org.assemblyengine.studio.serve.SceneTile.Layer;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.jspecify.annotations.Nullable;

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
  private record Request(String method, Map<String, ? extends @Nullable Object> params) {}

  private record Reply(@Nullable Object result, @Nullable ServeRefusal error) {
    boolean hasResult() {
      return error == null && result != null;
    }
  }

  private record Announcement(String method, Map<String, @Nullable Object> params) {}

  private final Path dir;
  private final Map<Request, Reply> replies;
  private final Set<Map<String, @Nullable Object>> printedSettings;
  private final List<Announcement> announcements = new ArrayList<>();
  private final Map<String, CopyOnWriteArrayList<Consumer<Map<String, @Nullable Object>>>>
      listeners = new ConcurrentHashMap<>();

  /// Reads every recording in `dir`, which is `demo/serve`.
  public RecordedServe(Path dir) {
    this.dir = dir;
    var exchanges = new LinkedHashMap<Request, Reply>();
    try (Stream<Path> files = Files.list(dir)) {
      for (Path file : files.filter(f -> f.toString().endsWith(".jsonl")).sorted().toList())
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8))
          if (!line.isBlank())
            record(Json.object(Objects.requireNonNull(Json.parse(line))), exchanges);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    // The sample draws all of its recorded tile requests in capture order.
    replies = Collections.unmodifiableMap(exchanges);
    printedSettings = printedSettings(replies);
  }

  /// The successful tile requests in this recording, with their original selectors and regions.
  List<TilesRequest> sceneRequests() {
    return replies.entrySet().stream()
        .filter(entry -> "ae/scene/tiles".equals(entry.getKey().method()))
        .filter(entry -> entry.getValue().hasResult())
        .map(entry -> tileRequest(entry.getKey().params()))
        .toList();
  }

  private static TilesRequest tileRequest(Map<String, ? extends @Nullable Object> params) {
    var region = Json.object(Objects.requireNonNull(params.get("region")));
    var layers =
        Json.array(Objects.requireNonNull(params.get("layers"))).stream()
            .map(word -> Layer.valueOf(required(word, String.class).toUpperCase(Locale.ROOT)))
            .toList();
    return new TilesRequest(
        Optional.ofNullable((String) params.get("assets")),
        Optional.ofNullable((String) params.get("compile")),
        Math.toIntExact(required(params.get("detail"), Long.class)),
        layers,
        new Span(point(region.get("min")), point(region.get("max"))),
        Optional.ofNullable((String) params.get("registry")),
        required(params.get("snapshot"), String.class));
  }

  private static Point point(@Nullable Object value) {
    var xyz = Json.array(Objects.requireNonNull(value));
    return new Point(
        required(xyz.get(0), Long.class),
        required(xyz.get(1), Long.class),
        required(xyz.get(2), Long.class));
  }

  /// A member every recording gives. One that leaves it out is broken, and fails the load.
  private static <T> T required(@Nullable Object value, Class<T> type) {
    return type.cast(Objects.requireNonNull(value));
  }

  boolean hasSiteSettings() {
    return replies.entrySet().stream()
        .anyMatch(entry ->
            "ae/workspace/settings".equals(entry.getKey().method())
                && entry.getValue().hasResult());
  }

  private void record(Map<String, @Nullable Object> line, Map<Request, Reply> exchanges) {
    var params =
        line.get("params") instanceof Map<?, ?>
            ? Json.object(line.get("params"))
            : Map.<String, @Nullable Object>of();
    if (line.get("notification") instanceof String method) {
      announcements.add(new Announcement(method, params));
      return;
    }
    @Nullable ServeRefusal error = null;
    if (line.get("error") instanceof Map<?, ?> failure) {
      var object = Json.object(failure);
      error =
          new ServeRefusal(
              required(object.get("code"), Long.class),
              required(object.get("message"), String.class),
              object.get("data") instanceof Map<?, ?> ? Json.object(object.get("data")) : Map.of());
    }
    exchanges.putIfAbsent(
        new Request(required(line.get("method"), String.class), params),
        new Reply(line.get("result"), error));
  }

  /// The site directory the recorded scene files are under, which a tile's path is relative to.
  public Path siteRoot() {
    return dir.resolve("scene");
  }

  private static Set<Map<String, @Nullable Object>> printedSettings(Map<Request, Reply> replies) {
    var settings = new HashSet<Map<String, @Nullable Object>>();
    for (var entry : replies.entrySet()) {
      var request = entry.getKey();
      if (WorkspaceClient.PRINT_METHOD.equals(request.method())
          && request.params().get("value") != null
          && entry.getValue().hasResult()) settings.add(settingAddress(request.params()));
    }
    return Set.copyOf(settings);
  }

  private static Map<String, @Nullable Object> settingAddress(
      Map<String, ? extends @Nullable Object> params) {
    var address = new LinkedHashMap<String, @Nullable Object>(params);
    address.remove("value");
    return Collections.unmodifiableMap(address);
  }

  /// Eligibility and replay use the same first reply. Only controls without a value yet may ask
  /// about a whole setting instead of an exact request.
  public boolean supportsPrint(Map<String, Object> params, boolean anySetValue) {
    if (anySetValue) return printedSettings.contains(settingAddress(params));
    var reply = replies.get(new Request(WorkspaceClient.PRINT_METHOD, params));
    return reply != null && reply.hasResult();
  }

  @Override
  public CompletableFuture<Object> request(String method, @Nullable Map<String, Object> params) {
    var asked = params == null ? Map.<String, Object>of() : params;
    var reply = replies.get(new Request(method, asked));
    if (reply == null) return CompletableFuture.failedFuture(new MissingRecording(method));
    return reply.error() == null
        ? CompletableFuture.completedFuture(reply.result())
        : CompletableFuture.failedFuture(reply.error());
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
  public Runnable subscribe(String method, Consumer<Map<String, @Nullable Object>> listener) {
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
