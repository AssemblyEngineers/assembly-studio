package org.assemblyengine.studio.workspace;

import com.formdev.flatlaf.util.UIScale;
import java.awt.BorderLayout;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.KeyboardFocusManager;
import java.awt.RenderingHints;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.geom.RoundRectangle2D;
import javax.swing.AbstractAction;
import javax.swing.AbstractButton;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.CommandBlock;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;

/// The surface of [SolvePreview]: what will be solved, the exact command and the two answers.
final class SolvePreviewCard extends StudioPanel {
  private final javax.swing.JLabel title = Ui.title("");
  private final Prose note = Prose.small("", "text-secondary");
  private final JPanel rows = new StudioPanel();
  private final CommandBlock command = new CommandBlock("solveCommand").whole();
  private final Prose reason = Prose.small("", "warning-text");
  private final JButton cancel = Buttons.secondary("Cancel");
  private final JButton solve = Buttons.primary("Solve");
  private SolveContent content;

  SolvePreviewCard(Runnable start, Runnable dismiss) {
    super(new BorderLayout(0, StudioTheme.px("space-12")));
    setName("solvePreview");
    setOpaque(false);
    int pad = StudioTheme.px("space-16");
    setBorder(Ui.pad(pad, pad, pad, pad));
    title.setName("solvePreviewTitle");
    note.setName("solvePreviewNote");
    reason.setName("solvePreviewReason");
    rows.setName("solvePreviewElements");
    rows.setOpaque(false);
    rows.setLayout(new BoxLayout(rows, BoxLayout.Y_AXIS));
    command.foldToggle().addActionListener(event -> relayout());
    command.area().getAccessibleContext().setAccessibleName("Exact command");
    cancel.setName("solvePreviewCancel");
    solve.setName("solvePreviewStart");
    cancel.addActionListener(event -> dismiss.run());
    solve.addActionListener(event -> start.run());

    add(Ui.column(StudioTheme.px("space-4"), title, note), BorderLayout.NORTH);
    var scroll = new JScrollPane(rows);
    scroll.setBorder(null);
    scroll.setOpaque(false);
    scroll.getViewport().setOpaque(false);
    add(scroll, BorderLayout.CENTER);
    add(footer(), BorderLayout.SOUTH);
    bindKeys();
    // A click on the surface stays on it instead of reaching the workspace behind.
    addMouseListener(new MouseAdapter() {});
  }

  private JComponent footer() {
    var buttons = new StudioPanel();
    buttons.setOpaque(false);
    buttons.setLayout(new BoxLayout(buttons, BoxLayout.X_AXIS));
    int near = StudioTheme.px("space-6");
    buttons.add(Box.createHorizontalGlue());
    buttons.add(cancel);
    buttons.add(Box.createHorizontalStrut(near));
    buttons.add(Ui.caption("Esc", "text-muted"));
    buttons.add(Box.createHorizontalStrut(StudioTheme.px("space-16")));
    buttons.add(solve);
    buttons.add(Box.createHorizontalStrut(near));
    buttons.add(Ui.caption("Enter", "text-muted"));
    return Ui.stack(StudioTheme.px("space-8"), command, reason, buttons);
  }

  private void bindKeys() {
    var keys = getInputMap(WHEN_ANCESTOR_OF_FOCUSED_COMPONENT);
    keys.put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "start");
    keys.put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "cancel");
    getActionMap().put("start", action(this::enter));
    getActionMap().put("cancel", action(cancel::doClick));
    // Read-only text would otherwise take Enter and only beep.
    for (var text : new JComponent[] {note, reason, command.area()})
      text.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "none");
  }

  /// Enter presses the button that has the keys, and starts the solve from anywhere else.
  private void enter() {
    var focused = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
    if (focused instanceof AbstractButton button && SwingUtilities.isDescendingFrom(button, this))
      button.doClick();
    else solve.doClick();
  }

  private static AbstractAction action(Runnable run) {
    return new AbstractAction() {
      @Override
      public void actionPerformed(ActionEvent event) {
        run.run();
      }
    };
  }

  /// The surface is as tall as what it holds, so folding the command moves its edge.
  private void relayout() {
    var parent = getParent();
    if (parent == null) return;
    parent.revalidate();
    parent.repaint();
  }

  /// Shows a solve the builder has just asked for, with its command unfolded whatever was folded on
  /// the card before.
  void ask(SolveContent first) {
    command.open();
    show(first);
  }

  /// What the card shows now.
  SolveContent content() {
    return content;
  }

  void show(SolveContent next) {
    content = next;
    title.setText(next.title());
    getAccessibleContext().setAccessibleName(next.title());
    note.setText(next.note());
    note.getAccessibleContext().setAccessibleName(next.note());
    rows.removeAll();
    if (next.rows().isEmpty()) rows.add(Ui.small(next.empty(), "text-secondary"));
    for (var row : next.rows()) {
      if (rows.getComponentCount() > 0)
        rows.add(Box.createVerticalStrut(StudioTheme.px("space-4")));
      rows.add(row(row));
    }
    command.show(
        next.command().isBlank()
            ? "Studio can’t show the command until the engine names the element."
            : next.command(),
        next.command());
    var why = next.unavailable();
    Buttons.block(solve, why);
    reason.setText(why == null ? "" : why);
    reason.setVisible(why != null);
    revalidate();
    repaint();
  }

  private static JComponent row(SolveContent.Row row) {
    var name = Ui.mono(row.element(), "text-primary", StudioTheme.font("code-small").getSize2D());
    name.setName("solvePreviewElement");
    var line = Ui.row(StudioTheme.px("space-12"), name);
    if (row.reason() != null) {
      var why = Ui.small(row.reason(), "text-secondary");
      why.setName("solvePreviewElementReason");
      why.setToolTipText(row.detail());
      line.add(Box.createHorizontalStrut(StudioTheme.px("space-12")));
      line.add(why);
    }
    line.setAlignmentX(LEFT_ALIGNMENT);
    return line;
  }

  void takeFocus() {
    if (!isVisible()) return;
    (Buttons.isBlocked(solve) ? cancel : solve).requestFocusInWindow();
  }

  /// The height the card asks for at `width`, which its wrapped text depends on.
  int heightAt(int width) {
    var insets = getInsets();
    int text = Math.max(1, width - insets.left - insets.right);
    note.setWidthHint(text);
    reason.setWidthHint(text);
    command.setWidthHint(text);
    invalidateTree(this);
    return getPreferredSize().height;
  }

  private static void invalidateTree(java.awt.Container parent) {
    for (var child : parent.getComponents())
      if (child instanceof java.awt.Container container) invalidateTree(container);
    parent.invalidate();
  }

  @Override
  protected void paintComponent(Graphics graphics) {
    var g = (Graphics2D) graphics.create();
    try {
      g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
      float arc = UIScale.scale((float) StudioTheme.px("radius-pane")) * 2f;
      var shape = new RoundRectangle2D.Float(0.5f, 0.5f, getWidth() - 1, getHeight() - 1, arc, arc);
      // It floats over the workspace, so it has an edge and no shadow.
      g.setColor(StudioTheme.color("surface-raised"));
      g.fill(shape);
      g.setColor(StudioTheme.color("border-subtle"));
      g.draw(shape);
    } finally {
      g.dispose();
    }
  }
}
