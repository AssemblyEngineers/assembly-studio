package org.assemblyengine.studio.workspace;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.KeyboardFocusManager;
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
import java.util.Deque;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.SequencedMap;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.function.ToIntFunction;
import java.util.stream.Stream;
import javax.swing.JDialog;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.SiteActions;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.documents.StudioDocument;
import org.assemblyengine.studio.extensions.ModuleContext;
import org.assemblyengine.studio.kits.KitEditor;
import org.assemblyengine.studio.workspace.dock.PaneRegion;
import org.assemblyengine.studio.workspace.dock.PaneSpec;
import org.assemblyengine.studio.workspace.dock.ToolWindow;
import org.assemblyengine.studio.workspace.editor.FileNavigator;

/// Opens kit files in Studio's grid editor, through the kit format an extension's Studio module
/// registers. Each open kit is a bottom pane. Saving writes the kit file as a local document; no
/// world or server is involved.
final class KitPanes implements AutoCloseable {
  static final String SAVE = "kit.save";
  private static final int MAX_DEPTH = 8;
  private static final int MAX_BYTES = 1 << 20;
  private static final Executor FILE_IO = work -> Thread.ofVirtual().start(work);

  private record OpenKit(Offer offer, String paneId, KitEditor editor) {}

  private final KitPlaces places;
  private final Path root;
  // StudioDocument resolves the path inside the site before we compare editable targets.
  private final SequencedMap<Path, OpenKit> open = new LinkedHashMap<>();
  // Unloading a kit removes its pane before an accepted save necessarily finishes.
  private final Set<CompletableFuture<Optional<String>>> pendingSaves = new HashSet<>();
  private ToIntFunction<String> unsavedDecision;
  private KitEditor last;
  private boolean closed;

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
    places
        .commands()
        .siteActions()
        .register(
            SiteActions.SiteAction.of(
                    offer.action, "Open kit… (" + extensionLabel + ")", offer::choose)
                .inMenu("File"));
    return offer;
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
      mountEditor(new OpenKit(this, paneId(path), editor), relative);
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
      places
          .commands()
          .status(display(relative) + " is already open with " + existing.offer().label + ".");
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
    editor.onSave(() -> save(editor));
    editor.onChange(places.refreshAvailability());
    editor.onConflict(
        changed -> places.decideConflict().applyAsInt(relative),
        () -> {
          close(editor);
          kit.offer().open(relative);
        });
    editor.addFocusListener(new LastFocused(editor));
    editor.grid().addFocusListener(new LastFocused(editor));
    var window = new ToolWindow(id, "Kit", "inspect");
    window.body().add(editor, BorderLayout.CENTER);
    window.putClientProperty(PaneSpec.TITLE_PROPERTY, "Kit " + relative.getFileName());
    boolean first = open.isEmpty();
    // Reserve the document before registry listeners can dispatch another open.
    open.put(editor.file(), kit);
    last = editor;
    try {
      if (first)
        places
            .commands()
            .siteActions()
            .register(
                SiteActions.SiteAction.of(SAVE, "Save kit", this::saveLast)
                    .inMenu("File")
                    .availableWhen(this::saveUnavailable));
      if (opened(editor) == null) return;
      places
          .panes()
          .register(
              new PaneSpec(
                  id, "Kit", "inspect", PaneRegion.BOTTOM, 2_000, true, true, null, window));
      if (opened(editor) != null) {
        places.dock().focusPane(id);
        editor.grid().requestFocusInWindow();
      }
    } catch (RuntimeException | LinkageError failure) {
      close(editor);
      throw failure;
    }
  }

  List<KitEditor> editors() {
    return open.values().stream().map(OpenKit::editor).toList();
  }

  private String saveUnavailable() {
    if (last == null) return "Open a kit first.";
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
    var kit = opened(editor);
    if (kit == null || kit.offer().format().isEmpty())
      return CompletableFuture.completedFuture(Optional.of("The kit is closed."));
    return trackSave(editor, editor.save());
  }

  private CompletableFuture<Optional<String>> trackSave(
      KitEditor editor, CompletableFuture<Optional<String>> saving) {
    if (!pendingSaves.add(saving)) return saving;
    var reported =
        saving.whenComplete((outcome, failure) -> {
          pendingSaves.remove(saving);
          if (outcome != null)
            places.commands().status(outcome.orElse("Saved " + editor.shownPath() + "."));
          places.refreshAvailability().run();
        });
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
    return open.values().stream().map(OpenKit::editor).anyMatch(KitEditor::changed);
  }

  /// Whether a kit is being written.
  boolean saving() {
    return !pendingSaves.isEmpty();
  }

  /// Saves every kit with unsaved painting in turn, then tells `done` whether all of them saved.
  void saveAll(Consumer<Boolean> done) {
    saveEach(new ArrayDeque<>(editors().stream().filter(KitEditor::changed).toList()), done);
  }

  private void saveEach(Deque<KitEditor> left, Consumer<Boolean> done) {
    var next = left.poll();
    if (next == null) {
      done.accept(!unsaved());
      return;
    }
    save(next)
        .whenComplete((outcome, failure) -> {
          if (outcome == null || outcome.isPresent()) done.accept(false);
          else saveEach(left, done);
        });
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
    if (kit == null) return;
    open.remove(editor.file());
    if (last == editor) last = open.isEmpty() ? null : open.lastEntry().getValue().editor();
    editor.releaseFormat();
    places.panes().remove(kit.paneId());
    if (open.isEmpty()) places.commands().siteActions().remove(SAVE);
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
    for (var editor : editors()) close(editor);
  }

  private final class LastFocused extends FocusAdapter {
    private final KitEditor editor;

    LastFocused(KitEditor editor) {
      this.editor = editor;
    }

    @Override
    public void focusGained(FocusEvent event) {
      if (opened(editor) == null) return;
      last = editor;
      places.refreshAvailability().run();
    }
  }
}
