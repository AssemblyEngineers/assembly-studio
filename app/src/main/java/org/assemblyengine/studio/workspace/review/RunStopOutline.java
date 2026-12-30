package org.assemblyengine.studio.workspace.review;

import java.util.Objects;
import java.util.function.Function;
import java.util.function.Supplier;
import javax.swing.Timer;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.serve.Span;
import org.jspecify.annotations.Nullable;

/// The outline of where a run stopped, which stays only while what produced the stop is unchanged.
/// It looks for a change while an outline is up, so no event has to remember to take it away.
final class RunStopOutline {
  private static final int LOOK_MILLIS = 100;

  private final Function<Span, Registration> view;
  private final Supplier<Object> state;
  private final Timer looks = new Timer(LOOK_MILLIS, event -> look());
  private @Nullable Registration shown;
  private @Nullable Object asShown;

  /// @param view outlines a place until the returned handle closes
  /// @param state equal for as long as a stop found earlier still holds
  RunStopOutline(Function<Span, Registration> view, Supplier<Object> state) {
    this.view = view;
    this.state = state;
  }

  void show(Span span) {
    remove();
    shown = view.apply(span);
    asShown = state.get();
    looks.start();
  }

  void remove() {
    looks.stop();
    if (shown != null) shown.close();
    shown = null;
  }

  private void look() {
    if (!Objects.equals(asShown, state.get())) remove();
  }
}
