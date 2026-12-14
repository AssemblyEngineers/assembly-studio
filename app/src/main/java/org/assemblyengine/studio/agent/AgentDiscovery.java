package org.assemblyengine.studio.agent;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.studio.settings.StudioPreferences;

/// Discovers commands, never starts an agent or assumes that discovery establishes authentication.
public final class AgentDiscovery {
  public static final String ADAPTER = "@agentclientprotocol/claude-agent-acp@0.107.0";
  private static final String INSTALL =
      "Choose an agent executable in Set up agent. The Claude adapter needs Node.js 22 or newer from https://nodejs.org.";

  @FunctionalInterface
  public interface Launcher {
    Process start(List<String> command, Path cwd) throws IOException;
  }

  @FunctionalInterface
  public interface PathLookup {
    Optional<Path> find(String executable);
  }

  public sealed interface Result permits Found, Missing {}

  public record Found(String name, Path executable, List<String> command) implements Result {
    public Found {
      command = List.copyOf(command);
    }
  }

  public record Missing(String reason, String guidance, String details) implements Result {
    public Missing(String reason, String guidance) {
      this(reason, guidance, null);
    }
  }

  public static final Launcher SYSTEM =
      (command, cwd) -> new ProcessBuilder(command).directory(cwd.toFile()).start();

  private final PathLookup paths;
  private final Launcher launcher;

  public AgentDiscovery(PathLookup paths, Launcher launcher) {
    this.paths = paths;
    this.launcher = launcher;
  }

  public static AgentDiscovery system() {
    return new AgentDiscovery(AgentDiscovery::onPath, SYSTEM);
  }

  /// May run node --version and must be called off the event thread.
  public Result find(StudioPreferences preferences, Path cwd) {
    return find(preferences == null ? "" : preferences.agentCommand().orElse(""), cwd);
  }

  public Result find(String configured, Path cwd) {
    if (!configured.isBlank()) {
      final List<String> command;
      try {
        command = splitCommand(configured);
      } catch (IllegalArgumentException invalid) {
        return new Missing("Enter a valid agent command.", INSTALL, invalid.getMessage());
      }
      var executable = paths.find(command.getFirst());
      if (executable.isEmpty())
        return new Missing("Studio couldn't find " + command.getFirst() + ".", INSTALL);
      var resolved = new ArrayList<>(command);
      resolved.set(0, executable.get().toString());
      return new Found("Agent", executable.get(), resolved);
    }
    var node = paths.find("node");
    if (node.isEmpty()) return new Missing("No Node.js executable was found on PATH.", INSTALL);
    Process probe = null;
    try {
      probe = launcher.start(List.of(node.get().toString(), "--version"), cwd);
      // Version output is tiny. The timeout bounds a broken launcher before reading its pipes.
      if (!probe.waitFor(5, TimeUnit.SECONDS))
        return new Missing("Node.js version check timed out at " + node.get(), INSTALL);
      var version =
          new String(probe.getInputStream().readNBytes(256), StandardCharsets.UTF_8).strip();
      if (probe.exitValue() != 0 || !version.matches("v[0-9]+\\.[0-9]+\\.[0-9]+.*"))
        return new Missing("Node.js version could not be checked at " + node.get(), INSTALL);
      int major = Integer.parseInt(version.substring(1, version.indexOf('.')));
      if (major < 22)
        return new Missing(
            "Node.js "
                + version
                + " at "
                + node.get()
                + " is too old; Node.js 22 or newer is required.",
            INSTALL);
      var npx = paths.find("npx");
      if (npx.isEmpty())
        return new Missing("Node.js was found, but npx was not found on PATH.", INSTALL);
      return new Found("Claude agent", npx.get(), List.of(npx.get().toString(), "-y", ADAPTER));
    } catch (IOException | IllegalArgumentException failure) {
      return new Missing("Studio couldn't check the Node.js version.", INSTALL, failure.toString());
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      return new Missing("Agent discovery was interrupted.", INSTALL);
    } finally {
      if (probe != null && probe.isAlive()) probe.destroyForcibly();
    }
  }

  /// Quoting groups arguments; this is not a shell and performs no expansion or redirection.
  public static List<String> splitCommand(String command) {
    var result = new ArrayList<String>();
    var token = new StringBuilder();
    char quote = 0;
    boolean escaped = false;
    boolean started = false;
    for (int i = 0; i < command.length(); i++) {
      char c = command.charAt(i);
      if (escaped) {
        token.append(c);
        escaped = false;
        started = true;
      } else if (c == '\\' && quote != '\'') {
        escaped = true;
        started = true;
      } else if (quote != 0) {
        if (c == quote) quote = 0;
        else token.append(c);
      } else if (c == '\'' || c == '"') {
        quote = c;
        started = true;
      } else if (Character.isWhitespace(c)) {
        if (started) {
          result.add(token.toString());
          token.setLength(0);
          started = false;
        }
      } else {
        token.append(c);
        started = true;
      }
    }
    if (quote != 0 || escaped) throw new IllegalArgumentException("Unclosed quote or escape");
    if (started) result.add(token.toString());
    if (result.isEmpty() || result.getFirst().isBlank())
      throw new IllegalArgumentException("Empty command");
    return List.copyOf(result);
  }

  private static Optional<Path> onPath(String name) {
    var path = Path.of(name);
    if (path.isAbsolute())
      return Files.isRegularFile(path) && Files.isExecutable(path)
          ? Optional.of(path.normalize())
          : Optional.empty();
    if (name.contains(File.separator)) return Optional.empty();
    for (var directory : System.getenv().getOrDefault("PATH", "").split(File.pathSeparator)) {
      if (directory.isBlank()) continue;
      var candidate = Path.of(directory).resolve(name).toAbsolutePath().normalize();
      if (Files.isRegularFile(candidate) && Files.isExecutable(candidate))
        return Optional.of(candidate);
    }
    return Optional.empty();
  }
}
