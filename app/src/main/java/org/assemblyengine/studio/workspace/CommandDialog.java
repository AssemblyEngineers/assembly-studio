package org.assemblyengine.studio.workspace;

import java.awt.Component;
import org.assemblyengine.studio.ui.CommandBlock;
import org.assemblyengine.studio.ui.DialogScaffold;

/// The modal dialog that shows the `ae` command an action would run.
///
/// Recorded demo actions run no command. Connected local workflows use their own input and
/// execution panels; Studio also saves local documents and preferences directly.
final class CommandDialog {
  private CommandDialog() {}

  /// Shows `line` under `title` over the window that holds `owner`, and returns when the user
  /// closes it.
  static void show(Component owner, String title, String line) {
    var block = new CommandBlock("demoCommand");
    block.show(line);
    new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.ORDINARY)
        .heading("This is the command Studio would run for a real site.")
        .intro("The demo does not run this command.")
        .command(block)
        .showModal(owner, title);
  }
}
