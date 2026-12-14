package org.assemblyengine.studio.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AgentDiscoveryTest {
  @TempDir Path directory;

  @Test
  void configuredQuotedCommandTakesPrecedenceAndSurvivesPreferenceChanges() throws Exception {
    var file = directory.resolve("preferences.properties");
    var preferences = new StudioPreferences(file);
    preferences.setAgentCommand("'/opt/Agent Client/bin/acp' --model \"a b\" ''");
    preferences.setSelectedTheme("dark");
    var loaded = new StudioPreferences(file);
    var discovery =
        new AgentDiscovery(
            name -> {
              assertEquals("/opt/Agent Client/bin/acp", name);
              return Optional.of(Path.of(name));
            },
            (command, cwd) -> {
              throw new AssertionError("Configured agents need no Node probe");
            });
    var found = assertInstanceOf(AgentDiscovery.Found.class, discovery.find(loaded, directory));
    assertEquals(Path.of("/opt/Agent Client/bin/acp"), found.executable());
    assertEquals(List.of("/opt/Agent Client/bin/acp", "--model", "a b", ""), found.command());
    assertEquals("dark", loaded.selectedTheme().orElseThrow());
    loaded.setAgentCommand(null);
    assertTrue(new StudioPreferences(file).agentCommand().isEmpty());
  }

  @Test
  void defaultChecksNodeAndPinsAdapterWithoutLaunchingIt() {
    var calls = new AtomicInteger();
    var discovery =
        new AgentDiscovery(
            name -> Optional.of(Path.of("/tools", name)),
            (command, cwd) -> {
              calls.incrementAndGet();
              assertEquals(List.of("/tools/node", "--version"), command);
              assertEquals(directory, cwd);
              return version("v22.14.0");
            });
    var found = assertInstanceOf(AgentDiscovery.Found.class, discovery.find("", directory));
    assertEquals(Path.of("/tools/npx"), found.executable());
    assertEquals(
        List.of("/tools/npx", "-y", "@agentclientprotocol/claude-agent-acp@0.107.0"),
        found.command());
    assertEquals(1, calls.get());
  }

  @Test
  void explainsMissingNodeOldNodeMissingNpxAndInvalidVersion() {
    var absent =
        new AgentDiscovery(
            name -> Optional.empty(),
            (command, cwd) -> {
              throw new AssertionError("Nothing to run");
            });
    var missing = assertInstanceOf(AgentDiscovery.Missing.class, absent.find("", directory));
    assertTrue(missing.reason().contains("No Node.js"));
    assertTrue(missing.guidance().contains("https://nodejs.org"));
    assertTrue(missing.guidance().contains("Set up agent"));
    var old =
        new AgentDiscovery(
            name -> Optional.of(Path.of("/tools", name)), (command, cwd) -> version("v20.19.0"));
    assertTrue(
        assertInstanceOf(AgentDiscovery.Missing.class, old.find("", directory))
            .reason()
            .contains("too old"));
    var noNpx =
        new AgentDiscovery(
            name -> name.equals("npx") ? Optional.empty() : Optional.of(Path.of("/tools", name)),
            (command, cwd) -> version("v25.0.0"));
    assertTrue(
        assertInstanceOf(AgentDiscovery.Missing.class, noNpx.find("", directory))
            .reason()
            .contains("npx was not found"));
    var invalid =
        new AgentDiscovery(
            name -> Optional.of(Path.of("/tools", name)),
            (command, cwd) -> version("not a version"));
    assertTrue(
        assertInstanceOf(AgentDiscovery.Missing.class, invalid.find("", directory))
            .reason()
            .contains("could not be checked"));
  }

  @Test
  void reportsInvalidOrMissingConfiguredCommandsWithoutFallingBack() {
    var discovery =
        new AgentDiscovery(
            name -> Optional.empty(),
            (command, cwd) -> {
              throw new AssertionError();
            });
    var missing =
        assertInstanceOf(AgentDiscovery.Missing.class, discovery.find("'broken", directory));
    assertNotNull(missing.details());
    assertFalse(missing.reason().contains(missing.details()));
    assertTrue(
        assertInstanceOf(AgentDiscovery.Missing.class, discovery.find("missing --stdio", directory))
            .reason()
            .contains("missing"));
    assertEquals(
        List.of("agent", "a b", "c\\d"), AgentDiscovery.splitCommand("agent a\\ b 'c\\d'"));
    assertThrows(IllegalArgumentException.class, () -> AgentDiscovery.splitCommand("agent \\"));
  }

  private static Process version(String version) throws java.io.IOException {
    var command = new java.util.ArrayList<>(AgentClientTest.command(Path.of("version"), version));
    return new ProcessBuilder(command).start();
  }
}
