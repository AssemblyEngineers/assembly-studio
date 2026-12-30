package org.assemblyengine.studio.workspace.review;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.assemblyengine.studio.proposal.Proposal;
import org.jspecify.annotations.Nullable;

/// The review one workspace window has open: the site's proposal, whether a review of it or of a
/// solve is open, whether the window has closed, and the signals that tell Review's commands and
/// the window that what they offer may have changed.
///
/// Everything here is read and written on the event thread, with one exception: steps the Review
/// lane runs on its worker read [#proposal]. It is set once, on the event thread, when the site's
/// proposal has been opened, and every step that reads it is queued after that.
final class OpenReview {
  private final SolveReviews solves;
  private final Runnable windowChanged;
  private final List<Runnable> actions = new ArrayList<>();
  private final List<Runnable> stale = new ArrayList<>();
  private final List<Runnable> ended = new ArrayList<>();
  private @Nullable Proposal proposal;
  private boolean closed;

  /// @param solves the solve results open for review, which count as an open review
  /// @param windowChanged tells the window that what its commands can do may have changed
  OpenReview(SolveReviews solves, Runnable windowChanged) {
    this.solves = solves;
    this.windowChanged = windowChanged;
  }

  /// The site's proposal, or null while it is being opened or when the site has none.
  @Nullable Proposal proposal() {
    return proposal;
  }

  /// The site's proposal has been opened, or could not be (null).
  void opened(@Nullable Proposal opened) {
    proposal = opened;
  }

  /// Whether a solve or the proposal is open for review.
  boolean isOpen() {
    return solves.open() || proposal != null && proposal.isOpen();
  }

  /// Whether the window has closed, after which no answer changes Review.
  boolean closed() {
    return closed;
  }

  /// The window closed. Set before anything else is taken down, so every late answer sees it.
  void close() {
    closed = true;
  }

  /// Adds what brings a part of Review's commands up to date. Listeners run in the order added.
  void onActionsChanged(Runnable listener) {
    actions.add(Objects.requireNonNull(listener));
  }

  /// Brings Review's commands, the agent's notice and the solve view's Undo up to date.
  void refreshActions() {
    for (var listener : actions) listener.run();
  }

  /// Tells the window that what the commands can do may have changed.
  void changed() {
    windowChanged.run();
  }

  /// Adds what takes the review down when it ends.
  void onEnd(Runnable listener) {
    ended.add(Objects.requireNonNull(listener));
  }

  /// The open review ended because a new run replaced it, its result was rejected or an accepted
  /// solve was published: the pane, the 3D view and the findings stop showing it.
  void end() {
    for (var listener : ended) listener.run();
  }

  /// Adds what reads the open review again when it may be out of date.
  void onStale(Runnable listener) {
    stale.add(Objects.requireNonNull(listener));
  }

  /// The files under review may have changed, so what Review shows of them is read again soon.
  void stale() {
    for (var listener : stale) listener.run();
  }
}
