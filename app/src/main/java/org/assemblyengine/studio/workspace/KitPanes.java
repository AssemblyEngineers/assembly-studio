package org.assemblyengine.studio.workspace;

import static java.util.Objects.requireNonNull;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.KeyboardFocusManager;
import java.awt.Window;
import java.awt.event.ActionEvent;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.SequencedMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.swing.AbstractAction;
import javax.swing.JDialog;
import javax.swing.JList;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.CommandPalette;
import org.assemblyengine.studio.actions.ContextMenus;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.actions.SiteActions;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.documents.StudioDocument;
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
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.jspecify.annotations.Nullable;

/// Opens the site's `.aekit` files in Studio's grid editor, through the Engine. Each open kit is a
/// bottom pane. Saving writes the kit file as a local document; no world or server is involved.
///
/// A pane is a view of the file's editor tab, which holds its text, its unsaved work and its
/// history, saves it and follows the disk. The pane closes with that tab. A kit a review proposes
/// has no file yet, so its pane holds the proposed text and takes no change.
///
/// The event thread owns every field and every pane; other threads only read files and post what
/// they read back.
final class KitPanes implements AutoCloseable {
  static final String SAVE = "kit.save";
  static final String NO_PREVIEW = "Open a kit to orbit its preview.";
  static final String HIDDEN_PREVIEW = "Show a kit’s pane to orbit its preview.";
  private static final String PROPOSED = "A proposed kit is read-only until you accept it.";
  private static final int MAX_BYTES = 1 << 20;
  // A pane's title before the count, which names the file as it was asked for, not as it resolves.
  private static final String NAMED = "studio.kitPaneName";
  // Long enough for a program that replaces a file to have written the new one.
  private static final Executor FILE_IO = work -> Thread.ofVirtual().start(work);

  /// @param editor the grid, or null while there is none
  /// @param view what the pane shows
  /// @param target what the section and role commands act on
  private record OpenKit(
      String paneId, Path file, @Nullable KitEditor editor, KitView view, Target target) {}

  /// A kit with a pane, as the commands that change it need it.
  ///
  /// @param document the canonical path of the file
  /// @param file the file, relative to the site
  /// @param shownPath how Studio names it
  /// @param readOnly why it takes no change, or null when it does
  record Target(
      Path document,
      Path file,
      String shownPath,
      @Nullable String readOnly,
      KitDocument text,
      KitView view) {}

  private record Read(StudioDocument document, KitFiles.Entry entry) {}

  private final KitPlaces places;
  private final Path root;
  private final DemoSite site;
  // StudioDocument resolves the path inside the site before we compare editable targets.
  private final SequencedMap<Path, OpenKit> open = new LinkedHashMap<>();
  private @Nullable KitEditor last;
  private @Nullable JDialog kitPicker;
  private boolean closed;
  private @Nullable AwaitedFocus awaited;
  // The kits whose tab is on its way, by canonical path.
  private final Map<Path, Opening> opening = new HashMap<>();
  private final KitUseTitles uses;
  private final Runnable stopFollowing;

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

  KitPanes(KitPlaces places, DemoSite site) {
    this.site = site;
    this.places = places;
    this.root = site.root().toAbsolutePath().normalize();
    uses = new KitUseTitles(places.language(), places.users(), this::retitle);
    stopFollowing =
        places
            .commands()
            .onAvailabilityChanged(
                () -> List.copyOf(open.values()).forEach(kit -> kit.view().availabilityChanged()));
  }

  /// Counts again which elements use the open kits, for their panes' titles.
  void elementsChanged() {
    if (!closed && !open.isEmpty()) uses.refresh();
  }

  private void retitle() {
    for (var kit : open.values()) {
      if (!(SwingUtilities.getAncestorOfClass(ToolWindow.class, kit.view())
          instanceof ToolWindow pane)) continue;
      var title = title(pane, kit.file());
      if (title.equals(pane.getClientProperty(PaneSpec.TITLE_PROPERTY))) continue;
      pane.putClientProperty(PaneSpec.TITLE_PROPERTY, title);
      places.dock().paneTitleChanged(kit.paneId());
    }
  }

  private String title(ToolWindow pane, Path file) {
    return pane.getClientProperty(NAMED) + uses.suffix(file);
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
      return KitFiles.list(new SiteScope(site));
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
  }

  private CompletableFuture<Void> listed(List<KitFiles.Entry> kits, @Nullable Throwable failure) {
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
    return openTarget(relative, focus).thenAccept(kit -> {});
  }

  /// As [#openKit], and completes with the kit that then has the pane, or empty when none came up.
  CompletableFuture<Optional<Target>> openTarget(Path relative, boolean focus) {
    if (closed || !root.resolve(relative).normalize().startsWith(root))
      return CompletableFuture.completedFuture(Optional.empty());
    // The wait starts with the request: what the builder does during the read counts too.
    if (focus) expectFocus();
    var opened = new CompletableFuture<Optional<Target>>();
    CompletableFuture.supplyAsync(() -> readKit(relative), FILE_IO)
        .whenComplete((read, failure) ->
            SwingUtilities.invokeLater(() -> {
              if (closed) opened.complete(Optional.empty());
              else if (failure == null)
                show(read, focus, () -> opened.complete(own(read.document().path())));
              else {
                places.commands().status("Studio couldn’t read " + display(relative) + ".");
                opened.complete(Optional.empty());
              }
            }));
    return opened;
  }

  /// The kit with a pane whose file is the one at `relative`, under whatever name it was opened.
  Optional<Target> at(Path relative) {
    try {
      return own(root.resolve(relative).toRealPath());
    } catch (IOException gone) {
      return Optional.empty();
    }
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
    kit.view().takeKeys();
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
    var kit = new OpenKit(paneId(key), key, null, view, target);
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
      public @Nullable String unavailableReason(String actionId) {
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
    var kit = new OpenKit(paneId(path), path, null, view, target);
    open.put(path, kit);
    text.onClose(() -> closed(path, view));
    boolean owed = false;
    if (focus) {
      if (awaited == null) expectFocus();
      var wait = requireNonNull(awaited); // expectFocus has made one if none was kept.
      wait.awaitIn(view);
      owed = wait.owed();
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

  private KitView.Host host(Path document, Path relative, @Nullable KitDocument text) {
    return new KitView.Host() {
      @Override
      public @Nullable String unavailableReason(String actionId) {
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

      @Override
      public boolean offersCopy() {
        return true;
      }

      @Override
      public void copy() {
        places.kits().copy(relative);
      }
    };
  }

  /// The target of the kit at `document`, for the buttons of its own pane.
  private Optional<Target> own(Path document) {
    return Optional.ofNullable(open.get(document)).map(OpenKit::target);
  }

  private void gridReady(Path document, Path relative, KitEditor editor) {
    var kit = open.get(document);
    if (kit == null) return;
    boolean first = editors().isEmpty();
    var ready = new OpenKit(kit.paneId(), document, editor, kit.view(), kit.target());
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

  /// Saves the text of a kit, and says how it went in the status bar.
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

  /// The kit the section and role commands act on: the one whose pane holds the keys, or else the
  /// one on screen.
  Optional<Target> target() {
    var kit = gridSideOf(keys());
    if (kit != null) return Optional.of(kit.target());
    var view = shownView();
    return open.values().stream()
        .filter(each -> each.view() == view)
        .map(OpenKit::target)
        .findFirst();
  }

  /// The kit with no section whose pane holds the keys, which has no grid for Save to find, or
  /// null.
  @Nullable Target keysOnEmptyKit() {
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
    if (kit != null) kit.view().goTo(cell);
  }

  /// Opens the text where the cursor of `view` is.
  ///
  /// @return false when there is no view
  boolean showText(@Nullable KitView view) {
    if (view == null) return false;
    view.showText();
    return true;
  }

  /// Opens the text of the kit whose grid side has the keyboard.
  ///
  /// @return false when none has
  boolean showTextFromKeys() {
    var kit = gridSideOf(keys());
    return kit != null && showText(kit.view());
  }

  boolean keysOnGridSide() {
    return gridSideOf(keys()) != null;
  }

  /// Whether the keyboard is on a kit with no text view, as a proposed one is.
  boolean keysWithoutText() {
    var side = gridSideOf(keys());
    return side != null && !side.view().hasText();
  }

  /// The view of a kit on screen, that of the grid last used first, or null. A pane that shows
  /// findings in place of a grid counts.
  @Nullable KitView shownView() {
    KitView shown = null;
    for (var kit : open.values()) {
      if (!kit.view().hasText() || !onScreen(kit.view())) continue;
      if (kit.editor() != null && kit.editor() == last) return kit.view();
      shown = kit.view();
    }
    return shown;
  }

  /// The canonical path of the kit whose pane holds `component`, or null.
  @Nullable Path documentAt(@Nullable Component component) {
    var kit = gridSideOf(component);
    return kit == null ? null : kit.file();
  }

  /// The kit whose pane holds `component`. The pane itself counts, which is where the dock leaves
  /// the keys when it maximizes or restores it.
  private @Nullable OpenKit gridSideOf(@Nullable Component component) {
    var pane = component == null ? null : places.dock().paneContaining(component);
    if (pane == null) return null;
    for (var kit : open.values()) if (kit.paneId().equals(pane)) return kit;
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
      if (view.showsFindings() || existing.editor() == null) {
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

  private StudioDocument readDocument(Path file, Path relative) {
    try {
      if (Files.size(file) > MAX_BYTES) throw new IOException("Too large");
      // The same document a design file uses, so saving checks the file on disk first.
      return site.world().isPresent()
          ? StudioDocument.openWorld(site, relative)
          : StudioDocument.openInSite(root, relative);
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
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

  private @Nullable String saveUnavailable() {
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

  /// Saves the kit of `editor` by its tab, and says how it went in the status bar.
  CompletableFuture<Optional<String>> save(KitEditor editor) {
    var kit = opened(editor);
    if (kit == null) return CompletableFuture.completedFuture(Optional.of("The kit is closed."));
    return places
        .tabs()
        .save(kit.file())
        .whenComplete((outcome, failure) -> {
          if (outcome != null && outcome.isEmpty())
            places.commands().status("Saved " + editor.shownPath() + ".");
          places.refreshAvailability().run();
        });
  }

  /// Where the keys are, or were before the command palette took them to run a command.
  private @Nullable Component keys() {
    return CommandPalette.focusBeforePalette(focusOwner.get());
  }

  private Supplier<@Nullable Component> focusOwner =
      () -> KeyboardFocusManager.getCurrentKeyboardFocusManager().getPermanentFocusOwner();

  /// The kit whose pane holds the keyboard focus, which Save then saves, or null.
  @Nullable KitEditor focused() {
    var owner = keys();
    if (owner == null) return null;
    for (var editor : editors())
      if (editor == owner || SwingUtilities.isDescendingFrom(owner, editor)) return editor;
    return null;
  }

  void focusOwnerForTest(Supplier<@Nullable Component> owner) {
    focusOwner = owner;
  }

  private void discard(OpenKit kit) {
    if (forget(kit)) removePane(kit);
  }

  /// Gives the file up, leaving the pane for [#removePane].
  private boolean forget(OpenKit kit) {
    if (!open.remove(kit.file(), kit)) return false;
    var view = kit.view();
    view.close();
    if (awaited != null && awaited.isFor(view)) cancelFocus();
    if (kit.editor() != null) retire(kit.editor());
    return true;
  }

  /// The kit whose preview the orbit actions turn: the one last used while it is on screen, or else
  /// one that is, and null while none is.
  private @Nullable KitEditor orbited() {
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
  @Nullable String orbitUnavailable() {
    if (last == null) return NO_PREVIEW;
    var editor = orbited();
    if (editor == null) return HIDDEN_PREVIEW;
    return editor.orbits() ? null : "This kit’s preview is a flat drawing.";
  }

  void orbit(String action) {
    var editor = orbited();
    if (editor != null) editor.orbit(action);
  }

  /// Stops counting a grid that closed: Save kit and the orbit actions no longer reach it.
  private void retire(KitEditor editor) {
    if (last == editor) last = editors().isEmpty() ? null : editors().getLast();
    if (editors().isEmpty()) places.commands().siteActions().remove(SAVE);
  }

  private void removePane(OpenKit kit) {
    // The same file may have a new pane under the same id by now.
    if (!open.containsKey(kit.file())) places.panes().remove(kit.paneId());
  }

  private @Nullable OpenKit opened(KitEditor editor) {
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
    stopFollowing.run();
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
