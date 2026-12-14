package org.assemblyengine.studio.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ApplyDryRunTest {
  @TempDir Path temp;

  private String fixture() throws Exception {
    try (var in = getClass().getResourceAsStream("/cli/apply-dry-run/sandbox.jsonl")) {
      assertNotNull(in);
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  @Test
  void fixtureAndAdverseStreams() throws Exception {
    String stream = fixture();
    assertInstanceOf(
        ApplyDryRunEvents.Rehearsed.class,
        ApplyDryRunEvents.parse(stream, 0, "sandbox", "p-5160a"));
    for (String bad :
        List.of(
            stream.replace("sandbox", "other"),
            stream.replace("p-5160af9d302b9546", "p-6160af9d302b9546"),
            stream.replace("256", "-1"),
            stream.replace("256", "1.0"),
            stream + "{}\n",
            stream.stripTrailing()))
      assertInstanceOf(
          ApplyDryRunEvents.Invalid.class, ApplyDryRunEvents.parse(bad, 0, "sandbox", "p-5160a"));
    assertInstanceOf(
        ApplyDryRunEvents.Invalid.class, ApplyDryRunEvents.parse(stream, 1, "sandbox", "p-5160a"));
    String start = stream.substring(0, stream.indexOf('\n') + 1);
    String refused =
        start
            + "{\"event\":\"refused\",\"findings\":[{\"code\":\"AE6001\",\"cause\":\"fault\",\"message\":\"refused\"}]}\n";
    assertInstanceOf(
        ApplyDryRunEvents.Refused.class, ApplyDryRunEvents.parse(refused, 1, "sandbox", "p-5160a"));
    String failed =
        start
            + "{\"event\":\"failed\",\"fault\":{\"kind\":\"io\",\"message\":\"error\",\"path\":\"config\"}}\n";
    assertInstanceOf(
        ApplyDryRunEvents.Failure.class, ApplyDryRunEvents.parse(failed, 4, "sandbox", "p-5160a"));
    assertInstanceOf(
        ApplyDryRunEvents.Invalid.class, ApplyDryRunEvents.parse(failed, 3, "sandbox", "p-5160a"));
  }

  @Test
  void runsOnlyDryRunFromSiteWithSpaces() throws Exception {
    Path site = Files.createDirectory(temp.resolve("site with spaces")).toRealPath(),
        exe = temp.resolve("fake executable"),
        config = temp.resolve("config with spaces");
    String output = fixture();
    Files.writeString(
        exe,
        "#!/bin/sh\n[ \"$#\" = 8 ] && [ \"$1\" = --json ] && [ \"$2\" = apply ] && [ \"$3\" = p-5160a ] && [ \"$4\" = --dry-run ] && [ \"$5\" = --server ] && [ \"$6\" = sandbox ] && [ \"$7\" = --servers ] && [ \"$8\" = '"
            + config
            + "' ] && [ \"$PWD\" = '"
            + site
            + "' ] || exit 9\nprintf '%s' '"
            + output
            + "'\nprintf warning >&2\n");
    assertTrue(exe.toFile().setExecutable(true));
    var report =
        new ApplyDryRun().run(ApplyDryRun.invocation(exe, site, config, "sandbox", "p-5160a"));
    assertTrue(report.summary().contains("Dry run completed"), report.summary());
    assertEquals(output, report.stdout());
    assertEquals("warning", report.stderr());
  }

  @Test
  void namesTheServerAndTimeoutWithoutReplacingTheExactOutput() throws Exception {
    var output =
        """
        {"event":"started","command":"apply","server":"sandbox","plan_id":"p-5160a"}
        {"event":"failed","fault":{"kind":"io","message":"requesting the server failed: HttpConnectTimeoutException","path":"http://127.0.0.1:1/v1/info"}}
        """;
    var exe = temp.resolve("ae");
    Files.writeString(exe, "#!/bin/sh\nprintf '%s' '" + output + "'\nexit 4\n");
    assertTrue(exe.toFile().setExecutable(true));
    var report =
        new ApplyDryRun()
            .run(ApplyDryRun.invocation(exe, temp, temp.resolve("config"), "sandbox", "p-5160a"));
    assertEquals(
        "Couldn’t reach the server sandbox: the connection timed out while getting server information. Check that the server is running and its address in your servers file, then retry.",
        report.headline());
    assertEquals(CommandReport.DryRunFailure.CONNECTION_TIMEOUT, report.observation());
    assertEquals(output, report.stdout());
  }

  @Test
  void reportsCapturedClosedPortFailure() throws Exception {
    var output =
        """
        {"command":"apply","event":"started","plan_id":"p-bcad379487b8295c","server":"localhost"}
        {"event":"failed","fault":{"kind":"io","message":"requesting the server failed: ConnectException","path":"http://127.0.0.1:9/v1/info"}}
        """;
    var exe = temp.resolve("ae");
    Files.writeString(exe, "#!/bin/sh\nprintf '%s' '" + output + "'\nexit 4\n");
    assertTrue(exe.toFile().setExecutable(true));
    var report =
        new ApplyDryRun()
            .run(
                ApplyDryRun.invocation(
                    exe, temp, temp.resolve("config"), "localhost", "p-bcad379487b8295c"));
    assertEquals(
        "Couldn’t reach the server localhost: the connection could not be opened while getting server information. Check that the server is running and its address in your servers file, then retry.",
        report.headline());
    assertEquals(CommandReport.DryRunFailure.CONNECTION_FAILED, report.observation());
    assertEquals(output, report.stdout());
  }

  @Test
  void refusesActualApplyAndInvalidCommandsBeforeLaunch() throws Exception {
    Path exe = temp.resolve("fake"),
        marker = temp.resolve("marker"),
        config = temp.resolve("config");
    Files.writeString(exe, "#!/bin/sh\ntouch '" + marker + "'\n");
    assertTrue(exe.toFile().setExecutable(true));
    var adapter = new ApplyDryRun();
    var valid = ApplyDryRun.invocation(exe, temp, config, "sandbox", "p-5160a");
    var args = new java.util.ArrayList<>(valid.arguments());
    args.remove(3);
    assertTrue(adapter.run(new Invocation(exe, temp, args)).summary().contains("Invalid"));
    args = new java.util.ArrayList<>(valid.arguments());
    args.set(3, "--by");
    assertTrue(adapter.run(new Invocation(exe, temp, args)).summary().contains("Invalid"));
    assertThrows(
        IllegalArgumentException.class,
        () -> ApplyDryRun.invocation(exe, temp, config, "sandbox", "p-XYZ"));
    assertTrue(
        adapter
            .run(ApplyDryRun.invocation(temp.resolve("missing"), temp, config, "sandbox", "p-1"))
            .summary()
            .contains("executable"));
    var result = new AtomicReference<CommandReport>();
    SwingUtilities.invokeAndWait(() -> result.set(adapter.run(valid)));
    assertTrue(result.get().summary().contains("event dispatch thread"));
    assertFalse(Files.exists(marker));
  }
}
