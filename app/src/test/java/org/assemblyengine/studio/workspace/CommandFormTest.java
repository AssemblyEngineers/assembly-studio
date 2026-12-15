package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.artifacts.ReceiptInspection;
import org.assemblyengine.studio.artifacts.ReceiptInspection.RecordedStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CommandFormTest {
  private static final String APPLY = "r-000000000002";
  private static final String OLDER_RECEIPT = "r-000000000001";

  @TempDir Path site;

  @Test
  void aMissingPlanCannotFallBackToTheNewestWhileItsFormOpens() {
    var defaults = CommandFixture.recorded(site, Map.of());
    var requested = defaults.plans().ids().getLast();
    for (var form :
        List.of(CommandForm.RENDER, CommandForm.APPLY, CommandForm.DRY_RUN, CommandForm.NOTE)) {
      assertEquals(requested, form.select(requested, defaults).plans().preferred());
      assertNotNull(form.refusal("missing", defaults));
      assertThrows(IllegalArgumentException.class, () -> form.select("missing", defaults));
    }
  }

  @Test
  void thePresenceOfAnEligibleApplyCannotRedirectACheckOrRollback() {
    var available =
        CommandFixture.recorded(site)
            .receiptStatuses(
                Map.of(
                    APPLY,
                    new RecordedStatus("apply", "done"),
                    OLDER_RECEIPT,
                    new RecordedStatus("rollback", "done")))
            .build();
    for (var form : List.of(CommandForm.ROLLBACK, CommandForm.CHECK)) {
      assertNull(form.refusal(null, available));
      assertEquals(APPLY, form.select(APPLY, available).receipts().all().preferred());
      assertThrows(IllegalArgumentException.class, () -> form.select("missing", available));
      assertThrows(IllegalArgumentException.class, () -> form.select(OLDER_RECEIPT, available));
    }
    assertEquals(
        ReceiptEligibility.CHECK_ROLLBACK, CommandForm.CHECK.refusal(OLDER_RECEIPT, available));
  }

  @Test
  void checkCanUseAnApplyReceiptThatCannotBeRolledBack() {
    var available =
        CommandFixture.recorded(site)
            .receiptStatuses(Map.of(OLDER_RECEIPT, new RecordedStatus("apply", "done")))
            .build();
    assertNotNull(CommandForm.ROLLBACK.refusal(OLDER_RECEIPT, available));
    assertEquals(
        OLDER_RECEIPT,
        CommandForm.CHECK.select(OLDER_RECEIPT, available).receipts().all().preferred());
  }

  @Test
  void checkUsesFreshPreparedAndFailedStatesEvenWhenThePickerSawDone() throws Exception {
    var fixture =
        Path.of("src/test/resources/contracts/receipt-store/prepared/receipts")
            .resolve(OLDER_RECEIPT);
    var directory = Files.createDirectories(site.resolve("receipts").resolve(OLDER_RECEIPT));
    Files.copy(fixture.resolve("request.json"), directory.resolve("request.json"));
    var prepared = Files.readString(fixture.resolve("receipt.json"));
    var available =
        CommandFixture.recorded(site)
            .receiptStatuses(Map.of(OLDER_RECEIPT, new RecordedStatus("apply", "done")))
            .build();
    var target = new CommandTarget(site, OLDER_RECEIPT, null);
    var refusals =
        Map.of(
            "prepared",
            ReceiptEligibility.CHECK_PREPARED,
            "failed",
            ReceiptEligibility.CHECK_FAILED);
    for (var entry : refusals.entrySet()) {
      Files.writeString(
          directory.resolve("receipt.json"),
          prepared.replace("\"state\":\"prepared\"", "\"state\":\"" + entry.getKey() + "\""));
      assertEquals(
          new RecordedStatus("apply", entry.getKey()),
          ReceiptInspection.recordedStatus(site, OLDER_RECEIPT));
      var selection = CommandForm.CHECK.readTarget(target, available);
      assertNull(selection.target());
      assertEquals(entry.getValue(), selection.refusal());
      assertEquals(entry.getValue(), CommandForm.CHECK.recheck(target));
    }
  }

  @Test
  void anExplicitReceiptCannotBeSelectedInAnotherSite() {
    var available = CommandFixture.recorded(site, Map.of());
    var target = new CommandTarget(site.resolve("other"), APPLY, null);
    var read = CommandForm.CHECK.readTarget(target, available);
    assertEquals("This receipt belongs to another site.", read.refusal());
  }

  @Test
  void aMissingSnapshotOrBlockListStopsAutomaticPlanReuse() throws java.io.IOException {
    var settings = new PlanGenerationPanel.Settings("snapshot", "registry", "100");
    assertFalse(settings.matches(CommandDefaults.load(site, null, null, null, null, null)));
  }
}
