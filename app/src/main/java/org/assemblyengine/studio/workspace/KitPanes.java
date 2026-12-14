package org.assemblyengine.studio.workspace;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.SiteActions;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.documents.StudioDocument;
import org.assemblyengine.studio.kits.KitEditor;

/// Opens kit files in Studio's grid editor, through the kit format an extension's Studio module
/// registers. Each open kit is a bottom pane. Saving writes the kit file as a local document; no
/// world or server is involved.
final class KitPanes implements AutoCloseable {
  static final String SAVE = "kit.save";
  private static final int MAX_DEPTH = 8;
  private static final int MAX_BYTES = 1 << 20;

  private final WorkspaceView owner;
  private final Path root;
  private final Map<String, KitEditor> open = new LinkedHashMap<>();
  private final Map<KitEditor, Contributions.KitFormat> formats = new java.util.HashMap<>();
  // Unloading a kit removes its pane before an accepted save necessarily finishes.
  private final Set<CompletableFuture<Optional<String>>> pendingSaves = new HashSet<>();
  private java.util.function.ToIntFunction<String> unsavedDecision;
  private KitEditor last;
  private boolean closed;

  KitPanes(WorkspaceView owner, Path root) {
    this.owner = owner;
    this.root = root.toAbsolutePath().normalize();
    unsavedDecision = owner::askUnsavedKit;
  }

  /// The action that opens a kit through `format`, registered for as long as the module offers it.
  org.assemblyengine.studio.api.Registration offer(
      String componentId, String extensionLabel, Contributions.KitFormat format) {
    String id = "extension." + componentId.replace('_', '-') + ".kit-open";
    owner
        .siteActions()
        .register(
            SiteActions.SiteAction.of(
                    id, "Open kit… (" + extensionLabel + ")", () -> choose(format))
                .inMenu("File"));
    return () -> {
      owner.siteActions().remove(id);
      for (var editor : List.copyOf(open.values()))
        if (formats.get(editor) == format) unload(editor);
    };
  }

  /// Lists the site's kit files away from the event thread, then opens the only one or offers a
  /// picker over them.
  void choose(Contributions.KitFormat format) {
    String ending = "." + format.extension();
    Thread.ofVirtual()
        .start(() -> {
          List<Path> files;
          try {
            files = kitFiles(ending);
          } catch (IOException failure) {
            SwingUtilities.invokeLater(
                () -> owner.status("Studio couldn't list this site's kit files."));
            return;
          }
          SwingUtilities.invokeLater(() -> {
            if (closed) return;
            if (files.isEmpty()) owner.status("This site has no " + ending + " kit files.");
            else if (files.size() == 1) open(format, files.getFirst());
            else FileNavigator.createPicker(files, file -> open(format, file), owner).show(owner);
          });
        });
  }

  private List<Path> kitFiles(String ending) throws IOException {
    try (Stream<Path> walk = Files.walk(root, MAX_DEPTH)) {
      return walk.filter(Files::isRegularFile)
          .map(root::relativize)
          .filter(path -> path.getFileName().toString().endsWith(ending))
          .filter(path -> !path.toString().startsWith("."))
          .sorted()
          .toList();
    }
  }

  /// Reads `relative` away from the event thread and shows it in its own pane, or focuses the pane
  /// it already has.
  void open(Contributions.KitFormat format, Path relative) {
    String id = paneId(relative);
    if (open.containsKey(id)) {
      owner.dockHost().focusPane(id);
      return;
    }
    Path file = root.resolve(relative).normalize();
    if (!file.startsWith(root)) return;
    Thread.ofVirtual()
        .start(() -> {
          StudioDocument document;
          try {
            if (Files.size(file) > MAX_BYTES) throw new IOException("Too large");
            // The same document a design file uses, so saving checks the file on disk first.
            document = StudioDocument.openInSite(root, relative);
          } catch (IOException failure) {
            SwingUtilities.invokeLater(
                () -> owner.status("Studio couldn't read " + display(relative) + "."));
            return;
          }
          SwingUtilities.invokeLater(() -> show(format, relative, document));
        });
  }

  /// Builds the editor and its pane on the event thread.
  KitEditor show(Contributions.KitFormat format, Path relative, StudioDocument document) {
    if (closed) return null;
    String id = paneId(relative);
    KitEditor editor;
    try {
      editor = new KitEditor(document, display(relative), format);
    } catch (IllegalArgumentException refused) {
      owner.status(
          refused.getMessage() == null
              ? display(relative) + " isn't a kit this extension can read."
              : refused.getMessage());
      return null;
    } catch (RuntimeException | LinkageError failure) {
      owner.status("The extension couldn't read " + display(relative) + ".");
      return null;
    }
    editor.onSave(() -> save(editor));
    editor.onChange(() -> owner.refreshExtensionAvailability());
    editor.onConflict(
        changed -> owner.decideConflict(relative),
        () -> {
          close(editor);
          open(format, relative);
        });
    editor.addFocusListener(new LastFocused(editor));
    editor.grid().addFocusListener(new LastFocused(editor));
    var window = new ToolWindow(id, "Kit", "inspect");
    window.body().add(editor, java.awt.BorderLayout.CENTER);
    window.putClientProperty(PaneSpec.TITLE_PROPERTY, "Kit " + relative.getFileName());
    if (open.isEmpty())
      owner
          .siteActions()
          .register(
              SiteActions.SiteAction.of(SAVE, "Save kit", this::saveLast)
                  .inMenu("File")
                  .availableWhen(this::saveUnavailable));
    open.put(id, editor);
    formats.put(editor, format);
    last = editor;
    owner
        .extensionPanes()
        .register(
            new PaneSpec(id, "Kit", "inspect", PaneRegion.BOTTOM, 2_000, true, true, null, window));
    owner.dockHost().focusPane(id);
    editor.grid().requestFocusInWindow();
    return editor;
  }

  List<KitEditor> editors() {
    return new ArrayList<>(open.values());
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
    return trackSave(editor, editor.save());
  }

  private CompletableFuture<Optional<String>> trackSave(
      KitEditor editor, CompletableFuture<Optional<String>> saving) {
    if (!pendingSaves.add(saving)) return saving;
    var reported =
        saving.whenComplete((outcome, failure) -> {
          pendingSaves.remove(saving);
          if (outcome != null) owner.status(outcome.orElse("Saved " + editor.shownPath() + "."));
          owner.refreshExtensionAvailability();
        });
    owner.refreshExtensionAvailability();
    return reported;
  }

  private java.util.function.Supplier<java.awt.Component> focusOwner =
      () -> java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager().getPermanentFocusOwner();

  /// The kit whose pane holds the keyboard focus, which Save then saves, or null.
  KitEditor focused() {
    var owner = focusOwner.get();
    if (owner == null) return null;
    for (var editor : open.values())
      if (editor == owner || javax.swing.SwingUtilities.isDescendingFrom(owner, editor))
        return editor;
    return null;
  }

  void focusOwnerForTest(java.util.function.Supplier<java.awt.Component> owner) {
    focusOwner = owner;
  }

  /// Whether a kit has painting not yet saved.
  boolean unsaved() {
    return open.values().stream().anyMatch(KitEditor::changed);
  }

  /// Whether a kit is being written.
  boolean saving() {
    return !pendingSaves.isEmpty();
  }

  /// Saves every kit with unsaved painting in turn, then tells `done` whether all of them saved.
  void saveAll(java.util.function.Consumer<Boolean> done) {
    saveEach(
        new java.util.ArrayDeque<>(open.values().stream().filter(KitEditor::changed).toList()),
        done);
  }

  private void saveEach(
      java.util.Deque<KitEditor> left, java.util.function.Consumer<Boolean> done) {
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

  void unsavedDecisionForTest(java.util.function.ToIntFunction<String> decision) {
    unsavedDecision = decision;
  }

  /// Closes a kit whose extension is turning off. Unsaved painting is asked about first, while the
  /// format can still write it. Only an explicit Save writes the kit.
  private void unload(KitEditor editor) {
    editor.onConflict(
        changed -> owner.decideConflict(Path.of(editor.shownPath())),
        () -> owner.status("Reopen " + editor.shownPath() + " once its extension is on."));
    if (!closed && editor.changed()) {
      int choice =
          unsavedDecision.applyAsInt(
              "Save changes to "
                  + editor.shownPath()
                  + "? Its extension is turning off, so the kit closes.");
      if (choice == 0) trackSave(editor, editor.saveOnUnload());
    }
    close(editor);
  }

  private void close(KitEditor editor) {
    String id = paneId(Path.of(editor.shownPath()));
    formats.remove(editor);
    open.remove(id);
    owner.extensionPanes().remove(id);
    if (last == editor) last = open.isEmpty() ? null : List.copyOf(open.values()).getLast();
    if (open.isEmpty()) owner.siteActions().remove(SAVE);
  }

  private static String paneId(Path relative) {
    return "kit." + Integer.toHexString(relative.toString().hashCode());
  }

  private static String display(Path relative) {
    return relative.toString().replace('\\', '/');
  }

  @Override
  public void close() {
    closed = true;
    for (var editor : List.copyOf(open.values())) close(editor);
  }

  private final class LastFocused extends java.awt.event.FocusAdapter {
    private final KitEditor editor;

    LastFocused(KitEditor editor) {
      this.editor = editor;
    }

    @Override
    public void focusGained(java.awt.event.FocusEvent event) {
      last = editor;
      owner.refreshExtensionAvailability();
    }
  }
}
