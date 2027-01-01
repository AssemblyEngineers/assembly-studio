package org.assemblyengine.studio.tools;

import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.ServeError;
import org.assemblyengine.studio.serve.Target;
import org.assemblyengine.studio.serve.ToolClient;
import org.assemblyengine.studio.serve.WorkspaceEdit;

/// A worker tool that asks for one road and two stations along it, or takes a drawing instead,
/// answering as `ae serve` shapes its replies. The line of each range is the walk of whichever road
/// was picked. As the Engine does, it takes a span of one station and keeps a range's value through
/// a later pick. A test decides whether a request is taken, refused or held, and what arrives in a
/// preview.
public final class LineWorker implements ServeChannel {
  public static final ToolClient.ToolInfo TOOL = tool(List.of(), "span");
  public static final long START = 100;

  private static final Map<String, Object> ORIGIN = Map.of("line", 0L, "character", 0L);
  private static final Map<String, Object> EDIT =
      Map.of(
          "documentChanges",
          List.of(
              Map.of(
                  "textDocument",
                  Map.of("uri", "file:///site/ends.ae", "version", 1L),
                  "edits",
                  List.of(
                      Map.of(
                          "range",
                          Map.of("start", ORIGIN, "end", ORIGIN),
                          "newText",
                          "carried")))));

  public final List<String> methods = new ArrayList<>();
  public final List<List<String>> spans = new ArrayList<>();

  /// The drawings sent with `ae/tool/gesture`.
  public final List<Object> gestures = new ArrayList<>();

  public final List<WorkspaceEdit> applied = new ArrayList<>();
  public Throwable rangeFailure;

  /// The tool takes a pick, and this is what comes back instead of the reply.
  public Throwable pickFailure;

  public boolean holdRanges;
  public boolean refuseMoves;

  /// Leaves the start of a session unanswered.
  public boolean holdOpen;

  /// Leaves a pick unanswered.
  public boolean holdPicks;

  /// What comes back instead of the reply to a drawing, a commit or the start of a session.
  public Throwable gestureFailure;

  public Throwable commitFailure;
  public Throwable openFailure;

  /// Gives every range a line before anything is picked.
  public boolean lineAtBegin;

  /// Leaves the lines out of a reply to a pick, as a tool does while they have not changed.
  public boolean omitLines;

  /// The station of the first cell of each line.
  public long start = START;

  /// The kind of each element that the pick does not take.
  public final Map<String, String> others = new HashMap<>();

  /// Additional fields of a qualified pick, carried in every session reply.
  public Map<String, Object> pickFields = Map.of();

  /// Ranges that get no line, so their stations can only be typed.
  public final Set<String> unlined = new HashSet<>();

  private final Map<String, List<Point>> walks;
  private final Map<String, List<Consumer<Map<String, Object>>>> listeners = new LinkedHashMap<>();
  private ToolClient.ToolInfo begun = TOOL;
  // The element the line is drawn along, and what each pick holds.
  private List<String> picked = List.of();
  private final Map<String, List<String>> selections = new HashMap<>();
  private final Map<String, List<String>> values = new HashMap<>();
  private CompletableFuture<Object> held;

  public LineWorker(Map<String, List<Point>> walks) {
    this.walks = walks;
  }

  /// A tool with the road pick, these handles and these ranges.
  public static ToolClient.ToolInfo tool(List<ToolClient.HandleSpec> handles, String... ranges) {
    return new ToolClient.ToolInfo(
        "fixture.test",
        "carry",
        List.of("test_carry"),
        handles,
        List.of(new ToolClient.PickSpec("road", List.of("test_piece"), 1, 1)),
        Arrays.stream(ranges).map(ToolClient.RangeSpec::new).toList());
  }

  /// A tool that takes `gesture`, or else a road it may leave unpicked and stations along it.
  public static ToolClient.ToolInfo twoForms(ToolClient.Placement gesture, String... ranges) {
    return new ToolClient.ToolInfo(
        "fixture.test",
        "carry",
        List.of("test_carry"),
        List.of(),
        List.of(new ToolClient.PickSpec("road", List.of("test_piece"), 0, 1)),
        Arrays.stream(ranges).map(ToolClient.RangeSpec::new).toList(),
        Optional.of(gesture));
  }

  /// A tool that takes a drawing and has nothing to pick.
  public static ToolClient.ToolInfo drawn(ToolClient.Placement gesture, String... ranges) {
    return new ToolClient.ToolInfo(
        "fixture.test",
        "carry",
        List.of("test_carry"),
        List.of(),
        List.of(),
        Arrays.stream(ranges).map(ToolClient.RangeSpec::new).toList(),
        Optional.of(gesture));
  }

  /// A session that offers `info`, so that the fake answers with its handles and ranges.
  public void offer(ToolClient.ToolInfo info) {
    begun = info;
  }

  /// A walk that runs east, turns through diagonal steps and ends going south.
  public static List<Point> curve() {
    var cells = new ArrayList<Point>();
    for (int x = 1; x <= 6; x++) cells.add(new Point(x, 4, 2));
    for (int step = 1; step <= 3; step++) cells.add(new Point(6 + step, 4, 2 + step));
    for (int z = 6; z <= 9; z++) cells.add(new Point(9, 4, z));
    return List.copyOf(cells);
  }

  /// A session on this worker that has started nothing yet, whose applied edits the worker records.
  public ToolSession session() {
    return new ToolSession(
        this,
        new ToolSession.Host() {
          @Override
          public String text(String path) {
            return "original";
          }

          @Override
          public void apply(WorkspaceEdit edit, Consumer<String> done) {
            applied.add(edit);
            done.accept(null);
          }
        });
  }

  public static Target target() {
    return Target.of("ends.ae", new WorkspaceEdit.Position(0, 0));
  }

  /// Lets replies, which arrive on a later turn of the event thread, be handled.
  public static void pump() {
    try {
      for (int turn = 0; turn < 4; turn++) SwingUtilities.invokeAndWait(() -> {});
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(interrupted);
    } catch (InvocationTargetException failed) {
      throw new IllegalStateException(failed.getCause());
    }
  }

  /// Sends the stop of the worker that holds the session.
  public void stop() {
    var stopped =
        Map.<String, Object>of("reason", "exited", "sessions", List.of("1"), "jobs", List.of());
    listeners.get("ae/worker/stopped").forEach(listener -> listener.accept(stopped));
  }

  public long count(String method) {
    return methods.stream().filter(method::equals).count();
  }

  @Override
  public CompletableFuture<Object> request(String method, Map<String, Object> params) {
    methods.add(method);
    return switch (method) {
      case "ae/tool/begin", "ae/tool/scratch" -> {
        if (openFailure != null) yield CompletableFuture.failedFuture(openFailure);
        if (holdOpen) yield new CompletableFuture<>();
        // The engine begins every session with its picks and ranges empty.
        picked = List.of();
        selections.clear();
        values.clear();
        var reply = state();
        reply.put("session", "1");
        yield CompletableFuture.completedFuture(reply);
      }
      case "ae/tool/preview-sequence" ->
          CompletableFuture.completedFuture(Map.of("session", "1", "overlay", List.of()));
      case "ae/tool/gesture" -> {
        gestures.add(params.get("gesture"));
        if (gestureFailure != null) yield CompletableFuture.failedFuture(gestureFailure);
        yield CompletableFuture.completedFuture(
            Map.of("session", "1", "handles", List.of(), "overlay", List.of(), "edit", EDIT));
      }
      case "ae/tool/pick" -> pick(params);
      case "ae/tool/range" -> range(params);
      case "ae/tool/commit" ->
          commitFailure != null
              ? CompletableFuture.failedFuture(commitFailure)
              : CompletableFuture.completedFuture(Map.of("edit", EDIT));
      case "ae/tool/cancel" -> CompletableFuture.completedFuture(null);
      default -> CompletableFuture.failedFuture(new AssertionError(method));
    };
  }

  private CompletableFuture<Object> pick(Map<String, Object> params) {
    var asked = ((List<?>) params.get("elements")).stream().map(String.class::cast).toList();
    for (var element : asked)
      if (others.containsKey(element))
        return CompletableFuture.failedFuture(
            ServeError.of(
                -32602, "Wrong kind", Map.of("element", element, "kind", others.get(element))));
    picked = asked;
    selections.put((String) params.get("pick"), asked);
    if (pickFailure != null) return CompletableFuture.failedFuture(pickFailure);
    var reply = state();
    if (omitLines) reply.remove("lines");
    return holdPicks ? new CompletableFuture<>() : CompletableFuture.completedFuture(reply);
  }

  private CompletableFuture<Object> range(Map<String, Object> params) {
    var asked = List.of((String) params.get("from"), (String) params.get("to"));
    spans.add(asked);
    if (rangeFailure != null) return CompletableFuture.failedFuture(rangeFailure);
    values.put((String) params.get("range"), asked);
    var reply = state();
    reply.remove("lines");
    if (!holdRanges) return CompletableFuture.completedFuture(reply);
    held = new CompletableFuture<>();
    return held;
  }

  /// Answers the range that [#holdRanges] kept back.
  public void release() {
    var reply = state();
    reply.remove("lines");
    held.complete(reply);
  }

  private Map<String, Object> state() {
    var reply = new LinkedHashMap<String, Object>();
    reply.put("handles", handles());
    reply.put("overlay", List.of());
    reply.put(
        "picks",
        begun.picks().stream()
            .map(spec -> {
              var pick = new LinkedHashMap<>(pickFields);
              pick.putAll(
                  Map.of(
                      "name",
                      spec.name(),
                      "kinds",
                      spec.kinds(),
                      "min",
                      (long) spec.min(),
                      "max",
                      (long) spec.max(),
                      "elements",
                      selections.getOrDefault(spec.name(), List.of())));
              return pick;
            })
            .toList());
    reply.put(
        "ranges",
        begun.ranges().stream()
            .map(spec -> {
              var range = new LinkedHashMap<String, Object>();
              var value = values.get(spec.name());
              range.put("name", spec.name());
              range.put(
                  "value", value == null ? null : Map.of("from", value.get(0), "to", value.get(1)));
              return range;
            })
            .toList());
    var walk = picked.isEmpty() ? null : walks.get(picked.getFirst());
    if (walk == null && lineAtBegin) walk = firstWalk();
    reply.put("lines", walk == null ? List.of() : lines(walk));
    return reply;
  }

  // The walk of the first element by name, since a map's own order changes from run to run.
  private List<Point> firstWalk() {
    return walks.get(Collections.min(walks.keySet()));
  }

  // One point of each handle, on the second cell of the first walk.
  private List<Map<String, Object>> handles() {
    var cell = firstWalk().get(1);
    return begun.handles().stream()
        .map(spec -> {
          var point = new LinkedHashMap<String, Object>();
          point.put("name", spec.name());
          point.put("index", 0L);
          point.put(
              "position",
              List.of(cell.x() * 1000 + 500, cell.y() * 1000 + 500, cell.z() * 1000 + 500));
          point.put("range", null);
          return (Map<String, Object>) point;
        })
        .toList();
  }

  private List<Map<String, Object>> lines(List<Point> walk) {
    return begun.ranges().stream()
        .filter(spec -> !unlined.contains(spec.name()))
        .map(spec ->
            Map.<String, Object>of(
                "range",
                spec.name(),
                "start",
                start,
                "cells",
                walk.stream().map(Point::toJson).toList()))
        .toList();
  }

  /// Sends a preview that changes the line to `walk`, or takes it away for null.
  public void changeLine(List<Point> walk) {
    var preview = new LinkedHashMap<String, Object>();
    preview.put("session", "1");
    preview.put("overlay", List.of());
    preview.put("edit", EDIT);
    preview.put("handles", handles());
    preview.put("lines", walk == null ? List.of() : lines(walk));
    listeners.get("ae/tool/preview").forEach(listener -> listener.accept(preview));
  }

  @Override
  public boolean notify(String method, Map<String, Object> params, Object key) {
    methods.add(method);
    return !refuseMoves;
  }

  @Override
  public Runnable subscribe(String method, Consumer<Map<String, Object>> listener) {
    var list = listeners.computeIfAbsent(method, unused -> new ArrayList<>());
    list.add(listener);
    return () -> list.remove(listener);
  }
}
