package org.assemblyengine.studio.workspace.command;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.swing.JTextArea;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.theme.StudioTheme;

/// Shared presentation only. Command capture and admission stay with their owners.
public final class CommandConfirmation {
  private CommandConfirmation() {}

  public static JTextArea text(String name, int rows, boolean mono) {
    var text = new JTextArea(rows, 1);
    text.setName(name);
    text.getAccessibleContext()
        .setAccessibleName(
            name.replace("planGeneration", "Create plan ")
                .replace("renderAll", "Render ")
                .replace("fetchWorld", "Fetch world ")
                .replace("applyDryRun", "Dry run apply ")
                .replace("checkEvidence", "Check applied change ")
                .replace("receiptNote", ReceiptNotePanel.TITLE + " ")
                .replace("formatCheck", "Check formatting ")
                .replace("formatRewrite", "Format files ")
                .replace("mutation", "")
                .replace("Arguments", "Full arguments and environment")
                .replace("Preview", "Command")
                .replace("Result", "Raw result")
                .replace("Summary", "Result")
                .replace("Explanation", "What will happen"));
    text.setEditable(false);
    text.setLineWrap(true);
    text.setWrapStyleWord(!mono);
    text.setFont(StudioTheme.font(mono ? "code-small" : "ui-body"));
    return text;
  }

  public static String commands(List<Invocation> invocations) {
    return invocations.stream()
        .map(invocation ->
            quote(invocation.executable().toString())
                + " "
                + invocation.arguments().stream()
                    .map(CommandConfirmation::quote)
                    .collect(Collectors.joining(" ")))
        .collect(Collectors.joining("\n\n"));
  }

  /// The command that rolls a recorded change back from a shell, run in the site's folder.
  ///
  /// @param engine the engine's executable, or its name where Studio has none
  public static String rollbackLine(String engine, String receipt, Path servers, String server) {
    return rollbackLine(engine, receipt, false, servers, server);
  }

  /// @param everyStage whether to take back every applied stage of the receipt's plan, which the
  ///   Engine takes `--stage` before the receipt for
  public static String rollbackLine(
      String engine, String receipt, boolean everyStage, Path servers, String server) {
    return Stream.of(
            engine,
            "rollback",
            everyStage ? "--stage" : null,
            receipt,
            "--servers",
            servers.toString(),
            "--server",
            server)
        .filter(Objects::nonNull)
        .map(CommandConfirmation::quote)
        .collect(Collectors.joining(" "));
  }

  private static String quote(String argument) {
    if (argument.matches("[a-zA-Z0-9_./:=,+-]+")) return argument;
    return "'" + argument.replace("'", "'\\''") + "'";
  }
}
