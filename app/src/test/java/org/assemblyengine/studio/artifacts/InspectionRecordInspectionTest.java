package org.assemblyengine.studio.artifacts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class InspectionRecordInspectionTest {
  private static final String ID = "p-5160af9d302b9546";
  private static final String SNAPSHOT =
      "sha256:bda553f67f242b910b86c6b2b82363ecbf609b26942769601719cf945125a3a7";
  @TempDir Path site;

  private Path fixture() throws Exception {
    Path record = site.resolve(".ae/reviews/" + ID + ".json");
    Path image = site.resolve(".ae/plans/" + ID + "/renders/iso.change.png");
    Files.createDirectories(record.getParent());
    Files.createDirectories(image.getParent());
    try (var input = getClass().getResourceAsStream("/inspection-record/record.json")) {
      Files.copy(input, record);
    }
    try (var input = getClass().getResourceAsStream("/inspection-record/iso.change.png")) {
      Files.copy(input, image);
    }
    return record;
  }

  private InspectionRecordInspection.Result inspect() {
    return InspectionRecordInspection.inspect(site, ID, SNAPSHOT);
  }

  @Test
  void pinnedFixtureReadsAndDetectsChangedOrMissingImage() throws Exception {
    fixture();
    var valid = inspect();
    assertEquals(InspectionRecordInspection.Status.UNVERIFIED, valid.status());
    assertEquals("site-lead", valid.record().by());
    assertEquals(1, valid.record().renders().size());
    var image = site.resolve(valid.record().renders().getFirst().file());
    Files.writeString(image, "changed");
    assertEquals(InspectionRecordInspection.Status.PARTIAL, inspect().status());
    Files.delete(image);
    assertEquals(InspectionRecordInspection.Status.PARTIAL, inspect().status());
  }

  @Test
  void rejectsWrongSnapshotPlanPathAndNoncanonicalBytes() throws Exception {
    Path file = fixture();
    String original = Files.readString(file);
    assertEquals(
        InspectionRecordInspection.Status.MALFORMED,
        InspectionRecordInspection.inspect(site, ID, "sha256:" + "0".repeat(64)).status());
    Files.writeString(file, original.replace(ID, "p-0000000000000000"));
    assertEquals(InspectionRecordInspection.Status.MALFORMED, inspect().status());
    Files.writeString(file, original.replace("iso.change.png", "../change.png"));
    assertEquals(InspectionRecordInspection.Status.MALFORMED, inspect().status());
    Files.writeString(file, original + "\n");
    assertEquals(InspectionRecordInspection.Status.MALFORMED, inspect().status());
  }

  @Test
  void rejectsSymlinksAndOversizedRecordAndReportsAbsence() throws Exception {
    assertEquals(InspectionRecordInspection.Status.ABSENT, inspect().status());
    Path file = fixture();
    Files.writeString(file, "x".repeat(1_048_577));
    assertEquals(InspectionRecordInspection.Status.REFUSED, inspect().status());
    Files.delete(file);
    Files.createSymbolicLink(file, site.resolve("elsewhere"));
    assertEquals(InspectionRecordInspection.Status.REFUSED, inspect().status());
  }

  @Test
  void rejectsDuplicateAndUnorderedRendersAndNonregularRecord() throws Exception {
    Path file = fixture();
    String original = Files.readString(file);
    String entry =
        original.substring(original.indexOf("{\"file\""), original.indexOf("}],\"snapshot\"") + 1);
    Files.writeString(file, original.replace(entry, entry + "," + entry));
    assertEquals(InspectionRecordInspection.Status.MALFORMED, inspect().status());
    Path image = site.resolve(".ae/plans/" + ID + "/renders/iso.change.png");
    Files.copy(image, image.resolveSibling("top.change.png"));
    Files.writeString(
        file,
        original.replace(entry, entry.replace("iso.change.png", "top.change.png") + "," + entry));
    assertEquals(InspectionRecordInspection.Status.MALFORMED, inspect().status());
    Files.delete(file);
    Files.createDirectory(file);
    assertEquals(InspectionRecordInspection.Status.UNREADABLE, inspect().status());
  }

  @Test
  void rejectsInvalidMembersAndNonregularRender() throws Exception {
    Path file = fixture();
    String original = Files.readString(file);
    Files.writeString(file, original.replace("\"by\":\"site-lead\",", ""));
    assertEquals(InspectionRecordInspection.Status.MALFORMED, inspect().status());
    Files.writeString(file, original.replace("\"by\":\"site-lead\"", "\"by\":\"INVALID\""));
    assertEquals(InspectionRecordInspection.Status.MALFORMED, inspect().status());
    Files.writeString(file, original.replace("5839f359", "invalid!"));
    assertEquals(InspectionRecordInspection.Status.MALFORMED, inspect().status());
    Files.writeString(file, original.replace("\"by\":", "\"additional\":1,\"by\":"));
    assertEquals(InspectionRecordInspection.Status.UNSUPPORTED, inspect().status());
    Files.writeString(file, original);
    Path image = site.resolve(".ae/plans/" + ID + "/renders/iso.change.png");
    Files.delete(image);
    Files.createDirectory(image);
    assertEquals(InspectionRecordInspection.Status.UNREADABLE, inspect().status());
  }

  @Test
  void interruptionStopsInspectionWithoutClearingFlag() throws Exception {
    fixture();
    Thread.currentThread().interrupt();
    try {
      assertEquals(InspectionRecordInspection.Status.CANCELLED, inspect().status());
      assertTrue(Thread.currentThread().isInterrupted());
    } finally {
      Thread.interrupted();
    }
  }
}
