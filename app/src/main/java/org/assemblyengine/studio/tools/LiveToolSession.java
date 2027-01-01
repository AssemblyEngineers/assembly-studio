package org.assemblyengine.studio.tools;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import javax.swing.Timer;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.ToolClient;
import org.assemblyengine.studio.serve.ToolClient.HandlePoint;
import org.assemblyengine.studio.serve.ToolClient.HandleSpec;
import org.assemblyengine.studio.serve.ToolClient.OverlayMark;
import org.assemblyengine.studio.serve.ToolClient.PickState;
import org.assemblyengine.studio.serve.ToolClient.RangeState;
import org.assemblyengine.studio.serve.WorkspaceClient.ElementRef;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.jspecify.annotations.Nullable;

/// EDT-owned state for one worker id. It uses the same pinned client that opened the id, including
/// the client's move coalescing barriers. After retirement only cancellation may use that pair.
final class LiveToolSession {
  private record Key(String handle, long index) {}

  private final ToolClient client;
  private final Optional<List<LanguageServer.Element>> pickElements;
  private final Set<ToolClient.PickSpec> availablePicks = new HashSet<>();
  private final String id;
  private final long connectionLifetime;
  private final Timer moves;
  private final Map<Key, Point> queued = new LinkedHashMap<>();
  // Previews carry no sequence. Keep the latest local intent until its exact acknowledgement.
  private final Map<Key, Point> desired = new LinkedHashMap<>();
  private List<HandlePoint> handles;
  private List<OverlayMark> overlay;
  private List<PickState> picks;
  private List<RangeState> ranges;
  private List<ToolClient.RangeLine> lines;
  private boolean linesUnknown;
  // The tool may hold a gesture or a selection whose answer was too large to send.
  private boolean gestureUnknown;
  private boolean pickUnknown;
  // Ranges whose value here may be from before the last pick, or may not be the tool's.
  private final Set<String> outdated = new HashSet<>();

  LiveToolSession(
      ToolClient client,
      ToolClient.Session opened,
      long connectionLifetime,
      Optional<List<LanguageServer.Element>> pickElements,
      Consumer<LiveToolSession> flush) {
    this.client = client;
    this.pickElements = pickElements.map(List::copyOf);
    id = opened.session();
    this.connectionLifetime = connectionLifetime;
    handles = opened.handles();
    overlay = opened.overlay();
    picks = opened.picks();
    for (var pick : picks) {
      if (pickElements
          .map(elements ->
              elements.stream()
                  .anyMatch(element -> pick.accepts(element.component(), element.kind())))
          .orElse(pick.spec().rule().isEmpty())) availablePicks.add(pick.spec());
    }
    ranges = opened.ranges();
    lines = opened.lines();
    moves = new Timer(16, event -> flush.accept(this));
    moves.setRepeats(false);
  }

  String id() {
    return id;
  }

  List<HandlePoint> handles() {
    return handles;
  }

  List<OverlayMark> overlay() {
    return overlay;
  }

  List<PickState> picks() {
    return picks;
  }

  boolean hasCandidates(PickState pick) {
    return availablePicks.contains(pick.spec());
  }

  /// A newer Inspector selection supplies the name. Its kind and component are a fallback only for
  /// older hosts without a binding.
  @Nullable ElementRef pickTarget(ElementRef selected) {
    return pickElements.isEmpty() ? selected : capturedElement(selected.name());
  }

  private @Nullable ElementRef capturedElement(String name) {
    return pickElements.orElse(List.of()).stream()
        .filter(candidate -> candidate.name().equals(name))
        .map(element -> new ElementRef(element.name(), element.kind(), element.component()))
        .findFirst()
        .orElse(null);
  }

  @Nullable String pickRefusal(PickState pick, String name) {
    if (pickElements.isEmpty() && pick.spec().rule().isEmpty()) return null;
    var element = capturedElement(name);
    if (element != null && pick.accepts(element.component(), element.kind())) return null;
    return "Choose a different element. This selection doesn’t accept " + name + ".";
  }

  List<RangeState> ranges() {
    return ranges;
  }

  /// The ranges that have a line in the world.
  List<ToolClient.RangeLine> lines() {
    return lines;
  }

  /// Drops the lines once an answer too large to send has left them unknown, until the session
  /// sends them again.
  void forgetLines() {
    lines = List.of();
    linesUnknown = true;
  }

  boolean linesUnknown() {
    return linesUnknown;
  }

  /// Marks that the tool may hold a gesture that Studio can't see.
  void forgetGesture() {
    gestureUnknown = true;
  }

  boolean gestureUnknown() {
    return gestureUnknown;
  }

  boolean outdated(String range) {
    return outdated.contains(range);
  }

  void outdate(String range) {
    outdated.add(range);
  }

  /// Marks that the tool may hold a selection that Studio can't see, until a reply lists the picks.
  void forgetPick() {
    pickUnknown = true;
  }

  boolean pickUnknown() {
    return pickUnknown;
  }

  /// A tool keeps a range's value through a later pick, where it was given for other elements.
  void outdateRanges() {
    for (var range : ranges) outdated.add(range.name());
  }

  void given(String range) {
    outdated.remove(range);
  }

  /// Takes the lines of a preview, and says whether they changed. A line is sent only when it
  /// differs from the last one given, so it counts even when the rest of the preview is dropped.
  boolean takeLines(ToolClient.Preview preview) {
    if (!id.equals(preview.session())) return false;
    var before = lines;
    boolean known = linesUnknown && preview.lines().isPresent();
    lines = preview.lines().orElse(lines);
    if (known) linesUnknown = false;
    return known || !before.equals(lines);
  }

  @Nullable HandlePoint point(String handle, long index) {
    for (var point : handles)
      if (point.handle().equals(handle) && point.index() == index) return point;
    return null;
  }

  boolean queueMove(HandleSpec spec, HandlePoint current, Point candidate) {
    Point position = ToolConstraints.constrain(spec, current, candidate);
    if (position.equals(current.position())) return false;
    var key = new Key(current.handle(), current.index());
    desired.put(key, position);
    queued.put(key, position);
    var updated = new ArrayList<>(handles);
    updated.set(
        handles.indexOf(current),
        new HandlePoint(key.handle(), key.index(), position, current.range()));
    handles = List.copyOf(updated);
    if (!moves.isRunning()) moves.start();
    return true;
  }

  boolean flushMoves() {
    moves.stop();
    var iterator = queued.entrySet().iterator();
    while (iterator.hasNext()) {
      var entry = iterator.next();
      var key = entry.getKey();
      // The pin may report replacement synchronously and retire this queue on refusal.
      if (!client.move(id, key.handle(), key.index(), entry.getValue())) return false;
      iterator.remove();
    }
    return true;
  }

  boolean preview(ToolClient.Preview preview) {
    if (!id.equals(preview.session())) return false;
    var updated = new ArrayList<HandlePoint>(preview.handles().size());
    for (var point : preview.handles()) updated.add(reconcile(point));
    handles = List.copyOf(updated);
    // A stale preview cannot paint an overlay for a move superseded by local intent.
    if (desired.isEmpty()) overlay = preview.overlay();
    return true;
  }

  private HandlePoint reconcile(HandlePoint point) {
    var key = new Key(point.handle(), point.index());
    Point pending = desired.get(key);
    if (pending == null) return point;
    if (!queued.containsKey(key) && pending.equals(point.position())) {
      desired.remove(key);
      return point;
    }
    return new HandlePoint(point.handle(), point.index(), pending, point.range());
  }

  void accept(ToolClient.State state) {
    // Each accepted gesture is a move barrier. Its reply owns the resulting geometry.
    desired.clear();
    handles = state.handles();
    overlay = state.overlay();
    picks = state.picks().orElse(picks);
    if (state.picks().isPresent()) pickUnknown = false;
    ranges = state.ranges().orElse(ranges);
    lines = state.lines().orElse(lines);
    if (state.lines().isPresent()) linesUnknown = false;
  }

  CompletableFuture<ToolClient.State> insert(String handle, long index, Point position) {
    return client.insert(id, handle, index, position);
  }

  CompletableFuture<ToolClient.State> remove(String handle, long index) {
    return client.remove(id, handle, index);
  }

  CompletableFuture<ToolClient.State> pick(String name, List<String> elements) {
    return client.pick(id, name, elements);
  }

  CompletableFuture<ToolClient.State> range(String name, String from, String to) {
    return client.range(id, name, from, to);
  }

  CompletableFuture<ToolClient.SequencePreview> previewSequence(
      ToolClient.Sequence sequence, List<Point> points, List<Integer> explicitHeights) {
    return client.previewSequence(id, sequence, points, explicitHeights);
  }

  CompletableFuture<ToolClient.Preview> place(
      ToolClient.Placement placement, List<Point> points, List<Integer> explicitHeights) {
    return client.place(id, placement, points, explicitHeights);
  }

  CompletableFuture<WorkspaceEdit> commit() {
    return client.commit(id);
  }

  CompletableFuture<Void> cancel(long currentConnection) {
    // Cleanup can follow a listener that reported a disconnect on a fixed-generation channel.
    return connectionLifetime == currentConnection
        ? client.cancel(id)
        : CompletableFuture.completedFuture(null);
  }

  void retire() {
    moves.stop();
    queued.clear();
    desired.clear();
    handles = List.of();
    overlay = List.of();
    picks = List.of();
    ranges = List.of();
    lines = List.of();
  }
}
