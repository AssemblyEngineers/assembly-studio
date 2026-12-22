package org.assemblyengine.studio.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CheckEvidenceTest {
  @TempDir Path temp;
  private static final String RECEIPT = "r-000000000001";
  private static final String START =
      "{\"command\":\"check\",\"event\":\"started\",\"receipt_id\":\"r-000000000001\",\"snapshot\":\"abc\"}";
  private static final String BASE = "\"event\":\"finished\",\"receipt_id\":\"r-000000000001\",";
  private static final String PLAN = "\"plan_id\":\"p-1234567890abcdef\",";

  @Test
  void runsFixedArgumentsFromSiteWithSpacesAndReportsEachVerdict() throws Exception {
    Path site = Files.createDirectory(temp.resolve("site with spaces")).toRealPath();
    Path executable = temp.resolve("fake executable");
    for (String[] example :
        new String[][] {
          {
            "{" + BASE + PLAN + "\"verdict\":\"landed\",\"not_checked\":[]}",
            "Applied change matches world snapshot:"
          },
          {
            "{"
                + BASE
                + PLAN
                + "\"verdict\":\"landed\",\"not_checked\":[],\"cells_claimed\":2,\"cells_judged\":1}",
            "The world snapshot matches the checked cells of applied change "
                + RECEIPT
                + ", plan p-1234567890abcdef (cells checked: 1, cells set aside by later claims: 2)."
          },
          {
            "{" + BASE + PLAN + "\"verdict\":\"differs\",\"cells_differing\":1}",
            "World snapshot differs from applied change:"
          },
          {
            "{"
                + BASE
                + "\"verdict\":\"not_checked\",\"findings\":[{\"code\":\"AE6010\",\"cause\":\"early_snapshot\",\"message\":\"Too early\"}]}",
            "Applied change could not be checked:"
          }
        }) {
      Files.writeString(
          executable,
          "#!/bin/sh\n[ \"$#\" = 5 ] && [ \"$1\" = --json ] && [ \"$2\" = check ] && [ \"$3\" = r-000000000001 ] && [ \"$4\" = --snapshot ] && [ \"$5\" = sha256:abc ] && [ \"$PWD\" = '"
              + site
              + "' ] || exit 9\nprintf '%s\\n' '"
              + START
              + "' '"
              + example[0]
              + "'\nprintf warning >&2\n");
      assertTrue(executable.toFile().setExecutable(true));
      var report =
          new CheckEvidence()
              .run(CheckEvidence.invocation(executable, site, RECEIPT, "sha256:abc"));
      assertTrue(report.summary().contains(example[1]), report.summary());
      assertEquals("warning", report.stderr());
      assertTrue(report.stdout().contains(example[0]));
    }
  }

  @Test
  void rejectsForgedCommandsPathsAndEdtWithoutStarting() throws Exception {
    Path marker = temp.resolve("marker");
    Path executable = temp.resolve("fake");
    Files.writeString(executable, "#!/bin/sh\ntouch '" + marker + "'\n");
    assertTrue(executable.toFile().setExecutable(true));
    var check = new CheckEvidence();
    assertTrue(
        check
            .run(
                new Invocation(
                    executable, temp, List.of("--json", "check", RECEIPT, "--wrong", "abc")))
            .summary()
            .contains("Invalid"));
    assertTrue(
        check
            .run(
                new Invocation(
                    executable, temp, List.of("--json", "check", "bad", "--snapshot", "abc")))
            .summary()
            .contains("Invalid"));
    assertTrue(
        check
            .run(
                new Invocation(
                    executable, temp, List.of("--json", "check", RECEIPT, "--snapshot", "ABC")))
            .summary()
            .contains("Invalid"));
    assertTrue(
        check
            .run(CheckEvidence.invocation(temp.resolve("missing"), temp, RECEIPT, "abc"))
            .summary()
            .contains("executable"));
    assertTrue(
        check
            .run(CheckEvidence.invocation(executable, temp.resolve("missing"), RECEIPT, "abc"))
            .summary()
            .contains("working directory"));
    Path nonexec = temp.resolve("nonexec");
    Files.writeString(nonexec, "not executable");
    assertTrue(nonexec.toFile().setExecutable(false));
    assertTrue(
        check
            .run(CheckEvidence.invocation(nonexec, temp, RECEIPT, "abc"))
            .summary()
            .contains("executable"));
    var result = new AtomicReference<CommandReport>();
    SwingUtilities.invokeAndWait(
        () -> result.set(check.run(CheckEvidence.invocation(executable, temp, RECEIPT, "abc"))));
    assertTrue(result.get().summary().contains("event dispatch thread"));
    assertFalse(Files.exists(marker));
  }

  @Test
  void usageFailureRetainsStderrAndIsNotAResult() throws Exception {
    Path executable = temp.resolve("usage");
    Files.writeString(executable, "#!/bin/sh\nprintf 'AE1003 usage' >&2\nexit 2\n");
    assertTrue(executable.toFile().setExecutable(true));
    var report =
        new CheckEvidence().run(CheckEvidence.invocation(executable, temp, RECEIPT, "abc"));
    // It printed no events, so it stopped before it began rather than printing something
    // unreadable.
    assertEquals(CommandSupport.STOPPED, report.headline());
    assertTrue(report.summary().contains("Exit code 2."));
    assertEquals("AE1003 usage", report.stderr());
  }
}
