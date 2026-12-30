package org.assemblyengine.studio.workspace.plan;

import java.awt.Component;
import java.nio.file.Path;
import java.util.function.Consumer;
import javax.swing.JDialog;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.editor.FormatSession;
import org.assemblyengine.studio.workspace.editor.SessionOperations;
import org.assemblyengine.studio.workspace.site.CommandBindings;
import org.assemblyengine.studio.workspace.site.CommandWindows;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;

/// Check formatting and Format site, and the one window each opens.
///
/// A second request brings the open window forward. Once closed, neither opens again, so a late
/// request cannot leave a formatter window behind for a site that has gone.
public final class FormatCommands {
  private final Component parent;
  private final Path root;
  private final boolean demo;
  private final boolean world;
  private final LocalCommandRuns runs;
  private final FormatSession session;
  private final WorkspaceEngine engines;
  private final SessionOperations operations;
  private final Consumer<JDialog> attach;
  private final CommandWindows windows = new CommandWindows();
  private final CommandWindows.Slot<JDialog> checkDialog =
      windows.dialog(dialog -> ((FormatCheckPanel) dialog.getContentPane()).close());
  private final CommandWindows.Slot<JDialog> rewriteDialog =
      windows.dialog(dialog -> ((FormatRewritePanel) dialog.getContentPane()).close());

  /// @param parent the window the dialogs open over
  /// @param attach gives a new dialog the window's command actions
  public FormatCommands(
      Component parent,
      Path root,
      boolean demo,
      boolean world,
      LocalCommandRuns runs,
      FormatSession session,
      WorkspaceEngine engines,
      SessionOperations operations,
      Consumer<JDialog> attach) {
    this.parent = parent;
    this.root = root;
    this.demo = demo;
    this.world = world;
    this.runs = runs;
    this.session = session;
    this.engines = engines;
    this.operations = operations;
    this.attach = attach;
  }

  public void bind(CommandBindings commands) {
    commands.bind(
        "edit.check-format",
        this::check,
        () -> {
          if (world) return "Studio can’t check formatting in a world yet.";
          return demo
              ? "Formatting checks require a local site. Recorded demo files are not checked."
              : null;
        });
    commands.bind(
        "edit.format",
        this::rewrite,
        () -> {
          if (world) return "Studio can’t format an assembly in a world yet.";
          if (demo)
            return "Formatting requires a local site. Recorded demo files are not rewritten.";
          return operations.formatLocked()
              ? "Wait for formatting and reloading design files to finish."
              : null;
        });
  }

  /// Closes both windows and what runs in them. Later requests open nothing.
  public void close() {
    windows.close();
  }

  private void check() {
    checkDialog.show(() -> FormatCheckPanel.show(parent, root, runs, engines), attach);
  }

  private void rewrite() {
    rewriteDialog.show(() -> FormatRewritePanel.show(parent, root, runs, session, engines), attach);
  }
}
