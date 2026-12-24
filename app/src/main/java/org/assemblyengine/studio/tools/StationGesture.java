package org.assemblyengine.studio.tools;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.function.Predicate;
import org.assemblyengine.studio.serve.ToolClient;

/// The steps of pointing at a range's stations in the view: the element first, where the tool asks
/// for one, then the two ends of the span on the line the session gives for the range.
///
/// The session stays the only source of stations. One can be chosen only while the range has a line
/// that holds it, and a chosen one is dropped when a later line no longer does. The phases are the
/// steps that Back walks through. All calls belong on the event thread.
public final class StationGesture {
  /// What the next click or press of Return does.
  public enum Phase {
    /// Nothing is being pointed at.
    IDLE,
    /// The element that the tool asks for is still to be picked.
    ELEMENT,
    FROM,
    TO,
    /// Both stations are with the tool, which has not answered.
    SENDING
  }

  private final ToolSession session;
  private final Runnable changed;
  // The ranges that had a line when the session last changed. A line that appears starts the
  // gesture, and one that stayed does not start it again after the builder stepped out of it.
  private final Set<String> offered = new HashSet<>();
  private String id;
  private Phase phase = Phase.IDLE;
  private ToolClient.RangeLine line;
  // What the range held when pointing at it began.
  private Optional<ToolClient.RangeValue> valued = Optional.empty();
  private OptionalLong from = OptionalLong.empty();
  private OptionalLong to = OptionalLong.empty();
  private OptionalLong at = OptionalLong.empty();

  public StationGesture(ToolSession session, Runnable changed) {
    this.session = Objects.requireNonNull(session);
    this.changed = Objects.requireNonNull(changed);
  }

  public Phase phase() {
    return phase;
  }

  /// Whether a station is being chosen on a line.
  public boolean pointing() {
    return phase == Phase.FROM || phase == Phase.TO;
  }

  /// The line being pointed at, from the first station until the tool answers.
  public Optional<ToolClient.RangeLine> line() {
    return Optional.ofNullable(line);
  }

  /// The station chosen first, which is not always the lower one.
  public OptionalLong from() {
    return from;
  }

  /// The station chosen second, while the tool has it.
  public OptionalLong to() {
    return to;
  }

  /// The station under the pointer, or under the arrow keys.
  public OptionalLong at() {
    return at;
  }

  /// Follows the session: a new one starts over, and a line that changed keeps only the stations it
  /// still has.
  public void sync() {
    String current = session.session();
    if (current == null) {
      id = null;
      offered.clear();
      stop();
      return;
    }
    if (!current.equals(id)) {
      id = current;
      offered.clear();
      stop();
      if (asksForElement() && session.picks().stream().allMatch(p -> p.elements().isEmpty()))
        phase = Phase.ELEMENT;
    }
    // The answer to a sent range decides what comes next.
    if (phase == Phase.SENDING) return;
    if (line != null) follow();
    else startOnNewLine();
    offered.clear();
    offered.addAll(session.rangeLines());
  }

  private Optional<ToolClient.RangeValue> value(String range) {
    return session.ranges().stream()
        .filter(state -> state.name().equals(range))
        .findFirst()
        .flatMap(ToolClient.RangeState::value);
  }

  private void follow() {
    var next = session.rangeLine(line.range()).orElse(null);
    // Stations typed while pointing are the answer, so the pointing is over.
    if (next == null || !value(line.range()).equals(valued)) {
      stop();
      return;
    }
    line = next;
    if (from.isPresent() && !next.holds(from.getAsLong())) {
      from = OptionalLong.empty();
      phase = Phase.FROM;
    }
    if (at.isPresent() && !next.holds(at.getAsLong())) at = OptionalLong.empty();
  }

  // A tool with handles keeps the arrow keys for them until a pick or the command asks for
  // stations.
  private void startOnNewLine() {
    if (session.placement() != null || !session.tool().handles().isEmpty()) return;
    beginFirst(range -> range.value().isEmpty() && !offered.contains(range.name()));
  }

  private boolean beginFirst(Predicate<ToolClient.RangeState> wanted) {
    for (var range : session.ranges()) if (wanted.test(range) && begin(range.name())) return true;
    return false;
  }

  private boolean begin(String range) {
    var found = session.rangeLine(range).orElse(null);
    if (found == null) return false;
    stop();
    line = found;
    valued = value(range);
    phase = Phase.FROM;
    return true;
  }

  private void stop() {
    phase = Phase.IDLE;
    line = null;
    from = OptionalLong.empty();
    to = OptionalLong.empty();
    at = OptionalLong.empty();
  }

  /// The tool took a pick, so the stations are those of the elements it has now.
  public void picked() {
    if (session.session() == null) return;
    stop();
    if (session.placement() == null && !beginFirst(range -> range.value().isEmpty()))
      beginFirst(range -> true);
    changed.run();
  }

  /// Picks the element clicked in the view, as the tool's only pick.
  public void choose(String element) {
    if (phase != Phase.ELEMENT || session.busy()) return;
    session.pick(session.tool().picks().getFirst().name(), List.of(element), this::picked);
  }

  /// Why stations can't be pointed at on a line now, or null.
  public String startRefusal() {
    if (session.session() == null) return "No tool session is open.";
    if (session.placement() != null) return "Finish this drawing first.";
    if (session.rangeLines().isEmpty())
      return "This tool has no range line to point at. Use Edit range.";
    return session.unavailableReason("range");
  }

  /// Starts on a range without a value, or moves on to the next range that has a line.
  public void start() {
    if (startRefusal() != null) return;
    var names = session.rangeLines();
    if (line != null) begin(names.get((names.indexOf(line.range()) + 1) % names.size()));
    else if (!beginFirst(range -> range.value().isEmpty())) beginFirst(range -> true);
    changed.run();
  }

  public void pointAt(OptionalLong station) {
    if (!pointing() || at.equals(station)) return;
    at = station;
    changed.run();
  }

  /// Moves the station under the keys by `by`. The first press puts it where the span begins.
  public void nudge(long by) {
    if (!pointing()) return;
    long next = from.orElse(line.start());
    if (at.isPresent()) {
      long now = at.getAsLong();
      next = now + Math.clamp(by, line.start() - now, line.end() - now);
    }
    pointAt(OptionalLong.of(next));
  }

  /// Why Return can't set a station now, or null.
  public String setRefusal() {
    if (!pointing()) return "Nothing is waiting for a station.";
    if (at.isEmpty()) return "Point at the line, or press an arrow key.";
    return session.unavailableReason("range");
  }

  /// Takes the station under the pointer as From, or as To, which sends the range.
  public void set() {
    if (!pointing() || at.isEmpty()) return;
    if (phase == Phase.FROM) {
      from = at;
      phase = Phase.TO;
      changed.run();
    } else send();
  }

  private void send() {
    to = at;
    phase = Phase.SENDING;
    changed.run();
    String asked = id;
    long first = from.getAsLong(), second = to.getAsLong();
    boolean sent =
        session.range(
            line.range(),
            Long.toString(Math.min(first, second)),
            Long.toString(Math.max(first, second)),
            accepted -> answered(asked, accepted));
    if (!sent && phase == Phase.SENDING) {
      to = OptionalLong.empty();
      phase = Phase.TO;
      changed.run();
    }
  }

  private void answered(String asked, boolean accepted) {
    if (!asked.equals(session.session()) || phase != Phase.SENDING) return;
    if (!accepted) {
      to = OptionalLong.empty();
      phase = Phase.TO;
      follow();
      changed.run();
      return;
    }
    stop();
    boolean another = beginFirst(range -> range.value().isEmpty());
    changed.run();
    // The last station is the last thing the tool asked for, so it finishes the tool.
    if (!another && complete()) session.commit();
  }

  /// Whether nothing is left for the builder to give: every pick has an element, every range has a
  /// value, and the tool takes no handles and no drawing.
  public boolean complete() {
    var tool = session.tool();
    return tool != null
        && tool.handles().isEmpty()
        && tool.gesture().isEmpty()
        && session.picks().stream().noneMatch(pick -> pick.elements().isEmpty())
        && session.ranges().stream().allMatch(range -> range.value().isPresent());
  }

  /// Walks back one step: from To to From, and from From to the pick.
  ///
  /// @return whether the step is back to a pick that the caller has to open
  public boolean back() {
    if (phase == Phase.TO) {
      from = OptionalLong.empty();
      phase = Phase.FROM;
      changed.run();
      return false;
    }
    if (phase != Phase.FROM) return false;
    stop();
    boolean inView = asksForElement();
    if (inView) phase = Phase.ELEMENT;
    changed.run();
    return !inView && !session.picks().isEmpty();
  }

  /// Whether a click in the view can answer the tool's pick: one element, then stations.
  private boolean asksForElement() {
    var tool = session.tool();
    return tool != null
        && !tool.ranges().isEmpty()
        && tool.picks().size() == 1
        && tool.picks().getFirst().max() == 1
        && tool.handles().isEmpty()
        && tool.gesture().isEmpty();
  }
}
