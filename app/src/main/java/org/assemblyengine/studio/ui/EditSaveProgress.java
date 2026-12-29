package org.assemblyengine.studio.ui;

import org.jspecify.annotations.Nullable;

/// Feedback for one design edit; it is safe to stop only before the writer takes over.
public enum EditSaveProgress {
  PREPARING(null, true, false),
  WAITING("Saving…", true, false),
  SLOW_ENGINE("Still saving: the engine is busy.", true, true),
  WRITING("Saving…", false, false),
  SLOW_WRITER("Still saving…", false, false),
  DONE(null, false, false);

  private final @Nullable String message;
  private final boolean awaitingPrint;
  private final boolean showCancel;

  EditSaveProgress(@Nullable String message, boolean awaitingPrint, boolean showCancel) {
    this.message = message;
    this.awaitingPrint = awaitingPrint;
    this.showCancel = showCancel;
  }

  public @Nullable String message() {
    return message;
  }

  public boolean awaitingPrint() {
    return awaitingPrint;
  }

  public boolean showCancel() {
    return showCancel;
  }
}
