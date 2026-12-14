package org.assemblyengine.studio.workspace;

import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.ListRows;
import org.assemblyengine.studio.ui.QuickPicker;

/// Searches the current site's known text files without probing the filesystem.
///
/// It is the same popup as the command palette, a [QuickPicker]: files opened lately first, then
/// the best match for the file name, with the folder right aligned in secondary text.
final class FileNavigator {
  /// How many recently opened files are ranked first.
  private static final int RECENT_FILES = 5;

  private static final QuickPicker.Recents RECENTS = new QuickPicker.Recents(RECENT_FILES);

  private FileNavigator() {}

  /// The picker over a site's text files, not yet in a window.
  static QuickPicker<Path> createPicker(
      List<Path> files, Consumer<Path> open, ActionContext actions) {
    return createPicker(files, open, actions, RECENTS);
  }

  /// The same picker ranking against a given set of recently opened files.
  static QuickPicker<Path> createPicker(
      List<Path> files, Consumer<Path> open, ActionContext actions, QuickPicker.Recents recents) {
    var picker =
        new QuickPicker<Path>(
            "fileNavigator",
            "Search site files",
            () -> files,
            file -> file.getFileName() == null ? file.toString() : file.getFileName().toString(),
            Path::toString,
            Path::toString,
            file -> cell(file),
            recents,
            blank ->
                files.isEmpty()
                    ? "This site has no text files to open."
                    : "No text files in this site match your search.",
            file -> {
              open.accept(file);
              return true;
            });
    if (actions != null) {
      picker.emptyAction(
          action(
              picker, actions, "Refresh site files", "file.refresh-site", "fileNavigatorRefresh"),
          files::isEmpty);
    }
    return picker;
  }

  private static javax.swing.JButton action(
      QuickPicker<Path> picker, ActionContext actions, String label, String id, String name) {
    var button = Buttons.secondary(label);
    button.setName(name);
    button.addActionListener(event -> {
      var window = javax.swing.SwingUtilities.getWindowAncestor(picker);
      if (window != null) window.dispose();
      MenuBars.dispatch(actions, id);
    });
    return button;
  }

  private static ListRows.Cell cell(Path file) {
    var name = file.getFileName() == null ? file.toString() : file.getFileName().toString();
    var folder = file.getParent();
    return new ListRows.Cell(
        name,
        folder == null ? null : folder + java.io.File.separator,
        org.assemblyengine.studio.ui.Icons.get("design-file"),
        false,
        file.toString());
  }
}
