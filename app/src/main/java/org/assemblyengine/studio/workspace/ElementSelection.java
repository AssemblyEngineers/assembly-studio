package org.assemblyengine.studio.workspace;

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

/// The element a workspace window has selected, whichever surface chose it.
///
/// The editor's caret, a click in the schematic and a conflict opened from Findings all report
/// here, and the inspector reads from here, so no surface has to know about another. The owner ends
/// the selection with [#dispose] when the window closes, which drops every listener.
///
/// Only the event thread reads or changes it. A call from another thread is queued onto the event
/// thread, and a call that arrives after [#dispose] changes nothing.
final class ElementSelection {
  static final String SELECT_TO_SOLVE = "Select an element to solve it.";

  private final List<Consumer<String>> listeners = new CopyOnWriteArrayList<>();
  private final List<Runnable> solvedListeners = new CopyOnWriteArrayList<>();
  private Map<String, SolveState> solved = Map.of();
  private String element;
  private Path file;
  private long navigationRevision;
  private boolean disposed;

  /// The selected element's name, or null when nothing is selected.
  String current() {
    return element;
  }

  /// The source file when the surface selecting the element already knows it.
  Path file() {
    return file;
  }

  /// The element and its address are one work location. A new choice supersedes a pending return
  /// even if the builder subsequently comes back to the same element or address.
  long navigationRevision() {
    return navigationRevision;
  }

  void addressNavigated() {
    navigationRevision++;
  }

  /// Selects an element, or clears the selection with null. Listeners hear only a change, so a
  /// listener that selects the same element back cannot loop.
  void select(String name) {
    select(name, null);
  }

  void select(String name, Path source) {
    if (!SwingUtilities.isEventDispatchThread()) {
      SwingUtilities.invokeLater(() -> select(name, source));
      return;
    }
    if (disposed) return;
    if (Objects.equals(element, name) && (source == null || source.equals(file))) return;
    navigationRevision++;
    element = name;
    file = source;
    solved = Map.of();
    for (var listener : listeners) listener.accept(name);
  }

  /// Calls the listener with the new selection each time it changes.
  ///
  /// @return a handle that removes the listener
  Runnable onChange(Consumer<String> listener) {
    listeners.add(listener);
    return () -> listeners.remove(listener);
  }

  /// Publishes the selected element's immutable facts from the inspector's members reply.
  void solved(Map<String, SolveState> states) {
    if (disposed || solved.equals(states)) return;
    solved = states;
    for (var listener : solvedListeners) listener.run();
  }

  Workspace.Selection forExtension(LanguageServer lsp) {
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
        solvedListeners.add(update);
        return () -> {
          remove.run();
          solvedListeners.remove(update);
        };
      }
    };
  }

  /// Ends the selection: clears it silently and drops the listeners.
  void dispose() {
    disposed = true;
    navigationRevision++;
    element = null;
    file = null;
    solved = Map.of();
    listeners.clear();
    solvedListeners.clear();
  }
}
