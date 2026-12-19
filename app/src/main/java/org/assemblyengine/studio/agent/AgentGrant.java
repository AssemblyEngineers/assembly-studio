package org.assemblyengine.studio.agent;

import java.nio.file.Path;
import java.util.List;

/// A rule the builder gave for one agent session with Always allow. It is Studio's own and is never
/// sent to the agent or written into the site.
///
/// A grant covers only what its name says, and [AgentGate] checks it after the rules no grant can
/// override. It never covers an engine subcommand Studio refuses, or a path in a servers file.
public sealed interface AgentGrant {
  /// Whether the call that was asked about is the kind this grant covers.
  boolean covers(AgentCall call);

  /// What the Always allow button says for this grant, in Studio's words.
  String label();

  /// Simple commands that run one engine program with one subcommand, whatever follows.
  ///
  /// @param program the program as the agent wrote it
  /// @param subcommand the word after the program and an optional `--json`
  record EngineCommand(String program, String subcommand) implements AgentGrant {
    @Override
    public boolean covers(AgentCall call) {
      var command = call.command();
      return command != null
          && command.simple()
          && !command.tokens().isEmpty()
          && command.tokens().getFirst().equals(program)
          && command.subcommand().filter(subcommand::equals).isPresent();
    }

    @Override
    public String label() {
      var name = program.substring(program.lastIndexOf('/') + 1);
      return "Always allow " + name + " " + subcommand;
    }
  }

  /// The identical simple command.
  ///
  /// @param tokens the words of the command
  record ExactCommand(List<String> tokens) implements AgentGrant {
    public ExactCommand {
      tokens = List.copyOf(tokens);
    }

    @Override
    public boolean covers(AgentCall call) {
      var command = call.command();
      return command != null && command.simple() && command.tokens().equals(tokens);
    }

    @Override
    public String label() {
      return "Always allow this command";
    }
  }

  /// Edits to one file, by where it really is.
  ///
  /// @param file the real path of the file
  /// @param name the file's name, as the button shows it
  record FileEdits(Path file, AgentSaid name) implements AgentGrant {
    @Override
    public boolean covers(AgentCall call) {
      return call.kind() == AgentToolText.Kind.WRITE
          && !call.files().isEmpty()
          && call.files().stream()
              .allMatch(entry -> entry.inside() && entry.real().filter(file::equals).isPresent());
    }

    @Override
    public String label() {
      return "Always allow edits to " + name.codeLine(AgentLimits.OPTION_LABEL);
    }
  }

  /// Fetches and connections to one host.
  ///
  /// @param host the host in lower case
  record Host(String host) implements AgentGrant {
    @Override
    public boolean covers(AgentCall call) {
      return call.host() != null && call.host().equals(host);
    }

    @Override
    public String label() {
      return "Always allow " + host;
    }
  }
}
