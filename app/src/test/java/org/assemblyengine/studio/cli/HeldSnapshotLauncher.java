package org.assemblyengine.studio.cli;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import javax.swing.SwingUtilities;

/// Holds the first snapshot's children, then runs subsequent fetches with the wizard's fake ae.
public final class HeldSnapshotLauncher {
  private static final String MANIFEST = "e".repeat(64);

  public static final String OUTPUT =
      """
      {"command":"fetch snapshot","event":"started","server":"main"}
      {"event":"finished","path":".ae/manifests/%s.json"}
      """
          .formatted(MANIFEST);

  private final LateProcess snapshot;
  private final List<String> commands = new ArrayList<>();
  private boolean held;

  public HeldSnapshotLauncher(LateProcess snapshot) {
    this.snapshot = snapshot;
  }

  public FetchTiles fetchTiles() {
    var runner = new ProcessRunner(1024, this::start, 1);
    return new FetchTiles(new StreamingRunner(runner, SwingUtilities::invokeLater));
  }

  public synchronized List<String> commands() {
    return List.copyOf(commands);
  }

  private synchronized Process start(ProcessBuilder builder) throws IOException {
    var subcommand = builder.command().get(3);
    commands.add(subcommand);
    if (!held && subcommand.equals("snapshot")) {
      held = true;
      return snapshot;
    }
    return builder.start();
  }
}
