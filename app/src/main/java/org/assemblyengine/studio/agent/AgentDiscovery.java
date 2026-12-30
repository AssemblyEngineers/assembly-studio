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
import org.jspecify.annotations.Nullable;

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

  /// Why no agent was found. A caller that treats one cause differently reads this, never the words
  /// of the reason, which are for people.
  public enum Cause {
    /// The search found nothing usable.
    NOT_FOUND,
    /// The command was usable, but Studio couldn’t remember it, so confirming again may help.
    NOT_SAVED
  }

  public record Missing(String reason, String guidance, @Nullable String details, Cause cause)
      implements Result {
    public Missing(String reason, String guidance, @Nullable String details) {
      this(reason, guidance, details, Cause.NOT_FOUND);
    }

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
  public Result find(@Nullable StudioPreferences preferences, Path cwd) {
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
        return new Missing("Studio couldn’t find " + command.getFirst() + ".", INSTALL);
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
      return new Missing("Studio couldn’t check the Node.js version.", INSTALL, failure.toString());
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
    var words = new CommandWords(command);
    String word;
    while ((word = words.next()) != null) result.add(word);
    if (result.isEmpty() || result.getFirst().isBlank())
      throw new IllegalArgumentException("Empty command");
    return List.copyOf(result);
  }

  private static final class CommandWords {
    private static final String UNCLOSED = "Unclosed quote or escape";
    private final String command;
    private int at;

    CommandWords(String command) {
      this.command = command;
    }

    // End of input is distinct from a quoted empty argument.
    @Nullable String next() {
      while (at < command.length() && Character.isWhitespace(command.charAt(at))) at++;
      return at == command.length() ? null : readWord();
    }

    private String readWord() {
      var word = new StringBuilder();
      char quote = 0;
      while (at < command.length()) {
        char c = command.charAt(at++);
        if (c == '\\' && quote != '\'') {
          if (at == command.length()) throw new IllegalArgumentException(UNCLOSED);
          word.append(command.charAt(at++));
        } else if (quote != 0) {
          if (c == quote) quote = 0;
          else word.append(c);
        } else if (c == '\'' || c == '"') {
          quote = c;
        } else if (Character.isWhitespace(c)) {
          break;
        } else {
          word.append(c);
        }
      }
      if (quote != 0) throw new IllegalArgumentException(UNCLOSED);
      return word.toString();
    }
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
