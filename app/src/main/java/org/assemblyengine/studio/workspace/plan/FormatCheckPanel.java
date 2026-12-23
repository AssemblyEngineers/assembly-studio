package org.assemblyengine.studio.workspace.plan;

import java.awt.Component;
import java.nio.file.Path;
import java.util.function.Supplier;
import javax.swing.JDialog;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.FormatCheck;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.workspace.command.LocalCommandPanel;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;

/// An explicit check of saved files, separate from editor buffer ownership.
public final class FormatCheckPanel extends LocalCommandPanel {
  interface Run extends LocalCommandPanel.Run {}

  public static JDialog show(
      Component parent, Path site, LocalCommandRuns owner, WorkspaceEngine engines) {
    return showDialog(
        parent,
        "Check formatting",
        withEngine(withOwner(new FormatCheckPanel(site, () -> {}), owner), engines));
  }

  FormatCheckPanel(Path site, Supplier<Run> runs, Runnable closeDialog) {
    this(site, runs, closeDialog, 120_000);
  }

  FormatCheckPanel(Path site, Runnable closeDialog) {
    this(
        site,
        () -> {
          var check = new FormatCheck();
          return new Run() {
            public CommandReport run(Invocation invocation) {
              return check.run(invocation);
            }

            public void cancel() {
              check.cancel();
            }
          };
        },
        closeDialog);
  }

  FormatCheckPanel(Path site, Supplier<Run> runs, Runnable closeDialog, int deadlineMillis) {
    super(
        Risk.ORDINARY,
        site,
        runs,
        closeDialog,
        deadlineMillis,
        "formatCheck",
        "Find formatting problems in the saved design and kit files.",
        "Check formatting in saved design and kit files. Unsaved edits and editor findings are not changed.",
        "Check formatting",
        "Cancel");
  }

  @Override
  protected String effect(java.util.List<Invocation> frozen) {
    return "Studio will check the formatting of every saved design and kit file in "
        + siteName()
        + ". No file is changed.";
  }

  @Override
  protected Invocation invocation() {
    return FormatCheck.invocation(executablePath(), site());
  }
}
