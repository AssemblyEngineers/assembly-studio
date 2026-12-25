package org.assemblyengine.studio.workspace.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HashMap;
import java.util.HexFormat;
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
    var request = request(APPLIED, "{\"plan\":\"" + PLAN + "\"}");
    var catalog =
        List.of(
            receipt("rolled_back", "sandbox", request),
            new SiteArtifacts.Receipt(ROLLED_BACK, PLAN, "rollback", "done", "sandbox", REWRITTEN));
    var before =
        Map.of(
            PLAN, new ArtifactDate(CONFIRMED, "Confirmed"),
            APPLIED, new ArtifactDate(SEEN, "Seen by Studio"));
    var saved = ArtifactDate.remember(site, before, catalog, Map.of());
    var identity = ArtifactDate.identity(site, catalog.get(0));
    assertTrue(identity.startsWith(PLAN + " apply sandbox "), identity);
    // The digest of the request's bytes, as dates saved before the receipt was asked for it.
    assertTrue(identity.endsWith(" " + request.substring(7, 23)), identity);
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
    var again = request(APPLIED, "{\"plan\":\"" + PLAN + "\",\"again\":true}");
    for (var other :
        List.of(receipt("done", "other", request), receipt("rolled_back", "sandbox", again))) {
      assertNull(
          ArtifactDate.recorded(
                  site, null, new LocalCommandRuns(), new MutationRuns(), List.of(other), saved)
              .get(APPLIED));
    }
  }

  private static SiteArtifacts.Receipt receipt(String state, String server, String request) {
    return new SiteArtifacts.Receipt(
        APPLIED, PLAN, "apply", state, server, REWRITTEN, null, null, null, request);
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

  /// Writes a record's request and returns its fingerprint, which its receipt states.
  private String request(String id, String text) {
    try {
      var folder = Files.createDirectories(site.resolve("receipts").resolve(id));
      var file = Files.writeString(folder.resolve("request.json"), text);
      var digest = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file));
      return "sha256:" + HexFormat.of().formatHex(digest);
    } catch (java.io.IOException e) {
      throw new java.io.UncheckedIOException(e);
    } catch (NoSuchAlgorithmException e) {
      throw new AssertionError(e);
    }
  }
}
