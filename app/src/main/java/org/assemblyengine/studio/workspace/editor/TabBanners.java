package org.assemblyengine.studio.workspace.editor;

import java.awt.BorderLayout;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.swing.JButton;
import javax.swing.JComponent;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.ui.Banner;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.StudioPanel;

/// Only a new disk observation should take the focused answer away from the builder. A file
/// conflict takes priority over the server status, which also appears in the status bar.
final class TabBanners extends StudioPanel {
  private EditorBuffer.DiskConflict displayed;

  TabBanners() {
    super(new BorderLayout());
    setOpaque(false);
  }

  void refresh(
      EditorBuffer buffer, String file, Supplier<JComponent> server, Consumer<String> dispatch) {
    var conflict = buffer.conflict();
    if (conflict != null && conflict == displayed) return;
    displayed = conflict;
    var next =
        conflict == null
            ? server.get()
            : warning(
                file,
                id -> {
                  // A queued click may arrive after the file changed again or the banner was
                  // dismissed.
                  if (displayed == conflict && buffer.conflict() == conflict) dispatch.accept(id);
                });
    var mounted = getComponentCount() == 0 ? null : getComponent(0);
    if (next == mounted) return;
    removeAll();
    if (next != null) add(next, BorderLayout.CENTER);
    revalidate();
    repaint();
  }

  private static Banner warning(String file, Consumer<String> dispatch) {
    var banner =
        new Banner(
            Banner.Kind.WARN,
            file + " changed on disk.",
            "Your edits are still open.",
            null,
            null,
            answer(EditorPanel.COMPARE_WITH_DISK, dispatch),
            answer(EditorPanel.RELOAD_FROM_DISK, dispatch),
            answer(EditorPanel.KEEP_MY_VERSION, dispatch));
    banner.setName("editorDiskChanged");
    return banner;
  }

  private static JButton answer(String id, Consumer<String> dispatch) {
    var button = Buttons.secondary(Actions.get(id).name(), Buttons.Height.COMPACT);
    button.putClientProperty("studio.actionId", id);
    button.addActionListener(event -> dispatch.accept(id));
    return button;
  }
}
