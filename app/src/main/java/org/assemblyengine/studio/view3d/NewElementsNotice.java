package org.assemblyengine.studio.view3d;

import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.KeyboardFocusManager;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.jspecify.annotations.Nullable;

/// The overlay stays near the work even when the camera is far from the new elements.
///
/// A pane that is opening or laying out may not be measurable yet, so while the view cannot tell
/// where the new elements are the notice asks again on a short timer, a bounded number of times.
/// Layout and scene changes also refresh it, and [#close] stops a pending ask.
final class NewElementsNotice extends StudioPanel {
  private static final int MAX_RECHECKS = 25;

  private final JLabel text = Ui.small("", "text-primary");
  private final JButton show =
      Buttons.secondary(View3dPane.SHOW_NEW_ELEMENTS, Buttons.Height.COMPACT);
  private final JButton dismiss =
      Buttons.quiet(Icons.get("close"), "Dismiss the new elements notice", Buttons.Height.COMPACT);
  private final Timer recheck;
  private int rechecks;
  private @Nullable Boolean stacked;

  /// @param recheck asks again where the new elements are, on the event thread
  NewElementsNotice(Runnable showElements, Runnable dismissNotice, Runnable recheck) {
    super(new BorderLayout(StudioTheme.px("space-12"), 0));
    this.recheck = new Timer(200, event -> recheck.run());
    this.recheck.setRepeats(false);
    setName("previewNewElementsNotice");
    getAccessibleContext().setAccessibleName("New elements");
    setOpaque(true);
    StudioTheme.bg(this, "surface-raised");
    setBorder(
        BorderFactory.createCompoundBorder(
            Ui.outline("border-strong", StudioTheme.px("stroke-hairline"), true),
            Ui.pad(
                StudioTheme.px("space-6"),
                StudioTheme.px("space-12"),
                StudioTheme.px("space-6"),
                StudioTheme.px("space-6"))));
    text.putClientProperty("html.disable", true);
    text.setName("previewNewElements");
    show.setName("previewShowNewElements");
    show.putClientProperty("studio.actionId", "view.show-new-elements");
    show.addActionListener(event -> showElements.run());
    dismiss.setName("previewDismissNewElements");
    dismiss.putClientProperty("studio.actionId", "view.dismiss-new-elements");
    dismiss.setToolTipText(Actions.get("view.dismiss-new-elements").name());
    dismiss.setFocusable(true);
    dismiss.addActionListener(event -> dismissNotice.run());
    arrange(false);
    getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
        .put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "dismissNewElements");
    getActionMap()
        .put(
            "dismissNewElements",
            new AbstractAction() {
              @Override
              public void actionPerformed(ActionEvent event) {
                dismiss.doClick(0);
              }
            });
    setVisible(false);
  }

  boolean display(String message, String button, JComponent focusTarget) {
    boolean visible = !message.isEmpty();
    if (visible == isVisible() && message.equals(text.getText()) && button.equals(show.getText()))
      return false;
    text.setText(message);
    show.setText(button);
    getAccessibleContext().setAccessibleDescription(message);
    var focus = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
    if (!visible && focus != null && SwingUtilities.isDescendingFrom(focus, this))
      // When a focused notice goes away, focus follows the view the builder was looking at.
      focusTarget.requestFocusInWindow();
    setVisible(visible);
    return true;
  }

  @Nullable String visibleText() {
    return isVisible() ? text.getText() : null;
  }

  /// Asks again soon while `awaitingProjection`, up to the bound; a measurable view resets it.
  void recheckWhile(boolean awaitingProjection) {
    if (!awaitingProjection) rechecks = 0;
    else if (rechecks++ < MAX_RECHECKS) recheck.restart();
  }

  void close() {
    recheck.stop();
  }

  /// Whether an ask is pending, for tests.
  boolean recheckPending() {
    return recheck.isRunning();
  }

  /// How long the next ask waits, for tests.
  void recheckDelay(int millis) {
    recheck.setInitialDelay(millis);
  }

  /// Why Show and Dismiss are unavailable, or null when they can run. A review's comparison uses
  /// its own frame, so the commands wait for the scene to return.
  @Nullable String unavailable(UnseenElements unseen, boolean reviewing) {
    if (unseen.notice().names().isEmpty() || !isVisible()) return View3dPane.NO_NEW_ELEMENTS;
    return reviewing ? View3dPane.NEW_ELEMENTS_AFTER_REVIEW : null;
  }

  /// Dismissal waits for the same conditions as Show, with a message of its own.
  @Nullable String dismissUnavailable(UnseenElements unseen, boolean reviewing) {
    var reason = unavailable(unseen, reviewing);
    return View3dPane.NEW_ELEMENTS_AFTER_REVIEW.equals(reason)
        ? View3dPane.DISMISS_AFTER_REVIEW
        : reason;
  }

  /// The name of Show by how many elements the notice names, so its button, the menu and the
  /// command palette say the same.
  static String showName(UnseenElements unseen) {
    return unseen.notice().names().size() == 1
        ? View3dPane.SHOW_NEW_ELEMENT
        : View3dPane.SHOW_NEW_ELEMENTS;
  }

  void place(int left, int canvasWidth, int gap, int y) {
    int room = Math.max(0, canvasWidth - left - 2 * gap);
    arrange(oneLineWidth() > room);
    doLayout();
    var size = getPreferredSize();
    int width = Math.min(size.width, room);
    int x = left + (canvasWidth - left - width) / 2;
    setBounds(x, y, width, size.height);
  }

  /// A narrow pane gives the sentence its own line so the words explaining why stay visible.
  private void arrange(boolean stack) {
    if (Boolean.valueOf(stack).equals(stacked)) return;
    stacked = stack;
    removeAll();
    int gap = StudioTheme.px("space-4");
    if (stack) {
      var line = new StudioPanel(new BorderLayout(StudioTheme.px("space-12"), 0));
      line.setOpaque(false);
      line.add(text, BorderLayout.CENTER);
      line.add(dismiss, BorderLayout.LINE_END);
      var actions = new StudioPanel(new FlowLayout(FlowLayout.LEADING, 0, 0));
      actions.setOpaque(false);
      actions.add(show);
      add(line, BorderLayout.CENTER);
      add(actions, BorderLayout.PAGE_END);
      ((BorderLayout) getLayout()).setVgap(gap);
    } else {
      add(text, BorderLayout.CENTER);
      add(Ui.row(gap, show, dismiss), BorderLayout.LINE_END);
      ((BorderLayout) getLayout()).setVgap(0);
    }
    revalidate();
  }

  private int oneLineWidth() {
    var insets = getInsets();
    return insets.left
        + text.getPreferredSize().width
        + StudioTheme.px("space-12")
        + show.getPreferredSize().width
        + StudioTheme.px("space-4")
        + dismiss.getPreferredSize().width
        + insets.right;
  }
}
