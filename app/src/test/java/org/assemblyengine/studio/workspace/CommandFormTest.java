package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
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
            .kinds(Map.of(APPLY, "apply", OLDER_RECEIPT, "rollback"))
            .build();
    for (var form : List.of(CommandForm.ROLLBACK, CommandForm.CHECK)) {
      assertNull(form.refusal(null, available));
      assertEquals(APPLY, form.select(APPLY, available).receipts().all().preferred());
      assertThrows(IllegalArgumentException.class, () -> form.select("missing", available));
      assertThrows(IllegalArgumentException.class, () -> form.select(OLDER_RECEIPT, available));
    }
    assertEquals(
        CommandDefaults.NOT_CHECKABLE, CommandForm.CHECK.refusal(OLDER_RECEIPT, available));
  }

  @Test
  void checkCanUseAnApplyReceiptThatCannotBeRolledBack() {
    var available = CommandFixture.recorded(site).kinds(Map.of(OLDER_RECEIPT, "apply")).build();
    assertNotNull(CommandForm.ROLLBACK.refusal(OLDER_RECEIPT, available));
    assertEquals(
        OLDER_RECEIPT,
        CommandForm.CHECK.select(OLDER_RECEIPT, available).receipts().all().preferred());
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
