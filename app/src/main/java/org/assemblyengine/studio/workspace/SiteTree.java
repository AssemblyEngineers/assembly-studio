package org.assemblyengine.studio.workspace;

import static java.util.Objects.requireNonNull;

import com.formdev.flatlaf.FlatClientProperties;
import com.formdev.flatlaf.ui.FlatUIUtils;
import com.formdev.flatlaf.util.UIScale;
import java.awt.AlphaComposite;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.HeadlessException;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.event.ActionEvent;
import java.awt.event.MouseEvent;
import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.JTree;
import javax.swing.KeyStroke;
import javax.swing.MenuElement;
import javax.swing.MenuSelectionManager;
import javax.swing.SwingUtilities;
import javax.swing.ToolTipManager;
import javax.swing.event.PopupMenuEvent;
import javax.swing.event.PopupMenuListener;
import javax.swing.event.TreeExpansionEvent;
import javax.swing.event.TreeExpansionListener;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreeCellRenderer;
import javax.swing.tree.TreePath;
import javax.swing.tree.TreeSelectionModel;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.ContextMenus;
import org.assemblyengine.studio.actions.RowMenuPlacement;
import org.assemblyengine.studio.actions.SiteActions;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.diagnostics.StudioDiagnostics;
import org.assemblyengine.studio.diagnostics.StudioDiagnostics.Interaction;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.DesignState;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.SolveStanding;
import org.assemblyengine.studio.lsp.UnreadReply;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.AccessibleRowTree;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.ListRows;
import org.assemblyengine.studio.ui.PaneContent;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.workspace.dock.ToolWindow;
import org.assemblyengine.studio.workspace.site.CommandBindings;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.assemblyengine.studio.workspace.site.SiteStatus;
import org.jspecify.annotations.Nullable;

/// The Site tool window: site files, elements and components.
final class SiteTree extends ToolWindow {
  /// The file selected when the tree first appears.
  private static final Path DEMO_INITIAL_FILE = Path.of("plots/east.ae");

  private static final String OPEN_FILE = "file.open-design";
  private static final String COPY_PATH = "file.copy-relative-path";
  private static final String NEW_FILE = NewDesignFileDialog.ACTION;
  private static final String REFRESH = "file.refresh-site";
  private static final String OPEN_ELEMENT = "element.open-in-editor";
  private static final String COPY_NAME = "element.copy-name";
  private static final String MANAGE_EXTENSIONS = "extensions.manage";
  private static final String EXPLORE = "studio.explore";
  private static final String ENTRY = "entry:";
  private static final String COMPONENTS = "group:components";
  private static final List<String> ROW_COMMANDS =
      List.of(OPEN_FILE, COPY_PATH, OPEN_ELEMENT, COPY_NAME);
  private static final String DIRECTORY = "directory:";
  private static final String UNSAVED = ", unsaved changes";
  // Keep hover subordinate to selection even when the tree is not focused.
  private static final AlphaComposite HOVER_FILL = AlphaComposite.SrcOver.derive(0.5f);

  /// @param keepingFocus runs a row's opening so the editor shows it while focus stays in the tree
  /// @param create asks for a new design file in a folder relative to the site, or in the site
  ///   folder when the folder is null. Null itself for a tree that creates no files, as in the
  ///   recorded demo
  record FileActions(
      Consumer<Path> open,
      Consumer<Path> copy,
      Consumer<LanguageServer.Element> reveal,
      Consumer<Declaration> revealDeclaration,
      Consumer<Runnable> keepingFocus,
      @Nullable Consumer<@Nullable Path> create) {}

  record Declaration(
      Path file, String name, int first, int last, LanguageServer.@Nullable Element bound) {}

  private record SymbolQuery(long connection, long revision, List<Path> files) {}

  private record Listing(
      List<Path> files,
      List<Path> designs,
      List<LanguageServer.Component> components,
      List<String> declarations) {}

  private record DesignRows(
      List<LanguageServer.Diagnostic> diagnostics,
      List<LanguageServer.Element> elements,
      Map<Path, List<Declaration>> symbols) {}

  private record DesignIndex(
      Map<String, List<LanguageServer.Diagnostic>> findings,
      Map<String, List<LanguageServer.Element>> elements) {
    static DesignIndex of(DesignRows rows) {
      var findings = new HashMap<String, List<LanguageServer.Diagnostic>>();
      for (var finding : rows.diagnostics())
        findings.computeIfAbsent(finding.file(), ignored -> new ArrayList<>()).add(finding);
      var elements = new HashMap<String, List<LanguageServer.Element>>();
      for (var element : rows.elements())
        elements.computeIfAbsent(element.path(), ignored -> new ArrayList<>()).add(element);
      return new DesignIndex(findings, elements);
    }
  }

  private final DemoSite site;
  private final String treeName;
  private final JTree tree;
  private final FileActions files;
  private final Consumer<String> action;
  private boolean synchronizing;
  private final HashSet<List<String>> expanded = new HashSet<>();
  private Set<Path> dirtyFiles = Set.of();
  private final Map<Path, TreePath> fileRows = new HashMap<>();
  private Listing listing;
  private DesignRows designRows;
  private @Nullable Path selectedElementFile;
  private @Nullable String selectedElementName;
  private @Nullable JPopupMenu rowMenu;
  private @Nullable ActionContext window;
  private List<String> declaredComponents = List.of();
  private @Nullable SymbolQuery symbolQuery;
  private @Nullable SymbolQuery symbolResults;
  private final Map<Path, List<Declaration>> symbols = new HashMap<>();
  private boolean disposed;
  private @Nullable TreePath hovered;
  private @Nullable SiteStatus status;
  private final Prose statusText = Prose.small("", "text-secondary");
  private final JButton newFile = Buttons.secondary("New design file…", Buttons.Height.COMPACT);
  private final JPanel statusBar =
      new StudioPanel() {
        @Override
        public Dimension getPreferredSize() {
          // The sentence wraps to the dock's width, so the row is as tall as its words need.
          var inset = getInsets();
          statusText.setWidthHint(Math.max(0, body().getWidth() - inset.left - inset.right));
          return super.getPreferredSize();
        }
      };

  SiteTree(DemoSite site, WorkspaceToolbar.Mode mode, FileActions files, Consumer<String> action) {
    super("site", site.world().isPresent() ? "World" : "Site", "tree");
    this.site = site;
    treeName = site.world().isPresent() ? "World tree" : "Site tree";
    this.files = files;
    this.action = action;
    listing = listing();
    designRows = designRows();
    tree = new SiteRows(new DefaultTreeModel(buildRoot()));
    configureTree();
    selectInitialFile(mode);
    listenForTreeChanges();
    installTreeKeys();
    body().add(treeScroll(), BorderLayout.CENTER);
    mountStatus();
    refreshStatus();
  }

  private void mountStatus() {
    statusText.setName("siteStatus");
    newFile.setName("siteNewDesignFile");
    newFile.putClientProperty("studio.actionId", NEW_FILE);
    // The button shows only where a file can be created.
    newFile.addActionListener(event -> requireNonNull(files.create()).accept(null));
    int inset = PaneContent.inset();
    // A border layout asks for the sentence's height at each layout, so a narrow dock grows the
    // row instead of clipping the words. A box layout would reuse a height cached at zero width.
    statusBar.setLayout(new BorderLayout(0, StudioTheme.px("space-6")));
    statusBar.setBorder(Ui.pad(StudioTheme.px("space-6"), inset, inset, inset));
    statusBar.setOpaque(false);
    statusBar.add(statusText, BorderLayout.CENTER);
    var actions = new StudioPanel(new FlowLayout(FlowLayout.LEADING, 0, 0));
    actions.setOpaque(false);
    actions.add(newFile);
    statusBar.add(actions, BorderLayout.SOUTH);
    body().add(statusBar, BorderLayout.SOUTH);
  }

  private void configureTree() {
    tree.setRootVisible(true);
    tree.setShowsRootHandles(false);
    tree.getSelectionModel().setSelectionMode(TreeSelectionModel.SINGLE_TREE_SELECTION);
    tree.getAccessibleContext().setAccessibleName(treeName);
    tree.setCellRenderer(new Renderer());
    tree.setRowHeight(ListRows.height());
    tree.setLargeModel(true);
    ToolTipManager.sharedInstance().registerComponent(tree);
    // The viewport paints the base so the hover can sit behind FlatLaf's renderer and disclosure.
    tree.setOpaque(false);
    tree.putClientProperty(FlatClientProperties.TREE_WIDE_SELECTION, true);
    tree.putClientProperty(FlatClientProperties.STYLE, "selectionInsets: 0,0,0,0");
    tree.putClientProperty("JTree.showDefaultIcons", Boolean.FALSE);
    tree.putClientProperty(FlatClientProperties.TREE_WIDE_CELL_RENDERER, true);
  }

  private void selectInitialFile(WorkspaceToolbar.Mode mode) {
    // Seed the expansion history before installing listeners that open a selected row.
    expandAndSelect(
        mode == WorkspaceToolbar.Mode.RECORDED_DEMO ? DEMO_INITIAL_FILE : site.initialFile());
    var initialNodes =
        ((DefaultMutableTreeNode) tree.getModel().getRoot()).breadthFirstEnumeration();
    while (initialNodes.hasMoreElements()) {
      var node = (DefaultMutableTreeNode) initialNodes.nextElement();
      if (node.isLeaf()) continue;
      if (tree.isExpanded(new TreePath(node.getPath()))) expanded.add(identity(node));
    }
  }

  private void listenForTreeChanges() {
    tree.addTreeExpansionListener(
        new TreeExpansionListener() {
          @Override
          public void treeExpanded(TreeExpansionEvent event) {
            if (synchronizing) return;
            expanded.add(identity((DefaultMutableTreeNode) event.getPath().getLastPathComponent()));
            selectElementRow();
          }

          @Override
          public void treeCollapsed(TreeExpansionEvent event) {
            if (synchronizing) return;
            expanded.remove(
                identity((DefaultMutableTreeNode) event.getPath().getLastPathComponent()));
            selectElementRow();
          }
        });
    tree.addTreeSelectionListener(e -> {
      if (synchronizing || !e.isAddedPath()) return;
      activateInPlace(tree.getSelectionPath());
    });
  }

  private void installTreeKeys() {
    var enter = KeyStroke.getKeyStroke("ENTER");
    tree.getInputMap().put(enter, "activateSiteRow");
    tree.getActionMap()
        .put(
            "activateSiteRow",
            new AbstractAction() {
              @Override
              public void actionPerformed(ActionEvent event) {
                if (!activate(tree.getSelectionPath())) {
                  var parent = tree.getInputMap().getParent();
                  var binding = parent == null ? null : parent.get(enter);
                  var fallback = binding == null ? null : tree.getActionMap().get(binding);
                  if (fallback != null) fallback.actionPerformed(event);
                }
              }
            });
    tree.getInputMap().put(KeyStroke.getKeyStroke("shift F10"), "showSiteRowMenu");
    tree.getInputMap().put(KeyStroke.getKeyStroke("CONTEXT_MENU"), "showSiteRowMenu");
    tree.getActionMap()
        .put(
            "showSiteRowMenu",
            new AbstractAction() {
              @Override
              public void actionPerformed(ActionEvent event) {
                var path = tree.getSelectionPath();
                var bounds = tree.getPathBounds(path);
                if (bounds != null && tree.isVisible(path)) {
                  showMenu(path, bounds.x, bounds.y + bounds.height);
                }
              }
            });
  }

  private JScrollPane treeScroll() {
    var scroll = new JScrollPane(tree);
    scroll.addMouseWheelListener(event -> StudioDiagnostics.interaction(Interaction.SITE_SCROLL));
    int inset = PaneContent.inset();
    tree.setBorder(Ui.pad(0, inset, 0, inset));
    scroll.setBorder(null);
    scroll.setViewportBorder(Ui.pad(inset, 0, inset, 0));
    scroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
    StudioTheme.bg(scroll.getViewport(), "surface-panel");
    return scroll;
  }

  private final class SiteRows extends AccessibleRowTree {
    SiteRows(DefaultTreeModel model) {
      super(model);
    }

    @Override
    public boolean getScrollableTracksViewportWidth() {
      return true;
    }

    @Override
    protected void processMouseEvent(MouseEvent event) {
      if (event.getID() == MouseEvent.MOUSE_ENTERED) setHovered(rowAt(event.getPoint()));
      if (event.getID() == MouseEvent.MOUSE_EXITED) setHovered(null);
      if (event.isPopupTrigger()) {
        var path = menuRowAt(event.getPoint());
        if (path != null && rowMenu == null) showMenu(path, event.getX(), event.getY());
        return;
      }
      if (!activateSelectedDeclaration(event)) super.processMouseEvent(event);
    }

    private boolean activateSelectedDeclaration(MouseEvent event) {
      // A click on the selected element will not fire another tree selection event.
      if (event.getID() != MouseEvent.MOUSE_PRESSED || !SwingUtilities.isLeftMouseButton(event))
        return false;
      var selected = getSelectionPath();
      var item = itemOf(selected);
      if (item == null || item.declaration() == null || !selected.equals(rowAt(event.getPoint())))
        return false;
      requestFocusInWindow();
      activateInPlace(selected);
      return true;
    }

    @Override
    protected void processMouseMotionEvent(MouseEvent event) {
      if (event.getID() == MouseEvent.MOUSE_MOVED) setHovered(rowAt(event.getPoint()));
      super.processMouseMotionEvent(event);
    }

    @Override
    protected void paintComponent(Graphics graphics) {
      paintHover(graphics);
      super.paintComponent(graphics);
      paintSelectionFocus(graphics);
    }

    private void paintHover(Graphics graphics) {
      var hover = getPathBounds(hovered);
      if (hover == null || isPathSelected(hovered)) return;
      var paint = (Graphics2D) graphics.create();
      paint.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
      paint.setComposite(HOVER_FILL);
      paint.setColor(StudioTheme.color("surface-hover"));
      float radius = UIScale.scale((float) StudioTheme.px("radius-md"));
      FlatUIUtils.paintSelection(
          paint, 0, hover.y, getWidth(), hover.height, null, radius, radius, radius, radius, 0);
      paint.dispose();
    }

    private void paintSelectionFocus(Graphics graphics) {
      if (!FlatUIUtils.isPermanentFocusOwner(this)) return;
      var selected = getSelectionPath();
      var row = getPathBounds(selected);
      if (row == null || !isVisible(selected)) return;
      int inset = UIScale.scale(StudioTheme.px("space-4"));
      var paint = (Graphics2D) graphics.create();
      paint.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
      paint.setColor(StudioTheme.color("focus-ring"));
      FlatUIUtils.paintOutline(
          paint,
          inset,
          row.y,
          getWidth() - 2 * inset,
          row.height,
          UIScale.scale(StudioTheme.px("stroke-focus")),
          UIScale.scale(StudioTheme.px("radius-md")) * 2f);
      paint.dispose();
    }
  }

  private boolean activate(TreePath path) {
    if (synchronizing) return false;
    var item = itemOf(path);
    if (item == null) return false;
    if (item.declaration() != null) {
      StudioDiagnostics.interaction(Interaction.ELEMENT_SELECTION);
      var declaration = item.declaration();
      if (declaration.bound() != null) files.reveal().accept(declaration.bound());
      else files.revealDeclaration().accept(declaration);
    } else if (item.file() != null) files.open().accept(item.file());
    else return false;
    return true;
  }

  /// A click or an arrow key shows the row's source and leaves the keys on the row; Enter, which
  /// asks to go to the source, gives them to the editor.
  private void activateInPlace(TreePath path) {
    files.keepingFocus().accept(() -> activate(path));
  }

  private @Nullable TreePath rowAt(Point point) {
    var path = tree.getClosestPathForLocation(point.x, point.y);
    var bounds = tree.getPathBounds(path);
    return bounds != null && bounds.y <= point.y && point.y < bounds.y + bounds.height
        ? path
        : null;
  }

  private void setHovered(@Nullable TreePath path) {
    if (Objects.equals(hovered, path)) return;
    repaintRow(hovered);
    hovered = path;
    repaintRow(hovered);
  }

  private void repaintRow(@Nullable TreePath path) {
    var bounds = tree.getPathBounds(path);
    if (bounds != null) tree.repaint(0, bounds.y, tree.getWidth(), bounds.height);
  }

  /// The row whose menu a right click at `point` opens: the row there, or the site's own row when
  /// the click is in the space under the last row, which belongs to the site.
  TreePath menuRowAt(Point point) {
    var row = rowAt(point);
    return row != null ? row : tree.getPathForRow(0);
  }

  /// Puts a menu on screen at a place in the tree.
  interface MenuDisplay {
    void show(JPopupMenu menu, int x, int y);
  }

  private MenuDisplay menuDisplay =
      (menu, x, y) -> {
        menu.show(SiteTree.this.tree, x, y);
        MenuSelectionManager.defaultManager()
            .setSelectedPath(new MenuElement[] {menu, menu.getSubElements()[0]});
      };

  /// Replaces what shows a menu, since a test has no screen to show one on.
  void menuDisplayForTest(MenuDisplay display) {
    menuDisplay = display;
  }

  private void showMenu(TreePath path, int x, int y) {
    tree.requestFocusInWindow();
    // The commands of the menu act on the selection too, as the same command from the palette or a
    // key does, so the row the menu belongs to becomes the selected one before it opens.
    if (!path.equals(tree.getSelectionPath())) tree.setSelectionPath(path);
    var menu = menuFor(path);
    if (menu == null) return;
    rowMenu = menu;
    var at = RowMenuPlacement.at(menu, tree, menuRow(path, x, y), x);
    menuDisplay.show(menu, at.x, at.y);
  }

  /// The bounds the menu of `path` opens against, so it leaves the row's name in view. A click
  /// under the last row opens the site row's menu, and the site row may be scrolled out of view.
  /// The menu then opens at the pointer, since a menu placed against a hidden row would float away
  /// from the click.
  private Rectangle menuRow(TreePath path, int x, int y) {
    var row = tree.getPathBounds(path);
    return row != null && tree.getVisibleRect().intersects(row) ? row : new Rectangle(x, y, 0, 0);
  }

  /// Lets the row menus check and run the window's commands. A tree with no window runs them
  /// through the action consumer it was made with and offers each as available.
  void attachActions(ActionContext window) {
    this.window = window;
  }

  /// The row's menu, or null when nothing applies to the row.
  @Nullable JPopupMenu menuFor(TreePath path) {
    // Every row of the tree holds an Item.
    var item = Objects.requireNonNull(itemOf(path));
    var menu =
        ContextMenus.build(
            "Actions for " + item.text(), new RowCommands(path), tree, menuGroups(path, item));
    if (menu == null) return null;
    menu.addPopupMenuListener(
        new PopupMenuListener() {
          @Override
          public void popupMenuWillBecomeVisible(PopupMenuEvent event) {}

          @Override
          public void popupMenuWillBecomeInvisible(PopupMenuEvent event) {
            if (rowMenu == menu) {
              rowMenu = null;
              SwingUtilities.invokeLater(tree::requestFocusInWindow);
            }
          }

          @Override
          public void popupMenuCanceled(PopupMenuEvent event) {}
        });
    return menu;
  }

  /// The groups of a row's menu by row type: what the row is for first, then its other views, then
  /// edits, copies, and what makes or refreshes files last.
  private List<List<String>> menuGroups(TreePath path, Item item) {
    var housekeeping = files.create() == null ? List.of(REFRESH) : List.of(NEW_FILE, REFRESH);
    if (item.declaration() != null) {
      boolean finding = item.finding() != null && item.finding() != FindingMark.NEEDS_SOLVE;
      return List.of(
          List.of(OPEN_ELEMENT),
          List.of("go.select-element-in-preview", "view.show-selection", "view.inspector"),
          List.of(ElementRenameWorkflow.ACTION),
          finding ? List.of("finding.open-element") : List.of(),
          List.of(COPY_NAME));
    }
    if (item.file() != null) return List.of(List.of(OPEN_FILE), List.of(COPY_PATH), housekeeping);
    if (item.key().startsWith(DIRECTORY)) return List.of(housekeeping, List.of(COPY_PATH));
    if (item.key().startsWith(ENTRY) || item.key().equals(COMPONENTS)) {
      boolean blockPack = item.key().startsWith(ENTRY + "block-pack:");
      return List.of(blockPack ? List.of(EXPLORE) : List.of(MANAGE_EXTENSIONS, EXPLORE));
    }
    return path.getParentPath() == null ? List.of(housekeeping) : List.of();
  }

  /// The folder a new design file made from this row goes in, relative to the site: the row's own
  /// folder, or that of its file. Null for the site folder.
  private static @Nullable Path folderOf(TreePath path) {
    for (var row = path; row != null; row = row.getParentPath()) {
      var item = Objects.requireNonNull(itemOf(row));
      if (item.file() != null) return item.file().getParent();
      if (item.key().startsWith(DIRECTORY))
        return Path.of(item.key().substring(DIRECTORY.length()));
    }
    return null;
  }

  /// The path a Copy relative path of the row copies: its file, or its folder.
  private static @Nullable Path pathOf(@Nullable Item item) {
    if (item == null) return null;
    if (item.file() != null) return item.file();
    return item.key().startsWith(DIRECTORY)
        ? Path.of(item.key().substring(DIRECTORY.length()))
        : null;
  }

  /// Binds the commands that act on the row selected in the tree.
  void bind(CommandBindings commands) {
    commands.delegate(this::run, this::unavailableReason, ROW_COMMANDS.toArray(String[]::new));
  }

  @Nullable String unavailableReason() {
    return unavailableReason(OPEN_FILE);
  }

  @Nullable String unavailableReason(String id) {
    return rowReason(id, itemOf(tree.getSelectionPath()));
  }

  private @Nullable String rowReason(String id, @Nullable Item item) {
    return switch (id) {
      case OPEN_ELEMENT, COPY_NAME ->
          item != null && item.declaration() != null
              ? null
              : "Select an element in the " + treeName + ".";
      case COPY_PATH ->
          pathOf(item) != null ? null : "Select a file or folder in the " + treeName + ".";
      default ->
          item != null && item.file() != null
              ? null
              : "Select a file or element in the " + treeName + ".";
    };
  }

  void run(String id) {
    var path = tree.getSelectionPath();
    if (unavailableReason(id) != null) return;
    runOn(id, path);
  }

  private void runOn(String id, TreePath path) {
    // A row command is available only with a row of its kind under it.
    var item = Objects.requireNonNull(itemOf(path));
    switch (id) {
      case OPEN_FILE -> files.open().accept(item.file());
      case COPY_PATH -> files.copy().accept(pathOf(item));
      case OPEN_ELEMENT -> activate(path);
      case COPY_NAME -> copyName(Objects.requireNonNull(item.declaration()).name());
      default -> throw new IllegalArgumentException("Unknown Site tree action: " + id);
    }
  }

  private void copyName(String name) {
    try {
      Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(name), null);
      if (window != null) window.status("Element name copied.");
    } catch (HeadlessException | IllegalStateException unavailable) {
      if (window != null) window.status("The clipboard is unavailable.");
    }
  }

  /// What the menu of one row runs. Commands that name a row act on the row the menu was opened
  /// for, even if the selection has moved on since; the rest are the window's.
  private final class RowCommands implements ActionContext {
    private final TreePath path;

    RowCommands(TreePath path) {
      this.path = path;
    }

    @Override
    public void run(String id) {
      if (ROW_COMMANDS.contains(id)) runOn(id, path);
      else if (id.equals(NEW_FILE) && files.create() != null) files.create().accept(folderOf(path));
      else if (window != null) window.run(id);
      else action.accept(id);
    }

    @Override
    public @Nullable String unavailableReason(String id) {
      if (ROW_COMMANDS.contains(id)) return rowReason(id, itemOf(path));
      if (id.equals(NEW_FILE) && files.create() != null && window == null) return null;
      return window == null ? null : window.unavailableReason(id);
    }

    @Override
    public @Nullable String commandLine(String id) {
      return window == null ? null : window.commandLine(id);
    }

    @Override
    public void status(String text) {
      if (window != null) window.status(text);
    }

    @Override
    public SiteActions siteActions() {
      return window == null ? SiteActions.NONE : window.siteActions();
    }

    @Override
    public boolean demo() {
      return window != null && window.demo();
    }
  }

  private void selectSilently(@Nullable TreePath path) {
    boolean wasSynchronizing = synchronizing;
    synchronizing = true;
    try {
      tree.setSelectionPath(path);
    } finally {
      synchronizing = wasSynchronizing;
    }
  }

  /// Follows the shared selection without reopening the source or moving the editor caret.
  void selectElement(@Nullable String name, @Nullable Path file) {
    selectedElementName = name;
    selectedElementFile = name == null ? null : file;
    if (name == null) {
      selectFile(file);
    } else if (!selectElementRow()) {
      selectSilently(null);
    }
  }

  private boolean selectElementRow() {
    if (selectedElementName == null) return false;
    var root = (DefaultMutableTreeNode) tree.getModel().getRoot();
    var parent = selectedElementFile == null ? null : fileRows.get(selectedElementFile);
    if (parent == null && selectedElementFile != null) return false;
    if (parent == null) {
      var nodes = root.breadthFirstEnumeration();
      while (nodes.hasMoreElements()) {
        var node = (DefaultMutableTreeNode) nodes.nextElement();
        if (isSelectedElement(node)) {
          revealElementRow(new TreePath(node.getPath()));
          return true;
        }
      }
      return false;
    }
    var children = ((DefaultMutableTreeNode) parent.getLastPathComponent()).children();
    while (children.hasMoreElements()) {
      var child = (DefaultMutableTreeNode) children.nextElement();
      if (isSelectedElement(child)) {
        revealElementRow(parent.pathByAddingChild(child));
        return true;
      }
    }
    revealElementRow(parent);
    return true;
  }

  private boolean isSelectedElement(DefaultMutableTreeNode node) {
    var declaration = ((Item) node.getUserObject()).declaration();
    return declaration != null && declaration.name().equals(selectedElementName);
  }

  private void revealElementRow(TreePath path) {
    while (!tree.isVisible(path) && path.getParentPath() != null) path = path.getParentPath();
    revealRow(path);
  }

  private void revealRow(TreePath path) {
    if (path.equals(tree.getSelectionPath())) return;
    selectSilently(path);
    tree.scrollPathToVisible(path);
  }

  void setDirtyFiles(List<Path> paths) {
    if (dirtyFiles.size() == paths.size() && dirtyFiles.containsAll(paths)) return;
    var previous = dirtyFiles;
    dirtyFiles = Set.copyOf(paths);
    for (var file : previous) if (!dirtyFiles.contains(file)) setUnsaved(file, false);
    for (var file : dirtyFiles) if (!previous.contains(file)) setUnsaved(file, true);
  }

  private void setUnsaved(Path file, boolean unsaved) {
    var path = fileRows.get(file);
    if (path != null)
      updateItem(
          (DefaultMutableTreeNode) path.getLastPathComponent(),
          Objects.requireNonNull(itemOf(path)).withUnsaved(unsaved));
  }

  private void updateItem(DefaultMutableTreeNode row, Item item) {
    if (item.equals(row.getUserObject())) return;
    row.setUserObject(item);
    ((DefaultTreeModel) tree.getModel()).nodeChanged(row);
  }

  void setDeclaredComponents(List<String> names) {
    declaredComponents = names;
  }

  /// Rebuilds the file inventory only when the files or components change.
  void refresh() {
    if (disposed) return;
    refreshSymbols();
    var nextListing = listing();
    var nextDesign = designRows();
    if (nextListing.equals(listing)) {
      if (!nextDesign.equals(designRows)) {
        designRows = nextDesign;
        refreshDesignRows();
      }
    } else {
      listing = nextListing;
      designRows = nextDesign;
      rebuildTree();
    }
    // The engine's state can change the reason for an empty list without changing any row.
    refreshStatus();
  }

  private Listing listing() {
    var components = site.lsp().components();
    return new Listing(
        site.editorFiles(),
        site.designFiles(),
        components,
        components.isEmpty() ? declaredComponents : List.of());
  }

  private DesignRows designRows() {
    var lsp = site.lsp();
    return new DesignRows(lsp.diagnostics(), lsp.shownElements(), Map.copyOf(symbols));
  }

  private void refreshDesignRows() {
    var index = DesignIndex.of(designRows);
    synchronizing = true;
    try {
      for (var file : listing.designs()) {
        var path = fileRows.get(file);
        if (path != null) updateDesignRow(path, designFile(file, index));
      }
    } finally {
      synchronizing = false;
    }
    selectElementRow();
  }

  private void updateDesignRow(TreePath path, DefaultMutableTreeNode next) {
    var row = (DefaultMutableTreeNode) path.getLastPathComponent();
    updateItem(row, (Item) next.getUserObject());
    if (!sameChildren(row, next)) {
      replaceDesignChildren(path, row, next);
      return;
    }
    for (int i = 0; i < row.getChildCount(); i++) {
      var child = (DefaultMutableTreeNode) row.getChildAt(i);
      updateItem(child, (Item) ((DefaultMutableTreeNode) next.getChildAt(i)).getUserObject());
    }
  }

  private void replaceDesignChildren(
      TreePath path, DefaultMutableTreeNode row, DefaultMutableTreeNode next) {
    // Swing drops descendant selection on a structure change. Save the key while the old row
    // still exists, so a declaration that moved keeps its selection.
    var selected = tree.getSelectionPath();
    boolean open =
        tree.isExpanded(path) || (row.isLeaf() && path.equals(selected) && tree.isVisible(path));
    String childKey =
        selected != null && path.equals(selected.getParentPath())
            ? Objects.requireNonNull(itemOf(selected)).key()
            : null;
    var replacement = transferChildren(row, next, childKey);
    if (hovered != null && path.isDescendant(hovered)) hovered = null;
    ((DefaultTreeModel) tree.getModel()).nodeStructureChanged(row);
    if (open && !row.isLeaf()) {
      tree.expandPath(path);
      expanded.add(identity(row));
    }
    if (childKey != null) {
      selectSilently(replacement == null ? path : path.pathByAddingChild(replacement));
    }
  }

  private static @Nullable DefaultMutableTreeNode transferChildren(
      DefaultMutableTreeNode row, DefaultMutableTreeNode next, @Nullable String selectedKey) {
    row.removeAllChildren();
    DefaultMutableTreeNode selected = null;
    while (!next.isLeaf()) {
      var child = (DefaultMutableTreeNode) next.getFirstChild();
      row.add(child);
      if (selectedKey != null && selectedKey.equals(((Item) child.getUserObject()).key()))
        selected = child;
    }
    return selected;
  }

  private static boolean sameChildren(DefaultMutableTreeNode row, DefaultMutableTreeNode next) {
    if (row.getChildCount() != next.getChildCount()) return false;
    for (int i = 0; i < row.getChildCount(); i++) {
      var oldChild = (DefaultMutableTreeNode) row.getChildAt(i);
      var newChild = (DefaultMutableTreeNode) next.getChildAt(i);
      if (!((Item) oldChild.getUserObject()).key().equals(((Item) newChild.getUserObject()).key()))
        return false;
    }
    return true;
  }

  private void rebuildTree() {
    var selected = tree.getSelectionPath();
    var selection =
        selected == null
            ? null
            : identity((DefaultMutableTreeNode) selected.getLastPathComponent());
    synchronizing = true;
    try {
      var root = buildRoot();
      ((DefaultTreeModel) tree.getModel()).setRoot(root);
      hovered = null;
      var paths = new HashMap<List<String>, TreePath>();
      var collapsed = new ArrayList<TreePath>();
      var nodes = root.breadthFirstEnumeration();
      while (nodes.hasMoreElements()) {
        var node = (DefaultMutableTreeNode) nodes.nextElement();
        var key = identity(node);
        var path = new TreePath(node.getPath());
        paths.put(key, path);
        if (expanded.contains(key)) tree.expandPath(path);
        else if (!node.isLeaf()) collapsed.add(path);
      }
      // Expanding a remembered descendant also expands its ancestors in Swing.
      for (var path : collapsed.reversed()) tree.collapsePath(path);
      expanded.retainAll(paths.keySet());
      boolean expandsSelection = tree.getExpandsSelectedPaths();
      tree.setExpandsSelectedPaths(false);
      try {
        tree.setSelectionPath(paths.get(selection));
        // The active file can gain its first elements after the engine finishes a check.
        var active = itemOf(tree.getSelectionPath());
        if (active != null
            && active.fileRow()
            && selected != null
            && ((DefaultMutableTreeNode) selected.getLastPathComponent()).isLeaf()
            && tree.isVisible(tree.getSelectionPath())) {
          tree.expandPath(tree.getSelectionPath());
          if (tree.isExpanded(tree.getSelectionPath())) expanded.add(selection);
        }
      } finally {
        tree.setExpandsSelectedPaths(expandsSelection);
      }
    } finally {
      synchronizing = false;
    }
    selectElementRow();
  }

  /// Says why there is nothing under the design files, in words that name the next step.
  private void refreshStatus() {
    var lsp = site.lsp();
    boolean elements =
        !designRows.elements().isEmpty()
            || designRows.symbols().values().stream().anyMatch(list -> !list.isEmpty());
    status =
        SiteStatus.of(
            !listing.files().isEmpty(),
            !listing.designs().isEmpty(),
            elements,
            lsp.state(),
            lsp.checkStop(),
            !designRows.diagnostics().isEmpty());
    statusText.setText(status == null ? "" : status.text());
    statusText.getAccessibleContext().setAccessibleName(statusText.getText());
    newFile.setVisible(status != null && status.offersNewFile() && files.create() != null);
    statusBar.setVisible(status != null);
  }

  @Nullable String statusTextForTest() {
    return status == null ? null : status.text();
  }

  void dispose() {
    disposed = true;
    symbolQuery = null;
    symbolResults = null;
  }

  private void refreshSymbols() {
    if (site.isDemo()) return;
    var lsp = site.lsp();
    if (lsp.designCurrent()) {
      symbolQuery = null;
      symbolResults = null;
      symbols.clear();
      return;
    }
    if (lsp.checkingDesign() || lsp.state() != LanguageServer.State.PAUSED) return;
    var query =
        new SymbolQuery(lsp.connectionGeneration(), lsp.elementsRevision(), site.designFiles());
    if (query.equals(symbolQuery)) return;
    symbolQuery = query;
    symbols.keySet().retainAll(query.files());
    requestSymbols(query, query.files().iterator(), new HashMap<>());
  }

  private void requestSymbols(
      SymbolQuery query, Iterator<Path> pending, Map<Path, List<Declaration>> received) {
    var lsp = site.lsp();
    if (symbolQuery != query
        || query.connection() != lsp.connectionGeneration()
        || query.revision() != lsp.elementsRevision()) return;
    if (!pending.hasNext()) {
      if (!received.isEmpty()) {
        symbols.putAll(received);
        symbolResults = query;
        refresh();
      }
      return;
    }
    var file = pending.next();
    var absolute = site.root().resolve(file);
    lsp.request(
            "textDocument/documentSymbol",
            Map.of("textDocument", Map.of("uri", absolute.toUri().toString())))
        .thenApply(
            UnreadReply.reading(
                "textDocument/documentSymbol", reply -> declarations(file, absolute, reply)))
        .whenComplete((rows, failure) ->
            SwingUtilities.invokeLater(() -> {
              if (failure == null) received.put(file, rows);
              requestSymbols(query, pending, received);
            }));
  }

  // Use only complete named declarations the engine supplies, not a guess from the editor text.
  private static List<Declaration> declarations(Path file, Path absolute, Object reply) {
    var rows = new ArrayList<Declaration>();
    for (var raw : Json.array(reply)) {
      // A reply that leaves a member out fails here, as at its first read before.
      var symbol = Json.object(Objects.requireNonNull(raw));
      var location = Json.object(Objects.requireNonNull(symbol.get("location")));
      if (!(symbol.get("name") instanceof String name)
          || name.isBlank()
          || !Path.of(URI.create((String) location.get("uri"))).equals(absolute))
        throw new IllegalArgumentException("Invalid document symbol");
      var range = Json.object(Objects.requireNonNull(location.get("range")));
      int first = symbolLine(range.get("start"));
      int last = symbolLine(range.get("end"));
      if (last < first) throw new IllegalArgumentException("Invalid document symbol range");
      rows.add(new Declaration(file, name, first, last, null));
    }
    return List.copyOf(rows);
  }

  private static int symbolLine(@Nullable Object value) {
    if (!(Json.object(Objects.requireNonNull(value)).get("line") instanceof Long line)
        || line < 0
        || line >= Integer.MAX_VALUE) throw new IllegalArgumentException("Invalid symbol line");
    return line.intValue();
  }

  @Nullable String declarationAt(Path file, int line) {
    var lsp = site.lsp();
    if (symbolQuery == null
        || symbolResults != symbolQuery
        || symbolQuery.connection() != lsp.connectionGeneration()
        || symbolQuery.revision() != lsp.elementsRevision()) return null;
    // These rows retain only lines. Without columns, a shared line cannot identify its owner.
    String name = null;
    for (var declaration : symbols.getOrDefault(file, List.of())) {
      if (line < declaration.first() || line > declaration.last()) continue;
      if (name != null) return null;
      name = declaration.name();
    }
    return name;
  }

  /// Reflects the active editor file without opening it again.
  void selectFile(@Nullable Path file) {
    selectSilently(file == null ? null : fileRows.get(file));
  }

  /// Whether `file` has a row, which Show in site tree can go to.
  boolean hasFileRow(@Nullable Path file) {
    return file != null && fileRows.containsKey(file);
  }

  /// Selects the row of `file`, scrolls to it and gives the tree the keys, without opening the file
  /// again.
  void showFile(@Nullable Path file) {
    var path = fileRows.get(file);
    if (path == null) return;
    if (path.getParentPath() != null) tree.expandPath(path.getParentPath());
    revealRow(path);
    tree.scrollPathToVisible(path);
    tree.requestFocusInWindow();
  }

  /// Expands every row, then selects the row of `file` unless it is null or has no row.
  private void expandAndSelect(@Nullable Path file) {
    for (int row = 0; row < tree.getRowCount(); row++) {
      tree.expandRow(row);
    }
    if (file == null) {
      return;
    }

    var path = fileRows.get(file);
    if (path != null) {
      tree.setSelectionPath(path);
    }
  }

  private static List<String> identity(DefaultMutableTreeNode node) {
    var keys = new ArrayList<String>();
    for (var part : node.getPath())
      keys.add(((Item) ((DefaultMutableTreeNode) part).getUserObject()).key());
    return List.copyOf(keys);
  }

  private DefaultMutableTreeNode buildRoot() {
    var root = node(Item.folder(new SiteScope(site).label(), "root"));
    fileRows.clear();
    addFiles(root, DesignIndex.of(designRows));
    if (!listing.components().isEmpty() || !listing.declarations().isEmpty())
      root.add(componentsNode());
    return root;
  }

  private void addFiles(DefaultMutableTreeNode root, DesignIndex index) {
    var folders = new HashMap<Path, DefaultMutableTreeNode>();
    var directories = new HashSet<Path>();
    for (var file : listing.files())
      if (file.getParent() != null) directories.add(file.getParent());
    var designs = new HashSet<>(listing.designs());
    for (var file : listing.files()) {
      var directory = file.getParent();
      var parent = directory == null ? root : folder(directory, root, folders, directories);
      var row = designs.contains(file) ? designFile(file, index) : file(file, null, null, "");
      parent.add(row);
      fileRows.put(file, new TreePath(row.getPath()));
    }
  }

  /// The row for `directory`, made on first use under the nearest folder above it that holds files.
  ///
  /// It is named from that folder on. A folder with no files of its own gets no row, so its name
  /// joins the one below it.
  private static DefaultMutableTreeNode folder(
      Path directory,
      DefaultMutableTreeNode root,
      Map<Path, DefaultMutableTreeNode> folders,
      Set<Path> directories) {
    var made = folders.get(directory);
    if (made != null) return made;
    var above = directory.getParent();
    while (above != null && !directories.contains(above)) above = above.getParent();
    var name = above == null ? directory : above.relativize(directory);
    var row = node(Item.folder(name.toString(), DIRECTORY + directory, directory.toString()));
    (above == null ? root : folder(above, root, folders, directories)).add(row);
    folders.put(directory, row);
    return row;
  }

  private DefaultMutableTreeNode file(
      Path file, @Nullable String note, @Nullable FindingMark mark, String details) {
    var relative = file.toString();
    return node(
        new Item(
                "design-file",
                file.getFileName().toString(),
                true,
                note,
                mark == null ? null : mark.token,
                file,
                "file:" + relative,
                null,
                relative + details,
                null,
                false,
                mark)
            .withUnsaved(dirtyFiles.contains(file)));
  }

  private DefaultMutableTreeNode designFile(Path file, DesignIndex index) {
    var relativePath = file.toString();
    var findings = index.findings().getOrDefault(relativePath, List.of());
    var mark = FindingMark.inRange(findings, Integer.MIN_VALUE, Integer.MAX_VALUE);
    // A pending solve is marked on the row but is not a finding, so it is not counted as one.
    var state =
        new DesignState(DesignState.withKitErrors(DesignState.of(site.lsp(), findings), findings));
    var count = state.facts().errors() + state.facts().warnings();
    var design = file(file, count == 0 ? null : Integer.toString(count), mark, state.treeMark());
    var declared = designRows.symbols().get(file);
    if (declared != null) {
      var ordinals = new HashMap<String, Integer>();
      for (var entry : declared) {
        addElement(design, entry, findings, ordinals.merge(entry.name(), 1, Integer::sum));
      }
    } else {
      var elements = index.elements().get(relativePath);
      if (elements != null) {
        elements.sort(Comparator.comparingInt(LanguageServer.Element::first));
        for (var element : elements) {
          addElement(
              design,
              new Declaration(file, element.name(), element.first(), element.last(), element),
              findings,
              1);
        }
      }
    }
    return design;
  }

  private void addElement(
      DefaultMutableTreeNode design,
      Declaration entry,
      List<LanguageServer.Diagnostic> findings,
      int ordinal) {
    var extent = entry.bound() == null ? null : extent(entry.bound().box());
    var mark = FindingMark.inRange(findings, entry.first(), entry.last());
    var name = entry.name();
    var description =
        name
            + (extent == null ? "" : ", " + extent)
            + (mark == null ? "" : ", " + mark.description);
    design.add(
        node(
            new Item(
                "element",
                name,
                true,
                extent,
                "text-secondary",
                entry.file(),
                "element:" + name + (ordinal == 1 ? "" : ":" + ordinal),
                null,
                description,
                entry,
                false,
                mark)));
  }

  private static @Nullable String extent(LanguageServer.@Nullable Box box) {
    if (box == null) return null;
    return ((long) box.maxX() - box.minX() + 1)
        + " × "
        + ((long) box.maxY() - box.minY() + 1)
        + " × "
        + ((long) box.maxZ() - box.minZ() + 1);
  }

  enum FindingMark {
    INFO("info", "accent-text", "has a finding"),
    NEEDS_SOLVE("solve", "text-secondary", "needs solve"),
    WARNING("warning", "warning-text", "has a warning"),
    ERROR("error", "danger-text", "has an error");

    final String icon;
    final String token;
    final String description;

    FindingMark(String icon, String token, String description) {
      this.icon = icon;
      this.token = token;
      this.description = description;
    }

    static @Nullable FindingMark inRange(
        List<LanguageServer.Diagnostic> findings, int first, int last) {
      FindingMark mark = null;
      for (var finding : findings) {
        if (finding.line() < first || finding.line() > last) continue;
        if (SolveStanding.of(finding).needed()) {
          if (mark == null || mark == INFO) mark = NEEDS_SOLVE;
          continue;
        }
        if (finding.error()) return ERROR;
        if (finding.severity() == 2) mark = WARNING;
        else if (mark == null) mark = INFO;
      }
      return mark;
    }
  }

  private DefaultMutableTreeNode componentsNode() {
    var components = node(Item.folder("Components", "group:components"));
    if (listing.components().isEmpty()) {
      for (var id : listing.declarations())
        components.add(
            node(
                Item.component(
                    "extension",
                    id,
                    site.world().isPresent() ? "Listed for this world" : "Listed for this site",
                    id)));
      return components;
    }
    for (var component : listing.components()) {
      boolean extension = component.kind().equals("extension");
      var icon = extension ? "extension" : "block-pack";
      var kind = extension ? "Extension" : "Block pack";
      components.add(
          node(
              Item.component(
                  icon, component.id(), kind, component.id() + " " + component.version())));
    }
    return components;
  }

  private static DefaultMutableTreeNode node(Item item) {
    return new DefaultMutableTreeNode(item);
  }

  /// The row a tree path ends at, or null when there is no path or the row holds no [Item].
  private static @Nullable Item itemOf(@Nullable TreePath path) {
    if (path == null) {
      return null;
    }

    var node = (DefaultMutableTreeNode) path.getLastPathComponent();
    return node.getUserObject() instanceof Item item ? item : null;
  }

  /// Full descriptions stay available when a narrow Site dock truncates the visible row.
  record Item(
      String icon,
      String text,
      boolean mono,
      @Nullable String note,
      @Nullable String noteToken,
      @Nullable Path file,
      String key,
      @Nullable String state,
      String description,
      @Nullable Declaration declaration,
      boolean unsaved,
      @Nullable FindingMark finding) {
    Item(
        String icon,
        String text,
        boolean mono,
        @Nullable String note,
        @Nullable String noteToken,
        @Nullable Path file,
        String key,
        @Nullable String state,
        String description) {
      this(icon, text, mono, note, noteToken, file, key, state, description, null, false, null);
    }

    Item withUnsaved(boolean dirty) {
      if (unsaved == dirty) return this;
      // Only a file row is marked unsaved.
      int offset = Objects.requireNonNull(file).toString().length();
      var detail =
          dirty
              ? description.substring(0, offset) + UNSAVED + description.substring(offset)
              : description.substring(0, offset) + description.substring(offset + UNSAVED.length());
      return new Item(
          icon, text, mono, note, noteToken, file, key, state, detail, declaration, dirty, finding);
    }

    boolean fileRow() {
      return file != null && declaration == null;
    }

    /// A directory or group row, which has no note and opens nothing.
    static Item folder(String text, String key) {
      return folder(text, key, text);
    }

    static Item folder(String text, String key, String description) {
      return new Item("folder", text, false, null, null, null, key, null, description);
    }

    static Item component(String icon, String id, String note, String detail) {
      return new Item(
          icon,
          id,
          false,
          note,
          "text-muted",
          null,
          "entry:" + icon + ":" + id,
          null,
          detail + "  " + note);
    }

    @Override
    public String toString() {
      return text;
    }
  }

  /// The least space between an element's name and its extent, so the two read as two columns.
  private static final int EXTENT_CLEARANCE = StudioTheme.px("space-8");

  /// Whether an element's extent leaves its whole name in `room`. The name is what a reader looks
  /// for, so the extent gives way first; the row's tooltip and the Inspector still say it.
  static boolean extentFits(String name, FontMetrics metrics, int room, int extentWidth) {
    return metrics.stringWidth(name) + EXTENT_CLEARANCE + extentWidth <= room;
  }

  /// `text` shortened by its middle to fit `room`, an equal share of each end, or unchanged when it
  /// fits.
  static String middle(String text, FontMetrics metrics, int room) {
    if (metrics.stringWidth(text) <= room) return text;
    int ellipsis = metrics.stringWidth("…");
    if (room <= ellipsis) return text;
    int start = 0, end = text.length();
    int used = ellipsis;
    boolean front = false;
    while (start < end) {
      int codePoint = front ? text.codePointAt(start) : text.codePointBefore(end);
      int advance = metrics.charWidth(codePoint);
      if (used + advance > room) break;
      used += advance;
      if (front) start += Character.charCount(codePoint);
      else end -= Character.charCount(codePoint);
      front = !front;
    }
    return text.substring(0, start) + "…" + text.substring(end);
  }

  private final class Renderer extends JLabel implements TreeCellRenderer {
    private static final int ICON_SIZE = StudioTheme.px("icon-md");
    private static final int SMALL_ICON_SIZE = StudioTheme.px("icon-sm");
    private static final int DOT_SIZE = StudioTheme.px("space-6");
    private static final int ICON_TEXT_GAP = StudioTheme.px("space-6");
    private static final int RIGHT_PADDING = StudioTheme.px("space-8");
    private static final int NOTE_GAP = StudioTheme.px("space-4");
    private static final int BADGE_PADDING = StudioTheme.px("space-4");
    // SVGs use the current theme's ink when painted. Reuse them across renderer stamps.
    private final Map<String, Icon[]> rowIcons = new HashMap<>();
    private final Map<FindingMark, Icon> findingIcons = new EnumMap<>(FindingMark.class);

    /// The row being painted, set by [#getTreeCellRendererComponent] before each paint.
    // getTreeCellRendererComponent sets it before anything is painted from it.
    @SuppressWarnings("NullAway.Init")
    private Item item;

    Renderer() {
      setIconTextGap(ICON_TEXT_GAP);
      setBorder(BorderFactory.createEmptyBorder(0, 0, 0, RIGHT_PADDING));
    }

    @Override
    public Component getTreeCellRendererComponent(
        JTree tree,
        Object value,
        boolean selected,
        boolean expanded,
        boolean leaf,
        int row,
        boolean hasFocus) {
      item = (Item) ((DefaultMutableTreeNode) value).getUserObject();
      setText(item.text());
      setIcon(item.icon() == null ? null : rowIcon(selected));
      setFont(StudioTheme.font(item.mono() ? "code-small" : "ui-body"));
      setForeground(StudioTheme.color("text-primary"));
      setToolTipText(item.description());
      getAccessibleContext().setAccessibleName(item.description());
      return this;
    }

    private Icon rowIcon(boolean selected) {
      var states = rowIcons.computeIfAbsent(item.icon(), ignored -> new Icon[3]);
      int index = !selected ? 0 : item.declaration() == null ? 1 : 2;
      var icon = states[index];
      if (icon == null) {
        String ink =
            switch (index) {
              case 0 -> "text-secondary";
              case 1 -> "text-primary";
              default -> "cad-selection";
            };
        icon = Icons.get(item.icon(), iconSize(), ink);
        states[index] = icon;
      }
      return icon;
    }

    @Override
    public Dimension getPreferredSize() {
      var size = super.getPreferredSize();
      if (item != null) {
        if (item.note() != null)
          size.width += NOTE_GAP + getFontMetrics(noteFont()).stringWidth(item.note());
        size.width += findingWidth();
        if (item.unsaved()) size.width += DOT_SIZE + NOTE_GAP;
        if (item.state() != null) size.width += NOTE_GAP + badgeWidth();
      }
      size.height = ListRows.height();
      return size;
    }

    @Override
    protected void paintComponent(Graphics g) {
      if (item == null) return;
      var graphics = (Graphics2D) g.create();
      graphics.setRenderingHint(
          RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
      int lineHeight = ListRows.height();
      int x = getInsets().left;
      int size = iconSize();
      if (getIcon() != null) getIcon().paintIcon(this, graphics, x, (lineHeight - size) / 2);
      x += size + ICON_TEXT_GAP;
      int right = getWidth() - RIGHT_PADDING;
      graphics.setFont(getFont());
      graphics.setColor(getForeground());
      int stateWidth = item.state() == null ? 0 : badgeWidth();
      int findingWidth = findingWidth();
      int unsavedWidth = item.unsaved() ? DOT_SIZE + NOTE_GAP : 0;
      int noteWidth = noteWidth(right - findingWidth - unsavedWidth - x);
      int textRight = right - (stateWidth == 0 ? noteWidth + findingWidth : stateWidth + NOTE_GAP);
      int dateStart = textRight;
      if (item.state() != null) {
        int room = Math.max(0, textRight - x);
        int idWidth = Math.min(graphics.getFontMetrics().stringWidth(item.text()), room);
        textRight = x + idWidth;
        dateStart = textRight + NOTE_GAP;
      }
      // Sibling elements often share a long prefix and differ at the end, such as the four legs of
      // one platform, so an element's name gives up its middle and keeps both ends.
      String shown =
          item.declaration() != null
              ? middle(item.text(), graphics.getFontMetrics(), textRight - unsavedWidth - x)
              : item.text();
      int textEnd =
          drawText(
              graphics,
              shown,
              x,
              textRight - unsavedWidth,
              0,
              lineHeight,
              item.key().startsWith("receipt:"));
      if (item.unsaved() && textEnd >= x) {
        graphics.setRenderingHint(
            RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        graphics.setColor(StudioTheme.color("warning-text"));
        graphics.fillOval(textEnd + NOTE_GAP, (lineHeight - DOT_SIZE) / 2, DOT_SIZE, DOT_SIZE);
      }
      if (item.state() != null) {
        // A row with a badge or a note names the color of its note.
        var noteColor = Objects.requireNonNull(item.noteToken());
        graphics.setFont(noteFont());
        var metrics = graphics.getFontMetrics();
        int badgeX = Math.max(x, right - stateWidth);
        int badgeHeight = metrics.getHeight() + StudioTheme.px("space-2");
        int badgeY = (lineHeight - badgeHeight) / 2;
        graphics.setColor(
            StudioTheme.color(
                noteColor.equals("success-text")
                    ? "success-bg"
                    : noteColor.equals("danger-text") ? "danger-bg" : "surface-raised"));
        int radius = StudioTheme.px("radius-sm");
        graphics.fillRoundRect(badgeX, badgeY, stateWidth, badgeHeight, radius * 2, radius * 2);
        graphics.setColor(StudioTheme.color(noteColor));
        drawText(
            graphics,
            item.state(),
            badgeX + BADGE_PADDING,
            right - BADGE_PADDING,
            0,
            lineHeight,
            false);
        graphics.setColor(StudioTheme.color("text-secondary"));
        var note = item.note();
        if (note != null)
          drawText(graphics, note, dateStart, badgeX - NOTE_GAP, 0, lineHeight, false);
      } else {
        paintDetails(graphics, right, noteWidth, findingWidth, lineHeight);
      }
      graphics.dispose();
    }

    /// The width the row's note takes beside its text in `room`, or 0 when the row shows none.
    private int noteWidth(int room) {
      if (item.state() != null || item.note() == null) return 0;
      int width = getFontMetrics(noteFont()).stringWidth(item.note()) + NOTE_GAP;
      boolean shown =
          item.declaration() == null
              || extentFits(item.text(), getFontMetrics(getFont()), room, width);
      return shown ? width : 0;
    }

    private int iconSize() {
      return item.declaration() != null ? SMALL_ICON_SIZE : ICON_SIZE;
    }

    private int findingWidth() {
      return item.declaration() != null || item.finding() != null ? SMALL_ICON_SIZE + NOTE_GAP : 0;
    }

    private void paintDetails(
        Graphics2D graphics, int right, int noteWidth, int findingWidth, int height) {
      int findingX = right - SMALL_ICON_SIZE - (item.fileRow() ? noteWidth : 0);
      if (item.finding() != null) {
        findingIcons
            .computeIfAbsent(
                item.finding(), mark -> Icons.get(mark.icon, SMALL_ICON_SIZE, mark.token))
            .paintIcon(this, graphics, findingX, (height - SMALL_ICON_SIZE) / 2);
      }
      if (item.note() != null && noteWidth > 0) {
        int noteRight = item.declaration() == null ? right : right - findingWidth;
        graphics.setFont(noteFont());
        graphics.setColor(StudioTheme.color(Objects.requireNonNull(item.noteToken())));
        drawText(
            graphics, item.note(), noteRight - noteWidth + NOTE_GAP, noteRight, 0, height, false);
      }
    }

    private int badgeWidth() {
      return getFontMetrics(noteFont()).stringWidth(item.state()) + BADGE_PADDING * 2;
    }

    private static int drawText(
        Graphics2D graphics, String text, int x, int right, int top, int height, boolean keepEnd) {
      if (right <= x) return -1;
      var metrics = graphics.getFontMetrics();
      String visible = text;
      if (metrics.stringWidth(visible) > right - x) {
        int edge = keepEnd ? visible.length() : 0;
        int remaining = right - x - metrics.stringWidth("…");
        if (remaining < 0) return -1;
        while (keepEnd ? edge > 0 : edge < visible.length()) {
          int codePoint = keepEnd ? visible.codePointBefore(edge) : visible.codePointAt(edge);
          int advance = metrics.charWidth(codePoint);
          if (advance > remaining) break;
          remaining -= advance;
          edge += (keepEnd ? -1 : 1) * Character.charCount(codePoint);
        }
        visible = keepEnd ? "…" + visible.substring(edge) : visible.substring(0, edge) + "…";
      }
      graphics.drawString(
          visible, x, top + (height - metrics.getHeight()) / 2 + metrics.getAscent());
      return x + metrics.stringWidth(visible);
    }

    private Font noteFont() {
      if (item.declaration() != null) return StudioTheme.font("numeric");
      return StudioTheme.font("ui-small");
    }
  }
}
