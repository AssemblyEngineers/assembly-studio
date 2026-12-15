package org.assemblyengine.studio.ui;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.event.FocusEvent;
import java.util.function.Consumer;
import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.ScrollPaneConstants;
import javax.swing.text.View;
import org.assemblyengine.studio.theme.StudioTheme;

/// The exact `ae` command a dialog is about to run, shown recessed in the mono face with a Copy
/// button.
///
/// The block is one line high for a short command and grows to [#MAX_LINES] lines for a long one,
/// then scrolls, so it never reserves lines the command does not use. Full arguments and
/// environment sit behind a disclosure inside the block when [#withDetails] adds one.
///
/// What the block shows may carry a note before the command, such as a warning that another command
/// is still running. Copy copies only the exact command, and is off while there is none.
public final class CommandBlock extends StudioPanel implements WidthAware {
  /// The most lines the command area shows before it scrolls.
  public static final int MAX_LINES = 4;

  private static final int DETAIL_LINES = 8;

  private final String name;
  private final JTextArea area = new Area();
  private final JLabel heading = Ui.small("Exact command", "text-secondary");
  private final JButton expand = Buttons.quiet("Show full", Buttons.Height.COMPACT);
  private final JButton copy = Buttons.secondary("Copy", Buttons.Height.COMPACT);
  private final JPanel inner = new StudioPanel();
  private final LineScroll scroll = new LineScroll(area, MAX_LINES);
  private Consumer<String> copier =
      text ->
          Toolkit.getDefaultToolkit()
              .getSystemClipboard()
              .setContents(new StringSelection(text), null);
  private String exact = "";
  private WidthAware detailNote;
  private JTextArea details;
  private Disclosure disclosure;
  private Component detailGap;
  private int widthHint;

  /// @param name the prefix of the component names the block gives its parts: `<name>Preview` for
  ///   the command, `<name>Copy` for the button, `<name>Arguments` and `<name>Details` for the
  ///   detail text and its toggle
  public CommandBlock(String name) {
    this.name = name;
    setLayout(new BorderLayout());
    StudioTheme.bg(this, "surface-editor");
    int pad = StudioTheme.px("space-8");
    setBorder(BorderFactory.createCompoundBorder(Ui.line(1, 1, 1, 1), Ui.pad(pad, pad, pad, pad)));

    area.setName(name + "Preview");
    area.getAccessibleContext().setAccessibleName(accessibleName("Command"));
    area.setEditable(false);
    area.setLineWrap(true);
    area.setWrapStyleWord(false);
    area.setBorder(null);
    area.setFont(StudioTheme.font("code-small"));
    StudioTheme.bg(area, "surface-editor");
    StudioTheme.fg(area, "text-primary");
    scroll.setBorder(BorderFactory.createEmptyBorder());
    scroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
    StudioTheme.bg(scroll.getViewport(), "surface-editor");

    copy.setName(name + "Copy");
    copy.getAccessibleContext().setAccessibleName("Copy exact command");
    copy.setEnabled(false);
    copy.addActionListener(event -> copier.accept(exact));

    var header = new StudioPanel(new BorderLayout());
    header.setOpaque(false);
    header.add(heading, BorderLayout.CENTER);
    header.add(Ui.row(StudioTheme.px("space-4"), expand, copy), BorderLayout.EAST);
    expand.setName(name + "FullCommand");
    expand.setVisible(false);
    expand.addActionListener(event -> {
      fullCommand(scroll.maxLines != Integer.MAX_VALUE);
      DialogScaffold.refit(this);
    });

    inner.setOpaque(false);
    inner.setLayout(new BoxLayout(inner, BoxLayout.Y_AXIS));
    header.setAlignmentX(Component.LEFT_ALIGNMENT);
    scroll.setAlignmentX(Component.LEFT_ALIGNMENT);
    inner.add(header);
    inner.add(javax.swing.Box.createVerticalStrut(StudioTheme.px("space-4")));
    inner.add(scroll);
    add(inner, BorderLayout.CENTER);
  }

  /// Shows every line of what the block holds, for a page that lists several commands one after the
  /// other: past four lines the later commands scrolled out of sight under the first.
  ///
  /// @return the block, for chaining
  public CommandBlock whole() {
    scroll.maxLines = Integer.MAX_VALUE;
    scroll.revalidate();
    return this;
  }

  /// Adds the disclosure of full arguments and environment, inside the block under the command.
  ///
  /// @param label the toggle's text
  /// @return the block, for chaining
  public CommandBlock withDetails(String label) {
    return withDetails(label, null);
  }

  /// Adds the disclosure with an optional note before the full arguments.
  public CommandBlock withDetails(String label, JComponent note) {
    if (disclosure != null) {
      throw new IllegalStateException("The block already has details.");
    }
    details = new Area();
    details.setName(name + "Arguments");
    details
        .getAccessibleContext()
        .setAccessibleName(accessibleName("Full arguments and environment"));
    details.setEditable(false);
    details.setLineWrap(true);
    details.setWrapStyleWord(false);
    details.setBorder(null);
    details.setFont(StudioTheme.font("code-small"));
    StudioTheme.bg(details, "surface-editor");
    StudioTheme.fg(details, "text-secondary");
    var detailScroll = new LineScroll(details, DETAIL_LINES);
    detailScroll.setBorder(BorderFactory.createEmptyBorder());
    detailScroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
    StudioTheme.bg(detailScroll.getViewport(), "surface-editor");
    detailNote = note instanceof WidthAware aware ? aware : null;
    var content =
        note == null ? detailScroll : Ui.column(StudioTheme.px("space-4"), note, detailScroll);
    disclosure = new Disclosure(label, name + "Details", content);
    detailGap = javax.swing.Box.createVerticalStrut(StudioTheme.px("space-4"));
    boolean showDetails = !expand.isVisible() || scroll.maxLines == Integer.MAX_VALUE;
    detailGap.setVisible(showDetails);
    disclosure.setVisible(showDetails);
    inner.add(detailGap);
    inner.add(disclosure);
    return this;
  }

  /// Shows the command, with a note before it that Copy leaves out.
  ///
  /// @param shown the text the block displays
  /// @param command the exact command Copy copies; blank when there is no command to copy
  public void show(String shown, String command) {
    if (exact.equals(command) && area.getText().equals(shown)) return;
    exact = command;
    area.setText(shown);
    area.setCaretPosition(0);
    copy.setEnabled(!command.isBlank());
    for (Component parent = this; parent != null; parent = parent.getParent()) {
      parent.invalidate();
    }
    if (!expand.isVisible()) DialogScaffold.refit(this);
  }

  /// Gives one command its own heading and independent full-text disclosure and Copy.
  public CommandBlock review(String label, int position, int count) {
    var title = "Command " + position + " of " + count + " · " + label;
    if (heading.getText().equals(title)) return this;
    heading.setText(title);
    heading.setToolTipText(title);
    heading.setLabelFor(area);
    area.getAccessibleContext().setAccessibleName(heading.getText());
    copy.getAccessibleContext().setAccessibleName("Copy " + label + " command");
    if (!expand.isVisible()) {
      expand.setVisible(true);
      fullCommand(false);
    } else {
      updateExpandName();
    }
    return this;
  }

  private void fullCommand(boolean expanded) {
    scroll.maxLines = expanded ? Integer.MAX_VALUE : 2;
    scroll.setVerticalScrollBarPolicy(ScrollPaneConstants.VERTICAL_SCROLLBAR_NEVER);
    expand.setText(expanded ? "Show less" : "Show full");
    updateExpandName();
    if (disclosure != null && !expanded && disclosure.toggle().isSelected())
      disclosure.setExpanded(false);
    if (disclosure != null) {
      detailGap.setVisible(expanded);
      disclosure.setVisible(expanded);
    }
    if (!expanded) area.setCaretPosition(0);
    for (Component parent = this; parent != null; parent = parent.getParent()) {
      parent.invalidate();
    }
  }

  private void updateExpandName() {
    expand.getAccessibleContext().setAccessibleName(expand.getText() + ": " + heading.getText());
  }

  /// Opens the argument and result disclosure directly from an action in the surrounding dialog.
  public void showDetails() {
    if (disclosure == null) return;
    if (expand.isVisible()) fullCommand(true);
    disclosure.setExpanded(true);
    disclosure.toggle().requestFocusInWindow();
  }

  /// Shows a command that is its own exact text.
  public void show(String command) {
    show(command, command);
  }

  /// Sets the full arguments and environment text. Does nothing without [#withDetails].
  public void setDetails(String text) {
    if (details == null) {
      return;
    }
    details.setText(text);
    details.setCaretPosition(0);
  }

  /// The exact command Copy copies.
  public String exact() {
    return exact;
  }

  /// Where Copy sends the exact command. The clipboard is the default.
  public void copier(Consumer<String> copier) {
    this.copier = copier;
  }

  /// The command text, for tests and accessibility.
  public JTextArea area() {
    return area;
  }

  /// The Copy button.
  public JButton copyButton() {
    return copy;
  }

  /// The full arguments text, or null without [#withDetails].
  public JTextArea details() {
    return details;
  }

  /// The disclosure of full arguments, or null without [#withDetails].
  public Disclosure disclosure() {
    return disclosure;
  }

  @Override
  public void setWidthHint(int width) {
    widthHint = width;
  }

  @Override
  public Dimension getPreferredSize() {
    var insets = getInsets();
    int width = widthHint > 0 ? widthHint : Focus.available(this, 0);
    int textWidth = width > 0 ? Math.max(1, width - insets.left - insets.right) : 0;
    if (!Integer.valueOf(textWidth).equals(area.getClientProperty(LineScroll.WIDTH))) {
      // The box layout caches the heights it measured at the old width.
      inner.invalidate();
      if (disclosure != null) {
        disclosure.content().invalidate();
        disclosure.invalidate();
      }
    }
    area.putClientProperty(LineScroll.WIDTH, textWidth);
    if (details != null) {
      details.putClientProperty(LineScroll.WIDTH, textWidth);
    }
    if (detailNote != null) {
      detailNote.setWidthHint(textWidth);
    }
    var size = super.getPreferredSize();
    return width > 0 ? new Dimension(width, size.height) : size;
  }

  @Override
  public Dimension getMaximumSize() {
    return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
  }

  private String accessibleName(String what) {
    return name.replace("planGeneration", "Create plan ")
            .replace("renderAll", "Render ")
            .replace("fetchWorld", "Fetch world ")
            .replace("applyDryRun", "Dry run apply ")
            .replace("checkEvidence", "Check receipt ")
            .replace("receiptNote", "Record inspected renders ")
            .replace("formatCheck", "Check formatting ")
            .replace("formatRewrite", "Format site ")
            .replace("mutation", "")
            .replace("engine", "Engine ")
        + what;
  }

  /// A text area with no border of its own. A look and feel update would otherwise put its default
  /// margin back, and the block would show an empty strip around its lines.
  private final class Area extends JTextArea {
    @Override
    public void updateUI() {
      super.updateUI();
      setBorder(null);
    }

    @Override
    protected void processFocusEvent(FocusEvent event) {
      super.processFocusEvent(event);
      CommandBlock.this.repaint();
    }
  }

  @Override
  protected void paintBorder(Graphics graphics) {
    super.paintBorder(graphics);
    if (!area.isFocusOwner() && (details == null || !details.isFocusOwner())) return;
    graphics.setColor(StudioTheme.color("focus-ring"));
    for (int i = 0; i < Focus.width(); i++) {
      graphics.drawRect(i, i, getWidth() - 1 - 2 * i, getHeight() - 1 - 2 * i);
    }
  }

  /// A scroll pane around a wrapping text area that is as tall as its wrapped lines, up to a
  /// maximum number of lines, and scrolls past that.
  private static final class LineScroll extends JScrollPane {
    static final String WIDTH = "studio.commandBlock.width";

    private final JTextArea area;
    private int maxLines;

    LineScroll(JTextArea area, int maxLines) {
      super(area);
      this.area = area;
      this.maxLines = maxLines;
    }

    @Override
    public Dimension getPreferredSize() {
      int line = area.getFontMetrics(area.getFont()).getHeight();
      var insets = area.getInsets();
      int lines = 1;
      if (area.getClientProperty(WIDTH) instanceof Integer width && width > 0 && getUI() != null) {
        View root = area.getUI().getRootView(area);
        root.setSize(Math.max(1, width - insets.left - insets.right), Float.MAX_VALUE);
        lines = Math.max(1, (int) Math.ceil(root.getPreferredSpan(View.Y_AXIS) / line));
      } else {
        lines = Math.max(1, area.getLineCount());
      }
      var base = super.getPreferredSize();
      return new Dimension(
          base.width, Math.min(lines, maxLines) * line + insets.top + insets.bottom);
    }

    @Override
    public Dimension getMaximumSize() {
      return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
    }
  }
}
