package org.assemblyengine.studio.workspace;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.HeadlessException;
import java.awt.KeyboardFocusManager;
import java.awt.LayoutManager;
import java.awt.Point;
import java.awt.RenderingHints;
import java.awt.Toolkit;
import java.awt.datatransfer.DataFlavor;
import java.awt.event.ActionEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JTabbedPane;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.event.PopupMenuEvent;
import javax.swing.event.PopupMenuListener;
import javax.swing.text.BadLocationException;
import javax.swing.text.DefaultCaret;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.KeyBindings;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.checkpoint.CheckpointStore;
import org.assemblyengine.studio.checkpoint.RestoreConflict;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.diagnostics.StudioDiagnostics;
import org.assemblyengine.studio.diagnostics.StudioDiagnostics.Interaction;
import org.assemblyengine.studio.diff.DiffView;
import org.assemblyengine.studio.diff.TextPatch;
import org.assemblyengine.studio.documents.ReviewDraft;
import org.assemblyengine.studio.documents.StudioDocument;
import org.assemblyengine.studio.documents.StudioDocument.ReloadSnapshot;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.editor.AeEditor;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.proposal.Proposal;
import org.assemblyengine.studio.proposal.SolverOffer;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.serve.WorkspaceEdit.Position;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Banner;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.EmptyState;
import org.assemblyengine.studio.ui.FocusReturn;
import org.assemblyengine.studio.ui.PaneContent;
import org.assemblyengine.studio.ui.ProblemDetails;
import org.assemblyengine.studio.ui.Progress;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Tabs;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.workspace.EditorBuffer.ReloadGuard;
import org.assemblyengine.studio.workspace.EditorBuffer.ReloadState;
import org.assemblyengine.studio.workspace.EditorLanguageActions.PositionalAction;
import org.assemblyengine.studio.workspace.EditorNavigation.Destination;
import org.assemblyengine.studio.workspace.EditorNavigation.Location;
import org.assemblyengine.studio.workspace.EditorOpen.History;
import org.assemblyengine.studio.workspace.EditorOpen.Jump;
import org.assemblyengine.studio.workspace.EditorOpen.Outcome;
import org.assemblyengine.studio.workspace.EditorOpen.Rename;
import org.assemblyengine.studio.workspace.EditorOpen.Request;
import org.assemblyengine.studio.workspace.EditorOpen.Restoration;
import org.assemblyengine.studio.workspace.EditorOpen.Restore;
import org.assemblyengine.studio.workspace.EditorOpen.Visit;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextAreaEditorKit;

/// The editor area: one tab per open design file.
///
/// Each tab has a breadcrumb of the element under the caret, taken from the language server's
/// elements, and a slot for the banner the server's state calls for. A file opens at most once:
/// opening it again selects its tab.
final class EditorPanel extends ToolWindow {
  private static final List<EditorPanel> OPEN_EDITORS =
      new java.util.concurrent.CopyOnWriteArrayList<>();

  static List<org.assemblyengine.studio.extensions.ExtensionRecovery.Copy> allRecoverySnapshots() {
    return OPEN_EDITORS.stream().flatMap(editor -> editor.recoverySnapshots().stream()).toList();
  }

  private final DemoSite site;
  private final LanguageServer lsp;
  private final EditorLanguageActions language;
  private final JTabbedPane tabs = Tabs.create();
  private final java.awt.CardLayout contentCards = new java.awt.CardLayout();
  private final JPanel content = new StudioPanel(contentCards);
  private final javax.swing.JButton openDesign =
      Buttons.secondary("Go to file…", Buttons.Height.COMPACT);
  private final EditorSearch search = new EditorSearch(this::searchArea, this::closeSearch);
  private final SessionOperations operations;
  private final EditorFileQueue fileQueue;
  private final EditorFileOperations fileOperations;
  private final EditorElementRename elementRename;
  private boolean disposeRequested;
  private boolean disposed;
  private boolean busy;
  private boolean softWrap;
  private final EditorNavigation navigation = new EditorNavigation();
  private Runnable stateChanged = () -> {};
  private Runnable placeChanged = () -> {};
  private Restoration tabRestoration;
  private ActionContext actionContext;
  private SourceMenu actionSource;
  private Tab selectedTab;
  private final EditorOpenDelivery openDelivery;
  private Consumer<Runnable> diagnosticDelivery;
  private java.awt.Window focusWindow;
  private final java.awt.event.WindowFocusListener followDiskOnFocus =
      new java.awt.event.WindowAdapter() {
        @Override
        public void windowGainedFocus(java.awt.event.WindowEvent event) {
          followDisk();
        }
      };

  /// The open files, in the same order as `tabs`, so a tab index is also an index here.
  private final List<Tab> openTabs = new ArrayList<>();

  // Save sequences check membership without walking the tab order at each write.
  private final Set<Tab> openTabMembership = new HashSet<>();

  private final List<Tab> orderedTabs = Collections.unmodifiableList(openTabs);

  private final List<Tab> removedTabs = new ArrayList<>();
  private final EditorEditingState editing;

  List<org.assemblyengine.studio.extensions.ExtensionRecovery.Copy> recoverySnapshots() {
    return editing.recoverySnapshots();
  }

  private final Consumer<String> caretStatus;
  private Consumer<String> caretPosition;
  private final Function<Path, JComponent> bannerFor;
  private BiConsumer<String, CaretSelection> elementAtCaret = (name, source) -> {};
  private LongSupplier elementSelectionRevision = () -> 0;
  private Consumer<Path> selectedFileChanged = file -> {};

  /// The settings files edits made here created, which an edit that empties one removes again.
  private final Set<Path> createdSettings = java.util.concurrent.ConcurrentHashMap.newKeySet();

  private final DesignHistory designHistory =
      new DesignHistory(
          this::openEditor,
          () -> stateChanged.run(),
          this::historyBusyReason,
          this::reportHistory,
          this::historySavedText,
          this::confirmHistoryUndo,
          this::confirmHistoryDiscard);
  private Consumer<DialogScaffold> historyConfirmation =
      sheet -> {
        if (java.awt.GraphicsEnvironment.isHeadless()) sheet.dismiss();
        else sheet.show(this, "Undo design edit");
      };
  private final JPanel editorCards = new StudioPanel(new java.awt.CardLayout());
  private final JPanel authoring = new StudioPanel(new BorderLayout());
  private final JPanel comparisonCard = new StudioPanel(new BorderLayout());
  private final JPanel comparisonTools = new StudioPanel(new BorderLayout());
  private final javax.swing.JButton comparisonFind = Buttons.quiet("Find", Buttons.Height.COMPACT);
  private final javax.swing.JButton comparisonSource =
      Buttons.quiet("Open source", Buttons.Height.COMPACT);
  private final javax.swing.JButton comparisonChat = Buttons.quiet("Chat", Buttons.Height.COMPACT);
  private final JLabel comparisonVersions = Ui.small("From disk to your draft", "text-secondary");
  private final javax.swing.JButton comparisonBack =
      Buttons.quiet("Back to editor", Buttons.Height.COMPACT);
  private final javax.swing.JButton comparisonPause =
      Buttons.quiet(
          org.assemblyengine.studio.ui.Icons.get("close"),
          "Pause comparison",
          Buttons.Height.COMPACT);
  private org.fife.ui.rsyntaxtextarea.RSyntaxTextArea comparisonText;
  private final EditorSearch comparisonSearch =
      new EditorSearch(() -> comparisonText, this::closeComparisonSearch);
  private JComponent comparison;
  private Runnable pauseComparison = () -> {};
  private Runnable leaveFindingComparison;
  private DiskComparison diskComparison;
  private boolean hasComparisonConversation;
  private long comparisonRevision;

  private record DiskComparison(
      ReloadGuard draft, EditorBuffer.DiskConflict observation, String diskText) {
    DiskComparison atObservation(EditorBuffer.DiskConflict latest) {
      if (latest == observation) return this;
      // Save can see a new version before the watcher. Once the watcher catches up, only that
      // observation belongs to this comparison, even if a later observation has the same text.
      boolean awaitingObservation = observation == null || !observation.text().equals(diskText);
      return awaitingObservation && latest != null && latest.text().equals(diskText)
          ? new DiskComparison(draft, latest, diskText)
          : null;
    }
  }

  void reviewDiff(JComponent next) {
    if (leaveFindingComparison != null) {
      if (next == null) return;
      leaveFindingComparison.run();
    }
    if (diskComparison != null) {
      if (next == null) return;
      diskComparison = null;
      resetComparisonSearch();
    }
    showComparison(next);
  }

  /// Comparisons share the editor's comparison card. A finding can claim only the source card, and
  /// its close cannot clear a comparison now belonging to Review.
  boolean showFindingComparison(JComponent owner, Runnable leave) {
    if (comparing()) return false;
    leaveFindingComparison = leave;
    showComparison(owner);
    return true;
  }

  void closeFindingComparison(JComponent owner) {
    if (leaveFindingComparison == null || comparison != owner) return;
    leaveFindingComparison = null;
    showComparison(null);
  }

  private void leaveComparison() {
    if (diskComparison != null) closeDiskComparison(true);
    else if (leaveFindingComparison != null) leaveFindingComparison.run();
    else pauseComparison.run();
  }

  private void showComparison(JComponent next) {
    if (comparison == next) return;
    long revision = ++comparisonRevision;
    var focus = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
    boolean replacingFocusedDiff =
        next != null
            && comparison != null
            && focus != null
            && SwingUtilities.isDescendingFrom(focus, comparison);
    if (comparison != null) comparisonCard.remove(comparison);
    comparison = next;
    boolean finding = leaveFindingComparison != null;
    boolean hidingSearch = !finding && updateComparisonTools(next);
    comparisonTools.setVisible(!finding);
    showComparisonControls();
    if (next != null) comparisonCard.add(next, BorderLayout.CENTER);
    ((java.awt.CardLayout) editorCards.getLayout())
        .show(editorCards, next == null ? "authoring" : "comparison");
    editorCards.revalidate();
    editorCards.repaint();
    if (next == null) returnToSource(revision);
    else caretPosition.accept("");
    if (replacingFocusedDiff
        || hidingSearch
            && focus != null
            && SwingUtilities.isDescendingFrom(focus, comparisonSearch)) focusText();
  }

  private boolean updateComparisonTools(JComponent next) {
    comparisonText = textInComparison(next);
    comparisonFind.setEnabled(comparisonText != null);
    boolean hidingSearch = next != null && comparisonText == null && comparisonSearch.isVisible();
    if (hidingSearch) comparisonSearch.setVisible(false);
    comparisonSearch.documentChanged();
    return hidingSearch;
  }

  /// CardLayout can expose the source before its resized viewport has been laid out. The queued
  /// reveal belongs to this return and caret, even if another comparison opens first.
  private void returnToSource(long revision) {
    publishCaretPosition();
    var tab = current();
    if (tab == null) return;
    var location = sourceRevision();
    SwingUtilities.invokeLater(() -> {
      if (!sourceReturnCurrent(revision, location)) return;
      var window = SwingUtilities.getWindowAncestor(this);
      if (window != null) window.validate();
      if (sourceReturnCurrent(revision, location)
          && (window == null || tab.editor.area().isShowing())) revealDiagnosticCaret();
    });
  }

  private boolean sourceReturnCurrent(long revision, SourceRevision location) {
    return !disposed && revision == comparisonRevision && location.equals(sourceRevision());
  }

  private static org.fife.ui.rsyntaxtextarea.RSyntaxTextArea textInComparison(Component part) {
    if (part instanceof org.fife.ui.rsyntaxtextarea.RSyntaxTextArea area) return area;
    if (part instanceof Container container)
      for (var child : container.getComponents()) {
        var area = textInComparison(child);
        if (area != null) return area;
      }
    return null;
  }

  void comparisonActions(ActionContext actions, Runnable openSource, Runnable pause) {
    pauseComparison = pause;
    comparisonFind.putClientProperty("studio.actionId", "edit.find");
    comparisonSource.setName("openComparisonSource");
    comparisonSearch.setName("comparisonSearch");
    comparisonFind.addActionListener(e -> showFind());
    comparisonSource.addActionListener(e -> openSource.run());
    comparisonChat.putClientProperty("studio.actionId", ProposalController.RETURN_TO_CHAT);
    comparisonChat.getAccessibleContext().setAccessibleName("Return to conversation");
    comparisonChat.addActionListener(e -> actions.run(ProposalController.RETURN_TO_CHAT));
    comparisonPause.setName("pauseComparison");
    comparisonPause.addActionListener(e -> pause.run());
    comparisonBack.addActionListener(e -> closeDiskComparison(true));
    var row =
        Ui.row(
            StudioTheme.px("space-4"),
            comparisonFind,
            comparisonSource,
            comparisonChat,
            comparisonVersions,
            Box.createHorizontalGlue(),
            comparisonBack,
            comparisonPause);
    comparisonTools.add(Ui.column(0, PaneContent.bar(row), comparisonSearch));
    showComparisonControls();
    comparisonCard
        .getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
        .put(KeyStroke.getKeyStroke("ESCAPE"), "pauseComparison");
    comparisonCard
        .getActionMap()
        .put(
            "pauseComparison",
            new javax.swing.AbstractAction() {
              @Override
              public void actionPerformed(ActionEvent event) {
                if (leaveFindingComparison != null) actions.run(FindingFixPresenter.CLOSE);
                else if (comparisonSearch.isVisible()) closeComparisonSearch();
                else leaveComparison();
              }
            });
  }

  void comparisonAvailability(String source, String chat, boolean hasConversation) {
    comparisonSource.setEnabled(source == null);
    comparisonSource.setToolTipText(source);
    comparisonSource.getAccessibleContext().setAccessibleDescription(source);
    hasComparisonConversation = hasConversation;
    showComparisonControls();
    comparisonChat.setEnabled(chat == null);
    comparisonChat.setToolTipText(chat == null ? "Return to conversation" : chat);
    comparisonChat.getAccessibleContext().setAccessibleDescription(chat);
  }

  private void showComparisonControls() {
    boolean disk = diskComparison != null;
    comparisonSource.setVisible(!disk);
    comparisonChat.setVisible(!disk && hasComparisonConversation);
    comparisonPause.setVisible(!disk);
    comparisonBack.setVisible(disk);
    comparisonVersions.setVisible(disk);
  }

  void resetComparisonSearch() {
    comparisonSearch.setVisible(false);
    comparisonSearch.setQuery("");
  }

  boolean comparing() {
    return comparison != null;
  }

  OptionalInt comparisonAfterLine(String path) {
    if (comparisonText == null) return OptionalInt.empty();
    var diff = (DiffView) SwingUtilities.getAncestorOfClass(DiffView.class, comparisonText);
    return diff == null ? OptionalInt.empty() : diff.afterLine(path);
  }

  boolean comparisonHasFocus(Component focus) {
    return comparing() && focus != null && SwingUtilities.isDescendingFrom(focus, comparisonCard);
  }

  private void closeComparisonSearch() {
    comparisonSearch.setVisible(false);
    focusText();
  }

  void paneOptions(javax.swing.JComponent options) {
    tabs.putClientProperty(
        com.formdev.flatlaf.FlatClientProperties.TABBED_PANE_TRAILING_COMPONENT, options);
    Tabs.focusUnderline(tabs, false);
  }

  JComponent paneHeader() {
    return tabs;
  }

  /// @param caretStatus receives editor outcomes and positions until a position sink is set
  /// @param bannerFor gives the banner a file's tab shows for the server's state, or null for none
  EditorPanel(DemoSite site, Consumer<String> caretStatus, Function<Path, JComponent> bannerFor) {
    this(site, caretStatus, bannerFor, new SessionOperations());
  }

  EditorPanel(
      DemoSite site,
      Consumer<String> caretStatus,
      Function<Path, JComponent> bannerFor,
      SessionOperations operations) {
    this(site, caretStatus, bannerFor, operations, site.lsp());
  }

  EditorPanel(
      DemoSite site,
      Consumer<String> caretStatus,
      Function<Path, JComponent> bannerFor,
      SessionOperations operations,
      LanguageServer languageServer) {
    this(site, caretStatus, bannerFor, operations, languageServer, new EditorOpenDelivery());
  }

  EditorPanel(
      DemoSite site,
      Consumer<String> caretStatus,
      Function<Path, JComponent> bannerFor,
      SessionOperations operations,
      LanguageServer languageServer,
      EditorOpenDelivery openDelivery) {
    super("editor", null, "design-file");
    this.operations = java.util.Objects.requireNonNull(operations);
    this.openDelivery = openDelivery;
    diagnosticDelivery = openDelivery::post;
    fileQueue = new EditorFileQueue(operations);
    fileOperations = new EditorFileOperations(this, fileQueue, languageServer);
    elementRename = new EditorElementRename(this, site.root(), languageServer, operations);
    this.site = site;
    editing = new EditorEditingState(site.root());
    this.lsp = languageServer;
    language =
        new EditorLanguageActions(site.root(), site.isDemo(), languageServer, new LanguageView());
    this.caretStatus = caretStatus;
    this.caretPosition = caretStatus;
    this.bannerFor = bannerFor;
    StudioTheme.bg(this, "surface-editor");
    tabs.setTabLayoutPolicy(JTabbedPane.SCROLL_TAB_LAYOUT);
    // Each open and close changes which labels are ambiguous.
    tabs.addContainerListener(
        new java.awt.event.ContainerListener() {
          public void componentAdded(java.awt.event.ContainerEvent e) {
            SwingUtilities.invokeLater(EditorPanel.this::relabelTabs);
          }

          public void componentRemoved(java.awt.event.ContainerEvent e) {
            SwingUtilities.invokeLater(EditorPanel.this::relabelTabs);
          }
        });
    tabs.addChangeListener(e -> {
      if (selectedTab != current()) {
        navigation.tabChanged();
        language.sourceChanged();
      }
      if (!navigation.changingSelection() && !disposed) {
        stopRestoringTabs();
        navigation.advance();
        rememberCurrentPosition(selectedTab);
        selectedTab = current();
        recordLocation(location(selectedTab));
      } else {
        selectedTab = current();
      }
      checkDiskComparison();
      search.documentChanged();
      caretMoved();
      selectedFileChanged.accept(currentFile());
      contentCards.show(content, tabs.getTabCount() == 0 ? "empty" : "files");
    });
    authoring.add(search, BorderLayout.NORTH);
    openDesign.setName("editorOpenDesign");
    openDesign.setEnabled(false);
    openDesign.addActionListener(
        event -> org.assemblyengine.studio.actions.MenuBars.dispatch(actionContext, "go.file"));
    var empty =
        new EmptyState(
            "design-file",
            Ui.heading("No file open"),
            Ui.small("Choose a text file from this site to start editing.", "text-secondary"),
            openDesign);
    content.add(empty, "empty");
    content.add(tabs, "files");
    contentCards.show(content, "empty");
    authoring.add(content, BorderLayout.CENTER);
    editorCards.add(authoring, "authoring");
    comparisonCard.add(comparisonTools, BorderLayout.NORTH);
    editorCards.add(comparisonCard, "comparison");
    body().add(editorCards, BorderLayout.CENTER);
    OPEN_EDITORS.add(this);
  }

  /// Runs work on the site's files on the worker the saves use, one piece at a time, and hands its
  /// result to `done` on the event thread. Closing and quitting wait for it as they do for a save.
  ///
  /// @param work runs off the event thread and must not throw
  /// @throws IllegalStateException if the site's files are locked for formatting
  <T> void siteIo(Supplier<T> work, Consumer<T> done) {
    fileQueue.submit(work, done);
  }

  void reserveSiteWrite(Consumer<SessionOperations.Token> ready) {
    operations.reserveWrite(writes(), ready);
  }

  SessionOperations.Activity writes() {
    return fileQueue.writes();
  }

  enum SaveCompletion {
    COMPLETE,
    NEWER_EDITS,
    NOT_STARTED
  }

  record SaveOutcome(
      Path path,
      StudioDocument.SaveResult result,
      IOException error,
      String snapshot,
      SaveCompletion completion,
      StudioDocument.SaveConflict conflict) {
    SaveOutcome(
        Path path,
        StudioDocument.SaveResult result,
        IOException error,
        String snapshot,
        SaveCompletion completion) {
      this(path, result, error, snapshot, completion, null);
    }

    SaveOutcome(Path path, StudioDocument.SaveResult result, IOException error) {
      this(path, result, error, null, SaveCompletion.COMPLETE);
    }
  }

  void saveDeliveryForTest(Consumer<Runnable> delivery) {
    fileOperations.saveDeliveryForTest(delivery);
  }

  void diagnosticDeliveryForTest(Consumer<Runnable> delivery) {
    diagnosticDelivery = delivery;
  }

  void reloadDeliveryForTest(Consumer<Runnable> delivery) {
    fileOperations.reloadDeliveryForTest(delivery);
  }

  void onStateChanged(Runnable listener) {
    stateChanged = listener;
  }

  void onExternalReload(java.util.function.BiConsumer<Path, String> listener) {
    fileOperations.onExternalReload(listener);
  }

  /// Calls `listener` whenever the files open, the selected tab or a caret may have changed, which
  /// is more often than they do. A later call replaces the listener.
  void onPlaceChanged(Runnable listener) {
    placeChanged = listener;
  }

  // Review already reports an agent turn's writes against the builder's edits.
  private java.util.function.BooleanSupplier diskOwnedElsewhere = () -> false;
  private Consumer<SiteDiskChange> siteDiskChanged = change -> {};

  /// Reports editor disk activity on the event thread.
  void onSiteDiskChange(Consumer<SiteDiskChange> listener) {
    siteDiskChanged = listener;
  }

  void recheckSiteFiles() {
    siteDiskChanged.accept(SiteDiskChange.Recheck.REQUIRED);
  }

  void recheckSiteFiles(List<Path> paths) {
    siteDiskChanged.accept(new SiteDiskChange.Recheck(paths));
  }

  private void publishDiskWrites(List<Path> paths) {
    if (!paths.isEmpty()) siteDiskChanged.accept(new SiteDiskChange.Written(paths));
  }

  void diskOwnedElsewhere(java.util.function.BooleanSupplier owned) {
    diskOwnedElsewhere = owned;
  }

  boolean diskOwnedElsewhere() {
    return diskOwnedElsewhere.getAsBoolean();
  }

  // Another program may write a file while Studio is in the background without the watcher
  // noticing in time, so coming back to the window checks the open files too.
  @Override
  public void addNotify() {
    super.addNotify();
    var window = SwingUtilities.getWindowAncestor(this);
    if (window == focusWindow) return;
    if (focusWindow != null) focusWindow.removeWindowFocusListener(followDiskOnFocus);
    focusWindow = window;
    if (window != null) window.addWindowFocusListener(followDiskOnFocus);
  }

  @Override
  public void removeNotify() {
    if (focusWindow != null) focusWindow.removeWindowFocusListener(followDiskOnFocus);
    focusWindow = null;
    super.removeNotify();
  }

  /// The open files in tab order with each caret, and the selected one, as a site remembers them. A
  /// file that is not a path inside the site is left out.
  SiteState.Tabs places() {
    var open = new ArrayList<SiteState.OpenTab>();
    for (var tab : openTabs) {
      var place = location(tab);
      var file = siteRelative(tab.editor.file());
      if (place == null || file == null) continue;
      try {
        open.add(new SiteState.OpenTab(file, place.line(), place.column()));
      } catch (IllegalArgumentException unrememberable) {
        // A path with an odd name is not worth a tab's place in the state.
      }
    }
    var selected = current();
    return new SiteState.Tabs(open, selected == null ? null : siteRelative(selected.editor.file()));
  }

  private String siteRelative(Path file) {
    var relative = file.isAbsolute() ? site.root().relativize(file) : file;
    if (relative.isAbsolute() || relative.startsWith("..")) return null;
    var parts = new ArrayList<String>();
    relative.forEach(part -> parts.add(part.toString()));
    return String.join("/", parts);
  }

  /// Whether files are still being opened by [#restore].
  boolean restoring() {
    return restoring(tabRestoration) && !tabRestoration.failed();
  }

  /// Whether a file is being read for a tab that is not open yet.
  boolean opening() {
    return navigation.opening();
  }

  /// Until the restore succeeds or the builder navigates, a partial tab list cannot replace the
  /// last complete state. A failed read remains eligible for retry without losing the other tabs.
  SiteState.Tabs rememberedPlaces(SiteState.Tabs previous) {
    return opening() || restoring(tabRestoration) ? previous : places();
  }

  /// Opens the saved tabs one at a time and selects the saved active tab when they are all open. A
  /// failed open pauses the sequence so Retry can resume it at the same tab.
  void restore(SiteState.Tabs saved, Runnable done) {
    if (saved.open().isEmpty() || disposed) {
      done.run();
      return;
    }
    stopRestoringTabs();
    tabRestoration = new Restoration(saved, navigation.intent(), done);
    restoreNext(tabRestoration);
  }

  private boolean restoring(Restoration restoration) {
    return restoration != null
        && tabRestoration == restoration
        && !disposed
        && !disposeRequested
        && navigation.current(restoration.intent());
  }

  private void stopRestoringTabs() {
    var restore = tabRestoration;
    if (restore == null) return;
    tabRestoration = null;
    if (restore.loading() != null) navigation.finishLoading(restore.loading());
    placeChanged.run();
  }

  private void restoreNext(Restoration restoration) {
    if (!restoring(restoration)) return;
    if (!restoration.complete()) {
      openLocation(new OpenAttempt(restoration.next(), restoration.intent()));
      return;
    }
    var tab = restoration.active().map(this::openTab).orElse(null);
    long selection = tab == null ? navigation.selectionRevision() : selectLocationTab(tab);
    boolean arrived = restoring(restoration) && selection == navigation.selectionRevision();
    if (tabRestoration == restoration) stopRestoringTabs();
    if (arrived
        && tabRestoration == null
        && !disposed
        && navigation.current(restoration.intent())
        && selection == navigation.selectionRevision()) restoration.done();
  }

  int usableHeight() {
    int minimum = getMinimumSize().height + 4 * StudioTheme.px("row-height");
    var tab = current();
    if (tab == null) return minimum;
    doLayout();
    body().doLayout();
    tabs.doLayout();
    tab.doLayout();
    var component = tab.editor.component();
    if (component instanceof Container container) container.doLayout();
    var viewport =
        SwingUtilities.getAncestorOfClass(javax.swing.JViewport.class, tab.editor.area());
    if (viewport == null) return minimum;
    return Math.max(minimum, getHeight() + 4 * StudioTheme.px("row-height") - viewport.getHeight());
  }

  boolean softWrap() {
    return softWrap;
  }

  void setSoftWrap(boolean enabled) {
    if (softWrap == enabled) return;
    softWrap = enabled;
    for (var tab : openTabs) tab.editor.area().setLineWrap(enabled);
    for (var tab : removedTabs) tab.editor.area().setLineWrap(enabled);
  }

  /// Why Show source change cannot run, or null when a change is outside the editor view.
  String sourceChangeUnavailableReason() {
    var tab = current();
    return tab == null
        ? "No source change is outside the editor view."
        : tab.changes.revealUnavailableReason();
  }

  void revealSourceChange() {
    var tab = current();
    if (tab != null) tab.changes.reveal();
  }

  void bindActions(ActionContext context) {
    actionContext = context;
    openDesign.setEnabled(true);
    openTabs.forEach(tab -> installActionBindings(tab.editor));
  }

  private void installActionBindings(AeEditor editor) {
    if (editor.isDesignFile()) {
      editor.guardedHoverRequests(offset ->
          actionContext == null || actionContext.unavailableReason("go.hover") == null
              ? language.pointerHover(editor, offset)
              : null);
    }
    if (actionContext == null) return;
    var area = editor.area();
    KeyBindings.install(area, JComponent.WHEN_FOCUSED, actionContext);
    editor.contextMenu((offset, point) -> contextMenuAt(editor, offset, point));
    var forward =
        new HashSet<>(area.getFocusTraversalKeys(KeyboardFocusManager.FORWARD_TRAVERSAL_KEYS));
    forward.remove(KeyStroke.getKeyStroke("ctrl TAB"));
    area.setFocusTraversalKeys(KeyboardFocusManager.FORWARD_TRAVERSAL_KEYS, forward);
  }

  JPopupMenu contextMenuAt(AeEditor editor, int offset, Point point) {
    return new SourceMenu(editor, offset, point);
  }

  private static int actionLine(AeEditor editor, int offset) {
    return editor.area().getDocument().getDefaultRootElement().getElementIndex(offset);
  }

  /// Dispatch through this menu uses the clicked position, even if the caret is at the other end of
  /// a selection. Keyboard and palette commands retain their normal source.
  private final class SourceMenu extends JPopupMenu implements ActionContext, PopupMenuListener {
    private final AeEditor editor;
    private final int offset;
    private final long editRevision;
    private final EditorLanguageActions.Menu query;

    SourceMenu(AeEditor editor, int offset, Point point) {
      this.editor = editor;
      this.offset = offset;
      var tab = current();
      editRevision = tab == null ? -1 : tab.buffer.editRevision();
      query = editor.isDesignFile() ? language.menu(editor, offset, point) : null;
      addPopupMenuListener(this);
      group("edit.undo", "edit.redo");
      group("edit.cut", "edit.copy", "edit.paste", "edit.select-all");
      if (!editor.isDesignFile()) return;
      group("go.definition", "go.references", "go.hover");
      group("edit.toggle-comment", "edit.format-document");
      if (editor.hasFindingAt(actionLine(editor, offset)))
        group("finding.open-line", "go.next-finding", "go.prev-finding");
      if (editorElementAt(editor, offset).isPresent()) group("go.select-element-in-preview");
    }

    private void group(String... ids) {
      if (getComponentCount() > 0) addSeparator();
      for (var id : ids) {
        var item = MenuBars.contextItem(id, this, editor.area());
        add(item);
        var action = PositionalAction.fromId(id);
        if (item.isEnabled() && query != null && action != null) query.probe(action, item);
      }
    }

    @Override
    public String unavailableReason(String id) {
      var tab = current();
      if (disposed
          || tab == null
          || tab.editor != editor
          || tab.buffer.editRevision() != editRevision)
        return "The editor has changed. Open the menu again.";
      var action = PositionalAction.fromId(id);
      if (query != null && action != null) {
        var reason = query.unavailableReason(action);
        if (reason != null) return reason;
      }
      var previous = actionSource;
      actionSource = this;
      try {
        var reason = actionContext.unavailableReason(id);
        return reason == null && action != null && query == null
            ? "The editor has changed. Open the menu again."
            : reason;
      } finally {
        actionSource = previous;
      }
    }

    @Override
    public void run(String id) {
      var previous = actionSource;
      actionSource = this;
      try {
        actionContext.run(id);
      } finally {
        actionSource = previous;
      }
    }

    @Override
    public String commandLine(String id) {
      return actionContext.commandLine(id);
    }

    @Override
    public void status(String text) {
      actionContext.status(text);
    }

    @Override
    public void popupMenuWillBecomeVisible(PopupMenuEvent event) {}

    @Override
    public void popupMenuWillBecomeInvisible(PopupMenuEvent event) {
      if (query != null) query.dismiss();
    }

    @Override
    public void popupMenuCanceled(PopupMenuEvent event) {
      if (query != null) query.cancel();
    }
  }

  private BiConsumer<AeEditor, LanguageServer.Completions> completionDisplay =
      AeEditor::showCompletions;

  private BiFunction<String, List<LanguageLocation>, LanguageLocation> chooseLanguageLocation =
      (title, choices) -> LanguageLocationPicker.choose(this, title, choices);

  void languageLocationChoiceForTest(Function<List<LanguageLocation>, LanguageLocation> choice) {
    chooseLanguageLocation = (title, choices) -> choice.apply(choices);
  }

  void completionDisplayForTest(BiConsumer<AeEditor, LanguageServer.Completions> display) {
    completionDisplay = display;
  }

  private final class LanguageView implements EditorLanguageActions.View {
    @Override
    public EditorLanguageActions.Source source() {
      var tab = current();
      if (disposed || disposeRequested || tab == null || !tab.editor.isDesignFile()) return null;
      return new EditorLanguageActions.Source(
          tab.editor,
          tab.buffer.editRevision(),
          tab.buffer.caretRevision(),
          navigation.generation(),
          !navigation.opening() && !fileOperationBlocked());
    }

    @Override
    public void showCompletions(AeEditor editor, LanguageServer.Completions completions) {
      completionDisplay.accept(editor, completions);
    }

    @Override
    public LanguageLocation chooseLocation(String title, List<LanguageLocation> choices) {
      return chooseLanguageLocation.apply(title, choices);
    }

    @Override
    public void open(EditorLanguageActions.Jump jump) {
      navigation.advance();
      openLocation(new EditorOpen.Language(jump));
    }

    @Override
    public void status(String message) {
      caretStatus.accept(message);
    }

    @Override
    public void showProblem(EditorLanguageActions.Problem problem) {
      showEditorProblem(
          EditorPanel.this,
          problem.title(),
          problem.headline(),
          null,
          problem.details(),
          problem.actionId(),
          problem.retry());
    }
  }

  void complete() {
    language.complete();
  }

  private EditorLanguageActions.Menu clickedLanguageMenu() {
    return actionSource == null ? null : actionSource.query;
  }

  void hover() {
    language.hover(clickedLanguageMenu());
  }

  void definition() {
    language.navigate(PositionalAction.DEFINITION, clickedLanguageMenu());
  }

  void references() {
    language.navigate(PositionalAction.REFERENCES, clickedLanguageMenu());
  }

  void formatDocument() {
    var snapshot = language.begin();
    if (snapshot == null) return;
    snapshot.request(
        "edit.format-document",
        "textDocument/formatting",
        Map.of("options", Map.of("tabSize", 2, "insertSpaces", true)),
        value -> {
          if (!canEdit(current())) return;
          if (!(value instanceof List<?> edits)
              || edits.size() != 1
              || !(edits.get(0) instanceof Map<?, ?> edit)
              || !(edit.get("newText") instanceof String text)) return;
          var range = LanguageRange.read(edit.get("range"));
          if (range == null
              || !range.fits(snapshot.text())
              || range.start().offsetIn(snapshot.text()) != 0
              || range.end().offsetIn(snapshot.text()) != snapshot.text().length()) return;
          replaceChangedMiddle(snapshot.editor().area(), snapshot.text(), text);
        });
  }

  void applyFindingFix(LanguageServer.Diagnostic diagnostic) {
    var snapshot = language.begin();
    var file = FindingFix.file(diagnostic);
    if (snapshot == null
        || !canEdit(current())
        || !lsp.diagnostics().contains(diagnostic)
        || !Objects.equals(file, currentFile())
        || diagnostic.fixTitle().isBlank()) return;
    var stamp = FindingFix.Check.capture(lsp);
    var target =
        new FindingFixTarget(
            file, snapshot.text(), null, stamp.versions().get(diagnostic.file()), sourceRevision());
    var catalog = lsp.catalog(diagnostic.code());
    BooleanSupplier active =
        () ->
            snapshot.current()
                && stamp.equals(FindingFix.Check.capture(lsp))
                && catalog.equals(lsp.catalog(diagnostic.code()))
                && lsp.diagnostics().contains(diagnostic);
    snapshot.request(
        "finding.fix",
        "textDocument/codeAction",
        Map.of("range", FindingFix.range(diagnostic), "context", Map.of("diagnostics", List.of())),
        reply -> applyInlineFindingFix(reply, diagnostic, target, snapshot, active));
  }

  private void applyInlineFindingFix(
      Object reply,
      LanguageServer.Diagnostic diagnostic,
      FindingFixTarget target,
      EditorLanguageActions.Request snapshot,
      BooleanSupplier active) {
    if (!active.getAsBoolean()) return;
    var offer = FindingFix.read(reply, diagnostic, site.root(), target.file());
    if (offer.fix() == null) {
      snapshot.editor().openFindingAt(diagnostic.displayRange(target.text()).line());
      caretStatus.accept(offer.reason());
      return;
    }
    try {
      offer.fix().snippets(target.text());
    } catch (IllegalArgumentException refused) {
      caretStatus.accept(refused.getMessage());
      return;
    }
    applyWorkspaceEdit(
        offer.fix(),
        target,
        active,
        outcome -> {
          if (outcome instanceof WorkspaceEditApplier.Refused refused && active.getAsBoolean())
            showEditorProblem(
                this,
                "Apply finding fix",
                refused.message(),
                null,
                refused.details(),
                "finding.fix",
                () -> {
                  if (active.getAsBoolean()) applyFindingFix(diagnostic);
                });
        });
  }

  boolean ownsFindingFixSite(LanguageServer server, Path root) {
    return !disposed
        && !disposeRequested
        && !site.isDemo()
        && lsp == server
        && site.root().equals(root);
  }

  /// Identity of the selected source and its revisions. An intent can advance navigation before it
  /// reaches a destination, even while the selected tab, text and caret are still the same.
  record SourceRevision(AeEditor editor, long navigation, long selection, long edit, long caret) {
    /// Some callers have already checked ownership of an intent and only need its visible origin.
    boolean samePlace(SourceRevision other) {
      return editor == other.editor
          && selection == other.selection
          && edit == other.edit
          && caret == other.caret;
    }
  }

  SourceRevision sourceRevision() {
    var tab = current();
    return new SourceRevision(
        tab == null ? null : tab.editor,
        navigation.generation(),
        navigation.selectionRevision(),
        tab == null ? 0 : tab.buffer.editRevision(),
        tab == null ? 0 : tab.buffer.caretRevision());
  }

  record FindingFixTarget(
      Path file,
      String text,
      FindingFix.SavedText disk,
      Integer version,
      SourceRevision selection) {}

  /// Only the verified tab is available to the applier during the first write. Returning a buffer
  /// even if that tab closed makes the edit fail closed instead of falling back to the saved file.
  void applyWorkspaceEdit(
      FindingFix fix,
      FindingFixTarget target,
      BooleanSupplier active,
      Consumer<WorkspaceEditApplier.Outcome> done) {
    var tab = openTab(target.file());
    if (!canEdit(tab) || target.version() == null || !active.getAsBoolean()) {
      done.accept(
          new WorkspaceEditApplier.Refused("The design file is no longer ready for this fix."));
      return;
    }
    BooleanSupplier verified =
        () ->
            !disposeRequested
                && active.getAsBoolean()
                && target.selection().equals(sourceRevision())
                && tab.editor.area().getText().equals(target.text())
                && target.version().equals(lsp.fileVersions().get(SitePath.slashed(target.file())));
    var buffer = new FindingFixBuffer(tab, new FindingFixGuard(verified, target.disk()));
    // A finding fix can empty an open buffer. The settings cleanup used by drawings may delete
    // a file, so this transaction has no settings files eligible for cleanup.
    var applier = new WorkspaceEditApplier(site.root(), buffer::find);
    applyNamedEdit(
        fix.workspaceEdit(target.version()),
        fix.title(),
        outcome -> {
          buffer.verified = null;
          done.accept(outcome);
        },
        false,
        applier);
  }

  private record FindingFixGuard(BooleanSupplier current, FindingFix.SavedText disk) {}

  private final class FindingFixBuffer {
    private final Tab tab;
    private TabBuffer verified;

    FindingFixBuffer(Tab tab, FindingFixGuard guard) {
      this.tab = tab;
      verified = new TabBuffer(tab, null, guard);
    }

    Optional<WorkspaceEditApplier.OpenBuffer> find(Path file) {
      return onEventThread(() -> {
        if (!file.equals(tab.editor.file()))
          throw new IllegalArgumentException("A finding fix must edit its verified design file.");
        if (verified != null) return Optional.of(verified);
        // Undo and redo can use a new tab for this file, but also stay in the editor.
        return openBuffer(file).or(() -> Optional.of(new TabBuffer(tab, null)));
      });
    }
  }

  AeEditor selectedEditor() {
    var tab = current();
    return tab == null ? null : tab.editor;
  }

  // The worker edit and a synchronous finish listener's requests share both the native
  // editor compound edit and the workspace undo. Hold only affected buffers while a joined
  // request is checked off the EDT, so typing can never leak into that compound edit.
  private DrawingEdit drawingEdit;

  final class DrawingEdit {
    private final java.util.Set<Tab> held = new java.util.HashSet<>();
    private final String title;
    private WorkspaceEditApplier.Applied result;
    private int owners = 1;
    private boolean delivering;

    DrawingEdit(String title) {
      this.title = title;
    }

    void apply(WorkspaceEdit edit, Consumer<WorkspaceEditApplier.Outcome> done) {
      apply(edit, done, false);
    }

    private void apply(
        WorkspaceEdit edit, Consumer<WorkspaceEditApplier.Outcome> done, boolean printed) {
      applyWorkspaceEdit(
          edit,
          outcome -> {
            if (outcome instanceof WorkspaceEditApplier.Applied applied
                && !applied.files().isEmpty())
              result = result == null ? applied : result.followedBy(applied);
            done.accept(outcome);
          },
          this,
          printed);
    }

    void release() {
      if (--owners != 0) return;
      for (var tab : held) {
        tab.editor.area().setEditable(!disposed && !operations.formatLocked());
      }
      drawingEdit = null;
      held.clear();
      if (result != null) rememberWorkspaceEdit(title, result);
    }

    private void hold(Tab tab) {
      if (held.add(tab)) {
        tab.editor.area().setEditable(false);
      }
    }
  }

  DrawingEdit joinDrawing() {
    if (drawingEdit == null || !drawingEdit.delivering) return null;
    drawingEdit.owners++;
    return drawingEdit;
  }

  void applyDrawing(WorkspaceEdit edit, String title, Consumer<WorkspaceEditApplier.Outcome> done) {
    if (drawingEdit != null || designHistory.replaying()) {
      done.accept(new WorkspaceEditApplier.Refused("Wait for the current drawing to finish."));
      return;
    }
    var group = new DrawingEdit(title);
    drawingEdit = group;
    group.apply(
        edit,
        outcome -> {
          group.delivering = outcome instanceof WorkspaceEditApplier.Applied;
          try {
            done.accept(outcome);
          } finally {
            group.delivering = false;
            group.release();
          }
        },
        true);
  }

  /// Applies a workspace edit across the site's files as one step, with the open tabs changed by
  /// the same atomic edit a format uses and the closed files written through their documents. The
  /// edit is refused whole when an open tab has changed since it was made. `done` runs on the UI
  /// thread with the outcome, which holds the undo of the whole edit when it was applied. Call this
  /// on the UI thread.
  void applyWorkspaceEdit(WorkspaceEdit edit, Consumer<WorkspaceEditApplier.Outcome> done) {
    applyWorkspaceEdit(edit, "Edit design", done);
  }

  void applyWorkspaceEdit(
      WorkspaceEdit edit, String title, Consumer<WorkspaceEditApplier.Outcome> done) {
    applyNamedEdit(edit, title, done, false);
  }

  void applyPrintedEdit(
      WorkspaceEdit edit, String title, Consumer<WorkspaceEditApplier.Outcome> done) {
    applyNamedEdit(edit, title, done, true);
  }

  private void applyNamedEdit(
      WorkspaceEdit edit,
      String title,
      Consumer<WorkspaceEditApplier.Outcome> done,
      boolean printed) {
    applyNamedEdit(edit, title, done, printed, null);
  }

  private void applyNamedEdit(
      WorkspaceEdit edit,
      String title,
      Consumer<WorkspaceEditApplier.Outcome> done,
      boolean printed,
      WorkspaceEditApplier applier) {
    if (designHistory.replaying()) {
      done.accept(new WorkspaceEditApplier.Refused(historyBusyReason()));
      return;
    }
    Consumer<WorkspaceEditApplier.Outcome> remember =
        outcome -> {
          if (outcome instanceof WorkspaceEditApplier.Applied applied && !applied.files().isEmpty())
            rememberWorkspaceEdit(title, applied);
          done.accept(outcome);
        };
    if (applier == null) applyWorkspaceEdit(edit, remember, null, printed);
    else applyWorkspaceEdit(edit, remember, null, printed, applier, false);
  }

  /// A local proposal owns its listed files only. Keep typing available while the worker writes
  /// them. A newer revision stays in its tab above the exact saved version.
  void saveReviewDraft(WorkspaceEdit edit, BooleanSupplier active, Consumer<ReviewDraft> done) {
    if (disposed || isBusy() || drawingEdit != null || designHistory.replaying()) {
      done.accept(
          ReviewDraft.refused(
              new WorkspaceEditApplier.Refused("Finish the current edit before starting Review.")));
      return;
    }
    var revisions = TabRevisions.capture(orderedTabs);
    var applier = new WorkspaceEditApplier(site.root(), this::openBuffer);
    busy = true;
    stateChanged.run();
    fileQueue.submit(
        () ->
            applier.saveDraft(edit, () -> onEventThread(() -> !disposed && active.getAsBoolean())),
        draft -> {
          if (disposed) return;
          if (draft.refusal().isPresent()) {
            finishFileReconciliation();
            recheckSiteFiles();
            if (draft.changed()) followDisk();
            done.accept(draft);
            return;
          }
          // The draft identifies the files to reconcile, but its result omits created folders.
          if (draft.changed()) recheckSiteFiles();
          reconcileRestoredFiles(
              RestoredFiles.from(draft),
              revisions,
              true,
              failures -> {
                finishFileReconciliation();
                if (failures.isEmpty()) done.accept(draft);
                else
                  done.accept(
                      new ReviewDraft(
                          draft.written(),
                          draft.deleted(),
                          Optional.of(
                              new WorkspaceEditApplier.Refused(
                                  "The proposal was saved, but Studio couldn’t reload "
                                      + String.join(", ", failures)))));
              });
        });
  }

  private DesignHistory.Step rememberWorkspaceEdit(
      String title, WorkspaceEditApplier.Applied edit) {
    boolean textOnly = edit.textOnly();
    var step =
        new DesignHistory.Step(
            title,
            edit.files(),
            (redo, discard, done) -> {
              formatEditing(false);
              fileQueue.submit(deliver -> {
                var result = edit.replay(redo, title);
                // An edit that made a file, as Move block does, takes it away again on undo
                // and brings it back on redo.
                var gone =
                    textOnly
                        ? List.<Path>of()
                        : edit.files().stream()
                            .filter(file ->
                                !Files.exists(site.root().resolve(file), LinkOption.NOFOLLOW_LINKS))
                            .toList();
                deliver.accept(
                    SwingUtilities::invokeLater,
                    () -> {
                      formatEditing(true);
                      if (result.refusal().isEmpty()) {
                        if (!textOnly) filesReplayed(edit.files(), gone);
                        lsp.watchedFilesChanged();
                        publishDiskWrites(result.diskWrites());
                      } else recheckSiteFiles();
                      done.accept(result.refusal().orElse(null));
                    });
              });
            },
            () -> {},
            textOnly,
            null);
    designHistory.remember(step);
    return step;
  }

  /// Tells the engine and the site's file list of the files an undo or redo removed or made. The
  /// list kept a file the undo of Move block removed, so moving the block again offered that file,
  /// and the move was refused because the file was gone.
  private void filesReplayed(List<Path> files, List<Path> gone) {
    for (var tab : List.copyOf(openTabs)) if (gone.contains(tab.editor.file())) removeTab(tab);
    boolean listed = false;
    for (var file : files) {
      if (gone.contains(file)) {
        designHistory.replayedRevision(file, null);
        lsp.watchedFileChanged(file, LanguageServer.FileEvent.DELETED);
        listed = true;
      } else if (!site.designFiles().contains(file) && file.toString().endsWith(".ae")) {
        lsp.watchedFileChanged(file, LanguageServer.FileEvent.CREATED);
        listed = true;
      }
    }
    if (listed) siteFilesChanged.run();
  }

  private Runnable siteFilesChanged = () -> {};

  /// Sets what is told, on the event thread, when an undo or redo removed or made a file, so the
  /// site's file list is read again.
  void onSiteFilesChanged(Runnable told) {
    siteFilesChanged = told;
  }

  DesignHistory.Step rememberHistory(
      String title,
      java.util.Collection<Path> files,
      DesignHistory.Replay replay,
      Runnable discarded,
      DesignHistory.CheckDiscard checkDiscard) {
    var step = new DesignHistory.Step(title, files, replay, discarded, false, checkDiscard);
    designHistory.remember(step);
    return step;
  }

  void rememberHistory(DesignHistory.Step step, boolean alreadyUndone) {
    designHistory.remember(step, alreadyUndone);
  }

  String historyReason(DesignHistory.Step step, boolean redo) {
    return designHistory.blocked(step, redo);
  }

  java.util.concurrent.CompletableFuture<Optional<String>> replayHistory(
      DesignHistory.Step step, boolean redo) {
    return designHistory.replay(step, redo);
  }

  void dropHistory(DesignHistory.Step step) {
    designHistory.forget(step);
  }

  Map<Path, Object> historyBoundaries() {
    var marks = new HashMap<Path, Object>();
    for (var tab : openTabs) marks.put(tab.editor.file(), tab.editor.historyBoundary());
    return marks;
  }

  void coalesceAcceptedDraft(java.util.Collection<Path> changed, Map<Path, Object> boundaries) {
    for (var path : changed) {
      var current = openEditor(path);
      Object mark = boundaries.get(path);
      if (current == null || mark == null) continue;
      for (Object replaced : current.coalesceHistoryAfter(mark)) {
        if (replaced instanceof DesignHistory.Step old) designHistory.forget(old);
        else if (replaced instanceof DesignHistory.Inverse inverse)
          designHistory.forget(inverse.step());
      }
    }
  }

  private AeEditor openEditor(Path path) {
    int index = indexOf(path);
    return index < 0 ? null : openTabs.get(index).editor;
  }

  private String historySavedText(Path path) {
    int index = indexOf(path);
    return index < 0 ? null : openTabs.get(index).buffer.savedText();
  }

  void onHistoryConfirmation(Consumer<DialogScaffold> show) {
    historyConfirmation = show;
  }

  private void confirmHistoryUndo(
      String name, List<Path> files, DesignHistory.CheckDiscard check, Consumer<String> decision) {
    var saved = new HashMap<Path, String>();
    for (var path : files) saved.put(path, historySavedText(path));
    checkHistoryDecision(
        name,
        () -> {
          for (var path : files) {
            if (!StudioDocument.openInSite(site.root(), path).text().equals(saved.get(path)))
              throw new IOException(path + " changed on disk. Your changes are kept.");
          }
          if (check != null) check.check(null);
        },
        decision,
        () -> {
          String paths = String.join(", ", files.stream().map(Path::toString).toList());
          var sheet =
              new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.ORDINARY)
                  .heading("Undoing " + name + " also undoes your later typing in " + paths + ".")
                  .intro("Redo restores both the design edit and your typing.")
                  .closeLabel("Cancel")
                  .cancelByDefault();
          showUndoDecision(sheet, "Undo both", decision);
        });
  }

  private void confirmHistoryDiscard(
      String name,
      DesignHistory.Discard discard,
      DesignHistory.CheckDiscard check,
      Consumer<String> decision) {
    checkHistoryDecision(
        name,
        () -> check.check(discard),
        decision,
        () -> {
          var sheet =
              new DialogScaffold(
                      DialogScaffold.Width.COMPACT, DialogScaffold.Risk.LOCAL_DESTRUCTIVE)
                  .heading(
                      "Undo "
                          + name
                          + " and put "
                          + discard.file()
                          + " back to how it was before it?")
                  .intro("Your later changes to " + discard.file() + " will be lost.")
                  .closeLabel("Cancel");
          showUndoDecision(sheet, "Undo and discard later changes", decision);
        });
  }

  @FunctionalInterface
  private interface HistoryCheck {
    void run() throws IOException;
  }

  private void checkHistoryDecision(
      String name, HistoryCheck check, Consumer<String> decision, Runnable show) {
    fileQueue.submit(deliver -> {
      String blocker = null;
      try {
        check.run();
      } catch (IOException refused) {
        blocker = "Undo " + name + ": " + refused.getMessage();
      } catch (RuntimeException failed) {
        blocker = "Studio couldn't check the files for Undo " + name + ". Nothing changed.";
      }
      var reason = blocker;
      deliver.accept(
          SwingUtilities::invokeLater,
          () -> {
            if (disposed || reason != null) {
              decision.accept(disposed ? UNDO_CANCELED : reason);
              return;
            }
            show.run();
          });
    });
  }

  /// What an undo says when the builder dismisses its confirmation: a choice, not a refusal.
  static final String UNDO_CANCELED = "Undo canceled.";

  private void showUndoDecision(DialogScaffold sheet, String confirm, Consumer<String> decision) {
    sheet.onDismiss(() -> decision.accept(UNDO_CANCELED));
    var primary = sheet.primary(confirm);
    primary.setActionCommand("edit.undo-workspace-edit");
    primary.addActionListener(event -> {
      sheet.onDismiss(() -> {});
      sheet.dismiss();
      decision.accept(null);
    });
    historyConfirmation.accept(sheet);
  }

  private String historyBusyReason() {
    return isBusy()
            || disposed
            || drawingEdit != null
            || operations.writing()
            || designHistory.replaying()
        ? "Wait for the current file operation."
        : null;
  }

  /// A history step's problem or, for a step that names one, its outcome.
  private void reportHistory(String text) {
    if (actionContext != null) actionContext.status(text);
    else caretStatus.accept(text);
  }

  String designHistoryReason(boolean redo) {
    return designHistory.blocked(designHistory.latest(redo), redo);
  }

  String historyName(boolean redo, boolean design) {
    String verb = redo ? "Redo" : "Undo";
    String name;
    if (design) {
      var step = designHistory.latest(redo);
      name = step == null ? null : step.name;
    } else {
      var editor = selectedEditor();
      name = editor == null ? null : editor.historyName(redo);
    }
    return name == null ? verb : verb + " " + name;
  }

  /// What the status line says after the latest design step is undone or redone, or null when the
  /// step's name says it.
  String historyOutcome(boolean redo) {
    var step = designHistory.latest(redo);
    return step == null ? null : step.outcome(redo);
  }

  java.util.concurrent.CompletableFuture<Optional<String>> replayDesign(boolean redo) {
    return designHistory.replay(designHistory.latest(redo), redo);
  }

  private void applyWorkspaceEdit(
      WorkspaceEdit edit,
      Consumer<WorkspaceEditApplier.Outcome> done,
      DrawingEdit group,
      boolean printed) {
    var applier =
        new WorkspaceEditApplier(site.root(), file -> openBuffer(file, group), createdSettings);
    applyWorkspaceEdit(edit, done, group, printed, applier, true);
  }

  private void applyWorkspaceEdit(
      WorkspaceEdit edit,
      Consumer<WorkspaceEditApplier.Outcome> done,
      DrawingEdit group,
      boolean printed,
      WorkspaceEditApplier applier,
      boolean publishDiskEffects) {
    if (disposed || isBusy() || drawingEdit != group) {
      done.accept(
          new WorkspaceEditApplier.Refused(
              "Studio couldn't apply the edit while the editor was busy."));
      return;
    }
    fileQueue.submit(deliver -> {
      WorkspaceEditApplier.Outcome outcome;
      try {
        outcome = printed ? applier.applyPrinted(edit) : applier.apply(edit);
      } catch (RuntimeException e) {
        outcome =
            new WorkspaceEditApplier.Refused(
                "Studio couldn't apply the design edit.", e.toString());
      }
      var result = outcome;
      deliver.accept(
          SwingUtilities::invokeLater,
          () -> {
            if (publishDiskEffects) {
              if (result instanceof WorkspaceEditApplier.Applied applied)
                publishDiskWrites(applied.diskWrites());
              else recheckSiteFiles();
            }
            done.accept(result);
          });
    });
  }

  /// A bad choice can be repaired in its exact open buffer without printing an unbound design.
  boolean repairChoice(
      LanguageServer.Diagnostic finding,
      String member,
      String word,
      String title,
      Consumer<WorkspaceEditApplier.Outcome> done) {
    var file = Path.of(finding.file());
    if (site.isDemo() || file.startsWith(Path.of(".ae", "libraries"))) return false;
    var buffer = openBuffer(file).orElse(null);
    if (buffer == null) return false;
    var version = buffer.version();
    if (version.isEmpty()
        || !finding.currentChoice(buffer.text(), member, version.getAsLong())
        || !lsp.diagnostics().contains(finding)) return false;
    var range =
        new WorkspaceEdit.Range(
            new WorkspaceEdit.Position(finding.line(), finding.start()),
            new WorkspaceEdit.Position(finding.line(), finding.end()));
    // A choice is a bare word in the tuned syntax, so the repair writes the word itself.
    var replacement = new WorkspaceEdit.TextEdit(range, word);
    var edit =
        new WorkspaceEdit.FileEdit(
            site.root().resolve(file).toUri().toString(),
            version.getAsLong(),
            List.of(replacement));
    applyWorkspaceEdit(new WorkspaceEdit(List.of(edit)), title, done);
    return true;
  }

  /// The prompt describes the dirty files in this exact set of tab revisions. If a tab opens,
  /// closes, or changes before application, the prompt can no longer authorize the move.
  record MoveOffer(
      BlockMove.Finding finding, Path existing, TabRevisions revisions, List<Path> unsaved) {
    String unsavedNote() {
      if (unsaved.isEmpty()) return null;
      return String.join(" and ", unsaved.stream().map(SitePath::slashed).toList())
          + (unsaved.size() == 1 ? " has" : " have")
          + " unsaved edits. Moving the block saves both files, so those edits are saved too.";
    }
  }

  MoveOffer offerMove(BlockMove.Finding finding, Path existing) {
    var tabs = moveTabs(finding.file(), existing);
    return new MoveOffer(
        finding, existing, TabRevisions.capture(tabs), unsavedMoveFiles(finding.file(), existing));
  }

  private List<Path> unsavedMoveFiles(Path from, Path to) {
    var files = new ArrayList<Path>(2);
    var source = openTab(from);
    if (source != null && dirty(source)) files.add(from);
    var destination = to == null || to.equals(from) ? null : openTab(to);
    if (destination != null && dirty(destination)) files.add(to);
    return List.copyOf(files);
  }

  private List<Tab> moveTabs(Path from, Path to) {
    return openTabs.stream()
        .filter(tab -> tab.editor.file().equals(from) || tab.editor.file().equals(to))
        .toList();
  }

  void moveBlock(
      MoveOffer offer,
      BlockMove.Destination destination,
      Supplier<String> unavailable,
      Consumer<BlockMove.Outcome> done) {
    new MoveTransaction(offer, destination, unavailable, done).start();
  }

  private record MoveInputs(BlockMove.Source source, BlockMove.Source destination) {}

  /// Reads without locking tabs. Once the inputs have been checked, the participating tabs stay
  /// read-only until the applier commits or rolls back the whole edit. Saves then use only the
  /// revisions produced by that edit, while typing is available again.
  private final class MoveTransaction {
    private final MoveOffer offer;
    private final BlockMove.Destination destination;
    private final Supplier<String> unavailable;
    private final Consumer<BlockMove.Outcome> done;

    MoveTransaction(
        MoveOffer offer,
        BlockMove.Destination destination,
        Supplier<String> unavailable,
        Consumer<BlockMove.Outcome> done) {
      this.offer = offer;
      this.destination = destination;
      this.unavailable = unavailable;
      this.done = done;
    }

    void start() {
      var problem = readiness();
      if (problem != null) {
        decline(problem);
        return;
      }
      var source = openMoveInput(from());
      var target = openMoveInput(to());
      if (source != null && source.version() == null
          || target != null && target.version() == null) {
        decline("Wait for the design check to finish, then try again.");
        return;
      }
      try {
        fileQueue.read(() -> read(source, target), this::prepare);
      } catch (RuntimeException notStarted) {
        decline("Studio couldn't start the file operation. Try again.");
      }
    }

    private Path from() {
      return offer.finding().file();
    }

    private Path to() {
      return destination.file();
    }

    private String readiness() {
      var problem = unavailable.get();
      if (problem != null) return problem;
      if (site.isDemo()) return "A recorded site's files are not changed.";
      if (disposed || disposeRequested) return "This site is closed.";
      if (isBusy() || drawingEdit != null || designHistory.replaying())
        return "Wait for the current file operation.";
      if (from().equals(to())
          || !Objects.equals(offer.existing(), destination.createsFile() ? null : to()))
        return "Choose a different design file.";
      if (destination.createsFile() && openTab(to()) != null)
        return to() + " is already open. Choose another name.";
      if (!sameApprovedEdits())
        return "The open files changed. Reopen Move block to review the current edits.";
      return null;
    }

    private boolean sameApprovedEdits() {
      return offer.revisions().matchesOpenTabs(moveTabs(from(), to()))
          && offer.unsaved().equals(unsavedMoveFiles(from(), to()));
    }

    private MoveInputs read(EditBuffer sourceTab, EditBuffer targetTab) {
      var source = readMoveInput(from(), sourceTab);
      if (destination.createsFile()) {
        var path = site.root().resolve(to());
        return new MoveInputs(
            source,
            Files.notExists(path, LinkOption.NOFOLLOW_LINKS)
                ? new BlockMove.Source(path.toUri().toString(), null, "", true)
                : null);
      }
      return new MoveInputs(source, readMoveInput(to(), targetTab));
    }

    private void prepare(MoveInputs inputs) {
      var problem = readiness();
      if (problem == null) problem = inputProblem(inputs);
      if (problem != null) {
        decline(problem);
        return;
      }
      var finding = offer.finding().diagnostic();
      var block =
          BlockMove.at(inputs.source().text(), finding.line(), BlockMove.blockType(finding));
      var edit = BlockMove.edit(inputs.source(), block, inputs.destination());
      apply(edit);
    }

    private String inputProblem(MoveInputs inputs) {
      if (inputs.source() == null) return "Studio couldn't read " + from() + ".";
      if (inputs.destination() == null)
        return destination.createsFile()
            ? to() + " already exists. Choose another name."
            : "Studio couldn't read " + to() + ".";
      var finding = offer.finding();
      return BlockMove.refusal(
          finding.stale(lsp), lsp.diagnostics(), finding.diagnostic(), inputs.source().text());
    }

    private void apply(WorkspaceEdit edit) {
      var tabs = moveTabs(from(), to());
      if (!tabs.stream().allMatch(EditorPanel.this::canEdit)) {
        decline("Wait for the current file operation.");
        return;
      }
      var buffers = new MoveBuffers(tabs, offer.revisions());
      var applier = new WorkspaceEditApplier(site.root(), buffers::find, createdSettings);
      // Keep tabs in place until the worker finishes both edits or rolls them back.
      busy = true;
      tabs.forEach(tab -> tab.editor.area().setEditable(false));
      try {
        fileQueue.submit(() -> applyOnWorker(edit, applier), outcome -> applied(outcome, buffers));
      } catch (RuntimeException notStarted) {
        buffers.release();
        decline("Studio couldn't start the file operation. Try again.");
      }
    }

    private WorkspaceEditApplier.Outcome applyOnWorker(
        WorkspaceEdit edit, WorkspaceEditApplier applier) {
      try {
        var problem =
            onEventThread(() -> {
              if (disposed || disposeRequested) return "This site is closed.";
              var blocked = unavailable.get();
              if (blocked != null) return blocked;
              if (!sameApprovedEdits()) return "The open files changed before the move.";
              var finding = offer.finding();
              return finding.stale(lsp) || !lsp.diagnostics().contains(finding.diagnostic())
                  ? "The finding changed before the move. Wait for the check to finish, then try again."
                  : null;
            });
        return problem == null ? applier.apply(edit) : new WorkspaceEditApplier.Refused(problem);
      } catch (RuntimeException failure) {
        return new WorkspaceEditApplier.Refused("Studio couldn't apply the design edit.");
      }
    }

    private void applied(WorkspaceEditApplier.Outcome outcome, MoveBuffers buffers) {
      if (disposed || disposeRequested) {
        buffers.release();
        return;
      }
      if (outcome instanceof WorkspaceEditApplier.Refused no) {
        buffers.release();
        recheckSiteFiles();
        done.accept(
            new BlockMove.Outcome.Declined("Studio couldn't move the block. " + no.message()));
        return;
      }
      var edit = (WorkspaceEditApplier.Applied) outcome;
      DesignHistory.Step step;
      List<MoveBuffer> saves;
      try {
        publishDiskWrites(edit.diskWrites());
        step = rememberWorkspaceEdit("Move block to " + to(), edit);
      } finally {
        saves = buffers.release();
      }
      if (disposed || disposeRequested) return;
      var targets =
          saves.stream()
              .filter(buffer -> buffer.needsSave)
              .map(
                  buffer -> new EditorFileOperations.SaveTarget(buffer.tab, buffer::approvedToSave))
              .toList();
      fileOperations.saveApproved(targets, saved -> finishSaves(step, saved));
    }

    private void finishSaves(DesignHistory.Step step, SaveOutcome saved) {
      if (disposed || disposeRequested) return;
      if (saved.result() == StudioDocument.SaveResult.SAVED) {
        designHistory.savedWith(step);
        done.accept(new BlockMove.Outcome.Saved());
      } else done.accept(new BlockMove.Outcome.MovedNotSaved(movedNotSaved(saved)));
    }

    private String movedNotSaved(SaveOutcome saved) {
      var message = "The block was moved, but Studio couldn't save " + saved.path();
      return switch (saved.completion()) {
        case NEWER_EDITS -> message + " because its tab changed. Review the file before saving.";
        case NOT_STARTED -> message + " yet. Save it to keep the move on disk.";
        case COMPLETE ->
            message
                + saveFailureReason(saved)
                + ". Its tab holds the move. Save it to keep the move on disk.";
      };
    }

    private String saveFailureReason(SaveOutcome saved) {
      if (saved.result() == StudioDocument.SaveResult.CONFLICT)
        return " because it changed on disk";
      var error = saved.error();
      return error == null || error.getMessage() == null ? "" : ": " + error.getMessage();
    }

    private void decline(String problem) {
      done.accept(new BlockMove.Outcome.Declined("Studio didn't move the block. " + problem));
    }
  }

  private EditBuffer openMoveInput(Path file) {
    var tab = openTab(file);
    if (tab == null) return null;
    var version = lsp.fileVersions().get(SitePath.slashed(file));
    return new EditBuffer(tab.buffer.liveText(), version == null ? null : version.longValue());
  }

  private BlockMove.Source readMoveInput(Path file, EditBuffer open) {
    try {
      var uri = site.root().resolve(file).toUri().toString();
      return open == null
          ? new BlockMove.Source(uri, null, StudioDocument.openInSite(site.root(), file).text())
          : new BlockMove.Source(uri, open.version(), open.text());
    } catch (IOException | RuntimeException unreadable) {
      return null;
    }
  }

  /// The original edit and its rollback use the approved tab identities. History replay resolves
  /// the live buffers again, since the builder may close and reopen the files after the move.
  private final class MoveBuffers {
    private List<MoveBuffer> active;

    MoveBuffers(List<Tab> tabs, TabRevisions approved) {
      active = tabs.stream().map(tab -> new MoveBuffer(tab, approved)).toList();
    }

    Optional<WorkspaceEditApplier.OpenBuffer> find(Path file) {
      return onEventThread(() -> {
        if (active == null) return openBuffer(file);
        if (disposed) throw new IllegalStateException("The editor was closed during the move.");
        for (var buffer : active) if (buffer.file().equals(file)) return Optional.of(buffer);
        return openBuffer(file);
      });
    }

    List<MoveBuffer> release() {
      var buffers = active;
      active = null;
      busy = false;
      for (var buffer : buffers) {
        if (hasOpenTab(buffer.tab))
          buffer.tab.editor.area().setEditable(!disposed && !operations.formatLocked());
      }
      return buffers;
    }
  }

  private final class MoveBuffer extends TabBuffer {
    private final Tab tab;
    private final TabRevisions approved;
    private TabRevisions written;
    private boolean needsSave = true;

    MoveBuffer(Tab tab, TabRevisions approved) {
      super(tab, null);
      this.tab = tab;
      this.approved = approved;
    }

    Path file() {
      return tab.editor.file();
    }

    @Override
    public boolean editable() {
      return onEventThread(() ->
          !disposed && hasOpenTab(tab) && (written == null ? approved : written).includes(tab));
    }

    @Override
    public boolean replace(String expected, String text, List<TextPatch.Change> patch) {
      return onEventThread(() -> {
        if (!super.replace(expected, text, patch)) return false;
        // Capture inside the replacement's event, before any later typing can enter a save.
        if (text.equals(tab.buffer.liveText())) {
          written = TabRevisions.capture(List.of(tab));
          needsSave = tab.buffer.dirty();
        }
        return true;
      });
    }

    boolean approvedToSave() {
      return written != null && written.includes(tab);
    }
  }

  /// Reads an open tab without depending on an engine connection or touching the disk.
  Optional<String> openDesignText(Path file) {
    return onEventThread(() -> {
      int index = indexOf(file);
      return index < 0
          ? Optional.empty()
          : Optional.of(openTabs.get(index).editor.area().getText());
    });
  }

  /// An open document's captured text and service version, read without touching the disk.
  record EditBuffer(String text, Long version) {}

  /// Captures the authoritative open text on the event thread for a module's proposed edit.
  Optional<EditBuffer> editBuffer(Path file) {
    return openBuffer(file)
        .map(buffer -> {
          var version = buffer.version();
          if (version.isEmpty())
            throw new IllegalStateException(
                "The engine hasn't checked the latest version of " + file + ".");
          return new EditBuffer(buffer.text(), version.getAsLong());
        });
  }

  /// The service version of an open document, as [#editBuffer] gives it, or null when the file is
  /// not open or the engine has no version of it.
  Long openVersion(Path file) {
    var version = openBuffer(file).map(WorkspaceEditApplier.OpenBuffer::version).orElse(null);
    return version == null || version.isEmpty() ? null : version.getAsLong();
  }

  private Optional<WorkspaceEditApplier.OpenBuffer> openBuffer(Path file) {
    return openBuffer(file, null);
  }

  private Optional<WorkspaceEditApplier.OpenBuffer> openBuffer(Path file, DrawingEdit group) {
    return onEventThread(() -> {
      int index = indexOf(file);
      return index < 0
          ? Optional.<WorkspaceEditApplier.OpenBuffer>empty()
          : Optional.of(new TabBuffer(openTabs.get(index), group));
    });
  }

  private static <T> T onEventThread(Supplier<T> task) {
    if (SwingUtilities.isEventDispatchThread()) return task.get();
    var result = new AtomicReference<T>();
    try {
      SwingUtilities.invokeAndWait(() -> result.set(task.get()));
    } catch (InvocationTargetException e) {
      throw new IllegalStateException(e.getCause());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
    return result.get();
  }

  /// One tab's text as a workspace edit sees it. Every call hops to the UI thread.
  private class TabBuffer implements WorkspaceEditApplier.RemovableBuffer {
    private final Tab tab;
    private final DrawingEdit group;
    private final FindingFixGuard fixGuard;

    TabBuffer(Tab tab, DrawingEdit group) {
      this(tab, group, null);
    }

    TabBuffer(Tab tab, DrawingEdit group, FindingFixGuard fixGuard) {
      this.group = group;
      this.tab = tab;
      this.fixGuard = fixGuard;
    }

    @Override
    public String text() {
      return onEventThread(() -> openTabs.contains(tab) ? tab.editor.area().getText() : null);
    }

    @Override
    public OptionalLong version() {
      return onEventThread(() -> {
        var version = lsp.fileVersions().get(tab.editor.file().toString().replace('\\', '/'));
        return version == null ? OptionalLong.empty() : OptionalLong.of(version);
      });
    }

    @Override
    public boolean editable() {
      return onEventThread(() ->
          canEdit(tab)
              || designHistory.replaying() && !isBusy() && !disposed
              || group != null
                  && group == drawingEdit
                  && group.held.contains(tab)
                  && !isBusy()
                  && !disposed);
    }

    @Override
    public WorkspaceEditApplier.DiskCheck checkDisk() {
      var document = onEventThread(() -> openTabs.contains(tab) ? tab.buffer.document() : null);
      if (document == null) return WorkspaceEditApplier.DiskCheck.SAME;
      if (fixGuard != null) return checkFindingFixDisk(document);
      StudioDocument.ReloadSnapshot disk;
      try {
        disk = document.readReload();
      } catch (IOException | RuntimeException unreadable) {
        // A file that cannot be read is no newer text to lose; saving reports what became of it.
        return WorkspaceEditApplier.DiskCheck.SAME;
      }
      return onEventThread(() -> fileOperations.settleDisk(tab, document, disk));
    }

    private WorkspaceEditApplier.DiskCheck checkFindingFixDisk(StudioDocument document) {
      try {
        var disk = FindingFix.readSaved(site.root(), tab.editor.file());
        if (fixGuard.disk() != null && !fixGuard.disk().matches(disk))
          return WorkspaceEditApplier.DiskCheck.CHANGED;
        var snapshot = document.writtenSnapshot(disk.text());
        // A superseded decision cannot reload the tab or publish an external change.
        return onEventThread(() ->
            document.holds(snapshot) || tab.buffer.keptOver(disk.text())
                ? WorkspaceEditApplier.DiskCheck.SAME
                : WorkspaceEditApplier.DiskCheck.CHANGED);
      } catch (IOException unreadable) {
        return WorkspaceEditApplier.DiskCheck.CHANGED;
      }
    }

    @Override
    public boolean replace(String expected, String text) {
      return replace(expected, text, null);
    }

    @Override
    public boolean replace(String expected, String text, List<TextPatch.Change> patch) {
      return onEventThread(() -> {
        var area = tab.editor.area();
        if (!openTabs.contains(tab)
            || !editable()
            || !area.getText().equals(expected)
            || fixGuard != null && !fixGuard.current().getAsBoolean()) return false;
        if (group == drawingEdit && group != null) group.hold(tab);
        boolean showChange = patch != null && !designHistory.replaying();
        var caret = (DefaultCaret) area.getCaret();
        int caretPolicy = caret.getUpdatePolicy();
        if (showChange) caret.setUpdatePolicy(DefaultCaret.NEVER_UPDATE);
        try {
          editing.replaceText(() ->
              tab.editor.withoutHistory(() -> {
                if (patch == null) replaceChangedMiddle(area, expected, text);
                else
                  for (var change : patch.reversed())
                    area.replaceRange(change.text(), change.start(), change.end());
              }));
        } finally {
          if (showChange) caret.setUpdatePolicy(caretPolicy);
        }
        if (showChange) tab.changes.mark(patch);
        return true;
      });
    }

    @Override
    public boolean detach(String expected) {
      return onEventThread(() -> {
        if (!openTabs.contains(tab) || !editable() || !tab.editor.area().getText().equals(expected))
          return false;
        int index = openTabs.indexOf(tab);
        navigation.changeSelection(() -> {
          removeTabFromModel(index);
          tabs.removeTabAt(index);
          removedTabs.add(tab);
        });
        lsp.closeDocument(tab.editor.file());
        stateChanged.run();
        return true;
      });
    }

    @Override
    public boolean restore() {
      return onEventThread(() -> {
        if (disposed || !removedTabs.contains(tab) || indexOf(tab.editor.file()) >= 0) return false;
        removedTabs.remove(tab);
        appendTab(tab);
        lsp.openDocument(tab.editor.file(), tab.editor.area().getText());
        refreshTab(tab);
        stateChanged.run();
        return true;
      });
    }

    @Override
    public boolean detached() {
      return onEventThread(
          () -> !disposed && removedTabs.contains(tab) && indexOf(tab.editor.file()) < 0);
    }
  }

  String elementRenameUnavailableReason() {
    if (elementRename.awaitingSource() || renameWriteBlocked())
      return "Wait for the current design edit to finish.";
    if (hasUnsavedDesignFiles()) return "Save all design files before renaming an element.";
    return null;
  }

  boolean renameWriteBlocked() {
    return disposed || disposeRequested || isBusy() || drawingEdit != null || operations.pending();
  }

  void renameElement(
      LanguageServer.Element element,
      String name,
      BiConsumer<String, Path> select,
      Consumer<WorkspaceEditApplier.Refused> done) {
    elementRename.start(element, null, null, name, select, done);
  }

  void renameElement(
      RetainedDeclaration declaration,
      EditorElementRename.Source source,
      String name,
      BiConsumer<String, Path> select,
      Consumer<WorkspaceEditApplier.Refused> done) {
    elementRename.start(declaration.element(), declaration.key(), source, name, select, done);
  }

  Tab renameTab(Path file) {
    return openTab(file);
  }

  void openRenameDeclaration(
      RetainedDeclaration declaration, BooleanSupplier current, Runnable opened, Runnable refused) {
    var key = declaration.key();
    beginLocation(
        new Rename(
            new Location(declaration.file(), key.line() + 1, key.character() + 1),
            current,
            opened,
            refused));
  }

  void setRenameWriting(boolean writing) {
    busy = writing;
    formatEditing(!writing);
  }

  void publishRenameFiles(
      ElementRename edit, Map<Path, StudioDocument> documents, boolean replay, boolean forward) {
    for (var tab : openTabs) {
      var file = tab.editor.file();
      var document = documents.get(file);
      if (document == null) continue;
      tab.buffer.replaceDocument(document);
      var editor = tab.editor;
      editor.withoutHistory(() ->
          replaceChangedMiddle(
              editor.area(), edit.expected(file, forward), tab.buffer.savedText()));
      refreshTab(tab);
      lsp.saveDocument(file, tab.buffer.savedText());
    }
    if (replay)
      documents.forEach((file, document) -> designHistory.replayedRevision(file, document.text()));
  }

  private static void replaceChangedMiddle(
      org.fife.ui.rsyntaxtextarea.RSyntaxTextArea area, String before, String after) {
    int shared = Math.min(before.length(), after.length());
    int prefix = 0;
    while (prefix < shared && before.charAt(prefix) == after.charAt(prefix)) prefix++;
    int suffix = 0;
    while (suffix < shared - prefix
        && before.charAt(before.length() - 1 - suffix) == after.charAt(after.length() - 1 - suffix))
      suffix++;
    if (prefix == before.length() && prefix == after.length()) return;
    area.replaceRange(
        after.substring(prefix, after.length() - suffix), prefix, before.length() - suffix);
  }

  boolean dirty() {
    return openTabs.stream().anyMatch(this::dirty);
  }

  boolean hasUnsavedDesignFiles() {
    return openTabs.stream().anyMatch(this::dirtyDesign);
  }

  private boolean dirtyDesign(Tab tab) {
    return tab.editor.isDesignFile() && dirty(tab);
  }

  /// The files of the open tabs that have edits not yet saved, in tab order.
  List<Path> dirtyFiles() {
    return openTabs.stream().filter(this::dirty).map(tab -> tab.editor.file()).toList();
  }

  /// Reserves this editor between the confirmation and publication of all restored buffers. Normal
  /// typing remains available. File commands, closing and formatting must wait.
  boolean beginRestore(RestoreApproval approval) {
    if (disposed || isBusy() || writes().pending() || !approval.current(this)) return false;
    busy = true;
    stateChanged.run();
    return true;
  }

  void finishFileReconciliation() {
    busy = false;
    fileOperations.startFollowingDisk(operations);
    stateChanged.run();
  }

  void syncAfterStartup(RestoredFiles files, Consumer<List<String>> done) {
    syncAfterRestore(files, TabRevisions.untouched(orderedTabs), false, done);
  }

  void syncAfterRestore(
      RestoredFiles files,
      TabRevisions approved,
      boolean keepHistory,
      Consumer<List<String>> done) {
    if (!disposed) publishDiskWrites(files.diskWrites());
    reconcileRestoredFiles(files, approved, keepHistory, done);
  }

  private void reconcileRestoredFiles(
      RestoredFiles files,
      TabRevisions approved,
      boolean keepHistory,
      Consumer<List<String>> done) {
    if (disposed) {
      done.accept(List.of());
      return;
    }
    for (var tab : List.copyOf(openTabs)) {
      if (!files.deleted().contains(tab.editor.file())) continue;
      if (approved.includes(tab)) removeTab(tab);
      else {
        tab.buffer.removedDuringEdit();
        refreshTab(tab);
      }
    }
    fileOperations.reloadRestored(files, approved, keepHistory, done);
  }

  void showRestored(Tab tab, boolean keepHistory) {
    String prior = tab.buffer.liveText();
    tab.editor.withoutHistory(
        () -> replaceChangedMiddle(tab.editor.area(), prior, tab.buffer.savedText()));
    if (!keepHistory) {
      tab.editor.area().discardAllEdits();
      designHistory.attach(tab.editor);
    }
    refreshTab(tab);
  }

  void releaseCheckpointHistory(Proposal proposal, Proposal.Acceptance decision) {
    fileQueue.releaseHistoryLease(() -> proposal.releaseAcceptance(decision));
  }

  void replayCheckpoint(
      Proposal proposal,
      Proposal.Acceptance decision,
      boolean redo,
      CheckpointStore.Discard discard,
      Consumer<String> done) {
    for (var change : decision.files().changes()) {
      int index = indexOf(Path.of(change.path()));
      if (index >= 0 && dirty(openTabs.get(index))) {
        done.accept(
            "Studio can't "
                + (redo ? "redo" : "undo")
                + (decision.solve() ? " Accept solve" : " Accept proposal")
                + " because "
                + change.path()
                + " has changed. Your changes are kept.");
        return;
      }
    }
    var approved = TabRevisions.capture(orderedTabs);
    busy = true;
    formatEditing(false);
    fileQueue.submit(deliver -> {
      CheckpointStore.Restoration restored = null;
      String failure = null;
      try {
        restored = proposal.replayAcceptance(decision, redo, discard);
      } catch (RestoreConflict stopped) {
        restored = stopped.completed();
        failure = RestoreSummary.stopped(stopped);
      } catch (IOException | RuntimeException refused) {
        failure =
            refused.getMessage() == null
                ? "This acceptance could not be replayed."
                : refused.getMessage();
      }
      var result = restored;
      var problem = failure;
      deliver.accept(
          SwingUtilities::invokeLater,
          () -> {
            if (result == null) {
              finishCheckpointReplay();
              done.accept(problem);
              return;
            }
            var source = redo ? decision.files().after() : decision.files().before();
            var files = RestoredFiles.from(new CheckpointStore.AppliedRestore(source, result));
            files.deleted().forEach(file -> designHistory.replayedRevision(file, null));
            syncAfterRestore(
                files,
                approved,
                true,
                failures -> {
                  finishCheckpointReplay();
                  lsp.watchedFilesChanged();
                  if (!failures.isEmpty())
                    reportHistory(
                        "The files were restored, but Studio could not reload "
                            + String.join("; ", failures));
                  done.accept(problem);
                });
          });
    });
  }

  private void finishCheckpointReplay() {
    busy = false;
    formatEditing(true);
    stateChanged.run();
  }

  // Capture every buffer because other windows can remain editable while quit is being prepared.
  record CloseSnapshot(Path file, String text, String savedText) {}

  List<CloseSnapshot> closeSnapshot() {
    return openTabs.stream()
        .map(tab -> {
          var buffer = tab.buffer.snapshot();
          return new CloseSnapshot(tab.editor.file(), buffer.text(), buffer.savedText());
        })
        .toList();
  }

  boolean currentDirty() {
    return current() != null && dirty(current());
  }

  String currentText() {
    return current() == null ? null : current().editor.area().getText();
  }

  long selectionGeneration() {
    return navigation.generation();
  }

  long authoringCaretRevision() {
    return navigation.authoringCaretRevision();
  }

  static final String SOLVE_ADMISSION_WAIT = "Waiting for the design check to finish.";

  long designEditGeneration() {
    return editing.designRevision();
  }

  String solverAcceptanceReason() {
    if (disposed) return "The workspace is closed.";
    return isBusy() || operations.pending() ? SOLVE_ADMISSION_WAIT : null;
  }

  void acceptSolver(
      org.assemblyengine.studio.proposal.SolverOffer.Request request,
      org.assemblyengine.studio.proposal.SolverAcceptance.Host host,
      BiConsumer<org.assemblyengine.studio.proposal.SolverOffer, WorkspaceEditApplier.Refused>
          done) {
    acceptSolvers(
        List.of(request),
        host,
        (accepted, problem) -> done.accept(accepted == null ? null : accepted.getFirst(), problem));
  }

  /// Accepts one solve, or every proposal of a review set together, as one transaction.
  void acceptSolvers(
      List<org.assemblyengine.studio.proposal.SolverOffer.Request> requests,
      org.assemblyengine.studio.proposal.SolverAcceptance.Host host,
      BiConsumer<List<org.assemblyengine.studio.proposal.SolverOffer>, WorkspaceEditApplier.Refused>
          done) {
    var why = solverAcceptanceReason();
    if (why != null) {
      done.accept(null, new WorkspaceEditApplier.Refused(why));
      return;
    }
    busy = true;
    formatEditing(false);
    Runnable release =
        () -> {
          busy = false;
          formatEditing(true);
          stateChanged.run();
        };
    fileQueue.submit(deliver -> {
      WorkspaceEditApplier.Refused problem = null;
      List<org.assemblyengine.studio.proposal.SolverOffer> accepted = null;
      try {
        var acceptance = new org.assemblyengine.studio.proposal.SolverAcceptance(site.root());
        accepted =
            requests.size() == 1
                ? List.of(acceptance.accept(requests.getFirst(), host))
                : acceptance.acceptSet(requests, host);
      } catch (IOException | RuntimeException e) {
        String reason = org.assemblyengine.studio.proposal.SolverAcceptance.refusalMessage(e);
        var details = new java.io.StringWriter();
        e.printStackTrace(new java.io.PrintWriter(details));
        var binding = requests.getFirst().binding();
        String headline =
            requests.size() > 1
                ? "Studio couldn’t accept these solves. No files changed."
                : binding == null
                    ? "Studio couldn’t accept the solve."
                    : "Studio couldn’t accept the solve for " + binding.element() + ".";
        problem =
            new WorkspaceEditApplier.Refused(
                reason == null ? headline : headline + " " + reason, details.toString());
      }
      var failed = problem;
      var offers = accepted;
      deliver.accept(
          SwingUtilities::invokeLater,
          () -> {
            // Keep close and quit blocked through publication of the committed decision.
            try {
              if (failed == null) recheckSiteFiles(solveDestinations(offers));
              else recheckSiteFiles();
              done.accept(offers, failed);
            } finally {
              release.run();
            }
            if (failed == null)
              for (var offer : offers)
                lsp.watchedFileChanged(
                    offer.solved().to(),
                    offer.previousFingerprint() == null
                        ? LanguageServer.FileEvent.CREATED
                        : LanguageServer.FileEvent.CHANGED);
          });
    });
  }

  private static List<Path> solveDestinations(List<SolverOffer> offers) {
    var paths = new LinkedHashSet<Path>();
    for (var offer : offers) {
      paths.add(offer.solved().to());
      for (var companion : offer.companions()) paths.add(companion.to());
    }
    return List.copyOf(paths);
  }

  boolean isBusy() {
    return operations.formatLocked() || busy || navigation.opening();
  }

  boolean fileOperationBlocked() {
    return disposed || busy || operations.formatLocked();
  }

  void setFileOperationBusy(boolean value) {
    busy = value;
  }

  boolean disposalDeferred() {
    return disposeRequested;
  }

  List<Tab> openTabs() {
    return orderedTabs;
  }

  boolean hasOpenTab(Tab tab) {
    return openTabMembership.contains(tab);
  }

  void notifyStateChanged() {
    stateChanged.run();
  }

  Path formatSite() {
    return site.root();
  }

  void formatEditing(boolean enabled) {
    for (var tab : openTabs)
      tab.editor
          .area()
          .setEditable(enabled && (drawingEdit == null || !drawingEdit.held.contains(tab)));
  }

  void formatNotify() {
    stateChanged.run();
  }

  boolean formatDisposed() {
    return disposed;
  }

  void finishFormat() {
    if (disposeRequested) disposeNow();
  }

  record FormatTab(
      Tab tab,
      long generation,
      String text,
      String savedText,
      StudioDocument.AdoptionBaseline baseline) {}

  record FormatRead(FormatTab original, StudioDocument.ReloadSnapshot staged, String error) {}

  List<FormatTab> formatSnapshot() {
    return fileOperations.formatSnapshot();
  }

  static FormatRead formatRead(FormatTab snapshot) {
    return EditorFileOperations.formatRead(snapshot);
  }

  String formatAdopt(FormatRead read) {
    return fileOperations.formatAdopt(read);
  }

  /// Puts the document's newly read text in the tab's editor, keeping the caret where it was.
  void showReloaded(Tab tab) {
    var area = tab.editor.area();
    String previous = area.getText();
    String reloaded = tab.buffer.savedText();
    if (!previous.equals(reloaded)) {
      int dot = area.getCaret().getDot();
      int mark = area.getCaret().getMark();
      // A reload is no navigation: the caret crossing the top of the file while the text is
      // replaced would select the element there, refill the Inspector and move the split.
      editing.replaceText(() -> {
        replaceChangedMiddle(area, previous, reloaded);
        area.setCaretPosition(Math.min(mark, area.getDocument().getLength()));
        area.moveCaretPosition(Math.min(dot, area.getDocument().getLength()));
      });
    }
    refreshTab(tab);
  }

  /// Let the language service check the proposed bytes, not the pre-turn open buffer. Keep
  /// intervening edits and tell the reviewer when an open overlay is not the file on disk.
  void adoptProposed(
      List<org.assemblyengine.studio.proposal.Review.FileDiff> files, Runnable done) {
    fileOperations.adoptProposed(site.root(), files, done);
  }

  void followDisk() {
    fileOperations.followDisk(operations);
  }

  void refreshOpenFilesFromDisk() {
    fileOperations.refreshOpenFilesFromDisk(operations);
  }

  /// Whether the selected tab has edits and its file changed on disk since, which its banner says.
  boolean currentChangedOnDisk() {
    var tab = current();
    return tab != null && tab.buffer.diskChange() != null;
  }

  String diskComparisonReason() {
    if (isBusy()) return "Wait for the current file operation.";
    if (current() == null) return "Open a saved text file first.";
    if (comparing()) return "Close the current comparison first.";
    return currentChangedOnDisk() ? null : "The open file has no disk change to compare.";
  }

  void compareObservedDisk() {
    var tab = current();
    var observation = tab.buffer.conflict();
    showDiskComparison(
        new DiskComparison(
            tab.buffer.guardReload(selectionGeneration()), observation, observation.text()));
  }

  /// Save can discover a conflict before the watcher does. Compare only a read that matches the
  /// refused save, and drop its delivery if another comparison or draft has taken its place.
  void compareSaveConflict(StudioDocument.SaveConflict conflict, ReloadGuard draft) {
    if (comparing()) {
      caretStatus.accept("Close the current comparison first.");
      return;
    }
    long revision = ++comparisonRevision;
    var observation = current().buffer.conflict();
    fileOperations.readConflict(
        draft.document(),
        conflict,
        read -> {
          if (!isCurrentDraft(draft) || revision != comparisonRevision || isBusy()) return;
          if (read.error() != null) {
            caretStatus.accept(
                read.error() instanceof java.nio.file.NoSuchFileException
                    ? "The file on disk is missing. There is no text to compare."
                    : "Studio couldn’t read the file on disk as text.");
          } else if (read.changedOnDisk()) {
            comparisonDiskChanged();
          } else {
            var captured = new DiskComparison(draft, observation, read.staged().text());
            var matching = captured.atObservation(current().buffer.conflict());
            if (matching == null) comparisonDiskChanged();
            else showDiskComparison(matching);
          }
        });
  }

  private void comparisonDiskChanged() {
    caretStatus.accept("The file changed again on disk. Your edits are still open.");
    followDisk();
  }

  boolean isCurrentDraft(ReloadGuard draft) {
    var tab = current();
    return !disposed
        && !disposeRequested
        && draft.appliesTo(tab == null ? null : tab.buffer, selectionGeneration());
  }

  private void showDiskComparison(DiskComparison opened) {
    diskComparison = opened;
    resetComparisonSearch();
    showComparison(new DiffView(fileName(currentFile()), opened.diskText(), currentText()));
    long revision = comparisonRevision;
    SwingUtilities.invokeLater(() -> {
      if (revision == comparisonRevision && diskComparison != null && comparisonText != null)
        FocusReturn.request(comparisonText);
    });
    stateChanged.run();
  }

  private void checkDiskComparison() {
    if (diskComparison == null) return;
    if (isCurrentDraft(diskComparison.draft())) {
      var matching = diskComparison.atObservation(current().buffer.conflict());
      if (matching != null) {
        diskComparison = matching;
        return;
      }
    }
    closeDiskComparison(
        comparisonHasFocus(KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner()));
  }

  private void closeDiskComparison(boolean returnFocus) {
    if (diskComparison == null) return;
    diskComparison = null;
    resetComparisonSearch();
    showComparison(null);
    if (returnFocus && current() != null) FocusReturn.request(current().editor.area());
    if (!disposed) stateChanged.run();
  }

  /// Keeps the selected tab's edits over the file's new text. Saving still asks before replacing
  /// the file, and a later change on disk shows the banner again.
  void keepCurrentVersion() {
    fileOperations.keepVersion(current());
  }

  static final String RELOAD_FROM_DISK = "file.reload-from-disk";
  static final String KEEP_MY_VERSION = "file.keep-my-version";
  static final String COMPARE_WITH_DISK = "file.compare-with-disk";

  private static String fileName(Path file) {
    return file.toString().replace('\\', '/');
  }

  private boolean dirty(Tab tab) {
    return tab.buffer.dirty();
  }

  void open(Path file) {
    open(file, 1, 1);
  }

  void openForDrawing(Path file, Runnable completed) {
    openDocument(new EditorOpen.Document(new Location(file, 1, 1), completed));
  }

  void open(Path file, int line, int column) {
    openDocument(new EditorOpen.Document(new Location(file, line, column), () -> {}));
  }

  private void openDocument(Visit visit) {
    if (fileOperationBlocked()) return;
    stopRestoringTabs();
    if (navigation.blocksLoad(visit.destination().file(), visit.loadMode())) return;
    rememberCurrentPosition(current());
    beginLocation(visit);
  }

  /// Lets focus stay with the builder, as when a Site tree row opens its source.
  void withoutFocus(Runnable action) {
    navigation.withoutFocus(action);
  }

  void presentNavigationThrough(EditorNavigation.Presentation presentation, Runnable action) {
    navigation.presentThrough(presentation, action);
  }

  /// A live diagnostic caller receives a terminal result, including supersession. The workspace
  /// presentation callback for a finding never receives an obsolete result.
  enum DiagnosticNavigation {
    OPENED,
    INVALID,
    UNAVAILABLE,
    SUPERSEDED
  }

  void openDiagnostic(DiagnosticLocation target, Consumer<DiagnosticNavigation> completed) {
    if (fileOperationBlocked() || navigation.loading(target.file())) {
      completed.accept(DiagnosticNavigation.UNAVAILABLE);
      return;
    }
    beginLocation(
        new EditorOpen.Diagnostic(target, outcome -> completed.accept(diagnostic(outcome))));
  }

  /// The workspace presents a finding only while its source and focused pane still match. Even an
  /// unavailable finding retires the older finding on its way back from disk.
  void openFindingLocation(
      Optional<DiagnosticLocation> target,
      BooleanSupplier current,
      Consumer<DiagnosticNavigation> completed) {
    language.sourceChanged();
    navigation.advance();
    if (fileOperationBlocked()) completed.accept(DiagnosticNavigation.UNAVAILABLE);
    else if (target.isEmpty()) completed.accept(DiagnosticNavigation.INVALID);
    else
      openLocation(
          new EditorOpen.Finding(
              target.orElseThrow(), current, outcome -> completed.accept(diagnostic(outcome))));
  }

  private static DiagnosticNavigation diagnostic(Outcome outcome) {
    return switch (outcome) {
      case OPENED -> DiagnosticNavigation.OPENED;
      case INVALID -> DiagnosticNavigation.INVALID;
      case UNAVAILABLE -> DiagnosticNavigation.UNAVAILABLE;
      case SUPERSEDED -> DiagnosticNavigation.SUPERSEDED;
    };
  }

  private void beginLocation(Request request) {
    language.sourceChanged();
    navigation.advance();
    openLocation(request);
  }

  private record OpenAttempt(Request request, EditorNavigation.Intent intent) {}

  private boolean owns(OpenAttempt attempt) {
    return !disposed
        && !disposeRequested
        && navigation.current(attempt.intent())
        && (!(attempt.request() instanceof Restore restore) || restoring(restore.sequence()));
  }

  private void openLocation(Request request) {
    openLocation(new OpenAttempt(request, navigation.intent()));
  }

  private void openLocation(OpenAttempt attempt) {
    var request = attempt.request();
    if (!owns(attempt) || !request.originMatches()) {
      refuseOpen(request, Outcome.SUPERSEDED);
      return;
    }
    if (fileOperationBlocked()) {
      refuseOpen(request, Outcome.UNAVAILABLE);
      return;
    }
    var file = request.destination().file();
    var tab = openTab(file);
    if (tab != null) {
      openExistingLocation(attempt, tab);
      stateChanged.run();
      return;
    }
    var pending = navigation.startLoading(file, attempt.intent(), request.loadMode());
    if (pending == null) {
      refuseOpen(request, Outcome.UNAVAILABLE);
      return;
    }
    if (request instanceof Restore restore) restore.sequence().reading(pending);
    stateChanged.run();
    startLocationRead(attempt, pending);
  }

  /// Publishing availability can retire this reservation, including by starting a newer finding.
  private void startLocationRead(OpenAttempt attempt, EditorNavigation.PendingOpen pending) {
    var request = attempt.request();
    boolean retired =
        !navigation.loading(pending)
            || disposed
            || disposeRequested
            || !pending.mode().opensInBackground() && (!owns(attempt) || !request.originMatches());
    if (retired || fileOperationBlocked()) {
      navigation.finishLoading(pending);
      refuseOpen(request, retired ? Outcome.SUPERSEDED : Outcome.UNAVAILABLE);
      if (!disposed) stateChanged.run();
      return;
    }
    Consumer<Runnable> delivery =
        request.needsAvailableEditor() ? diagnosticDelivery : openDelivery::post;
    fileOperations.open(
        site.root(), pending.file(), delivery, result -> deliverLocation(attempt, pending, result));
  }

  private Tab openTab(Path file) {
    int index = indexOf(file);
    return index < 0 ? null : openTabs.get(index);
  }

  /// Validate before pausing a comparison. Its pause can dispatch another source action, so recheck
  /// ownership and range before moving the caret or mounting a tab.
  private Location prepareLocation(OpenAttempt attempt, Supplier<String> text) {
    var destination = checkLocation(attempt, text);
    if (destination == null) return null;
    if (comparing() && attempt.intent().takesFocus()) {
      long selection = navigation.selectionRevision();
      leaveComparison();
      if (selection != navigation.selectionRevision()) {
        refuseOpen(attempt.request(), Outcome.SUPERSEDED);
        return null;
      }
      destination = checkLocation(attempt, text);
      if (destination == null) return null;
    }
    if (attempt.request().needsAvailableEditor()) rememberCurrentPosition(current());
    return destination;
  }

  private Location checkLocation(OpenAttempt attempt, Supplier<String> text) {
    var request = attempt.request();
    if (!owns(attempt) || !request.originMatches()) {
      refuseOpen(request, Outcome.SUPERSEDED);
      return null;
    }
    if (request.needsAvailableEditor() && fileOperationBlocked()) {
      refuseOpen(request, Outcome.UNAVAILABLE);
      return null;
    }
    if (!(request instanceof Jump jump)) return request.destination();
    var destination = jump.checkedDestination(text.get());
    if (destination == null) refuseOpen(request, Outcome.INVALID);
    return destination;
  }

  private void openExistingLocation(OpenAttempt attempt, Tab tab) {
    var location = prepareLocation(attempt, tab.buffer::liveText);
    if (location == null) return;
    var request = attempt.request();
    if (!hasOpenTab(tab)) {
      refuseOpen(request, Outcome.SUPERSEDED);
      return;
    }
    var before = current();
    long selection = navigation.selectionRevision();
    var destination = new CaretDestination(tab, location);
    navigation.changeSelection(destination::place);
    // Setting the caret can call out to listeners before we are ready to select the target.
    // Its origin is still observable unless we just moved the source caret itself.
    if (!canSelect(attempt, destination, selection) || before != tab && !request.originMatches()) {
      finishUnselected(request, tab);
      return;
    }
    if (request.needsAvailableEditor() && fileOperationBlocked())
      refuseOpen(request, Outcome.UNAVAILABLE);
    else publishLocation(attempt, destination, selectLocationTab(tab));
  }

  /// Delivery releases only its own reservation. A newer finding can already own the same path.
  private void deliverLocation(
      OpenAttempt attempt,
      EditorNavigation.PendingOpen pending,
      EditorFileOperations.OpenResult read) {
    var disposition = navigation.finishLoading(pending);
    var request = attempt.request();
    if (disposed || disposeRequested || disposition == Destination.ABANDON) {
      refuseOpen(request, Outcome.SUPERSEDED);
    } else if (disposition == Destination.BACKGROUND) {
      backgroundOpen(attempt, read);
    } else {
      boolean presented =
          owns(attempt)
              && request.originMatches()
              && attempt.intent().presentation().show(() -> applyLocationRead(attempt, read));
      if (!presented) refuseOpen(request, Outcome.SUPERSEDED);
    }
    if (!disposed) stateChanged.run();
  }

  private void applyLocationRead(OpenAttempt attempt, EditorFileOperations.OpenResult read) {
    var request = attempt.request();
    var existing = openTab(request.destination().file());
    if (existing != null) openExistingLocation(attempt, existing);
    else if (read.error() != null) failedOpen(attempt, read.error());
    else {
      var location = prepareLocation(attempt, read.document()::text);
      if (location != null) mountLocation(attempt, read.document(), location);
      else if (!disposed && !disposeRequested && request instanceof Visit)
        backgroundOpen(attempt, read);
    }
  }

  private void backgroundOpen(OpenAttempt attempt, EditorFileOperations.OpenResult read) {
    if (read.error() != null) {
      failedOpen(attempt, read.error());
      return;
    }
    var request = attempt.request();
    var file = request.destination().file();
    var tab = openTab(file);
    if (tab != null) request.finish(Outcome.OPENED);
    else mountInBackground(request, createLocationTab(file, read.document()));
  }

  private void failedOpen(OpenAttempt attempt, IOException error) {
    var request = attempt.request();
    refuseOpen(request, Outcome.UNAVAILABLE);
    if (!request.needsAvailableEditor()) {
      var failure =
          new EditorOpenDelivery.Failure(
              "Studio couldn't open " + request.destination().file() + ".",
              openFailureReason(error),
              error.toString(),
              () -> retryLocation(attempt));
      openDelivery.failed(this, caretStatus, failure);
    }
  }

  private void retryLocation(OpenAttempt attempt) {
    switch (attempt.request()) {
      case EditorOpen.Element element -> openElement(element.destination(), element.lastLine());
      case Visit visit -> openDocument(visit);
      case Restore restore -> {
        if (restoring(restore.sequence()) && restore.sequence().retry(restore))
          openLocation(attempt);
      }
      case History ignored -> {
        if (owns(attempt)) openLocation(attempt);
      }
      default -> throw new IllegalStateException("This source action owns its own retry.");
    }
  }

  private void refuseOpen(Request request, Outcome outcome) {
    if (request instanceof Restore restore) {
      if (tabRestoration != restore.sequence()) return;
      if (outcome == Outcome.SUPERSEDED) stopRestoringTabs();
    }
    if (request instanceof Rename || !disposed && !disposeRequested) request.finish(outcome);
  }

  private void mountLocation(OpenAttempt attempt, StudioDocument loaded, Location location) {
    var request = attempt.request();
    long selection = navigation.selectionRevision();
    var tab = createLocationTab(request.destination().file(), loaded);
    if (!owns(attempt)
        || selection != navigation.selectionRevision()
        || !request.originMatchesAfterOpen()) {
      if (request instanceof Visit) mountInBackground(request, tab);
      else discardUnpublishedTab(tab, request, Outcome.SUPERSEDED);
      return;
    }
    if (request.needsAvailableEditor() && fileOperationBlocked()) {
      discardUnpublishedTab(tab, request, Outcome.UNAVAILABLE);
      return;
    }
    var destination = new CaretDestination(tab, location);
    destination.place();
    long mounted = selection + (current() == null ? 1 : 0);
    navigation.changeSelection(() -> appendTab(tab));
    if (!canSelect(attempt, destination, mounted)) {
      if (hasOpenTab(tab)) refreshTab(tab);
      finishUnselected(request, tab);
      return;
    }
    long selected = selectLocationTab(tab);
    if (hasOpenTab(tab)) refreshTab(tab);
    publishLocation(attempt, destination, selected);
  }

  private void mountInBackground(Request request, Tab tab) {
    if (disposed || disposeRequested) {
      discardUnpublishedTab(tab, request, Outcome.SUPERSEDED);
      return;
    }
    navigation.changeSelection(() -> appendTab(tab));
    if (hasOpenTab(tab)) {
      refreshTab(tab);
      finishUnselected(request, tab);
    }
  }

  private void discardUnpublishedTab(Tab tab, Request request, Outcome outcome) {
    tab.elementView.clear();
    if (tab.editor.isDesignFile()) lsp.closeDocument(tab.editor.file());
    tab.editor.dispose();
    refuseOpen(request, outcome);
  }

  private boolean canSelect(OpenAttempt attempt, CaretDestination destination, long selection) {
    return owns(attempt)
        && selection == navigation.selectionRevision()
        && hasOpenTab(destination.tab())
        && destination.matches();
  }

  private long selectLocationTab(Tab tab) {
    long selection = navigation.selectionRevision();
    if (current() != tab) {
      selection++;
      navigation.changeSelection(() -> tabs.setSelectedComponent(tab));
    }
    return selection;
  }

  /// Swing can reenter during selection and focus. Only a still-selected destination may publish
  /// history or ask the workspace to present a finding.
  private void publishLocation(OpenAttempt attempt, CaretDestination destination, long selection) {
    var request = attempt.request();
    var tab = destination.tab();
    if (!canSelect(attempt, destination, selection) || current() != tab) {
      finishUnselected(request, tab);
      return;
    }
    if (request.needsAvailableEditor() && fileOperationBlocked()) {
      refuseOpen(request, Outcome.UNAVAILABLE);
      return;
    }
    long elementSelection = elementSelectionRevision.getAsLong();
    if (focusLocation(attempt)) FocusReturn.request(tab.editor.area());
    if (canSelect(attempt, destination, selection)
        && current() == tab
        && (!(request instanceof EditorOpen.Element)
            || elementSelection == elementSelectionRevision.getAsLong()))
      finishLocation(request, tab);
    else finishUnselected(request, tab);
  }

  private void finishUnselected(Request request, Tab tab) {
    if (request instanceof Visit && !disposeRequested && hasOpenTab(tab))
      request.finish(Outcome.OPENED);
    else refuseOpen(request, Outcome.SUPERSEDED);
  }

  private boolean focusLocation(OpenAttempt attempt) {
    return switch (attempt.request()) {
      case EditorOpen.Finding ignored -> false;
      case Restore ignored -> {
        var focused =
            KeyboardFocusManager.getCurrentKeyboardFocusManager().getPermanentFocusOwner();
        yield focused == null || SwingUtilities.isDescendingFrom(focused, this);
      }
      default -> attempt.intent().takesFocus();
    };
  }

  private void finishLocation(Request request, Tab tab) {
    switch (request) {
      case History history -> navigation.arrived(history.move());
      case Restore ignored -> {}
      default -> navigation.record(location(tab));
    }
    if (request instanceof EditorOpen.Element element) {
      tab.elementView.reveal(element.lastLine());
      // A reveal can select a declaration at the existing caret without a Swing caret event.
      publishCaretElement(caretElement(tab), CaretSelection.REVEAL);
    }
    request.finish(Outcome.OPENED);
    if (request instanceof Restore restore) restoreNext(restore.sequence());
  }

  private record CaretDestination(Tab tab, int offset, long editRevision) {
    CaretDestination(Tab tab, Location destination) {
      this(
          tab,
          caretOffset(tab.editor.area(), destination.line(), destination.column()),
          tab.buffer.editRevision());
    }

    void place() {
      tab.elementView.clear();
      tab.editor.area().setCaretPosition(offset);
    }

    boolean matches() {
      var caret = tab.editor.area().getCaret();
      return tab.buffer.editRevision() == editRevision
          && caret.getDot() == offset
          && caret.getMark() == offset;
    }
  }

  /// Registers the server buffer before attaching listeners that forward edits or caret changes.
  private Tab createLocationTab(Path file, StudioDocument loaded) {
    boolean design =
        file.toString().endsWith(".ae")
            && (site.designFiles().contains(file) || !site.editorFiles().contains(file));
    var tab =
        new Tab(
            design
                ? new AeEditor(file, loaded.text(), lsp)
                : AeEditor.plainText(file, loaded.text()),
            loaded,
            () -> MenuBars.dispatch(actionContext, "go.source-change"),
            () -> MenuBars.dispatch(actionContext, "view.soft-wrap-source"));
    tab.editor.area().setLineWrap(softWrap);
    designHistory.attach(tab.editor);
    tab.editor.onTypingRecorded(() -> {
      if (design) StudioDiagnostics.interaction(Interaction.DESIGN_TYPING);
      designHistory.invalidateRedo(List.of(tab.editor.file()));
    });
    if (design) {
      lsp.openDocument(file, loaded.text());
      tab.editor.setAutomaticCompletion(site.isDemo());
    }
    installActionBindings(tab.editor);
    observeLocationTab(tab, design);
    return tab;
  }

  /// Caret movement or a design edit supersedes replies for the old position or overlay.
  private void observeLocationTab(Tab tab, boolean design) {
    tab.editor
        .area()
        .addMouseListener(
            new MouseAdapter() {
              @Override
              public void mousePressed(MouseEvent event) {
                // Selecting the character already under the caret produces no caret event.
                if (current() != tab || !SwingUtilities.isLeftMouseButton(event)) return;
                navigation.authoringCaretMoved();
                if (design) language.sourceChanged();
              }
            });
    tab.editor
        .area()
        .addCaretListener(e -> {
          tab.buffer.caretMoved();
          if (current() != tab) return;
          if (!navigation.changingSelection()) {
            if (!editing.replacingText()) navigation.authoringCaretMoved();
            stopRestoringTabs();
            language.sourceChanged();
          }
          caretMoved();
        });
    tab.editor
        .area()
        .getDocument()
        .addDocumentListener(
            new DocumentListener() {
              public void insertUpdate(DocumentEvent e) {
                changed();
              }

              public void removeUpdate(DocumentEvent e) {
                changed();
              }

              public void changedUpdate(DocumentEvent e) {
                changed();
              }

              private void changed() {
                tab.buffer.edited();
                refreshTab(tab);
                if (design) {
                  editing.designEdited();
                  language.sourceChanged();
                  lsp.changeDocument(tab.editor.file(), tab.buffer.text());
                }
                stateChanged.run();
              }
            });
  }

  /// Adds to the source model before Swing can publish selection of the first tab.
  private void appendTab(Tab tab) {
    openTabs.add(tab);
    openTabMembership.add(tab);
    var file = tab.editor.file();
    tabs.addTab(SitePath.slashed(file), null, tab, file.toString());
    int index = tabs.indexOfComponent(tab);
    if (index >= 0) tabs.setTabComponentAt(index, tab.title);
  }

  /// Update membership before Swing can notify selection listeners about the removal.
  private void removeTabFromModel(int index) {
    openTabMembership.remove(openTabs.remove(index));
  }

  private void showEditorProblem(
      java.awt.Component parent,
      String title,
      String headline,
      String reason,
      String details,
      String actionId,
      Runnable retry) {
    if (!isShowing()) {
      caretStatus.accept(headline);
      return;
    }
    ProblemDetails.show(parent, title, headline, reason, details, actionId, retry);
  }

  private static String openFailureReason(IOException error) {
    if (error instanceof StudioDocument.SiteFileFailure) return error.getMessage();
    if (error instanceof java.nio.file.NoSuchFileException
        || error.getCause() instanceof java.nio.file.NoSuchFileException)
      return "The file or its folder is missing.";
    if (error instanceof java.nio.file.AccessDeniedException)
      return "Studio doesn't have permission to read the file.";
    if (error.getCause() instanceof java.nio.charset.CharacterCodingException)
      return "Save the file as UTF-8 before opening it.";
    return null;
  }

  boolean canGoBack() {
    return !disposed && !isBusy() && current() != null && navigation.canGoBack();
  }

  boolean canGoForward() {
    return !disposed && !isBusy() && current() != null && navigation.canGoForward();
  }

  boolean goBack() {
    return navigateHistory(-1);
  }

  boolean goForward() {
    return navigateHistory(1);
  }

  private boolean navigateHistory(int direction) {
    if (direction < 0 ? !canGoBack() : !canGoForward()) return false;
    rememberCurrentPosition(current());
    language.sourceChanged();
    var move = navigation.move(direction);
    openLocation(new History(move));
    return true;
  }

  private Location location(Tab tab) {
    if (tab == null) return null;
    var area = tab.editor.area();
    var root = area.getDocument().getDefaultRootElement();
    int offset = area.getCaretPosition();
    int line = root.getElementIndex(offset);
    return new Location(
        tab.editor.file(), line + 1, offset - root.getElement(line).getStartOffset() + 1);
  }

  Location currentLocation() {
    return location(current());
  }

  private void rememberCurrentPosition(Tab tab) {
    navigation.remember(location(tab));
  }

  private void recordLocation(Location location) {
    if (navigation.record(location)) stateChanged.run();
  }

  void saveCurrent(Consumer<SaveOutcome> done) {
    fileOperations.save(current(), null, done);
  }

  void overwriteCurrent(StudioDocument.SaveConflict approved, Consumer<SaveOutcome> done) {
    fileOperations.save(current(), Objects.requireNonNull(approved), done);
  }

  void saveAll(Consumer<SaveOutcome> done) {
    fileOperations.saveAll(this::dirty, done);
  }

  void saveAll(TabRevisions approval, Consumer<SaveOutcome> done) {
    fileOperations.saveAll(this::dirty, approval, done);
  }

  void saveDesignFiles(Consumer<SaveOutcome> done) {
    fileOperations.saveAll(this::dirtyDesign, done);
  }

  void reloadCurrent(Consumer<SaveOutcome> done) {
    fileOperations.reload(current(), false, done);
  }

  void discardAndReloadCurrent(Consumer<SaveOutcome> done) {
    fileOperations.reload(current(), true, done);
  }

  void discardAndReloadCurrent(Predicate<ReloadSnapshot> approved, Consumer<SaveOutcome> done) {
    fileOperations.reload(current(), true, approved, done);
  }

  /// A discarded buffer is one undo step, keeping the earlier history in place.
  void showDiscardedReload(Tab tab, ReloadState kept) {
    tab.editor.withoutHistory(
        () -> replaceChangedMiddle(tab.editor.area(), kept.text(), tab.buffer.savedText()));
    rememberReload(tab, kept, tab.buffer.reloadState());
  }

  static final String RELOAD_STEP = "Reload from disk";

  /// Undoing the reload is the builder choosing their version over the file's, so it counts as Keep
  /// my version of the text the reload read: no banner, edits from the view go through, and Save
  /// still asks before replacing that file. The status line says which version the tab now shows.
  private void rememberReload(Tab tab, ReloadState kept, ReloadState reloaded) {
    var file = fileName(tab.editor.file());
    rememberHistory(
            RELOAD_STEP,
            List.of(tab.editor.file()),
            (redo, discard, done) ->
                done.accept(
                    redo
                        ? switchReload(tab, kept, reloaded, null)
                        : switchReload(tab, reloaded, kept, reloaded.savedText())),
            () -> {},
            null)
        .outcomes("Restored your version of " + file + ".", "Reloaded " + file + ".");
  }

  /// Moves a tab from one side of a reload to the other: its text and the disk version it was
  /// loaded from. Says why not when the tab changed since.
  private String switchReload(Tab tab, ReloadState from, ReloadState to, String keptOver) {
    var file = fileName(tab.editor.file());
    if (disposed || !openTabs.contains(tab))
      return file + " was closed after the reload. Your changes are kept.";
    if (!tab.buffer.restoreReload(from, to, keptOver))
      return file + " changed after the reload. Your changes are kept.";
    tab.editor.withoutHistory(
        () -> replaceChangedMiddle(tab.editor.area(), from.text(), to.text()));
    refreshTab(tab);
    stateChanged.run();
    return null;
  }

  boolean selectPath(Path file) {
    int index = indexOf(file);
    if (index < 0) return false;
    tabs.setSelectedIndex(index);
    return true;
  }

  boolean closeCurrent() {
    if (comparing()) {
      leaveComparison();
      return true;
    }
    Tab tab = current();
    if (tab == null || isBusy() || dirty(tab)) return false;
    discardCurrent();
    return true;
  }

  void discardCurrent() {
    Tab tab = current();
    if (tab == null || isBusy()) return;
    removeTab(tab);
  }

  /// Closes a tab without asking, whatever it holds.
  void removeTab(Tab tab) {
    int index = openTabs.indexOf(tab);
    if (index < 0) return;
    designHistory.tabClosed(tab.editor.file(), tab.buffer.savedText());
    tab.elementView.clear();
    rememberCurrentPosition(current());
    if (current() == tab) navigation.advance();
    navigation.changeSelection(() -> {
      removeTabFromModel(index);
      editing.removeRecovery(tab.editor.file());
      tabs.removeTabAt(index);
    });
    if (navigation.afterClose(location(current()))) stateChanged.run();
    if (tab.editor.isDesignFile()) lsp.closeDocument(tab.editor.file());
    tab.editor.dispose();
    stateChanged.run();
  }

  void dispose() {
    if (disposed || disposeRequested) return;
    if (operations.formatLocked()) {
      disposeRequested = true;
      return;
    }
    disposeNow();
  }

  void disposeNow() {
    if (disposed) return;
    disposed = true;
    elementRename.close();
    stopRestoringTabs();
    language.sourceChanged();
    OPEN_EDITORS.remove(this);
    search.disposeSearch();
    comparisonSearch.disposeSearch();
    openTabs.forEach(tab -> {
      tab.elementView.clear();
      if (tab.editor.isDesignFile()) lsp.closeDocument(tab.editor.file());
      tab.editor.dispose();
    });
    openTabs.clear();
    openTabMembership.clear();
    editing.clearRecovery();
    removedTabs.forEach(tab -> tab.editor.dispose());
    designHistory.close();
    fileQueue.shutdown();
    removedTabs.clear();
    tabs.removeAll();
  }

  /// Refreshes diagnostics, banners and tab marks without replacing document text.
  void refresh(boolean selectionMissing) {
    for (var tab : openTabs) {
      tab.editor.refresh();
      refreshTab(tab);
    }
    var selected = selectedEditor();
    caretMoved(selectionMissing || selected != null && selected.area().isFocusOwner());
    revalidate();
    repaint();
  }

  /// Gives the current file's text keyboard focus, as a window opening on the editor does.
  void focusText() {
    if (comparison != null) {
      if (leaveFindingComparison != null) DockHost.focusIn(comparison);
      else if (comparisonText != null) comparisonText.requestFocusInWindow();
      else if (comparisonChat.isVisible() && comparisonChat.isEnabled())
        comparisonChat.requestFocusInWindow();
      else comparisonPause.requestFocusInWindow();
      return;
    }
    var tab = current();
    if (tab != null) {
      tab.editor.area().requestFocusInWindow();
    } else if (restoring()) openDesign.requestFocusInWindow();
  }

  /// A hidden editor's caret may have moved before it had a viewport to scroll.
  JComponent revealDiagnosticCaret() {
    var area = current().editor.area();
    try {
      var position = area.modelToView2D(area.getCaretPosition());
      if (position != null) area.scrollRectToVisible(position.getBounds());
    } catch (BadLocationException impossible) {
      throw new IllegalStateException(impossible);
    }
    return area;
  }

  boolean canSearch() {
    return comparison == null ? canEdit(current()) : comparisonText != null;
  }

  void showFind() {
    if (canSearch()) {
      if (comparison == null) search.showFind();
      else comparisonSearch.showFind();
    }
  }

  void showReplace() {
    if (comparison != null) {
      if (actionContext != null) actionContext.status("Open the working file to replace text.");
    } else if (canSearch()) search.showReplace();
  }

  private org.fife.ui.rsyntaxtextarea.RSyntaxTextArea searchArea() {
    return comparison == null && canEdit(current()) ? current().editor.area() : null;
  }

  private void closeSearch() {
    search.setVisible(false);
    focusText();
  }

  private JTextComponent clipboardTarget() {
    if (actionSource != null) return actionSource.editor.area();
    var focus = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
    if (focus instanceof JTextComponent text && SwingUtilities.isDescendingFrom(text, this))
      return text;
    if (comparison != null) return comparisonText;
    var editor = selectedEditor();
    return editor == null ? null : editor.area();
  }

  String clipboardUnavailableReason(String id) {
    var target = clipboardTarget();
    if (target == null || !target.isEnabled()) return "Focus a text field or open a file.";
    if ((id.equals("edit.cut") || id.equals("edit.paste") || id.equals("edit.delete"))
        && !clipboardEditable(target)) return "This text cannot be edited.";
    if ((id.equals("edit.cut") || id.equals("edit.copy") || id.equals("edit.delete"))
        && target.getSelectionStart() == target.getSelectionEnd()) return "Select text first.";
    if (id.equals("edit.paste")) {
      try {
        if (!Toolkit.getDefaultToolkit()
            .getSystemClipboard()
            .isDataFlavorAvailable(DataFlavor.stringFlavor))
          return "There is no text on the clipboard.";
      } catch (HeadlessException | IllegalStateException | SecurityException unavailable) {
        return "The clipboard is not available.";
      }
    }
    return null;
  }

  /// The selected file can be write-locked even when its Swing text component is editable.
  private boolean clipboardEditable(JTextComponent target) {
    if (!target.isEditable()) return false;
    var editor = selectedEditor();
    return editor == null || target != editor.area() || canEdit(current());
  }

  void clipboardAction(String id) {
    var target = clipboardTarget();
    if (target == null) return;
    switch (id) {
      case "edit.cut" -> target.cut();
      case "edit.copy" -> target.copy();
      case "edit.paste" -> target.paste();
      case "edit.delete" -> target.replaceSelection("");
      case "edit.select-all" -> target.selectAll();
      default -> throw new IllegalArgumentException(id);
    }
  }

  boolean hasFindingAtAction() {
    var editor = selectedEditor();
    return editor != null && editor.hasFindingAt(actionLine(editor, actionOffset(editor)));
  }

  void openFindingAtAction() {
    var editor = selectedEditor();
    if (editor != null) editor.openFindingAt(actionLine(editor, actionOffset(editor)));
  }

  private int actionOffset(AeEditor editor) {
    return actionSource == null ? editor.area().getCaretPosition() : actionSource.offset;
  }

  Optional<LanguageServer.Element> editorElementAtAction() {
    var editor = selectedEditor();
    if (editor == null || !editor.isDesignFile()) return Optional.empty();
    return editorElementAt(editor, actionOffset(editor));
  }

  private Optional<LanguageServer.Element> editorElementAt(AeEditor editor, int offset) {
    var point = sourcePosition(editor.area(), offset);
    return elementAt(lsp.elements(), fileName(editor.file()), point);
  }

  boolean canFormatDocument() {
    return currentIsDesignFile() && canEdit(current());
  }

  boolean currentIsDesignFile() {
    var tab = current();
    return tab != null && tab.editor.isDesignFile();
  }

  boolean undoCurrent() {
    if (!canUndoCurrent()) return false;
    var tab = current();
    tab.editor.area().undoLastAction();
    return true;
  }

  boolean redoCurrent() {
    if (!canRedoCurrent()) return false;
    var tab = current();
    tab.editor.area().redoLastAction();
    return true;
  }

  boolean canUndoCurrent() {
    var tab = current();
    return !designHistory.replaying() && canEdit(tab) && tab.editor.area().canUndo();
  }

  boolean canRedoCurrent() {
    var tab = current();
    return !designHistory.replaying() && canEdit(tab) && tab.editor.area().canRedo();
  }

  boolean nextTab() {
    if (!canNextTab()) return false;
    if (comparing() && (diskComparison == null || tabs.getTabCount() == 1)) {
      leaveComparison();
      return true;
    }
    tabs.setSelectedIndex((tabs.getSelectedIndex() + 1) % tabs.getTabCount());
    return true;
  }

  boolean canNextTab() {
    return !disposed && tabs.getTabCount() >= (comparing() ? 1 : 2);
  }

  boolean canToggleCommentCurrent() {
    var tab = current();
    if (!currentIsDesignFile() || !canEdit(tab)) return false;
    var action =
        tab.editor.area().getActionMap().get(RSyntaxTextAreaEditorKit.rstaToggleCommentAction);
    return action != null && action.isEnabled();
  }

  boolean toggleCommentCurrent() {
    if (!canToggleCommentCurrent()) return false;
    var tab = current();
    var action =
        tab.editor.area().getActionMap().get(RSyntaxTextAreaEditorKit.rstaToggleCommentAction);
    action.actionPerformed(new ActionEvent(tab.editor.area(), ActionEvent.ACTION_PERFORMED, ""));
    return true;
  }

  private boolean canEdit(Tab tab) {
    return !disposed && !comparing() && !isBusy() && tab != null && tab.editor.area().isEditable();
  }

  boolean canGoToLine() {
    return !disposed && current() != null;
  }

  /// Moves the caret to what the builder typed: a 1-based line, or `line:column`. Back returns to
  /// where the caret was. Nothing moves when the text is not a place in the file.
  ///
  /// @return null once the caret moved, otherwise a plain sentence saying what to fix
  String goToLine(String text) {
    var tab = current();
    if (disposed || tab == null) return "Open a design file first.";
    var root = tab.editor.area().getDocument().getDefaultRootElement();
    var target =
        EditorNavigation.parseLine(
            text,
            root.getElementCount(),
            line -> {
              var element = root.getElement(line - 1);
              return element.getEndOffset() - element.getStartOffset();
            });
    if (target.problem() != null) return target.problem();
    rememberCurrentPosition(tab);
    caret(target.line(), target.column());
    recordLocation(location(tab));
    return null;
  }

  /// Puts the caret at a 1-based line and column of the current file, clamped to the text, and
  /// focuses the editor. Does nothing when no file is open.
  void caret(int line, int column) {
    language.sourceChanged();
    navigation.advance();
    placeCaret(line, column, true);
  }

  /// Skips a place in a closed design. A caller can continue restoring its other surfaces only if
  /// the workspace and any tab selected here are still current after Swing listeners run.
  boolean restoreOpenElement(Path file, int line, int column) {
    if (disposed || disposeRequested) return false;
    var tab = openTab(file);
    if (tab == null || line < 1) return true;
    long intent = navigation.generation();
    long caret = tab.buffer.caretRevision();
    long selected = selectLocationTab(tab);
    // Tab listeners can synchronously navigate again. The original caret belongs to this tab
    // only while it is still selected by the return.
    if (!ownsReturnSelection(tab, intent, selected) || caret != tab.buffer.caretRevision())
      return false;
    navigation.changeSelection(() -> positionCaret(tab.editor.area(), line, column));
    return ownsReturnSelection(tab, intent, selected);
  }

  private boolean ownsReturnSelection(Tab tab, long intent, long selected) {
    return !disposed
        && !disposeRequested
        && current() == tab
        && intent == navigation.generation()
        && selected == navigation.selectionRevision();
  }

  private void placeCaret(int line, int column, boolean focus) {
    var tab = current();
    if (tab == null) return;

    var area = tab.editor.area();
    positionCaret(area, line, column);
    if (focus) area.requestFocusInWindow();
  }

  private static void positionCaret(JTextComponent area, int line, int column) {
    area.setCaretPosition(caretOffset(area, line, column));
  }

  private static int caretOffset(JTextComponent area, int line, int column) {
    var root = area.getDocument().getDefaultRootElement();
    int clampedLine = Math.max(1, Math.min(line, root.getElementCount()));
    var row = root.getElement(clampedLine - 1);
    int start = row.getStartOffset();
    int end = Math.min(row.getEndOffset() - 1, area.getDocument().getLength());
    return start + Math.min(Math.max(1, column) - 1, end - start);
  }

  /// The 1-based line of the caret in the current file, or 0 when no file is open.
  int caretLine() {
    var tab = current();
    if (tab == null) {
      return 0;
    }

    var area = tab.editor.area();
    return area.getDocument().getDefaultRootElement().getElementIndex(area.getCaretPosition()) + 1;
  }

  /// The 1-based column of the caret in the current file, or 0 when no file is open.
  int caretColumn() {
    var tab = current();
    if (tab == null) return 0;
    var area = tab.editor.area();
    var root = area.getDocument().getDefaultRootElement();
    int line = root.getElementIndex(area.getCaretPosition());
    return area.getCaretPosition() - root.getElement(line).getStartOffset() + 1;
  }

  /// The file of the selected tab, or null when no file is open.
  Path currentFile() {
    var tab = current();
    return tab == null ? null : tab.editor.file();
  }

  void onSelectedFileChanged(Consumer<Path> listener) {
    selectedFileChanged = listener;
    listener.accept(currentFile());
  }

  enum CaretSelection {
    FOLLOW,
    REVEAL
  }

  /// Reports the element at the caret on a move or an explicit reveal. The name can be null.
  void onElementAtCaret(
      LongSupplier selectionRevision, BiConsumer<String, CaretSelection> listener) {
    elementSelectionRevision = selectionRevision;
    elementAtCaret = listener;
  }

  /// Puts the caret at the start of an element's declaration, opening its file.
  void reveal(String element) {
    lsp.elements().stream()
        .filter(e -> element != null && element.equals(e.name()))
        .findFirst()
        .ifPresent(this::reveal);
  }

  boolean reveal(LanguageServer.Element element) {
    var location = ElementLocation.from(element, site.designFiles());
    location.ifPresent(value -> reveal(element, value));
    return location.isPresent();
  }

  void reveal(LanguageServer.Element element, ElementLocation location) {
    openElement(
        new Location(location.file(), location.line(), declarationColumn(element)),
        element.last() + 1);
  }

  private void openElement(Location destination, int lastLine) {
    // A caret move or a new selection can supersede a pending reveal without opening another file.
    var caret = navigation.authoringCaretRevision();
    var selection = elementSelectionRevision.getAsLong();
    openDocument(
        new EditorOpen.Element(
            destination,
            lastLine,
            () ->
                caret == navigation.authoringCaretRevision()
                    && selection == elementSelectionRevision.getAsLong()));
  }

  private static int declarationColumn(LanguageServer.Element element) {
    int start = element.firstCharacter();
    return start < 0 || start == Integer.MAX_VALUE ? 1 : start + 1;
  }

  /// Whether the file has a tab, whether or not the engine has checked its text yet.
  boolean hasTab(Path file) {
    return indexOf(file) >= 0;
  }

  private int indexOf(Path file) {
    for (int i = 0; i < openTabs.size(); i++) {
      if (openTabs.get(i).editor.file().equals(file)) {
        return i;
      }
    }
    return -1;
  }

  Tab current() {
    int i = tabs.getSelectedIndex();
    return i < 0 ? null : openTabs.get(i);
  }

  /// Puts the banner for the server's state, and the mark for the file's state, on one tab.
  void refreshTab(Tab tab) {
    String text = tab.buffer.text();
    boolean dirty = tab.buffer.dirty();
    editing.updateRecovery(tab.editor.file(), text, dirty);
    tab.bannerSlot.refresh(
        tab.buffer,
        fileName(tab.editor.file()),
        () -> tab.editor.isDesignFile() ? bannerFor.apply(tab.editor.file()) : null,
        id -> {
          if (!disposed && current() == tab && actionContext != null)
            MenuBars.dispatch(actionContext, id);
        });
    tab.title.mark(
        dirty,
        tab.editor.isDesignFile()
            && lsp.diagnostics().stream()
                .anyMatch(d ->
                    org.assemblyengine.studio.lsp.SolveStanding.designError(d)
                        && d.file().equals(tab.editor.file().toString())));
    if (current() == tab) checkDiskComparison();
  }

  /// Coordinates have a separate status slot from editor outcomes and refusals.
  void reportCaretPositionTo(Consumer<String> position) {
    caretPosition = position;
    publishCaretPosition();
  }

  private void publishCaretPosition() {
    if (comparing()) return;
    int line = caretLine();
    caretPosition.accept(line == 0 ? "" : "Line " + line + ", column " + caretColumn());
  }

  /// Reports the caret position and the element under it for the selected tab.
  private void caretMoved() {
    caretMoved(true);
  }

  private void caretMoved(boolean select) {
    if (!disposed) placeChanged.run();
    publishCaretPosition();
    var tab = current();
    if (tab == null) {
      elementAtCaret.accept(null, CaretSelection.FOLLOW);
      return;
    }

    var element = caretElement(tab);
    var crumb = breadcrumb(fileName(tab.editor.file()), element);
    tab.crumb.setText(crumb);
    tab.crumb.setToolTipText(crumb);
    tab.crumb.getAccessibleContext().setAccessibleName(crumb);
    if (select) publishCaretElement(element, CaretSelection.FOLLOW);
  }

  private Optional<LanguageServer.Element> caretElement(Tab tab) {
    if (!tab.editor.isDesignFile()) return Optional.empty();
    var area = tab.editor.area();
    var point = sourcePosition(area, area.getCaretPosition());
    // While the engine starts, the caret stays in the element the last engine listed there.
    return elementAt(lsp.shownElements(), fileName(tab.editor.file()), point);
  }

  private void publishCaretElement(
      Optional<LanguageServer.Element> element, CaretSelection source) {
    // A design edit translates the source caret along with the text. That is not a navigation.
    if (!editing.replacingText())
      elementAtCaret.accept(element.map(LanguageServer.Element::name).orElse(null), source);
  }

  private static Position sourcePosition(JTextComponent area, int offset) {
    var root = area.getDocument().getDefaultRootElement();
    int line = root.getElementIndex(offset);
    return new Position(line, offset - root.getElement(line).getStartOffset());
  }

  /// Engine spans are half-open UTF-16 ranges. A line-only listing can still locate a unique
  /// declaration, but cannot decide between overlapping declarations on the same line.
  private static Optional<LanguageServer.Element> elementAt(
      List<LanguageServer.Element> elements, String file, Position point) {
    LanguageServer.Element owner = null;
    for (var element : elements) {
      if (!file.equals(element.path())
          || !element.containsPosition(point.line(), point.character())) continue;
      if (owner != null) return Optional.empty();
      owner = element;
    }
    return Optional.ofNullable(owner);
  }

  private static String breadcrumb(String file, Optional<LanguageServer.Element> element) {
    return element.map(e -> file + "  ›  " + e.name() + "  ›  " + e.kind()).orElse(file);
  }

  /// One open file: its editor, breadcrumb and banner slot.
  static final class Tab extends StudioPanel {
    private static final int CRUMB_HEIGHT = StudioTheme.px("control-height-compact");

    final AeEditor editor;
    final SourceChangeMarks changes;
    final EditorBuffer buffer;
    final JLabel crumb = Ui.small("", "text-secondary");
    final TabBanners bannerSlot = new TabBanners();
    private final TabTitle title;
    private final ElementSourceView elementView;

    void saving(boolean saving) {
      title.saving(saving);
    }

    Tab(AeEditor editor, StudioDocument document, Runnable revealChange, Runnable softWrap) {
      super(new TabLayout());
      this.editor = editor;
      elementView = new ElementSourceView(editor.area(), editor.component().getViewport());
      buffer = new EditorBuffer(document, editor.area()::getText);
      title = new TabTitle(editor.file());

      var crumbRow = new StudioPanel(new BorderLayout());
      StudioTheme.bg(crumbRow, "surface-editor");
      crumbRow.setBorder(Ui.line(0, 0, StudioTheme.px("stroke-hairline"), 0));
      crumbRow.setPreferredSize(new Dimension(10, CRUMB_HEIGHT));
      crumbRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, CRUMB_HEIGHT));
      crumbRow.add(PaneContent.bar(crumb), BorderLayout.CENTER);

      changes = new SourceChangeMarks(editor.component(), revealChange, softWrap);
      ((TabLayout) getLayout()).setComponents(crumbRow, bannerSlot, changes);
      add(crumbRow);
      add(bannerSlot);
      add(changes);
    }
  }

  /// Sizes the banner from the tab's current width before allocating the editor's remaining space.
  private static final class TabLayout implements LayoutManager {
    private Component crumb;
    private Container bannerSlot;
    private Component editor;

    void setComponents(Component crumb, Container bannerSlot, Component editor) {
      this.crumb = crumb;
      this.bannerSlot = bannerSlot;
      this.editor = editor;
    }

    @Override
    public void addLayoutComponent(String name, java.awt.Component component) {}

    @Override
    public void removeLayoutComponent(java.awt.Component component) {}

    @Override
    public Dimension preferredLayoutSize(Container parent) {
      synchronized (parent.getTreeLock()) {
        var crumbSize = crumb.getPreferredSize();
        var editorSize = editor.getPreferredSize();
        int width = Math.max(Math.max(crumbSize.width, editorSize.width), naturalBannerWidth());
        var bannerSize = preferredBannerSize(width);
        var insets = parent.getInsets();
        return new Dimension(
            width + insets.left + insets.right,
            crumbSize.height + bannerSize.height + editorSize.height + insets.top + insets.bottom);
      }
    }

    @Override
    public Dimension minimumLayoutSize(Container parent) {
      synchronized (parent.getTreeLock()) {
        var crumbSize = crumb.getMinimumSize();
        var editorSize = editor.getMinimumSize();
        int minimumWidth = Math.max(crumbSize.width, editorSize.width);
        int availableWidth = parent.getWidth() - parent.getInsets().left - parent.getInsets().right;
        int measureWidth = Math.max(minimumWidth, availableWidth);
        if (measureWidth <= 0) measureWidth = naturalBannerWidth();
        var bannerSize = preferredBannerSize(measureWidth);
        var insets = parent.getInsets();
        return new Dimension(
            minimumWidth + insets.left + insets.right,
            crumbSize.height + bannerSize.height + editorSize.height + insets.top + insets.bottom);
      }
    }

    @Override
    public void layoutContainer(Container parent) {
      synchronized (parent.getTreeLock()) {
        var insets = parent.getInsets();
        int x = insets.left;
        int y = insets.top;
        int width = Math.max(0, parent.getWidth() - insets.left - insets.right);
        int availableHeight = Math.max(0, parent.getHeight() - insets.top - insets.bottom);
        int crumbHeight = Math.min(crumb.getPreferredSize().height, availableHeight);
        crumb.setBounds(x, y, width, crumbHeight);
        y += crumbHeight;
        availableHeight -= crumbHeight;

        int bannerHeight = Math.min(preferredBannerSize(width).height, availableHeight);
        bannerSlot.setBounds(x, y, width, bannerHeight);
        y += bannerHeight;
        availableHeight -= bannerHeight;
        editor.setBounds(x, y, width, availableHeight);
      }
    }

    private int naturalBannerWidth() {
      if (bannerSlot.getComponentCount() == 0) {
        return 0;
      }
      var banner = bannerSlot.getComponent(0);
      return banner instanceof Banner responsive ? responsive.getPreferredSize().width : 0;
    }

    private Dimension preferredBannerSize(int width) {
      if (bannerSlot.getComponentCount() == 0) {
        return new Dimension(width, 0);
      }
      var banner = bannerSlot.getComponent(0);
      if (banner instanceof Banner responsive) return responsive.preferredSizeForWidth(width);
      return banner.getPreferredSize();
    }
  }

  /// Decorative header children leave mouse input and the path tooltip to the tabbed pane. A child
  /// tooltip registers mouse listeners that would intercept presses before FlatLaf.
  private static final class TabTitle extends StudioPanel {
    private static final int GAP = StudioTheme.px("space-6");

    private final Dot dot = new Dot();
    private final JLabel error =
        new JLabel(
            org.assemblyengine.studio.ui.Icons.get(
                "error", StudioTheme.px("icon-sm"), "danger-text"));
    private final JComponent saving = Progress.spinner("Saving design file");
    private final Component savingGap = Box.createHorizontalStrut(GAP);
    private String description;

    private final JLabel name;

    TabTitle(Path file) {
      setLayout(new BoxLayout(this, BoxLayout.X_AXIS));
      setOpaque(false);
      getAccessibleContext().setAccessibleName(file.toString());
      name = new JLabel(file.getFileName().toString());
      name.setName("tabTitleName");
      add(name);
      add(Box.createHorizontalStrut(GAP));
      error.getAccessibleContext().setAccessibleName("Has errors");
      add(error);
      dot.setName("unsavedDesignFile");
      add(dot);
      saving.setName("savingDesignFile");
      add(savingGap);
      add(saving);
      saving(false);
    }

    void label(String label) {
      if (!label.equals(name.getText())) {
        name.setText(label);
        revalidate();
      }
    }

    void mark(boolean unsaved, boolean hasErrors) {
      dot.setVisible(unsaved);
      error.setVisible(hasErrors);
      description =
          unsaved
              ? (hasErrors ? "Unsaved, has errors" : "Unsaved")
              : (hasErrors ? "Has errors" : null);
      describe();
    }

    void saving(boolean active) {
      savingGap.setVisible(active);
      saving.setVisible(active);
      describe();
    }

    private void describe() {
      var status = saving.isVisible() ? "Saving design file" : description;
      getAccessibleContext().setAccessibleDescription(status);
      // Swing exposes its page, not the custom header, in the accessible tab list.
      var tabs = (JTabbedPane) SwingUtilities.getAncestorOfClass(JTabbedPane.class, this);
      if (tabs == null) return;
      int index = tabs.indexOfTabComponent(this);
      if (index >= 0) {
        tabs.getAccessibleContext()
            .getAccessibleChild(index)
            .getAccessibleContext()
            .setAccessibleDescription(status);
      }
    }
  }

  /// The shortest trailing part of each path that no other path in the list ends with: the file
  /// name, then as many parent folders as two tabs of the same name need, such as
  /// `sector_15/piers.ae`.
  static List<String> uniqueLabels(List<Path> files) {
    var labels = new ArrayList<String>();
    for (var file : files) {
      int depth = 1;
      int most = file.getNameCount();
      while (depth < most && sharesSuffix(file, files, depth)) depth++;
      labels.add(SitePath.slashed(file.subpath(Math.max(0, most - depth), most)));
    }
    return labels;
  }

  private static boolean sharesSuffix(Path file, List<Path> files, int depth) {
    var mine = suffix(file, depth);
    for (var other : files)
      if (!other.equals(file) && suffix(other, depth).equals(mine)) return true;
    return false;
  }

  private static Path suffix(Path file, int depth) {
    int count = file.getNameCount();
    return file.subpath(Math.max(0, count - depth), count);
  }

  /// Labels every tab after one opens or closes, since a new tab can make an old label ambiguous
  /// and a closed one can make it needlessly long.
  private void relabelTabs() {
    var files = openTabs.stream().map(tab -> tab.editor.file()).toList();
    var labels = uniqueLabels(files);
    for (int i = 0; i < openTabs.size(); i++) openTabs.get(i).title.label(labels.get(i));
  }

  private static final class Dot extends JComponent {
    private static final int DIAMETER = StudioTheme.px("space-6");

    Dot() {
      var size = new Dimension(DIAMETER, DIAMETER);
      setPreferredSize(size);
      setMaximumSize(size);
      setAlignmentY(0.5f);
    }

    @Override
    protected void paintComponent(Graphics g) {

      ((Graphics2D) g)
          .setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
      g.setColor(StudioTheme.color("text-primary"));
      g.fillOval(0, 0, DIAMETER, DIAMETER);
    }
  }
}
