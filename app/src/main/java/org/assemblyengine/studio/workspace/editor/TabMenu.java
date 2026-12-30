package org.assemblyengine.studio.workspace.editor;

import java.awt.HeadlessException;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Supplier;
import javax.swing.JComponent;
import javax.swing.JPopupMenu;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.ContextMenus;
import org.assemblyengine.studio.actions.SiteActions;
import org.assemblyengine.studio.contracts.SitePath;
import org.jspecify.annotations.Nullable;

/// The menu of an editor tab. The tab is the selected one by the time the menu opens, so its
/// commands are the window's own, which act on the selected tab. Copy relative path is the one
/// exception: the window's command copies the row selected in the Site tree, and here it copies the
/// tab's file.
final class TabMenu implements ActionContext {
  static final String COPY_PATH = "file.copy-relative-path";

  /// The menu's rows by group: closing, moving, finding the file elsewhere, then reloading it.
  static final List<List<String>> GROUPS =
      List.of(
          List.of("file.close-tab", "file.close-other-tabs", "file.close-tabs-right"),
          List.of("file.move-tab-left", "file.move-tab-right"),
          List.of(COPY_PATH, "file.show-in-site-tree"),
          List.of("file.reload"));

  private final Supplier<ActionContext> window;
  private final Path file;

  /// @param file the tab's file relative to the site
  private TabMenu(Supplier<ActionContext> window, Path file) {
    this.window = window;
    this.file = file;
  }

  /// The menu of the tab of `file`, shown against `strip`.
  static @Nullable JPopupMenu build(Supplier<ActionContext> window, Path file, JComponent strip) {
    return ContextMenus.build(
        "Actions for " + file.getFileName(), new TabMenu(window, file), strip, GROUPS);
  }

  @Override
  public void run(String id) {
    if (id.equals(COPY_PATH)) copyPath();
    else window.get().run(id);
  }

  @Override
  public @Nullable String unavailableReason(String id) {
    if (id.equals(COPY_PATH)) return file.isAbsolute() ? "This file is outside the site." : null;
    return window.get().unavailableReason(id);
  }

  @Override
  public @Nullable String commandLine(String id) {
    return window.get().commandLine(id);
  }

  @Override
  public void status(String text) {
    window.get().status(text);
  }

  @Override
  public SiteActions siteActions() {
    return window.get().siteActions();
  }

  @Override
  public boolean demo() {
    return window.get().demo();
  }

  private void copyPath() {
    try {
      Toolkit.getDefaultToolkit()
          .getSystemClipboard()
          .setContents(new StringSelection(SitePath.slashed(file)), null);
      status("Relative path copied.");
    } catch (HeadlessException | IllegalStateException unavailable) {
      status("The clipboard is unavailable.");
    }
  }
}
