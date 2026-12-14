package org.assemblyengine.studio.ui;

import java.awt.BorderLayout;
import javax.swing.JComponent;
import org.assemblyengine.studio.theme.StudioTheme;

/// The content of a pane: one inset on every side, and content that starts at the top.
///
/// The inset is `space-12`, the token for tool window content. A pane never centers its content
/// vertically, so a tall column does not push a short form to its middle. A pane that has nothing
/// to show puts an [EmptyState] here, which sits in the upper third.
public final class PaneContent extends StudioPanel {
  private PaneContent(JComponent content, String edge, int top, int bottom) {
    super(new BorderLayout());
    setOpaque(false);
    int inset = inset();
    setBorder(Ui.pad(top, inset, bottom, inset));
    add(content, edge);
  }

  /// A pane whose content takes all the room inside the inset, such as a list or a table.
  public static PaneContent fill(JComponent content) {
    return new PaneContent(content, BorderLayout.CENTER, inset(), inset());
  }

  /// A pane whose content is as tall as it needs to be and sits at the top, such as a form.
  public static PaneContent top(JComponent content) {
    return new PaneContent(content, BorderLayout.NORTH, inset(), inset());
  }

  /// The opening row of a pane, with the same leading inset as its content.
  public static PaneContent header(JComponent content) {
    return new PaneContent(content, BorderLayout.NORTH, inset(), StudioTheme.px("space-6"));
  }

  /// A bar beside a full-bleed canvas or editor. The canvas itself keeps its drawing area.
  public static PaneContent bar(JComponent content) {
    return new PaneContent(content, BorderLayout.CENTER, 0, 0);
  }

  /// The inset in pixels.
  public static int inset() {
    return StudioTheme.px("space-12");
  }
}
