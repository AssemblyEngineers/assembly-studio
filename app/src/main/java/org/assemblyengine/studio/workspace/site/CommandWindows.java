package org.assemblyengine.studio.workspace.site;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import javax.swing.JDialog;
import org.jspecify.annotations.Nullable;

/// The single-instance windows a site opens for a command, such as Servers, Recovery and the
/// formatting checks.
///
/// Each kind of window is open at most once: asking again brings it forward. The site closes them
/// all, each once, with what runs in them, and none opens after that, so a late request cannot
/// leave a window behind for a site that has gone.
public final class CommandWindows {
  private final List<Slot<?>> slots = new ArrayList<>();
  private boolean closed;

  /// One kind of window.
  public final class Slot<W> {
    private final Predicate<W> open;
    private final Consumer<W> front;
    private final Consumer<W> close;
    private @Nullable W window;

    private Slot(Predicate<W> open, Consumer<W> front, Consumer<W> close) {
      this.open = open;
      this.front = front;
      this.close = close;
    }

    /// Brings the open window forward, or opens one.
    ///
    /// @param opener makes the window, or returns null when the builder cancelled its opening
    /// @param opened runs once for a window `opener` made
    /// @return the window, or null when none is open
    public @Nullable W show(Supplier<@Nullable W> opener, Consumer<W> opened) {
      if (closed) return null;
      if (window != null && open.test(window)) {
        front.accept(window);
        return window;
      }
      window = opener.get();
      if (window != null) opened.accept(window);
      return window;
    }

    /// The window last opened, which may since have been closed by the builder, or null.
    public @Nullable W window() {
      return window;
    }

    private void close() {
      if (window == null) return;
      var closing = window;
      window = null;
      close.accept(closing);
    }
  }

  /// Adds a kind of window. Closing runs in the order kinds were added.
  <W> Slot<W> slot(Predicate<W> open, Consumer<W> front, Consumer<W> close) {
    var slot = new Slot<>(open, front, close);
    slots.add(slot);
    return slot;
  }

  /// A dialog whose content is closed before the dialog is disposed, so whatever it runs stops.
  public Slot<JDialog> dialog(Consumer<JDialog> closeContent) {
    return slot(
        JDialog::isDisplayable,
        JDialog::toFront,
        dialog -> {
          closeContent.accept(dialog);
          dialog.dispose();
        });
  }

  /// Closes every open window once. Later calls, and later requests to open one, do nothing.
  public void close() {
    if (closed) return;
    closed = true;
    for (var slot : slots) slot.close();
  }
}
