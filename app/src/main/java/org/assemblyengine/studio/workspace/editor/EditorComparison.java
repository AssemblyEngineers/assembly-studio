package org.assemblyengine.studio.workspace.editor;

import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.KeyboardFocusManager;
import java.awt.event.ActionEvent;
import java.util.Objects;
import java.util.OptionalInt;
import javax.swing.AbstractAction;
import javax.swing.Box;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.diff.DiffView;
import org.assemblyengine.studio.editor.AeEditor;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.FocusReturn;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.PaneContent;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.workspace.dock.DockHost;
import org.assemblyengine.studio.workspace.editor.EditorBuffer.DiskConflict;
import org.assemblyengine.studio.workspace.editor.EditorBuffer.ReloadGuard;
import org.assemblyengine.studio.workspace.editor.EditorPanel.SourceRevision;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.jspecify.annotations.Nullable;

/// Owns the editor's comparison card on the event thread. Review can take over from Finding or
/// Disk. Finding and Disk can claim only the authoring card, and each close belongs to its owner.
public final class EditorComparison {
  /// The action that leaves a proposal's review for the conversation that proposed it.
  public static final String RETURN_TO_CHAT = "review.return-to-chat";

  /// The action that closes a finding's fix review and returns to its source.
  public static final String CLOSE_FINDING_FIX = "finding.close-fix-review";

  /// What a comparison asks of the editor it covers. Calls are made on the event thread.
  interface Source {
    /// The selected editor, which a closed disk comparison returns focus to, or null.
    @Nullable AeEditor selectedEditor();

    /// The selected source and its revisions, to tell whether a queued reveal still belongs.
    SourceRevision sourceRevision();

    /// Scrolls the selected editor to its caret once the source is shown again.
    void revealCaret();

    /// Whether `draft` is still the selected tab's draft in an open editor.
    boolean isCurrentDraft(ReloadGuard draft);

    /// The selected tab's latest observation of its file on disk, or null.
    @Nullable DiskConflict diskObservation();

    /// The comparison hid or showed the source caret.
    void caretVisibilityChanged();

    /// The comparison opened or closed, which changes what commands can run.
    void stateChanged();
  }

  private final Source owner;
  private final CardLayout layout = new CardLayout();
  private final JPanel cards = new StudioPanel(layout);
  private final JPanel card = new StudioPanel(new BorderLayout());
  private final JPanel tools = new StudioPanel(new BorderLayout());
  private final JButton find = Buttons.quiet("Find", Buttons.Height.COMPACT);
  private final JButton openSource = Buttons.quiet("Open source", Buttons.Height.COMPACT);
  private final JButton chat = Buttons.quiet("Chat", Buttons.Height.COMPACT);
  private final JLabel versions = Ui.small("From disk to your draft", "text-secondary");
  private final JButton back = Buttons.quiet("Back to editor", Buttons.Height.COMPACT);
  private final JButton pause =
      Buttons.quiet(Icons.get("close"), "Pause comparison", Buttons.Height.COMPACT);
  private final EditorSearch search = new EditorSearch(this::text, this::closeSearch);
  private Display display = Authoring.INSTANCE;
  private @Nullable RSyntaxTextArea text;
  private Runnable pauseReview = () -> {};
  private boolean hasConversation;
  private boolean disposed;

  // A new disk read or card transition retires queued work even if the same card returns later.
  private long revision;

  EditorComparison(Source owner, JPanel authoring) {
    this.owner = owner;
    cards.add(authoring, "authoring");
    cards.add(card, "comparison");
    card.add(tools, BorderLayout.NORTH);
    buildTools();
  }

  JComponent view() {
    return cards;
  }

  private void buildTools() {
    find.putClientProperty("studio.actionId", "edit.find");
    find.addActionListener(e -> showFind());
    openSource.setName("openComparisonSource");
    search.setName("comparisonSearch");
    chat.putClientProperty("studio.actionId", RETURN_TO_CHAT);
    chat.getAccessibleContext().setAccessibleName("Return to conversation");
    pause.setName("pauseComparison");
    back.addActionListener(e -> closeDisk(true));
    var row =
        Ui.row(
            StudioTheme.px("space-4"),
            find,
            openSource,
            chat,
            versions,
            Box.createHorizontalGlue(),
            back,
            pause);
    tools.add(Ui.column(0, PaneContent.bar(row), search));
    updateControls();
  }

  void bindReviewActions(ActionContext actions, Runnable open, Runnable pauseReview) {
    this.pauseReview = pauseReview;
    openSource.addActionListener(e -> {
      if (display instanceof Review) open.run();
    });
    chat.addActionListener(e -> {
      if (display instanceof Review) actions.run(RETURN_TO_CHAT);
    });
    pause.addActionListener(e -> {
      if (display instanceof Review) leave();
    });
    card.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
        .put(KeyStroke.getKeyStroke("ESCAPE"), "pauseComparison");
    card.getActionMap()
        .put(
            "pauseComparison",
            new AbstractAction() {
              @Override
              public void actionPerformed(ActionEvent event) {
                escape(actions);
              }
            });
  }

  private void escape(ActionContext actions) {
    if (display instanceof Finding) actions.run(CLOSE_FINDING_FIX);
    else if (comparing() && search.isVisible()) closeSearch();
    else leave();
  }

  void reviewAvailability(
      @Nullable String source, @Nullable String conversation, boolean hasConversation) {
    Buttons.block(openSource, source);
    this.hasConversation = hasConversation;
    updateControls();
    Buttons.block(chat, conversation);
    if (conversation == null) chat.setToolTipText("Return to conversation");
  }

  void reviewDiff(@Nullable JComponent body) {
    if (disposed) return;
    if (body == null) {
      if (display instanceof Review) show(Authoring.INSTANCE);
      return;
    }
    if (display instanceof Review review && review.body() == body) return;
    if (display instanceof Finding finding && !yieldToReview(finding)) return;
    show(new Review(body));
  }

  private boolean yieldToReview(Finding finding) {
    long before = revision;
    finding.leave();
    // Yield can publish a newer comparison. The expected close takes just one transition.
    return isCurrent(before) && display == finding
        || isCurrent(before + 1) && display == Authoring.INSTANCE;
  }

  boolean showFinding(JComponent body, Runnable leave) {
    if (disposed || comparing()) return false;
    show(new Finding(body, leave));
    return true;
  }

  void closeFinding(JComponent body) {
    if (!disposed && display instanceof Finding finding && finding.body() == body)
      show(Authoring.INSTANCE);
  }

  long beginDiskRead() {
    return ++revision;
  }

  boolean isCurrent(long expected) {
    return !disposed && revision == expected;
  }

  void showDisk(String path, String draft, DiskSnapshot snapshot) {
    if (disposed || comparing()) return;
    long opened = show(new Disk(new DiffView(path, snapshot.text(), draft), snapshot));
    SwingUtilities.invokeLater(() -> {
      if (isCurrent(opened) && text != null) FocusReturn.request(text);
    });
    owner.stateChanged();
  }

  void refreshDisk() {
    if (!(display instanceof Disk disk)) return;
    var snapshot = disk.snapshot();
    var matching =
        owner.isCurrentDraft(snapshot.draft())
            ? snapshot.atObservation(owner.diskObservation())
            : null;
    if (matching == null) closeDisk(hasFocus(focusOwner()));
    else if (matching != snapshot) display = new Disk(disk.body(), matching);
  }

  private void closeDisk(boolean returnFocus) {
    if (disposed || !(display instanceof Disk)) return;
    long returned = show(Authoring.INSTANCE);
    if (returnFocus && isCurrent(returned)) {
      var source = owner.selectedEditor();
      if (source != null) FocusReturn.request(source.area());
    }
    if (!disposed) owner.stateChanged();
  }

  void leave() {
    if (disposed) return;
    switch (display) {
      case Authoring ignored -> {}
      case Review ignored -> pauseReview.run();
      case Finding finding -> finding.leave();
      case Disk ignored -> closeDisk(true);
    }
  }

  boolean leaveBeforeNextTab(int tabCount) {
    if (!comparing() || display instanceof Disk && tabCount > 1) return false;
    leave();
    return true;
  }

  private long show(Display next) {
    long visit = ++revision;
    var previous = display;
    var focus = focusOwner();
    var oldBody = previous.body();
    var body = next.body();
    boolean replacingFocusedBody = inside(focus, oldBody) && body != null;
    display = next;
    if (oldBody != null) card.remove(oldBody);
    if (previous instanceof Disk || next instanceof Disk) resetSearch();
    text = next instanceof Finding ? null : textIn(body);
    boolean hidingSearch = comparing() && !(next instanceof Finding) && hideSearchWithoutText();
    search.documentChanged();
    updateControls();
    if (body != null) card.add(body, BorderLayout.CENTER);
    layout.show(cards, comparing() ? "comparison" : "authoring");
    cards.revalidate();
    cards.repaint();
    owner.caretVisibilityChanged();
    if (!isCurrent(visit)) return visit;
    if (!comparing()) revealSourceAfterLayout(visit);
    else if (replacingFocusedBody || hidingSearch && inside(focus, search)) focus();
    return visit;
  }

  private boolean hideSearchWithoutText() {
    if (text != null || !search.isVisible()) return false;
    search.setVisible(false);
    return true;
  }

  private void updateControls() {
    boolean disk = display instanceof Disk;
    tools.setVisible(!(display instanceof Finding));
    find.setEnabled(text != null);
    openSource.setVisible(!disk);
    chat.setVisible(!disk && hasConversation);
    pause.setVisible(!disk);
    back.setVisible(disk);
    versions.setVisible(disk);
  }

  /// CardLayout exposes the source before the resized viewport is laid out. A queued reveal belongs
  /// to this return and caret, even if another comparison opens and closes first.
  private void revealSourceAfterLayout(long visit) {
    var source = owner.sourceRevision();
    var editor = source.editor();
    if (editor == null) return;
    SwingUtilities.invokeLater(() -> {
      if (!sourceReturnCurrent(visit, source)) return;
      var window = SwingUtilities.getWindowAncestor(cards);
      if (window != null) window.validate();
      if (sourceReturnCurrent(visit, source) && (window == null || editor.area().isShowing()))
        owner.revealCaret();
    });
  }

  private boolean sourceReturnCurrent(long visit, SourceRevision source) {
    return isCurrent(visit) && source.equals(owner.sourceRevision());
  }

  boolean comparing() {
    return display != Authoring.INSTANCE;
  }

  boolean hasFocus(@Nullable Component focus) {
    return comparing() && inside(focus, card);
  }

  boolean focus() {
    if (!comparing()) return false;
    if (display instanceof Finding finding) DockHost.focusIn(finding.body());
    else if (text != null) text.requestFocusInWindow();
    else if (chat.isVisible() && Buttons.acts(chat)) chat.requestFocusInWindow();
    else pause.requestFocusInWindow();
    return true;
  }

  private static Component focusOwner() {
    return KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
  }

  private static boolean inside(@Nullable Component focus, @Nullable JComponent surface) {
    return focus != null && surface != null && SwingUtilities.isDescendingFrom(focus, surface);
  }

  boolean canSearch() {
    return text != null;
  }

  void showFind() {
    if (canSearch()) search.showFind();
  }

  void resetReviewSearch() {
    // Review can end while a disk comparison is using the same search controls.
    if (!(display instanceof Disk)) resetSearch();
  }

  private void resetSearch() {
    search.setVisible(false);
    search.setQuery("");
  }

  private void closeSearch() {
    search.setVisible(false);
    focus();
  }

  @Nullable RSyntaxTextArea text() {
    return text;
  }

  OptionalInt reviewAfterLine(String path) {
    if (!(display instanceof Review) || text == null) return OptionalInt.empty();
    var diff = (DiffView) SwingUtilities.getAncestorOfClass(DiffView.class, text);
    return diff == null ? OptionalInt.empty() : diff.afterLine(path);
  }

  private static @Nullable RSyntaxTextArea textIn(@Nullable Component part) {
    if (part instanceof RSyntaxTextArea area) return area;
    if (part instanceof Container container)
      for (var child : container.getComponents()) {
        var area = textIn(child);
        if (area != null) return area;
      }
    return null;
  }

  void dispose() {
    disposed = true;
    search.disposeSearch();
  }

  record DiskSnapshot(ReloadGuard draft, @Nullable DiskConflict observation, String text) {
    @Nullable DiskSnapshot atObservation(@Nullable DiskConflict latest) {
      if (latest == observation) return this;
      // Save can see the new bytes before the watcher. Once matched, even another observation
      // with identical text belongs to a different disk change.
      boolean awaitingObservation = observation == null || !observation.text().equals(text);
      return awaitingObservation && latest != null && latest.text().equals(text)
          ? new DiskSnapshot(draft, latest, text)
          : null;
    }
  }

  private sealed interface Display permits Authoring, Review, Finding, Disk {
    @Nullable JComponent body();
  }

  private enum Authoring implements Display {
    INSTANCE;

    @Override
    public @Nullable JComponent body() {
      return null;
    }
  }

  private record Review(JComponent body) implements Display {}

  private static final class Finding implements Display {
    private final JComponent body;
    private final Runnable onLeave;
    private boolean leaving;

    Finding(JComponent body, Runnable onLeave) {
      this.body = Objects.requireNonNull(body);
      this.onLeave = Objects.requireNonNull(onLeave);
    }

    @Override
    public JComponent body() {
      return body;
    }

    void leave() {
      // A yield may publish another Review before it finishes closing the finding.
      if (leaving) return;
      leaving = true;
      try {
        onLeave.run();
      } finally {
        leaving = false;
      }
    }
  }

  private record Disk(DiffView body, DiskSnapshot snapshot) implements Display {}
}
