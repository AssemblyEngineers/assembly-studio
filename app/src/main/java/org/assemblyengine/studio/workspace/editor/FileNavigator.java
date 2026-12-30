package org.assemblyengine.studio.workspace.editor;

import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.ListRows;
import org.assemblyengine.studio.ui.QuickPicker;
import org.jspecify.annotations.Nullable;

/// Searches the current site's known text files without probing the filesystem.
///
/// It is the same popup as the command palette, a [QuickPicker]: files opened lately first, then
/// the best match for the file name, with the folder right aligned in secondary text.
public final class FileNavigator {
  /// How many recently opened files are ranked first.
  private static final int RECENT_FILES = 5;

  private static final QuickPicker.Recents RECENTS = new QuickPicker.Recents(RECENT_FILES);

  private FileNavigator() {}

  /// The picker over a site's text files, not yet in a window.
  public static QuickPicker<Path> createPicker(
      List<Path> files, Consumer<Path> open, @Nullable ActionContext actions) {
    return createPicker(files, open, actions, RECENTS);
  }

  /// The same picker ranking against a given set of recently opened files.
  public static QuickPicker<Path> createPicker(
      List<Path> files,
      Consumer<Path> open,
      @Nullable ActionContext actions,
      QuickPicker.Recents recents) {
    boolean world = actions != null && actions.worldWorkspace();
    var picker =
        new QuickPicker<Path>(
            "fileNavigator",
            world ? "Search world files" : "Search site files",
            () -> files,
            file -> file.getFileName() == null ? file.toString() : file.getFileName().toString(),
            Path::toString,
            Path::toString,
            file -> cell(file),
            recents,
            blank ->
                files.isEmpty()
                    ? world
                        ? "This world has no text files to open."
                        : "This site has no text files to open."
                    : world
                        ? "No text files in this world match your search."
                        : "No text files in this site match your search.",
            file -> {
              open.accept(file);
              return true;
            });
    if (actions != null) {
      var refresh = Buttons.secondary(world ? "Refresh world files" : "Refresh site files");
      refresh.setName("fileNavigatorRefresh");
      picker.emptyAction(
          refresh, files::isEmpty, () -> MenuBars.dispatch(actions, "file.refresh-site"));
    }
    return picker;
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
