package org.assemblyengine.studio.serve;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.ObjLongConsumer;
import org.assemblyengine.studio.contracts.ContractSchema;
import org.assemblyengine.studio.json.Json;
import org.jspecify.annotations.Nullable;

/// The `ae/tool/` namespace of `ae serve`: the tools a site offers and a session that holds one
/// element while the user drags its handles.
///
/// Positions are in thousandths of a block. A move is a notification with no reply, so it is sent
/// through the connection's outbox, where an unsent move of the same point is replaced by the newer
/// one and a drag costs one message however fast it goes. An insert or a remove renumbers the
/// points of a handle, so a move queued before one is never replaced by a move after it.
///
/// Futures complete, and the preview listener runs, on the thread that reads the connection. They
/// are not on the event dispatch thread, so a caller that touches Swing moves to it.
public final class ToolClient {
  private static final ContractSchema TOOLS = ContractSchema.named("guarded/serve-tools");
  private static final ContractSchema SESSION = ContractSchema.named("guarded/serve-tool-session");
  private static final ContractSchema GESTURES = ContractSchema.named("serve-tool-gestures");
  private static final String PREVIEW_SEQUENCE = "ae/tool/preview-sequence";
  private final ServeChannel channel;

  /// How many inserts and removes this client has sent for each open session, so a move after one
  /// has a key no earlier move shares.
  private final Map<String, AtomicLong> renumberings = new ConcurrentHashMap<>();

  public ToolClient(ServeChannel channel) {
    this.channel = channel;
  }

  /// The axes a handle moves along, in the order `x`, `y`, `z`.
  public enum Axis {
    X,
    Y,
    Z
  }

  /// A handle of a tool.
  ///
  /// @param snap the grid the handle's coordinates round to, in thousandths of a block
  public record HandleSpec(String name, List<Axis> axes, long snap) {
    public HandleSpec {
      axes = List.copyOf(axes);
    }
  }

  /// A tool a component's authoring module registered.
  ///
  /// @param kinds the element kinds it works on, in code point order
  public record ToolInfo(
      String component,
      String name,
      List<String> kinds,
      List<HandleSpec> handles,
      List<PickSpec> picks,
      List<RangeSpec> ranges,
      Optional<Placement> gesture) {
    public ToolInfo(
        String component,
        String name,
        List<String> kinds,
        List<HandleSpec> handles,
        List<PickSpec> picks,
        List<RangeSpec> ranges) {
      this(component, name, kinds, handles, picks, ranges, Optional.empty());
    }

    public ToolInfo {
      kinds = List.copyOf(kinds);
      handles = List.copyOf(handles);
      picks = List.copyOf(picks);
      ranges = List.copyOf(ranges);
      orderedKinds(kinds);
      uniqueNames(handles.stream().map(HandleSpec::name).toList());
      uniqueNames(picks.stream().map(PickSpec::name).toList());
      uniqueNames(ranges.stream().map(RangeSpec::name).toList());
    }
  }

  public record KindMatch(String component, String kind) {}

  /// The advertised union of kind names loses the distinction between components.
  public record AspectRule(String id, List<String> explicitKinds, List<KindMatch> matches) {
    public AspectRule {
      explicitKinds = List.copyOf(explicitKinds);
      matches = List.copyOf(matches);
      orderedKinds(explicitKinds);
      if (new HashSet<>(matches).size() != matches.size())
        throw new IllegalArgumentException("Repeated kind match");
    }

    private boolean accepts(String component, String kind) {
      return explicitKinds.contains(kind) || matches.contains(new KindMatch(component, kind));
    }

    private List<String> kinds() {
      var names = new HashSet<>(explicitKinds);
      matches.forEach(match -> names.add(match.kind()));
      return names.stream().sorted().toList();
    }
  }

  public record PickSpec(
      String name, List<String> kinds, int min, int max, Optional<AspectRule> rule) {
    public PickSpec(String name, List<String> kinds, int min, int max) {
      this(name, kinds, min, max, Optional.empty());
    }

    public PickSpec {
      kinds = List.copyOf(kinds);
      if (min < 0
          || max > 64
          || min > max
          || (rule.isEmpty() && kinds.isEmpty())
          || (rule.isPresent() && !rule.get().kinds().equals(kinds)))
        throw new IllegalArgumentException("Invalid pick declaration");
      orderedKinds(kinds);
    }

    public boolean accepts(String component, String kind) {
      return rule.isPresent() ? rule.get().accepts(component, kind) : kinds.contains(kind);
    }

    private static PickSpec of(Object pick) {
      var rule =
          Wire.optionalString(pick, "aspect")
              .map(id ->
                  new AspectRule(
                      id,
                      Wire.strings(pick, "explicitKinds"),
                      Wire.array(pick, "matches").stream()
                          .map(match ->
                              new KindMatch(
                                  Wire.string(match, "component"), Wire.string(match, "kind")))
                          .toList()));
      return new PickSpec(
          Wire.string(pick, "name"),
          Wire.strings(pick, "kinds"),
          Math.toIntExact(Wire.integer(pick, "min")),
          Math.toIntExact(Wire.integer(pick, "max")),
          rule);
    }
  }

  public record RangeSpec(String name) {}

  public sealed interface Placement permits Box, Sequence {
    int min();

    int max();
  }

  public record Box() implements Placement {
    public int min() {
      return 2;
    }

    public int max() {
      return 2;
    }
  }

  /// The preview flag also permits explicit heights on the final gesture.
  public record Sequence(int min, int max, boolean closed, boolean preview) implements Placement {
    public Sequence(int min, int max, boolean closed) {
      this(min, max, closed, false);
    }

    public Sequence {
      if (min < (closed ? 3 : 1) || max < min || max > 4096)
        throw new IllegalArgumentException("Invalid point sequence bounds");
    }
  }

  private static Placement placement(Object value) {
    return switch (Wire.string(value, "type")) {
      case "box" -> new Box();
      case "sequence" ->
          new Sequence(
              Math.toIntExact(Wire.integer(value, "min")),
              Math.toIntExact(Wire.integer(value, "max")),
              Wire.flag(value, "closed"),
              Json.object(value).containsKey("preview"));
      default -> throw new IllegalArgumentException("Unknown tool gesture");
    };
  }

  public record PickState(PickSpec spec, List<String> elements) {
    public PickState(String name, List<String> kinds, int min, int max, List<String> elements) {
      this(new PickSpec(name, kinds, min, max), elements);
    }

    public PickState {
      elements = List.copyOf(elements);
      if (elements.size() > spec.max()
          || (!elements.isEmpty() && elements.size() < spec.min())
          || new HashSet<>(elements).size() != elements.size())
        throw new IllegalArgumentException("Invalid pick selection");
    }

    public String name() {
      return spec.name();
    }

    public List<String> kinds() {
      return spec.kinds();
    }

    public int min() {
      return spec.min();
    }

    public int max() {
      return spec.max();
    }

    public boolean accepts(String component, String kind) {
      return spec.accepts(component, kind);
    }
  }

  public record RangeValue(String from, String to) {
    public RangeValue {
      var first = ExactNumber.parse(from);
      var last = ExactNumber.parse(to);
      if (!first.canonical().equals(from)
          || !last.canonical().equals(to)
          || first.compareTo(last) > 0) throw new IllegalArgumentException("Invalid range value");
    }
  }

  public record RangeState(String name, Optional<RangeValue> value) {}

  /// The line in the world that a range's stations lie on, as the tool's walk has it.
  ///
  /// @param start the station of the first cell
  /// @param cells one cell for each station from `start` on. A line may cross itself, so a cell can
  ///   hold more than one station.
  public record RangeLine(String range, long start, List<Point> cells) {
    public RangeLine {
      cells = List.copyOf(cells);
      if (cells.isEmpty()) throw new IllegalArgumentException("A range line needs a cell");
      // Every station of the line has to be a number.
      Math.addExact(start, cells.size() - 1L);
    }

    /// The station of the last cell.
    public long end() {
      return start + cells.size() - 1;
    }

    /// Whether the line has a cell for `station`.
    public boolean holds(long station) {
      return station >= start && station <= end();
    }

    /// The cell of a station that the line [#holds].
    public Point cell(long station) {
      return cells.get(Math.toIntExact(station - start));
    }
  }

  public enum OverlayStyle {
    GUIDE,
    PROPOSED,
    WARNING
  }

  /// Geometry is in signed-64-bit cells, unlike handle positions in thousandths.
  public sealed interface OverlayMark permits OverlayLine, OverlayOutline, OverlayColumn {
    OverlayStyle style();
  }

  public record OverlayLine(List<Point> points, OverlayStyle style) implements OverlayMark {
    public OverlayLine {
      points = List.copyOf(points);
      if (points.size() < 2) throw new IllegalArgumentException("A line needs two points");
    }
  }

  public record OverlayOutline(List<Point> points, boolean closed, OverlayStyle style)
      implements OverlayMark {
    public OverlayOutline {
      points = List.copyOf(points);
      if (points.size() < 3) throw new IllegalArgumentException("An outline needs three points");
    }
  }

  public record OverlayColumn(long x, long z, long fromY, long toY, OverlayStyle style)
      implements OverlayMark {
    public OverlayColumn {
      if (fromY > toY) throw new IllegalArgumentException("Reversed overlay column");
    }
  }

  private static List<OverlayMark> overlay(Object json) {
    return Wire.array(json, "overlay").stream()
        .map(mark -> {
          var style = OverlayStyle.valueOf(Wire.string(mark, "style").toUpperCase(Locale.ROOT));
          return switch (Wire.string(mark, "type")) {
            case "line" -> (OverlayMark) new OverlayLine(points(mark, "points"), style);
            case "outline" ->
                new OverlayOutline(points(mark, "points"), Wire.flag(mark, "closed"), style);
            case "column" ->
                new OverlayColumn(
                    Wire.integer(mark, "x"),
                    Wire.integer(mark, "z"),
                    Wire.integer(mark, "fromY"),
                    Wire.integer(mark, "toY"),
                    style);
            default -> throw new IllegalArgumentException("Unknown overlay mark");
          };
        })
        .toList();
  }

  private static List<Point> points(Object mark, String member) {
    return Wire.array(mark, member).stream().map(Point::of).toList();
  }

  private static List<PickState> picks(Object json) {
    var result =
        Wire.array(json, "picks").stream()
            .map(pick -> new PickState(PickSpec.of(pick), Wire.strings(pick, "elements")))
            .toList();
    uniqueNames(result.stream().map(PickState::name).toList());
    return result;
  }

  private static List<RangeState> ranges(Object json) {
    var result =
        Wire.array(json, "ranges").stream()
            .map(range -> {
              Object value = Json.object(range).get("value");
              return new RangeState(
                  Wire.string(range, "name"),
                  value == null
                      ? Optional.empty()
                      : Optional.of(
                          new RangeValue(Wire.string(value, "from"), Wire.string(value, "to"))));
            })
            .toList();
    uniqueNames(result.stream().map(RangeState::name).toList());
    return result;
  }

  private static Optional<List<RangeLine>> changedLines(Object json) {
    if (!Json.object(json).containsKey("lines")) return Optional.empty();
    var lines =
        Wire.array(json, "lines").stream()
            .map(line ->
                new RangeLine(
                    Wire.string(line, "range"), Wire.integer(line, "start"), points(line, "cells")))
            .toList();
    // A range has at most one line.
    uniqueNames(lines.stream().map(RangeLine::range).toList());
    return Optional.of(lines);
  }

  private static void uniqueNames(List<String> names) {
    if (new HashSet<>(names).size() != names.size())
      throw new IllegalArgumentException("Repeated declaration name");
  }

  private static void orderedKinds(List<String> kinds) {
    for (int i = 1; i < kinds.size(); i++)
      if (kinds.get(i - 1).compareTo(kinds.get(i)) >= 0)
        throw new IllegalArgumentException("Kinds must be distinct and in code point order");
  }

  /// One point of a handle that a session holds.
  ///
  /// @param range the least and greatest position the point may take, or empty for no bound
  public record HandlePoint(String handle, long index, Point position, Optional<Span> range) {
    static HandlePoint of(Object json) {
      var object = Json.object(json);
      Optional<Span> range = Optional.empty();
      if (object.get("range") != null) {
        var corners = Json.array(object.get("range"));
        range = Optional.of(new Span(Point.of(corners.get(0)), Point.of(corners.get(1))));
      }
      return new HandlePoint(
          Wire.string(json, "name"),
          Wire.integer(json, "index"),
          Point.of(Wire.value(json, "position")),
          range);
    }

    static List<HandlePoint> all(Object json, String member) {
      return Wire.array(json, member).stream().map(HandlePoint::of).toList();
    }
  }

  /// The result of `ae/tool/begin` and `ae/tool/scratch`.
  ///
  /// @param session the id of the session, the decimal text of a count that starts at 1
  /// @param handles every point of every handle, in the tool's order and then by index
  /// @param lines the line of each range that has one. Stations are pointed at on a line, so a
  ///   range without one can only be typed.
  public record Session(
      String session,
      List<HandlePoint> handles,
      List<OverlayMark> overlay,
      List<PickState> picks,
      List<RangeState> ranges,
      List<RangeLine> lines) {
    public Session {
      handles = List.copyOf(handles);
      overlay = List.copyOf(overlay);
      picks = List.copyOf(picks);
      ranges = List.copyOf(ranges);
      lines = List.copyOf(lines);
    }
  }

  /// Insert and remove omit selections; only accepted pick and range replies replace them. Lines
  /// are present only when they differ from the ones the session gave last.
  public record State(
      List<HandlePoint> handles,
      List<OverlayMark> overlay,
      Optional<List<PickState>> picks,
      Optional<List<RangeState>> ranges,
      Optional<List<RangeLine>> lines) {
    public State {
      handles = List.copyOf(handles);
      overlay = List.copyOf(overlay);
      picks = picks.map(List::copyOf);
      ranges = ranges.map(List::copyOf);
      lines = lines.map(List::copyOf);
    }

    private static State of(Object json) {
      var object = Json.object(json);
      return new State(
          HandlePoint.all(json, "handles"),
          ToolClient.overlay(json),
          object.containsKey("picks") ? Optional.of(ToolClient.picks(json)) : Optional.empty(),
          object.containsKey("ranges") ? Optional.of(ToolClient.ranges(json)) : Optional.empty(),
          changedLines(json));
    }
  }

  /// A read-only answer for a sequence draft, with the tool's optional plain text explanation.
  public record SequencePreview(String session, List<OverlayMark> overlay, Optional<String> text) {
    public SequencePreview {
      overlay = List.copyOf(overlay);
    }
  }

  /// The `ae/tool/preview` notification: the edit the session would commit at that moment.
  public record Preview(
      String session,
      List<HandlePoint> handles,
      List<OverlayMark> overlay,
      WorkspaceEdit edit,
      Optional<List<RangeLine>> lines) {
    public Preview {
      handles = List.copyOf(handles);
      overlay = List.copyOf(overlay);
      lines = lines.map(List::copyOf);
    }

    static Preview of(Object json) {
      return new Preview(
          Wire.string(json, "session"),
          HandlePoint.all(json, "handles"),
          ToolClient.overlay(json),
          WorkspaceEdit.of(Wire.object(json, "edit")),
          changedLines(json));
    }
  }

  /// What keeps two moves apart in the outbox: the point they move and the renumbering it was
  /// under.
  private record MoveKey(String session, String handle, long index, long renumbering) {}

  /// The tools the site's components register, in code point order of component and name. Empty
  /// when no used component has an authoring module.
  public CompletableFuture<List<ToolInfo>> list() {
    return Calls.request(channel, "ae/tool/list", null, TOOLS, null, ToolClient::tools);
  }

  private static List<ToolInfo> tools(Object json) {
    var tools = new ArrayList<ToolInfo>();
    for (Object tool : Wire.array(json, "tools")) {
      var handles = new ArrayList<HandleSpec>();
      for (Object handle : Wire.array(tool, "handles")) {
        var axes =
            Wire.strings(handle, "axes").stream()
                .map(a -> Axis.valueOf(a.toUpperCase(Locale.ROOT)))
                .toList();
        handles.add(
            new HandleSpec(Wire.string(handle, "name"), axes, Wire.integer(handle, "snap")));
      }
      tools.add(
          new ToolInfo(
              Wire.string(tool, "component"),
              Wire.string(tool, "name"),
              Wire.strings(tool, "kinds"),
              handles,
              Wire.array(tool, "picks").stream().map(PickSpec::of).toList(),
              Wire.array(tool, "ranges").stream()
                  .map(range -> new RangeSpec(Wire.string(range, "name")))
                  .toList(),
              Optional.ofNullable(Json.object(tool).get("gesture")).map(ToolClient::placement)));
    }
    return List.copyOf(tools);
  }

  /// Begins a session on an element of a kind the tool lists. Refused as `Session open` while
  /// another session is open and as `Job running` while a job runs.
  public CompletableFuture<Session> begin(String component, String tool, Target target) {
    var params = new LinkedHashMap<String, Object>();
    params.put("component", component);
    params.put("tool", tool);
    params.put("target", target.toJson());
    return Calls.request(channel, "ae/tool/begin", params, SESSION, "begun", this::session);
  }

  /// Begins a session for a new element of `kind` named `name` in the design file `path`.
  public CompletableFuture<Session> scratch(
      String component, String tool, String path, String kind, String name) {
    return scratch(component, tool, path, kind, name, null);
  }

  /// As above for one snapshot.
  public CompletableFuture<Session> scratch(
      String component,
      String tool,
      String path,
      String kind,
      String name,
      @Nullable String snapshot) {
    var params = new LinkedHashMap<String, Object>();
    params.put("component", component);
    params.put("tool", tool);
    params.put("path", path);
    params.put("kind", kind);
    params.put("name", name);
    if (snapshot != null) params.put("snapshot", snapshot);
    return Calls.request(channel, "ae/tool/scratch", params, SESSION, "begun", this::session);
  }

  private Session session(Object json) {
    var session = Wire.string(json, "session");
    renumberings.put(session, new AtomicLong());
    return new Session(
        session,
        HandlePoint.all(json, "handles"),
        overlay(json),
        picks(json),
        ranges(json),
        changedLines(json).orElse(List.of()));
  }

  /// Moves one point of a handle. The server rounds it to the handle's snap and keeps it in its
  /// range, and answers with an `ae/tool/preview`, not a reply. Returns false when nothing was
  /// queued, because the connection is not ready.
  public boolean move(String session, String handle, long index, Point position) {
    var params = new LinkedHashMap<String, Object>();
    params.put("session", session);
    params.put("handle", handle);
    params.put("index", index);
    params.put("position", position.toJson());
    long renumbering = renumberings.computeIfAbsent(session, s -> new AtomicLong()).get();
    return channel.notify("ae/tool/move", params, new MoveKey(session, handle, index, renumbering));
  }

  /// Inserts a point and returns the state, including its current overlay.
  public CompletableFuture<State> insert(
      String session, String handle, long index, Point position) {
    var params = new LinkedHashMap<String, Object>();
    params.put("session", session);
    params.put("handle", handle);
    params.put("index", index);
    params.put("position", position.toJson());
    renumbered(session);
    return Calls.request(channel, "ae/tool/insert", params, SESSION, "handled", State::of);
  }

  /// Removes a point and returns the state, including its current overlay.
  public CompletableFuture<State> remove(String session, String handle, long index) {
    var params = new LinkedHashMap<String, Object>();
    params.put("session", session);
    params.put("handle", handle);
    params.put("index", index);
    renumbered(session);
    return Calls.request(channel, "ae/tool/remove", params, SESSION, "handled", State::of);
  }

  public CompletableFuture<State> pick(String session, String pick, List<String> elements) {
    var params =
        Map.<String, Object>of("session", session, "pick", pick, "elements", List.copyOf(elements));
    return gesture(session, "pick", params, "pickRequest");
  }

  public CompletableFuture<State> range(String session, String range, String from, String to) {
    var params = new LinkedHashMap<String, Object>();
    params.put("session", session);
    params.put("range", range);
    params.put("from", from);
    params.put("to", to);
    return gesture(session, "range", params, "rangeRequest");
  }

  private CompletableFuture<State> gesture(
      String session, String operation, Map<String, Object> params, String definition) {
    try {
      GESTURES.validate(params, definition);
    } catch (IllegalArgumentException invalid) {
      return CompletableFuture.failedFuture(ServeError.of(-32602, "Invalid params", Map.of()));
    }
    renumbered(session);
    return Calls.request(
        channel, "ae/tool/" + operation, params, SESSION, "inputChanged", State::of);
  }

  /// Sends one complete drawing. The reply is the preview it produced, including the edit a commit
  /// would make, since a gesture tool may answer with no handles or overlay at all.
  public CompletableFuture<Preview> place(String session, Placement placement, List<Point> points) {
    return place(session, placement, points, List.of());
  }

  /// The indexes in `explicitHeights` name points whose Y the user chose.
  public CompletableFuture<Preview> place(
      String session, Placement placement, List<Point> points, List<Integer> explicitHeights) {
    points = List.copyOf(points);
    explicitHeights = List.copyOf(explicitHeights);
    if (points.size() < placement.min() || points.size() > placement.max())
      throw new IllegalArgumentException("The number of points is outside this tool’s range.");
    if (!explicitHeights.isEmpty()
        && !(placement instanceof Sequence sequence && sequence.preview()))
      throw new IllegalArgumentException("This tool does not accept explicit heights.");
    var input =
        switch (placement) {
          case Box box ->
              Map.of(
                  "type",
                  "box",
                  "first",
                  points.getFirst().toJson(),
                  "second",
                  points.getLast().toJson());
          case Sequence sequence -> sequenceInput(points, explicitHeights);
        };
    renumbered(session);
    return Calls.request(
        channel,
        "ae/tool/gesture",
        Map.of("session", session, "gesture", input),
        SESSION,
        "preview",
        json -> {
          var preview = Preview.of(json);
          if (!session.equals(preview.session()))
            throw new IllegalArgumentException("The preview belongs to another tool session.");
          return preview;
        });
  }

  /// Previews a nonempty draft, even below the minimum for Finish. This request leaves the
  /// session's handles and move ordering alone.
  public CompletableFuture<SequencePreview> previewSequence(
      String session, Sequence sequence, List<Point> points, List<Integer> explicitHeights) {
    if (!sequence.preview())
      throw new IllegalArgumentException("This tool does not preview sequences.");
    points = List.copyOf(points);
    if (points.isEmpty() || points.size() > sequence.max())
      throw new IllegalArgumentException("The number of points is outside this tool’s range.");
    var input = sequenceInput(points, explicitHeights);
    var reply =
        Calls.request(
            channel,
            PREVIEW_SEQUENCE,
            Map.of("session", session, "gesture", input),
            SESSION,
            "sequencePreview",
            json -> {
              if (!session.equals(Wire.string(json, "session")))
                throw new IllegalArgumentException("The preview belongs to another tool session.");
              return new SequencePreview(session, overlay(json), explanation(json));
            });
    var checked = reply.exceptionallyCompose(ToolClient::checkPreviewRefusal);
    checked.whenComplete((result, failure) -> {
      if (checked.isCancelled()) reply.cancel(false);
    });
    return checked;
  }

  private static CompletableFuture<SequencePreview> checkPreviewRefusal(Throwable failure) {
    var cause = failure instanceof CompletionException ? failure.getCause() : failure;
    if (cause instanceof ServeError.Rejected refusal
        && "Input refused".equals(refusal.getMessage())) {
      var data = refusal.data();
      try {
        SESSION.validate(data, "refusedInput");
        if (!"sequence".equals(data.get("gesture")))
          throw new IllegalArgumentException("The refusal does not name a sequence.");
        explanation(data);
      } catch (IllegalArgumentException invalid) {
        return CompletableFuture.failedFuture(new MalformedReply(PREVIEW_SEQUENCE, invalid));
      }
    }
    return CompletableFuture.failedFuture(failure);
  }

  private static Optional<String> explanation(Object json) {
    var text = Wire.optionalString(json, "text");
    // The JSON reader preserves unpaired surrogates, which are invalid in explanations.
    if (text.isPresent()
        && text.get()
            .codePoints()
            .anyMatch(c -> c >= Character.MIN_SURROGATE && c <= Character.MAX_SURROGATE))
      throw new IllegalArgumentException("Invalid preview text.");
    return text;
  }

  private static Map<String, Object> sequenceInput(
      List<Point> points, List<Integer> explicitHeights) {
    var input = new LinkedHashMap<String, Object>();
    input.put("type", "sequence");
    input.put("points", points.stream().map(Point::toJson).toList());
    if (explicitHeights.isEmpty()) return input;
    int previous = -1;
    var indexes = new ArrayList<Long>();
    for (Integer index : explicitHeights) {
      if (index == null || index <= previous || index >= points.size())
        throw new IllegalArgumentException("Invalid explicit height index.");
      indexes.add(index.longValue());
      previous = index;
    }
    input.put("explicitHeights", List.copyOf(indexes));
    return input;
  }

  private void renumbered(String session) {
    renumberings.computeIfAbsent(session, s -> new AtomicLong()).incrementAndGet();
  }

  /// Ends the session and returns the edit it makes. Refused as `Content modified`, which still
  /// ends the session, when the element's file changed since the session began.
  public CompletableFuture<WorkspaceEdit> commit(String session) {
    return Calls.request(
            channel,
            "ae/tool/commit",
            Map.of("session", session),
            SESSION,
            "committed",
            json -> WorkspaceEdit.of(Wire.object(json, "edit")))
        .whenComplete((edit, failure) -> renumberings.remove(session));
  }

  /// Ends the session and keeps nothing.
  public CompletableFuture<Void> cancel(String session) {
    return Calls.requestNothing(channel, "ae/tool/cancel", Map.of("session", session))
        .whenComplete((nothing, failure) -> renumberings.remove(session));
  }

  /// Listens for `ae/tool/preview`. The listener runs on the connection's reader thread. A
  /// notification that breaks the schema goes to `malformed` and the listener stays.
  public Runnable subscribePreview(Consumer<Preview> listener, Consumer<MalformedReply> malformed) {
    return Calls.subscribe(
        channel, "ae/tool/preview", SESSION, "preview", Preview::of, listener, malformed);
  }

  /// As [#subscribePreview], also giving the generation of the connection the preview was read
  /// from, since session ids are only unique within one connection.
  public Runnable subscribePreviewWithGeneration(
      ObjLongConsumer<Preview> listener, Consumer<MalformedReply> malformed) {
    return Calls.subscribe(
        channel, "ae/tool/preview", SESSION, "preview", Preview::of, listener, malformed);
  }
}
