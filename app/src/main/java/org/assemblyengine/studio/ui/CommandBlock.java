package org.assemblyengine.studio.ui;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.event.FocusEvent;
import java.util.Locale;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JToggleButton;
import javax.swing.ScrollPaneConstants;
import javax.swing.text.View;
import org.assemblyengine.studio.theme.StudioTheme;
import org.jspecify.annotations.Nullable;

/// The exact `ae` command a dialog is about to run, shown recessed in the mono face with a Copy
/// button.
///
/// The command is one click away rather than on show: the dialog around the block says what will
/// happen, and the block holds the exact text for anyone who wants to read it or copy it. Copy
/// works while the block is folded. A person who opens one block keeps seeing commands, through
/// [#remember].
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

  private static BooleanSupplier rememberedOpen = () -> false;
  private static Consumer<Boolean> rememberOpen = open -> {};

  /// Installs where blocks read and write whether the person keeps commands open. Without it every
  /// block starts folded and forgets, which keeps tests and captures the same on every machine.
  ///
  /// @param read whether blocks start open
  /// @param write told each time the person opens or folds a block
  public static void remember(BooleanSupplier read, Consumer<Boolean> write) {
    rememberedOpen = java.util.Objects.requireNonNull(read);
    rememberOpen = java.util.Objects.requireNonNull(write);
  }

  private final String name;
  private final JTextArea area = new Area();
  private final JLabel heading = Ui.small("Exact command", "text-secondary");
  private final JToggleButton fold = Buttons.quietToggle("Show command", Buttons.Height.COMPACT);
  private final JLabel placeholder = Ui.small("", "text-secondary");
  private boolean unfolded;
  private boolean remembers = true;
  private boolean reviewed;
  private boolean pinned;
  private String foldLabel = "command";
  private @Nullable String foldName;
  private int position = 1;
  private int count = 1;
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
  private @Nullable WidthAware detailNote;
  private @Nullable JTextArea details;
  private @Nullable Disclosure disclosure;
  private @Nullable Component detailGap;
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
    fold.setName(name + "Toggle");
    fold.setFont(StudioTheme.font("ui-small"));
    fold.setIcon(Icons.get("chevron-right", StudioTheme.px("icon-sm"), "text-secondary"));
    fold.setSelectedIcon(Icons.get("chevron-down", StudioTheme.px("icon-sm"), "text-secondary"));
    fold.setIconTextGap(StudioTheme.px("space-4"));
    fold.addActionListener(event -> {
      unfold(fold.isSelected());
      if (remembers) rememberOpen.accept(unfolded);
    });
    placeholder.setName(name + "Placeholder");
    placeholder.setVisible(false);
    var lead = new StudioPanel(new BorderLayout());
    lead.setOpaque(false);
    lead.add(fold, BorderLayout.WEST);
    lead.add(placeholder, BorderLayout.CENTER);
    header.add(lead, BorderLayout.CENTER);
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
    unfolded = rememberedOpen.getAsBoolean();
    fold.setSelected(unfolded);
    applyFold();
  }

  /// Opens or folds the command. Folded, only the header with Copy shows.
  private void unfold(boolean open) {
    unfolded = open;
    fold.setSelected(open);
    applyFold();
    for (Component parent = this; parent != null; parent = parent.getParent()) {
      parent.invalidate();
    }
    DialogScaffold.refit(this);
  }

  /// Sets what shows from the fold, whether this is a reviewed command, and whether there is a
  /// command at all. One place decides, since each of these used to move the same parts.
  private void applyFold() {
    boolean command = !exact.isBlank();
    boolean full = scroll.maxLines == Integer.MAX_VALUE;
    fold.setVisible(command && !pinned);
    if (pinned && command) placeholder.setText(title());
    placeholder.setVisible((pinned || !command) && !placeholder.getText().isEmpty());
    scroll.setVisible(unfolded && command);
    expand.setVisible(unfolded && command && reviewed);
    boolean detailed = disclosure != null && unfolded && command && (!reviewed || full);
    if (disclosure != null) {
      // withDetails makes the gap with the disclosure.
      Objects.requireNonNull(detailGap).setVisible(detailed);
      disclosure.setVisible(detailed);
    }
    nameFold();
  }

  private void nameFold() {
    String verb = unfolded ? "Hide" : "Show";
    fold.setText(verb + " " + foldText());
    fold.getAccessibleContext()
        .setAccessibleName(verb + " " + (foldName == null ? foldLabel : foldName));
    fold.setToolTipText(heading.getText());
  }

  /// Keeps the command open under its name, for a block already behind a disclosure of its own: the
  /// exact command stays one click away, not two.
  ///
  /// @return the block, for chaining
  public CommandBlock pinned() {
    pinned = true;
    unfolded = true;
    applyFold();
    return this;
  }

  private String title() {
    var name = foldName == null ? foldLabel : foldName;
    if (name.startsWith("the ")) name = name.substring("the ".length());
    return name.substring(0, 1).toUpperCase(Locale.ROOT) + name.substring(1);
  }

  /// What the toggle says it shows, after Show or Hide.
  private String foldText() {
    if (foldName != null) return foldName;
    return count > 1 ? "command " + position + " of " + count : "command";
  }

  /// Names what the toggle shows, such as "the Apply command", in place of "command 2 of 3". A
  /// confirmation with several folded rows needs each row to say what it runs: a number says only
  /// where the row sits, and a bare "Show command" repeated reads as the same command twice.
  ///
  /// @param what the toggle's text after Show or Hide
  /// @return the block, for chaining
  public CommandBlock foldNames(String what) {
    foldName = java.util.Objects.requireNonNull(what);
    applyFold();
    return this;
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

  /// Shows the command from the start, for a surface that exists to show it. Neither this nor the
  /// toggle afterwards changes what other blocks remember.
  ///
  /// @return the block, for chaining
  public CommandBlock open() {
    remembers = false;
    unfold(true);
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
  public CommandBlock withDetails(String label, @Nullable JComponent note) {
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
    inner.add(detailGap);
    inner.add(disclosure);
    applyFold();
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
    placeholder.setText(command.isBlank() ? shown : "");
    copy.setEnabled(!command.isBlank());
    applyFold();
    for (Component parent = this; parent != null; parent = parent.getParent()) {
      parent.invalidate();
    }
    DialogScaffold.refit(this);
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
    foldLabel = label + " command";
    this.position = position;
    this.count = count;
    if (!reviewed) {
      reviewed = true;
      fullCommand(false);
    } else {
      applyFold();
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
    applyFold();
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
    if (!unfolded) unfold(true);
    if (reviewed) fullCommand(true);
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

  /// The toggle that shows and hides the command.
  public JToggleButton foldToggle() {
    return fold;
  }

  /// The Copy button.
  public JButton copyButton() {
    return copy;
  }

  /// The full arguments text, or null without [#withDetails].
  public @Nullable JTextArea details() {
    return details;
  }

  /// The disclosure of full arguments, or null without [#withDetails].
  public @Nullable Disclosure disclosure() {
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
            .replace("receiptCli", "Roll back ")
            .replace("applyDryRun", "Dry run apply ")
            .replace("checkEvidence", "Check applied change ")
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
    if (!area.isFocusOwner()
        && !fold.isFocusOwner()
        && (details == null || !details.isFocusOwner())) return;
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
