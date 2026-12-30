package org.assemblyengine.studio.workspace.editor;

import java.awt.BorderLayout;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import javax.swing.JComponent;
import javax.swing.JPanel;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.ui.Banner;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.FocusReturn;
import org.assemblyengine.studio.ui.StudioPanel;
import org.jspecify.annotations.Nullable;

/// The warning above the tabs after a block move stopped partway.
///
/// A move that stopped partway leaves the two files in a state the builder must act on, so its
/// words stay above the tabs, whichever tab is selected, until a later move moves the block or the
/// builder dismisses them.
final class MoveNotice {
  static final String DISMISS = "file.dismiss-move-notice";

  private final Supplier<@Nullable ActionContext> actions;
  private final JPanel slot = new StudioPanel(new BorderLayout());
  private @Nullable String message;

  /// @param actions gives the window's actions once they are bound, or null before
  MoveNotice(Supplier<@Nullable ActionContext> actions) {
    this.actions = actions;
    slot.setOpaque(false);
    FocusReturn.install(slot);
  }

  /// The slot the warning appears in, empty while there is none.
  JComponent component() {
    return slot;
  }

  /// The words of the last block move that stopped partway, while they are shown.
  Optional<String> message() {
    return Optional.ofNullable(message);
  }

  /// Says that a block move stopped partway, in the words its outcome gives.
  void stopped(String words) {
    show(Objects.requireNonNull(words));
  }

  void dismiss() {
    show(null);
  }

  private void show(@Nullable String next) {
    if (Objects.equals(message, next)) return;
    message = next;
    slot.removeAll();
    if (next != null) {
      var dismiss = Buttons.secondary("Dismiss", Buttons.Height.COMPACT);
      dismiss.getAccessibleContext().setAccessibleName(Actions.get(DISMISS).name());
      dismiss.putClientProperty("studio.actionId", DISMISS);
      // The command owns the dismissal once actions are bound, so keys and the button agree.
      dismiss.addActionListener(event -> {
        var context = actions.get();
        if (context != null) MenuBars.dispatch(context, DISMISS);
        else dismiss();
      });
      var banner =
          new Banner(
              Banner.Kind.WARN, "The block move stopped partway.", next, null, null, dismiss);
      banner.setName("editorMoveStopped");
      slot.add(banner, BorderLayout.CENTER);
    }
    slot.revalidate();
    slot.repaint();
  }
}
