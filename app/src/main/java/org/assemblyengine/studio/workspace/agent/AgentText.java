package org.assemblyengine.studio.workspace.agent;

import java.util.Objects;
import java.util.function.Consumer;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import javax.swing.text.BadLocationException;
import javax.swing.text.PlainDocument;
import org.assemblyengine.studio.ui.Html;
import org.jspecify.annotations.Nullable;

/// Keeps streamed text independent of Swing's document and view lifecycle. Owned by the EDT.
final class AgentText implements AutoCloseable {
  private final JTextArea area;
  private final Consumer<RuntimeException> failed;
  private final Runnable changed;
  private StringBuilder text;
  private int renderedLength;
  private boolean replace;
  private boolean dirty;
  private boolean queued;
  private boolean recoveryPending;
  private boolean rendering;
  private boolean closed;
  private long ticket;
  private int limit = Integer.MAX_VALUE;
  private long cut;
  private @Nullable String cutNote;

  AgentText(JTextArea area, Consumer<RuntimeException> failed, Runnable changed) {
    requireEdt();
    this.area = Objects.requireNonNull(area);
    this.failed = Objects.requireNonNull(failed);
    this.changed = Objects.requireNonNull(changed);
    text = new StringBuilder(area.getText());
    renderedLength = text.length();
  }

  /// An agent's words, in code mode, for a tooltip. A tooltip is a component Swing makes of its
  /// own, so the `html.disable` of the label it is for does not reach it, and a tip that starts
  /// with the HTML marker would be read as markup. Such a tip is escaped, so it shows as it was
  /// written.
  static String tip(String shown) {
    return Html.literal(shown);
  }

  void setText(String value) {
    requireEdt();
    if (closed) return;
    text = new StringBuilder(Objects.requireNonNull(value));
    cut = 0;
    cutNote = null;
    replace = true;
    dirty = true;
    schedule(false);
  }

  void append(String value) {
    requireEdt();
    if (closed) return;
    Objects.requireNonNull(value);
    if (value.isEmpty()) return;
    text.append(value);
    if (text.length() > limit) cutStart();
    dirty = true;
    schedule(false);
  }

  /// Keeps the text within `limit` characters from now on. When it grows past that, its older half
  /// is cut from the start and a first line counts what was cut, so a text that is added to without
  /// end takes bounded room and is cut seldom.
  void limit(int limit) {
    this.limit = limit;
  }

  private void cutStart() {
    int from = text.length() - limit / 2;
    // At the start of a line where one is near, and never inside a character of two parts.
    int line = text.indexOf("\n", from);
    if (line >= 0 && line - from < 1_000) from = line + 1;
    if (from < text.length() && Character.isLowSurrogate(text.charAt(from))) from++;
    int had = cutNote == null ? 0 : cutNote.length();
    cut += from - had;
    cutNote = String.format("… %,d earlier characters are not kept.", cut) + "\n";
    text = new StringBuilder(cutNote).append(text, from, text.length());
    replace = true;
  }

  /// Only callers outside document notifications may explicitly drain pending presentation.
  void flush() {
    requireEdt();
    if (closed || rendering || recoveryPending || !dirty) return;
    invalidateQueued();
    render(false);
  }

  @Override
  public void close() {
    requireEdt();
    closed = true;
    invalidateQueued();
    // Nothing reads it once closed; an empty one lets the long one go.
    text = new StringBuilder();
    dirty = false;
    replace = false;
    renderedLength = 0;
  }

  private void schedule(boolean recovery) {
    recoveryPending |= recovery;
    if (queued) return;
    queued = true;
    long scheduled = ++ticket;
    SwingUtilities.invokeLater(() -> {
      requireEdt();
      if (closed || !queued || scheduled != ticket) return;
      boolean recover = recoveryPending;
      queued = false;
      recoveryPending = false;
      render(recover);
    });
  }

  private void render(boolean recovery) {
    requireEdt();
    if (closed || !dirty) return;
    rendering = true;
    int length = text.length();
    boolean full = replace;
    dirty = false;
    replace = false;
    try {
      if (recovery) {
        // Populate before attaching so the damaged view cannot interrupt rebuilding the text.
        var document = new PlainDocument();
        document.insertString(0, text.toString(), null);
        area.setDocument(document);
      } else if (full) {
        area.setText(text.toString());
      } else {
        area.getDocument()
            .insertString(renderedLength, text.substring(renderedLength, length), null);
      }
      if (closed) return;
      area.setCaretPosition(length);
      if (closed) return;
      renderedLength = length;
    } catch (RuntimeException | BadLocationException exception) {
      if (closed) return;
      dirty = true;
      replace = true;
      invalidateQueued();
      // One fresh-document attempt per failed render, never an endless EDT recovery loop.
      if (!recovery) schedule(true);
      report(
          exception instanceof RuntimeException runtime
              ? runtime
              : new IllegalStateException("Cannot present agent text", exception));
      return;
    } finally {
      rendering = false;
    }
    if (!closed) {
      try {
        changed.run();
      } catch (RuntimeException exception) {
        report(exception);
      }
    }
  }

  private void report(RuntimeException exception) {
    try {
      failed.accept(exception);
    } catch (RuntimeException ignored) {
      // A failed observer must not prevent deferred view recovery or reach the agent lifecycle.
    }
  }

  private void invalidateQueued() {
    queued = false;
    recoveryPending = false;
    ticket++;
  }

  private static void requireEdt() {
    if (!SwingUtilities.isEventDispatchThread()) {
      throw new IllegalStateException("Agent text belongs to the EDT");
    }
  }
}
