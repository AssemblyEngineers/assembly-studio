package org.assemblyengine.studio.workspace.site;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.EngineCheck;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// What the Engine page of Settings asks of a window's engine: take a chosen path, say why a path
/// is not an engine, find the installed one, and check an engine.
class WorkspaceEngineChoiceTest {
  @TempDir Path directory;

  private Path program(String name, String body) throws IOException {
    var folder = directory.resolve(name);
    Files.createDirectories(folder);
    var program = folder.resolve("ae");
    Files.writeString(program, "#!/bin/sh\n" + body + "\n");
    program.toFile().setExecutable(true);
    return program;
  }

  private WorkspaceEngine engines(Supplier<Optional<Engine>> installed) {
    return new WorkspaceEngine(
        null,
        installed::get,
        Optional::empty,
        reason -> {},
        reason -> {},
        Runnable::run,
        Runnable::run);
  }

  @Test
  void aChosenFolderBecomesTheEngineAndListenersHearOfIt() throws Exception {
    var program = program("runtime", "echo 'Usage: ae'");
    var engines = engines(Optional::empty);
    var heard = new AtomicInteger();
    engines.onChange(heard::incrementAndGet);
    var outcome = new ArrayList<Optional<String>>();

    engines.usePath(program.getParent(), outcome::add);

    assertEquals(List.of(Optional.empty()), outcome);
    assertEquals(Engine.of(program), engines.current().orElseThrow());
    assertEquals(1, heard.get());
  }

  @Test
  void somethingThatIsNotAnEngineIsRefusedWithAReasonAndTheEngineStays() throws Exception {
    var program = program("runtime", "echo 'Usage: ae'");
    var engines = engines(Optional::empty);
    engines.use(Engine.of(program));
    var outcome = new ArrayList<Optional<String>>();

    engines.usePath(directory.resolve("missing"), outcome::add);

    assertEquals(1, outcome.size());
    assertEquals(
        "There is no file at " + directory.resolve("missing") + ".",
        outcome.getFirst().orElseThrow());
    assertEquals(Engine.of(program), engines.current().orElseThrow());
  }

  @Test
  void theInstalledEngineIsFoundWhateverTheChoiceIs() throws Exception {
    var chosen = Engine.of(program("chosen", "echo 'Usage: ae'"));
    var installed = Engine.of(program("installed", "echo 'Usage: ae'"));
    var engines = engines(() -> Optional.of(installed));
    engines.use(chosen);
    var found = new ArrayList<Optional<Engine>>();

    engines.findInstalled(found::add);

    assertEquals(List.of(Optional.of(installed)), found);
    assertEquals(chosen, engines.current().orElseThrow());
  }

  @Test
  void aSearchThatFindsNothingOrFailsAnswersWithNothing() throws Exception {
    var found = new ArrayList<Optional<Engine>>();
    engines(Optional::empty).findInstalled(found::add);
    engines(
            () -> {
              throw new IllegalStateException("unreadable");
            })
        .findInstalled(found::add);

    assertEquals(List.of(Optional.empty(), Optional.empty()), found);
  }

  @Test
  void usingTheDefaultEngineClearsTheProgramOverrideAcrossReopens() throws Exception {
    var path = directory.resolve("preferences.properties");
    var preferences = new StudioPreferences(path);
    var chosen = Engine.of(program("chosen", "echo 'Usage: ae'"));
    var installed = Engine.of(program("runtimes/default", "echo 'Usage: ae'"));
    var engines =
        new WorkspaceEngine(
            preferences,
            () -> Optional.of(installed),
            Optional::empty,
            reason -> {},
            reason -> {},
            Runnable::run,
            Runnable::run);
    engines.use(chosen);
    assertTrue(engines.hasEngineOverride());
    engines.useDefault();
    preferences.flushWrites().get(5, java.util.concurrent.TimeUnit.SECONDS);

    assertEquals(Optional.of(installed), engines.current());
    assertFalse(engines.hasEngineOverride());
    assertTrue(new StudioPreferences(path).enginePath().isEmpty());
    assertEquals(Optional.empty(), engines.defaultEngineProblem());
  }

  @Test
  void aDiscoveredFallbackDoesNotReplaceAnUnavailableChosenProgram() throws Exception {
    var preferences = new StudioPreferences(directory.resolve("preferences.properties"));
    var missing = directory.resolve("missing");
    preferences.setEnginePath(missing);
    var installed = Engine.of(program("runtimes/default", "echo 'Usage: ae'"));
    var engines =
        new WorkspaceEngine(
            preferences,
            () -> Optional.of(installed),
            Optional::empty,
            reason -> {},
            reason -> {},
            Runnable::run,
            Runnable::run);

    engines.locate();

    assertEquals(Optional.of(installed), engines.current());
    assertEquals(Optional.of(missing), preferences.enginePath());
    assertTrue(engines.hasEngineOverride());
  }

  @Test
  void aCheckRunsTheEngineAndHandsOverWhatItFound() throws Exception {
    var engine = Engine.of(program("runtime", "echo 'Usage: ae'"));
    var broken = Engine.of(program("broken", "exit 2"));
    var results = new ArrayList<EngineCheck.Result>();
    var engines = engines(Optional::empty);

    engines.check(engine, results::add);
    engines.check(broken, results::add);

    assertTrue(results.get(0).ready());
    assertFalse(results.get(1).ready());
  }

  @Test
  void withoutAPreferencesFileThereIsNothingToRetrySaving() throws Exception {
    var engines = engines(Optional::empty);
    engines.use(Engine.of(program("runtime", "echo 'Usage: ae'")));

    assertEquals(Optional.empty(), engines.saveProblem());
    assertFalse(engines.retrySave());
  }
}
