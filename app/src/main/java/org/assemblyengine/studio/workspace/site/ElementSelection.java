package org.assemblyengine.studio.workspace.site;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.api.Workspace.SolveState;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.jspecify.annotations.Nullable;

/// The element a workspace window has selected, whichever surface chose it.
///
/// The editor's caret, a click in the schematic and a conflict opened from Findings all report
/// here, and the inspector reads from here, so no surface has to know about another. The owner ends
/// the selection with [#dispose] when the window closes, which drops every listener.
///
/// Only the event thread reads or changes it. A call from another thread is queued onto the event
/// thread, and a call that arrives after [#dispose] changes nothing.
public final class ElementSelection {
  public static final String SELECT_TO_SOLVE = "Select an element to solve it.";

  /// Why a surface reports an element. Only a pick may replace what a held Inspector shows.
  public enum Origin {
    /// The builder chose the element: in the Site tree, by a click in the preview, with Go to or
    /// the element navigator, or by opening a finding or a setting.
    PICKED,
    /// The selection moved with something else: the caret, a cleared selection, a restored session,
    /// a review returning, or a surface that does not say why it selects.
    FOLLOWED
  }

  /// An element the builder picked, with its source file when the picking surface knew it.
  public record Pick(String element, @Nullable Path file) {
    public Pick {
      Objects.requireNonNull(element, "element");
    }
  }

  private final List<Consumer<@Nullable String>> listeners = new CopyOnWriteArrayList<>();
  private final List<Consumer<Pick>> pickListeners = new CopyOnWriteArrayList<>();
  // Hear of what the engine says about the selected element, which arrives after the selection.
  private final List<Runnable> factListeners = new CopyOnWriteArrayList<>();
  private Map<String, SolveState> solved = Map.of();
  private Map<String, String> dataFiles = Map.of();
  private Runnable dataFileAsked = () -> {};
  private @Nullable String element;
  private @Nullable Path file;
  private long navigationRevision;
  private boolean disposed;

  /// The selected element's name, or null when nothing is selected.
  public @Nullable String current() {
    return element;
  }

  /// The source file when the surface selecting the element already knows it.
  public @Nullable Path file() {
    return file;
  }

  /// The element and its address are one work location. A new choice supersedes a pending return
  /// even if the builder subsequently comes back to the same element or address.
  public long navigationRevision() {
    return navigationRevision;
  }

  public void addressNavigated() {
    navigationRevision++;
  }

  /// Selects an element as [Origin#FOLLOWED], or clears the selection with null.
  public void select(@Nullable String name) {
    select(name, null, Origin.FOLLOWED);
  }

  /// Selects an element in a known file as [Origin#FOLLOWED].
  public void select(@Nullable String name, @Nullable Path source) {
    select(name, source, Origin.FOLLOWED);
  }

  /// Selects an element, or clears the selection with null. Change listeners hear only a change, so
  /// a listener that selects the same element back cannot loop. Pick listeners hear every pick of
  /// an element after the change listeners, including a pick of the element already selected,
  /// because a held Inspector may be showing another one.
  public void select(@Nullable String name, @Nullable Path source, Origin origin) {
    if (!SwingUtilities.isEventDispatchThread()) {
      SwingUtilities.invokeLater(() -> select(name, source, origin));
      return;
    }
    if (disposed) return;
    if (!Objects.equals(element, name) || source != null && !source.equals(file)) {
      navigationRevision++;
      element = name;
      file = source;
      solved = Map.of();
      dataFiles = Map.of();
      for (var listener : listeners) listener.accept(name);
    }
    if (origin == Origin.PICKED && name != null && !disposed) {
      var pick = new Pick(name, file);
      for (var listener : pickListeners) listener.accept(pick);
    }
  }

  /// Calls the listener with the new selection each time it changes.
  ///
  /// @return a handle that removes the listener
  public Runnable onChange(Consumer<@Nullable String> listener) {
    listeners.add(listener);
    return () -> listeners.remove(listener);
  }

  /// Calls the listener for each pick, as [#select(String, Path, Origin)] describes.
  ///
  /// @return a handle that removes the listener
  public Runnable onPick(Consumer<Pick> listener) {
    pickListeners.add(listener);
    return () -> pickListeners.remove(listener);
  }

  /// Publishes the selected element's immutable facts from the inspector's members reply.
  public void solved(Map<String, SolveState> states) {
    if (disposed || solved.equals(states)) return;
    solved = states;
    for (var listener : factListeners) listener.run();
  }

  /// Publishes the data files that the members of `name` name, by member. A call about an element
  /// that is no longer selected changes nothing.
  public void dataFiles(String name, Map<String, String> files) {
    if (disposed || !Objects.equals(element, name) || dataFiles.equals(files)) return;
    dataFiles = Map.copyOf(files);
    for (var listener : factListeners) listener.run();
  }

  /// Runs `listener` each time an extension asks for a data file of the selected element, so that
  /// whatever reads them knows that they are wanted.
  public void onDataFileAsked(Runnable listener) {
    dataFileAsked = Objects.requireNonNull(listener);
  }

  public Workspace.Selection forExtension(LanguageServer lsp) {
    return new Workspace.Selection() {
      @Override
      public Workspace.Selected current() {
        if (element == null) return new Workspace.Selected(List.of());
        Optional<String> path =
            file != null
                ? Optional.of(file.toString().replace('\\', '/'))
                : lsp.elements().stream()
                    .filter(candidate -> candidate.name().equals(element))
                    .findFirst()
                    .map(LanguageServer.Element::path);
        return new Workspace.Selected(List.of(new Workspace.Element(element, path, solved)));
      }

      @Override
      public Registration listen(Consumer<Workspace.Selected> listener) {
        Runnable update = () -> listener.accept(current());
        Runnable remove = onChange(unused -> update.run());
        factListeners.add(update);
        return () -> {
          remove.run();
          factListeners.remove(update);
        };
      }

      @Override
      public Optional<String> dataFile(String name, String member) {
        Objects.requireNonNull(name);
        Objects.requireNonNull(member);
        if (!name.equals(element)) return Optional.empty();
        dataFileAsked.run();
        return Optional.ofNullable(dataFiles.get(member));
      }
    };
  }

  /// Ends the selection: clears it silently and drops the listeners.
  public void dispose() {
    disposed = true;
    navigationRevision++;
    element = null;
    file = null;
    solved = Map.of();
    dataFiles = Map.of();
    dataFileAsked = () -> {};
    listeners.clear();
    pickListeners.clear();
    factListeners.clear();
  }
}
