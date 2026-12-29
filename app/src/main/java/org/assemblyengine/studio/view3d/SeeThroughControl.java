package org.assemblyengine.studio.view3d;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.jspecify.annotations.Nullable;

/// What the preview sees through now: the answer of [SeeThroughState], with the cells of the
/// element it names as boxes. Call on the event thread.
///
/// The cells come from the design's `elementCells`, which answers empty while a read is pending, so
/// [#refresh] is called again whenever the design changes. An element is shown only once a read has
/// named cells of its own, so the preview never says terrain is transparent with nothing dimmed. A
/// design change drops the server's copy, so the last answer stands until the next one arrives, and
/// the boxes stay the same list while the cells do, which lets a frame be compared with the view it
/// was drawn for.
final class SeeThroughControl implements SeeThroughState.Design {
  /// What is drawn.
  ///
  /// @param shown what see-through shows
  /// @param boxes the cells of the shown element, or empty when no element is shown
  record Showing(SeeThroughState.Shown shown, List<LanguageServer.Box> boxes) {
    static final Showing OFF = new Showing(SeeThroughState.Shown.OFF, List.of());
  }

  // What is known of the cells an element would show.
  private enum Cells {
    NONE,
    UNREAD,
    OWN
  }

  private final SeeThroughState state = new SeeThroughState();
  private final Map<String, List<LanguageServer.Run>> answered = new HashMap<>();
  private @Nullable LanguageServer server;
  private List<LanguageServer.Run> runs = List.of();
  private List<LanguageServer.Box> boxes = List.of();
  private Showing showing = Showing.OFF;

  /// Reads elements from `next`, which the window connects once it has one.
  void use(LanguageServer next) {
    server = Objects.requireNonNull(next);
  }

  SeeThroughState state() {
    return state;
  }

  Showing showing() {
    return showing;
  }

  /// Answers again after a change of the state or of the design, and returns whether what is drawn
  /// changed.
  boolean refresh() {
    state.forgetGone(this);
    var shown = state.shown(this);
    var next = new Showing(shown, boxesOf(shown.element()));
    boolean changed = !next.equals(showing);
    showing = next;
    return changed;
  }

  // Only an element with cells of its own is shown, so its last answer is here.
  private List<LanguageServer.Box> boxesOf(@Nullable String element) {
    if (element == null) return List.of();
    var next = Objects.requireNonNull(answered.get(element));
    if (!next.equals(runs)) {
      runs = next;
      boxes = ElementBoxes.of(next);
    }
    return boxes;
  }

  @Override
  public boolean hasCells(String element) {
    return cellsOf(element) == Cells.OWN;
  }

  /// Whether see-through to the element can be turned on: it has cells of its own, or no read has
  /// said yet whether it does.
  boolean mayHaveCells(String element) {
    return cellsOf(element) != Cells.NONE;
  }

  private Cells cellsOf(String element) {
    if (declared(element).allMatch(found -> found.box() == null)) return Cells.NONE;
    // Starts the read when the server holds no cells, and never waits for it.
    // Without a server nothing is declared, so the line above has returned.
    Objects.requireNonNull(server)
        .elementCells(element)
        .ifPresent(cells -> answered.put(element, cells.runs()));
    var last = answered.get(element);
    if (last == null) return Cells.UNREAD;
    return last.stream().anyMatch(run -> run.takenBy() == null) ? Cells.OWN : Cells.NONE;
  }

  @Override
  public boolean gone(String element) {
    return server != null && server.designCurrent() && declared(element).findAny().isEmpty();
  }

  private Stream<LanguageServer.Element> declared(String element) {
    if (server == null) return Stream.empty();
    return server.elements().stream().filter(found -> found.name().equals(element));
  }
}
