package org.assemblyengine.studio.workspace.editor;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComponent;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Banner;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.jspecify.annotations.Nullable;

/// Only a new disk observation should take the focused answer away from the builder. A file
/// conflict takes priority over the server status, which also appears in the status bar.
final class TabBanners extends StudioPanel {
  private EditorBuffer.@Nullable DiskConflict displayed;
  private @Nullable JComponent banner;
  private @Nullable Prose note;

  TabBanners() {
    super(new BorderLayout());
    setOpaque(false);
  }

  /// Says above any banner why the tab takes no edits.
  void readOnly(String reason) {
    note = Prose.small(reason, "text-secondary");
    note.setName("editorReadOnly");
    note.setFocusable(false);
    note.setBorder(
        BorderFactory.createCompoundBorder(
            Ui.line(0, 0, 1, 0),
            Ui.pad(
                StudioTheme.px("space-8"),
                StudioTheme.px("space-12"),
                StudioTheme.px("space-8"),
                StudioTheme.px("space-12"))));
    add(note, BorderLayout.NORTH);
  }

  /// The height of the note and the banner when they wrap to `width`.
  Dimension preferredSizeForWidth(int width) {
    int height = 0;
    if (note != null) {
      note.setWidthHint(width);
      height += note.getPreferredSize().height;
    }
    if (banner instanceof Banner responsive)
      height += responsive.preferredSizeForWidth(width).height;
    else if (banner != null) height += banner.getPreferredSize().height;
    return new Dimension(width, height);
  }

  void refresh(
      EditorBuffer buffer,
      String file,
      Supplier<@Nullable JComponent> server,
      Consumer<String> dispatch) {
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
    if (next == banner) return;
    if (banner != null) remove(banner);
    banner = next;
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
