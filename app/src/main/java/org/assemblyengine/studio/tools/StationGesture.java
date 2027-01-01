package org.assemblyengine.studio.tools;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;
import org.assemblyengine.studio.serve.ToolClient;
import org.jspecify.annotations.Nullable;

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
    SENDING,
    /// The lines are unknown, so the stations are typed and the prompt says what is left.
    NUMBERS
  }

  private final ToolSession session;
  private final Predicate<String> allows;
  private final Runnable changed;
  // The ranges that had a line when the session last changed. A line that appears starts the
  // gesture, and one that stayed does not start it again after the builder stepped out of it.
  private final Set<String> offered = new HashSet<>();
  private @Nullable String id;
  private Phase phase = Phase.IDLE;
  private ToolClient.@Nullable RangeLine line;
  // What the range held when pointing at it began.
  private Optional<ToolClient.RangeValue> valued = Optional.empty();
  private OptionalLong from = OptionalLong.empty();
  private OptionalLong to = OptionalLong.empty();
  private OptionalLong at = OptionalLong.empty();
  // Counts the steps shown, so that a late answer can tell whether its step is still the one.
  private int step;
  private boolean keyed;
  private boolean single;

  /// @param allows whether the workspace's command of that id may run now. Where it may not, it
  ///   says why. Every way of choosing and finishing here asks it, so none can pass a refusal that
  ///   the command itself gives.
  public StationGesture(ToolSession session, Predicate<String> allows, Runnable changed) {
    this.session = Objects.requireNonNull(session);
    this.allows = Objects.requireNonNull(allows);
    this.changed = Objects.requireNonNull(changed);
  }

  public Phase phase() {
    return phase;
  }

  /// Whether a station is being chosen on a line.
  public boolean pointing() {
    return phase == Phase.FROM || phase == Phase.TO;
  }

  /// Whether the steps of an element and two stations are under way.
  public boolean running() {
    return phase == Phase.ELEMENT || pointing() || phase == Phase.SENDING;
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

  /// Whether From's station was just asked for as To, which is not a span that pointing gives.
  public boolean single() {
    return single;
  }

  /// The ranges that still need their stations: without a value, or with one that may not be for
  /// the elements picked now.
  public List<String> missing() {
    return session.ranges().stream().filter(this::wanted).map(ToolClient.RangeState::name).toList();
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
        to(Phase.ELEMENT);
    }
    // A drawing that is needed again, as when a pick is cleared, takes the view back.
    if (phase != Phase.IDLE && session.needsDrawing()) stop();
    // The answer to a sent range decides what comes next.
    if (phase == Phase.SENDING) return;
    if (session.linesUnknown()) typed();
    else if (line != null) follow();
    else {
      if (phase == Phase.NUMBERS) stop();
      startOnNewLine();
    }
    offered.clear();
    offered.addAll(session.rangeLines());
  }

  private Optional<ToolClient.RangeValue> value(String range) {
    return session.ranges().stream()
        .filter(state -> state.name().equals(range))
        .findFirst()
        .flatMap(ToolClient.RangeState::value);
  }

  // Only a gesture that ran, or a tool whose steps were still to come, has a step to correct.
  private void typed() {
    if (phase == Phase.NUMBERS || phase == Phase.IDLE && !pickLeadsToStations()) return;
    stop();
    to(Phase.NUMBERS);
  }

  private boolean wanted(ToolClient.RangeState range) {
    return range.value().isEmpty() || session.outdated(range.name());
  }

  private void follow() {
    if (session.linesUnknown()) {
      typed();
      return;
    }
    var range = held().range();
    var next = session.rangeLine(range).orElse(null);
    // Stations typed while pointing are the answer, so the pointing is over.
    if (next == null || !value(range).equals(valued)) {
      stop();
      return;
    }
    line = next;
    if (from.isPresent() && !next.holds(from.getAsLong())) {
      from = OptionalLong.empty();
      to(Phase.FROM);
    }
    if (at.isPresent() && !next.holds(at.getAsLong())) at = OptionalLong.empty();
  }

  // A tool with handles keeps the arrow keys for them until a pick or the command asks for
  // stations.
  private void startOnNewLine() {
    // A session is open here, so its tool is known.
    if (session.needsDrawing() || !Objects.requireNonNull(session.tool()).handles().isEmpty())
      return;
    beginFirst(range -> wanted(range) && !offered.contains(range.name()));
  }

  private boolean beginFirst(Predicate<ToolClient.RangeState> wanted) {
    for (var range : session.ranges()) if (wanted.test(range) && begin(range.name())) return true;
    return false;
  }

  /// A line is held from the first station until the tool answers.
  private ToolClient.RangeLine held() {
    return Objects.requireNonNull(line);
  }

  private boolean begin(String range) {
    var found = session.rangeLine(range).orElse(null);
    if (found == null) return false;
    stop();
    line = found;
    valued = value(range);
    to(Phase.FROM);
    return true;
  }

  private void to(Phase next) {
    phase = next;
    step++;
    keyed = false;
    single = false;
  }

  private void stop() {
    to(Phase.IDLE);
    line = null;
    from = OptionalLong.empty();
    to = OptionalLong.empty();
    at = OptionalLong.empty();
  }

  /// The tool took a pick, so the stations are those of the elements it has now.
  public void picked() {
    if (session.session() == null) return;
    stop();
    // A tool sends a line only when it changes, so lines lost earlier may still be unknown.
    if (session.linesUnknown()) typed();
    else if (!session.needsDrawing()) beginFirst(this::wanted);
    changed.run();
  }

  /// Takes the answer of a click that is still reading which element is there. It counts only while
  /// the step it was made for is still on show: not after another step, session or pick editor.
  public Consumer<@Nullable String> elementClick() {
    int asked = step;
    return element -> {
      if (element != null && step == asked) choose(element);
    };
  }

  /// Something else took over the clicks, so a click still being read no longer answers.
  public void interrupt() {
    step++;
  }

  /// Picks the element clicked in the view, as the tool's only pick.
  public void choose(String element) {
    if (phase != Phase.ELEMENT || session.busy() || !allows.test("tools.pick")) return;
    // The element step is shown only while its tool is open.
    var pick = session.picks().getFirst();
    session.pick(pick.name(), List.of(element), this::picked);
  }

  /// Why stations can't be pointed at on a line now, or null.
  public @Nullable String startRefusal() {
    if (session.session() == null) return "No tool session is open.";
    if (session.needsDrawing()) {
      if (!session.takesEitherForm() || !session.drawing().isEmpty())
        return "Finish this drawing first.";
      return session.noPickCandidates() ? ToolSession.NO_PICK_CANDIDATES : "Pick an element first.";
    }
    if (session.rangeLines().isEmpty())
      return "This tool has no range line to point at. Use Edit range.";
    return session.unavailableReason("range");
  }

  /// Starts on a range without a value, or moves on to the next range that has a line.
  public void start() {
    if (startRefusal() != null) return;
    var names = session.rangeLines();
    if (line != null) begin(names.get((names.indexOf(line.range()) + 1) % names.size()));
    else if (!beginFirst(this::wanted)) beginFirst(range -> true);
    changed.run();
  }

  /// The station under the mouse, or none. Moving off the line keeps a station that the arrows
  /// chose, so that a place on a long line is not lost to a nudged mouse.
  public void pointAt(OptionalLong station) {
    if (!pointing() || station.isEmpty() && keyed || at.equals(station)) return;
    keyed = false;
    move(station);
  }

  /// Moves the station under the keys by `by`. The first press puts it where the span begins.
  public void nudge(long by) {
    if (!pointing()) return;
    var span = held();
    long next = from.orElse(span.start());
    if (at.isPresent()) {
      long now = at.getAsLong();
      next = now + Math.clamp(by, span.start() - now, span.end() - now);
    }
    keyed = true;
    if (!at.equals(OptionalLong.of(next))) move(OptionalLong.of(next));
  }

  private void move(OptionalLong station) {
    at = station;
    if (station.isPresent() && !station.equals(from)) single = false;
    changed.run();
  }

  /// Why Return can't set a station now, or null.
  public @Nullable String setRefusal() {
    if (!pointing()) return "Nothing is waiting for a station.";
    if (at.isEmpty()) return "Point at the line, or press an arrow key.";
    return session.unavailableReason("range");
  }

  /// Takes the station under the pointer as From, or as To, which sends the range.
  public void set() {
    if (!pointing() || at.isEmpty() || !allows.test("tools.station-set")) return;
    if (phase == Phase.FROM) {
      from = at;
      to(Phase.TO);
      changed.run();
    } else if (at.equals(from)) {
      // A double click or a repeated Return must not write a span of one. The dialog can.
      single = true;
      changed.run();
    } else send();
  }

  private void send() {
    to = at;
    to(Phase.SENDING);
    changed.run();
    String asked = id;
    long first = from.getAsLong(), second = to.getAsLong();
    boolean sent =
        session.range(
            held().range(),
            Long.toString(Math.min(first, second)),
            Long.toString(Math.max(first, second)),
            accepted -> answered(asked, accepted));
    if (!sent && phase == Phase.SENDING) {
      to = OptionalLong.empty();
      to(Phase.TO);
      changed.run();
    }
  }

  private void answered(@Nullable String asked, boolean accepted) {
    if (!Objects.equals(asked, session.session()) || phase != Phase.SENDING) return;
    if (!accepted) {
      to = OptionalLong.empty();
      to(Phase.TO);
      follow();
      changed.run();
      return;
    }
    stop();
    boolean another = beginFirst(this::wanted);
    changed.run();
    // The last station is the last thing the tool asked for, so it finishes the tool.
    if (!another && complete() && allows.test("tools.commit")) session.commit();
  }

  /// Whether nothing is left for the builder to give: every pick has an element, every range was
  /// given since the last pick, and the tool takes no handles and needs no drawing.
  public boolean complete() {
    var tool = session.tool();
    return tool != null
        && tool.handles().isEmpty()
        && !session.needsDrawing()
        && session.picks().stream().noneMatch(pick -> pick.elements().isEmpty())
        && missing().isEmpty();
  }

  /// Walks back one step: from To to From, and from From to the pick.
  ///
  /// @return whether the step is back to a pick that the caller has to open
  public boolean back() {
    if (phase == Phase.TO) {
      from = OptionalLong.empty();
      to(Phase.FROM);
      changed.run();
      return false;
    }
    if (phase != Phase.FROM) return false;
    stop();
    boolean inView = asksForElement();
    if (inView) to(Phase.ELEMENT);
    changed.run();
    return !inView && !session.picks().isEmpty();
  }

  /// Whether the tool is one element, then stations along it.
  private boolean pickLeadsToStations() {
    var tool = session.tool();
    return tool != null
        && !tool.ranges().isEmpty()
        && session.picks().size() == 1
        && session.picks().getFirst().max() == 1
        && !session.noPickCandidates()
        && tool.handles().isEmpty()
        && !session.needsDrawing();
  }

  /// Whether a click in the view can answer the tool's pick. In a tool that draws, it places a
  /// point.
  private boolean asksForElement() {
    var tool = session.tool();
    return tool != null && pickLeadsToStations() && tool.gesture().isEmpty();
  }
}
