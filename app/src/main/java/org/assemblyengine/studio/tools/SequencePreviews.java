package org.assemblyengine.studio.tools;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Predicate;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.ServeError;
import org.assemblyengine.studio.serve.ToolClient;
import org.jspecify.annotations.Nullable;

/// One request per live session. A draft's identity is its revision, so returning to the same
/// coordinates after an intervening change cannot revive an earlier reply.
final class SequencePreviews {
  private record Draft(
      LiveToolSession worker,
      ToolClient.Sequence sequence,
      List<Point> points,
      List<Integer> heights,
      boolean tentative) {}

  private final Predicate<LiveToolSession> owns;
  private final Runnable changed;
  private final Consumer<Throwable> failed;
  private @Nullable Draft latest;
  private @Nullable Draft flight;
  private ToolClient.@Nullable SequencePreview accepted;
  private @Nullable String refusal;
  private boolean previous;

  SequencePreviews(Predicate<LiveToolSession> owns, Runnable changed, Consumer<Throwable> failed) {
    this.owns = owns;
    this.changed = changed;
    this.failed = failed;
  }

  void update(
      @Nullable LiveToolSession worker,
      ToolClient.@Nullable Sequence sequence,
      DrawingDraft drawing,
      @Nullable Point hover) {
    if (worker == null || sequence == null || drawing.points().isEmpty() && hover == null) {
      clear();
      return;
    }
    var points = new ArrayList<>(drawing.points());
    boolean tentative = hover != null && points.size() < sequence.max();
    if (hover != null && tentative) points.add(hover);
    var next =
        new Draft(worker, sequence, List.copyOf(points), drawing.explicitHeights(), tentative);
    if (next.equals(latest)) return;
    if (latest != null && latest.worker() != worker) clear();
    latest = next;
    refusal = null;
    previous = accepted != null;
    send();
  }

  private void clear() {
    latest = null;
    accepted = null;
    previous = false;
    refusal = null;
  }

  private void send() {
    if (latest == null || flight != null && flight.worker() == latest.worker()) return;
    var draft = latest;
    flight = draft;
    draft
        .worker()
        .previewSequence(draft.sequence(), draft.points(), draft.heights())
        .whenCompleteAsync(
            (answer, failure) -> receive(draft, answer, failure), SwingUtilities::invokeLater);
  }

  private void receive(
      Draft draft, ToolClient.@Nullable SequencePreview answer, @Nullable Throwable failure) {
    if (flight != draft) return;
    flight = null;
    if (!owns.test(draft.worker())) return;
    if (draft != latest) {
      send();
      return;
    }
    if (failure == null) {
      accepted = answer;
      previous = false;
    } else {
      var cause = ToolSession.unwrap(failure);
      if (!(cause instanceof ServeError.Rejected rejected
          && "Input refused".equals(rejected.getMessage()))) {
        accepted = null;
        previous = false;
        failed.accept(cause);
        return;
      }
      refusal = RefusalReason.or(cause, "The tool couldn’t preview this draft.");
    }
    changed.run();
  }

  List<ToolClient.OverlayMark> marks() {
    return accepted == null ? List.of() : accepted.overlay();
  }

  String explanation() {
    var text = accepted == null ? "" : accepted.text().orElse("");
    if (previous) text = text.isEmpty() ? "Previous preview" : "Previous preview · " + text;
    if (refusal == null) return text;
    return text.isEmpty() ? refusal : refusal + "\n" + text;
  }
}
