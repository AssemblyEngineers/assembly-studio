package org.assemblyengine.studio.workspace;

import java.awt.Component;
import java.awt.Container;
import java.awt.event.ContainerAdapter;
import java.awt.event.ContainerEvent;
import javax.swing.JScrollPane;

/// Makes Review fail as it puts an offer on screen, as an error while reading the offer does.
final class FailingReview {
  private FailingReview() {}

  /// Throws when a scrolling page is next added to any container now under `root`.
  static void in(Component root) {
    if (!(root instanceof Container container)) return;
    container.addContainerListener(
        new ContainerAdapter() {
          @Override
          public void componentAdded(ContainerEvent event) {
            if (event.getChild() instanceof JScrollPane)
              throw new IllegalStateException("Review could not show the offer.");
          }
        });
    for (var child : container.getComponents()) in(child);
  }
}
