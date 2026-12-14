package org.assemblyengine.studio.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FetchSnapshotTest {
  @TempDir Path temp;

  private String fixture() throws Exception {
    try (var in = getClass().getResourceAsStream("/cli/fetch-snapshot/snapshot-json.jsonl")) {
      assertNotNull(in);
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  @Test
  void pinnedStreamAndAdverseEvents() throws Exception {
    String stream = fixture();
    assertInstanceOf(
        FetchSnapshotEvents.Stored.class, FetchSnapshotEvents.parse(stream, 0, "main"));
    for (String bad :
        List.of(
            stream.replace("main", "other"),
            stream.replace(".ae/snapshots/", "../"),
            stream.replace("fetch snapshot", "fetch registry"),
            stream + "{}\n",
            stream.stripTrailing()))
      assertInstanceOf(
          FetchSnapshotEvents.Invalid.class, FetchSnapshotEvents.parse(bad, 0, "main"));
    assertInstanceOf(
        FetchSnapshotEvents.Invalid.class, FetchSnapshotEvents.parse(stream, 1, "main"));
    String start = "{\"command\":\"fetch snapshot\",\"event\":\"started\",\"server\":\"main\"}\n";
    String refusal =
        start
            + "{\"event\":\"refused\",\"findings\":[{\"code\":\"AE6001\",\"cause\":\"fault\",\"message\":\"refused\"}]}\n";
    assertInstanceOf(
        FetchSnapshotEvents.Refused.class, FetchSnapshotEvents.parse(refusal, 1, "main"));
    assertInstanceOf(
        FetchSnapshotEvents.Invalid.class, FetchSnapshotEvents.parse(refusal, 0, "main"));
    String fault =
        start
            + "{\"event\":\"failed\",\"fault\":{\"kind\":\"io\",\"message\":\"error\",\"path\":\"config\"}}\n";
    assertInstanceOf(
        FetchSnapshotEvents.Failure.class, FetchSnapshotEvents.parse(fault, 4, "main"));
    assertInstanceOf(
        FetchSnapshotEvents.Invalid.class, FetchSnapshotEvents.parse(fault, 3, "main"));
  }

  @Test
  void progressBetweenStartAndTerminalEvent() throws Exception {
    String stream = fixture();
    int split = stream.indexOf('\n') + 1;
    String started = stream.substring(0, split);
    String terminal = stream.substring(split);
    String progress =
        "{\"done\":1,\"event\":\"progress\",\"total\":4}\n{\"done\":4,\"event\":\"progress\"}\n";
    assertInstanceOf(
        FetchSnapshotEvents.Stored.class,
        FetchSnapshotEvents.parse(started + progress + terminal, 0, "main"));
    for (String bad :
        List.of(
            "{\"done\":5,\"event\":\"progress\",\"total\":4}\n",
            "{\"done\":-1,\"event\":\"progress\"}\n",
            "{\"event\":\"progress\"}\n",
            "{\"done\":1,\"event\":\"progress\",\"extra\":1}\n",
            "{\"done\":1,\"event\":\"warning\"}\n"))
      assertInstanceOf(
          FetchSnapshotEvents.Invalid.class,
          FetchSnapshotEvents.parse(started + bad + terminal, 0, "main"),
          bad);
    assertInstanceOf(
        FetchSnapshotEvents.Invalid.class,
        FetchSnapshotEvents.parse(started + terminal + progress, 0, "main"));
  }

  @Test
  void runsFixedArgumentsFromSiteWithSpaces() throws Exception {
    Path site = Files.createDirectory(temp.resolve("site with spaces")).toRealPath();
    Path executable = temp.resolve("fake executable"), config = temp.resolve("config with spaces");
    String output = fixture();
    Files.writeString(
        executable,
        "#!/bin/sh\n[ \"$#\" = 17 ] && [ \"$PWD\" = '"
            + site
            + "' ] && [ \"$4\" = --count-z ] && [ \"$5\" = 4 ] && [ \"${10}\" = --cx ] && [ \"${11}\" = -1 ] && [ \"${12}\" = --dimension ] && [ \"${13}\" = minecraft:overworld ] && [ \"${17}\" = '"
            + config
            + "' ] || exit 9\nprintf '%s' '"
            + output
            + "'\nprintf warning >&2\n");
    assertTrue(executable.toFile().setExecutable(true));
    var report =
        new FetchSnapshot()
            .run(
                FetchSnapshot.invocation(
                    executable, site, config, "main", "minecraft:overworld", -1, 0, 3, 4));
    assertTrue(report.summary().contains("World snapshot saved"), report.summary());
    assertEquals(output, report.stdout());
    assertEquals("warning", report.stderr());
  }

  @Test
  void rejectsForgedArgumentsAndEdtBeforeLaunch() throws Exception {
    Path executable = temp.resolve("fake"),
        marker = temp.resolve("marker"),
        config = temp.resolve("config");
    Files.writeString(executable, "#!/bin/sh\ntouch '" + marker + "'\n");
    assertTrue(executable.toFile().setExecutable(true));
    var fetch = new FetchSnapshot();
    var valid =
        FetchSnapshot.invocation(
            executable, temp, config, "main", "minecraft:overworld", 0, 0, 1, 1);
    var forged = new java.util.ArrayList<>(valid.arguments());
    forged.set(10, "2147483648");
    assertTrue(fetch.run(new Invocation(executable, temp, forged)).summary().contains("Invalid"));
    assertTrue(
        fetch
            .run(
                FetchSnapshot.invocation(
                    temp.resolve("missing"), temp, config, "main", "x", 0, 0, 1, 1))
            .summary()
            .contains("executable"));
    var result = new AtomicReference<CommandReport>();
    SwingUtilities.invokeAndWait(() -> result.set(fetch.run(valid)));
    assertTrue(result.get().summary().contains("event dispatch thread"));
    assertFalse(Files.exists(marker));
  }
}
