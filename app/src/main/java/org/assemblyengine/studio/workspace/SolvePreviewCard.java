package org.assemblyengine.studio.workspace;

import static java.util.Objects.requireNonNull;

import com.formdev.flatlaf.util.UIScale;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.KeyboardFocusManager;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.event.ActionEvent;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.geom.RoundRectangle2D;
import java.util.HashMap;
import java.util.function.ToIntFunction;
import javax.swing.AbstractAction;
import javax.swing.AbstractButton;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JScrollPane;
import javax.swing.KeyStroke;
import javax.swing.ScrollPaneConstants;
import javax.swing.Scrollable;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.CommandBlock;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.jspecify.annotations.Nullable;

/// The surface of [SolvePreview]: what will run, the exact command where there is one, and the two
/// answers.
final class SolvePreviewCard extends StudioPanel {
  private final JLabel title = Ui.title("");
  private final Prose note = Prose.small("", "text-secondary");
  private final Listing rows = new Listing();
  private final CommandBlock command = new CommandBlock("solveCommand").whole();
  private final Prose reason = Prose.small("", "warning-text");
  private final JButton cancel = Buttons.secondary("Cancel");
  private final JButton solve = Buttons.primary("Solve");
  private @Nullable SolveContent content;
  private boolean confirmingChange;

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
    scroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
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
    confirmingChange = false;
    command.open();
    show(first);
  }

  /// A mouse or Space press answers on release. Disarm first so releasing the button cannot fire
  /// its action for a run that changed while it was down.
  boolean cancelPendingStart() {
    var model = solve.getModel();
    if (!model.isPressed()) return false;
    model.setArmed(false);
    model.setPressed(false);
    return true;
  }

  /// Keep the request to confirm through background refreshes of the preview.
  void confirmChange(SolveContent next) {
    confirmingChange = true;
    show(next);
  }

  /// What the card shows now.
  @Nullable SolveContent content() {
    return content;
  }

  void show(SolveContent next) {
    // The window remembers where its keys are while another window is active.
    var window = SwingUtilities.getWindowAncestor(this);
    var focused = window == null ? null : window.getMostRecentFocusOwner();
    var held = heldLine(focused);
    content = next;
    title.setText(next.title());
    getAccessibleContext().setAccessibleName(next.title());
    note.setText(next.note());
    note.getAccessibleContext().setAccessibleName(next.note());
    list(next);
    solve.setText(next.run());
    command.setVisible(next.command() != null);
    if (next.command() != null)
      command.show(
          next.command().isBlank()
              ? "Studio can’t show the command until the engine names the element."
              : next.command(),
          next.command());
    var why = next.unavailable();
    Buttons.block(solve, why);
    if (why != null) confirmingChange = false;
    reason.setText(
        confirmingChange
            ? "The preview changed. Check it and press " + next.run() + " again to continue."
            : why == null ? "" : why);
    reason.setVisible(why != null || confirmingChange);
    revalidate();
    repaint();
    if (held != null) restore(held);
    else if (focused == reason && !reason.isVisible()) takeFocus();
  }

  /// The line that has the keys, by what it says and which of the lines saying that it is.
  private record Held(String text, int nth) {}

  private @Nullable Held heldLine(@Nullable Component focused) {
    var said = new HashMap<String, Integer>();
    for (var line : rows.getComponents()) {
      if (!(line instanceof Prose prose)) continue;
      int nth = said.merge(prose.getText(), 1, Integer::sum);
      if (prose == focused) return new Held(prose.getText(), nth);
    }
    return null;
  }

  /// Taking a line off the list would send the keys to something behind the card.
  private void restore(Held held) {
    int nth = 0;
    for (var line : rows.getComponents())
      if (line instanceof Prose prose
          && prose.getText().equals(held.text())
          && ++nth == held.nth()) {
        prose.requestFocusInWindow();
        return;
      }
    takeFocus();
  }

  private void list(SolveContent next) {
    rows.removeAll();
    if (next.rows().isEmpty() && next.findings().isEmpty()) {
      var empty = Prose.small(next.empty(), "text-secondary");
      empty.setName("solvePreviewEmpty");
      append(empty, "space-4");
    }
    for (var row : next.rows()) append(row(row), "space-4");
    for (var finding : next.findings()) {
      var said = Prose.small(finding.message(), "text-primary");
      said.setName("solvePreviewFinding");
      append(said, "space-8");
      var where = finding.path() == null ? "" : finding.path();
      if (finding.line() != null) where += ":" + finding.line();
      var code = new Fitted(finding.code(), where, StudioTheme.font("code-small"), "text-muted");
      code.setName("solvePreviewFindingCode");
      append(code, "space-4");
      reveal(said, code);
    }
    rows.revalidate();
  }

  /// Scrolls a finding and its place into view when the finding gets the keys. A finding taller
  /// than the list shows from its start.
  private static void reveal(JComponent said, JComponent place) {
    said.addFocusListener(
        new FocusAdapter() {
          @Override
          public void focusGained(FocusEvent event) {
            // After the list has been laid out, which a rebuilt one has not been yet.
            SwingUtilities.invokeLater(() -> {
              place.scrollRectToVisible(new Rectangle(place.getSize()));
              said.scrollRectToVisible(new Rectangle(said.getSize()));
            });
          }
        });
  }

  private void append(JComponent line, String gap) {
    if (rows.getComponentCount() > 0) rows.add(Box.createVerticalStrut(StudioTheme.px(gap)));
    line.setAlignmentX(LEFT_ALIGNMENT);
    // Read-only text would otherwise take Enter and only beep.
    if (line instanceof Prose)
      line.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "none");
    rows.add(line);
  }

  /// A survey's line. Its value can be a long path, which is cut before the name of its file.
  private static JComponent field(SolveContent.Row row) {
    var label = Ui.mono(row.element(), "text-primary", StudioTheme.font("code-small").getSize2D());
    label.setName("solvePreviewElement");
    // A field row holds its value where another row holds its reason.
    var value =
        new Fitted(
            "", requireNonNull(row.reason()), StudioTheme.font("ui-small"), "text-secondary");
    value.setName("solvePreviewElementReason");
    var line = Ui.row(StudioTheme.px("space-12"), label);
    line.add(Box.createHorizontalStrut(StudioTheme.px("space-12")));
    line.add(value);
    return line;
  }

  private static JComponent row(SolveContent.Row row) {
    if (row.field()) return field(row);
    var name = Ui.mono(row.element(), "text-primary", StudioTheme.font("code-small").getSize2D());
    name.setName("solvePreviewElement");
    // The name alone gives way when the line is too long, so that the reason and mark stay.
    name.setMinimumSize(new Dimension(0, 0));
    name.setToolTipText(row.element());
    name.getAccessibleContext().setAccessibleName(row.element());
    var line = Ui.row(StudioTheme.px("space-12"), name);
    if (row.reason() != null) {
      var why = Ui.small(row.reason(), "text-secondary");
      why.setName("solvePreviewElementReason");
      why.setToolTipText(row.detail());
      line.add(Box.createHorizontalStrut(StudioTheme.px("space-12")));
      line.add(why);
    }
    if (row.problem() != null) {
      var stops = Ui.small(row.problem(), "warning-text");
      stops.setName("solvePreviewElementProblem");
      line.add(Box.createHorizontalStrut(StudioTheme.px("space-12")));
      line.add(stops);
    }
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
    // The list may scroll, and its scroll bar takes some of the width.
    int listed = Math.max(1, text - UIManager.getInt("ScrollBar.width"));
    for (var line : rows.getComponents())
      if (line instanceof Prose prose) prose.setWidthHint(listed);
    invalidateTree(this);
    return getPreferredSize().height;
  }

  private static void invalidateTree(java.awt.Container parent) {
    for (var child : parent.getComponents())
      if (child instanceof java.awt.Container container) invalidateTree(container);
    parent.invalidate();
  }

  /// A finding's code and place on one line, or a place alone. A place too long for the line is cut
  /// before the name of its file, since the file and line are where the builder goes. The tooltip
  /// has all of it.
  private static final class Fitted extends JLabel {
    private final String code;
    private final String place;
    private final String full;

    Fitted(String code, String place, Font font, String color) {
      this.code = code;
      this.place = place;
      full = joined(code, place);
      setText(full);
      setFont(font);
      StudioTheme.fg(this, color);
      setToolTipText(full);
      getAccessibleContext().setAccessibleName(full);
    }

    @Override
    public Dimension getPreferredSize() {
      var insets = getInsets();
      return new Dimension(
          getFontMetrics(getFont()).stringWidth(full) + insets.left + insets.right,
          super.getPreferredSize().height);
    }

    @Override
    public Dimension getMinimumSize() {
      return new Dimension(0, getPreferredSize().height);
    }

    @Override
    public Dimension getMaximumSize() {
      return getPreferredSize();
    }

    @Override
    public void setBounds(int x, int y, int width, int height) {
      super.setBounds(x, y, width, height);
      var insets = getInsets();
      var fitted =
          fit(
              code,
              place,
              getFontMetrics(getFont())::stringWidth,
              width - insets.left - insets.right);
      if (!fitted.equals(getText())) setText(fitted);
    }
  }

  private static String joined(String code, String place) {
    if (code.isEmpty()) return place;
    return place.isEmpty() ? code : code + " · " + place;
  }

  /// `code · place` made at most `available` wide: the folders go first, then, for a file name too
  /// long by itself, its start. The line number always stays.
  static String fit(String code, String place, ToIntFunction<String> width, int available) {
    var full = joined(code, place);
    if (available <= 0 || place.isEmpty() || width.applyAsInt(full) <= available) return full;
    int file = place.lastIndexOf('/');
    var head = joined(code, place.substring(0, Math.max(0, file)));
    var tail = place.substring(Math.max(0, file));
    for (int keep = head.length() - 1; keep >= 0; keep--) {
      var cut = head.substring(0, keep) + "…" + tail;
      if (width.applyAsInt(cut) <= available) return cut;
    }
    int from = 1;
    while (from < tail.length() && width.applyAsInt("…" + tail.substring(from)) > available) from++;
    return "…" + tail.substring(from);
  }

  /// The elements and findings, as wide as the card so that a finding wraps inside it.
  private static final class Listing extends StudioPanel implements Scrollable {
    @Override
    public Dimension getPreferredScrollableViewportSize() {
      return getPreferredSize();
    }

    @Override
    public int getScrollableUnitIncrement(Rectangle visible, int orientation, int direction) {
      return StudioTheme.px("row-height-compact");
    }

    @Override
    public int getScrollableBlockIncrement(Rectangle visible, int orientation, int direction) {
      return visible.height;
    }

    @Override
    public boolean getScrollableTracksViewportWidth() {
      return true;
    }

    @Override
    public boolean getScrollableTracksViewportHeight() {
      return false;
    }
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
