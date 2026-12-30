package org.assemblyengine.studio.workspace.editor;

import java.awt.Point;
import java.awt.event.ContainerEvent;
import java.awt.event.ContainerListener;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import javax.swing.JTabbedPane;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.editor.AeEditor;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.workspace.editor.EditorNavigation.Location;
import org.assemblyengine.studio.workspace.editor.EditorPanel.CloseSnapshot;
import org.assemblyengine.studio.workspace.editor.EditorPanel.Tab;
import org.jspecify.annotations.Nullable;

/// The one order of open files that the strip, the saved state and next-tab share.
///
/// Model order is strip order, so a tab index is also an index into [#all]. Membership changes
/// before Swing notifies selection listeners: an append is in the model before the strip can select
/// the first tab, and a removal leaves the model before the strip drops the page. A move keeps the
/// selection, so Swing's transient choice of a neighbour while the page is out reaches no one who
/// asks [#keepingSelection].
///
/// A workspace edit may detach a tab, take it out of the order but keep it, so that it can put the
/// tab back if the edit rolls back. Detached tabs still follow soft wrap and close with the rest.
final class OpenFiles {
  private final Path siteRoot;
  private final BooleanSupplier closed;
  private final Runnable changed;
  private final FileTabs strip = new FileTabs(new StripRequests());
  private final List<Tab> open = new ArrayList<>();
  private final List<Tab> ordered = Collections.unmodifiableList(open);

  // Save sequences check membership without walking the tab order at each write.
  private final Set<Tab> membership = new HashSet<>();

  private final List<Tab> detached = new ArrayList<>();
  private boolean keepingSelection;
  private Consumer<Tab> closeRequested = tab -> {};
  private BiConsumer<Tab, Point> menuRequested = (tab, at) -> {};

  /// @param closed says whether the editor has closed, after which no file moves
  /// @param changed is told after the order changes
  OpenFiles(Path siteRoot, BooleanSupplier closed, Runnable changed) {
    this.siteRoot = siteRoot;
    this.closed = closed;
    this.changed = changed;
    strip.setTabLayoutPolicy(JTabbedPane.SCROLL_TAB_LAYOUT);
    // Each open and close changes which labels are ambiguous.
    strip.addContainerListener(
        new ContainerListener() {
          public void componentAdded(ContainerEvent e) {
            SwingUtilities.invokeLater(OpenFiles.this::relabel);
          }

          public void componentRemoved(ContainerEvent e) {
            SwingUtilities.invokeLater(OpenFiles.this::relabel);
          }
        });
  }

  FileTabs strip() {
    return strip;
  }

  /// The open files in strip order, as a view that follows later changes.
  List<Tab> all() {
    return ordered;
  }

  /// Sets who answers a request to close a file by its close mark or a middle click.
  void onCloseRequested(Consumer<Tab> handler) {
    closeRequested = handler;
  }

  /// Sets who shows the menu of a file's tab, at a point in the strip.
  void onMenuRequested(BiConsumer<Tab, Point> handler) {
    menuRequested = handler;
  }

  /// True while tab indexes change but the selected file does not, so no selection is published.
  boolean keepingSelection() {
    return keepingSelection;
  }

  void keepingSelection(Runnable change) {
    keepingSelection = true;
    try {
      change.run();
    } finally {
      keepingSelection = false;
    }
  }

  /// Adds to the model before Swing can publish selection of the first tab.
  void append(Tab tab) {
    open.add(tab);
    membership.add(tab);
    strip.append(tab, tab.title, tab.editor.file().toString());
  }

  /// Takes a file out of the order and the strip, in that order.
  ///
  /// @param keepSelection whether the selected file stays selected, so the strip's change of index
  ///   is not published
  void remove(Tab tab, boolean keepSelection) {
    int index = open.indexOf(tab);
    removeFromModel(index);
    if (keepSelection) keepingSelection(() -> strip.removeTabAt(index));
    else strip.removeTabAt(index);
  }

  /// Takes a file out of the order but keeps it, for a workspace edit that may put it back.
  void detach(Tab tab) {
    int index = open.indexOf(tab);
    removeFromModel(index);
    strip.removeTabAt(index);
    detached.add(tab);
  }

  /// Puts a detached file back at the end, or says it was not detached.
  boolean reattach(Tab tab) {
    if (!detached.remove(tab)) return false;
    append(tab);
    return true;
  }

  boolean isDetached(Tab tab) {
    return detached.contains(tab);
  }

  /// Hands a detached file to another owner, such as shared history.
  void forgetDetached(Tab tab) {
    detached.remove(tab);
  }

  /// Update membership before Swing can notify selection listeners about the removal.
  private void removeFromModel(int index) {
    membership.remove(open.remove(index));
  }

  /// Moves a file within the order. The model and the strip change together inside one event, and
  /// Swing's transient selection of a neighbour while the page is out never reaches a listener. The
  /// document, its history and its caret are the same objects afterwards.
  ///
  /// @return whether the file moved
  boolean move(int from, int to) {
    int last = open.size() - 1;
    if (closed.getAsBoolean() || from == to || from < 0 || to < 0 || from > last || to > last)
      return false;
    open.add(to, open.remove(from));
    keepingSelection(() -> strip.moveTab(from, to));
    changed.run();
    return true;
  }

  /// Moves the active file one place toward the start (`-1`) or the end (`1`).
  boolean moveCurrent(int direction) {
    int from = strip.getSelectedIndex();
    return from >= 0 && move(from, from + direction);
  }

  /// Why the active file cannot move in `direction`, or null when it can.
  @Nullable String moveReason(int direction) {
    if (closed.getAsBoolean() || strip.getSelectedIndex() < 0) return "Open a file first.";
    if (open.size() < 2) return "Open another file first.";
    int to = strip.getSelectedIndex() + direction;
    if (to >= 0 && to < open.size()) return null;
    return direction < 0 ? "This file is already first." : "This file is already last.";
  }

  int indexOf(@Nullable Path file) {
    for (int i = 0; i < open.size(); i++) {
      if (open.get(i).editor.file().equals(file)) return i;
    }
    return -1;
  }

  /// The open tab of `file`, or null.
  @Nullable Tab tab(Path file) {
    int index = indexOf(file);
    return index < 0 ? null : open.get(index);
  }

  /// Whether the file has a tab.
  boolean has(Path file) {
    return indexOf(file) >= 0;
  }

  /// Whether the tab is open, not closed or detached.
  boolean contains(Tab tab) {
    return membership.contains(tab);
  }

  @Nullable Tab current() {
    int i = strip.getSelectedIndex();
    return i < 0 ? null : open.get(i);
  }

  boolean dirty() {
    return open.stream().anyMatch(OpenFiles::dirty);
  }

  boolean hasUnsavedDesign() {
    return open.stream().anyMatch(OpenFiles::dirtyDesign);
  }

  /// The files of the open tabs that have edits not yet saved, in tab order.
  List<Path> dirtyFiles() {
    return open.stream().filter(OpenFiles::dirty).map(tab -> tab.editor.file()).toList();
  }

  static boolean dirty(Tab tab) {
    return tab.buffer.dirty();
  }

  static boolean dirtyDesign(Tab tab) {
    return tab.editor.isDesignFile() && dirty(tab);
  }

  List<CloseSnapshot> closeSnapshot() {
    return open.stream()
        .map(tab -> {
          var buffer = tab.buffer.snapshot();
          return new CloseSnapshot(tab.editor.file(), buffer.text(), buffer.savedText());
        })
        .toList();
  }

  Map<Path, AeEditor.DraftMark> historyBoundaries() {
    var marks = new HashMap<Path, AeEditor.DraftMark>();
    for (var tab : open) marks.put(tab.editor.file(), tab.editor.historyBoundary());
    return Map.copyOf(marks);
  }

  /// The open tabs of `paths`, in tab order.
  List<Tab> of(Set<Path> paths) {
    return open.stream().filter(tab -> paths.contains(tab.editor.file())).toList();
  }

  /// The open tabs of a block move's two files.
  List<Tab> moveTabs(Path from, @Nullable Path to) {
    return open.stream()
        .filter(tab -> tab.editor.file().equals(from) || tab.editor.file().equals(to))
        .toList();
  }

  /// Which of a block move's two files have unsaved edits.
  List<Path> unsavedMoveFiles(Path from, @Nullable Path to) {
    var files = new ArrayList<Path>(2);
    var source = tab(from);
    if (source != null && dirty(source)) files.add(from);
    var destination = to == null || to.equals(from) ? null : tab(to);
    if (to != null && destination != null && dirty(destination)) files.add(to);
    return List.copyOf(files);
  }

  /// The open files in tab order with each caret, and the selected one, as a site remembers them. A
  /// file that is not a path inside the site is left out.
  SiteState.Tabs places() {
    var places = new ArrayList<SiteState.OpenTab>();
    for (var tab : open) {
      // Only no tab has no location.
      var place = Objects.requireNonNull(location(tab));
      var file = siteRelative(tab.editor.file());
      if (file == null) continue;
      try {
        places.add(new SiteState.OpenTab(file, place.line(), place.column()));
      } catch (IllegalArgumentException unrememberable) {
        // A path with an odd name is not worth a tab's place in the state.
      }
    }
    var selected = current();
    return new SiteState.Tabs(
        places, selected == null ? null : siteRelative(selected.editor.file()));
  }

  /// Where the caret of `tab` is, or null for no tab.
  static @Nullable Location location(@Nullable Tab tab) {
    if (tab == null) return null;
    var area = tab.editor.area();
    var root = area.getDocument().getDefaultRootElement();
    int offset = area.getCaretPosition();
    int line = root.getElementIndex(offset);
    return new Location(
        tab.editor.file(), line + 1, offset - root.getElement(line).getStartOffset() + 1);
  }

  private @Nullable String siteRelative(Path file) {
    var relative = file.isAbsolute() ? siteRoot.relativize(file) : file;
    if (relative.isAbsolute() || relative.startsWith("..")) return null;
    var parts = new ArrayList<String>();
    relative.forEach(part -> parts.add(part.toString()));
    return String.join("/", parts);
  }

  /// Sets line wrap on every file, open or detached.
  void wrap(boolean enabled) {
    for (var tab : open) tab.editor.area().setLineWrap(enabled);
    for (var tab : detached) tab.editor.area().setLineWrap(enabled);
  }

  /// Forgets the open files as the editor closes. Their editors are the caller's to dispose.
  void clear() {
    open.clear();
    membership.clear();
  }

  void disposeDetached() {
    detached.forEach(tab -> tab.editor.dispose());
  }

  /// Empties the strip after everything that could still reach a detached file has closed.
  void close() {
    detached.clear();
    strip.removeAll();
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
  private void relabel() {
    var files = open.stream().map(tab -> tab.editor.file()).toList();
    var labels = uniqueLabels(files);
    for (int i = 0; i < open.size(); i++) open.get(i).title.label(labels.get(i));
  }

  /// Hands the strip's requests to the order, which keeps the documents.
  private final class StripRequests implements FileTabs.Owner {
    @Override
    public void closeRequested(int index) {
      if (index >= 0 && index < open.size()) closeRequested.accept(open.get(index));
    }

    @Override
    public void moveRequested(int from, int to) {
      move(from, to);
    }

    @Override
    public void menuRequested(int index, Point at) {
      if (index >= 0 && index < open.size()) menuRequested.accept(open.get(index), at);
    }
  }
}
