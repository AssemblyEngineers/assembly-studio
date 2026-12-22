package org.assemblyengine.studio.view3d;

import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;
import org.assemblyengine.studio.lsp.LanguageServer;

/// What the preview sees through now: the answer of [SeeThroughState], with the cells of the
/// element it names as boxes. Call on the event thread.
///
/// The cells come from the design's `elementCells`, which answers empty while a read is pending, so
/// [#refresh] is called again whenever the design changes. The boxes of the last read stay until
/// the next one arrives, and the list stays the same one while the cells do, which lets a frame be
/// compared with the view it was drawn for.
final class SeeThroughControl implements SeeThroughState.Design {
  /// What is drawn.
  ///
  /// @param shown what see-through shows
  /// @param boxes the cells of the shown element, or empty for no element and for cells still read
  record Showing(SeeThroughState.Shown shown, List<LanguageServer.Box> boxes) {
    static final Showing OFF = new Showing(SeeThroughState.Shown.OFF, List.of());

    /// Whether any terrain is drawn translucent.
    boolean dims() {
      return shown.nearby() || !boxes.isEmpty();
    }
  }

  private final SeeThroughState state = new SeeThroughState();
  private LanguageServer server;
  private String boxed;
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
    read(shown.element());
    var next = new Showing(shown, shown.element() == null ? List.of() : boxes);
    boolean changed = !next.equals(showing);
    showing = next;
    return changed;
  }

  private void read(String element) {
    if (element == null) return;
    if (!element.equals(boxed)) {
      boxed = element;
      runs = List.of();
      boxes = List.of();
    }
    var cells = server.elementCells(element).orElse(null);
    if (cells == null || cells.runs().equals(runs)) return;
    runs = cells.runs();
    boxes = ElementBoxes.of(runs);
  }

  @Override
  public boolean hasCells(String element) {
    return declared(element).anyMatch(found -> found.box() != null);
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
