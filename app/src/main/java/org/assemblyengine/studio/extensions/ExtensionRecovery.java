package org.assemblyengine.studio.extensions;

import java.awt.GraphicsEnvironment;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.lifecycle.ChildProcesses;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.ProblemDetails;

/// Recovery copies never overwrite design files. The emergency dialog has its own JVM and EDT,
/// because posting a dialog to the blocked application's EDT cannot offer a way out.
public final class ExtensionRecovery {
  public record Copy(Path file, String text) {}

  public record Report(Path directory, List<Path> copies) {
    public Report {
      copies = List.copyOf(copies);
    }
  }

  private final Path stateDirectory;
  private final Supplier<List<Copy>> snapshots;

  public ExtensionRecovery(Path stateDirectory, Supplier<List<Copy>> snapshots) {
    this.stateDirectory = stateDirectory;
    this.snapshots = snapshots;
  }

  public Report prepare(ExtensionWatchdog.Stall stall) throws IOException {
    Path root = stateDirectory.resolve("recovery");
    Files.createDirectories(root);
    Path directory = Files.createTempDirectory(root, "extension-");
    var copies = new ArrayList<Path>();
    var manifest = new StringBuilder();
    for (Copy snapshot : snapshots.get()) {
      Path copy = directory.resolve(copies.size() + "-" + snapshot.file().getFileName());
      Files.writeString(copy, snapshot.text(), StandardCharsets.UTF_8);
      copies.add(copy);
      manifest.append(copy.getFileName()).append("\t").append(snapshot.file()).append('\n');
    }
    Files.writeString(directory.resolve("files.txt"), manifest, StandardCharsets.UTF_8);
    Files.writeString(
        directory.resolve("event-thread.txt"), stall.stack().toString(), StandardCharsets.UTF_8);
    return new Report(directory, copies);
  }

  public void stalled(ExtensionWatchdog.Stall stall) {
    String message;
    String details;
    boolean recovered;
    try {
      var report = prepare(stall);
      int count = report.copies().size();
      message =
          count == 0
              ? "There were no unsaved design files to copy."
              : "Studio saved recovery copies without overwriting the original files.";
      details =
          count + (count == 1 ? " recovery copy\n" : " recovery copies\n") + report.directory();
      recovered = true;
    } catch (IOException | RuntimeException failure) {
      message =
          "Studio couldn’t save recovery copies. Recover unsaved work before restarting Studio.";
      details = ExtensionCalls.details(failure);
      recovered = false;
      System.getLogger(ExtensionRecovery.class.getName())
          .log(System.Logger.Level.ERROR, message, failure);
    }
    System.getLogger(ExtensionRecovery.class.getName())
        .log(System.Logger.Level.ERROR, stall.extension().name() + ": " + message + "\n" + details);
    if (GraphicsEnvironment.isHeadless()) return;
    try {
      Process process =
          new ProcessBuilder(
                  Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                  "-cp",
                  System.getProperty("java.class.path"),
                  ExtensionRecovery.class.getName(),
                  stateDirectory.toString(),
                  stall.extension().fingerprint(),
                  stall.extension().name(),
                  message,
                  details,
                  StudioTheme.current().name(),
                  Boolean.toString(recovered))
              .redirectOutput(ProcessBuilder.Redirect.DISCARD)
              .redirectError(ProcessBuilder.Redirect.DISCARD)
              .start();
      ChildProcesses.shared()
          .register("Extension recovery", process, ChildProcesses.StopStrategy.closeInput());
    } catch (IOException | RuntimeException failure) {
      System.getLogger(ExtensionRecovery.class.getName())
          .log(System.Logger.Level.ERROR, "Could not open the extension recovery dialog.", failure);
    }
  }

  public static void disable(Path stateDirectory, String fingerprint) {
    new ExtensionConsent(stateDirectory.resolve("extension-consent")).disable(fingerprint).join();
  }

  public static void main(String[] args) {
    if (args.length != 7)
      throw new IllegalArgumentException(
          "Recovery prompt requires state, fingerprint, extension, message, details, theme and recovery status");
    SwingUtilities.invokeLater(() -> {
      StudioTheme.install(Theme.valueOf(args[5]));
      var scaffold = recoveryPrompt(args[2], args[3], args[4]);
      // recoveryPrompt gives the scaffold its primary action.
      Objects.requireNonNull(scaffold.primaryButton())
          .addActionListener(event -> {
            try {
              disable(Path.of(args[0]), args[1]);
            } catch (RuntimeException failure) {
              scaffold
                  .intro("Studio couldn’t save your choice to disable the extension.\n" + args[3])
                  .body(
                      ProblemDetails.disclosure(
                          "extensionRecoveryDetails",
                          args[4] + "\n\n" + ExtensionCalls.details(failure)));
              DialogScaffold.refit(scaffold);
              return;
            }
            scaffold.dismiss();
            var next =
                Boolean.parseBoolean(args[6])
                    ? "Restart Studio and reopen the site."
                    : "Recover unsaved work before restarting Studio.";
            new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.ORDINARY)
                .heading("Studio will leave this exact version of the extension off.")
                .intro(next)
                .body(ProblemDetails.disclosure("extensionRecoveryDetails", args[4]))
                .showModal(null, "Extension disabled");
          });
      scaffold.showModal(null, "Disable extension");
    });
  }

  static DialogScaffold recoveryPrompt(String name, String message, String details) {
    var scaffold =
        new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.ORDINARY)
            .heading(name + " stopped Studio from responding.")
            .intro(message)
            .body(ProblemDetails.disclosure("extensionRecoveryDetails", details))
            .closeLabel("Cancel")
            .cancelByDefault();
    scaffold.primary("Disable extension");
    return scaffold;
  }
}
