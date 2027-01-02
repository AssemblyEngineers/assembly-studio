package org.assemblyengine.studio.workspace.editor;

import com.formdev.flatlaf.FlatClientProperties;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.KeyboardFocusManager;
import java.awt.Point;
import java.awt.Window;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.event.WindowFocusListener;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.nio.charset.CharacterCodingException;
import java.nio.file.AccessDeniedException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.text.BadLocationException;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.KeyBindings;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.actions.RowMenuPlacement;
import org.assemblyengine.studio.checkpoint.CheckpointStore;
import org.assemblyengine.studio.contracts.DesignFiles;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.diagnostics.StudioDiagnostics;
import org.assemblyengine.studio.diagnostics.StudioDiagnostics.Interaction;
import org.assemblyengine.studio.documents.ReviewDraft;
import org.assemblyengine.studio.documents.StudioDocument;
import org.assemblyengine.studio.documents.StudioDocument.ReloadSnapshot;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.editor.AeEditor;
import org.assemblyengine.studio.extensions.ExtensionRecovery;
import org.assemblyengine.studio.kits.KitDocument;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.SolveStanding;
import org.assemblyengine.studio.proposal.Proposal;
import org.assemblyengine.studio.proposal.Review;
import org.assemblyengine.studio.proposal.SolverAcceptance;
import org.assemblyengine.studio.proposal.SolverOffer;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.EmptyState;
import org.assemblyengine.studio.ui.FocusReturn;
import org.assemblyengine.studio.ui.PaneContent;
import org.assemblyengine.studio.ui.ProblemDetails;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Tabs;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.workspace.dock.PaneChrome;
import org.assemblyengine.studio.workspace.dock.ToolWindow;
import org.assemblyengine.studio.workspace.editor.EditorBuffer.ReloadGuard;
import org.assemblyengine.studio.workspace.editor.EditorBuffer.ReloadState;
import org.assemblyengine.studio.workspace.editor.EditorLanguageActions.PositionalAction;
import org.assemblyengine.studio.workspace.editor.EditorNavigation.Destination;
import org.assemblyengine.studio.workspace.editor.EditorNavigation.Location;
import org.assemblyengine.studio.workspace.editor.EditorOpen.History;
import org.assemblyengine.studio.workspace.editor.EditorOpen.Jump;
import org.assemblyengine.studio.workspace.editor.EditorOpen.Outcome;
import org.assemblyengine.studio.workspace.editor.EditorOpen.Rename;
import org.assemblyengine.studio.workspace.editor.EditorOpen.Request;
import org.assemblyengine.studio.workspace.editor.EditorOpen.Restoration;
import org.assemblyengine.studio.workspace.editor.EditorOpen.Restore;
import org.assemblyengine.studio.workspace.editor.EditorOpen.Visit;
import org.assemblyengine.studio.workspace.site.ElementLocation;
import org.assemblyengine.studio.workspace.site.SiteDiskChange;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.jspecify.annotations.Nullable;

/// The editor area: one tab per open design file.
///
/// Each tab has a breadcrumb of the element under the caret, taken from the language server's
/// elements, and a slot for the banner the server's state calls for. A file opens at most once:
/// opening it again selects its tab.
public final class EditorPanel extends ToolWindow
    implements ExtensionEditing, DesignFileEditing, PaneChrome, SolveEditing {
  private static final List<EditorPanel> OPEN_EDITORS = new CopyOnWriteArrayList<>();

  public static List<ExtensionRecovery.Copy> allRecoverySnapshots() {
    return OPEN_EDITORS.stream().flatMap(editor -> editor.recoverySnapshots().stream()).toList();
  }

  private final DemoSite site;
  private final LanguageServer lsp;
  private final EditorLanguageActions language;
  private final OpenFiles openFiles;
  private final FileTabs tabs;

  /// The open files in strip order, a read-only view of [#openFiles].
  private final List<Tab> openTabs;

  private @Nullable String selectedElement;

  private final CardLayout contentCards = new CardLayout();
  private final JPanel content = new StudioPanel(contentCards);
  private final JButton openDesign = Buttons.secondary("Go to file…", Buttons.Height.COMPACT);
  private final EditorSearch search = new EditorSearch(this::searchArea, this::closeSearch);
  private final SessionOperations operations;
  private final EditorFileQueue fileQueue;
  private final EditorFileOperations fileOperations;
  private final FormatSession.Participant formatParticipant;
  private final TabBuffers buffers;
  private final EditorTextCommands textCommands;
  private final TabKits kits;
  private final AtomicReference<@Nullable Runnable> nextReviewAdmission = new AtomicReference<>();
  private final DiskActivity disk;
  private final EditorElementRename elementRename;
  private boolean softWrap;
  private final EditorNavigation navigation = new EditorNavigation();
  private final EditorGate gate;
  private Runnable placeChanged = () -> {};
  private @Nullable Restoration tabRestoration;

  /// The latest read for a tab that takes the builder to its file.
  private EditorNavigation.@Nullable PendingOpen arriving;

  private @Nullable ActionContext actionContext;
  private final SourceMenu.MenuSource menuSource = new SourceMenu.MenuSource();
  private @Nullable Tab selectedTab;
  private final EditorOpenDelivery openDelivery;
  private Consumer<Runnable> diagnosticDelivery;
  private Consumer<Runnable> solveAcceptanceDelivery = SwingUtilities::invokeLater;
  private @Nullable Window focusWindow;
  private final WindowFocusListener followDiskOnFocus =
      new WindowAdapter() {
        @Override
        public void windowGainedFocus(WindowEvent event) {
          followDisk();
        }
      };

  private final EditorEditingState editing;

  public List<ExtensionRecovery.Copy> recoverySnapshots() {
    return editing.recoverySnapshots();
  }

  private final Consumer<String> caretStatus;
  private final CaretReport caret;
  private final Function<Path, @Nullable JComponent> bannerFor;

  private final WorkspaceEditing workspaceEditing;

  private final HistoryConfirmations confirmations;
  private final DesignHistory designHistory =
      new DesignHistory(
          this::openEditor,
          this::historyChanged,
          this::historyBusyReason,
          this::reportHistory,
          this::historySavedText,
          this::confirmUndo,
          this::confirmDiscard);

  // The constructor builds the gate and the confirmations before anything can undo.
  private void historyChanged() {
    gate.changed();
  }

  private void confirmUndo(
      String name,
      List<Path> files,
      DesignHistory.@Nullable CheckDiscard check,
      Consumer<@Nullable String> decision) {
    confirmations.undo(name, files, check, decision);
  }

  private void confirmDiscard(
      String name,
      DesignHistory.Discard discard,
      DesignHistory.CheckDiscard check,
      Consumer<@Nullable String> decision) {
    confirmations.discard(name, discard, check, decision);
  }

  private final JPanel authoring = new StudioPanel(new BorderLayout());
  private final MoveNotice moveNotice = new MoveNotice(() -> actionContext);
  private final EditorComparison comparison =
      new EditorComparison(new ComparisonSource(), authoring);

  /// The selected source as the comparison covering it sees it.
  private final class ComparisonSource implements EditorComparison.Source {
    @Override
    public @Nullable AeEditor selectedEditor() {
      return EditorPanel.this.selectedEditor();
    }

    @Override
    public SourceRevision sourceRevision() {
      return EditorPanel.this.sourceRevision();
    }

    @Override
    public void revealCaret() {
      revealDiagnosticCaret();
    }

    @Override
    public boolean isCurrentDraft(ReloadGuard draft) {
      return EditorPanel.this.isCurrentDraft(draft);
    }

    @Override
    public EditorBuffer.@Nullable DiskConflict diskObservation() {
      return EditorPanel.this.diskObservation();
    }

    @Override
    public void caretVisibilityChanged() {
      caret.comparisonCaretVisibilityChanged();
    }

    @Override
    public void stateChanged() {
      gate.changed();
    }
  }

  public void reviewDiff(@Nullable JComponent next) {
    comparison.reviewDiff(next);
  }

  public boolean showFindingComparison(JComponent owner, Runnable leave) {
    return comparison.showFinding(owner, leave);
  }

  public void closeFindingComparison(JComponent owner) {
    comparison.closeFinding(owner);
  }

  public void comparisonActions(ActionContext actions, Runnable openSource, Runnable pause) {
    comparison.bindReviewActions(actions, openSource, pause);
  }

  public void comparisonAvailability(
      @Nullable String source, @Nullable String chat, boolean hasConversation) {
    comparison.reviewAvailability(source, chat, hasConversation);
  }

  public void resetComparisonSearch() {
    comparison.resetReviewSearch();
  }

  public boolean comparing() {
    return comparison.comparing();
  }

  public OptionalInt comparisonAfterLine(String path) {
    return comparison.reviewAfterLine(path);
  }

  public boolean comparisonHasFocus(@Nullable Component focus) {
    return comparison.hasFocus(focus);
  }

  @Override
  public void paneOptions(@Nullable JComponent options) {
    tabs.putClientProperty(FlatClientProperties.TABBED_PANE_TRAILING_COMPONENT, options);
    Tabs.focusUnderline(tabs, false);
  }

  @Override
  public JComponent paneHeader() {
    return tabs;
  }

  /// @param caretStatus receives editor outcomes and positions until a position sink is set
  /// @param bannerFor gives the banner a file's tab shows for the server's state, or null for none
  public EditorPanel(
      DemoSite site, Consumer<String> caretStatus, Function<Path, @Nullable JComponent> bannerFor) {
    this(site, caretStatus, bannerFor, new SessionOperations());
  }

  public EditorPanel(
      DemoSite site,
      Consumer<String> caretStatus,
      Function<Path, @Nullable JComponent> bannerFor,
      SessionOperations operations) {
    this(site, caretStatus, bannerFor, operations, site.lsp());
  }

  public EditorPanel(
      DemoSite site,
      Consumer<String> caretStatus,
      Function<Path, @Nullable JComponent> bannerFor,
      SessionOperations operations,
      LanguageServer languageServer) {
    this(site, caretStatus, bannerFor, operations, languageServer, new EditorOpenDelivery());
  }

  EditorPanel(
      DemoSite site,
      Consumer<String> caretStatus,
      Function<Path, @Nullable JComponent> bannerFor,
      SessionOperations operations,
      LanguageServer languageServer,
      EditorOpenDelivery openDelivery) {
    super("editor", null, "design-file");
    this.operations = Objects.requireNonNull(operations);
    gate = new EditorGate(operations, navigation, comparison, this::disposeNow);
    openFiles = new OpenFiles(site.root(), gate::closed, gate::changed);
    tabs = openFiles.strip();
    openTabs = openFiles.all();
    this.openDelivery = openDelivery;
    diagnosticDelivery = openDelivery::post;
    fileQueue = new EditorFileQueue(operations);
    disk = new DiskActivity(languageServer);
    confirmations = new HistoryConfirmations(site, fileQueue, this::historySavedText, this);
    editing = new EditorEditingState(site.root());
    fileOperations =
        new EditorFileOperations(
            fileQueue,
            languageServer,
            operations,
            openFiles,
            disk,
            new FileOperationTabs(),
            gate,
            navigation);
    buffers =
        new TabBuffers(
            site,
            languageServer,
            openFiles,
            navigation,
            designHistory,
            fileOperations,
            gate,
            editing,
            this::refreshTab);
    workspaceEditing =
        new WorkspaceEditing(
            site,
            site::designFiles,
            fileQueue,
            disk,
            gate,
            openFiles,
            buffers,
            designHistory,
            this::removeTab);
    formatParticipant =
        new FormatSession.Participant(
            site.root(), gate, openFiles, disk, fileOperations, workspaceEditing);
    elementRename =
        new EditorElementRename(
            site,
            languageServer,
            operations,
            fileQueue,
            openFiles,
            disk,
            gate,
            workspaceEditing,
            new RenameWrites());
    this.site = site;
    this.lsp = languageServer;
    language =
        new EditorLanguageActions(site.root(), site.isDemo(), languageServer, new LanguageView());
    this.caretStatus = caretStatus;
    caret =
        new CaretReport(
            this::current, languageServer, editing, this::comparing, this::placeMoved, caretStatus);
    textCommands =
        new EditorTextCommands(openFiles, gate, designHistory, comparison, menuSource, this);
    kits = new TabKits(languageServer, this::reportHistory);
    this.bannerFor = bannerFor;
    layOut();
    OPEN_EDITORS.add(this);
  }

  private void placeMoved() {
    if (!gate.closed()) placeChanged.run();
  }

  /// The tab strip and its listeners, the empty state and the comparison that covers them, laid out
  /// once.
  private void layOut() {
    openFiles.onCloseRequested(tab -> {
      if (!dirty(tab)) removeTab(tab);
    });
    openFiles.onMenuRequested((tab, at) -> {
      int index = openFiles.all().indexOf(tab);
      var menu = actionContext == null ? null : tabMenu(index);
      // The menu opens under the tab rather than at the pointer, so the tab's name stays readable.
      if (menu != null && tabs.isShowing())
        RowMenuPlacement.show(menu, tabs, tabs.menuAnchor(index), at.x);
    });
    StudioTheme.bg(this, "surface-editor");
    tabs.addChangeListener(e -> selectionChanged());
    authoring.add(search, BorderLayout.NORTH);
    openDesign.setName("editorOpenDesign");
    openDesign.setEnabled(false);
    openDesign.addActionListener(event -> MenuBars.dispatch(boundActions(), "go.file"));
    var empty =
        new EmptyState(
            "design-file",
            Ui.heading("No file open"),
            Ui.small("Choose a text file from this site to start editing.", "text-secondary"),
            openDesign);
    content.add(empty, "empty");
    content.add(tabs, "files");
    contentCards.show(content, "empty");
    var files = new StudioPanel(new BorderLayout());
    files.setOpaque(false);
    files.add(moveNotice.component(), BorderLayout.NORTH);
    files.add(content, BorderLayout.CENTER);
    authoring.add(files, BorderLayout.CENTER);
    body().add(comparison.view(), BorderLayout.CENTER);
  }

  /// The strip selected another file, or Swing moved the selection while the order changed.
  private void selectionChanged() {
    if (openFiles.keepingSelection()) return;
    if (selectedTab != current()) {
      navigation.tabChanged();
      language.sourceChanged();
    }
    if (!navigation.changingSelection() && !gate.closed()) {
      stopRestoringTabs();
      navigation.advance();
      rememberCurrentPosition(selectedTab);
      selectedTab = current();
      recordLocation(location(selectedTab));
    } else {
      selectedTab = current();
    }
    comparison.refreshDisk();
    search.documentChanged();
    caretMoved();
    caret.selectedFileChanged();
    contentCards.show(content, tabs.getTabCount() == 0 ? "empty" : "files");
  }

  /// Runs work on the site's files on the worker the saves use, one piece at a time, and hands its
  /// result to `done` on the event thread. Closing and quitting wait for it as they do for a save.
  ///
  /// @param work runs off the event thread and must not throw
  /// @throws IllegalStateException if the site's files are locked for formatting
  @Override
  public <T> void siteIo(Supplier<T> work, Consumer<T> done) {
    fileQueue.submit(work, done);
  }

  public void reserveSiteWrite(Consumer<SessionOperations.Token> ready) {
    operations.reserveWrite(writes(), ready);
  }

  /// The files a review covers and the revisions of their open tabs when it began.
  public record ReviewedFiles(Set<Path> paths, TabRevisions revisions) {}

  public ReviewedFiles captureReviewedFiles(List<Path> paths) {
    var scope = Set.copyOf(paths);
    return new ReviewedFiles(scope, TabRevisions.capture(reviewTabs(scope)));
  }

  private List<Tab> reviewTabs(Set<Path> paths) {
    return openFiles.of(paths);
  }

  /// Admit all reviewed revisions together at the front of the file queue and seal the typing
  /// covered by the acceptance in the same event-thread turn. A null result refuses admission.
  public DesignHistory.KeepAdmission reserveReviewedRevisions(
      ReviewedFiles approved, BooleanSupplier active, Set<Path> historyFiles) {
    var admission =
        onEventThread(() -> {
          if (gate.closing() || !active.getAsBoolean()) return null;
          var tabs = reviewTabs(approved.paths());
          if (!approved.revisions().matchesOpenTabs(tabs)
              || !tabs.stream().allMatch(EditorPanel::cleanForReview)) return null;
          var boundaries = new HashMap<Path, AeEditor.AcceptanceMark>();
          for (var tab : reviewTabs(historyFiles))
            boundaries.put(tab.editor.file(), tab.editor.admitHistoryAcceptance());
          return new DesignHistory.KeepAdmission(boundaries);
        });
    if (admission != null) {
      var observe = nextReviewAdmission.getAndSet(null);
      if (observe != null) observe.run();
    }
    return admission;
  }

  /// Pauses the next admitted decision on the file worker without holding up the event thread.
  void afterReviewAdmissionForTest(Runnable task) {
    nextReviewAdmission.set(task);
  }

  /// Holds the file worker until the returned release runs.
  Runnable holdFileQueueForTest() {
    return fileQueue.hold();
  }

  private static boolean cleanForReview(Tab tab) {
    var buffer = tab.buffer;
    return !buffer.dirty()
        && buffer.conflict() == null
        && buffer.liveText().equals(buffer.savedText());
  }

  public void queueReviewWrite(Runnable write) {
    fileQueue.submit(ignored -> write.run());
  }

  public SessionOperations.Activity writes() {
    return fileQueue.writes();
  }

  /// How far a save went.
  public enum SaveCompletion {
    COMPLETE,
    NEWER_EDITS,
    NOT_STARTED,
    /// The save's own condition stopped it just before the write; the error gives the reason.
    HELD,
    /// Painted cells never reached a text, so nothing was written and there may be no one file to
    /// name. The error gives the reason.
    NOT_PAINTED
  }

  /// What a save of one file did: its result, its error or conflict, and how far it went.
  public record SaveOutcome(
      @Nullable Path path,
      StudioDocument.@Nullable SaveResult result,
      @Nullable IOException error,
      @Nullable String snapshot,
      SaveCompletion completion,
      StudioDocument.@Nullable SaveConflict conflict) {
    SaveOutcome(
        @Nullable Path path,
        StudioDocument.@Nullable SaveResult result,
        @Nullable IOException error,
        @Nullable String snapshot,
        SaveCompletion completion) {
      this(path, result, error, snapshot, completion, null);
    }

    SaveOutcome(
        @Nullable Path path,
        StudioDocument.@Nullable SaveResult result,
        @Nullable IOException error) {
      this(path, result, error, null, SaveCompletion.COMPLETE);
    }
  }

  void saveDeliveryForTest(Consumer<Runnable> delivery) {
    fileOperations.saveDeliveryForTest(delivery);
  }

  void saveWriteForTest(EditorFileOperations.SaveWrite write) {
    fileOperations.saveWriteForTest(write);
  }

  void diagnosticDeliveryForTest(Consumer<Runnable> delivery) {
    diagnosticDelivery = delivery;
  }

  void reloadDeliveryForTest(Consumer<Runnable> delivery) {
    fileOperations.reloadDeliveryForTest(delivery);
  }

  void solveAcceptanceDeliveryForTest(Consumer<Runnable> delivery) {
    solveAcceptanceDelivery = delivery;
  }

  public void onStateChanged(Runnable listener) {
    gate.onChanged(listener);
  }

  public void onExternalReload(BiConsumer<Path, String> listener) {
    fileOperations.onExternalReload(listener);
  }

  /// Calls `told` with the path of each kit file a tab saved, before the engine hears of the save.
  public void onKitSaved(Consumer<Path> told) {
    fileOperations.onSaved(file -> {
      if (isKit(file)) told.accept(site.root().resolve(file));
    });
  }

  /// Whether any open kit holds changes its file does not.
  public boolean unsavedKit() {
    return openTabs.stream().anyMatch(tab -> tab.buffer.dirty() && isKit(tab.editor.file()));
  }

  /// Calls `listener` whenever the files open, the selected tab or a caret may have changed, which
  /// is more often than they do. A later call replaces the listener.
  public void onPlaceChanged(Runnable listener) {
    placeChanged = listener;
  }

  /// Reports editor disk activity on the event thread.
  public void onSiteDiskChange(Consumer<SiteDiskChange> listener) {
    disk.onSiteDiskChange(listener);
  }

  void recheckSiteFiles() {
    disk.recheck();
  }

  public void diskOwnedElsewhere(BooleanSupplier owned) {
    disk.ownedElsewhere(owned);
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
  public SiteState.Tabs places() {
    return openFiles.places();
  }

  /// Whether files are still being opened by [#restore].
  public boolean restoring() {
    var restoration = tabRestoration;
    return restoration != null && restoring(restoration) && !restoration.failed();
  }

  /// Whether a file is being read for a tab that is not open yet.
  public boolean opening() {
    return navigation.opening();
  }

  /// Null unless the builder has to wait for a file to be read. Saved tabs are read behind them.
  public @Nullable EditorReading waitingForRead() {
    if (!navigation.opening() || restoring()) return null;
    return new EditorReading(navigation, this::arrivingFile, this::currentFile);
  }

  /// The file that will come to the front when its read lands, while that is still so.
  private @Nullable Path arrivingFile() {
    var pending = arriving;
    return pending != null && navigation.loading(pending) && navigation.current(pending.intent())
        ? pending.file()
        : null;
  }

  /// Until the restore succeeds or the builder navigates, a partial tab list cannot replace the
  /// last complete state. A failed read remains eligible for retry without losing the other tabs.
  public SiteState.Tabs rememberedPlaces(SiteState.Tabs previous) {
    return opening() || restoring(tabRestoration) ? previous : places();
  }

  /// Opens the saved tabs one at a time and selects the saved active tab when they are all open. A
  /// failed open pauses the sequence so Retry can resume it at the same tab.
  public void restore(SiteState.Tabs saved, Runnable done) {
    if (saved.open().isEmpty() || gate.closed()) {
      done.run();
      return;
    }
    stopRestoringTabs();
    tabRestoration = new Restoration(saved, navigation.intent(), done);
    restoreNext(tabRestoration);
  }

  private boolean restoring(@Nullable Restoration restoration) {
    return restoration != null
        && tabRestoration == restoration
        && !gate.closing()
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
        && !gate.closed()
        && navigation.current(restoration.intent())
        && selection == navigation.selectionRevision()) restoration.done();
  }

  public boolean softWrap() {
    return softWrap;
  }

  public void setSoftWrap(boolean enabled) {
    if (softWrap == enabled) return;
    softWrap = enabled;
    openFiles.wrap(enabled);
  }

  /// Why Show source change cannot run, or null when a change is outside the editor view.
  public @Nullable String sourceChangeUnavailableReason() {
    var tab = current();
    return tab == null
        ? "No source change is outside the editor view."
        : tab.changes.revealUnavailableReason();
  }

  public void revealSourceChange() {
    var tab = current();
    if (tab != null) tab.changes.reveal();
  }

  public void bindActions(ActionContext context) {
    actionContext = context;
    openDesign.setEnabled(true);
    openTabs.forEach(tab -> installActionBindings(tab.editor));
  }

  // WorkspaceView binds the actions while it is built, before anything here can be clicked.
  private ActionContext boundActions() {
    return Objects.requireNonNull(actionContext, "WorkspaceView has not set the window actions");
  }

  private void installActionBindings(AeEditor editor) {
    editor.guardedHoverRequests(offset ->
        actionContext == null || actionContext.unavailableReason("go.hover") == null
            ? language.pointerHover(editor, offset)
            : null);
    if (actionContext == null) return;
    var area = editor.area();
    KeyBindings.install(area, JComponent.WHEN_FOCUSED, actionContext);
    editor.contextMenu((offset, point) -> contextMenuAt(editor, offset, point));
    var forward =
        new HashSet<>(area.getFocusTraversalKeys(KeyboardFocusManager.FORWARD_TRAVERSAL_KEYS));
    forward.remove(KeyStroke.getKeyStroke("ctrl TAB"));
    area.setFocusTraversalKeys(KeyboardFocusManager.FORWARD_TRAVERSAL_KEYS, forward);
  }

  public JPopupMenu contextMenuAt(AeEditor editor, int offset, Point point) {
    var tab = current();
    long editRevision = tab == null ? -1 : tab.buffer.editRevision();
    var query = editor.isDesignFile() ? language.menu(editor, offset, point) : null;
    boolean onElement = editor.isDesignFile() && caret.elementAt(editor, offset).isPresent();
    var area = editor.area();
    // Rename and the inspector act on the selected element, which follows the caret. A right click
    // off any text selection moves the caret there, as a left click would, so they act on the
    // element that was clicked.
    if (onElement && area.getSelectionStart() == area.getSelectionEnd())
      area.setCaretPosition(offset);
    var fixable = fixableFindingAt(editor, SourceMenu.line(editor, offset));
    Supplier<@Nullable String> stale =
        () -> {
          var now = current();
          return gate.closed()
                  || now == null
                  || now.editor != editor
                  || now.buffer.editRevision() != editRevision
              ? "The editor has changed. Open the menu again."
              : null;
        };
    return new SourceMenu(
        editor,
        offset,
        query,
        onElement,
        this::boundActions,
        menuSource,
        stale,
        fixable == null ? null : () -> applyFindingFix(fixable));
  }

  /// The finding on `line` of `editor` that the engine offers a fix for, or null.
  private LanguageServer.@Nullable Diagnostic fixableFindingAt(AeEditor editor, int line) {
    if (!editor.isDesignFile() || site.isDemo()) return null;
    var file = editor.file().toString();
    var text = editor.area().getText();
    for (var diagnostic : lsp.diagnostics()) {
      if (diagnostic.file().equals(file)
          && !diagnostic.fixTitle().isBlank()
          && diagnostic.displayRange(text).line() == line) return diagnostic;
    }
    return null;
  }

  private BiConsumer<AeEditor, LanguageServer.Completions> completionDisplay =
      AeEditor::showCompletions;

  private BiFunction<String, List<LanguageLocation>, @Nullable LanguageLocation>
      chooseLanguageLocation =
          (title, choices) -> LanguageLocationPicker.choose(this, title, choices);

  void languageLocationChoiceForTest(
      Function<List<LanguageLocation>, @Nullable LanguageLocation> choice) {
    chooseLanguageLocation = (title, choices) -> choice.apply(choices);
  }

  void completionDisplayForTest(BiConsumer<AeEditor, LanguageServer.Completions> display) {
    completionDisplay = display;
  }

  private final class LanguageView implements EditorLanguageActions.View {
    @Override
    public EditorLanguageActions.@Nullable Source source() {
      var tab = current();
      if (gate.closing() || tab == null || !tab.editor.isDesignFile()) return null;
      return new EditorLanguageActions.Source(
          tab.editor,
          tab.buffer.text(),
          tab.buffer.editRevision(),
          tab.buffer.caretRevision(),
          navigation.generation(),
          !navigation.opening() && !fileOperationBlocked(),
          canEdit(tab));
    }

    @Override
    public void showCompletions(AeEditor editor, LanguageServer.Completions completions) {
      completionDisplay.accept(editor, completions);
    }

    @Override
    public @Nullable LanguageLocation chooseLocation(String title, List<LanguageLocation> choices) {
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
          problem.reason(),
          problem.details(),
          problem.actionId(),
          problem.retry());
    }
  }

  public void complete() {
    language.complete();
  }

  private EditorLanguageActions.@Nullable Menu clickedLanguageMenu() {
    var menu = menuSource.active();
    return menu == null ? null : menu.query();
  }

  public void hover() {
    language.hover(clickedLanguageMenu());
  }

  public void definition() {
    language.navigate(PositionalAction.DEFINITION, clickedLanguageMenu());
  }

  public void references() {
    language.navigate(PositionalAction.REFERENCES, clickedLanguageMenu());
  }

  public void formatDocument() {
    if (!canEdit(current())) return;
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

  public void applyFindingFix(LanguageServer.Diagnostic diagnostic) {
    var snapshot = language.begin();
    var file = FindingFix.file(diagnostic);
    if (snapshot == null
        || !canEdit(current())
        || !lsp.diagnostics().contains(diagnostic)
        || file == null
        || !file.equals(currentFile())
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

  public boolean ownsFindingFixSite(LanguageServer server, Path root) {
    return !gate.closing() && !site.isDemo() && lsp == server && site.root().equals(root);
  }

  /// Identity of the selected source and its revisions. An intent can advance navigation before it
  /// reaches a destination, even while the selected tab, text and caret are still the same.
  public record SourceRevision(
      @Nullable AeEditor editor, long navigation, long selection, long edit, long caret) {
    /// Some callers have already checked ownership of an intent and only need its visible origin.
    public boolean samePlace(SourceRevision other) {
      return editor == other.editor
          && selection == other.selection
          && edit == other.edit
          && caret == other.caret;
    }
  }

  public SourceRevision sourceRevision() {
    var tab = current();
    return new SourceRevision(
        tab == null ? null : tab.editor,
        navigation.generation(),
        navigation.selectionRevision(),
        tab == null ? 0 : tab.buffer.editRevision(),
        tab == null ? 0 : tab.buffer.caretRevision());
  }

  /// The file, text and revisions a finding's fix was reviewed against. The fix applies only to the
  /// same text.
  public record FindingFixTarget(
      Path file,
      String text,
      FindingFix.@Nullable SavedText disk,
      @Nullable Integer version,
      SourceRevision selection) {}

  /// Only the verified tab is available to the applier during the first write. Returning a buffer
  /// even if that tab closed makes the edit fail closed instead of falling back to the saved file.
  public void applyWorkspaceEdit(
      FindingFix fix,
      FindingFixTarget target,
      BooleanSupplier active,
      Consumer<WorkspaceEditApplier.Outcome> done) {
    var tab = openTab(target.file());
    var version = target.version();
    if (tab == null || !canEdit(tab) || version == null || !active.getAsBoolean()) {
      done.accept(
          new WorkspaceEditApplier.Refused(
              target.file().toString().replace('\\', '/')
                  + " isn’t open and ready for this fix. Open it and try again."));
      return;
    }
    BooleanSupplier verified =
        () ->
            !gate.closeRequested()
                && active.getAsBoolean()
                && target.selection().equals(sourceRevision())
                && tab.editor.area().getText().equals(target.text())
                && version.equals(lsp.fileVersions().get(SitePath.slashed(target.file())));
    var buffer = buffers.findingFix(tab, verified, target.disk());
    // A finding fix can empty an open buffer. The settings cleanup used by drawings may delete
    // a file, so this transaction has no settings files eligible for cleanup.
    var applier = new WorkspaceEditApplier(site, buffer::find, new HashSet<>());
    applyNamedEdit(
        fix.workspaceEdit(version),
        fix.title(),
        outcome -> {
          buffer.finished();
          done.accept(outcome);
        },
        false,
        applier);
  }

  public @Nullable AeEditor selectedEditor() {
    var tab = current();
    return tab == null ? null : tab.editor;
  }

  /// A module's share of a drawing in progress, which it must release. [WorkspaceEditing] owns the
  /// drawing itself.
  public static final class DrawingEdit {
    private final WorkspaceEditing.Drawing drawing;

    private DrawingEdit(WorkspaceEditing.Drawing drawing) {
      this.drawing = drawing;
    }

    public void apply(WorkspaceEdit edit, Consumer<WorkspaceEditApplier.Outcome> done) {
      drawing.apply(edit, done);
    }

    public void release() {
      drawing.release();
    }
  }

  @Override
  public @Nullable DrawingEdit joinDrawing() {
    var joined = workspaceEditing.join();
    return joined == null ? null : new DrawingEdit(joined);
  }

  public void applyDrawing(
      WorkspaceEdit edit, String title, Consumer<WorkspaceEditApplier.Outcome> done) {
    workspaceEditing.applyDrawing(edit, title, done);
  }

  /// Applies a workspace edit across the site's files as one step, with the open tabs changed by
  /// the same atomic edit a format uses and the closed files written through their documents. The
  /// edit is refused whole when an open tab has changed since it was made. `done` runs on the UI
  /// thread with the outcome, which holds the undo of the whole edit when it was applied. Call this
  /// on the UI thread.
  public void applyWorkspaceEdit(WorkspaceEdit edit, Consumer<WorkspaceEditApplier.Outcome> done) {
    applyWorkspaceEdit(edit, "Edit design", done);
  }

  public void applyWorkspaceEdit(
      WorkspaceEdit edit, String title, Consumer<WorkspaceEditApplier.Outcome> done) {
    applyNamedEdit(edit, title, done, false);
  }

  public void applyPrintedEdit(
      WorkspaceEdit edit, String title, Consumer<WorkspaceEditApplier.Outcome> done) {
    applyNamedEdit(edit, title, done, true);
  }

  private void applyNamedEdit(
      WorkspaceEdit edit,
      String title,
      Consumer<WorkspaceEditApplier.Outcome> done,
      boolean printed) {
    workspaceEditing.apply(edit, title, done, printed);
  }

  private void applyNamedEdit(
      WorkspaceEdit edit,
      String title,
      Consumer<WorkspaceEditApplier.Outcome> done,
      boolean printed,
      WorkspaceEditApplier applier) {
    workspaceEditing.apply(edit, title, done, printed, applier);
  }

  /// A local proposal owns its listed files only. Keep typing available while the worker writes
  /// them. A newer revision stays in its tab above the exact saved version.
  public void saveReviewDraft(
      WorkspaceEdit edit, BooleanSupplier active, Consumer<ReviewDraft> done) {
    if (gate.restoreReason() != null
        || gate.closed()
        || isBusy()
        || workspaceEditing.drawing()
        || designHistory.replaying()) {
      done.accept(
          ReviewDraft.refused(
              new WorkspaceEditApplier.Refused("Finish the current edit before starting Review.")));
      return;
    }
    var revisions = TabRevisions.capture(openTabs);
    var applier = workspaceEditing.applier(buffers::open);
    gate.setBusy(true);
    gate.changed();
    fileQueue.submit(
        () ->
            applier.saveDraft(
                edit,
                () ->
                    onEventThread(() ->
                        gate.restoreReason() == null && !gate.closed() && active.getAsBoolean())),
        draft -> {
          if (gate.closed()) return;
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
              tabs -> {
                var failures = tabs.unreadable();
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

  /// Sets what is told, on the event thread, when an undo or redo removed or made a file, so the
  /// site's file list is read again.
  public void onSiteFilesChanged(Runnable told) {
    disk.onSiteFilesChanged(told);
  }

  public DesignHistory.Step rememberHistory(
      String title,
      Collection<Path> files,
      DesignHistory.Replay replay,
      Runnable discarded,
      DesignHistory.@Nullable CheckDiscard checkDiscard) {
    var step = new DesignHistory.Step(title, files, replay, discarded, false, checkDiscard);
    designHistory.remember(step);
    return step;
  }

  public void rememberHistory(DesignHistory.Step step, boolean alreadyUndone) {
    designHistory.remember(step, alreadyUndone);
  }

  public void rememberAcceptance(
      DesignHistory.Step step,
      Map<Path, AeEditor.DraftMark> draft,
      DesignHistory.KeepAdmission admission) {
    designHistory.rememberAcceptance(step, draft, admission);
  }

  public @Nullable String historyReason(DesignHistory.Step step, boolean redo) {
    return designHistory.blocked(step, redo);
  }

  public CompletableFuture<Optional<String>> replayHistory(
      DesignHistory.@Nullable Step step, boolean redo) {
    return designHistory.replay(step, redo);
  }

  public void dropHistory(DesignHistory.Step step) {
    designHistory.forget(step);
  }

  public Map<Path, AeEditor.DraftMark> historyBoundaries() {
    return openFiles.historyBoundaries();
  }

  private @Nullable AeEditor openEditor(Path path) {
    int index = indexOf(path);
    return index < 0 ? null : openTabs.get(index).editor;
  }

  private @Nullable String historySavedText(Path path) {
    int index = indexOf(path);
    return index < 0 ? null : openTabs.get(index).buffer.savedText();
  }

  public void onHistoryConfirmation(Consumer<DialogScaffold> show) {
    confirmations.onConfirmation(show);
  }

  /// What an undo says when the builder dismisses its confirmation: a choice, not a refusal.
  public static final String UNDO_CANCELED = HistoryConfirmations.UNDO_CANCELED;

  /// The kit of a tab as its grid shows and paints it, made on first use.
  public KitDocument kitDocument(Tab tab) {
    return kits.of(
        tab,
        () -> {
          if (hasOpenTab(tab)) refreshTab(tab);
          gate.changed();
        });
  }

  /// Runs `then` once no painted cell of a tab is on its way to its text, or `refused` with why
  /// some never got there.
  ///
  /// @return false when none is on its way, and the caller takes the step itself
  public boolean whenPainted(Runnable then, Consumer<String> refused) {
    return TabKits.whenPainted(List.copyOf(openTabs), then, refused);
  }

  /// As above, for one tab.
  public boolean whenPainted(@Nullable Tab tab, Runnable then, Consumer<String> refused) {
    return tab != null && TabKits.whenPainted(List.of(tab), then, refused);
  }

  private @Nullable String historyBusyReason() {
    if (gate.restoreReason() != null) return gate.restoreReason();
    if (openTabs.stream().anyMatch(tab -> tab.kit != null && tab.kit.pending()))
      return "Wait for the painted cells to reach the text.";
    return isBusy()
            || gate.closed()
            || workspaceEditing.drawing()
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

  public @Nullable String designHistoryReason(boolean redo) {
    return designHistory.blocked(designHistory.latest(redo), redo);
  }

  public String historyName(boolean redo, boolean design) {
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

  /// The name of the step one tab's text would undo or redo. Painted cells on their way are a step
  /// the text does not hold yet.
  public String historyName(boolean redo, Tab tab) {
    var verb = redo ? "Redo" : "Undo";
    var name =
        !redo && tab.kit != null && tab.kit.pending() ? "Painting" : tab.editor.historyName(redo);
    return name == null ? verb : verb + " " + name;
  }

  /// What the status line says after the latest design step is undone or redone, or null when the
  /// step's name says it.
  public @Nullable String historyOutcome(boolean redo) {
    var step = designHistory.latest(redo);
    return step == null ? null : step.outcome(redo);
  }

  public CompletableFuture<Optional<String>> replayDesign(boolean redo) {
    return designHistory.replay(designHistory.latest(redo), redo);
  }

  /// A bad choice can be repaired in its exact open buffer without printing an unbound design.
  public boolean repairChoice(
      LanguageServer.Diagnostic finding,
      String member,
      String word,
      String title,
      Consumer<WorkspaceEditApplier.Outcome> done) {
    var file = Path.of(finding.file());
    if (site.isDemo() || DesignFiles.inLibraryStore(file)) return false;
    var buffer = buffers.open(file).orElse(null);
    if (buffer == null) return false;
    var text = buffer.text();
    var version = buffer.version();
    if (text == null
        || version.isEmpty()
        || !finding.currentChoice(text, member, version.getAsLong())
        || !lsp.diagnostics().contains(finding)) return false;
    var range =
        new WorkspaceEdit.Range(
            new WorkspaceEdit.Position(finding.line(), finding.start()),
            new WorkspaceEdit.Position(finding.endLine(), finding.end()));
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
  public record MoveOffer(
      BlockMove.Finding finding,
      @Nullable Path existing,
      TabRevisions revisions,
      List<Path> unsaved) {
    public @Nullable String unsavedNote() {
      if (unsaved.isEmpty()) return null;
      return String.join(" and ", unsaved.stream().map(SitePath::slashed).toList())
          + (unsaved.size() == 1 ? " has" : " have")
          + " unsaved edits. Moving the block saves both files, so those edits are saved too.";
    }
  }

  @Override
  public MoveOffer offerMove(BlockMove.Finding finding, @Nullable Path existing) {
    var tabs = moveTabs(finding.file(), existing);
    return new MoveOffer(
        finding, existing, TabRevisions.capture(tabs), unsavedMoveFiles(finding.file(), existing));
  }

  List<Path> unsavedMoveFiles(Path from, @Nullable Path to) {
    return openFiles.unsavedMoveFiles(from, to);
  }

  List<Tab> moveTabs(Path from, @Nullable Path to) {
    return openFiles.moveTabs(from, to);
  }

  @Override
  public void moveBlock(
      MoveOffer offer,
      BlockMove.Destination destination,
      Supplier<@Nullable String> unavailable,
      Consumer<BlockMove.Outcome> done) {
    var owners =
        new BlockMoveTransaction.Owners(
            site.root(),
            site.isDemo(),
            lsp,
            fileQueue,
            fileOperations,
            openFiles,
            disk,
            workspaceEditing,
            designHistory,
            gate,
            buffers);
    new BlockMoveTransaction(
            owners,
            offer,
            destination,
            unavailable,
            outcome -> {
              // A declined move changed nothing, so the earlier message still describes the files.
              switch (outcome) {
                case BlockMove.Outcome.MovedNotSaved partial -> moveStopped(partial.message());
                case BlockMove.Outcome.Saved saved -> dismissMoveNotice();
                case BlockMove.Outcome.Declined declined -> {}
              }
              done.accept(outcome);
            })
        .start();
  }

  public static final String DISMISS_MOVE_NOTICE = MoveNotice.DISMISS;

  /// The words of the last block move that stopped partway, while they are shown.
  public Optional<String> moveNotice() {
    return moveNotice.message();
  }

  /// Says above the tabs that a block move stopped partway, in the words its outcome gives.
  public void moveStopped(String words) {
    moveNotice.stopped(words);
  }

  public void dismissMoveNotice() {
    moveNotice.dismiss();
  }

  /// Reads an open tab without depending on an engine connection or touching the disk.
  @Override
  public Optional<String> openDesignText(Path file) {
    return buffers.openDesignText(file);
  }

  /// An open document's captured text and service version, read without touching the disk.
  public record EditBuffer(String text, @Nullable Long version) {}

  /// Captures the authoritative open text on the event thread for a module's proposed edit.
  @Override
  public Optional<EditBuffer> editBuffer(Path file) {
    return buffers.editBuffer(file);
  }

  @Override
  public Map<String, SolverAcceptance.Buffer> solveBuffers() {
    return buffers.solveBuffers();
  }

  /// The service version of an open document, as [#editBuffer] gives it, or null when the file is
  /// not open or the engine has no version of it.
  @Override
  public @Nullable Long openVersion(Path file) {
    return buffers.openVersion(file);
  }

  static <T> T onEventThread(Supplier<T> task) {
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

  public void onElementRename(EditorElementRename.Listener listener) {
    elementRename.onRename(listener);
  }

  public @Nullable String elementRenameUnavailableReason() {
    return elementRename.unavailableReason();
  }

  public void renameElement(
      LanguageServer.Element element,
      String name,
      BiConsumer<String, Path> select,
      Consumer<WorkspaceEditApplier.@Nullable Refused> done) {
    elementRename.start(element, null, null, name, select, done);
  }

  public void renameElement(
      RetainedDeclaration declaration,
      EditorElementRename.Source source,
      String name,
      BiConsumer<String, Path> select,
      Consumer<WorkspaceEditApplier.@Nullable Refused> done) {
    elementRename.start(declaration.element(), declaration.key(), source, name, select, done);
  }

  /// The editor as an element rename writes through it.
  private final class RenameWrites implements EditorElementRename.Writes {
    @Override
    public void publish(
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
        documents.forEach(
            (file, document) -> designHistory.replayedRevision(file, document.text()));
    }

    @Override
    public void select(Path file) {
      selectPath(file);
    }

    @Override
    public void remember(
        String title,
        Collection<Path> files,
        DesignHistory.Replay replay,
        DesignHistory.@Nullable CheckDiscard checkDiscard) {
      rememberHistory(title, files, replay, () -> {}, checkDiscard);
    }

    @Override
    public void openDeclaration(
        RetainedDeclaration declaration,
        BooleanSupplier current,
        Runnable opened,
        Runnable refused) {
      var key = declaration.key();
      beginLocation(
          new Rename(
              new Location(declaration.file(), key.line() + 1, key.character() + 1),
              current,
              opened,
              refused));
    }
  }

  static void replaceChangedMiddle(RSyntaxTextArea area, String before, String after) {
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

  public boolean dirty() {
    return openFiles.dirty();
  }

  @Override
  public boolean hasUnsavedDesignFiles() {
    return openFiles.hasUnsavedDesign();
  }

  /// The files of the open tabs that have edits not yet saved, in tab order.
  public List<Path> dirtyFiles() {
    return openFiles.dirtyFiles();
  }

  /// Reserves this editor between the confirmation and publication of all restored buffers. Normal
  /// typing remains available. File commands, closing and formatting must wait.
  public boolean beginRestore(RestoreApproval approval) {
    if (gate.restoreReason() != null
        || gate.closed()
        || isBusy()
        || writes().pending()
        || !approval.current(openTabs)) return false;
    gate.setBusy(true);
    gate.changed();
    return true;
  }

  public void finishFileReconciliation() {
    gate.setBusy(false);
    fileOperations.startFollowingDisk(operations);
    gate.changed();
  }

  public void syncAfterStartup(RestoredFiles files, Consumer<RestoredTabs> done) {
    syncAfterRestore(files, TabRevisions.untouched(openTabs), done);
  }

  /// Puts a restored checkpoint's files into the open tabs. A tab `approved` covers closes with its
  /// file or shows the restored text. Any other stays open over a deletion, and over a rewritten
  /// file keeps its text when that holds an edit.
  public void syncAfterRestore(
      RestoredFiles files, TabRevisions approved, Consumer<RestoredTabs> done) {
    syncWritten(files, approved, false, done);
  }

  private void syncWritten(
      RestoredFiles files,
      TabRevisions approved,
      boolean keepHistory,
      Consumer<RestoredTabs> done) {
    if (!gate.closed()) disk.writtenNotYetReported(files.diskWrites());
    reconcileRestoredFiles(files, approved, keepHistory, done);
  }

  /// Reloads the open tabs that show restored files, then tells the engine of the files, even when
  /// a tab could not be reloaded, since the files on disk changed regardless.
  private void reconcileRestoredFiles(
      RestoredFiles files,
      TabRevisions approved,
      boolean keepHistory,
      Consumer<RestoredTabs> done) {
    if (gate.closed()) {
      done.accept(new RestoredTabs(List.of(), List.of()));
      return;
    }
    var deleted =
        fileOperations.reconcileDeleted(
            openTabs.stream().filter(tab -> files.deleted().contains(tab.editor.file())).toList(),
            approved::includes);
    fileOperations.reloadRestored(
        files,
        approved,
        keepHistory,
        failures -> {
          if (!gate.closed()) disk.reportToEngine(files.diskWrites());
          done.accept(new RestoredTabs(deleted, failures));
        });
  }

  private void showRestored(Tab tab, boolean keepHistory) {
    if (tab.kit != null) tab.kit.drop();
    String prior = tab.buffer.liveText();
    tab.editor.withoutHistory(
        () -> replaceChangedMiddle(tab.editor.area(), prior, tab.buffer.savedText()));
    if (!keepHistory) {
      tab.editor.area().discardAllEdits();
      designHistory.attach(tab.editor);
    }
    refreshTab(tab);
  }

  public void releaseCheckpointHistory(Proposal proposal, Proposal.Acceptance decision) {
    fileQueue.releaseHistoryLease(() -> proposal.releaseAcceptance(decision));
  }

  public void replayCheckpoint(
      Proposal proposal,
      Proposal.Acceptance decision,
      boolean redo,
      CheckpointStore.@Nullable Discard discard,
      Consumer<@Nullable String> done) {
    new CheckpointReplayRun(
            designHistory,
            openFiles,
            fileQueue,
            fileOperations,
            gate,
            workspaceEditing,
            buffers,
            new Replay())
        .start(proposal, decision, redo, discard, done);
  }

  /// What a checkpoint replay changes of this editor's strip and tells the builder.
  private final class Replay implements CheckpointReplayRun.Host {
    @Override
    public void unmount(Tab tab) {
      unmountTab(tab);
    }

    @Override
    public void syncAfterRestore(
        RestoredFiles files,
        TabRevisions approved,
        boolean keepHistory,
        Consumer<List<String>> done) {
      EditorPanel.this.syncWritten(
          files, approved, keepHistory, tabs -> done.accept(tabs.unreadable()));
    }

    @Override
    public void report(String text) {
      reportHistory(text);
    }
  }

  // Capture every buffer because other windows can remain editable while quit is being prepared.
  /// One open file's text and saved text, captured as the window closes.
  public record CloseSnapshot(Path file, String text, String savedText) {}

  public DesignHistory.ParkedDraftSnapshot parkedDraftsForClose() {
    return designHistory.parkedDraftsForClose();
  }

  public List<CloseSnapshot> closeSnapshot() {
    return openFiles.closeSnapshot();
  }

  public boolean currentDirty() {
    return current() != null && dirty(current());
  }

  public @Nullable String currentText() {
    return current() == null ? null : current().editor.area().getText();
  }

  public long selectionGeneration() {
    return navigation.generation();
  }

  public long authoringCaretRevision() {
    return navigation.authoringCaretRevision();
  }

  public static final String SOLVE_ADMISSION_WAIT = "Waiting for the design check to finish.";

  /// Whether the editor can take a solve now, with the reason when it cannot.
  public enum SolveAdmission {
    READY(null),
    BUSY(SOLVE_ADMISSION_WAIT),
    CLOSED("The workspace is closed.");

    private final @Nullable String reason;

    SolveAdmission(@Nullable String reason) {
      this.reason = reason;
    }

    public @Nullable String reason() {
      return reason;
    }
  }

  @Override
  public long designEditGeneration() {
    return editing.designRevision();
  }

  @Override
  public SolveAdmission solveAdmission() {
    if (gate.closed()) return SolveAdmission.CLOSED;
    return gate.restoreReason() != null || isBusy() || operations.pending()
        ? SolveAdmission.BUSY
        : SolveAdmission.READY;
  }

  /// Accepts one solve, or every proposal of a review set together, as one transaction. Only an
  /// admitted transaction takes the editor reservation and calls the completion callback.
  @Override
  public SolveAdmission acceptSolvers(
      List<SolverOffer.Request> requests,
      SolverAcceptance.Host host,
      BiConsumer<@Nullable List<SolverOffer>, WorkspaceEditApplier.@Nullable Refused> done) {
    var admission = solveAdmission();
    if (admission != SolveAdmission.READY) return admission;
    gate.setBusy(true);
    workspaceEditing.tabsEditable(false);
    Runnable release =
        () -> {
          gate.setBusy(false);
          workspaceEditing.tabsEditable(true);
          gate.changed();
        };
    var tabs =
        new SolveAcceptanceRun.Tabs(
            openFiles, designHistory, tab -> showRestored(tab, true), this::followDisk);
    new SolveAcceptanceRun(
            site.root(),
            site.world().map(w -> w.format()).orElse(null),
            fileQueue,
            disk,
            lsp,
            solveAcceptanceDelivery,
            release,
            tabs)
        .start(requests, host, done);
    return SolveAdmission.READY;
  }

  @Override
  public boolean isBusy() {
    return gate.busy();
  }

  @Override
  public boolean fileOperationBlocked() {
    return gate.fileOperationBlocked();
  }

  /// The workspace publishes this before mounting files and whenever checkpoint readiness changes.
  public void restoreReason(@Nullable String reason) {
    gate.restoreReason(reason, openTabs);
  }

  public void setFileOperationBusy(boolean value) {
    gate.setBusy(value);
  }

  /// The editor as saves, reloads and disk following show their outcome in its tabs.
  private final class FileOperationTabs implements EditorFileOperations.Display {
    @Override
    public void showReloaded(Tab tab) {
      EditorPanel.this.showReloaded(tab);
    }

    @Override
    public void showRestored(Tab tab, boolean keepHistory) {
      EditorPanel.this.showRestored(tab, keepHistory);
    }

    @Override
    public void showDiscardedReload(Tab tab, ReloadState kept) {
      EditorPanel.this.showDiscardedReload(tab, kept);
    }

    @Override
    public void refresh(Tab tab) {
      refreshTab(tab);
    }

    @Override
    public void remove(Tab tab) {
      removeTab(tab);
    }

    @Override
    public void followDocuments() {
      EditorPanel.this.followDocuments();
    }
  }

  public List<Tab> openTabs() {
    return openTabs;
  }

  public boolean hasOpenTab(Tab tab) {
    return openFiles.contains(tab);
  }

  public Path formatSite() {
    return site.root();
  }

  /// This editor as the session's formats see it, the same value for as long as it is open.
  public FormatSession.Participant formatParticipant() {
    return formatParticipant;
  }

  /// Puts the document's newly read text in the tab's editor, keeping the caret where it was.
  private void showReloaded(Tab tab) {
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
  public void adoptProposed(List<Review.FileDiff> files, Runnable done) {
    fileOperations.adoptProposed(site.root(), files, done);
  }

  /// Has the open tabs follow the disk.
  public void followDisk() {
    followDocuments();
    fileOperations.followDisk(operations);
  }

  /// Follows the disk as [#followDisk] does, and then has the engine check again.
  public void refreshOpenFilesFromDisk() {
    followDocuments();
    fileOperations.refreshOpenFilesFromDisk(operations);
  }

  /// Whether the selected tab has edits and its file changed on disk since, which its banner says.
  public boolean currentChangedOnDisk() {
    return diskObservation() != null;
  }

  public EditorBuffer.@Nullable DiskConflict diskObservation() {
    var tab = current();
    return tab == null ? null : tab.buffer.conflict();
  }

  public @Nullable String diskComparisonReason() {
    var busy = busyReason();
    if (busy != null) return busy;
    if (current() == null) return "Open a saved text file first.";
    if (comparing()) return "Close the current comparison first.";
    return currentChangedOnDisk() ? null : "The open file has no disk change to compare.";
  }

  public void compareObservedDisk() {
    if (diskComparisonReason() != null) return;
    // No reason to refuse means that a file is open and has a disk change.
    var tab = Objects.requireNonNull(current());
    var observation = Objects.requireNonNull(tab.buffer.conflict());
    showDiskComparison(
        new EditorComparison.DiskSnapshot(
            tab.buffer.guardReload(selectionGeneration()), observation, observation.text()));
  }

  /// Save can discover a conflict before the watcher does. Compare only a read that matches the
  /// refused save, and drop its delivery if another comparison or draft has taken its place.
  public void compareSaveConflict(StudioDocument.SaveConflict conflict, ReloadGuard draft) {
    if (comparing()) {
      caretStatus.accept("Close the current comparison first.");
      return;
    }
    long revision = comparison.beginDiskRead();
    var observation = diskObservation();
    fileOperations.readConflict(
        draft.document(),
        conflict,
        read -> {
          if (!isCurrentDraft(draft) || !comparison.isCurrent(revision) || isBusy()) return;
          if (read.error() != null) {
            caretStatus.accept(
                read.error() instanceof NoSuchFileException
                    ? "The file on disk is missing. There is no text to compare."
                    : "Studio couldn’t read the file on disk as text.");
          } else if (read.changedOnDisk()) {
            comparisonDiskChanged();
          } else {
            // A read that neither failed nor changed holds the file.
            var staged = Objects.requireNonNull(read.staged());
            var captured = new EditorComparison.DiskSnapshot(draft, observation, staged.text());
            var matching = captured.atObservation(diskObservation());
            if (matching == null) comparisonDiskChanged();
            else showDiskComparison(matching);
          }
        });
  }

  private void comparisonDiskChanged() {
    caretStatus.accept("The file changed again on disk. Your edits are still open.");
    followDisk();
  }

  public boolean isCurrentDraft(ReloadGuard draft) {
    var tab = current();
    return !gate.closing()
        && draft.appliesTo(tab == null ? null : tab.buffer, selectionGeneration());
  }

  private void showDiskComparison(EditorComparison.DiskSnapshot opened) {
    // Both callers have a draft of the selected tab, or they would not compare it.
    var tab = Objects.requireNonNull(current());
    comparison.showDisk(fileName(tab.editor.file()), tab.editor.area().getText(), opened);
  }

  /// Keeps the selected tab's edits over the file's new text. Saving still asks before replacing
  /// the file, and a later change on disk shows the banner again.
  public void keepCurrentVersion() {
    fileOperations.keepVersion(current());
  }

  public static final String RELOAD_FROM_DISK = "file.reload-from-disk";
  public static final String KEEP_MY_VERSION = "file.keep-my-version";
  public static final String COMPARE_WITH_DISK = "file.compare-with-disk";

  private static String fileName(Path file) {
    return file.toString().replace('\\', '/');
  }

  private boolean dirty(Tab tab) {
    return tab.buffer.dirty();
  }

  @Override
  public void open(Path file) {
    open(file, 1, 1);
  }

  public void openForDrawing(Path file, Runnable completed) {
    // A blocked open is answered too, so that the caller can say why nothing happened.
    if (fileOperationBlocked()) completed.run();
    else openDocument(new EditorOpen.Document(new Location(file, 1, 1), completed));
  }

  public void open(Path file, int line, int column) {
    openDocument(new EditorOpen.Document(new Location(file, line, column), () -> {}));
  }

  /// Gives the tab of `file` to a surface that shows its text otherwise, as a kit's grid does,
  /// opening one behind the tab in front when the file has none. `refused` runs when none opens.
  public void openBehind(Path file, Path document, Consumer<Tab> opened, Runnable refused) {
    var tab = tabOfDocument(document);
    if (tab != null) {
      opened.accept(tab);
      return;
    }
    if (fileOperationBlocked()) {
      refused.run();
      return;
    }
    openLocation(
        new EditorOpen.Behind(
            new Location(file, 1, 1),
            () -> {
              var arrived = tabOfDocument(document);
              if (arrived != null) opened.accept(arrived);
              else refused.run();
            }));
  }

  private void openDocument(Visit visit) {
    if (fileOperationBlocked()) return;
    stopRestoringTabs();
    if (navigation.blocksLoad(visit.destination().file(), visit.loadMode())) return;
    rememberCurrentPosition(current());
    beginLocation(visit);
  }

  /// Lets focus stay with the builder, as when a Site tree row opens its source.
  public void withoutFocus(Runnable action) {
    navigation.withoutFocus(action);
  }

  /// Whether a source opened now should take the keyboard, which it should not inside
  /// [#withoutFocus].
  public boolean takesFocus() {
    return navigation.intent().takesFocus();
  }

  /// Opens a site file as text in place of the surface that held it, at a 1-based line and column.
  /// `settled` runs once the tab is open or will not be.
  public void openAsText(Path file, int line, int column, Runnable settled) {
    beginLocation(new EditorOpen.Handover(new Location(file, line, column), settled));
  }

  /// The tab of a file of the site, or null.
  public @Nullable Tab tabOfFile(Path file) {
    return openTab(file);
  }

  /// The tab that holds the document at this canonical path, whatever name opened it, or null.
  public @Nullable Tab tabOfDocument(Path document) {
    for (var tab : openTabs) if (tab.buffer.document().path().equals(document)) return tab;
    return null;
  }

  /// Gives up any source still being read, when the builder has gone to another surface for theirs.
  public void retireNavigation() {
    language.sourceChanged();
    navigation.advance();
  }

  /// Selects the tab holding the document at this canonical path, and says whether one does.
  public boolean showDocument(Path document, boolean focus) {
    var tab = tabOfDocument(document);
    if (tab == null) return false;
    selectLocationTab(tab);
    if (focus) FocusReturn.request(tab.editor.area());
    return true;
  }

  public void presentNavigationThrough(
      EditorNavigation.Presentation presentation, Runnable action) {
    navigation.presentThrough(presentation, action);
  }

  /// A live diagnostic caller receives a terminal result, including supersession. The workspace
  /// presentation callback for a finding never receives an obsolete result.
  public enum DiagnosticNavigation {
    OPENED,
    INVALID,
    UNAVAILABLE,
    SUPERSEDED
  }

  public void openDiagnostic(DiagnosticLocation target, Consumer<DiagnosticNavigation> completed) {
    if (fileOperationBlocked() || navigation.loading(target.file())) {
      completed.accept(DiagnosticNavigation.UNAVAILABLE);
      return;
    }
    beginLocation(
        new EditorOpen.Diagnostic(target, outcome -> completed.accept(diagnostic(outcome))));
  }

  /// The workspace presents a finding only while its source and focused pane still match. Even an
  /// unavailable finding retires the older finding on its way back from disk.
  public void openFindingLocation(
      Optional<DiagnosticLocation> target,
      BooleanSupplier current,
      Consumer<DiagnosticNavigation> completed) {
    openFindingLocation(target, current, completed, () -> {});
  }

  /// As above, where `settled` runs once the text is open or will not be, superseded or not.
  public void openFindingLocation(
      Optional<DiagnosticLocation> target,
      BooleanSupplier current,
      Consumer<DiagnosticNavigation> completed,
      Runnable settled) {
    language.sourceChanged();
    navigation.advance();
    if (!fileOperationBlocked() && target.isPresent()) {
      openLocation(
          new EditorOpen.Finding(
              target.orElseThrow(),
              current,
              outcome -> completed.accept(diagnostic(outcome)),
              settled));
      return;
    }
    completed.accept(
        fileOperationBlocked() ? DiagnosticNavigation.UNAVAILABLE : DiagnosticNavigation.INVALID);
    settled.run();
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
    return !gate.closing()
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
      gate.changed();
      return;
    }
    var pending = navigation.startLoading(file, attempt.intent(), request.loadMode());
    if (pending == null) {
      refuseOpen(request, Outcome.UNAVAILABLE);
      return;
    }
    if (request instanceof Restore restore) restore.sequence().reading(pending);
    else if (!(request instanceof EditorOpen.Behind)) arriving = pending;
    gate.changed();
    startLocationRead(attempt, pending);
  }

  /// Publishing availability can retire this reservation, including by starting a newer finding.
  private void startLocationRead(OpenAttempt attempt, EditorNavigation.PendingOpen pending) {
    var request = attempt.request();
    boolean retired =
        !navigation.loading(pending)
            || gate.closing()
            || !pending.mode().opensInBackground() && (!owns(attempt) || !request.originMatches());
    if (retired || fileOperationBlocked()) {
      navigation.finishLoading(pending);
      refuseOpen(request, retired ? Outcome.SUPERSEDED : Outcome.UNAVAILABLE);
      if (!gate.closed()) gate.changed();
      return;
    }
    Consumer<Runnable> delivery =
        request.needsAvailableEditor() ? diagnosticDelivery : openDelivery::post;
    fileOperations.open(
        site, pending.file(), delivery, result -> deliverLocation(attempt, pending, result));
  }

  @Nullable Tab openTab(Path file) {
    return openFiles.tab(file);
  }

  /// Validate before pausing a comparison. Its pause can dispatch another source action, so recheck
  /// ownership and range before moving the caret or mounting a tab.
  private @Nullable Location prepareLocation(OpenAttempt attempt, Supplier<String> text) {
    var destination = checkLocation(attempt, text);
    if (destination == null) return null;
    if (comparing() && attempt.intent().takesFocus()) {
      long selection = navigation.selectionRevision();
      comparison.leave();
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

  private @Nullable Location checkLocation(OpenAttempt attempt, Supplier<String> text) {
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
    if (read.document() != null
        && navigation.loading(pending)
        && site.needsFreshRead(pending.file(), read.beforeRead())) {
      startLocationRead(attempt, pending);
      return;
    }
    var disposition = navigation.finishLoading(pending);
    var request = attempt.request();
    if (gate.closing() || disposition == Destination.ABANDON) {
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
    if (!gate.closed()) gate.changed();
  }

  private void applyLocationRead(OpenAttempt attempt, EditorFileOperations.OpenResult read) {
    var request = attempt.request();
    var existing = openOrRecoverTab(request.destination().file(), read.document());
    if (existing != null) openExistingLocation(attempt, existing);
    else if (read.error() != null) failedOpen(attempt, read.error());
    else {
      // A read that did not fail has a document.
      var document = Objects.requireNonNull(read.document());
      var location = prepareLocation(attempt, document::text);
      if (location != null) mountLocation(attempt, document, location);
      else if (!gate.closing() && request instanceof Visit) backgroundOpen(attempt, read);
    }
  }

  private void backgroundOpen(OpenAttempt attempt, EditorFileOperations.OpenResult read) {
    if (read.error() != null) {
      failedOpen(attempt, read.error());
      return;
    }
    var request = attempt.request();
    var file = request.destination().file();
    var tab = openOrRecoverTab(file, read.document());
    if (tab != null) {
      request.finish(Outcome.OPENED);
      return;
    }
    var created = createLocationTab(request, Objects.requireNonNull(read.document()));
    if (created != null) mountInBackground(request, created);
  }

  private @Nullable Tab openOrRecoverTab(Path file, @Nullable StudioDocument disk) {
    var existing = openTab(file);
    if (existing != null || disk == null) return existing;
    designHistory.resolveParkedEditorForOpen(file);
    var recovered = openTab(file);
    if (recovered != null) {
      // A parked draft expects absence. Any readable file is a replacement, even with equal text.
      recovered.buffer.showDiskChange(disk.text());
      refreshTab(recovered);
    }
    return recovered;
  }

  private void failedOpen(OpenAttempt attempt, IOException error) {
    var request = attempt.request();
    refuseOpen(request, Outcome.UNAVAILABLE);
    if (!request.needsAvailableEditor()) {
      var failure =
          new EditorOpenDelivery.Failure(
              "Studio couldn’t open " + request.destination().file() + ".",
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
    if (request instanceof Rename || !gate.closing()) request.finish(outcome);
  }

  private void mountLocation(OpenAttempt attempt, StudioDocument loaded, Location location) {
    var request = attempt.request();
    long selection = navigation.selectionRevision();
    var tab = createLocationTab(request, loaded);
    if (tab == null) return;
    if (request instanceof EditorOpen.Behind) {
      mountInBackground(request, tab);
      return;
    }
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
    if (gate.closing()) {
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
    long elementSelection = caret.elementSelection();
    if (focusLocation(attempt)) FocusReturn.request(tab.editor.area());
    if (canSelect(attempt, destination, selection)
        && current() == tab
        && (!(request instanceof EditorOpen.Element)
            || elementSelection == caret.elementSelection())) finishLocation(request, tab);
    else finishUnselected(request, tab);
  }

  private void finishUnselected(Request request, Tab tab) {
    if (request instanceof Visit && !gate.closeRequested() && hasOpenTab(tab))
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
      caret.revealed(tab);
    }
    if (request instanceof EditorOpen.DiagnosticJump jump) {
      var target = jump.target();
      if (target.source() != null || target.stop() != null) {
        var checked = target.resolveIn(tab.buffer.liveText());
        if (checked == null) {
          refuseOpen(request, Outcome.INVALID);
          return;
        }
        var area = tab.editor.area();
        int end = caretOffset(area, checked.endLine(), checked.end() + 1);
        int start = area.getCaretPosition();
        area.setCaretPosition(end);
        area.moveCaretPosition(start);
      }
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

  /// A kit's text has its grid one press away, at the head of the tab.
  private void offerGrid(Tab tab) {
    var grid = Buttons.quiet("Show grid", Buttons.Height.COMPACT);
    grid.setName("kitShowGrid");
    grid.addActionListener(event -> MenuBars.dispatch(boundActions(), "kit.switch-view"));
    tab.crumbRow.add(grid, BorderLayout.EAST);
  }

  /// Registers the server buffer before attaching listeners that forward edits or caret changes.
  private @Nullable Tab createLocationTab(Request request, StudioDocument loaded) {
    var file = request.destination().file();
    boolean taken = registerOpenedDesign(file);
    // A legacy library file can become a document while its tab is open.
    boolean follows = !site.isDemo() && DesignFiles.inLibraryStore(insideSite(file));
    // A lock change can arrive while the disk read is queued, before followLock can see a tab.
    if (follows && site.world().isPresent() && !taken) {
      refuseOpen(request, Outcome.UNAVAILABLE);
      return null;
    }
    var tab =
        new Tab(
            taken || follows
                ? new AeEditor(file, loaded.text(), lsp)
                : AeEditor.plainText(file, loaded.text()),
            loaded,
            () -> MenuBars.dispatch(boundActions(), "go.source-change"),
            () -> MenuBars.dispatch(boundActions(), "view.soft-wrap-source"));
    if (!taken) tab.editor.served(false);
    var locked = loaded.readOnlyReason();
    if (locked != null) tab.lockReadOnly(locked);
    gate.release(tab);
    attachLocationEditor(tab, loaded, taken || follows);
    return tab;
  }

  /// Attach the editor to history and open its document before enabling live completion.
  private void attachLocationEditor(Tab tab, StudioDocument loaded, boolean served) {
    var file = tab.editor.file();
    if (file.toString().endsWith(".aekit") && !site.isDemo()) offerGrid(tab);
    tab.editor.area().setLineWrap(softWrap);
    designHistory.attach(tab.editor);
    tab.editor.deferHistory((redo, step) ->
        gate.restoreReason() != null || tab.kit != null && tab.kit.history(redo, step));
    tab.editor.onTypingRecorded(() -> {
      if (tab.editor.isDesignFile()) StudioDiagnostics.interaction(Interaction.DESIGN_TYPING);
      designHistory.invalidateRedo(List.of(tab.editor.file()));
    });
    if (tab.editor.isDesignFile()) lsp.openDocument(file, loaded.text());
    if (!site.isDemo() && served)
      tab.editor.useLiveCompletion(
          () -> language.wordTyped(tab.editor), () -> language.dismissCompletion(tab.editor));
    installActionBindings(tab.editor);
    observeLocationTab(tab);
  }

  private boolean registerOpenedDesign(Path file) {
    if (site.includeOpenedDesign(file)) disk.filesChanged();
    return engineTakes(file);
  }

  private Path insideSite(Path file) {
    var root = site.root();
    return file.isAbsolute() && file.startsWith(root) ? root.relativize(file) : file;
  }

  private boolean isKit(Path file) {
    var assembly = site.world().map(world -> Path.of(world.assembly().name())).orElse(null);
    return DesignFiles.isKit(site.root(), insideSite(file), assembly);
  }

  /// Whether the file is one the language server takes as a document. It serves a kit as it does a
  /// design file, so a kit's tab is a document in all that follows.
  private boolean engineTakes(Path file) {
    var inside = insideSite(file);
    if (isKit(inside)) return true;
    if (site.world().isPresent())
      return site.documentFiles().contains(inside)
          || DesignFiles.isWorldLibraryDesign(site.root(), inside);
    return file.toString().endsWith(".ae")
        && (site.designFiles().contains(file) || !site.editorFiles().contains(file))
        && (site.isDemo() || DesignFiles.isDesign(site.root(), inside));
  }

  /// Keep the tab and its edits, but withdraw an overlay when a world design disappears or a
  /// library leaves the lock. A returning design must also have a successful disk read.
  public void followDocuments() {
    if (site.isDemo()) return;
    for (var tab : List.copyOf(openTabs)) {
      var file = tab.editor.file();
      var inside = insideSite(file);
      boolean worldDesign = site.isWorldDesign(inside);
      boolean library = DesignFiles.inLibraryStore(inside);
      if (!library && !worldDesign) continue;
      boolean taken = engineTakes(file) && (!worldDesign || !tab.unreadable());
      if (library && site.world().isPresent() && !taken) {
        // A world library tab is read-only. Its grid belongs to the same tab and must go too.
        removeTab(tab);
        reportHistory(
            "Closed "
                + file.getFileName()
                + " because its library is no longer available in world.lock.");
        continue;
      }
      if (taken == tab.editor.isDesignFile()) continue;
      tab.editor.served(taken);
      if (tab.editor.isDesignFile()) lsp.openDocument(file, tab.buffer.liveText());
      else if (!taken) lsp.closeDocument(file);
    }
  }

  /// Caret movement or a design edit supersedes replies for the old position or overlay.
  private void observeLocationTab(Tab tab) {
    tab.editor
        .area()
        .addMouseListener(
            new MouseAdapter() {
              @Override
              public void mousePressed(MouseEvent event) {
                // Selecting the character already under the caret produces no caret event.
                if (current() != tab || !SwingUtilities.isLeftMouseButton(event)) return;
                navigation.authoringCaretMoved();
                if (tab.editor.isDesignFile()) language.sourceChanged();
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

              // Only the look of the text changed, as when lines are colored again, which an
              // insertion does before it is reported.
              public void changedUpdate(DocumentEvent e) {}

              private void changed() {
                tab.buffer.edited();
                if (tab.kit != null) tab.kit.textChanged();
                refreshTab(tab);
                if (tab.editor.isDesignFile()) {
                  editing.designEdited();
                  language.sourceChanged();
                  lsp.changeDocument(tab.editor.file(), tab.buffer.text());
                }
                gate.changed();
              }
            });
  }

  private void appendTab(Tab tab) {
    openFiles.append(tab);
  }

  /// Moves a file within the one order that the strip, the saved state and next-tab share.
  ///
  /// @return whether the file moved
  public boolean moveTab(int from, int to) {
    return openFiles.move(from, to);
  }

  /// Moves the active file one place toward the start (`-1`) or the end (`1`).
  public boolean moveCurrentTab(int direction) {
    return openFiles.moveCurrent(direction);
  }

  /// Why the active file cannot move in `direction`, or null when it can.
  public @Nullable String moveTabReason(int direction) {
    return openFiles.moveReason(direction);
  }

  /// The menu of the tab at `index` in strip order, or null when there is no such tab. Its commands
  /// act on the selected tab, so it is meant for the selected one.
  public @Nullable JPopupMenu tabMenu(int index) {
    if (index < 0 || index >= openTabs.size()) return null;
    var file = openTabs.get(index).editor.file();
    var root = site.root();
    var relative = file.isAbsolute() && file.startsWith(root) ? root.relativize(file) : file;
    return TabMenu.build(this::boundActions, relative, tabs);
  }

  /// Sets who answers a request to close a file by its close mark or a middle click. Until set, a
  /// file with no unsaved edits closes and any other stays open.
  public void onCloseRequested(Consumer<Tab> handler) {
    openFiles.onCloseRequested(handler);
  }

  private void showEditorProblem(
      Component parent,
      String title,
      String headline,
      @Nullable String reason,
      @Nullable String details,
      String actionId,
      @Nullable Runnable retry) {
    if (!isShowing()) {
      caretStatus.accept(NewerWorld.TITLE.equals(headline) ? NewerWorld.SENTENCE : headline);
      return;
    }
    ProblemDetails.show(parent, title, headline, reason, details, actionId, retry);
  }

  private static @Nullable String openFailureReason(IOException error) {
    if (error instanceof StudioDocument.SiteFileFailure) return error.getMessage();
    if (error instanceof NoSuchFileException || error.getCause() instanceof NoSuchFileException)
      return "The file or its folder is missing.";
    if (error instanceof AccessDeniedException)
      return "Studio doesn’t have permission to read the file.";
    if (error.getCause() instanceof CharacterCodingException)
      return "Save the file as UTF-8 before opening it.";
    return null;
  }

  public boolean canGoBack() {
    return !gate.closed() && !isBusy() && current() != null && navigation.canGoBack();
  }

  public boolean canGoForward() {
    return !gate.closed() && !isBusy() && current() != null && navigation.canGoForward();
  }

  public boolean goBack() {
    return navigateHistory(-1);
  }

  public boolean goForward() {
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

  private static @Nullable Location location(@Nullable Tab tab) {
    return OpenFiles.location(tab);
  }

  public @Nullable Location currentLocation() {
    return location(current());
  }

  private void rememberCurrentPosition(@Nullable Tab tab) {
    navigation.remember(location(tab));
  }

  private void recordLocation(@Nullable Location location) {
    if (navigation.record(location)) gate.changed();
  }

  public void saveCurrent(Consumer<SaveOutcome> done) {
    save(current(), done);
  }

  /// Saves one open file whether or not it is the active one.
  public void saveTab(Tab tab, Consumer<SaveOutcome> done) {
    save(hasOpenTab(tab) ? tab : null, done);
  }

  /// A save writes what was painted before it was asked for, so it waits for those cells.
  private void save(@Nullable Tab tab, Consumer<SaveOutcome> done) {
    boolean waits =
        tab != null
            && whenPainted(
                tab,
                () -> save(hasOpenTab(tab) ? tab : null, done),
                why -> done.accept(notPainted(tab.editor.file(), why)));
    if (!waits) fileOperations.save(tab, null, done);
  }

  private static SaveOutcome notPainted(@Nullable Path file, String why) {
    return new SaveOutcome(file, null, new IOException(why), null, SaveCompletion.NOT_PAINTED);
  }

  public void overwriteCurrent(StudioDocument.SaveConflict approved, Consumer<SaveOutcome> done) {
    fileOperations.save(current(), Objects.requireNonNull(approved), done);
  }

  public void saveAll(Consumer<SaveOutcome> done) {
    if (!whenPainted(() -> saveAll(done), why -> done.accept(notPainted(null, why))))
      fileOperations.saveAll(this::dirty, done);
  }

  public void saveAll(@Nullable TabRevisions approval, Consumer<SaveOutcome> done) {
    fileOperations.saveAll(this::dirty, approval, done);
  }

  @Override
  public void saveDesignFiles(Consumer<SaveOutcome> done) {
    if (!whenPainted(() -> saveDesignFiles(done), why -> done.accept(notPainted(null, why))))
      fileOperations.saveAll(OpenFiles::dirtyDesign, done);
  }

  public void reloadCurrent(Consumer<SaveOutcome> done) {
    fileOperations.reload(current(), false, done);
  }

  public void discardAndReloadCurrent(Consumer<SaveOutcome> done) {
    fileOperations.reload(current(), true, done);
  }

  public void discardAndReloadCurrent(
      Predicate<ReloadSnapshot> approved, Consumer<SaveOutcome> done) {
    fileOperations.reload(current(), true, approved, done);
  }

  /// A discarded buffer is one undo step, keeping the earlier history in place.
  private void showDiscardedReload(Tab tab, ReloadState kept) {
    if (tab.kit != null) tab.kit.drop();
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
  private @Nullable String switchReload(
      Tab tab, ReloadState from, ReloadState to, @Nullable String keptOver) {
    var file = fileName(tab.editor.file());
    if (gate.closed() || !openTabs.contains(tab))
      return file + " was closed after the reload. Your changes are kept.";
    if (tab.kit != null) tab.kit.drop();
    if (!tab.buffer.restoreReload(from, to, keptOver))
      return file + " changed after the reload. Your changes are kept.";
    tab.editor.withoutHistory(
        () -> replaceChangedMiddle(tab.editor.area(), from.text(), to.text()));
    refreshTab(tab);
    gate.changed();
    return null;
  }

  public boolean selectPath(@Nullable Path file) {
    int index = indexOf(file);
    if (index < 0) return false;
    tabs.setSelectedIndex(index);
    return true;
  }

  public boolean closeCurrent() {
    if (comparing()) {
      comparison.leave();
      return true;
    }
    Tab tab = current();
    if (tab == null || isBusy() || dirty(tab)) return false;
    discardCurrent();
    return true;
  }

  public void discardCurrent() {
    Tab tab = current();
    if (tab == null || isBusy()) return;
    removeTab(tab);
  }

  /// Closes a tab without asking, whatever it holds.
  public void removeTab(Tab tab) {
    if (!hasOpenTab(tab)) return;
    designHistory.tabClosed(tab.editor.file(), tab.buffer.savedText());
    unmountTab(tab);
    tab.editor.dispose();
    gate.changed();
  }

  private void unmountTab(Tab tab) {
    tab.elementView.clear();
    rememberCurrentPosition(current());
    if (current() == tab) navigation.advance();
    boolean selectionStays = current() != tab;
    navigation.changeSelection(() -> {
      // Before the strip changes, since its selection listeners may read the recovery copies.
      editing.removeRecovery(tab.editor.file());
      openFiles.remove(tab, selectionStays);
    });
    if (navigation.afterClose(location(current()))) gate.changed();
    if (tab.editor.isDesignFile()) lsp.closeDocument(tab.editor.file());
    if (tab.kit != null) {
      tab.kit.close();
      // History can put this tab back, which then needs a document that is open.
      tab.kit = null;
    }
  }

  public void dispose() {
    gate.close();
  }

  public void disposeNow() {
    if (!gate.markClosed()) return;
    elementRename.close();
    stopRestoringTabs();
    language.sourceChanged();
    OPEN_EDITORS.remove(this);
    search.disposeSearch();
    comparison.dispose();
    openTabs.forEach(tab -> {
      tab.elementView.clear();
      if (tab.kit != null) tab.kit.close();
      if (tab.editor.isDesignFile()) lsp.closeDocument(tab.editor.file());
      tab.editor.dispose();
    });
    openFiles.clear();
    editing.clearRecovery();
    openFiles.disposeDetached();
    confirmations.close();
    designHistory.close();
    fileQueue.shutdown();
    openFiles.close();
  }

  /// Refreshes diagnostics, banners and tab marks without replacing document text.
  public void refresh(boolean selectionMissing) {
    followDocuments();
    markSelectedElement();
    for (var tab : openTabs) {
      tab.editor.refresh();
      refreshTab(tab);
    }
    var selected = selectedEditor();
    caretMoved(selectionMissing || selected != null && selected.area().isFocusOwner());
    revalidate();
    repaint();
  }

  /// Shows which lines declare the element selected on the site, in every open file. Null for none.
  public void selectedElement(String name) {
    selectedElement = name;
    markSelectedElement();
  }

  private void markSelectedElement() {
    for (var tab : openTabs) {
      String file = tab.editor.file().toString().replace('\\', '/');
      var declared =
          lsp.shownElements().stream()
              .filter(element -> element.name().equals(selectedElement))
              .filter(element -> element.path().equals(file))
              .findFirst();
      tab.editor.selectedLines(
          declared.map(LanguageServer.Element::first).orElse(-1),
          declared.map(LanguageServer.Element::last).orElse(-1));
    }
  }

  /// Gives the current file's text keyboard focus, as a window opening on the editor does. Asks for
  /// focus on the text, or on what stands in for it, and says whether it asked.
  public boolean focusText() {
    if (comparison.focus()) return true;
    var tab = current();
    if (tab != null) return tab.editor.area().requestFocusInWindow();
    return restoring() && openDesign.requestFocusInWindow();
  }

  /// A hidden editor's caret may have moved before it had a viewport to scroll.
  public JComponent revealDiagnosticCaret() {
    // The callers have just shown the file.
    var area = Objects.requireNonNull(current()).editor.area();
    try {
      var position = area.modelToView2D(area.getCaretPosition());
      if (position != null) area.scrollRectToVisible(position.getBounds());
    } catch (BadLocationException impossible) {
      throw new IllegalStateException(impossible);
    }
    return area;
  }

  public boolean canSearch() {
    return comparing() ? comparison.canSearch() : canRead(current());
  }

  public void showFind() {
    if (comparing()) comparison.showFind();
    else if (canRead(current())) search.showFind();
  }

  public void showReplace() {
    if (comparing()) {
      if (actionContext != null) actionContext.status("Open the working file to replace text.");
    } else if (canSearch() && currentReadOnlyReason() == null) search.showReplace();
  }

  /// Why the selected file takes no edits, or null when it does or no file is open.
  public @Nullable String currentReadOnlyReason() {
    if (current() == null) return null;
    return gate.restoreReason() != null ? gate.restoreReason() : current().readOnlyReason();
  }

  /// Whether the builder can look through this tab's text: a read-only file is searched too.
  private boolean canRead(@Nullable Tab tab) {
    if (canEdit(tab)) return true;
    return tab != null
        && currentReadOnlyReason() != null
        && !gate.closed()
        && !comparison.comparing()
        && !gate.busy();
  }

  private @Nullable RSyntaxTextArea searchArea() {
    var tab = current();
    return tab != null && canRead(tab) ? tab.editor.area() : null;
  }

  private void closeSearch() {
    search.setVisible(false);
    focusText();
  }

  public boolean hasFindingAtAction() {
    var editor = selectedEditor();
    return editor != null && editor.hasFindingAt(SourceMenu.line(editor, actionOffset(editor)));
  }

  public void openFindingAtAction() {
    var editor = selectedEditor();
    if (editor != null) editor.openFindingAt(SourceMenu.line(editor, actionOffset(editor)));
  }

  private int actionOffset(AeEditor editor) {
    var menu = menuSource.active();
    return menu == null ? editor.area().getCaretPosition() : menu.offset();
  }

  public Optional<LanguageServer.Element> editorElementAtAction() {
    var editor = selectedEditor();
    if (editor == null || !editor.isDesignFile()) return Optional.empty();
    return caret.elementAt(editor, actionOffset(editor));
  }

  public boolean canFormatDocument() {
    return currentIsDesignFile() && canEdit(current());
  }

  public boolean currentIsDesignFile() {
    var tab = current();
    return tab != null && tab.editor.isDesignFile();
  }

  /// The text commands on the selected tab: undo, redo, comments, the clipboard and moving between
  /// tabs.
  public EditorTextCommands textCommands() {
    return textCommands;
  }

  boolean canEdit(@Nullable Tab tab) {
    return gate.canEdit(tab);
  }

  public boolean canGoToLine() {
    return !gate.closed() && current() != null;
  }

  /// Moves the caret to what the builder typed: a 1-based line, or `line:column`. Back returns to
  /// where the caret was. Nothing moves when the text is not a place in the file.
  ///
  /// @return null once the caret moved, otherwise a plain sentence saying what to fix
  public @Nullable String goToLine(String text) {
    var tab = current();
    if (gate.closed() || tab == null) return "Open a design file first.";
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
  public void caret(int line, int column) {
    language.sourceChanged();
    navigation.advance();
    placeCaret(line, column, true);
  }

  /// Skips a place in a closed design. A caller can continue restoring its other surfaces only if
  /// the workspace and any tab selected here are still current after Swing listeners run.
  public boolean restoreOpenElement(Path file, int line, int column) {
    if (gate.closing()) return false;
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
    return !gate.closing()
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
  public int caretLine() {
    return caret.line();
  }

  /// The 1-based column of the caret in the current file, or 0 when no file is open.
  public int caretColumn() {
    return caret.column();
  }

  /// The file of the selected tab, or null when no file is open.
  public @Nullable Path currentFile() {
    return caret.currentFile();
  }

  public void onSelectedFileChanged(Consumer<@Nullable Path> listener) {
    caret.onSelectedFile(listener);
  }

  /// Whether the element at the caret follows the caret's movement or was revealed on request.
  public enum CaretSelection {
    FOLLOW,
    REVEAL
  }

  /// Reports the element at the caret on a move or an explicit reveal. The name can be null.
  public void onElementAtCaret(
      LongSupplier selectionRevision, BiConsumer<String, CaretSelection> listener) {
    caret.onElementAtCaret(selectionRevision, listener);
  }

  /// Puts the caret at the start of an element's declaration, opening its file.
  public void reveal(@Nullable String element) {
    lsp.elements().stream()
        .filter(e -> element != null && element.equals(e.name()))
        .findFirst()
        .ifPresent(this::reveal);
  }

  /// Where the element is declared, when that is one of the site's design files.
  public Optional<ElementLocation> location(LanguageServer.@Nullable Element element) {
    return ElementLocation.from(element, site.designFiles());
  }

  public boolean reveal(LanguageServer.Element element) {
    var location = location(element);
    location.ifPresent(value -> reveal(element, value));
    return location.isPresent();
  }

  public void reveal(LanguageServer.Element element, ElementLocation location) {
    openElement(
        new Location(location.file(), location.line(), declarationColumn(element)),
        element.last() + 1);
  }

  private void openElement(Location destination, int lastLine) {
    // A caret move or a new selection can supersede a pending reveal without opening another file.
    var caretRevision = navigation.authoringCaretRevision();
    var selection = caret.elementSelection();
    openDocument(
        new EditorOpen.Element(
            destination,
            lastLine,
            () ->
                caretRevision == navigation.authoringCaretRevision()
                    && selection == caret.elementSelection()));
  }

  private static int declarationColumn(LanguageServer.Element element) {
    int start = element.firstCharacter();
    return start < 0 || start == Integer.MAX_VALUE ? 1 : start + 1;
  }

  /// Whether the file has a tab, whether or not the engine has checked its text yet.
  public boolean hasTab(Path file) {
    return indexOf(file) >= 0;
  }

  private int indexOf(@Nullable Path file) {
    return openFiles.indexOf(file);
  }

  public @Nullable Tab current() {
    return openFiles.current();
  }

  /// Puts the banner for the server's state, and the mark for the file's state, on one tab.
  public void refreshTab(Tab tab) {
    String text = tab.buffer.text();
    boolean dirty = tab.buffer.dirty();
    editing.updateRecovery(tab.editor.file(), text, dirty);
    tab.bannerSlot.refresh(
        tab.buffer,
        fileName(tab.editor.file()),
        () -> tab.editor.isDesignFile() ? bannerFor.apply(tab.editor.file()) : null,
        id -> {
          if (!gate.closed() && current() == tab && actionContext != null)
            MenuBars.dispatch(actionContext, id);
        });
    tab.title.mark(
        dirty,
        tab.editor.isDesignFile()
            && lsp.diagnostics().stream()
                .anyMatch(d ->
                    SolveStanding.sourceError(d) && d.file().equals(tab.editor.file().toString())));
    if (current() == tab) comparison.refreshDisk();
    if (tab.kit != null) tab.kit.tabChanged();
  }

  /// Coordinates have a separate status slot from editor outcomes and refusals.
  public void reportCaretPositionTo(Consumer<String> position) {
    caret.reportPositionTo(position);
  }

  /// Reports the caret position and the element under it for the selected tab.
  private void caretMoved() {
    caret.caretMoved(true);
  }

  private void caretMoved(boolean select) {
    caret.caretMoved(select);
  }

  /// One open file: its editor, breadcrumb and banner slot.
  public static final class Tab extends StudioPanel {
    private static final int CRUMB_HEIGHT = StudioTheme.px("control-height-compact");

    public final AeEditor editor;
    final SourceChangeMarks changes;
    public final EditorBuffer buffer;
    public final JLabel crumb = new Breadcrumb();
    final TabBanners bannerSlot = new TabBanners();
    final TabTitle title;
    private final ElementSourceView elementView;

    // Why the file takes no edits, or null when it does.
    private @Nullable String readOnly;

    private final StudioPanel crumbRow;
    // The tab's kit while a grid shows or has shown it, or null.
    @Nullable KitDocument kit;
    boolean held;
    private boolean saving;
    private boolean unreadable;

    public void saving(boolean saving) {
      this.saving = saving;
      title.saving(saving);
      if (kit != null) kit.tabChanged();
    }

    boolean saving() {
      return saving;
    }

    /// Whether the last reading of the file on disk failed.
    boolean unreadable() {
      return unreadable;
    }

    void unreadable(boolean failed) {
      if (unreadable == failed) return;
      unreadable = failed;
      if (kit != null) kit.tabChanged();
    }

    /// Why this tab takes no edits, or null when it does.
    public @Nullable String readOnlyReason() {
      return readOnly;
    }

    private void lockReadOnly(String reason) {
      readOnly = reason;
      editor.lockReadOnly();
      bannerSlot.readOnly(reason);
    }

    Tab(AeEditor editor, StudioDocument document, Runnable revealChange, Runnable softWrap) {
      super(new TabLayout());
      this.editor = editor;
      elementView = new ElementSourceView(editor.area(), editor.component().getViewport());
      buffer = new EditorBuffer(document, editor.area()::getText);
      title = new TabTitle(editor.file());

      crumbRow = new StudioPanel(new BorderLayout());
      // No rule under the row: the breadcrumb is on the source's own surface and reads as the top
      // of the file, the way a document's path sits above its text.
      StudioTheme.bg(crumbRow, "surface-editor");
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

  /// The shortest trailing part of each path that no other path in the list ends with: the file
  /// name, then as many parent folders as two tabs of the same name need, such as
  /// `sector_15/piers.ae`.
  public static List<String> uniqueLabels(List<Path> files) {
    return OpenFiles.uniqueLabels(files);
  }
}
