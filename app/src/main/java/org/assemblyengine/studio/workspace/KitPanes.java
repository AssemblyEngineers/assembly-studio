package org.assemblyengine.studio.workspace;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.KeyboardFocusManager;
import java.awt.Window;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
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
import javax.swing.JDialog;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.actions.SiteActions;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.documents.StudioDocument;
import org.assemblyengine.studio.extensions.ModuleContext;
import org.assemblyengine.studio.kits.EngineKits;
import org.assemblyengine.studio.kits.KitEditor;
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
/// world or server is involved. A `.aekit` pane follows its file on disk, as far as that loses no
/// painting.
///
/// The event thread owns every field and every pane. A change on disk is noticed on the site
/// watcher's thread and reaches [#reread()] on the event thread; other threads only read files and
/// post what they read back.
final class KitPanes implements AutoCloseable {
  static final String SAVE = "kit.save";
  static final String NO_PREVIEW = "Open a kit to orbit its preview.";
  static final String HIDDEN_PREVIEW = "Show a kit’s pane to orbit its preview.";
  private static final int MAX_DEPTH = 8;
  private static final int MAX_BYTES = 1 << 20;
  // Long enough for a program that replaces a file to have written the new one.
  private static final int RETRY_MILLIS = 250;
  private static final Executor FILE_IO = work -> Thread.ofVirtual().start(work);

  /// @param offer the extension's offer that opened it, or null for a `.aekit` file
  /// @param editor the grid, or null while a `.aekit` file has none
  /// @param view what a `.aekit` file's pane shows, or null for an extension's kit
  private record OpenKit(Offer offer, String paneId, Path file, KitEditor editor, KitView view) {}

  private record Read(StudioDocument document, KitFiles.Entry entry) {}

  /// A kit file as a later reading finds it.
  ///
  /// @param read null when the file is gone or Studio can't read it
  private record OnDisk(Read read, boolean deleted) {}

  /// Why the last reading of an open file found no text.
  private enum Lost {
    DELETED,
    UNREADABLE
  }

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
  // Why the kit grids wait while something else writes the site's files, or null.
  private String held;
  // The files now being opened as text in place of their panes, and how many opens of each.
  private final Map<Path, Integer> yielding = new HashMap<>();
  private AwaitedFocus awaited;
  // The `.aekit` files being read again, each with the number of its newest reading. An older
  // reading's answer is dropped, and so is one that a save has overtaken.
  private final Map<Path, Long> reading = new HashMap<>();
  private long readings;
  // The files to read again once their save ends.
  private final Set<Path> readAfterSave = new HashSet<>();
  // The open files the last reading found no text in.
  private final Map<Path, Lost> lost = new HashMap<>();
  // The files already given their one further reading since they were last read.
  private final Set<Path> retried = new HashSet<>();
  // The files whose pane has shown a grid. A reading that fails never closes one.
  private final Set<Path> gridded = new HashSet<>();
  // The files a restore wrote over agreed painting, whose next reading replaces the grid. Until
  // that reading ends, the grid takes no painting.
  private final Set<Path> restored = new HashSet<>();
  // The file of the kit in use, which Save kit means again when its grid, read again, is back.
  private Path inUse;
  // The saves under way, for Save all to wait for.
  private final Map<KitEditor, CompletableFuture<Optional<String>>> writing = new HashMap<>();
  // How many runs of Save all have kits left to save.
  private int batches;
  private Executor answers = SwingUtilities::invokeLater;

  KitPanes(KitPlaces places, Path root) {
    this.places = places;
    this.root = root.toAbsolutePath().normalize();
    unsavedDecision = places.askUnsavedKit();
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

  /// Opens a `.aekit` file of the site in its pane, read off the EDT.
  ///
  /// @param focus whether the pane takes the keyboard
  CompletableFuture<Void> openKit(Path relative, boolean focus) {
    if (closed || !root.resolve(relative).normalize().startsWith(root))
      return CompletableFuture.completedFuture(null);
    // The wait starts with the request: what the builder does during the read counts too.
    if (focus) expectFocus();
    return CompletableFuture.supplyAsync(() -> readKit(relative), FILE_IO)
        .handleAsync(
            (read, failure) -> {
              if (closed) return null;
              if (failure == null) show(read, focus);
              else places.commands().status("Studio couldn’t read " + display(relative) + ".");
              return null;
            },
            SwingUtilities::invokeLater);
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

  private void show(Read read, boolean focus) {
    var path = read.document().path();
    var existing = open.get(path);
    if (existing != null && hasGrid(existing)) {
      reveal(existing, focus && (awaited == null || awaited.owed()));
      if (focus) cancelFocus();
      return;
    }
    // A pane with no grid holds nothing unsaved, so the file is read afresh.
    if (existing != null) discard(existing);
    // A library's grid and text tab are both read-only, so they may be open together.
    if (read.entry().readOnly() == null && places.texts().show(path, focus)) {
      places
          .commands()
          .status(
              read.entry().shownPath()
                  + " is open as text. Close its tab to paint it on the grid.");
      return;
    }
    mountKit(read, focus);
  }

  private void reveal(OpenKit kit, boolean focus) {
    if (!focus) {
      places.dock().showPane(kit.paneId());
      return;
    }
    places.dock().focusPane(kit.paneId());
    if (kit.editor() != null) FocusReturn.request(kit.editor().grid());
  }

  private void expectFocus() {
    cancelFocus();
    awaited = new AwaitedFocus();
  }

  private void cancelFocus() {
    if (awaited != null) awaited.close();
    awaited = null;
  }

  private void mountKit(Read read, boolean focus) {
    var document = read.document();
    var path = document.path();
    var relative = read.entry().file();
    var view =
        new KitView(
            document,
            read.entry().shownPath(),
            read.entry().readOnly(),
            places.language(),
            host(path, relative));
    var kit = new OpenKit(null, paneId(path), path, null, view);
    open.put(path, kit);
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
      // The file may have changed since it was read, before there was a pane to hear of it.
      reread(path);
    } catch (RuntimeException | LinkageError failure) {
      discard(kit);
      throw failure;
    }
  }

  private KitView.Host host(Path document, Path relative) {
    return new KitView.Host() {
      @Override
      public String unavailableReason(String actionId) {
        return places.commands().unavailableReason(actionId);
      }

      @Override
      public void run(String actionId) {
        MenuBars.dispatch(places.commands(), actionId);
      }

      @Override
      public void openAsText(int line, int column) {
        KitPanes.this.openAsText(document, relative, line, column);
      }

      @Override
      public void opened(KitEditor editor) {
        gridReady(document, relative, editor);
      }
    };
  }

  private void gridReady(Path document, Path relative, KitEditor editor) {
    var kit = open.get(document);
    if (kit == null || kit.view() == null) return;
    boolean first = editors().isEmpty();
    boolean replaced = !gridded.add(document);
    var ready = new OpenKit(null, kit.paneId(), document, editor, kit.view());
    open.put(document, ready);
    editor.reportSavesTo(places.language());
    editor.previewWith(places.world(), places.blockList(), places.language());
    wire(editor, relative, () -> openKit(relative, true));
    // Orbiting from the palette or a menu turns the preview last used.
    editor.preview().addFocusListener(new LastFocused(editor));
    if (held != null) editor.hold(held);
    // The file can go while the engine reads what it held.
    if (lost.containsKey(document)) editor.outsideChange(lostNotice(ready));
    // A grid read again takes Save kit only for the kit in use, or when it is the one grid to save.
    if (!replaced || document.equals(inUse)) remember(editor);
    else if (last == null) last = editor;
    if (first) registerSave();
    places.refreshAvailability().run();
    if (awaited != null && awaited.isFor(kit.view())) {
      if (awaited.owed()) FocusReturn.request(editor.grid());
      cancelFocus();
    }
  }

  private void openAsText(Path document, Path relative, int line, int column) {
    var kit = open.get(document);
    if (kit == null) return;
    var editor = kit.editor();
    if (editor != null && (editor.changed() || editor.saving())) {
      places
          .commands()
          .status(
              "Save "
                  + editor.shownPath()
                  + " before opening it as text, so the painted cells aren’t lost.");
      return;
    }
    giveWay(kit, true, settled -> places.texts().open(relative, line, column, settled));
  }

  /// Hands a file to the text editor. The grid takes no painting meanwhile, and its pane goes only
  /// once a tab holds the file. Otherwise the pane stays.
  ///
  /// @param say whether a text that didn't open is reported here
  /// @param openText opens the text, and runs what it is given once the tab is open or will not be
  private void giveWay(OpenKit kit, boolean say, Consumer<Runnable> openText) {
    var file = kit.file();
    var view = kit.view();
    yielding.merge(file, 1, Integer::sum);
    if (kit.editor() != null) kit.editor().hold("Opening as text.");
    openText.accept(() -> gaveWay(file, view, say));
  }

  private void gaveWay(Path file, KitView view, boolean say) {
    yielding.computeIfPresent(file, (path, opens) -> opens == 1 ? null : opens - 1);
    var kit = open.get(file);
    if (kit == null || kit.view() != view) return;
    if (places.texts().holds(file)) {
      discard(kit);
      return;
    }
    if (kit.editor() != null && !yielding.containsKey(file)) kit.editor().hold(held);
    if (!say) return;
    var busy = places.texts().busyReason();
    var refused = "Studio didn’t open " + view.shownPath() + " as text.";
    places.commands().status(busy == null ? refused : refused + " " + busy);
  }

  /// Whether the grid holds this document for painting, so it must not also open as text. A pane
  /// with no grid, or one giving way, gives the file up to the tab.
  ///
  /// @param asked whether the builder asked for the file, so that a refusal says why
  boolean claim(Path document, boolean asked) {
    var kit = open.get(document);
    if (kit == null || kit.offer() != null) return false;
    if (!hasGrid(kit) || yielding.containsKey(document) && !holdsPainting(kit)) {
      // Once the tab is up. Removing the pane now would change the dock under the source being
      // opened, which is then dropped as a change of place, and the tab may yet not open.
      var view = kit.view();
      SwingUtilities.invokeLater(() -> giveUpIfShown(document, view));
      return false;
    }
    if (kit.editor().readOnlyReason() != null) return false;
    if (!asked) return true;
    reveal(kit, true);
    places
        .commands()
        .status(
            kit.editor().shownPath() + " is open on the grid. Use Open as text there to switch.");
    return true;
  }

  private void giveUpIfShown(Path document, KitView view) {
    var kit = open.get(document);
    if (kit != null && kit.view() == view && places.texts().holds(document)) discard(kit);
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
    if (existing == null && places.texts().show(path, false)) {
      asText.accept(() -> {});
      return;
    }
    if (existing != null && holdsPainting(existing)) {
      reveal(existing, true);
      places
          .commands()
          .status(
              existing.editor().shownPath()
                  + " has unsaved painting. Save it before going to the finding.");
      done.run();
      return;
    }
    new EngineKits(places.language())
        .read(read.document().text())
        .whenComplete((reading, failure) -> {
          if (closed || !current.getAsBoolean()) done.run();
          else if (reading instanceof EngineKits.Grids grids && !grids.kit().sections().isEmpty()) {
            showCurrent(read);
            done.run();
          } else textInstead(path, asText);
        });
  }

  /// A library's grid stays beside its text, which is read-only too.
  private void textInstead(Path document, Consumer<Runnable> asText) {
    var kit = open.get(document);
    boolean stays =
        kit == null || kit.offer() != null || hasGrid(kit) && kit.editor().readOnlyReason() != null;
    if (stays) asText.accept(() -> {});
    else giveWay(kit, false, asText);
  }

  /// The kits with painting not yet on disk, as paths in the site.
  List<Path> unsavedFiles() {
    return open.values().stream()
        .filter(kit -> kit.view() != null && holdsPainting(kit))
        .map(kit -> inSite(kit.file()))
        .toList();
  }

  /// Every kit that Save all would save, those in an extension's format included.
  List<Path> paintedFiles() {
    return open.values().stream()
        .filter(KitPanes::holdsPainting)
        .map(kit -> inSite(kit.file()))
        .toList();
  }

  /// Makes painting and saving of every `.aekit` grid wait, one opened meanwhile included.
  void hold(String reason) {
    held = reason;
    for (var kit : open.values())
      if (kit.view() != null && kit.editor() != null) kit.editor().hold(holdFor(kit.file()));
    places.refreshAvailability().run();
  }

  private String holdFor(Path file) {
    return held == null && restored.contains(file) ? "Reading the restored file." : held;
  }

  void release() {
    hold(null);
  }

  /// Reads again each `.aekit` pane whose file the disk no longer agrees with, whatever wrote it. A
  /// grid with unsaved painting stays and says that its file changed, and its save then asks. The
  /// grid of a file that is deleted or can't be read stays too. Studio's own save agrees with its
  /// grid, so it changes nothing.
  void reread() {
    for (var kit : List.copyOf(open.values())) if (kit.view() != null) reread(kit.file());
  }

  private void reread(Path document) {
    var kit = open.get(document);
    if (kit == null || kit.view() == null) return;
    // What a file holds during its own save says nothing yet.
    if (kit.editor() != null && kit.editor().saving()) {
      readAfterSave.add(document);
      return;
    }
    long asked = ++readings;
    reading.put(document, asked);
    var relative = inSite(document);
    CompletableFuture.supplyAsync(() -> onDisk(relative), FILE_IO)
        .whenComplete((found, failure) ->
            answers.execute(() -> {
              if (reading.remove(document, asked))
                reread(document, failure == null ? found : new OnDisk(null, false));
            }));
  }

  private OnDisk onDisk(Path relative) {
    try {
      return new OnDisk(readKit(relative), false);
    } catch (UncheckedIOException failure) {
      return new OnDisk(null, Files.notExists(root.resolve(relative)));
    }
  }

  private void reread(Path document, OnDisk found) {
    var kit = open.get(document);
    if (closed || kit == null || kit.view() == null) return;
    var read = found.read();
    if (read == null) {
      unread(kit, found.deleted() ? Lost.DELETED : Lost.UNREADABLE);
      return;
    }
    lost.remove(document);
    retried.remove(document);
    if (restored.remove(document)) {
      replaceGrid(kit, read);
      return;
    }
    if (holdsPainting(kit)) {
      var editor = kit.editor();
      boolean agrees = read.document().text().equals(editor.text());
      tell(editor, agrees ? null : changedNotice(editor));
      return;
    }
    if (kit.editor() != null) kit.editor().outsideChange(null);
    if (!read.document().text().equals(kit.view().text())) replaceGrid(kit, read);
  }

  /// A reading that found no text. A pane that has shown a grid stays and says why, so that a file
  /// caught while another program replaced it costs nothing.
  private void unread(OpenKit kit, Lost why) {
    var document = kit.file();
    if (why == Lost.UNREADABLE && !gridded.contains(document)) {
      places.commands().status("Studio couldn’t read " + kit.view().shownPath() + ".");
      discard(kit);
      return;
    }
    // After a second reading with no restored file, the painting is all there is of the kit, so
    // the grid has to paint and save it again.
    if (retried.contains(document) && restored.remove(document) && kit.editor() != null)
      kit.editor().hold(held);
    boolean news = lost.put(document, why) != why;
    if (kit.editor() != null) tell(kit.editor(), lostNotice(kit));
    else if (news) places.commands().status(lostNotice(kit));
    // One more reading in a moment, since no event may follow. Only a reading that finds text
    // allows another, so a file that stays unreadable is not read without end.
    if (retried.add(document)) {
      var again = new Timer(RETRY_MILLIS, event -> reread(document));
      again.setRepeats(false);
      again.start();
    }
  }

  /// The kits whose painting a restore may drop once the builder has agreed, by path in the site,
  /// each with the revision of the painting. One being saved is left out, since its bytes can still
  /// reach the file.
  Map<Path, Long> droppable() {
    var painted = new HashMap<Path, Long>();
    for (var kit : open.values())
      if (kit.view() != null && holdsPainting(kit) && !kit.editor().saving())
        painted.put(inSite(kit.file()), kit.editor().editRevision());
    return painted;
  }

  /// Drops the agreed painting of the kits a restore has written or deleted. A deleted kit's grid
  /// closes, as its tab would. A written one takes no more painting and is replaced by the next
  /// reading, which [#reread()] asks for.
  void drop(Set<Path> written, Set<Path> deleted) {
    for (var kit : List.copyOf(open.values())) {
      if (kit.view() == null || kit.editor() == null) continue;
      var file = inSite(kit.file());
      if (deleted.contains(file)) discard(kit);
      else if (written.contains(file)) {
        restored.add(kit.file());
        kit.editor().hold(holdFor(kit.file()));
      }
    }
  }

  private static String changedNotice(KitEditor editor) {
    return editor.shownPath() + " changed on disk. Your painting is still open.";
  }

  private String lostNotice(OpenKit kit) {
    var why = lost.get(kit.file()) == Lost.DELETED ? " was deleted." : " can’t be read.";
    var path = kit.view().shownPath() + why;
    if (kit.editor() == null) return path;
    return path
        + (holdsPainting(kit) ? " Your painting is still open." : " The grid is still open.");
  }

  private void tell(KitEditor editor, String notice) {
    if (Objects.equals(editor.outsideChange(), notice)) return;
    editor.outsideChange(notice);
    if (notice != null) places.commands().status(notice);
  }

  private void replaceGrid(OpenKit kit, Read read) {
    var editor = kit.editor();
    if (editor != null && focused() == editor) {
      expectFocus();
      awaited.awaitIn(kit.view());
    }
    open.put(kit.file(), new OpenKit(null, kit.paneId(), kit.file(), null, kit.view()));
    if (editor != null) retire(editor);
    kit.view().reread(read.document());
  }

  /// A save that keeps the painting has just been told what became of the file. The grid takes the
  /// notice now, so the reading that follows the dialog has nothing new to put in the status bar.
  /// Whether a file that is there can be read is left as the last reading found it.
  private int answered(KitEditor editor, int choice) {
    var kit = opened(editor);
    boolean keeps = choice != KitEditor.OVERWRITE && choice != KitEditor.RELOAD;
    if (!keeps || kit == null || kit.view() == null) return choice;
    if (Files.notExists(editor.file())) lost.put(kit.file(), Lost.DELETED);
    else lost.remove(kit.file(), Lost.DELETED);
    editor.outsideChange(lost.containsKey(kit.file()) ? lostNotice(kit) : changedNotice(editor));
    return choice;
  }

  /// Holds back what later readings of kit files find until the test lets it through.
  void answerReadsForTest(Executor executor) {
    answers = executor;
  }

  private Path inSite(Path document) {
    try {
      var real = root.toRealPath();
      return document.startsWith(real) ? real.relativize(document) : document;
    } catch (IOException missing) {
      return document;
    }
  }

  private static boolean hasGrid(OpenKit kit) {
    return kit.editor() != null && !kit.editor().closed();
  }

  private static boolean holdsPainting(OpenKit kit) {
    return kit.editor() != null && (kit.editor().changed() || kit.editor().saving());
  }

  /// Shows the grid of the file as just read, replacing one that holds older text and nothing
  /// unsaved.
  private void showCurrent(Read read) {
    var existing = open.get(read.document().path());
    if (existing != null
        && existing.editor() != null
        && !holdsPainting(existing)
        && !existing.editor().text().equals(read.document().text())) discard(existing);
    expectFocus();
    show(read, true);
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
      mountEditor(new OpenKit(this, paneId(path), editor.file(), editor, null), relative);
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
    editor.onChange(() -> {
      stillOpen(editor);
      places.refreshAvailability().run();
    });
    editor.onConflict(
        changed -> answered(editor, places.decideConflict().applyAsInt(relative)),
        () -> {
          // A file that can't be read now would close the painted grid over nothing.
          readDocument(root.resolve(relative).normalize(), relative);
          close(editor);
          reopen.run();
        });
    editor.addFocusListener(new LastFocused(editor));
    editor.grid().addFocusListener(new LastFocused(editor));
  }

  /// Painting a grid that has outlived its file changes what the notice says is still open.
  private void stillOpen(KitEditor editor) {
    var kit = opened(editor);
    // A save that has just written the file takes the notice away before it reports the change.
    if (editor.outsideChange() != null && kit != null && lost.containsKey(kit.file()))
      tell(editor, lostNotice(kit));
  }

  /// Makes `editor` the kit that Save kit saves.
  private void remember(KitEditor editor) {
    last = editor;
    inUse = editor.file();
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
    var window = new ToolWindow(kit.paneId(), "Kit", "inspect");
    window.body().add(body, BorderLayout.CENTER);
    window.putClientProperty(PaneSpec.TITLE_PROPERTY, "Kit " + relative.getFileName());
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
  }

  List<KitEditor> editors() {
    return open.values().stream().map(OpenKit::editor).filter(Objects::nonNull).toList();
  }

  private String saveUnavailable() {
    if (last == null) return "Open a kit first.";
    if (last.readOnlyReason() != null) return last.readOnlyReason();
    if (last.holdReason() != null) return last.holdReason();
    if (last.saving()) return "Wait for the kit to finish saving.";
    if (!last.changed()) return "The kit has no unsaved changes.";
    return null;
  }

  private void saveLast() {
    if (last == null) return;
    save(last);
  }

  /// Saves `editor` and says how it went in the status bar.
  CompletableFuture<Optional<String>> save(KitEditor editor) {
    return save(editor, KitEditor::save);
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
    var file = editor.file();
    // A reading under way may have seen the file before this save wrote it.
    if (reading.remove(file) != null) readAfterSave.add(file);
    var reported =
        saving.whenComplete((outcome, failure) -> {
          pendingSaves.remove(saving);
          if (!editor.saving()) writing.remove(editor);
          if (outcome != null)
            places.commands().status(outcome.orElse("Saved " + editor.shownPath() + "."));
          if (!editor.saving() && readAfterSave.remove(file)) reread(file);
          places.refreshAvailability().run();
        });
    if (!reported.isDone()) writing.put(editor, reported);
    places.refreshAvailability().run();
    return reported;
  }

  private Supplier<Component> focusOwner =
      () -> KeyboardFocusManager.getCurrentKeyboardFocusManager().getPermanentFocusOwner();

  /// The kit whose pane holds the keyboard focus, which Save then saves, or null.
  KitEditor focused() {
    var owner = focusOwner.get();
    if (owner == null) return null;
    for (var editor : editors())
      if (editor == owner || SwingUtilities.isDescendingFrom(owner, editor)) return editor;
    return null;
  }

  void focusOwnerForTest(Supplier<Component> owner) {
    focusOwner = owner;
  }

  /// Whether a kit has painting not yet saved.
  boolean unsaved() {
    return editors().stream().anyMatch(KitEditor::changed);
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
    var painted = editors().stream().filter(KitEditor::changed).toList();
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
    reading.remove(kit.file());
    readAfterSave.remove(kit.file());
    lost.remove(kit.file());
    retried.remove(kit.file());
    gridded.remove(kit.file());
    restored.remove(kit.file());
    var view = kit.view();
    if (view != null) {
      view.close();
      if (awaited != null && awaited.isFor(view)) cancelFocus();
    }
    if (kit.editor() != null) retire(kit.editor());
    if (kit.file().equals(inUse)) inUse = last == null ? null : last.file();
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
