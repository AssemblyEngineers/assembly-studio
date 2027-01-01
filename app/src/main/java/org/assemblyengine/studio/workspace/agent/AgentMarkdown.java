package org.assemblyengine.studio.workspace.agent;

import java.util.Objects;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import org.assemblyengine.studio.agent.AgentReply;
import org.assemblyengine.studio.agent.AgentSaid;
import org.assemblyengine.studio.diagnostics.TraceOnly;
import org.assemblyengine.studio.ui.Markdown;
import org.assemblyengine.studio.ui.MarkdownPane;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/// A reply that arrives in parts, laid out as Markdown. Owned by the EDT.
///
/// The whole reply is read again when it is laid out, since a later part can change what an earlier
/// one means: the fence that closes a code block, or the second asterisk of a bold word. The agent
/// decides how many parts there are and how long the reply gets, so the work is bounded three ways
/// and the window stays the builder's to use, permission requests included:
///
/// - Parts that arrive together are laid out once. After a layout the next one waits at least
///   [#SHARE] times as long as that one took, so laying out never has more than a fraction of the
///   event thread however fast the parts come.
/// - A reply longer than [Markdown#LIMIT] is shown as plain text, and from then on only what is new
///   is added to what is shown.
/// - Replies beyond [org.assemblyengine.studio.agent.AgentLimits#REPLY] show a truncation notice.
///
/// A reply is never lost to a failure here: whatever goes wrong laying it out as Markdown, it is
/// shown as the plain text it is.
final class AgentMarkdown implements AutoCloseable {
  static final String CUT = "\n\nThis reply is longer than Studio shows.";

  /// How many times the length of the last layout the next one waits.
  private static final int SHARE = 4;

  static final int LEAST_WAIT_MS = 40;

  private static final Logger LOG = LoggerFactory.getLogger(AgentMarkdown.class);

  private final MarkdownPane pane;
  private final Consumer<String> markdown;
  private final Consumer<RuntimeException> failed;
  private final Runnable changed;
  // The reply is made safe to show as a whole, since a hidden character can be split over parts.
  private final AgentReply text = new AgentReply();
  // What the pane shows, when it shows plain text: a longer reply that starts with it is added to.
  private String shown = "";
  private boolean plain;
  private boolean dirty;
  private boolean queued;
  private boolean closed;
  private long notBefore = System.nanoTime();
  private @Nullable Timer waiting;

  AgentMarkdown(MarkdownPane pane, Consumer<RuntimeException> failed, Runnable changed) {
    this(pane, pane::setMarkdown, failed, changed);
  }

  /// @param markdown what lays a reply out as Markdown, which a test replaces with one that fails
  AgentMarkdown(
      MarkdownPane pane,
      Consumer<String> markdown,
      Consumer<RuntimeException> failed,
      Runnable changed) {
    this.markdown = Objects.requireNonNull(markdown);
    this.pane = Objects.requireNonNull(pane);
    this.failed = Objects.requireNonNull(failed);
    this.changed = Objects.requireNonNull(changed);
  }

  /// The timer's wait for a time that is this many nanoseconds off. Rounded up: a wait cut short to
  /// a whole millisecond would lay out before it is due.
  static long wholeMillis(long nanos) {
    return nanos <= 0 ? 0 : (nanos + 999_999) / 1_000_000;
  }

  void append(AgentSaid chunk) {
    if (closed) return;
    text.add(chunk);
    dirty = true;
    if (queued) return;
    queued = true;
    long wait = wholeMillis(notBefore - System.nanoTime());
    if (wait <= 0) SwingUtilities.invokeLater(this::due);
    else {
      waiting = new Timer((int) Math.min(wait, Integer.MAX_VALUE), event -> due());
      waiting.setRepeats(false);
      waiting.start();
    }
  }

  private void due() {
    queued = false;
    waiting = null;
    render();
  }

  /// Lays out what has arrived now, for a caller that is about to add the next row or has seen the
  /// turn end.
  void flush() {
    if (waiting != null) waiting.stop();
    waiting = null;
    queued = false;
    render();
  }

  private void render() {
    if (closed || !dirty) return;
    dirty = false;
    long began = System.nanoTime();
    try {
      show();
      changed.run();
      // The layout is part of the work, and a pane lays out when it is next asked its size.
      pane.getPreferredSize();
    } catch (RuntimeException failure) {
      // The session goes on, and the complete transcript still has the reply as it was written.
      failed.accept(failure);
    } finally {
      long took = System.nanoTime() - began;
      notBefore = System.nanoTime() + Math.max(LEAST_WAIT_MS * 1_000_000L, SHARE * took);
    }
  }

  private void show() {
    var said = text.prose();
    if (text.isCut())
      said += CUT + String.format(" %,d more characters were sent and are not shown.", text.more());
    if (!plain && said.length() <= Markdown.LIMIT) {
      try {
        markdown.accept(said);
        return;
      } catch (RuntimeException | Error unreadable) {
        // Whatever this reply did to the reader, an overflowed stack included, it is still shown,
        // as the text it is. The rest of it is shown the same way, so the reader is not tried on
        // it again for every part. Nothing is wrong with the session, so the builder is not told.
        LOG.warn("A reply is shown as plain text", TraceOnly.of(unreadable));
      }
    }
    if (plain && said.startsWith(shown)) pane.appendPlain(said.substring(shown.length()));
    else pane.setPlain(said);
    plain = true;
    shown = said;
  }

  @Override
  public void close() {
    closed = true;
    if (waiting != null) waiting.stop();
    waiting = null;
  }
}
