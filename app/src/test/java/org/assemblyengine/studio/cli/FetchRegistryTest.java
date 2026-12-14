package org.assemblyengine.studio.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FetchRegistryTest {
  @TempDir Path dir;

  private static String fixture(String name) throws Exception {
    try (var in = FetchRegistryTest.class.getResourceAsStream("/cli/fetch/" + name + ".jsonl")) {
      assertNotNull(in);
      return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
    }
  }

  @Test
  void pinnedEventsAndExitContradictions() throws Exception {
    String stored = fixture("registry-json"), refused = fixture("refused-fault-json");
    assertInstanceOf(
        FetchRegistryEvents.Stored.class, FetchRegistryEvents.parse(stored, 0, "main"));
    assertInstanceOf(
        FetchRegistryEvents.Refused.class, FetchRegistryEvents.parse(refused, 1, "main"));
    for (String bad :
        List.of(
            stored.replace("main", "other"),
            stored.replace(".ae/registry/", "../"),
            stored.replace("\"event\":\"finished\"", "\"extra\":1,\"event\":\"finished\""),
            stored + "{}\n",
            stored.stripTrailing()))
      assertInstanceOf(
          FetchRegistryEvents.Invalid.class, FetchRegistryEvents.parse(bad, 0, "main"));
    assertInstanceOf(
        FetchRegistryEvents.Invalid.class, FetchRegistryEvents.parse(stored, 1, "main"));
    assertInstanceOf(
        FetchRegistryEvents.Invalid.class, FetchRegistryEvents.parse(refused, 0, "main"));
  }

  @Test
  void syntheticFaultsAndFixedArguments() throws Exception {
    String start = "{\"command\":\"fetch registry\",\"event\":\"started\",\"server\":\"main\"}\n";
    String fault =
        start
            + "{\"event\":\"failed\",\"fault\":{\"kind\":\"io\",\"message\":\"unavailable\",\"path\":\"config\"}}\n";
    assertInstanceOf(
        FetchRegistryEvents.Failure.class, FetchRegistryEvents.parse(fault, 4, "main"));
    assertInstanceOf(
        FetchRegistryEvents.Invalid.class, FetchRegistryEvents.parse(fault, 3, "main"));
    Path exe = dir.resolve("fake executable"),
        site = Files.createDirectory(dir.resolve("site with spaces")),
        config = dir.resolve("config with spaces.json");
    var invocation = FetchRegistry.invocation(exe, site, config, "main");
    assertEquals(
        List.of("--json", "fetch", "registry", "--servers", config.toString(), "--server", "main"),
        invocation.arguments());
    assertThrows(
        IllegalArgumentException.class,
        () -> FetchRegistry.invocation(exe, site, Path.of("relative"), "main"));
    assertThrows(
        IllegalArgumentException.class, () -> FetchRegistry.invocation(exe, site, config, "Main"));
  }

  @Test
  void runsFixedCommandAndRetainsEvidence() throws Exception {
    Path site = Files.createDirectory(dir.resolve("site with spaces")).toRealPath();
    Path exe = dir.resolve("executable with spaces");
    Path config = dir.resolve("config with spaces.json");
    String output = fixture("registry-json");
    Files.writeString(
        exe,
        "#!/bin/sh\n[ \"$#\" = 7 ] && [ \"$1\" = --json ] && [ \"$2\" = fetch ] && [ \"$3\" = registry ] && [ \"$4\" = --servers ] && [ \"$5\" = '"
            + config
            + "' ] && [ \"$6\" = --server ] && [ \"$7\" = main ] && [ \"$PWD\" = '"
            + site
            + "' ] || exit 9\nprintf '%s' '"
            + output
            + "'\nprintf warning >&2\n");
    assertTrue(exe.toFile().setExecutable(true));
    var report = new FetchRegistry().run(FetchRegistry.invocation(exe, site, config, "main"));
    assertTrue(report.summary().contains("Block list saved"), report.summary());
    assertEquals(output, report.stdout());
    assertEquals("warning", report.stderr());
  }

  @Test
  void refusesForgedCommandsPathsAndEdtBeforeLaunch() throws Exception {
    Path exe = dir.resolve("fake"), marker = dir.resolve("marker"), config = dir.resolve("config");
    Files.writeString(exe, "#!/bin/sh\ntouch '" + marker + "'\n");
    assertTrue(exe.toFile().setExecutable(true));
    var fetch = new FetchRegistry();
    assertTrue(
        fetch
            .run(
                new Invocation(
                    exe,
                    dir,
                    List.of(
                        "--json",
                        "fetch",
                        "registry",
                        "--wrong",
                        config.toString(),
                        "--server",
                        "main")))
            .summary()
            .contains("Invalid"));
    assertTrue(
        fetch
            .run(
                new Invocation(
                    exe,
                    dir,
                    List.of(
                        "--json",
                        "fetch",
                        "registry",
                        "--servers",
                        config.toString(),
                        "--server",
                        "INVALID")))
            .summary()
            .contains("Invalid"));
    assertTrue(
        fetch
            .run(FetchRegistry.invocation(dir.resolve("missing"), dir, config, "main"))
            .summary()
            .contains("executable"));
    assertTrue(
        fetch
            .run(FetchRegistry.invocation(exe, dir.resolve("missing"), config, "main"))
            .summary()
            .contains("working directory"));
    var result = new java.util.concurrent.atomic.AtomicReference<CommandReport>();
    javax.swing.SwingUtilities.invokeAndWait(
        () -> result.set(fetch.run(FetchRegistry.invocation(exe, dir, config, "main"))));
    assertTrue(result.get().summary().contains("event dispatch thread"));
    assertFalse(Files.exists(marker));
  }

  @Test
  void rejectsMalformedFaultsAndFindings() {
    String start = "{\"command\":\"fetch registry\",\"event\":\"started\",\"server\":\"main\"}\n";
    String engine =
        start
            + "{\"event\":\"failed\",\"fault\":{\"kind\":\"engine\",\"message\":\"fault\",\"invariant\":\"rule\"}}\n";
    assertInstanceOf(
        FetchRegistryEvents.Failure.class, FetchRegistryEvents.parse(engine, 3, "main"));
    assertInstanceOf(
        FetchRegistryEvents.Invalid.class, FetchRegistryEvents.parse(engine, 4, "main"));
    for (String bad :
        List.of(
            engine.replace("engine", "other"),
            engine.replace("\"fault\":{", "\"fault\":null,\"extra\":{"),
            start + "{\"event\":\"failed\"}\n",
            start + "{\"event\":\"refused\",\"findings\":[{}]}\n"))
      assertInstanceOf(
          FetchRegistryEvents.Invalid.class, FetchRegistryEvents.parse(bad, 1, "main"));
    assertInstanceOf(
        FetchRegistryEvents.Invalid.class, FetchRegistryEvents.parse(engine, 3, "INVALID"));
  }
}
