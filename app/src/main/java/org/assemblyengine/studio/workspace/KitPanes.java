package org.assemblyengine.studio.workspace;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.KeyboardFocusManager;
import java.awt.Window;
import java.awt.event.ActionEvent;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.SequencedMap;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.function.ToIntFunction;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.swing.AbstractAction;
import javax.swing.JDialog;
import javax.swing.JList;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.CommandPalette;
import org.assemblyengine.studio.actions.ContextMenus;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.actions.SiteActions;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.documents.StudioDocument;
import org.assemblyengine.studio.extensions.ModuleContext;
import org.assemblyengine.studio.kits.EngineKits;
import org.assemblyengine.studio.kits.KitDocument;
import org.assemblyengine.studio.kits.KitEditor;
import org.assemblyengine.studio.kits.KitPainting;
import org.assemblyengine.studio.kits.KitView;
import org.assemblyengine.studio.ui.FocusReturn;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.ListRows;
import org.assemblyengine.studio.ui.QuickPicker;
import org.assemblyengine.studio.workspace.dock.PaneRegion;
import org.assemblyengine.studio.workspace.dock.PaneSpec;
import org.assemblyengine.studio.workspace.dock.ToolWindow;
import org.assemblyengine.studio.workspace.editor.FileNavigator;

/// Opens kit files in Studio's grid editor. A `.aekit` file is Studio's own to open, through the
/// Engine. A file of another kind opens through the kit format an extension's Studio module
/// registers. Each open kit is a bottom pane. Saving writes the kit file as a local document; no
/// world or server is involved.
///
/// A `.aekit` pane is a view of the file's editor tab, which holds its text, its unsaved work and
/// its history, saves it and follows the disk. The pane closes with that tab. An extension's kit is
/// held and saved by its pane alone.
///
/// The event thread owns every field and every pane; other threads only read files and post what
/// they read back.
final class KitPanes implements AutoCloseable {
  static final String SAVE = "kit.save";
  static final String NO_PREVIEW = "Open a kit to orbit its preview.";
  static final String HIDDEN_PREVIEW = "Show a kit’s pane to orbit its preview.";
  private static final String PROPOSED = "A proposed kit is read-only until you accept it.";
  private static final int MAX_DEPTH = 8;
  private static final int MAX_BYTES = 1 << 20;
  // A pane's title before the count, which names the file as it was asked for, not as it resolves.
  private static final String NAMED = "studio.kitPaneName";
  // Long enough for a program that replaces a file to have written the new one.
  private static final Executor FILE_IO = work -> Thread.ofVirtual().start(work);

  /// @param offer the extension's offer that opened it, or null for a `.aekit` file
  /// @param editor the grid, or null while a `.aekit` file has none
  /// @param view what a `.aekit` file's pane shows, or null for an extension's kit
  /// @param target what the section and role commands act on for a `.aekit` file, or null for an
  ///   extension's kit
  private record OpenKit(
      Offer offer, String paneId, Path file, KitEditor editor, KitView view, Target target) {}

  /// A `.aekit` kit with a pane, as the commands that change it need it.
  ///
  /// @param document the canonical path of the file
  /// @param file the file, relative to the site
  /// @param shownPath how Studio names it
  /// @param readOnly why it takes no change, or null when it does
  record Target(
      Path document,
      Path file,
      String shownPath,
      String readOnly,
      KitDocument text,
      KitView view) {}

  private record Read(StudioDocument document, KitFiles.Entry entry) {}

  private final KitPlaces places;
  private final Path root;
  // StudioDocument resolves the path inside the site before we compare editable targets.
  private final SequencedMap<Path, OpenKit> open = new LinkedHashMap<>();
  // Unloading a kit removes its pane before an accepted save necessarily finishes.
  private final Set<CompletableFuture<Optional<String>>> pendingSaves = new HashSet<>();
  private ToIntFunction<String> unsavedDecision;
  private KitEditor last;
  private JDialog kitPicker;
  private boolean closed;
  private AwaitedFocus awaited;
  // The saves under way, for Save all to wait for.
  private final Map<KitEditor, CompletableFuture<Optional<String>>> writing = new HashMap<>();
  // How many runs of Save all have kits left to save.
  private int batches;
  // The `.aekit` kits whose tab is on its way, by canonical path.
  private final Map<Path, Opening> opening = new HashMap<>();
  private final KitUseTitles uses;

  /// An open of a kit that has no tab yet, which later requests for the file join.
  private static final class Opening {
    boolean focus;
    final List<Runnable> done = new ArrayList<>();

    void join(boolean wantsKeys, Runnable then) {
      focus |= wantsKeys;
      done.add(then);
    }

    void finished() {
      done.forEach(Runnable::run);
    }
  }

  KitPanes(KitPlaces places, Path root) {
    this.places = places;
    this.root = root.toAbsolutePath().normalize();
    unsavedDecision = places.askUnsavedKit();
    uses = new KitUseTitles(places.language(), places.users(), this::retitle);
  }

  /// Counts again which elements use the open kits, for their panes' titles.
  void elementsChanged() {
    if (!closed && !open.isEmpty()) uses.refresh();
  }

  private void retitle() {
    for (var kit : open.values()) {
      Component body = kit.view() != null ? kit.view() : kit.editor();
      if (!(SwingUtilities.getAncestorOfClass(ToolWindow.class, body) instanceof ToolWindow pane))
        continue;
      var title = title(pane, kit.file());
      if (title.equals(pane.getClientProperty(PaneSpec.TITLE_PROPERTY))) continue;
      pane.putClientProperty(PaneSpec.TITLE_PROPERTY, title);
      places.dock().paneTitleChanged(kit.paneId());
    }
  }

  private String title(ToolWindow pane, Path file) {
    return pane.getClientProperty(NAMED) + uses.suffix(file);
  }

  /// The action and editors for a single mounted format publication.
  Offer offer(
      String componentId,
      String extensionLabel,
      Supplier<Optional<Contributions.KitFormat>> source) {
    var id = ModuleContext.kitOpenId(componentId);
    var offer = new Offer(id, extensionLabel, source);
    // Studio opens .aekit files itself, so a format for that suffix adds no action.
    if (!claimsStudioKits(source))
      places
          .commands()
          .siteActions()
          .register(
              SiteActions.SiteAction.of(
                      offer.action, "Open kit… (" + extensionLabel + ")", offer::choose)
                  .inMenu("File"));
    return offer;
  }

  private static boolean claimsStudioKits(Supplier<Optional<Contributions.KitFormat>> source) {
    try {
      return source.get().filter(format -> "aekit".equals(format.extension())).isPresent();
    } catch (RuntimeException | LinkageError failure) {
      return false;
    }
  }

  /// Lists the site's `.aekit` files and opens the one chosen. Completes after the search and the
  /// resulting picker or pane has been handled.
  CompletableFuture<Void> chooseKit() {
    return CompletableFuture.supplyAsync(this::siteKits, FILE_IO)
        .handleAsync(this::listed, SwingUtilities::invokeLater)
        .thenCompose(result -> result);
  }

  private List<KitFiles.Entry> siteKits() {
    try {
      return KitFiles.list(root);
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
  }

  private CompletableFuture<Void> listed(List<KitFiles.Entry> kits, Throwable failure) {
    if (!closed) {
      if (failure != null) places.commands().status("Studio couldn’t list this site’s kit files.");
      else if (kits.isEmpty()) places.commands().status("This site has no .aekit kit files.");
      else if (kits.size() == 1) return openKit(kits.getFirst().file(), true);
      else showKitPicker(kits);
    }
    return CompletableFuture.completedFuture(null);
  }

  private void showKitPicker(List<KitFiles.Entry> kits) {
    if (kitPicker != null) kitPicker.dispose();
    var picker =
        new QuickPicker<KitFiles.Entry>(
            "kitPicker",
            "Search kits",
            () -> kits,
            KitFiles.Entry::shownPath,
            kit -> "",
            KitFiles.Entry::shownPath,
            KitPanes::row,
            new QuickPicker.Recents(0),
            blank -> "No kit in this site matches your search.",
            kit -> {
              openKit(kit.file(), true);
              return true;
            });
    kitPicker = picker.show(places.window());
  }

  private static ListRows.Cell row(KitFiles.Entry kit) {
    var name = String.valueOf(kit.file().getFileName());
    return new ListRows.Cell(
        name,
        kit.readOnly() == null ? kit.shownPath() : kit.shownPath() + ", read-only",
        Icons.get("design-file"),
        false,
        kit.readOnly() == null ? kit.shownPath() : kit.readOnly());
  }

  /// Opens a `.aekit` file of the site in its pane, read off the EDT, with a tab for its text.
  /// Completes once the pane is up or will not be.
  ///
  /// @param focus whether the pane takes the keyboard
  CompletableFuture<Void> openKit(Path relative, boolean focus) {
    if (closed || !root.resolve(relative).normalize().startsWith(root))
      return CompletableFuture.completedFuture(null);
    // The wait starts with the request: what the builder does during the read counts too.
    if (focus) expectFocus();
    var opened = new CompletableFuture<Void>();
    CompletableFuture.supplyAsync(() -> readKit(relative), FILE_IO)
        .whenComplete((read, failure) ->
            SwingUtilities.invokeLater(() -> {
              if (closed) opened.complete(null);
              else if (failure == null) show(read, focus, () -> opened.complete(null));
              else {
                places.commands().status("Studio couldn’t read " + display(relative) + ".");
                opened.complete(null);
              }
            }));
    return opened;
  }

  private Read readKit(Path relative) {
    var document = readDocument(root.resolve(relative).normalize(), relative);
    try {
      // What a link leads to decides whether the file is a library's.
      var real = root.toRealPath();
      var path = document.path();
      var inside = path.startsWith(real) ? real.relativize(path) : relative;
      return new Read(document, KitFiles.describe(root, inside));
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
  }

  private void show(Read read, boolean focus, Runnable done) {
    var path = read.document().path();
    var existing = open.get(path);
    if (existing != null) {
      reveal(existing, focus && (awaited == null || awaited.owed()));
      if (focus) cancelFocus();
      done.run();
      return;
    }
    var under = opening.get(path);
    if (under != null) {
      under.join(focus, done);
      return;
    }
    var first = new Opening();
    first.join(focus, done);
    opening.put(path, first);
    places
        .tabs()
        .open(
            read.entry().file(),
            path,
            text -> {
              opening.remove(path);
              mountKit(read, text, first.focus);
              first.finished();
            },
            () -> {
              opening.remove(path);
              if (first.focus) cancelFocus();
              var busy = places.tabs().busyReason();
              var refused = "Studio didn’t open " + read.entry().shownPath() + ".";
              places.commands().status(busy == null ? refused : refused + " " + busy);
              first.finished();
            });
  }

  private void reveal(OpenKit kit, boolean focus) {
    if (!focus) {
      places.dock().showPane(kit.paneId());
      return;
    }
    places.dock().focusPane(kit.paneId());
    if (kit.view() != null) kit.view().takeKeys();
    else FocusReturn.request(kit.editor().grid());
  }

  private void expectFocus() {
    cancelFocus();
    awaited = new AwaitedFocus();
  }

  private void cancelFocus() {
    if (awaited != null) awaited.close();
    awaited = null;
  }

  /// Opens a kit a review proposes, from the text accepting would write. It has no file yet, so it
  /// has no tab, takes no painting and offers no text view.
  ///
  /// @param staged where the job keeps the proposed file, which names the pane
  /// @param relative where accepting would write it
  /// @return closes the pane
  Registration openProposed(Path staged, Path relative, String text) {
    var key = root.resolve(staged).normalize();
    var existing = open.get(key);
    if (existing != null) {
      reveal(existing, true);
      return () -> {};
    }
    var document = new KitDocument(fixed(text), places.language(), places.commands()::status);
    var view =
        new KitView(
            document,
            key,
            SitePath.slashed(relative),
            PROPOSED,
            places.language(),
            proposedHost(key, relative));
    var target = new Target(key, relative, SitePath.slashed(relative), PROPOSED, document, view);
    var kit = new OpenKit(null, paneId(key), key, null, view, target);
    open.put(key, kit);
    document.onClose(() -> closed(key, view));
    try {
      register(kit, "Proposed kit " + relative.getFileName(), view);
      view.start();
    } catch (RuntimeException | LinkageError failure) {
      document.close();
      throw failure;
    }
    reveal(kit, true);
    return document::close;
  }

  private static KitDocument.Text fixed(String text) {
    return new KitDocument.Text() {
      @Override
      public String text() {
        return text;
      }

      @Override
      public String locked() {
        return PROPOSED;
      }

      @Override
      public void paint(List<KitPainting.Edit> edits) {
        throw new IllegalStateException(PROPOSED);
      }
    };
  }

  private KitView.Host proposedHost(Path key, Path relative) {
    var tabbed = host(key, relative, null);
    return new KitView.Host() {
      @Override
      public String unavailableReason(String actionId) {
        return tabbed.unavailableReason(actionId);
      }

      @Override
      public void run(String actionId) {
        tabbed.run(actionId);
      }

      @Override
      public void openAsText(int line, int column) {}

      @Override
      public void openAsText(KitDocument.InText painted, EngineKits.Cell cell) {}

      @Override
      public void opened(KitEditor editor) {
        tabbed.opened(editor);
      }

      @Override
      public boolean hasText() {
        return false;
      }

      @Override
      public void save() {}
    };
  }

  private void mountKit(Read read, KitDocument text, boolean focus) {
    var path = read.document().path();
    // Another open of the same file may have mounted it while the tab was read.
    var existing = open.get(path);
    if (closed || existing != null) {
      if (existing != null) reveal(existing, focus);
      return;
    }
    var relative = read.entry().file();
    var view =
        new KitView(
            text,
            path,
            read.entry().shownPath(),
            read.entry().readOnly(),
            places.language(),
            host(path, relative, text));
    var target =
        new Target(
            path,
            read.entry().file(),
            read.entry().shownPath(),
            read.entry().readOnly(),
            text,
            view);
    var kit = new OpenKit(null, paneId(path), path, null, view, target);
    open.put(path, kit);
    text.onClose(() -> closed(path, view));
    boolean owed = false;
    if (focus) {
      if (awaited == null) expectFocus();
      awaited.awaitIn(view);
      owed = awaited.owed();
    }
    try {
      register(kit, relative, view);
      if (open.get(path) != kit) return;
      reveal(kit, owed);
      view.start();
    } catch (RuntimeException | LinkageError failure) {
      discard(kit);
      throw failure;
    }
  }

  /// The tab of a kit closed, and its grid with it.
  private void closed(Path document, KitView view) {
    var kit = open.get(document);
    if (kit != null && kit.view() == view) discard(kit);
    places.refreshAvailability().run();
  }

  private KitView.Host host(Path document, Path relative, KitDocument text) {
    return new KitView.Host() {
      @Override
      public String unavailableReason(String actionId) {
        return KitCommands.changesAKit(actionId)
            ? places.kits().reason(actionId, own(document))
            : places.commands().unavailableReason(actionId);
      }

      @Override
      public void run(String actionId) {
        if (KitCommands.changesAKit(actionId)) places.kits().run(actionId, own(document));
        else MenuBars.dispatch(places.commands(), actionId);
      }

      @Override
      public void openAsText(int line, int column) {
        places.tabs().show(document, line, column);
      }

      @Override
      public void openAsText(KitDocument.InText painted, EngineKits.Cell cell) {
        new EngineKits(places.language())
            .offsetOf(painted.text(), painted.grids(), cell)
            .whenComplete((offset, failure) -> {
              if (closed) return;
              // A cell the engine can't place still leaves the text to show.
              if (failure != null || offset.isEmpty()) places.tabs().show(document, 1, 1);
              else places.tabs().show(document, painted.text(), offset.get());
            });
      }

      @Override
      public void opened(KitEditor editor) {
        gridReady(document, relative, editor);
      }

      @Override
      public void save() {
        saveDocument(document);
      }
    };
  }

  /// The target of the kit at `document`, for the buttons of its own pane.
  private Optional<Target> own(Path document) {
    return Optional.ofNullable(open.get(document)).map(OpenKit::target);
  }

  private void gridReady(Path document, Path relative, KitEditor editor) {
    var kit = open.get(document);
    if (kit == null || kit.view() == null) return;
    boolean first = editors().isEmpty();
    var ready = new OpenKit(null, kit.paneId(), document, editor, kit.view(), kit.target());
    sectionMenu(editor);
    open.put(document, ready);
    editor.previewWith(places.world(), places.blockList(), places.language());
    editor.onSave(() -> save(editor));
    editor.onChange(() -> places.refreshAvailability().run());
    // Orbiting from the palette or a menu turns the preview last used.
    editor.addFocusListener(new LastFocused(editor));
    editor.grid().addFocusListener(new LastFocused(editor));
    editor.preview().addFocusListener(new LastFocused(editor));
    remember(editor);
    if (first) registerSave();
    places.refreshAvailability().run();
    if (awaited != null && awaited.isFor(kit.view())) {
      if (awaited.owed()) FocusReturn.request(editor.grid());
      cancelFocus();
    }
  }

  /// Saves the text of a `.aekit` kit, and says how it went in the status bar.
  CompletableFuture<Optional<String>> saveDocument(Path document) {
    return places
        .tabs()
        .save(document)
        .whenComplete((outcome, failure) -> {
          var kit = open.get(document);
          if (kit != null && outcome != null && outcome.isEmpty())
            places.commands().status("Saved " + kit.target().shownPath() + ".");
          places.refreshAvailability().run();
        });
  }

  /// The `.aekit` kit the section and role commands act on: the one whose pane holds the keys, or
  /// else the one on screen.
  Optional<Target> target() {
    var kit = gridSideOf(keys());
    if (kit != null) return Optional.of(kit.target());
    var view = shownView();
    return open.values().stream()
        .filter(each -> each.view() != null && each.view() == view)
        .map(OpenKit::target)
        .findFirst();
  }

  /// The `.aekit` kit with no section whose pane holds the keys, which has no grid for Save to
  /// find, or null.
  Target keysOnEmptyKit() {
    var kit = gridSideOf(keys());
    return kit != null && kit.view().showsNoSections() ? kit.target() : null;
  }

  /// The section list's menu, which the keys reach too.
  private void sectionMenu(KitEditor editor) {
    var list = editor.sections();
    ContextMenus.MenuOpener show =
        (x, y) -> {
          var menu =
              ContextMenus.build(
                  "Actions for " + list.getSelectedValue(),
                  places.commands(),
                  list,
                  List.of(
                      List.of(KitCommands.NEW_SECTION),
                      List.of(KitCommands.DUPLICATE, KitCommands.RENAME, KitCommands.DELETE)));
          if (menu != null) menu.show(list, x, y);
        };
    ContextMenus.installKeys(
        list, () -> list.getCellBounds(list.getSelectedIndex(), list.getSelectedIndex()), show);
    list.addMouseListener(
        new MouseAdapter() {
          @Override
          public void mousePressed(MouseEvent event) {
            open(event);
          }

          @Override
          public void mouseReleased(MouseEvent event) {
            open(event);
          }

          private void open(MouseEvent event) {
            if (!event.isPopupTrigger()) return;
            int row = list.locationToIndex(event.getPoint());
            if (row >= 0 && list.getCellBounds(row, row).contains(event.getPoint()))
              list.setSelectedIndex(row);
            list.requestFocusInWindow();
            show.open(event.getX(), event.getY());
          }
        });
    bind(list, "F2", KitCommands.RENAME);
    bind(list, "DELETE", KitCommands.DELETE);
    bind(list, "BACK_SPACE", KitCommands.DELETE);
  }

  private void bind(JList<String> list, String key, String action) {
    list.getInputMap().put(KeyStroke.getKeyStroke(key), action);
    list.getActionMap()
        .put(
            action,
            new AbstractAction() {
              @Override
              public void actionPerformed(ActionEvent event) {
                MenuBars.dispatch(places.commands(), action);
              }
            });
  }

  /// Shows the grid of the kit whose text is at `relative`, with its cursor on the row the caret is
  /// on. A grid already open shows what the text holds, so only a new one needs the file.
  ///
  /// @param document the canonical path of the tab's file
  /// @param text the tab's text
  /// @param caret the offset of the caret in it
  void showGrid(Path relative, Path document, String text, int caret) {
    var kits = new EngineKits(places.language());
    var existing = open.get(document);
    CompletableFuture<Void> shown;
    if (existing == null) shown = openKit(relative, true);
    else {
      cancelFocus();
      reveal(existing, true);
      shown = CompletableFuture.completedFuture(null);
    }
    shown
        .thenCompose(up -> kits.read(text))
        .thenCompose(reading ->
            reading instanceof EngineKits.Grids grids
                ? kits.cellAt(text, grids, caret)
                : CompletableFuture.completedFuture(Optional.<EngineKits.Cell>empty()))
        // A text the engine can't place the caret in leaves the grid's cursor where it was.
        .whenComplete((cell, failure) -> {
          if (failure == null) cell.ifPresent(found -> goTo(document, found));
        });
  }

  private void goTo(Path document, EngineKits.Cell cell) {
    var kit = open.get(document);
    if (kit != null && kit.view() != null) kit.view().goTo(cell);
  }

  /// Opens the text where the cursor of `view` is.
  ///
  /// @return false when there is no view
  boolean showText(KitView view) {
    if (view == null) return false;
    view.showText();
    return true;
  }

  /// Opens the text of the `.aekit` kit whose grid side has the keyboard.
  ///
  /// @return false when none has
  boolean showTextFromKeys() {
    var kit = gridSideOf(keys());
    return kit != null && showText(kit.view());
  }

  boolean keysOnGridSide() {
    return gridSideOf(keys()) != null;
  }

  /// Whether the keyboard is on a kit with no text view: an extension's, or a proposed one.
  boolean keysWithoutText() {
    var side = gridSideOf(keys());
    if (side != null) return !side.view().hasText();
    var editor = focused();
    var kit = editor == null ? null : opened(editor);
    return kit != null && kit.view() == null;
  }

  /// The view of a `.aekit` kit on screen, that of the grid last used first, or null. A pane that
  /// shows findings in place of a grid counts.
  KitView shownView() {
    KitView shown = null;
    for (var kit : open.values()) {
      if (kit.view() == null || !kit.view().hasText() || !onScreen(kit.view())) continue;
      if (kit.editor() != null && kit.editor() == last) return kit.view();
      shown = kit.view();
    }
    return shown;
  }

  /// The canonical path of the `.aekit` kit whose pane holds `component`, or null.
  Path documentAt(Component component) {
    var kit = gridSideOf(component);
    return kit == null ? null : kit.file();
  }

  /// The `.aekit` kit whose pane holds `component`. The pane itself counts, which is where the dock
  /// leaves the keys when it maximizes or restores it.
  private OpenKit gridSideOf(Component component) {
    var pane = component == null ? null : places.dock().paneContaining(component);
    if (pane == null) return null;
    for (var kit : open.values()) if (kit.view() != null && kit.paneId().equals(pane)) return kit;
    return null;
  }

  /// Shows the place of a finding in a `.aekit` file: the grid when the engine reads the kit, and
  /// otherwise the text.
  ///
  /// @param current whether the builder still wants this finding
  /// @param asText goes to the place in the text, then runs what it is given
  /// @param done runs when the text is not opened
  void openFinding(
      Path relative, BooleanSupplier current, Consumer<Runnable> asText, Runnable done) {
    CompletableFuture.supplyAsync(() -> readKit(relative), FILE_IO)
        .whenComplete((read, failure) ->
            SwingUtilities.invokeLater(() -> {
              if (closed || !current.getAsBoolean()) done.run();
              else if (failure != null) asText.accept(() -> {});
              else findingRead(read, current, asText, done);
            }));
  }

  private void findingRead(
      Read read, BooleanSupplier current, Consumer<Runnable> asText, Runnable done) {
    var path = read.document().path();
    var existing = open.get(path);
    // A kit with a tab and no grid was opened as text, and stays there.
    if (existing == null && places.tabs().holds(path)) {
      asText.accept(() -> {});
      return;
    }
    if (existing != null) {
      var view = existing.view();
      if (view != null && (view.showsFindings() || existing.editor() == null)) {
        asText.accept(() -> {});
        return;
      }
      // A grid with unsaved work speaks for its tab's text. A clean one may be behind a file that
      // was just written, so the engine is asked about the file.
      if (existing.editor() != null && existing.editor().changed()) {
        reveal(existing, true);
        done.run();
        return;
      }
    }
    new EngineKits(places.language())
        .read(read.document().text())
        .whenComplete((reading, failure) -> {
          if (closed || !current.getAsBoolean()) done.run();
          else if (reading instanceof EngineKits.Grids grids && !grids.kit().sections().isEmpty()) {
            expectFocus();
            if (existing == null) show(read, true, done);
            else {
              reveal(existing, true);
              done.run();
            }
          } else asText.accept(() -> {});
        });
  }

  /// Every extension's kit that Save all would save. A `.aekit` file's painting is in its tab.
  List<Path> paintedFiles() {
    return open.values().stream()
        .filter(kit -> kit.offer() != null && holdsPainting(kit))
        .map(kit -> inSite(kit.file()))
        .toList();
  }

  private Path inSite(Path document) {
    try {
      var real = root.toRealPath();
      return document.startsWith(real) ? real.relativize(document) : document;
    } catch (IOException missing) {
      return document;
    }
  }

  private static boolean holdsPainting(OpenKit kit) {
    return kit.editor() != null && (kit.editor().changed() || kit.editor().saving());
  }

  final class Offer implements Registration {
    private final String action;
    private final String label;
    private Supplier<Optional<Contributions.KitFormat>> source;
    private JDialog picker;

    private Offer(String action, String label, Supplier<Optional<Contributions.KitFormat>> source) {
      this.action = action;
      this.label = label;
      this.source = source;
    }

    private Optional<Contributions.KitFormat> format() {
      return closed || source == null ? Optional.empty() : source.get();
    }

    /// Completes after the file search and the resulting picker or editor has been handled.
    CompletableFuture<Void> choose() {
      var format = format().orElse(null);
      if (format == null) return CompletableFuture.completedFuture(null);
      String ending = "." + format.extension();
      if (format().isEmpty()) return CompletableFuture.completedFuture(null);
      return CompletableFuture.supplyAsync(() -> kitFiles(ending), FILE_IO)
          .handleAsync(
              (files, failure) -> listed(ending, files, failure), SwingUtilities::invokeLater)
          .thenCompose(result -> result);
    }

    private CompletableFuture<Void> listed(String ending, List<Path> files, Throwable failure) {
      if (format().isPresent()) {
        if (failure != null)
          places.commands().status("Studio couldn’t list this site’s kit files.");
        else if (files.isEmpty())
          places.commands().status("This site has no " + ending + " kit files.");
        else if (files.size() == 1) return open(files.getFirst());
        else showPicker(files);
      }
      return CompletableFuture.completedFuture(null);
    }

    private void showPicker(List<Path> files) {
      closePicker();
      var window =
          FileNavigator.createPicker(files, this::open, places.commands()).show(places.window());
      if (format().isEmpty()) {
        window.dispose();
        return;
      }
      picker = window;
      window.addWindowListener(
          new WindowAdapter() {
            @Override
            public void windowClosed(WindowEvent event) {
              if (picker == window) picker = null;
            }
          });
    }

    /// Reads the local document off the EDT. Both the picker and the read can outlive this offer.
    CompletableFuture<Void> open(Path relative) {
      if (format().isEmpty()) return CompletableFuture.completedFuture(null);
      if (KitFiles.isKit(relative)) return openKit(relative, true);
      Path file = root.resolve(relative).normalize();
      if (!file.startsWith(root)) return CompletableFuture.completedFuture(null);
      return CompletableFuture.supplyAsync(() -> readDocument(file, relative), FILE_IO)
          .handleAsync(
              (document, failure) -> {
                if (format().isPresent()) {
                  if (failure == null) show(relative, document);
                  else places.commands().status("Studio couldn’t read " + display(relative) + ".");
                }
                return null;
              },
              SwingUtilities::invokeLater);
    }

    KitEditor show(Path relative, StudioDocument document) {
      var format = format().orElse(null);
      if (format == null) return null;
      var path = document.path();
      var existing = open.get(path);
      if (existing != null) return revisit(existing, relative);
      var editor = createEditor(format, relative, document);
      // Format code can close or replace its own registration from inside read.
      if (editor == null || format().isEmpty()) return null;
      existing = open.get(path);
      if (existing != null) return revisit(existing, relative);
      mountEditor(new OpenKit(this, paneId(path), editor.file(), editor, null, null), relative);
      return editor;
    }

    private KitEditor createEditor(
        Contributions.KitFormat format, Path relative, StudioDocument document) {
      try {
        return new KitEditor(document, display(relative), format);
      } catch (IllegalArgumentException refused) {
        if (format().isPresent())
          places
              .commands()
              .status(
                  refused.getMessage() == null
                      ? display(relative) + " isn’t a kit this extension can read."
                      : refused.getMessage());
      } catch (RuntimeException | LinkageError failure) {
        if (format().isPresent())
          places.commands().status("The extension couldn’t read " + display(relative) + ".");
      }
      return null;
    }

    private KitEditor revisit(OpenKit existing, Path relative) {
      if (existing.offer() == this) {
        places.dock().focusPane(existing.paneId());
        return existing.editor();
      }
      var with = existing.offer() == null ? "" : " with " + existing.offer().label;
      places.commands().status(display(relative) + " is already open" + with + ".");
      return null;
    }

    @Override
    public void close() {
      if (source == null) return;
      // A modal unsaved-changes prompt can dispatch pending opens and picker selections.
      source = null;
      var editors = editors();
      try {
        closePicker();
        places.commands().siteActions().remove(action);
        for (var editor : editors) if (opened(editor) != null) unload(editor);
      } finally {
        for (var editor : editors) KitPanes.this.close(editor);
      }
    }

    private List<KitEditor> editors() {
      return open.values().stream()
          .filter(kit -> kit.offer() == this)
          .map(OpenKit::editor)
          .toList();
    }

    void discardRetiringEditors() {
      if (source == null) editors().forEach(KitPanes.this::close);
    }

    private void closePicker() {
      var window = picker;
      picker = null;
      if (window != null) window.dispose();
    }
  }

  private List<Path> kitFiles(String ending) {
    try (Stream<Path> walk = Files.walk(root, MAX_DEPTH)) {
      return walk.filter(Files::isRegularFile)
          .map(root::relativize)
          .filter(path -> path.getFileName().toString().endsWith(ending))
          .filter(path -> !path.toString().startsWith("."))
          .sorted()
          .toList();
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
  }

  private StudioDocument readDocument(Path file, Path relative) {
    try {
      if (Files.size(file) > MAX_BYTES) throw new IOException("Too large");
      // The same document a design file uses, so saving checks the file on disk first.
      return StudioDocument.openInSite(root, relative);
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
  }

  private void mountEditor(OpenKit kit, Path relative) {
    var editor = kit.editor();
    String id = kit.paneId();
    wire(editor, relative, () -> kit.offer().open(relative));
    boolean first = editors().isEmpty();
    // Reserve the document before registry listeners can dispatch another open.
    open.put(editor.file(), kit);
    remember(editor);
    try {
      if (first) registerSave();
      if (opened(editor) == null) return;
      register(kit, relative, editor);
      if (opened(editor) != null) {
        places.dock().focusPane(id);
        editor.grid().requestFocusInWindow();
      }
    } catch (RuntimeException | LinkageError failure) {
      close(editor);
      throw failure;
    }
  }

  private void wire(KitEditor editor, Path relative, Runnable reopen) {
    editor.onSave(() -> save(editor));
    editor.onChange(() -> places.refreshAvailability().run());
    editor.onConflict(
        changed -> places.decideConflict().applyAsInt(relative),
        () -> {
          // A file that can't be read now would close the painted grid over nothing.
          readDocument(root.resolve(relative).normalize(), relative);
          close(editor);
          reopen.run();
        });
    editor.addFocusListener(new LastFocused(editor));
    editor.grid().addFocusListener(new LastFocused(editor));
  }

  /// Makes `editor` the kit that Save kit saves.
  private void remember(KitEditor editor) {
    last = editor;
  }

  private void registerSave() {
    places
        .commands()
        .siteActions()
        .register(
            SiteActions.SiteAction.of(SAVE, "Save kit", this::saveLast)
                .inMenu("File")
                .availableWhen(this::saveUnavailable));
  }

  private void register(OpenKit kit, Path relative, Component body) {
    register(kit, "Kit " + relative.getFileName(), body);
  }

  private void register(OpenKit kit, String title, Component body) {
    var window = new ToolWindow(kit.paneId(), "Kit", "inspect");
    window.body().add(body, BorderLayout.CENTER);
    window.putClientProperty(NAMED, title);
    window.putClientProperty(PaneSpec.TITLE_PROPERTY, title(window, kit.file()));
    // A pane given up a moment ago may still be listed under this id.
    places.panes().remove(kit.paneId());
    places
        .panes()
        .register(
            new PaneSpec(
                kit.paneId(),
                "Kit",
                "inspect",
                PaneRegion.BOTTOM,
                2_000,
                true,
                true,
                null,
                window));
    uses.refresh();
  }

  List<KitEditor> editors() {
    return open.values().stream().map(OpenKit::editor).filter(Objects::nonNull).toList();
  }

  private String saveUnavailable() {
    if (last == null) return "Open a kit first.";
    if (last.readOnlyReason() != null) return last.readOnlyReason();
    if (last.saving()) return "Wait for the kit to finish saving.";
    if (!last.changed()) return "The kit has no unsaved changes.";
    return null;
  }

  private void saveLast() {
    if (last == null) return;
    save(last);
  }

  /// Saves `editor` and says how it went in the status bar. A `.aekit` file is saved by its tab.
  CompletableFuture<Optional<String>> save(KitEditor editor) {
    var kit = opened(editor);
    if (kit == null || kit.view() == null) return save(editor, KitEditor::save);
    return places
        .tabs()
        .save(kit.file())
        .whenComplete((outcome, failure) -> {
          if (outcome != null && outcome.isEmpty())
            places.commands().status("Saved " + editor.shownPath() + ".");
          places.refreshAvailability().run();
        });
  }

  private CompletableFuture<Optional<String>> save(
      KitEditor editor, Function<KitEditor, CompletableFuture<Optional<String>>> write) {
    var kit = opened(editor);
    if (kit == null || kit.offer() != null && kit.offer().format().isEmpty())
      return CompletableFuture.completedFuture(Optional.of("The kit is closed."));
    return trackSave(editor, write.apply(editor));
  }

  private CompletableFuture<Optional<String>> trackSave(
      KitEditor editor, CompletableFuture<Optional<String>> saving) {
    if (!pendingSaves.add(saving)) return saving;
    var reported =
        saving.whenComplete((outcome, failure) -> {
          pendingSaves.remove(saving);
          if (!editor.saving()) writing.remove(editor);
          if (outcome != null)
            places.commands().status(outcome.orElse("Saved " + editor.shownPath() + "."));
          places.refreshAvailability().run();
        });
    if (!reported.isDone()) writing.put(editor, reported);
    places.refreshAvailability().run();
    return reported;
  }

  /// Where the keys are, or were before the command palette took them to run a command.
  private Component keys() {
    return CommandPalette.focusBeforePalette(focusOwner.get());
  }

  private Supplier<Component> focusOwner =
      () -> KeyboardFocusManager.getCurrentKeyboardFocusManager().getPermanentFocusOwner();

  /// The kit whose pane holds the keyboard focus, which Save then saves, or null.
  KitEditor focused() {
    var owner = keys();
    if (owner == null) return null;
    for (var editor : editors())
      if (editor == owner || SwingUtilities.isDescendingFrom(owner, editor)) return editor;
    return null;
  }

  void focusOwnerForTest(Supplier<Component> owner) {
    focusOwner = owner;
  }

  /// Whether an extension's kit has painting not yet saved.
  boolean unsaved() {
    return formatEditors().stream().anyMatch(KitEditor::changed);
  }

  private List<KitEditor> formatEditors() {
    return open.values().stream().filter(kit -> kit.offer() != null).map(OpenKit::editor).toList();
  }

  /// Whether a kit is being written.
  boolean saving() {
    return !pendingSaves.isEmpty();
  }

  /// Saves every kit with unsaved painting in turn, each as its own Save does. A kit already being
  /// saved is waited for, and saved again only if it still has painting. One that is refused does
  /// not stop the others. The status bar then names those not saved, and `done` hears whether no
  /// painting is left unsaved.
  void saveAll(Consumer<Boolean> done) {
    saveBatch(
        KitEditor::save,
        refused -> {
          if (!refused.isEmpty()) places.commands().status(summary(refused));
          done.accept(refused.isEmpty() && !unsaved());
        });
  }

  /// Saves the painted kits before an agent's turn. As for the design files then, a kit that
  /// changed on disk is not asked about, and `done` hears why the turn can't start, or empty once
  /// no painting is left unsaved.
  void saveAllForAgent(Consumer<Optional<String>> done) {
    var changedOnDisk = new HashSet<String>();
    saveBatch(
        editor -> editor.saveWithoutAsking(() -> changedOnDisk.add(editor.shownPath())),
        refused -> {
          if (!refused.isEmpty()) {
            var path = refused.getFirst().path();
            done.accept(
                Optional.of(
                    changedOnDisk.contains(path)
                        ? path + " changed outside Studio. Your edits are still open."
                        : "Studio couldn’t save " + path + ". Your edits are still open."));
          } else
            done.accept(
                unsaved()
                    ? Optional.of("Some kits changed while Studio was saving.")
                    : Optional.empty());
        });
  }

  private void saveBatch(
      Function<KitEditor, CompletableFuture<Optional<String>>> write,
      Consumer<List<Refusal>> done) {
    var painted = formatEditors().stream().filter(KitEditor::changed).toList();
    batches++;
    saveEach(
        new ArrayDeque<>(painted),
        new ArrayList<>(),
        write,
        refused -> {
          batches--;
          places.refreshAvailability().run();
          done.accept(refused);
        });
  }

  /// Whether a run of Save all has kits left to save.
  boolean savingAll() {
    return batches > 0;
  }

  private void saveEach(
      Deque<KitEditor> left,
      List<Refusal> refused,
      Function<KitEditor, CompletableFuture<Optional<String>>> write,
      Consumer<List<Refusal>> done) {
    var next = left.poll();
    if (next == null) {
      done.accept(refused);
      return;
    }
    var underWay = writing.get(next);
    if (underWay != null) {
      underWay.whenComplete((outcome, failure) -> {
        // A save that reloaded the file has closed this grid.
        if (opened(next) != null) left.addFirst(next);
        saveEach(left, refused, write, done);
      });
      return;
    }
    if (!next.changed()) {
      saveEach(left, refused, write, done);
      return;
    }
    save(next, write)
        .whenComplete((outcome, failure) -> {
          var reason = outcome == null ? Optional.of("Studio couldn’t save the kit.") : outcome;
          reason.ifPresent(why -> refused.add(new Refusal(next.shownPath(), why)));
          saveEach(left, refused, write, done);
        });
  }

  private record Refusal(String path, String reason) {
    /// The reason, saying which kit it is about, which not every reason does.
    String named() {
      return reason.contains(path) ? reason : path + " wasn’t saved. " + reason;
    }
  }

  /// Every kit's name comes first, since the status bar cuts off what does not fit, and a reason
  /// they all share is said once.
  private static String summary(List<Refusal> refused) {
    var first = refused.getFirst();
    if (refused.size() == 1) return first.named();
    var shared = refused.stream().allMatch(each -> each.reason().equals(first.reason()));
    var reasons =
        shared
            ? first.reason()
            : refused.stream().map(Refusal::named).collect(Collectors.joining(" "));
    var names = refused.stream().map(Refusal::path).collect(Collectors.joining(", "));
    return "Studio didn’t save " + names + ". " + reasons;
  }

  void unsavedDecisionForTest(ToIntFunction<String> decision) {
    unsavedDecision = decision;
  }

  /// Closes a kit whose extension is turning off. Unsaved painting is asked about first, while the
  /// format can still write it. Only an explicit Save writes the kit.
  private void unload(KitEditor editor) {
    editor.onConflict(
        changed -> places.decideConflict().applyAsInt(Path.of(editor.shownPath())),
        () ->
            places
                .commands()
                .status("Reopen " + editor.shownPath() + " once its extension is on."));
    if (!closed && editor.changed()) {
      int choice =
          unsavedDecision.applyAsInt(
              "Save changes to "
                  + editor.shownPath()
                  + "? Its extension is turning off, so the kit closes.");
      if (choice == 0 && opened(editor) != null) trackSave(editor, editor.saveOnUnload());
    }
    close(editor);
  }

  private void close(KitEditor editor) {
    var kit = opened(editor);
    if (kit != null) discard(kit);
  }

  private void discard(OpenKit kit) {
    if (forget(kit)) removePane(kit);
  }

  /// Gives the file up, leaving the pane for [#removePane].
  private boolean forget(OpenKit kit) {
    if (!open.remove(kit.file(), kit)) return false;
    var view = kit.view();
    if (view != null) {
      view.close();
      if (awaited != null && awaited.isFor(view)) cancelFocus();
    }
    if (kit.editor() != null) retire(kit.editor());
    return true;
  }

  /// The kit whose preview the orbit actions turn: the one last used while it is on screen, or else
  /// one that is, and null while none is.
  private KitEditor orbited() {
    if (last != null && onScreen(last.preview())) return last;
    return editors().stream().filter(kit -> onScreen(kit.preview())).findFirst().orElse(null);
  }

  /// Whether nothing above `preview` hides it, up to the window or the dock the panes are in. A
  /// window with no display shows nothing, so this can't ask whether the preview is showing.
  private boolean onScreen(Component preview) {
    for (var at = preview; at != null; at = at.getParent()) {
      if (!at.isVisible()) return false;
      if (at == places.dock().component() || at instanceof Window) return true;
    }
    return false;
  }

  /// Why no preview on screen can orbit, or null when one can.
  String orbitUnavailable() {
    if (last == null) return NO_PREVIEW;
    var editor = orbited();
    if (editor == null) return HIDDEN_PREVIEW;
    return editor.orbits() ? null : "This kit’s preview is a flat drawing.";
  }

  void orbit(String action) {
    var editor = orbited();
    if (editor != null) editor.orbit(action);
  }

  /// Closes a grid already taken out of the open kits.
  private void retire(KitEditor editor) {
    if (last == editor) last = editors().isEmpty() ? null : editors().getLast();
    editor.releaseFormat();
    if (editors().isEmpty()) places.commands().siteActions().remove(SAVE);
  }

  private void removePane(OpenKit kit) {
    // The same file may have a new pane under the same id by now.
    if (!open.containsKey(kit.file())) places.panes().remove(kit.paneId());
  }

  private OpenKit opened(KitEditor editor) {
    var kit = open.get(editor.file());
    return kit != null && kit.editor() == editor ? kit : null;
  }

  private String paneId(Path document) {
    // A layout key follows the canonical site-relative path, regardless of provider or open order.
    var key = document.startsWith(root) ? root.relativize(document) : document;
    try {
      var hash = MessageDigest.getInstance("SHA-256");
      var bytes = key.toString().getBytes(StandardCharsets.UTF_8);
      return "kit." + HexFormat.of().formatHex(hash.digest(bytes));
    } catch (NoSuchAlgorithmException failure) {
      throw new IllegalStateException("SHA-256 is part of every Java runtime", failure);
    }
  }

  private static String display(Path relative) {
    return relative.toString().replace('\\', '/');
  }

  @Override
  public void close() {
    closed = true;
    cancelFocus();
    if (kitPicker != null) kitPicker.dispose();
    for (var kit : List.copyOf(open.values())) discard(kit);
  }

  private final class LastFocused extends FocusAdapter {
    private final KitEditor editor;

    LastFocused(KitEditor editor) {
      this.editor = editor;
    }

    @Override
    public void focusGained(FocusEvent event) {
      if (opened(editor) == null) return;
      remember(editor);
      places.refreshAvailability().run();
    }
  }
}
