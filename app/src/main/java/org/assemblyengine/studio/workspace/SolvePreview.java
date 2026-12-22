package org.assemblyengine.studio.workspace;

import com.formdev.flatlaf.util.UIScale;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.KeyEventDispatcher;
import java.awt.KeyboardFocusManager;
import java.awt.event.KeyEvent;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;
import javax.swing.JComponent;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.CommandPalette;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.StudioLayers;

/// The workspace with room over it for what a solve will run, shown before the solve runs. Enter
/// starts it and Esc closes it without running.
///
/// It is not a modal question: a solve writes only under `.ae/jobs` until its result is accepted,
/// so the rest of the window stays in reach and a preference starts solves without it. One solve
/// waits here at a time.
final class SolvePreview extends StudioLayers {
  private final JComponent workspace;
  private final BooleanSupplier skipped;
  private final Function<Runnable, Runnable> watch;
  private final Runnable changed;
  private final SolvePreviewCard card = new SolvePreviewCard(this::start, this::cancel);
  private Question question;
  private final KeyboardFocusManager keyboard =
      KeyboardFocusManager.getCurrentKeyboardFocusManager();
  private long keysPressed;
  private final KeyEventDispatcher countKeys =
      event -> {
        if (event.getID() == KeyEvent.KEY_PRESSED) keysPressed++;
        return false;
      };

  private record Question(
      Supplier<SolveContent> read,
      Runnable start,
      Runnable cancel,
      Runnable unwatch,
      Component returnFocus) {}

  /// @param workspace what the preview stands over
  /// @param skipped whether the builder has turned the preview off
  /// @param watch registers a listener for engine changes and returns what removes it
  /// @param changed told when a solve starts or stops waiting here
  SolvePreview(
      JComponent workspace,
      BooleanSupplier skipped,
      Function<Runnable, Runnable> watch,
      Runnable changed) {
    this.workspace = workspace;
    this.skipped = skipped;
    this.watch = watch;
    this.changed = changed;
    card.setVisible(false);
    keyboard.addKeyEventDispatcher(countKeys);
    add(workspace, DEFAULT_LAYER);
    add(card, PALETTE_LAYER);
  }

  /// Says, when asked later, whether a key has been pressed since now. A module's preview opens
  /// only once the engine has answered, and somebody who typed on in the meantime must keep the
  /// keys: taking them would lose what they type next and let their Enter start the solve. A count
  /// of key presses is enough to tell, whatever they were typed into.
  BooleanSupplier typing() {
    long before = keysPressed;
    return () -> keysPressed != before;
  }

  /// Shows what a solve asked for just now will run and waits for the builder.
  Runnable ask(Supplier<SolveContent> read, Runnable start, Runnable cancel) {
    return ask(read, start, cancel, typing());
  }

  /// Shows what a solve will run and waits for the builder.
  ///
  /// @param read what to show, read again when the engine or the window changes
  /// @param typed whether a key was pressed since the solve was asked for, which leaves the
  ///   keyboard where it is
  /// @return what takes the preview down again, for a solve that ends before the builder answers,
  ///   or null when solves start at once, which leaves the caller to start it
  Runnable ask(
      Supplier<SolveContent> read, Runnable start, Runnable cancel, BooleanSupplier typed) {
    if (skipped.getAsBoolean()) return null;
    if (question != null) throw new IllegalStateException("A solve already waits to start.");
    // Asked from the command palette, the keys go back to where they were before it opened.
    var focused =
        CommandPalette.focusBeforePalette(
            KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner());
    var unwatch = watch.apply(() -> SwingUtilities.invokeLater(this::refresh));
    var asked = new Question(read, start, cancel, unwatch, focused);
    question = asked;
    card.ask(read.get());
    card.setVisible(true);
    revalidate();
    repaint();
    SwingUtilities.invokeLater(() -> {
      if (!typed.getAsBoolean()) card.takeFocus();
    });
    changed.run();
    return () -> {
      if (question == asked) close();
    };
  }

  /// Whether a solve waits here for the builder.
  boolean waiting() {
    return question != null;
  }

  /// Reads the waiting solve again.
  void refresh() {
    if (question == null) return;
    var content = question.read().get();
    if (content.equals(card.content())) return;
    card.show(content);
    revalidate();
    repaint();
  }

  /// Takes the preview down when the window closes, without starting or cancelling anything.
  void dispose() {
    keyboard.removeKeyEventDispatcher(countKeys);
    if (question == null) return;
    question.unwatch().run();
    question = null;
    card.setVisible(false);
  }

  private void start() {
    var asked = question;
    if (asked == null) return;
    // What runs is what was shown: a change the builder has not seen is shown first.
    var content = asked.read().get();
    if (!content.equals(card.content()) || content.unavailable() != null) {
      refresh();
      return;
    }
    close();
    asked.start().run();
  }

  private void cancel() {
    var asked = question;
    if (asked == null) return;
    close();
    asked.cancel().run();
  }

  private void close() {
    var asked = question;
    question = null;
    asked.unwatch().run();
    var focused = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
    boolean held = focused == null || SwingUtilities.isDescendingFrom(focused, card);
    card.setVisible(false);
    if (held && asked.returnFocus() != null) asked.returnFocus().requestFocusInWindow();
    revalidate();
    repaint();
    changed.run();
  }

  @Override
  public void doLayout() {
    workspace.setBounds(0, 0, getWidth(), getHeight());
    if (!card.isVisible()) return;
    int margin = UIScale.scale(StudioTheme.px("space-16"));
    int width =
        Math.max(
            0,
            Math.min(UIScale.scale(DialogScaffold.Width.WIDE.pixels()), getWidth() - 2 * margin));
    int height = Math.max(0, Math.min(card.heightAt(width), getHeight() - 2 * margin));
    card.setBounds((getWidth() - width) / 2, margin, width, height);
    card.validate();
  }

  @Override
  public Dimension getPreferredSize() {
    return workspace.getPreferredSize();
  }

  @Override
  public Dimension getMinimumSize() {
    return workspace.getMinimumSize();
  }
}
