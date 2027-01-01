package org.assemblyengine.studio.workspace;

import static java.util.Objects.requireNonNull;

import com.formdev.flatlaf.util.UIScale;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.KeyEventDispatcher;
import java.awt.KeyboardFocusManager;
import java.awt.event.KeyEvent;
import java.util.HashSet;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;
import javax.swing.JComponent;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.CommandPalette;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.StudioLayers;
import org.jspecify.annotations.Nullable;

/// The workspace with room over it for what a solve will run, shown before the solve runs. Enter
/// starts it and Esc closes it without running.
///
/// It is not a modal question: a solve writes only under `.ae/jobs` until its result is accepted,
/// so the rest of the window stays in reach and a preference starts solves without it. One solve
/// waits here at a time.
final class SolvePreview extends StudioLayers {
  /// Keys that change what another key means. Pressed alone they are not typing, and a shortcut
  /// that asks for a solve starts with one of them.
  private static final Set<Integer> MODIFIERS =
      Set.of(
          KeyEvent.VK_SHIFT,
          KeyEvent.VK_CONTROL,
          KeyEvent.VK_ALT,
          KeyEvent.VK_META,
          KeyEvent.VK_ALT_GRAPH,
          KeyEvent.VK_CAPS_LOCK);

  /// The keys that press what has the keyboard on the card.
  private static final Set<Integer> ANSWERS = Set.of(KeyEvent.VK_ENTER, KeyEvent.VK_SPACE);

  private final JComponent workspace;
  private final BooleanSupplier skipped;
  private final Function<Runnable, Runnable> watch;
  private final Runnable changed;
  private final SolvePreviewCard card = new SolvePreviewCard(this::start, this::cancel);
  private @Nullable Question question;
  private final KeyboardFocusManager keyboard =
      KeyboardFocusManager.getCurrentKeyboardFocusManager();
  private long keysPressed;
  private final Set<Integer> down = new HashSet<>();
  // Down since before the card was offered the keys, so their repeats are not answers to it.
  private final Set<Integer> heldOver = new HashSet<>();
  private BooleanSupplier typedBefore = () -> false;
  private @Nullable Component returnFocus;
  private final KeyEventDispatcher watchKeys = this::watchKey;

  private record Question(
      Supplier<SolveContent> read, Runnable start, Runnable cancel, Runnable unwatch) {}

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
    keyboard.addKeyEventDispatcher(watchKeys);
    add(workspace, DEFAULT_LAYER);
    add(card, PALETTE_LAYER);
  }

  /// Says, when asked later, whether a key has been pressed since now. A module's preview opens
  /// only once the engine has answered, and somebody who typed on in the meantime must keep the
  /// keys: taking them would lose what they type next and let their Enter start the solve. A count
  /// of key presses is enough to tell, whatever they were typed into.
  BooleanSupplier typing() {
    long before = keysPressed;
    var earlier = typedBefore;
    return () -> keysPressed != before || earlier.getAsBoolean();
  }

  /// Runs what carries out a request made a while ago, so that a solve it asks for also counts the
  /// keys pressed since that request.
  ///
  /// @param typed what [#typing] returned when the request was made
  void carryOut(BooleanSupplier typed, Runnable request) {
    var outer = typedBefore;
    typedBefore = typed;
    try {
      request.run();
    } finally {
      typedBefore = outer;
    }
  }

  /// Counts key presses, and keeps from the card the repeats of a key that was already down.
  private boolean watchKey(KeyEvent event) {
    int key = event.getKeyCode();
    if (event.getID() == KeyEvent.KEY_RELEASED) {
      down.remove(key);
      heldOver.remove(key);
    }
    if (event.getID() != KeyEvent.KEY_PRESSED) return false;
    if (!MODIFIERS.contains(key)) keysPressed++;
    if (ANSWERS.contains(key)) down.add(key);
    return heldOver.contains(key)
        && (onCard(event.getComponent()) || onCard(keyboard.getFocusOwner()));
  }

  private boolean onCard(@Nullable Component component) {
    return component != null && SwingUtilities.isDescendingFrom(component, card);
  }

  /// Shows what a solve asked for just now will run and waits for the builder.
  @Nullable Runnable ask(Supplier<SolveContent> read, Runnable start, Runnable cancel) {
    return ask(read, start, cancel, typing());
  }

  /// Shows what a solve will run and waits for the builder.
  ///
  /// @param read what to show, read again when the engine or the window changes
  /// @param typed whether a key was pressed since the solve was asked for, which leaves the
  ///   keyboard where it is
  /// @return what takes the preview down again, for a solve that ends before the builder answers,
  ///   or null when solves start at once, which leaves the caller to start it
  @Nullable Runnable ask(
      Supplier<SolveContent> read, Runnable start, Runnable cancel, BooleanSupplier typed) {
    if (skipped.getAsBoolean()) return null;
    if (question != null) throw new IllegalStateException("A solve already waits to start.");
    returnFocus = focusedOutsideCard();
    var unwatch = watch.apply(() -> SwingUtilities.invokeLater(this::refresh));
    var asked = new Question(read, start, cancel, unwatch);
    question = asked;
    card.ask(read.get());
    card.setVisible(true);
    revalidate();
    repaint();
    heldOver.clear();
    offerKeys(typed);
    changed.run();
    return () -> {
      if (question == asked) close();
    };
  }

  /// Whether a solve waits here for the builder.
  boolean waiting() {
    return question != null;
  }

  /// Gives the waiting card the keys, for a builder who asks for a solve while it waits.
  ///
  /// @param typed whether a key was pressed since that solve was asked for, which leaves the
  ///   keyboard where it is
  void takeKeys(BooleanSupplier typed) {
    if (question == null) return;
    var from = focusedOutsideCard();
    if (from != null) returnFocus = from;
    offerKeys(typed);
  }

  private void offerKeys(BooleanSupplier typed) {
    heldOver.addAll(down);
    SwingUtilities.invokeLater(() -> {
      if (!typed.getAsBoolean()) card.takeFocus();
    });
  }

  /// Where the keys are if the card does not have them. Asked from the command palette, that is
  /// where they were before it opened.
  private @Nullable Component focusedOutsideCard() {
    var focused = CommandPalette.focusBeforePalette(keyboard.getFocusOwner());
    return onCard(focused) ? null : focused;
  }

  /// Reads the waiting solve again.
  void refresh() {
    if (question == null) return;
    var content = question.read().get();
    if (content.equals(card.content())) return;
    if (!content.sameRunAs(requireNonNull(card.content())) && card.cancelPendingStart()) {
      confirmChange(content);
      return;
    }
    card.show(content);
    revalidate();
    repaint();
  }

  /// Takes the preview down when the window closes, without starting or cancelling anything.
  void dispose() {
    keyboard.removeKeyEventDispatcher(watchKeys);
    if (question == null) return;
    question.unwatch().run();
    question = null;
    card.setVisible(false);
  }

  private void start() {
    var asked = question;
    if (asked == null) return;
    // Show the very answer that needs another confirmation, even if the engine changes again.
    var content = asked.read().get();
    if (!content.sameRunAs(requireNonNull(card.content()))) {
      confirmChange(content);
      return;
    }
    if (content.unavailable() != null) return;
    close();
    asked.start().run();
  }

  private void confirmChange(SolveContent content) {
    // A repeat of the key that brought up the new preview cannot confirm it.
    heldOver.addAll(down);
    card.confirmChange(content);
    revalidate();
    repaint();
  }

  /// Takes the waiting solve down without starting it.
  void cancel() {
    var asked = question;
    if (asked == null) return;
    close();
    asked.cancel().run();
  }

  private void close() {
    // Every caller has seen that a question waits.
    var asked = requireNonNull(question);
    question = null;
    asked.unwatch().run();
    // A command palette opened from the card gives the keys back to it, which is about to go.
    var focused = CommandPalette.focusBeforePalette(keyboard.getFocusOwner());
    boolean held = focused == null || onCard(focused);
    card.setVisible(false);
    if (held && returnFocus != null) returnFocus.requestFocusInWindow();
    returnFocus = null;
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
