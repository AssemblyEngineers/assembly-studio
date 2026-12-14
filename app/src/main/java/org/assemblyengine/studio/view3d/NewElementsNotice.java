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
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;

/// The overlay stays near the work even when the camera is far from the new elements.
final class NewElementsNotice extends StudioPanel {
  private final JLabel text = Ui.small("", "text-primary");
  private final JButton show =
      Buttons.secondary(View3dPane.SHOW_NEW_ELEMENTS, Buttons.Height.COMPACT);
  private final JButton dismiss =
      Buttons.quiet(Icons.get("close"), "Dismiss the new elements notice", Buttons.Height.COMPACT);
  private Boolean stacked;

  NewElementsNotice(Runnable showElements, Runnable dismissNotice) {
    super(new BorderLayout(StudioTheme.px("space-12"), 0));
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

  String visibleText() {
    return isVisible() ? text.getText() : null;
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
