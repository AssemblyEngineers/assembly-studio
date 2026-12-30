package org.assemblyengine.studio.workspace.editor;

import java.util.Objects;
import org.assemblyengine.studio.workspace.editor.EditorPanel.Tab;
import org.jspecify.annotations.Nullable;

/// Whether one editor is busy, waits to close or has closed, and the signal that something a
/// command's availability depends on changed. Every extracted part of the editor reads this state
/// here rather than asking the panel. All of it is read and written on the event thread.
///
/// A close requested while a format holds the site's tabs waits: the format read the tabs it
/// captured and adopts its output into them, so they must outlive it. [#finishPendingClose] runs
/// the close once the format lets go.
final class EditorGate {
  private final SessionOperations operations;
  private final EditorNavigation navigation;
  private final EditorComparison comparison;
  private final Runnable closeNow;
  private boolean busy;
  private boolean closeRequested;
  private boolean closed;
  private Runnable changed = () -> {};

  /// @param closeNow closes the editor at once; called at most through [#close] and
  ///   [#finishPendingClose], never during construction
  EditorGate(
      SessionOperations operations,
      EditorNavigation navigation,
      EditorComparison comparison,
      Runnable closeNow) {
    this.operations = Objects.requireNonNull(operations);
    this.navigation = Objects.requireNonNull(navigation);
    this.comparison = Objects.requireNonNull(comparison);
    this.closeNow = Objects.requireNonNull(closeNow);
  }

  /// Whether a file operation, a format or a file being opened keeps the builder from typing.
  boolean busy() {
    return operations.formatLocked() || busy || navigation.opening();
  }

  /// Whether the editor is closed, busy or formatting, so no file operation may start. Opening a
  /// file does not block one.
  boolean fileOperationBlocked() {
    return closed || busy || operations.formatLocked();
  }

  /// Holds or releases the editor for a file operation.
  void setBusy(boolean value) {
    busy = value;
  }

  /// Whether the editor has closed.
  boolean closed() {
    return closed;
  }

  /// Whether the editor has closed or waits to close once formatting finishes.
  boolean closing() {
    return closed || closeRequested;
  }

  /// Whether a close waits for formatting to finish.
  boolean closeRequested() {
    return closeRequested;
  }

  /// Closes the editor now, or once formatting finishes when a format holds the site.
  void close() {
    if (closed || closeRequested) return;
    if (operations.formatLocked()) {
      closeRequested = true;
      return;
    }
    closeNow.run();
  }

  /// Marks the editor closed, and says whether it was open until now.
  boolean markClosed() {
    if (closed) return false;
    closed = true;
    return true;
  }

  /// Runs a close that waited for formatting.
  void finishPendingClose() {
    if (closeRequested) closeNow.run();
  }

  /// Whether the builder could type in `tab` now: the editor is open and idle, no comparison covers
  /// the source, and nothing made the tab read-only.
  boolean canEdit(@Nullable Tab tab) {
    return !closed
        && !comparison.comparing()
        && !busy()
        && tab != null
        && tab.editor.area().isEditable();
  }

  /// Gives a tab an operation made read-only back to the builder, unless the editor has closed or a
  /// format holds the site.
  void release(Tab tab) {
    tab.editor.area().setEditable(!closed && !operations.formatLocked());
  }

  /// Something a command's availability depends on changed.
  void changed() {
    changed.run();
  }

  /// Replaces the one listener told when something a command's availability depends on changed.
  void onChanged(Runnable listener) {
    changed = listener;
  }
}
