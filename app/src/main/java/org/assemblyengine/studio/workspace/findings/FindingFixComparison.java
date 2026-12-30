package org.assemblyengine.studio.workspace.findings;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.KeyboardFocusManager;
import java.awt.Point;
import java.awt.Rectangle;
import java.util.Objects;
import java.util.function.Consumer;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.Scrollable;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.findings.Findings.Finding;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.serve.WorkspaceEdit.Position;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.FocusReturn;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.ui.WrapRow;
import org.assemblyengine.studio.workspace.editor.FindingFix;
import org.assemblyengine.studio.workspace.inspector.FindingCopy;
import org.jspecify.annotations.Nullable;

/// A read-only comparison of the exact replacements in a single Engine offer.
final class FindingFixComparison extends StudioPanel {
  private final JButton apply = Buttons.primary("Apply to working file", Buttons.Height.COMPACT);
  private final JButton source = Buttons.secondary("Open source", Buttons.Height.COMPACT);
  private final JButton close = Buttons.quiet("Close fix review", Buttons.Height.COMPACT);
  private final Content body = new Content();
  private final JScrollPane scroll =
      new JScrollPane(body) {
        @Override
        public void doLayout() {
          var insets = getInsets();
          // Measure wrapped names and paths before Swing decides whether the column scrolls.
          int width =
              getWidth()
                  - insets.left
                  - insets.right
                  - getVerticalScrollBar().getPreferredSize().width;
          body.fitWidth(Math.max(1, width));
          super.doLayout();
        }
      };
  private @Nullable Display displayed;

  FindingFixComparison(Consumer<String> run) {
    super(new BorderLayout());
    setName("findingFixComparison");
    setFocusable(true);
    getAccessibleContext().setAccessibleName("Fix comparison");
    bind(apply, FindingFixPresenter.APPLY, run);
    bind(source, FindingFixPresenter.SOURCE, run);
    bind(close, FindingFixPresenter.CLOSE, run);
    int edge = StudioTheme.px("space-12");
    var controls = new WrapRow(StudioTheme.px("space-4"), apply, source, close);
    var toolbar = new StudioPanel(new BorderLayout());
    toolbar.setBorder(Ui.pad(StudioTheme.px("space-6"), edge, StudioTheme.px("space-6"), edge));
    toolbar.add(controls);
    add(toolbar, BorderLayout.NORTH);
    scroll.setBorder(null);
    scroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
    scroll.getAccessibleContext().setAccessibleName("Proposed source changes");
    StudioTheme.bg(scroll.getViewport(), "surface-editor");
    add(scroll, BorderLayout.CENTER);
  }

  private static void bind(JButton button, String id, Consumer<String> run) {
    button.setActionCommand(id);
    button.putClientProperty("studio.actionId", id);
    button.addActionListener(e -> run.accept(id));
  }

  void availability(@Nullable String applyReason, @Nullable String sourceReason) {
    boolean losingFocus =
        apply.isFocusOwner() && applyReason != null
            || source.isFocusOwner() && sourceReason != null;
    available(apply, applyReason);
    available(source, sourceReason);
    if (losingFocus) focusControls();
  }

  void focusControls() {
    FocusReturn.request(controlsFocusTarget());
  }

  JButton controlsFocusTarget() {
    return Buttons.acts(source) ? source : close;
  }

  private static void available(JButton button, @Nullable String reason) {
    Buttons.block(button, reason);
  }

  void show(
      @Nullable Finding finding,
      FindingFixReview.@Nullable Row row,
      FindingFixReview.Update update,
      @Nullable String reviewedElement,
      @Nullable String previewContext,
      @Nullable String applyReason,
      @Nullable String sourceReason) {
    availability(applyReason, sourceReason);
    var next =
        new Display(finding, row, update.busy(), update.message(), reviewedElement, previewContext);
    if (Objects.equals(displayed, next)) return;
    var focus = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
    boolean reading = focus != null && SwingUtilities.isDescendingFrom(focus, body);
    body.removeAll();
    if (row == null) showWithoutOffer(finding, update, previewContext);
    else showOffer(row, reviewedElement, previewContext);
    if (update.message() != null) body.add(note(update.message()));
    displayed = next;
    body.revalidate();
    scroll.getViewport().setViewPosition(new Point());
    body.repaint();
    if (reading) focusControls();
  }

  private void showWithoutOffer(
      @Nullable Finding finding, FindingFixReview.Update update, @Nullable String previewContext) {
    body.add(Ui.heading("Review fixes"));
    if (finding != null) {
      // The comparison is only shown live findings.
      body.add(path(Objects.requireNonNull(finding.diagnostic()).file()));
      showPreviewContext(previewContext);
      if (!update.busy() && update.message() == null)
        body.add(note("This finding has no fix in this review."));
    } else if (update.message() == null) {
      body.add(note("Select a live finding in the drawer."));
    }
  }

  private void showOffer(
      FindingFixReview.Row row, @Nullable String reviewedElement, @Nullable String previewContext) {
    var title =
        Prose.of(
            row.applicable() ? FindingCopy.plain(row.title()) : "Fix unavailable", "text-primary");
    title.setFont(StudioTheme.font("ui-title"));
    title.setFocusable(false);
    body.add(title);
    if (reviewedElement != null) {
      var target = Prose.small("Edit in " + reviewedElement, "text-primary");
      target.setName("findingFixTarget");
      target.setFocusable(false);
      body.add(target);
    }
    body.add(path(row.diagnostic().file()));
    showPreviewContext(previewContext);
    if (row.reason() != null) body.add(note(row.reason()));
    if (row.conflictReason() != null) body.add(note(row.conflictReason()));
    for (var snippet : row.snippets()) body.add(change(snippet));
  }

  private void showPreviewContext(@Nullable String text) {
    if (text == null) return;
    var context = note(text);
    context.setName("findingFixPreviewContext");
    context.setFocusable(false);
    body.add(context);
  }

  private static Prose path(String file) {
    var path = Prose.mono(file, "text-secondary");
    path.setName("findingFixPath");
    return path;
  }

  private static Prose note(String text) {
    return Prose.small(text, "text-secondary");
  }

  private static JPanel change(FindingFix.Snippet snippet) {
    var range = snippet.range();
    var start = range.start();
    var end = range.end();
    String place = "Line " + (start.line() + 1) + ", column " + (start.character() + 1);
    if (start.line() != end.line()) place += " to before " + at(end);
    else if (end.character() - start.character() > 1)
      place =
          "Line "
              + (start.line() + 1)
              + ", columns "
              + (start.character() + 1)
              + " to "
              + end.character();
    boolean quoted = needsQuoting(snippet.before()) || needsQuoting(snippet.after());
    var texts = new StudioPanel(new GridBagLayout());
    texts.setOpaque(false);
    exactText(texts, 0, "Before", snippet.before(), "danger-text", quoted);
    exactText(texts, 1, "After", snippet.after(), "success-text", quoted);
    var block = Ui.column(StudioTheme.px("space-4"), note(place), texts);
    if (quoted) block.add(note("Quoted text shows whitespace and line breaks."));
    return block;
  }

  private static String at(Position position) {
    return "line " + (position.line() + 1) + ", column " + (position.character() + 1);
  }

  private static boolean needsQuoting(String text) {
    return text.isEmpty()
        || !text.equals(text.strip())
        || text.chars().anyMatch(Character::isISOControl);
  }

  private static void exactText(
      JPanel pair, int row, String label, String text, String token, boolean quoted) {
    // Delimiters and escapes expose empty text, outer spaces and control characters.
    var value = Prose.mono(quoted ? Json.encode(text) : text, token);
    var name = Ui.small(label, "text-secondary");
    name.setLabelFor(value);
    value.getAccessibleContext().setAccessibleName(label + ", exact text");
    var cell = new GridBagConstraints();
    cell.gridx = 0;
    cell.gridy = row;
    cell.anchor = GridBagConstraints.FIRST_LINE_START;
    int gap = StudioTheme.px("space-4");
    cell.insets = new Insets(row == 0 ? 0 : gap, 0, 0, gap);
    pair.add(name, cell);
    cell.gridx = 1;
    cell.weightx = 1;
    cell.fill = GridBagConstraints.HORIZONTAL;
    pair.add(value, cell);
  }

  private record Display(
      @Nullable Finding finding,
      FindingFixReview.@Nullable Row row,
      boolean checking,
      @Nullable String message,
      @Nullable String reviewedElement,
      @Nullable String previewContext) {}

  private static final class Content extends StudioPanel implements Scrollable {
    private int textWidth;

    Content() {
      setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
      int edge = StudioTheme.px("space-12");
      setBorder(Ui.pad(0, edge, edge, edge));
      StudioTheme.bg(this, "surface-editor");
    }

    @Override
    public Component add(Component component) {
      if (getComponentCount() > 0)
        super.add(javax.swing.Box.createVerticalStrut(StudioTheme.px("space-6")));
      if (component instanceof JComponent part) part.setAlignmentX(LEFT_ALIGNMENT);
      if (component instanceof Prose prose) prose.setWidthHint(textWidth);
      return super.add(component);
    }

    void fitWidth(int width) {
      var insets = getInsets();
      int available = Math.max(1, width - insets.left - insets.right);
      if (textWidth == available) return;
      textWidth = available;
      for (var child : getComponents())
        if (child instanceof Prose prose) prose.setWidthHint(textWidth);
      invalidate();
    }

    @Override
    public Dimension getPreferredScrollableViewportSize() {
      return getPreferredSize();
    }

    @Override
    public int getScrollableUnitIncrement(Rectangle visible, int orientation, int direction) {
      return getFontMetrics(StudioTheme.font("ui-body")).getHeight();
    }

    @Override
    public int getScrollableBlockIncrement(Rectangle visible, int orientation, int direction) {
      return Math.max(
          1, visible.height - getScrollableUnitIncrement(visible, orientation, direction));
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
}
