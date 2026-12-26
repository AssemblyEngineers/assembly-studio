package org.assemblyengine.studio.extensions;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.Workspace;

/// An empty selection that a test can say has changed.
final class TestSelection implements Workspace.Selection {
  final List<Consumer<Workspace.Selected>> listeners = new ArrayList<>();

  @Override
  public Workspace.Selected current() {
    return new Workspace.Selected(List.of());
  }

  @Override
  public Registration listen(Consumer<Workspace.Selected> listener) {
    listeners.add(listener);
    return () -> listeners.remove(listener);
  }

  void change() {
    for (var listener : List.copyOf(listeners)) listener.accept(current());
  }
}
