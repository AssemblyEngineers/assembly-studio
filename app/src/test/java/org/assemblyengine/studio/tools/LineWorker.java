package org.assemblyengine.studio.tools;

import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.ServeError;
import org.assemblyengine.studio.serve.Target;
import org.assemblyengine.studio.serve.ToolClient;
import org.assemblyengine.studio.serve.WorkspaceEdit;

/// A worker tool that asks for one road and two stations along it, answering as `ae serve` shapes
/// its replies. The line of the range is the walk of whichever road was picked. A test decides
/// whether a range is taken, refused or held, and what arrives in a preview.
public final class LineWorker implements ServeChannel {
  public static final ToolClient.ToolInfo TOOL =
      new ToolClient.ToolInfo(
          "fixture.test",
          "carry",
          List.of("test_carry"),
          List.of(),
          List.of(new ToolClient.PickSpec("road", List.of("test_piece"), 1, 1)),
          List.of(new ToolClient.RangeSpec("span")));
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
  public final List<WorkspaceEdit> applied = new ArrayList<>();
  public Throwable rangeFailure;
  public boolean holdRanges;
  private final Map<String, List<Point>> walks;
  private final Map<String, List<Consumer<Map<String, Object>>>> listeners = new LinkedHashMap<>();
  private List<String> picked = List.of();
  private List<String> span;
  private CompletableFuture<Object> held;

  public LineWorker(Map<String, List<Point>> walks) {
    this.walks = walks;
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

  public long count(String method) {
    return methods.stream().filter(method::equals).count();
  }

  @Override
  public CompletableFuture<Object> request(String method, Map<String, Object> params) {
    methods.add(method);
    return switch (method) {
      case "ae/tool/begin" -> {
        var reply = state();
        reply.put("session", "1");
        yield CompletableFuture.completedFuture(reply);
      }
      case "ae/tool/pick" -> {
        picked = ((List<?>) params.get("elements")).stream().map(String.class::cast).toList();
        span = null;
        yield CompletableFuture.completedFuture(state());
      }
      case "ae/tool/range" -> range(params);
      case "ae/tool/commit" -> CompletableFuture.completedFuture(Map.of("edit", EDIT));
      case "ae/tool/cancel" -> CompletableFuture.completedFuture(null);
      default -> CompletableFuture.failedFuture(new AssertionError(method));
    };
  }

  private CompletableFuture<Object> range(Map<String, Object> params) {
    var asked = List.of((String) params.get("from"), (String) params.get("to"));
    spans.add(asked);
    if (rangeFailure != null) return CompletableFuture.failedFuture(rangeFailure);
    // The Engine refuses an empty span, as the test extension's tool does.
    if (asked.get(0).equals(asked.get(1)))
      return CompletableFuture.failedFuture(
          ServeError.of(-32602, "Input refused", Map.of("range", "span")));
    span = asked;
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
    reply.put("handles", List.of());
    reply.put("overlay", List.of());
    reply.put(
        "picks",
        List.of(
            Map.of(
                "name",
                "road",
                "kinds",
                List.of("test_piece"),
                "min",
                1L,
                "max",
                1L,
                "elements",
                picked)));
    var range = new LinkedHashMap<String, Object>();
    range.put("name", "span");
    range.put("value", span == null ? null : Map.of("from", span.get(0), "to", span.get(1)));
    reply.put("ranges", List.of(range));
    var walk = picked.isEmpty() ? null : walks.get(picked.getFirst());
    reply.put("lines", walk == null ? List.of() : List.of(line(walk)));
    return reply;
  }

  private static Map<String, Object> line(List<Point> walk) {
    return Map.of(
        "range", "span", "start", START, "cells", walk.stream().map(Point::toJson).toList());
  }

  /// Sends a preview that changes the line to `walk`, or takes it away for null.
  public void changeLine(List<Point> walk) {
    var preview = new LinkedHashMap<String, Object>();
    preview.put("session", "1");
    preview.put("handles", List.of());
    preview.put("overlay", List.of());
    preview.put("edit", EDIT);
    preview.put("lines", walk == null ? List.of() : List.of(line(walk)));
    listeners.get("ae/tool/preview").forEach(listener -> listener.accept(preview));
  }

  @Override
  public boolean notify(String method, Map<String, Object> params, Object key) {
    methods.add(method);
    return true;
  }

  @Override
  public Runnable subscribe(String method, Consumer<Map<String, Object>> listener) {
    var list = listeners.computeIfAbsent(method, unused -> new ArrayList<>());
    list.add(listener);
    return () -> list.remove(listener);
  }
}
