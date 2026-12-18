package org.assemblyengine.studio.workspace.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.settings.SiteState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Dates Studio recorded stay the same after a restart, when the run history they came from is gone
/// and a receipt's file has been written again by the roll back of its Apply.
class ArtifactDateTest {
  @TempDir Path site;

  private static final String PLAN = "p-4f764bf376c922f6";
  private static final String APPLIED = "r-000000000001";
  private static final String ROLLED_BACK = "r-000000000002";
  private static final Instant CONFIRMED = Instant.parse("2026-12-09T23:22:00Z");
  private static final Instant SEEN = Instant.parse("2026-12-09T23:23:00Z");
  // The roll back wrote the apply receipt again a minute later.
  private static final Instant REWRITTEN = Instant.parse("2026-12-09T23:24:00Z");

  @Test
  void recordedDatesComeBackAfterARestartInPlaceOfFileTimes() {
    var catalog =
        List.of(
            new SiteArtifacts.Receipt(APPLIED, PLAN, "apply", "rolled_back", "sandbox", REWRITTEN),
            new SiteArtifacts.Receipt(ROLLED_BACK, PLAN, "rollback", "done", "sandbox", REWRITTEN));
    var before =
        Map.of(
            PLAN, new ArtifactDate(CONFIRMED, "Confirmed"),
            APPLIED, new ArtifactDate(SEEN, "Seen by Studio"));
    request(APPLIED, "{\"plan\":\"" + PLAN + "\"}");
    var saved = ArtifactDate.remember(site, before, catalog, Map.of());
    var identity = ArtifactDate.identity(site, catalog.get(0));
    assertTrue(identity.startsWith(PLAN + " apply sandbox "), identity);
    assertFalse(identity.endsWith(" -"), "the request's digest is part of it: " + identity);
    assertEquals(
        Map.of(
            PLAN,
            new SiteState.Dated(CONFIRMED.toEpochMilli(), SiteState.DateSource.CONFIRMED, ""),
            APPLIED,
            new SiteState.Dated(SEEN.toEpochMilli(), SiteState.DateSource.SEEN, identity)),
        saved);

    // A new window has no run history of its own.
    var after =
        ArtifactDate.recorded(
            site, null, new LocalCommandRuns(), new MutationRuns(), catalog, saved);
    assertEquals(before.get(PLAN), after.get(PLAN));
    assertEquals(before.get(APPLIED), after.get(APPLIED));
    assertEquals(
        "Seen by Studio " + org.assemblyengine.studio.ui.Dates.format(SEEN),
        ArtifactDate.label(after, APPLIED, REWRITTEN));
    assertNull(after.get(ROLLED_BACK), "a receipt Studio never saw keeps its file's time");

    // A receipt number the engine gave again, to another plan, does not take the old date.
    var replaced =
        List.of(
            new SiteArtifacts.Receipt(
                APPLIED, "p-0000000000000000", "apply", "done", "sandbox", REWRITTEN));
    assertNull(
        ArtifactDate.recorded(
                site, null, new LocalCommandRuns(), new MutationRuns(), replaced, saved)
            .get(APPLIED));
    // Nor does one with the same plan and kind on another server, or with another request.
    for (var other :
        List.of(new SiteArtifacts.Receipt(APPLIED, PLAN, "apply", "done", "other", REWRITTEN))) {
      assertNull(
          ArtifactDate.recorded(
                  site, null, new LocalCommandRuns(), new MutationRuns(), List.of(other), saved)
              .get(APPLIED));
    }
    request(APPLIED, "{\"plan\":\"" + PLAN + "\",\"again\":true}");
    assertNull(
        ArtifactDate.recorded(
                site, null, new LocalCommandRuns(), new MutationRuns(), catalog, saved)
            .get(APPLIED));
  }

  @Test
  void whatThisWindowSawReplacesASavedDate() {
    var receipt = new SiteArtifacts.Receipt(APPLIED, PLAN, "apply", "done", "sandbox", REWRITTEN);
    var dates = new HashMap<String, ArtifactDate>();
    dates.put(APPLIED, new ArtifactDate(SEEN, "Seen by Studio"));
    var later = SEEN.plusSeconds(3600);
    ArtifactDate.seen(
        dates,
        Map.of(APPLIED, receipt),
        later,
        Set.of(APPLIED),
        List.of(new ArtifactDate.Observed(APPLIED, PLAN, "apply", "sandbox")));
    assertEquals(new ArtifactDate(later, "Seen by Studio"), dates.get(APPLIED));
  }

  @Test
  void savedReceiptDatesOutliveAListThatReadsEmptyForAMoment() {
    var saved =
        Map.of(
            APPLIED,
            new SiteState.Dated(
                SEEN.toEpochMilli(), SiteState.DateSource.SEEN, "x apply sandbox -"));
    assertEquals(saved, ArtifactDate.remember(site, Map.of(), List.of(), saved));
  }

  private void request(String id, String text) {
    try {
      var folder = Files.createDirectories(site.resolve("receipts").resolve(id));
      Files.writeString(folder.resolve("request.json"), text);
    } catch (java.io.IOException e) {
      throw new java.io.UncheckedIOException(e);
    }
  }
}
