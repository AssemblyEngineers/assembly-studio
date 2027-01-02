package org.assemblyengine.studio.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

class FormatRewriteTest {
  @Test
  void rejectsChangedArgumentsWithoutStartingProcess() {
    var changed =
        new Invocation(Path.of("/tmp/ae"), Path.of("/tmp"), List.of("--json", "fmt", "--check"));
    assertTrue(new FormatRewrite().run(changed).summary().contains("arguments must be exactly"));
  }

  @Test
  void reportsEventsAndAlwaysWarnsAboutPartialWrites() {
    String start = "{\"event\":\"started\",\"command\":\"fmt\",\"mode\":\"rewrite\"}\n";
    String finish = "{\"event\":\"finished\",\"files\":2,\"rewritten\":[\"one.ae\"]}\n";
    var success =
        FormatRewrite.report(
            new ProcessRunner.Completed(
                start + finish, "stderr", ProcessLifecycleFixtures.exited()));
    // Journey run 6: the result counted the files it rewrote and named none.
    assertTrue(
        success.summary().startsWith("Formatting finished: 2 files; rewrote one.ae."),
        success.summary());
    assertTrue(success.headline().startsWith("Formatting finished: 2 files; rewrote one.ae."));
    assertEquals(
        "Formatting finished: 5 files; rewrote a.ae, b.ae and 2 more files.",
        headline(
            "{\"event\":\"finished\",\"files\":5,\"rewritten\":[\"a.ae\",\"b.ae\",\"c.ae\",\"d.ae\"]}\n"));
    // A file the engine lists twice is named once.
    assertEquals(
        "Formatting finished: 2 files; rewrote one.ae.",
        headline("{\"event\":\"finished\",\"files\":2,\"rewritten\":[\"one.ae\",\"one.ae\"]}\n"));
    assertEquals(
        "Formatting finished: 1 file; none needed rewriting.",
        headline("{\"event\":\"finished\",\"files\":1,\"rewritten\":[]}\n"));
    assertTrue(success.summary().contains("partial writes"));
    assertEquals(start + finish, success.stdout());
    assertEquals("stderr", success.stderr());
    var mismatch =
        FormatRewrite.report(
            new ProcessRunner.Nonzero(1, start + finish, "", ProcessLifecycleFixtures.exited()));
    assertTrue(mismatch.summary().contains("The engine returned an unreadable result"));
    var startup =
        FormatRewrite.report(
            new ProcessRunner.StartupFailure(
                new IOException("missing"), ProcessLifecycleFixtures.notLaunched()));
    assertTrue(startup.summary().contains("Startup failure"));
    assertTrue(startup.summary().contains("partial writes"));
  }

  @Test
  void aFileErrorSaysSomeFilesMayHaveChanged() {
    var stream =
        "{\"event\":\"started\",\"command\":\"fmt\",\"mode\":\"rewrite\"}\n"
            + "{\"event\":\"failed\",\"fault\":{\"kind\":\"io\",\"message\":\"denied\","
            + "\"path\":\"data/kits/a.aekit\"}}\n";

    var report =
        FormatRewrite.report(
            new ProcessRunner.Nonzero(4, stream, "", ProcessLifecycleFixtures.exited()));

    assertEquals(
        "Formatting stopped at a design or kit file. Some files may have changed.",
        report.headline());
  }

  private static String headline(String finish) {
    return FormatRewrite.report(
            new ProcessRunner.Completed(
                "{\"event\":\"started\",\"command\":\"fmt\",\"mode\":\"rewrite\"}\n" + finish,
                "",
                ProcessLifecycleFixtures.exited()))
        .headline();
  }

  @Test
  void createsFixedRewriteInvocationBoundToTheEngine() {
    var engine = new Engine(Path.of("/tmp/engine with spaces/ae"));
    var site = Path.of("/tmp/site; $(do-not-run)");

    var invocation = FormatRewrite.invocation(engine, site);

    assertEquals(engine.executable(), invocation.executable());
    assertEquals(site, invocation.directory());
    assertEquals(List.of("--json", "fmt"), invocation.arguments());
    assertSame(engine, invocation.engine());
    var preview = FormatRewrite.preview(invocation);
    assertTrue(preview.contains("Executable: \"/tmp/engine with spaces/ae\""));
    assertTrue(preview.contains("Working directory: \"/tmp/site; $(do-not-run)\""));
    assertTrue(preview.contains("Environment: " + new TreeMap<>(engine.environment())));
  }
}
