package org.assemblyengine.studio.workspace.dock;

import java.awt.BorderLayout;
import javax.swing.JComponent;
import javax.swing.JPanel;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.jspecify.annotations.Nullable;

/// A docked panel of the workspace: a 30 px header with its title on `surface-header`, and its
/// content below.
///
/// Docked areas are square and divided by 1 px lines, never by shadow. A subclass puts its content
/// in [#body()].
public class ToolWindow extends StudioPanel {
  private final String icon;
  private final JPanel body = new StudioPanel(new BorderLayout());
  private @Nullable JPanel header;
  private final int trailingCount;

  /// @param id names the window when it has no title
  /// @param title shown in the header, which is also the window's name; null for a window with no
  ///   header
  /// @param icon the name of the icon for the window's stripe button
  /// @param headerTrailing components placed at the end of the header
  // The constructor calls Swing methods on the new panel only; a subclass sees a finished layout.
  @SuppressWarnings("this-escape")
  public ToolWindow(String id, @Nullable String title, String icon, JComponent... headerTrailing) {
    super(new BorderLayout());
    this.icon = icon;
    this.trailingCount = headerTrailing.length;
    setName(title == null ? id : title);
    StudioTheme.bg(this, "surface-panel");
    body.setOpaque(false);
    if (title != null) {
      header = Ui.toolHeader(title, headerTrailing);
      add(header, BorderLayout.NORTH);
    }
    add(body, BorderLayout.CENTER);
  }

  /// The name of the window's icon, which its stripe button shows.
  String icon() {
    return icon;
  }

  /// Where subclasses put their content.
  public JPanel body() {
    return body;
  }

  /// Drops the title for a host that draws its own header with the same words. A header that held
  /// only the title goes with it; one with trailing controls stays, so they remain reachable.
  public void hideTitle() {
    if (header == null) return;
    if (trailingCount == 0) {
      remove(header);
    } else {
      // The title is the header's first component, ahead of the glue that pushes the controls to
      // the end.
      header.remove(0);
    }
    header = null;
    revalidate();
    repaint();
  }
}
