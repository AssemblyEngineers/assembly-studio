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
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.DefaultListModel;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.JTabbedPane;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.event.PopupMenuEvent;
import javax.swing.event.PopupMenuListener;
import javax.swing.text.DefaultCaret;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.KeyBindings;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.checkpoint.CheckpointStore;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.diagnostics.StudioDiagnostics;
import org.assemblyengine.studio.diagnostics.StudioDiagnostics.Interaction;
import org.assemblyengine.studio.diff.TextPatch;
import org.assemblyengine.studio.documents.StudioDocument;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.editor.AeEditor;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Banner;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.EmptyState;
import org.assemblyengine.studio.ui.FocusReturn;
import org.assemblyengine.studio.ui.ListRows;
import org.assemblyengine.studio.ui.PaneContent;
import org.assemblyengine.studio.ui.ProblemDetails;
import org.assemblyengine.studio.ui.Progress;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Tabs;
import org.assemblyengine.studio.ui.Ui;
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
  private final JTabbedPane tabs = Tabs.create();
  private final java.awt.CardLayout contentCards = new java.awt.CardLayout();
  private final JPanel content = new StudioPanel(contentCards);
  private final javax.swing.JButton openDesign =
      Buttons.secondary("Go to file…", Buttons.Height.COMPACT);
  private final EditorSearch search = new EditorSearch(this::searchArea, this::closeSearch);
  private final ExecutorService io = Executors.newSingleThreadExecutor();
  private final SessionOperations operations;
  private boolean disposeRequested;
  private boolean disposed;
  private boolean busy;
  private boolean softWrap;
  private final Set<Path> loading = new HashSet<>();
  private Runnable stateChanged = () -> {};
  private Runnable placeChanged = () -> {};
  private java.util.function.BiConsumer<Path, String> externalReload = (file, text) -> {};
  private boolean restoring;
  private ActionContext actionContext;
  private SourceMenu actionSource;
  private final List<Location> history = new ArrayList<>();
  private int historyIndex = -1;
  private Tab selectedTab;
  private boolean navigating;
  private long navigationGeneration;
  // Navigations numbered from firstQuiet to lastQuiet show their place without taking focus.
  private long firstQuiet = 1;
  private long lastQuiet;
  private long designEditGeneration;
  private static final java.util.regex.Pattern LINE_AND_COLUMN =
      java.util.regex.Pattern.compile("(\\d+)(?:\\s*:\\s*(\\d*))?");
  private Consumer<Runnable> diagnosticDelivery = SwingUtilities::invokeLater;
  private Consumer<Runnable> reloadDelivery = SwingUtilities::invokeLater;
  private Consumer<Runnable> saveDelivery = SwingUtilities::invokeLater;
  // An agent turn's writes are reported by Review, which compares them with the builder's edits;
  // a banner here as well would report the same change twice.
  private java.util.function.BooleanSupplier diskOwnedElsewhere = () -> false;
  private java.awt.Window focusWindow;
  private final java.awt.event.WindowFocusListener followDiskOnFocus =
      new java.awt.event.WindowAdapter() {
        @Override
        public void windowGainedFocus(java.awt.event.WindowEvent event) {
          followDisk();
        }
      };

  private record Location(Path file, int line, int column) {}

  /// The open files, in the same order as `tabs`, so a tab index is also an index here.
  private final List<Tab> openTabs = new ArrayList<>();

  private final List<Tab> removedTabs = new ArrayList<>();
  private final Map<Path, org.assemblyengine.studio.extensions.ExtensionRecovery.Copy>
      recoveryBuffers = new java.util.LinkedHashMap<>();
  private volatile List<org.assemblyengine.studio.extensions.ExtensionRecovery.Copy>
      recoverySnapshots = List.of();

  List<org.assemblyengine.studio.extensions.ExtensionRecovery.Copy> recoverySnapshots() {
    return recoverySnapshots;
  }

  private final Consumer<String> caretStatus;
  private final Function<Path, JComponent> bannerFor;
  private Consumer<String> elementAtCaret = name -> {};
  private boolean replacingWorkspaceText;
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
  private final javax.swing.JButton comparisonFind = Buttons.quiet("Find", Buttons.Height.COMPACT);
  private final javax.swing.JButton comparisonSource =
      Buttons.quiet("Open source", Buttons.Height.COMPACT);
  private final javax.swing.JButton comparisonChat = Buttons.quiet("Chat", Buttons.Height.COMPACT);
  private org.fife.ui.rsyntaxtextarea.RSyntaxTextArea comparisonText;
  private final EditorSearch comparisonSearch =
      new EditorSearch(() -> comparisonText, this::closeComparisonSearch);
  private JComponent comparison;
  private Runnable pauseComparison = () -> {};

  void reviewDiff(JComponent next) {
    if (comparison == next) return;
    if (comparison != null) comparisonCard.remove(comparison);
    comparison = next;
    comparisonText = textInComparison(next);
    comparisonFind.setEnabled(comparisonText != null);
    if (next != null && comparisonText == null) comparisonSearch.setVisible(false);
    comparisonSearch.documentChanged();
    if (next != null) comparisonCard.add(next, BorderLayout.CENTER);
    ((java.awt.CardLayout) editorCards.getLayout())
        .show(editorCards, next == null ? "authoring" : "comparison");
    editorCards.revalidate();
    editorCards.repaint();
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
    comparisonFind.addActionListener(e -> showFind());
    comparisonSource.addActionListener(e -> openSource.run());
    comparisonChat.putClientProperty("studio.actionId", ProposalController.RETURN_TO_CHAT);
    comparisonChat.getAccessibleContext().setAccessibleName("Return to conversation");
    comparisonChat.addActionListener(e -> actions.run(ProposalController.RETURN_TO_CHAT));
    var close =
        Buttons.quiet(
            org.assemblyengine.studio.ui.Icons.get("close"),
            "Pause comparison",
            Buttons.Height.COMPACT);
    close.setName("pauseComparison");
    close.addActionListener(e -> pause.run());
    var row =
        Ui.row(
            StudioTheme.px("space-4"),
            comparisonFind,
            comparisonSource,
            comparisonChat,
            Box.createHorizontalGlue(),
            close);
    comparisonCard.add(Ui.column(0, PaneContent.bar(row), comparisonSearch), BorderLayout.NORTH);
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
                if (comparisonSearch.isVisible()) closeComparisonSearch();
                else pause.run();
              }
            });
  }

  void comparisonAvailability(String source, String chat) {
    comparisonSource.setEnabled(source == null);
    comparisonSource.setToolTipText(source);
    comparisonSource.getAccessibleContext().setAccessibleDescription(source);
    comparisonChat.setEnabled(chat == null);
    comparisonChat.setToolTipText(chat == null ? "Return to conversation" : chat);
    comparisonChat.getAccessibleContext().setAccessibleDescription(chat);
  }

  void resetComparisonSearch() {
    comparisonSearch.setVisible(false);
    comparisonSearch.setQuery("");
  }

  boolean comparing() {
    return comparison != null;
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

  /// @param caretStatus receives the caret position, such as `Ln 3, Col 9`, whenever it moves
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
    super("editor", null, "design-file");
    this.operations = java.util.Objects.requireNonNull(operations);
    this.site = site;
    this.lsp = languageServer;
    this.caretStatus = caretStatus;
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
      if (!navigating && !disposed) {
        languageNavigationPending = false;
        navigationGeneration++;
        rememberCurrentPosition(selectedTab);
        selectedTab = current();
        recordLocation(location(selectedTab));
      } else {
        selectedTab = current();
      }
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
    editorCards.add(comparisonCard, "comparison");
    body().add(editorCards, BorderLayout.CENTER);
    OPEN_EDITORS.add(this);
  }

  @FunctionalInterface
  private interface Delivery {
    void accept(Consumer<Runnable> dispatcher, Runnable callback);
  }

  private void dispatchIo(Consumer<Delivery> task) {
    dispatchIo(false, task);
  }

  private void dispatchIo(boolean read, Consumer<Delivery> task) {
    var token = read ? operations.beginRead() : operations.begin();
    var delivered = new java.util.concurrent.atomic.AtomicBoolean();
    try {
      io.execute(() -> {
        try {
          task.accept((dispatcher, callback) -> {
            delivered.set(true);
            dispatcher.accept(() -> {
              try {
                callback.run();
              } finally {
                token.published();
              }
            });
          });
        } finally {
          SwingUtilities.invokeLater(() -> {
            token.workerExited();
            if (!delivered.get()) token.published();
          });
        }
      });
    } catch (RuntimeException e) {
      token.workerExited();
      token.published();
      throw e;
    }
  }

  /// Runs work on the site's files on the worker the saves use, one piece at a time, and hands its
  /// result to `done` on the event thread. Closing and quitting wait for it as they do for a save.
  ///
  /// @param work runs off the event thread and must not throw
  /// @throws IllegalStateException if the site's files are locked for formatting
  <T> void siteIo(Supplier<T> work, Consumer<T> done) {
    dispatchIo(deliver -> {
      T result = work.get();
      deliver.accept(SwingUtilities::invokeLater, () -> done.accept(result));
    });
  }

  enum SaveCompletion {
    COMPLETE,
    NEWER_EDITS
  }

  record SaveOutcome(
      Path path,
      StudioDocument.SaveResult result,
      IOException error,
      String snapshot,
      SaveCompletion completion) {
    SaveOutcome(Path path, StudioDocument.SaveResult result, IOException error) {
      this(path, result, error, null, SaveCompletion.COMPLETE);
    }
  }

  void saveDeliveryForTest(Consumer<Runnable> delivery) {
    saveDelivery = delivery;
  }

  void diagnosticDeliveryForTest(Consumer<Runnable> delivery) {
    diagnosticDelivery = delivery;
  }

  void reloadDeliveryForTest(Consumer<Runnable> delivery) {
    reloadDelivery = delivery;
  }

  void onStateChanged(Runnable listener) {
    stateChanged = listener;
  }

  void onExternalReload(java.util.function.BiConsumer<Path, String> listener) {
    externalReload = listener;
  }

  /// Calls `listener` whenever the files open, the selected tab or a caret may have changed, which
  /// is more often than they do. A later call replaces the listener.
  void onPlaceChanged(Runnable listener) {
    placeChanged = listener;
  }

  /// Says while a change to the site's files on disk is reported elsewhere, as an agent turn's are
  /// by Review: a tab with edits then takes the change as known and shows no banner for it.
  private Runnable siteWritten = () -> {};

  /// Sets what is told, on the event thread, each time this editor has written files of the site
  /// other than by a save: an applied edit, an undo or redo of one, a rename, an accepted solve,
  /// and the files a restored checkpoint put back.
  void onSiteWritten(Runnable told) {
    siteWritten = told;
  }

  void diskOwnedElsewhere(java.util.function.BooleanSupplier owned) {
    diskOwnedElsewhere = owned;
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
    return restoring;
  }

  /// Whether a file is being read for a tab that is not open yet.
  boolean opening() {
    return !loading.isEmpty();
  }

  /// Opens the files of a remembered window one after another, each with its caret, and selects the
  /// one that was selected. A file that cannot be opened ends the restoring, with what was opened
  /// until then left open, and `done` is not called.
  ///
  /// @param saved the tabs to open, which the caller has checked exist
  /// @param done called on the event thread when every file is open
  void restore(SiteState.Tabs saved, Runnable done) {
    if (saved.open().isEmpty() || disposed) {
      done.run();
      return;
    }
    restoring = true;
    restoreNext(saved, 0, done);
  }

  private void restoreNext(SiteState.Tabs saved, int index, Runnable done) {
    if (disposed) return;
    if (index >= saved.open().size()) {
      if (saved.active() != null) selectPath(Path.of(saved.active()));
      restoring = false;
      done.run();
      return;
    }
    var tab = saved.open().get(index);
    openLocation(
        new Location(Path.of(tab.file()), tab.line(), tab.column()),
        false,
        () -> restoreNext(saved, index + 1, done));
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
    if (editor.isDesignFile()) editor.hoverRequests(offset -> hoverRequest(editor, offset));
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

  private static final Map<String, String> POSITIONAL_METHODS =
      Map.of(
          "go.definition", "textDocument/definition",
          "go.references", "textDocument/references",
          "go.hover", "textDocument/hover");
  private static final Map<String, Object> REFERENCE_CONTEXT =
      Map.of("context", Map.of("includeDeclaration", true));

  /// Owns the clicked position separately from the caret, which can stay on the other end of a
  /// selection. Only dispatch through this menu uses its position and its language replies.
  private final class SourceMenu extends JPopupMenu implements ActionContext, PopupMenuListener {
    private final AeEditor editor;
    private final int offset;
    private final Point point;
    private final long editGeneration;
    private final long connectionGeneration = lsp.connectionGeneration();
    private final Map<String, CompletableFuture<Object>> pending = new HashMap<>();
    private final Map<String, String> blocked = new HashMap<>();
    private final Map<String, List<LanguageLocation>> locations = new HashMap<>();
    private Object hoverReply;

    SourceMenu(AeEditor editor, int offset, Point point) {
      this.editor = editor;
      this.offset = offset;
      this.point = point;
      editGeneration = current().editGeneration;
      addPopupMenuListener(this);
      group("edit.undo", "edit.redo");
      group("edit.cut", "edit.copy", "edit.paste", "edit.select-all");
      if (!editor.isDesignFile()) return;
      group("go.definition", "go.references", "go.hover");
      group("edit.toggle-comment", "edit.format-document");
      if (editor.hasFindingAt(actionLine(editor, offset)))
        group("finding.open-line", "go.next-finding", "go.prev-finding");
      if (editorElementAt(offset).isPresent()) group("go.select-element-in-preview");
    }

    private void group(String... ids) {
      if (getComponentCount() > 0) addSeparator();
      for (var id : ids) {
        var item = MenuBars.contextItem(id, this, editor.area());
        add(item);
        if (item.isEnabled() && POSITIONAL_METHODS.containsKey(id)) probe(id, item);
      }
    }

    private void probe(String id, JMenuItem item) {
      setBlocked(id, item, "Checking this location…");
      var params = positionParams(editor, offset);
      if (id.equals("go.references")) params.putAll(REFERENCE_CONTEXT);
      var request = askLanguage(POSITIONAL_METHODS.get(id), params);
      pending.put(id, request);
      request.whenComplete((reply, failure) ->
          SwingUtilities.invokeLater(() -> {
            if (pending.remove(id) != request) return;
            if (!valid()) {
              setBlocked(id, item, "The editor has changed. Open the menu again.");
              return;
            }
            boolean available = false;
            if (failure == null) {
              if (id.equals("go.hover")) {
                available = AeEditor.hasDocumentation(reply);
                if (available) hoverReply = reply;
              } else {
                var destinations = languageLocations(reply);
                available = !destinations.isEmpty();
                if (available) locations.put(id, destinations);
              }
            }
            setBlocked(
                id,
                item,
                failure != null
                    ? "The engine couldn't check this location. Reopen the menu to retry."
                    : !available ? "There is no result at this location." : null);
          }));
    }

    private void setBlocked(String id, JMenuItem item, String reason) {
      if (reason == null) blocked.remove(id);
      else blocked.put(id, reason);
      item.setEnabled(reason == null);
      item.setToolTipText(reason);
      item.getAccessibleContext()
          .setAccessibleDescription(reason == null ? Actions.get(id).keyText() : reason);
    }

    private boolean valid() {
      var tab = current();
      return !disposed
          && tab != null
          && tab.editor == editor
          && tab.editGeneration == editGeneration
          && lsp.connectionGeneration() == connectionGeneration;
    }

    @Override
    public String unavailableReason(String id) {
      if (!valid()) return "The editor has changed. Open the menu again.";
      var reason = blocked.get(id);
      if (reason != null) return reason;
      var previous = actionSource;
      actionSource = this;
      try {
        return actionContext.unavailableReason(id);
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
      pending.values().forEach(future -> future.cancel(false));
      pending.clear();
    }

    @Override
    public void popupMenuCanceled(PopupMenuEvent event) {
      popupMenuWillBecomeInvisible(event);
    }
  }

  private long languageRequest;
  private boolean languageNavigationPending;
  private java.util.function.BiConsumer<AeEditor, LanguageServer.Completions> completionDisplay =
      AeEditor::showCompletions;

  private java.util.function.BiFunction<String, Object[], Object> chooseLanguageLocation =
      this::chooseLocation;

  /// Asks which of several locations to go to. Returns the one chosen, or null when the person
  /// cancelled.
  private Object chooseLocation(String action, Object[] choices) {
    var list = languageLocationsList(choices);
    var scaffold = new DialogScaffold(DialogScaffold.Width.WIDE, DialogScaffold.Risk.ORDINARY);
    scaffold.heading("Choose where to go in the design.");
    scaffold.fill(new JScrollPane(list), 8);
    scaffold.initialFocus(list);
    scaffold.closeLabel("Cancel");
    var chosen = new AtomicReference<Object>();
    Runnable accept =
        () -> {
          if (list.getSelectedValue() == null) return;
          chosen.set(list.getSelectedValue());
          scaffold.dismiss();
        };
    scaffold.primary("Go to location").addActionListener(event -> accept.run());
    list.addMouseListener(
        new java.awt.event.MouseAdapter() {
          @Override
          public void mouseClicked(java.awt.event.MouseEvent event) {
            if (event.getClickCount() == 2) accept.run();
          }
        });
    scaffold.showModal(this, action);
    return chosen.get();
  }

  static JList<Object> languageLocationsList(Object[] choices) {
    var model = new DefaultListModel<Object>();
    for (var choice : choices) model.addElement(choice);
    var list = new JList<>(model);
    list.setName("languageLocations");
    list.getAccessibleContext().setAccessibleName("Locations");
    ListRows.install(list, choice -> new ListRows.Cell(((LanguageLocation) choice).label(), null));
    list.setSelectedIndex(0);
    return list;
  }

  void languageLocationChoiceForTest(Function<Object[], Object> choice) {
    chooseLanguageLocation = (action, destinations) -> choice.apply(destinations);
  }

  void completionDisplayForTest(
      java.util.function.BiConsumer<AeEditor, LanguageServer.Completions> display) {
    completionDisplay = display;
  }

  private record RequestSnapshot(
      Tab tab,
      String text,
      int caret,
      long generation,
      long editGeneration,
      long caretGeneration,
      long connectionGeneration,
      long request) {}

  private RequestSnapshot requestSnapshot() {
    var tab = current();
    if (tab == null || !tab.editor.isDesignFile() || disposed || isBusy()) return null;
    return new RequestSnapshot(
        tab,
        tab.editor.area().getText(),
        tab.editor.area().getCaretPosition(),
        navigationGeneration,
        tab.editGeneration,
        tab.caretGeneration,
        lsp.connectionGeneration(),
        ++languageRequest);
  }

  private boolean current(RequestSnapshot snapshot) {
    return !disposed
        && !isBusy()
        && current() == snapshot.tab()
        && navigationGeneration == snapshot.generation()
        && snapshot.tab().editGeneration == snapshot.editGeneration()
        && snapshot.tab().caretGeneration == snapshot.caretGeneration()
        && lsp.connectionGeneration() == snapshot.connectionGeneration()
        && languageRequest == snapshot.request()
        && snapshot.tab().editor.area().getCaretPosition() == snapshot.caret()
        && snapshot.tab().editor.area().getText().equals(snapshot.text());
  }

  private Map<String, Object> document(Path file) {
    return Map.of("uri", site.root().resolve(file).toAbsolutePath().normalize().toUri().toString());
  }

  private static int actionLine(AeEditor editor, int offset) {
    return editor.area().getDocument().getDefaultRootElement().getElementIndex(offset);
  }

  private Map<String, Object> position(AeEditor editor, int offset) {
    var root = editor.area().getDocument().getDefaultRootElement();
    int line = root.getElementIndex(offset);
    return Map.of("line", line, "character", offset - root.getElement(line).getStartOffset());
  }

  private Map<String, Object> positionParams(AeEditor editor, int offset) {
    var params = new HashMap<String, Object>();
    params.put("textDocument", document(editor.file()));
    params.put("position", position(editor, offset));
    return params;
  }

  private CompletableFuture<Object> askLanguage(String method, Map<String, Object> params) {
    try {
      return lsp.request(method, params);
    } catch (RuntimeException error) {
      return CompletableFuture.failedFuture(error);
    }
  }

  private CompletableFuture<Object> hoverRequest(AeEditor editor, int offset) {
    if (editor != selectedEditor()
        || disposed
        || isBusy()
        || (actionContext != null && actionContext.unavailableReason("go.hover") != null))
      return null;
    return askLanguage(POSITIONAL_METHODS.get("go.hover"), positionParams(editor, offset));
  }

  private void request(
      String actionId,
      String method,
      RequestSnapshot snapshot,
      Map<String, Object> extra,
      Consumer<Object> result) {
    var params = new HashMap<String, Object>(extra);
    var editor = snapshot.tab().editor;
    params.put("textDocument", document(editor.file()));
    if (!method.equals("textDocument/formatting") && !method.equals("textDocument/codeAction"))
      params.put("position", position(editor, snapshot.caret()));
    askLanguage(method, params)
        .whenComplete((value, error) ->
            SwingUtilities.invokeLater(() -> {
              if (!current(snapshot)) return;
              Runnable retry =
                  () -> {
                    if (current(snapshot)) request(actionId, method, snapshot, extra, result);
                  };
              var action = Actions.get(actionId).name().replace("…", "");
              if (error != null)
                showEditorProblem(
                    this,
                    action,
                    "The engine couldn't complete this request.",
                    null,
                    error.toString(),
                    actionId,
                    retry);
              else {
                try {
                  result.accept(value);
                } catch (RuntimeException failure) {
                  if (current(snapshot))
                    showEditorProblem(
                        this,
                        action,
                        "Studio couldn't read the engine's reply.",
                        null,
                        failure.toString(),
                        actionId,
                        retry);
                }
              }
            }));
  }

  void complete() {
    var snapshot = requestSnapshot();
    if (snapshot == null) return;
    if (site.isDemo()) {
      snapshot
          .tab()
          .editor
          .showCompletions(
              lsp.complete(snapshot.tab().editor.file(), snapshot.text(), snapshot.caret()));
      return;
    }
    request(
        "edit.complete",
        "textDocument/completion",
        snapshot,
        Map.of(),
        value -> {
          Object items = value instanceof Map<?, ?> map ? map.get("items") : value;
          var completions = new ArrayList<LanguageServer.Completion>();
          if (items instanceof List<?> list)
            for (var item : list) {
              if (!(item instanceof Map<?, ?> map) || !(map.get("label") instanceof String label))
                continue;
              String insert = map.get("insertText") instanceof String text ? text : label;
              String detail = map.get("detail") instanceof String text ? text : "";
              String doc = map.get("documentation") instanceof String text ? text : "";
              completions.add(new LanguageServer.Completion(insert, detail, doc, "Engine"));
            }
          completionDisplay.accept(
              snapshot.tab().editor, new LanguageServer.Completions(completions, null));
        });
  }

  void hover() {
    var editor = selectedEditor();
    if (editor == null || disposed || isBusy()) return;
    if (actionSource == null) editor.showDocumentation(editor.area().getCaretPosition());
    else editor.showDocumentation(actionSource.hoverReply, actionSource.point);
  }

  void definition() {
    navigate("go.definition", Map.of());
  }

  void references() {
    navigate("go.references", REFERENCE_CONTEXT);
  }

  private void navigate(String id, Map<String, Object> extra) {
    var snapshot = requestSnapshot();
    if (snapshot == null) return;
    if (actionSource != null) {
      navigate(id, snapshot, actionSource.locations.getOrDefault(id, List.of()));
      return;
    }
    request(
        id,
        POSITIONAL_METHODS.get(id),
        snapshot,
        extra,
        value -> navigate(id, snapshot, languageLocations(value)));
  }

  private List<LanguageLocation> languageLocations(Object value) {
    var locations =
        value instanceof List<?> list ? list : value == null ? List.of() : List.of(value);
    var destinations = new ArrayList<LanguageLocation>(locations.size());
    Path root = site.root().toAbsolutePath().normalize();
    for (var item : locations) {
      if (!(item instanceof Map<?, ?> map) || !(map.get("uri") instanceof String uri)) continue;
      var range = languageRange(map.get("range"));
      if (range == null) continue;
      try {
        Path path = Path.of(java.net.URI.create(uri)).toAbsolutePath().normalize();
        if (path.startsWith(root) && !path.equals(root))
          destinations.add(new LanguageLocation(root.relativize(path), range));
      } catch (RuntimeException ignored) {
        // Malformed and non-file URIs cannot designate site documents.
      }
    }
    return destinations;
  }

  private void navigate(String id, RequestSnapshot snapshot, List<LanguageLocation> destinations) {
    if (destinations.isEmpty()) {
      caretStatus.accept(
          id.equals("go.references") ? "No references found here." : "No definition found here.");
      return;
    }
    LanguageLocation selected =
        destinations.size() == 1 && !id.equals("go.references")
            ? destinations.getFirst()
            : (LanguageLocation)
                chooseLanguageLocation.apply(
                    id.equals("go.references") ? "Find references" : "Go to definition",
                    destinations.toArray());
    if (selected == null || !current(snapshot)) return;
    languageNavigationPending = true;
    navigationGeneration++;
    openLocation(
        new Location(
            selected.file(),
            selected.range().start().line() + 1,
            selected.range().start().column() + 1),
        true,
        () -> {},
        text ->
            lsp.connectionGeneration() == snapshot.connectionGeneration()
                && selected.range().fits(text),
        result -> finishLanguageNavigation(id, snapshot, selected, result));
  }

  /// A failed destination may be retried only while the original request still applies.
  private void finishLanguageNavigation(
      String id, RequestSnapshot snapshot, LanguageLocation selected, DiagnosticNavigation result) {
    languageNavigationPending = false;
    if (disposed
        || lsp.connectionGeneration() != snapshot.connectionGeneration()
        || result == DiagnosticNavigation.OPENED) return;
    showEditorProblem(
        this,
        id.equals("go.references") ? "Find references" : "Go to definition",
        selected.label() + " is no longer available.",
        null,
        null,
        id,
        current(snapshot)
            ? () -> {
              if (current(snapshot))
                navigate(id, id.equals("go.references") ? REFERENCE_CONTEXT : Map.of());
            }
            : null);
  }

  void formatDocument() {
    var snapshot = requestSnapshot();
    if (snapshot == null) return;
    request(
        "edit.format-document",
        "textDocument/formatting",
        snapshot,
        Map.of("options", Map.of("tabSize", 2, "insertSpaces", true)),
        value -> {
          if (!canEdit(snapshot.tab())) return;
          if (!(value instanceof List<?> edits)
              || edits.size() != 1
              || !(edits.get(0) instanceof Map<?, ?> edit)
              || !(edit.get("newText") instanceof String text)) return;
          var range = languageRange(edit.get("range"));
          if (range == null
              || !range.fits(snapshot.text())
              || offset(snapshot.text(), range.start()) != 0
              || offset(snapshot.text(), range.end()) != snapshot.text().length()) return;
          replaceChangedMiddle(snapshot.tab().editor.area(), snapshot.text(), text);
        });
  }

  void applyFindingFix(LanguageServer.Diagnostic diagnostic) {
    var snapshot = requestSnapshot();
    if (snapshot == null
        || !canEdit(snapshot.tab())
        || !lsp.diagnostics().contains(diagnostic)
        || !diagnostic.file().equals(currentFile().toString())
        || diagnostic.fixTitle().isBlank()) return;
    var versions = Map.copyOf(lsp.fileVersions());
    request(
        "finding.fix",
        "textDocument/codeAction",
        snapshot,
        Map.of("range", FindingFix.range(diagnostic), "context", Map.of("diagnostics", List.of())),
        reply -> {
          if (!versions.equals(lsp.fileVersions()) || !lsp.diagnostics().contains(diagnostic))
            return;
          var fix =
              FindingFix.offered(
                  reply, diagnostic, site.root().toAbsolutePath().normalize(), versions);
          if (fix.isEmpty()) {
            snapshot.tab().editor.openFindingAt(diagnostic.line());
            caretStatus.accept("The fix for this finding is no longer available.");
            return;
          }
          applyWorkspaceEdit(
              fix.get(),
              outcome -> {
                if (outcome instanceof WorkspaceEditApplier.Refused refused)
                  showEditorProblem(
                      this,
                      "Apply finding fix",
                      refused.message(),
                      null,
                      refused.details(),
                      "finding.fix",
                      current(snapshot) && lsp.diagnostics().contains(diagnostic)
                          ? () -> {
                            if (current(snapshot)) applyFindingFix(diagnostic);
                          }
                          : null);
                else lsp.watchedFilesChanged();
              });
        });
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
    if (designHistory.replaying()) {
      done.accept(new WorkspaceEditApplier.Refused(historyBusyReason()));
      return;
    }
    applyWorkspaceEdit(
        edit,
        outcome -> {
          if (outcome instanceof WorkspaceEditApplier.Applied applied && !applied.files().isEmpty())
            rememberWorkspaceEdit(title, applied);
          done.accept(outcome);
        },
        null,
        printed);
  }

  /// A draft under Review is not a history step until the builder accepts it.
  void applyReviewEdit(WorkspaceEdit edit, Consumer<WorkspaceEditApplier.Outcome> done) {
    applyWorkspaceEdit(edit, done, null, false);
  }

  private void rememberWorkspaceEdit(String title, WorkspaceEditApplier.Applied edit) {
    boolean textOnly = edit.textOnly();
    var step =
        new DesignHistory.Step(
            title,
            edit.files(),
            (redo, discard, done) -> {
              formatEditing(false);
              dispatchIo(deliver -> {
                var result =
                    textOnly ? edit.replayText(redo, title) : redo ? edit.redo() : edit.undo();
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
                      if (result.isEmpty()) {
                        if (!textOnly) filesReplayed(edit.files(), gone);
                        lsp.watchedFilesChanged();
                        siteWritten.run();
                      }
                      done.accept(result.orElse(null));
                    });
              });
            },
            () -> {},
            textOnly,
            null);
    designHistory.remember(step);
  }

  /// Tells the engine and the site's file list of the files an undo or redo removed or made. The
  /// list kept a file the undo of Move block removed, so moving the block again offered that file,
  /// and the move was refused because the file was gone.
  private void filesReplayed(List<Path> files, List<Path> gone) {
    for (var tab : List.copyOf(openTabs)) if (gone.contains(tab.editor.file())) removeTab(tab);
    boolean listed = false;
    for (var file : files) {
      if (gone.contains(file)) {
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
    return index < 0 ? null : openTabs.get(index).savedText;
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
    dispatchIo(deliver -> {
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
    if (disposed || isBusy() || drawingEdit != group) {
      done.accept(
          new WorkspaceEditApplier.Refused(
              "Studio couldn't apply the edit while the editor was busy."));
      return;
    }
    var applier =
        new WorkspaceEditApplier(site.root(), file -> openBuffer(file, group), createdSettings);
    dispatchIo(deliver -> {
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
            if (!(result instanceof WorkspaceEditApplier.Refused)) siteWritten.run();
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

  /// Moves the block a finding is about from its design file to the end of another, as one step the
  /// builder can undo. Each file is changed in its open tab, or on disk when it is not open.
  ///
  /// @param create whether `to` is a new design file, which the move itself makes, so there is no
  ///   file until the block is in it; the move is refused if a file has the name by then
  /// @param saveUnsaved whether the builder agreed that edits not yet saved in either file are
  ///   saved with the move. Without it such edits stop the move, since a move saves the files it
  ///   changes and would save them unasked.
  /// @param stale whether the finding may be of other text than its file holds now: a check was in
  ///   flight when it was seen, or the file has changed since
  /// @param refused hears why nothing was moved: the finding is out of date, its line no longer
  ///   starts with its block, or a file cannot be read
  /// @param notSaved hears, before `done`, why a move that was made is not all saved: its tabs hold
  ///   it, and the files on disk don't yet
  /// @param done hears the outcome of an edit that was asked for
  void moveBlock(
      LanguageServer.Diagnostic finding,
      Path to,
      boolean create,
      boolean saveUnsaved,
      BooleanSupplier stale,
      Consumer<String> refused,
      Consumer<String> notSaved,
      Consumer<WorkspaceEditApplier.Outcome> done) {
    if (site.isDemo()) {
      refused.accept("A recorded site's files are not changed.");
      return;
    }
    var from = Path.of(finding.file());
    if (!saveUnsaved) {
      var unsaved = unsavedBeforeMove(List.of(from, to));
      if (unsaved != null) {
        refused.accept(unsaved);
        return;
      }
    }
    if (create && indexOf(to) >= 0) {
      refused.accept(to + " is already open. Choose another name.");
      return;
    }
    // Open tabs are read here, on the event thread, with their versions. A file that is not open
    // is read on another thread, and the edit replaces it only if it still holds that text.
    var fromOpen = openMoveText(from);
    var toOpen = create ? Optional.<EditBuffer>empty() : openMoveText(to);
    Thread.ofVirtual()
        .name("studio-move-block")
        .start(() -> {
          var fromText = fromOpen.isPresent() ? fromOpen.get() : diskMoveText(from);
          var toText = moveDestination(to, create, toOpen);
          SwingUtilities.invokeLater(() -> {
            if (fromText == null || toText == null) {
              refused.accept(
                  fromText != null && create
                      ? to + " already exists. Choose another name."
                      : "Studio couldn't read " + (fromText == null ? from : to) + ".");
              return;
            }
            // Checked again now that the text is in hand: the engine may have checked an
            // edit meanwhile, and the finding's line must be read in this text.
            var reason =
                BlockMove.refusal(
                    stale.getAsBoolean(), lsp.diagnostics(), finding, fromText.text());
            if (reason != null) {
              refused.accept(reason);
              return;
            }
            var block = BlockMove.at(fromText.text(), finding.line(), BlockMove.blockType(finding));
            applyWorkspaceEdit(
                BlockMove.edit(
                    new BlockMove.Source(
                        site.root().resolve(from).toUri().toString(),
                        fromText.version(),
                        fromText.text()),
                    block,
                    new BlockMove.Source(
                        site.root().resolve(to).toUri().toString(),
                        toText.version(),
                        toText.text(),
                        create)),
                "Move block to " + to,
                outcome -> saveMoved(outcome, List.of(from, to), notSaved, done));
          });
        });
  }

  /// A new destination must still be absent when the move reads its inputs off the event thread.
  private EditBuffer moveDestination(Path file, boolean create, Optional<EditBuffer> open) {
    if (!create) return open.orElseGet(() -> diskMoveText(file));
    return Files.exists(site.root().resolve(file), LinkOption.NOFOLLOW_LINKS)
        ? null
        : new EditBuffer("", null);
  }

  /// What the Move block dialog says when any of `files` has unsaved edits, or null when none has.
  /// The move saves the files it changes, so those edits are saved with it.
  String unsavedBeforeMove(List<Path> files) {
    var unsaved = new java.util.ArrayList<String>();
    for (var file : files) {
      int index = indexOf(file);
      var shown = file.toString().replace('\\', '/');
      if (index >= 0 && dirty(openTabs.get(index)) && !unsaved.contains(shown)) unsaved.add(shown);
    }
    return unsavedNote(unsaved);
  }

  static String unsavedNote(List<String> files) {
    if (files.isEmpty()) return null;
    return String.join(" and ", files)
        + (files.size() == 1 ? " has" : " have")
        + " unsaved edits. Moving the block saves both files, so those edits are saved too.";
  }

  /// Saves the open tabs a move changed, then reports the move. A move changes two files, and one
  /// left unsaved holds the block on disk in both or in neither, which is what the engine reads
  /// outside Studio. Undo puts both back in their tabs, as one step.
  void saveMoved(
      WorkspaceEditApplier.Outcome outcome,
      List<Path> files,
      Consumer<String> notSaved,
      Consumer<WorkspaceEditApplier.Outcome> done) {
    if (outcome instanceof WorkspaceEditApplier.Refused) {
      done.accept(outcome);
      return;
    }
    Predicate<Tab> unsaved = tab -> files.contains(tab.editor.file()) && dirty(tab);
    if (operations.formatLocked() || busy || disposed) {
      // The dialog said both files are saved. Whatever stops the save, it says so instead.
      if (openTabs.stream().anyMatch(unsaved))
        notSaved.accept(
            "The block was moved, but Studio couldn't save the files yet. Save them to keep the"
                + " move on disk.");
      done.accept(outcome);
      return;
    }
    // The move is the latest step: it was remembered as it was applied, just before this.
    var step = designHistory.latest(false);
    saveNext(
        0,
        unsaved,
        saved -> {
          if (saved.error() != null || saved.result() == StudioDocument.SaveResult.CONFLICT)
            notSaved.accept(movedNotSaved(saved));
          else if (step != null) designHistory.savedWith(step);
          done.accept(outcome);
        });
  }

  /// What the move's dialog and status line say when a file it changed couldn't be saved.
  static String movedNotSaved(SaveOutcome saved) {
    var file = saved.path() == null ? "a file it changed" : saved.path().toString();
    var why =
        saved.result() == StudioDocument.SaveResult.CONFLICT
            ? " because it changed on disk"
            : saved.error() != null && saved.error().getMessage() != null
                ? ": " + saved.error().getMessage()
                : "";
    return "The block was moved, but Studio couldn't save "
        + file
        + why
        + ". Its tab holds the move. Save it to keep the move on disk.";
  }

  /// Only a versioned tab can supply an open-buffer edit; other files use the disk baseline.
  private Optional<EditBuffer> openMoveText(Path file) {
    var open = openBuffer(file).orElse(null);
    if (open == null) return Optional.empty();
    var version = open.version();
    return Optional.ofNullable(
        version.isEmpty() ? null : new EditBuffer(open.text(), version.getAsLong()));
  }

  private EditBuffer diskMoveText(Path file) {
    try {
      return new EditBuffer(
          Files.readString(site.root().resolve(file), java.nio.charset.StandardCharsets.UTF_8),
          null);
    } catch (IOException | RuntimeException unreadable) {
      return null;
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
  private final class TabBuffer implements WorkspaceEditApplier.RemovableBuffer {
    private final Tab tab;
    private final DrawingEdit group;

    TabBuffer(Tab tab, DrawingEdit group) {
      this.group = group;
      this.tab = tab;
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
      var document = onEventThread(() -> openTabs.contains(tab) ? tab.document : null);
      if (document == null) return WorkspaceEditApplier.DiskCheck.SAME;
      StudioDocument.ReloadSnapshot disk;
      try {
        disk = document.readReload();
      } catch (IOException | RuntimeException unreadable) {
        // A file that cannot be read is no newer text to lose; saving reports what became of it.
        return WorkspaceEditApplier.DiskCheck.SAME;
      }
      return onEventThread(() ->
          tab.document == document ? settleDisk(tab, disk) : WorkspaceEditApplier.DiskCheck.SAME);
    }

    @Override
    public boolean replace(String expected, String text) {
      return replace(expected, text, null);
    }

    @Override
    public boolean replace(String expected, String text, List<TextPatch.Change> patch) {
      return onEventThread(() -> {
        var area = tab.editor.area();
        if (!openTabs.contains(tab) || !editable() || !area.getText().equals(expected))
          return false;
        if (group == drawingEdit && group != null) group.hold(tab);
        boolean showChange = patch != null && !designHistory.replaying();
        var caret = (DefaultCaret) area.getCaret();
        int caretPolicy = caret.getUpdatePolicy();
        if (showChange) caret.setUpdatePolicy(DefaultCaret.NEVER_UPDATE);
        replacingWorkspaceText = true;
        try {
          tab.editor.withoutHistory(() -> {
            if (patch == null) replaceChangedMiddle(area, expected, text);
            else
              for (var change : patch.reversed())
                area.replaceRange(change.text(), change.start(), change.end());
          });
        } finally {
          replacingWorkspaceText = false;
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
        navigating = true;
        try {
          openTabs.remove(index);
          tabs.removeTabAt(index);
          removedTabs.add(tab);
        } finally {
          navigating = false;
        }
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
        openTabs.add(tab);
        var path = fileName(tab.editor.file());
        tabs.addTab(path, null, tab, path);
        tabs.setTabComponentAt(openTabs.size() - 1, tab.title);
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

  private record LanguagePosition(int line, int column) {}

  private record LanguageRange(LanguagePosition start, LanguagePosition end) {
    boolean fits(String text) {
      int first = offset(text, start), last = offset(text, end);
      return first >= 0 && last >= first;
    }
  }

  private record LanguageLocation(Path file, LanguageRange range) {
    String label() {
      var start = range.start();
      return file + ":" + (start.line() + 1) + ":" + (start.column() + 1);
    }
  }

  private static LanguageRange languageRange(Object value) {
    if (!(value instanceof Map<?, ?> range)) return null;
    var start = languagePosition(range.get("start"));
    var end = languagePosition(range.get("end"));
    return start == null || end == null ? null : new LanguageRange(start, end);
  }

  private static LanguagePosition languagePosition(Object value) {
    if (!(value instanceof Map<?, ?> map)) return null;
    int line = exactCoordinate(map.get("line"));
    int column = exactCoordinate(map.get("character"));
    return line < 0 || column < 0 ? null : new LanguagePosition(line, column);
  }

  private static int exactCoordinate(Object value) {
    if (!(value instanceof Number number)) return -1;
    try {
      int result = new java.math.BigDecimal(number.toString()).intValueExact();
      return result >= 0 && result < Integer.MAX_VALUE ? result : -1;
    } catch (NumberFormatException | ArithmeticException error) {
      return -1;
    }
  }

  private static int offset(String text, LanguagePosition position) {
    int start = 0;
    for (int i = 0; i < position.line(); i++) {
      int next = text.indexOf('\n', start);
      if (next < 0) return -1;
      start = next + 1;
    }
    int end = text.indexOf('\n', start);
    if (end < 0) end = text.length();
    if (end > start && text.charAt(end - 1) == '\r') end--;
    if (position.column() > end - start) return -1;
    int result = start + position.column();
    if (result > start
        && result < end
        && Character.isHighSurrogate(text.charAt(result - 1))
        && Character.isLowSurrogate(text.charAt(result))) return -1;
    return result;
  }

  String elementRenameUnavailableReason() {
    if (disposed || isBusy() || drawingEdit != null || operations.pending())
      return "Wait for the current design edit to finish.";
    if (hasUnsavedDesignFiles()) return "Save all design files before renaming an element.";
    return null;
  }

  record RenameUndo(
      ElementRename edit,
      Path file,
      String oldName,
      String newName,
      BiConsumer<String, Path> select) {}

  void renameElement(
      LanguageServer.Element element,
      String name,
      BiConsumer<String, Path> select,
      Consumer<WorkspaceEditApplier.Refused> done) {
    var problem = ElementRename.nameProblem(element.name(), name, lsp.elements());
    if (problem == null) problem = elementRenameUnavailableReason();
    if (problem != null) {
      done.accept(new WorkspaceEditApplier.Refused(problem));
      return;
    }
    var file = Path.of(element.path());
    if (indexOf(file) < 0) {
      openLocation(
          new Location(file, element.first() + 1, element.firstCharacter() + 1),
          true,
          () -> {},
          text -> true,
          result -> {
            if (result == DiagnosticNavigation.OPENED)
              operations.whenIdle(() -> renameElement(element, name, select, done));
            else
              done.accept(
                  new WorkspaceEditApplier.Refused(
                      "Studio couldn't open " + file + " to rename " + element.name() + "."));
          });
      return;
    }
    var connection = lsp.connectionGeneration();
    var revision = lsp.designCheckRevision();
    var saved = new HashMap<Path, String>();
    for (var tab : openTabs) saved.put(tab.editor.file(), tab.savedText);
    writeElementRename(
        () -> {
          var edit = ElementRename.prepare(site.root(), lsp, element, name, saved);
          if (connection != lsp.connectionGeneration() || revision != lsp.designCheckRevision())
            throw new ElementRename.Refusal(
                "The design changed while Studio looked for references. Submit Rename again.");
          return new RenameUndo(edit, file, element.name(), name, select);
        },
        true,
        true,
        null,
        done);
  }

  private void replayElementRename(
      RenameUndo undo, boolean redo, DesignHistory.Discard discard, Consumer<String> done) {
    if (disposed || isBusy() || drawingEdit != null || operations.pending()) {
      done.accept("Wait for the current design edit to finish.");
      return;
    }
    for (var tab : openTabs) {
      var file = tab.editor.file();
      if (!undo.edit().files().contains(file)) continue;
      if (!undo.edit().expected(file, redo).equals(tab.editor.area().getText()) || dirty(tab)) {
        done.accept(
            "Studio can't "
                + (redo ? "redo" : "undo")
                + " Rename "
                + undo.oldName()
                + " because "
                + file
                + " has changed. Your changes are kept.");
        return;
      }
    }
    writeElementRename(
        () -> undo,
        false,
        redo,
        discard,
        problem -> done.accept(problem == null ? null : problem.message()));
  }

  @FunctionalInterface
  private interface PrepareRename {
    RenameUndo get() throws IOException;
  }

  private void writeElementRename(
      PrepareRename prepare,
      boolean initial,
      boolean forward,
      DesignHistory.Discard discard,
      Consumer<WorkspaceEditApplier.Refused> done) {
    busy = true;
    formatEditing(false);
    stateChanged.run();
    dispatchIo(deliver -> {
      RenameUndo undo = null;
      Map<Path, StudioDocument> documents = Map.of();
      WorkspaceEditApplier.Refused failure = null;
      try {
        undo = prepare.get();
        documents = undo.edit().apply(forward, discard);
      } catch (IOException | RuntimeException e) {
        if (!initial) {
          failure =
              new WorkspaceEditApplier.Refused(
                  e instanceof IOException
                      ? e.getMessage()
                      : "The rename could not be completed. Check the design and try again.");
        } else {
          boolean known = e instanceof ElementRename.Refusal;
          var detail = new java.io.StringWriter();
          if (!known || e.getCause() != null) e.printStackTrace(new java.io.PrintWriter(detail));
          failure =
              new WorkspaceEditApplier.Refused(
                  known ? e.getMessage() : "Studio couldn't rename the element.",
                  detail.getBuffer().isEmpty() ? null : detail.toString(),
                  e instanceof ElementRename.Refusal refusal ? refusal.command() : null);
        }
      }
      var edit = undo;
      var saved = documents;
      var problem = failure;
      deliver.accept(
          SwingUtilities::invokeLater,
          () -> {
            if (disposed) return;
            try {
              if (problem == null) {
                publishElementRename(edit, saved, initial, forward);
                if (initial)
                  rememberHistory(
                      "Rename " + edit.oldName(),
                      edit.edit().files(),
                      (redo, confirmed, result) ->
                          replayElementRename(edit, redo, confirmed, result),
                      () -> {},
                      edit.edit()::checkDiscard);
              }
            } finally {
              busy = false;
              formatEditing(true);
              stateChanged.run();
              done.accept(problem);
            }
          });
    });
  }

  private void publishElementRename(
      RenameUndo undo, Map<Path, StudioDocument> documents, boolean initial, boolean forward) {
    for (var tab : openTabs) {
      var file = tab.editor.file();
      var document = documents.get(file);
      if (document == null) continue;
      tab.document = document;
      tab.savedText = document.text();
      var editor = tab.editor;
      editor.withoutHistory(() ->
          replaceChangedMiddle(editor.area(), undo.edit().expected(file, forward), tab.savedText));
      refreshTab(tab);
      lsp.saveDocument(file, tab.savedText);
    }
    if (initial) selectPath(undo.file());
    undo.select().accept(forward ? undo.newName() : undo.oldName(), undo.file());
    lsp.watchedFilesChanged();
    siteWritten.run();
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

  /// Brings the open tabs in line with files a restore put back or removed: a tab of a file that
  /// was written is loaded again from disk, and the edits in it are dropped, since the caller has
  /// asked for that; a tab of a file that was deleted is closed. Other tabs are left as they are.
  /// `done` runs on the UI thread with a line for each tab that could not be loaded again, which is
  /// empty when all were.
  void syncAfterRestore(
      java.util.Collection<Path> written,
      java.util.Collection<Path> deleted,
      Consumer<List<String>> done) {
    syncAfterRestore(written, deleted, false, done);
  }

  private void syncAfterRestore(
      java.util.Collection<Path> written,
      java.util.Collection<Path> deleted,
      boolean keepHistory,
      Consumer<List<String>> done) {
    if (disposed) {
      done.accept(List.of());
      return;
    }
    if (!written.isEmpty() || !deleted.isEmpty()) siteWritten.run();
    for (var tab : List.copyOf(openTabs)) if (deleted.contains(tab.editor.file())) removeTab(tab);
    var targets = openTabs.stream().filter(tab -> written.contains(tab.editor.file())).toList();
    if (targets.isEmpty()) {
      done.accept(List.of());
      return;
    }
    dispatchIo(deliver -> {
      var staged = new java.util.LinkedHashMap<Tab, StudioDocument.ReloadSnapshot>();
      var failures = new ArrayList<String>();
      for (var tab : targets) {
        try {
          staged.put(tab, tab.document.readReload());
        } catch (IOException e) {
          failures.add(tab.editor.file() + ": " + e.getMessage());
        }
      }
      deliver.accept(
          SwingUtilities::invokeLater,
          () -> {
            if (disposed) return;
            for (var entry : staged.entrySet()) {
              var tab = entry.getKey();
              if (!openTabs.contains(tab)) continue;
              String prior = tab.editor.area().getText();
              tab.document.publishReload(entry.getValue());
              tab.savedText = tab.document.text();
              tab.editor.withoutHistory(
                  () -> replaceChangedMiddle(tab.editor.area(), prior, tab.savedText));
              if (!keepHistory) {
                tab.editor.area().discardAllEdits();
                designHistory.attach(tab.editor);
              }
              refreshTab(tab);
            }
            stateChanged.run();
            done.accept(List.copyOf(failures));
          });
    });
  }

  void replayCheckpoint(
      org.assemblyengine.studio.proposal.Proposal proposal,
      org.assemblyengine.studio.proposal.Proposal.Acceptance decision,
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
    busy = true;
    formatEditing(false);
    dispatchIo(deliver -> {
      org.assemblyengine.studio.checkpoint.CheckpointStore.Restoration restored = null;
      String failure = null;
      try {
        restored = proposal.replayAcceptance(decision, redo, discard);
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
            if (problem != null) {
              finishCheckpointReplay();
              done.accept(problem);
              return;
            }
            syncAfterRestore(
                result.written().stream().map(Path::of).toList(),
                result.deleted().stream().map(Path::of).toList(),
                true,
                failures -> {
                  finishCheckpointReplay();
                  lsp.watchedFilesChanged();
                  if (!failures.isEmpty())
                    reportHistory(
                        "The files were restored, but Studio could not reload "
                            + String.join("; ", failures));
                  done.accept(null);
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
        .map(
            tab -> new CloseSnapshot(tab.editor.file(), tab.editor.area().getText(), tab.savedText))
        .toList();
  }

  boolean currentDirty() {
    return current() != null && dirty(current());
  }

  String currentText() {
    return current() == null ? null : current().editor.area().getText();
  }

  long selectionGeneration() {
    return navigationGeneration;
  }

  static final String SOLVE_ADMISSION_WAIT = "Waiting for the design check to finish.";

  long designEditGeneration() {
    return designEditGeneration;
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
    dispatchIo(deliver -> {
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
              done.accept(offers, failed);
            } finally {
              release.run();
            }
            if (failed == null) siteWritten.run();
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

  boolean isBusy() {
    return operations.formatLocked() || busy || !loading.isEmpty();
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
    return openTabs.stream()
        .filter(tab -> tab.editor.isDesignFile())
        .map(tab ->
            new FormatTab(
                tab,
                tab.editGeneration,
                tab.editor.area().getText(),
                tab.savedText,
                tab.document.adoptionBaseline()))
        .toList();
  }

  static FormatRead formatRead(FormatTab snapshot) {
    try {
      return new FormatRead(snapshot, snapshot.tab().document.readReload(), null);
    } catch (IOException | RuntimeException e) {
      return new FormatRead(snapshot, null, e.toString());
    }
  }

  String formatAdopt(FormatRead read) {
    var snapshot = read.original();
    var tab = snapshot.tab();
    if (read.error() != null) return "Could not read " + tab.editor.file() + ": " + read.error();
    if (disposed
        || disposeRequested
        || !openTabs.contains(tab)
        || tab.editGeneration != snapshot.generation()
        || !tab.editor.area().getText().equals(snapshot.text())
        || !tab.savedText.equals(snapshot.savedText())
        || !snapshot.text().equals(snapshot.savedText()))
      return "Studio did not reload "
          + tab.editor.file()
          + " because its editor changed or closed.";
    if (!tab.document.adoptReload(snapshot.baseline(), read.staged()))
      return "Studio did not reload "
          + tab.editor.file()
          + " because the editor's saved version changed.";
    showReloaded(tab);
    return "Reloaded " + tab.editor.file() + ".";
  }

  /// Puts the document's newly read text in the tab's editor, keeping the caret where it was.
  private void showReloaded(Tab tab) {
    tab.savedText = tab.document.text();
    tab.diskChanged = null;
    tab.keptOver = null;
    var area = tab.editor.area();
    String previous = area.getText();
    if (!previous.equals(tab.savedText)) {
      int dot = area.getCaret().getDot();
      int mark = area.getCaret().getMark();
      // A reload is no navigation: the caret crossing the top of the file while the text is
      // replaced would select the element there, refill the Inspector and move the split.
      replacingWorkspaceText = true;
      try {
        replaceChangedMiddle(area, previous, tab.savedText);
        area.setCaretPosition(Math.min(mark, area.getDocument().getLength()));
        area.moveCaretPosition(Math.min(dot, area.getDocument().getLength()));
      } finally {
        replacingWorkspaceText = false;
      }
    }
    refreshTab(tab);
  }

  /// Let the language service check the proposed bytes, not the pre-turn open buffer. Keep
  /// intervening edits and tell the reviewer when an open overlay is not the file on disk.
  void adoptProposed(
      List<org.assemblyengine.studio.proposal.Review.FileDiff> files, Runnable done) {
    var byPath = new java.util.HashMap<Path, org.assemblyengine.studio.proposal.Review.FileDiff>();
    for (var f : files) byPath.put(Path.of(f.path()), f);
    var changed = new ArrayList<FormatTab>();
    for (var tab : List.copyOf(openTabs)) {
      var f = byPath.get(tab.editor.file());
      if (f == null) continue;
      if (dirty(tab)) {
        // Review compares the agent's file with these edits, so the editor takes the change as
        // known rather than reporting it again.
        if (f.text() && f.after() != null) {
          tab.keptOver = f.after();
          if (f.after().equals(tab.diskChanged)) showDiskChange(tab, null);
        }
        continue;
      }
      if (f.kind() == org.assemblyengine.studio.checkpoint.FileChange.Kind.DELETED) {
        removeTab(tab);
        continue;
      }
      if (f.text() && !java.util.Objects.equals(tab.savedText, f.after()))
        changed.add(
            new FormatTab(
                tab,
                tab.editGeneration,
                tab.editor.area().getText(),
                tab.savedText,
                tab.document.adoptionBaseline()));
    }
    if (changed.isEmpty()) {
      done.run();
      return;
    }
    dispatchIo(deliver -> {
      var staged = changed.stream().map(EditorPanel::formatRead).toList();
      deliver.accept(
          SwingUtilities::invokeLater,
          () -> {
            if (disposed) return;
            for (var item : staged) formatAdopt(item);
            done.run();
          });
    });
  }

  /// Brings every tab in line with its file after a change on disk or when the window comes to the
  /// front. A tab without edits loads the file again, so the editor shows what the engine checks:
  /// an open file's text, not the disk, is what the engine compiles. A tab with edits keeps them
  /// and says over the editor that its file changed. While a save, a reload or a format owns the
  /// buffers this does nothing, since each of those reconciles with the disk itself and a save is
  /// followed by another disk change.
  void followDisk() {
    if (disposed || disposeRequested || busy || operations.formatLocked() || openTabs.isEmpty())
      return;
    var open = List.copyOf(openTabs);
    var documents = open.stream().map(tab -> tab.document).toList();
    // A read, so Undo and Redo do not wait for it. The one IO thread runs any write after this
    // read, and the write's result comes back after the read's, so the read never sees a step's
    // write half done or settles over a step that finished after it. Checkpoint and rename steps
    // also hold busy from before they write until they are published, and this read's result is
    // dropped while busy, so it cannot settle a tab over one of those either.
    dispatchIo(
        true,
        deliver -> {
          var reads = new ArrayList<StudioDocument.ReloadSnapshot>(documents.size());
          for (var document : documents) {
            try {
              reads.add(document.readReload());
            } catch (IOException | RuntimeException unreadable) {
              // A file that cannot be read now, such as one being deleted, keeps its tab as it
              // is; a later change or a restore settles it.
              reads.add(null);
            }
          }
          deliver.accept(
              SwingUtilities::invokeLater,
              () -> {
                if (disposed || busy || operations.formatLocked()) return;
                boolean reloaded = false;
                for (int index = 0; index < open.size(); index++) {
                  var tab = open.get(index);
                  var disk = reads.get(index);
                  if (disk == null || tab.document != documents.get(index)) continue;
                  reloaded |= settleDisk(tab, disk) == WorkspaceEditApplier.DiskCheck.RELOADED;
                }
                if (reloaded) stateChanged.run();
              });
        });
  }

  /// Decides what a read of a tab's file means, on the UI thread: nothing when the file holds what
  /// the tab was loaded from or saved; a reload when the tab has no edits; otherwise the banner,
  /// unless the builder kept their version of this very text or Review reports it.
  private WorkspaceEditApplier.DiskCheck settleDisk(Tab tab, StudioDocument.ReloadSnapshot disk) {
    if (disposed || !openTabs.contains(tab)) return WorkspaceEditApplier.DiskCheck.SAME;
    if (tab.document.holds(disk)) {
      showDiskChange(tab, null);
      return WorkspaceEditApplier.DiskCheck.SAME;
    }
    if (!dirty(tab)) {
      tab.document.publishReload(disk);
      showReloaded(tab);
      externalReload.accept(tab.editor.file(), disk.text());
      return WorkspaceEditApplier.DiskCheck.RELOADED;
    }
    if (diskOwnedElsewhere.getAsBoolean()) tab.keptOver = disk.text();
    if (disk.text().equals(tab.keptOver)) {
      showDiskChange(tab, null);
      return WorkspaceEditApplier.DiskCheck.SAME;
    }
    showDiskChange(tab, disk.text());
    return WorkspaceEditApplier.DiskCheck.CHANGED;
  }

  private void showDiskChange(Tab tab, String disk) {
    if (java.util.Objects.equals(tab.diskChanged, disk)) return;
    tab.diskChanged = disk;
    refreshTab(tab);
    stateChanged.run();
  }

  /// Whether the selected tab has edits and its file changed on disk since, which its banner says.
  boolean currentChangedOnDisk() {
    var tab = current();
    return tab != null && tab.diskChanged != null;
  }

  /// Keeps the selected tab's edits over the file's new text. Saving still asks before replacing
  /// the file, and a later change on disk shows the banner again.
  void keepCurrentVersion() {
    var tab = current();
    if (tab == null || tab.diskChanged == null) return;
    tab.keptOver = tab.diskChanged;
    showDiskChange(tab, null);
  }

  private JComponent diskBanner(Tab tab) {
    var reload = diskBannerAction(RELOAD_FROM_DISK);
    var keep = diskBannerAction(KEEP_MY_VERSION);
    var banner =
        new Banner(
            Banner.Kind.WARN,
            fileName(tab.editor.file()) + " changed on disk.",
            "Your edits are still open.",
            null,
            null,
            reload,
            keep);
    banner.setName("editorDiskChanged");
    return banner;
  }

  private javax.swing.JButton diskBannerAction(String id) {
    var button = Buttons.secondary(Actions.get(id).name(), Buttons.Height.COMPACT);
    button.putClientProperty("studio.actionId", id);
    button.addActionListener(event -> {
      if (actionContext != null) MenuBars.dispatch(actionContext, id);
    });
    return button;
  }

  static final String RELOAD_FROM_DISK = "file.reload-from-disk";
  static final String KEEP_MY_VERSION = "file.keep-my-version";

  private static String fileName(Path file) {
    return file.toString().replace('\\', '/');
  }

  private boolean dirty(Tab tab) {
    return tab.dirty();
  }

  void open(Path file) {
    open(file, 1, 1);
  }

  void openForDrawing(Path file, Runnable completed) {
    if (operations.formatLocked() || busy || disposed || loading.contains(file)) return;
    rememberCurrentPosition(current());
    navigationGeneration++;
    openLocation(new Location(file, 1, 1), true, completed);
  }

  void open(Path file, int line, int column) {
    if (operations.formatLocked() || busy || disposed || loading.contains(file)) return;
    rememberCurrentPosition(current());
    navigationGeneration++;
    openLocation(new Location(file, line, column), true, () -> {});
  }

  /// Runs `navigation`, whose opens show their place while focus stays where the builder is, as a
  /// Site tree row does when it is clicked or reached with the arrow keys.
  void withoutFocus(Runnable navigation) {
    firstQuiet = navigationGeneration + 1;
    lastQuiet = Long.MAX_VALUE;
    try {
      navigation.run();
    } finally {
      lastQuiet = navigationGeneration;
    }
  }

  private boolean takesFocus(long generation) {
    return generation < firstQuiet || generation > lastQuiet;
  }

  private void pauseForSourceNavigation(long generation) {
    if (comparing() && takesFocus(generation)) pauseComparison.run();
  }

  enum DiagnosticNavigation {
    OPENED,
    INVALID,
    UNAVAILABLE
  }

  void openDiagnostic(DiagnosticLocation target, Consumer<DiagnosticNavigation> completed) {
    if (operations.formatLocked() || busy || disposed || loading.contains(target.file())) {
      completed.accept(DiagnosticNavigation.UNAVAILABLE);
      return;
    }
    navigationGeneration++;
    openLocation(
        new Location(target.file(), target.line(), target.column()),
        true,
        () -> {},
        target::fits,
        completed);
  }

  private void openLocation(Location destination, boolean record, Runnable completed) {
    openLocation(destination, record, completed, null, ignored -> {});
  }

  /// The text validation and result callback travel together for finding and LSP navigation.
  private record LocationRequest(
      Location destination,
      boolean recordHistory,
      Runnable completed,
      Predicate<String> diagnostic,
      Consumer<DiagnosticNavigation> diagnosticDone) {}

  private void openLocation(
      Location destination,
      boolean record,
      Runnable completed,
      Predicate<String> diagnostic,
      Consumer<DiagnosticNavigation> diagnosticDone) {
    var request = new LocationRequest(destination, record, completed, diagnostic, diagnosticDone);
    Path file = destination.file();
    int at = indexOf(file);
    if (at >= 0) {
      openExistingLocation(at, request);
      return;
    }
    if (operations.formatLocked() || busy || disposed || !loading.add(file)) return;
    long generation = navigationGeneration;
    stateChanged.run();
    dispatchIo(deliver -> {
      StudioDocument document = null;
      IOException failure = null;
      try {
        document = StudioDocument.openInSite(site.root(), file);
      } catch (IOException e) {
        failure = e;
      } catch (UncheckedIOException e) {
        failure = e.getCause();
      }
      var loaded = document;
      var error = failure;
      deliver.accept(
          diagnostic != null ? diagnosticDelivery : SwingUtilities::invokeLater,
          () -> deliverLocation(request, generation, loaded, error));
    });
  }

  /// The tab change reports the caret, so it must see the destination before selection changes.
  private void openExistingLocation(int index, LocationRequest request) {
    var diagnostic = request.diagnostic();
    if (diagnostic != null && !diagnostic.test(openTabs.get(index).editor.area().getText())) {
      request.diagnosticDone().accept(DiagnosticNavigation.INVALID);
      return;
    }
    if (diagnostic != null) rememberCurrentPosition(current());
    pauseForSourceNavigation(navigationGeneration);
    navigating = true;
    try {
      var area = openTabs.get(index).editor.area();
      var destination = request.destination();
      positionCaret(area, destination.line(), destination.column());
      tabs.setSelectedIndex(index);
      if (takesFocus(navigationGeneration)) FocusReturn.request(area);
    } finally {
      navigating = false;
    }
    if (request.recordHistory()) recordLocation(location(current()));
    completeLocation(request);
    stateChanged.run();
  }

  /// A superseded plain open can finish in the background, but a jump cannot move the caret.
  private void deliverLocation(
      LocationRequest request, long generation, StudioDocument loaded, IOException error) {
    if (disposed) return;
    var destination = request.destination();
    Path file = destination.file();
    loading.remove(file);
    boolean superseded = generation != navigationGeneration;
    var diagnostic = request.diagnostic();
    if (superseded && (!request.recordHistory() || diagnostic != null)) {
      stateChanged.run();
      return;
    }
    if (error != null && diagnostic != null) {
      request.diagnosticDone().accept(DiagnosticNavigation.UNAVAILABLE);
    } else if (error != null) {
      showEditorProblem(
          this,
          "Open file",
          "Studio couldn't open " + file + ".",
          openFailureReason(error),
          error.toString(),
          "file.open-design",
          () -> openLocation(destination, request.recordHistory(), request.completed()));
    } else if (diagnostic != null && !diagnostic.test(loaded.text())) {
      request.diagnosticDone().accept(DiagnosticNavigation.INVALID);
    } else {
      if (diagnostic != null) rememberCurrentPosition(current());
      if (!superseded) pauseForSourceNavigation(generation);
      var tab = createLocationTab(destination, loaded, superseded);
      mountLocationTab(file, tab, generation, superseded);
      if (request.recordHistory() && !superseded) recordLocation(location(current()));
      completeLocation(request);
    }
    stateChanged.run();
  }

  private static void completeLocation(LocationRequest request) {
    request.completed().run();
    if (request.diagnostic() != null) request.diagnosticDone().accept(DiagnosticNavigation.OPENED);
  }

  /// Registers the server buffer before attaching listeners that forward edits or caret changes.
  private Tab createLocationTab(Location destination, StudioDocument loaded, boolean superseded) {
    Path file = destination.file();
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
    if (!superseded) positionCaret(tab.editor.area(), destination.line(), destination.column());
    if (design) {
      lsp.openDocument(file, loaded.text());
      tab.editor.setAutomaticCompletion(site.isDemo());
    }
    installActionBindings(tab.editor);
    observeLocationTab(tab, design);
    return tab;
  }

  /// Caret movement or a design edit invalidates a pending language-server jump.
  private void observeLocationTab(Tab tab, boolean design) {
    tab.editor
        .area()
        .addCaretListener(e -> {
          tab.caretGeneration++;
          if (current() != tab) return;
          if (languageNavigationPending && !navigating) {
            languageNavigationPending = false;
            navigationGeneration++;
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
                tab.editGeneration++;
                refreshTab(tab);
                if (design) {
                  designEditGeneration++;
                  if (languageNavigationPending) {
                    languageNavigationPending = false;
                    navigationGeneration++;
                  }
                  lsp.changeDocument(tab.editor.file(), tab.bufferText());
                }
                stateChanged.run();
              }
            });
  }

  /// Keeps the tab model and Swing tabs in lockstep before exposing the new selection.
  private void mountLocationTab(Path file, Tab tab, long generation, boolean superseded) {
    navigating = true;
    try {
      openTabs.add(tab);
      var path = fileName(file);
      tabs.addTab(path, null, tab, path);
      tabs.setTabComponentAt(openTabs.size() - 1, tab.title);
      if (!superseded) tabs.setSelectedIndex(openTabs.size() - 1);
      refreshTab(tab);
      if (!superseded && takesFocus(generation)) FocusReturn.request(tab.editor.area());
    } finally {
      navigating = false;
    }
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
    return !disposed && !isBusy() && current() != null && historyIndex > 0;
  }

  boolean canGoForward() {
    return !disposed && !isBusy() && current() != null && historyIndex + 1 < history.size();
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
    int target = historyIndex + direction;
    navigationGeneration++;
    openLocation(history.get(target), false, () -> historyIndex = target);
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

  private void rememberCurrentPosition(Tab tab) {
    Location location = location(tab);
    if (location != null
        && historyIndex >= 0
        && history.get(historyIndex).file().equals(location.file())) {
      history.set(historyIndex, location);
    }
  }

  private void recordLocation(Location location) {
    if (location == null || (historyIndex >= 0 && history.get(historyIndex).equals(location)))
      return;
    history.subList(historyIndex + 1, history.size()).clear();
    history.add(location);
    if (history.size() > 100) history.remove(0);
    historyIndex = history.size() - 1;
    stateChanged.run();
  }

  void saveCurrent(Consumer<SaveOutcome> done) {
    save(current(), false, done);
  }

  void overwriteCurrent(Consumer<SaveOutcome> done) {
    save(current(), true, done);
  }

  private void save(Tab tab, boolean overwrite, Consumer<SaveOutcome> done) {
    if (tab == null || operations.formatLocked() || busy || disposed) return;
    String snapshot = tab.editor.area().getText();
    tab.document.setText(snapshot);
    busy = true;
    tab.title.saving(true);
    stateChanged.run();
    dispatchIo(deliver -> {
      StudioDocument.SaveResult result = null;
      IOException failure = null;
      try {
        if (overwrite) {
          tab.document.overwrite();
          result = StudioDocument.SaveResult.SAVED;
        } else {
          result = tab.document.save();
        }
      } catch (IOException e) {
        failure = e;
      }
      var outcome =
          new SaveOutcome(tab.editor.file(), result, failure, snapshot, SaveCompletion.COMPLETE);
      deliver.accept(
          saveDelivery,
          () -> {
            if (disposed) return;
            busy = false;
            tab.title.saving(false);
            if (outcome.result() == StudioDocument.SaveResult.SAVED) {
              tab.savedText = snapshot;
              tab.diskChanged = null;
              tab.keptOver = null;
              lsp.saveDocument(tab.editor.file(), snapshot);
            }
            tab.document.setText(tab.editor.area().getText());
            refreshTab(tab);
            stateChanged.run();
            done.accept(outcome);
          });
    });
  }

  void saveAll(Consumer<SaveOutcome> done) {
    saveNext(0, this::dirty, done);
  }

  void saveDesignFiles(Consumer<SaveOutcome> done) {
    saveNext(0, this::dirtyDesign, done);
  }

  private void saveNext(int index, Predicate<Tab> needsSave, Consumer<SaveOutcome> done) {
    int next = index;
    while (next < openTabs.size() && !needsSave.test(openTabs.get(next))) next++;
    if (next == openTabs.size()) {
      boolean newerEdits = openTabs.stream().anyMatch(needsSave);
      done.accept(
          new SaveOutcome(
              null,
              newerEdits ? null : StudioDocument.SaveResult.SAVED,
              null,
              null,
              newerEdits ? SaveCompletion.NEWER_EDITS : SaveCompletion.COMPLETE));
      return;
    }
    int following = next + 1;
    save(
        openTabs.get(next),
        false,
        outcome -> {
          if (outcome.error() != null || outcome.result() == StudioDocument.SaveResult.CONFLICT)
            done.accept(outcome);
          else saveNext(following, needsSave, done);
        });
  }

  void reloadCurrent(Consumer<SaveOutcome> done) {
    reload(false, done);
  }

  void discardAndReloadCurrent(Consumer<SaveOutcome> done) {
    reload(true, done);
  }

  private void reload(boolean discard, Consumer<SaveOutcome> done) {
    Tab tab = current();
    if (tab == null || operations.formatLocked() || busy || disposed) return;
    if (!discard && dirty(tab)) {
      done.accept(new SaveOutcome(tab.editor.file(), StudioDocument.SaveResult.CONFLICT, null));
      return;
    }
    busy = true;
    long editGeneration = tab.editGeneration;
    long selectionGeneration = navigationGeneration;
    tab.editor.area().setEditable(false);
    stateChanged.run();
    dispatchIo(deliver -> {
      IOException failure = null;
      StudioDocument.ReloadSnapshot replacement = null;
      try {
        replacement = tab.document.readReload();
      } catch (IOException e) {
        failure = e;
      }
      var error = failure;
      var staged = replacement;
      deliver.accept(
          reloadDelivery,
          () -> {
            if (disposed) return;
            busy = false;
            boolean stale =
                tab.editGeneration != editGeneration
                    || navigationGeneration != selectionGeneration
                    || current() != tab;
            finishReload(tab, discard, staged, error, stale, done);
          });
    });
  }

  /// A superseded reload restores the buffer as the document's source of truth.
  private void finishReload(
      Tab tab,
      boolean discard,
      StudioDocument.ReloadSnapshot staged,
      IOException error,
      boolean stale,
      Consumer<SaveOutcome> done) {
    if (error == null && !stale) {
      publishReload(tab, discard, staged);
    } else if (stale) {
      tab.document.setText(tab.editor.area().getText());
    }
    tab.editor.area().setEditable(true);
    refreshTab(tab);
    stateChanged.run();
    var result =
        error != null
            ? null
            : stale ? StudioDocument.SaveResult.CONFLICT : StudioDocument.SaveResult.SAVED;
    done.accept(new SaveOutcome(tab.editor.file(), result, error));
  }

  /// A discarded buffer is one undo step, keeping the earlier history in place.
  private void publishReload(Tab tab, boolean discard, StudioDocument.ReloadSnapshot staged) {
    var kept = discard && dirty(tab) ? ReloadState.of(tab) : null;
    tab.document.publishReload(staged);
    tab.savedText = tab.document.text();
    tab.diskChanged = null;
    tab.keptOver = null;
    if (kept == null) {
      showReloaded(tab);
    } else {
      tab.editor.withoutHistory(
          () -> replaceChangedMiddle(tab.editor.area(), kept.text(), tab.savedText));
      rememberReload(tab, kept, ReloadState.of(tab));
    }
  }

  /// What a tab holds on either side of a reload that dropped its edits.
  private record ReloadState(
      StudioDocument document,
      StudioDocument.AdoptionBaseline state,
      String savedText,
      String text) {
    static ReloadState of(Tab tab) {
      return new ReloadState(
          tab.document,
          tab.document.adoptionBaseline(),
          tab.savedText,
          tab.editor.area().getText());
    }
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
    if (tab.document != from.document()
        || !tab.savedText.equals(from.savedText())
        || !tab.editor.area().getText().equals(from.text()))
      return file + " changed after the reload. Your changes are kept.";
    tab.document.restore(to.state());
    tab.savedText = to.savedText();
    tab.diskChanged = null;
    tab.keptOver = keptOver;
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
      pauseComparison.run();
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
  private void removeTab(Tab tab) {
    int index = openTabs.indexOf(tab);
    if (index < 0) return;
    designHistory.tabClosed(tab.editor.file(), tab.savedText);
    rememberCurrentPosition(current());
    navigating = true;
    try {
      openTabs.remove(index);
      recoveryBuffers.remove(tab.editor.file());
      recoverySnapshots = List.copyOf(recoveryBuffers.values());
      tabs.removeTabAt(index);
    } finally {
      navigating = false;
    }
    var selected = location(current());
    if (selected != null) {
      int previous = historyIndex - 1;
      while (previous >= 0 && !history.get(previous).file().equals(selected.file())) previous--;
      if (previous >= 0) historyIndex = previous;
      else recordLocation(selected);
    }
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
    OPEN_EDITORS.remove(this);
    search.disposeSearch();
    comparisonSearch.disposeSearch();
    io.shutdown();
    openTabs.forEach(tab -> {
      if (tab.editor.isDesignFile()) lsp.closeDocument(tab.editor.file());
      tab.editor.dispose();
    });
    openTabs.clear();
    recoveryBuffers.clear();
    recoverySnapshots = List.of();
    removedTabs.forEach(tab -> tab.editor.dispose());
    designHistory.close();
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
      if (comparisonText != null) comparisonText.requestFocusInWindow();
      else comparisonChat.requestFocusInWindow();
      return;
    }
    var tab = current();
    if (tab != null) {
      tab.editor.area().requestFocusInWindow();
    }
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
    return editor == null ? Optional.empty() : editorElementAt(actionOffset(editor));
  }

  private Optional<LanguageServer.Element> editorElementAt(int offset) {
    var editor = selectedEditor();
    return editor.isDesignFile()
        ? elementAt(editor.file().toString(), actionLine(editor, offset))
        : Optional.empty();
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
    if (comparing()) {
      pauseComparison.run();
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
    return !disposed && !isBusy() && tab != null && tab.editor.area().isEditable();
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
    var match = LINE_AND_COLUMN.matcher(text == null ? "" : text.strip());
    if (!match.matches()) return "Enter a line number, or a line and column such as 12:4.";
    var root = tab.editor.area().getDocument().getDefaultRootElement();
    int lines = root.getElementCount();
    var line = match.group(1);
    if (line.length() > 9 || Integer.parseInt(line) < 1 || Integer.parseInt(line) > lines) {
      return "Line " + line + " is out of range. Enter a number from 1 to " + lines + ".";
    }
    int number = Integer.parseInt(line);
    var element = root.getElement(number - 1);
    // One past the last character is where the caret sits at the end of the line.
    int columns = element.getEndOffset() - element.getStartOffset();
    var typed = match.group(2);
    int column = 1;
    if (typed != null && !typed.isEmpty()) {
      if (typed.length() > 9 || Integer.parseInt(typed) < 1 || Integer.parseInt(typed) > columns) {
        return "Column "
            + typed
            + " is out of range for line "
            + number
            + ". Enter a column from 1 to "
            + columns
            + ".";
      }
      column = Integer.parseInt(typed);
    }
    rememberCurrentPosition(tab);
    caret(number, column);
    recordLocation(location(tab));
    return null;
  }

  /// Puts the caret at a 1-based line and column of the current file, clamped to the text, and
  /// focuses the editor. Does nothing when no file is open.
  void caret(int line, int column) {
    placeCaret(line, column, true);
  }

  /// Restores a place in an open design without turning it into a navigation.
  void restoreOpenElement(Path file, int line, int column) {
    int index = indexOf(file);
    if (disposed || index < 0 || line < 1) return;
    boolean wasNavigating = navigating;
    navigating = true;
    try {
      tabs.setSelectedIndex(index);
      placeCaret(line, column, false);
    } finally {
      navigating = wasNavigating;
    }
  }

  private void placeCaret(int line, int column, boolean focus) {
    var tab = current();
    if (tab == null) return;

    var area = tab.editor.area();
    positionCaret(area, line, column);
    if (focus) area.requestFocusInWindow();
  }

  private static void positionCaret(JTextComponent area, int line, int column) {
    var root = area.getDocument().getDefaultRootElement();
    int clampedLine = Math.max(1, Math.min(line, root.getElementCount()));
    int lineStart = root.getElement(clampedLine - 1).getStartOffset();
    area.setCaretPosition(
        Math.max(
            lineStart,
            Math.min(
                lineStart + Math.max(1, column) - 1,
                Math.min(
                    root.getElement(clampedLine - 1).getEndOffset() - 1,
                    area.getDocument().getLength()))));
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

  /// Sets the listener called with the element under the caret whenever the caret moves, or with
  /// null when the caret is outside every element. A later call replaces the listener.
  void onElementAtCaret(Consumer<String> listener) {
    elementAtCaret = listener;
  }

  /// Puts the caret on the first line of an element's block, opening its file.
  void reveal(String element) {
    lsp.elements().stream()
        .filter(e -> element != null && element.equals(e.name()))
        .findFirst()
        .ifPresent(this::reveal);
  }

  boolean reveal(LanguageServer.Element element) {
    var location = ElementLocation.from(element, site.designFiles());
    location.ifPresent(value -> open(value.file(), value.line(), 1));
    return location.isPresent();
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

  private Tab current() {
    int i = tabs.getSelectedIndex();
    return i < 0 ? null : openTabs.get(i);
  }

  /// Puts the banner for the server's state, and the mark for the file's state, on one tab.
  private void refreshTab(Tab tab) {
    String text = tab.bufferText();
    boolean dirty = tab.dirty();
    var file = tab.editor.file();
    var recovery = recoveryBuffers.get(file);
    if (!dirty) {
      if (recovery != null) {
        recoveryBuffers.remove(file);
        recoverySnapshots = List.copyOf(recoveryBuffers.values());
      }
    } else if (recovery == null || recovery.text() != text) {
      recoveryBuffers.put(
          file,
          new org.assemblyengine.studio.extensions.ExtensionRecovery.Copy(
              site.root().resolve(file).normalize(), text));
      recoverySnapshots = List.copyOf(recoveryBuffers.values());
    }
    // Edits at risk come before the engine's state, which the status bar also shows.
    var banner =
        tab.diskChanged != null
            ? diskBanner(tab)
            : tab.editor.isDesignFile() ? bannerFor.apply(tab.editor.file()) : null;
    var mounted = tab.bannerSlot.getComponentCount() == 0 ? null : tab.bannerSlot.getComponent(0);
    if (banner != mounted) {
      tab.bannerSlot.removeAll();
      if (banner != null) tab.bannerSlot.add(banner, BorderLayout.CENTER);
    }
    tab.title.mark(
        dirty,
        tab.editor.isDesignFile()
            && lsp.diagnostics().stream()
                .anyMatch(d ->
                    org.assemblyengine.studio.lsp.SolveStanding.designError(d)
                        && d.file().equals(tab.editor.file().toString())));
  }

  /// Reports the caret position and the element under it for the selected tab.
  private void caretMoved() {
    caretMoved(true);
  }

  private void caretMoved(boolean select) {
    if (!disposed) placeChanged.run();
    var tab = current();
    if (tab == null) {
      caretStatus.accept("");
      elementAtCaret.accept(null);
      return;
    }

    var area = tab.editor.area();
    var root = area.getDocument().getDefaultRootElement();
    int offset = area.getCaretPosition();
    int line = root.getElementIndex(offset);
    int column = offset - root.getElement(line).getStartOffset();
    caretStatus.accept("Line " + (line + 1) + ", column " + (column + 1));

    var file = tab.editor.file().toString();
    // While the engine starts, the caret stays in the element the last engine listed there.
    var element =
        tab.editor.isDesignFile()
            ? elementAt(lsp.shownElements(), file, line)
            : Optional.<LanguageServer.Element>empty();
    var crumb = breadcrumb(file, element);
    tab.crumb.setText(crumb);
    tab.crumb.setToolTipText(crumb);
    tab.crumb.getAccessibleContext().setAccessibleName(crumb);
    // A design edit translates the source caret along with the text. That is not a navigation.
    if (select && !replacingWorkspaceText)
      elementAtCaret.accept(element.map(LanguageServer.Element::name).orElse(null));
  }

  /// The element of `file` whose block holds the 0-based `line`.
  private Optional<LanguageServer.Element> elementAt(String file, int line) {
    return elementAt(lsp.elements(), file, line);
  }

  private static Optional<LanguageServer.Element> elementAt(
      List<LanguageServer.Element> elements, String file, int line) {
    return elements.stream()
        .filter(e -> e.path().equals(file) && e.first() <= line && line <= e.last())
        .findFirst();
  }

  private static String breadcrumb(String file, Optional<LanguageServer.Element> element) {
    return element.map(e -> file + "  ›  " + e.name() + "  ›  " + e.kind()).orElse(file);
  }

  /// One open file: its editor, breadcrumb and banner slot.
  private static final class Tab extends StudioPanel {
    private static final int CRUMB_HEIGHT = StudioTheme.px("control-height-compact");

    final AeEditor editor;
    final SourceChangeMarks changes;
    StudioDocument document;
    String savedText;
    // The file's text on disk while it differs from what the tab was loaded from or saved and the
    // tab has edits, which the banner reports; null otherwise.
    String diskChanged;
    // The file's text on disk the builder kept their edits over, or Review reports; no banner
    // repeats a change to exactly this text.
    String keptOver;
    long editGeneration;
    private long textGeneration = -1;
    private String bufferText;
    private String comparedWith;
    private boolean dirty;
    long caretGeneration;
    final JLabel crumb = Ui.small("", "text-secondary");
    final JPanel bannerSlot = new StudioPanel(new BorderLayout());
    final TabTitle title;

    String bufferText() {
      if (textGeneration != editGeneration) {
        bufferText = editor.area().getText();
        textGeneration = editGeneration;
        comparedWith = null;
      }
      return bufferText;
    }

    boolean dirty() {
      var text = bufferText();
      if (comparedWith != savedText) {
        dirty = !text.equals(savedText);
        comparedWith = savedText;
      }
      return dirty;
    }

    Tab(AeEditor editor, StudioDocument document, Runnable revealChange, Runnable softWrap) {
      super(new TabLayout());
      this.editor = editor;
      this.document = document;
      savedText = document.text();
      title = new TabTitle(editor.file().getFileName().toString());

      var crumbRow = new StudioPanel(new BorderLayout());
      StudioTheme.bg(crumbRow, "surface-editor");
      crumbRow.setBorder(Ui.line(0, 0, StudioTheme.px("stroke-hairline"), 0));
      crumbRow.setPreferredSize(new Dimension(10, CRUMB_HEIGHT));
      crumbRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, CRUMB_HEIGHT));
      crumbRow.add(PaneContent.bar(crumb), BorderLayout.CENTER);
      bannerSlot.setOpaque(false);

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

    TabTitle(String name) {
      setLayout(new BoxLayout(this, BoxLayout.X_AXIS));
      setOpaque(false);
      this.name = new JLabel(name);
      this.name.setName("tabTitleName");
      add(this.name);
      add(Box.createHorizontalStrut(GAP));
      error.setToolTipText("Has errors");
      add(error);
      dot.setName("unsavedDesignFile");
      add(dot);
      saving.setName("savingDesignFile");
      add(savingGap);
      add(saving);
      saving(false);
    }

    /// Shows `label` and keeps `path` for hover and assistive technology, so a shortened label
    /// never hides which file the tab holds.
    void label(String label, String path) {
      if (!label.equals(name.getText())) {
        name.setText(label);
        revalidate();
      }
      name.setToolTipText(path);
      getAccessibleContext().setAccessibleName(path);
    }

    String label() {
      return name.getText();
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
      getAccessibleContext()
          .setAccessibleDescription(saving.isVisible() ? "Saving design file" : description);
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
      labels.add(
          org.assemblyengine.studio.contracts.SitePath.slashed(
              file.subpath(Math.max(0, most - depth), most)));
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
    for (int i = 0; i < openTabs.size(); i++)
      openTabs.get(i).title.label(labels.get(i), files.get(i).toString());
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
