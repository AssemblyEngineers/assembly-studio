package org.assemblyengine.studio.ui;

import java.awt.Component;
import java.awt.Container;
import java.util.ArrayList;
import javax.accessibility.Accessible;
import org.jspecify.annotations.Nullable;

/// What a screen reader may reach below a container: only the children that show.
///
/// Swing keeps a hidden component, a closed tab's page and a card that is not on top in its
/// parent's accessible children, so a screen reader hears "Engine not chosen" from a label nobody
/// can see. Hiding is how the interface shows and removes states everywhere, so the cure is in the
/// container the hidden thing sits in, not in each place that hides something: the containers the
/// interface builds ([StudioPanel] and the other quiet containers) list only the visible children,
/// and say nothing of their own while they are hidden.
public final class Quiet {
  private Quiet() {}

  /// The accessible children of `host` that show, none when `host` is hidden itself.
  public static int count(Container host) {
    return children(host).size();
  }

  /// The `index`th accessible child of `host` that shows, or null.
  public static @Nullable Accessible child(Container host, int index) {
    var children = children(host);
    return index >= 0 && index < children.size() ? children.get(index) : null;
  }

  /// `text` as a screen reader should hear it from `component`: nothing while it is hidden.
  public static @Nullable String spoken(Component component, String text) {
    return component.isVisible() ? text : null;
  }

  private static ArrayList<Accessible> children(Container host) {
    var showing = new ArrayList<Accessible>();
    if (!host.isVisible()) return showing;
    synchronized (host.getTreeLock()) {
      for (var child : host.getComponents()) {
        if (!child.isVisible() || !(child instanceof Accessible accessible)) continue;
        // A paragraph with no text is a placeholder for a sentence that may come, not content.
        if (!(child instanceof Prose prose) || prose.speaks()) showing.add(accessible);
      }
    }
    return showing;
  }
}
