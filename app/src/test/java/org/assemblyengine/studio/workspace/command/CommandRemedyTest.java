package org.assemblyengine.studio.workspace.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.actions.Actions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CommandRemedyTest {
  @TempDir Path site;

  @Test
  void aRemedyIsNamedAsItsActionIsEverywhereElse() {
    for (var remedy :
        List.of(
            CommandRemedy.CREATE_PLAN,
            CommandRemedy.RENDER,
            CommandRemedy.APPLY,
            CommandRemedy.FETCH_WORLD)) {
      assertEquals(Actions.get(remedy.actionId()).name(), remedy.label());
    }
  }

  @Test
  void unresolvedRunTakesPrecedenceOverMissingInputs() {
    var remedy = CommandRemedy.forBlockedCommand("applyDryRun", null, true);
    assertEquals("server.recovery", remedy.actionId());
    assertEquals("Inspect records", remedy.label());
    assertEquals(
        CommandRemedy.REFRESH_SITE, CommandRemedy.forBlockedCommand("applyDryRun", null, false));
  }

  @Test
  void evidenceRemedyFollowsTheOrderOfPlanApplyAndFetch() throws IOException {
    var empty = CommandDefaults.load(site, null, null, null, null, null);
    assertEquals(
        CommandRemedy.CREATE_PLAN, CommandRemedy.forBlockedCommand("checkEvidence", empty, false));

    Files.createDirectories(site.resolve(".ae/plans/p-1234567890abcdef"));
    var planned = CommandDefaults.load(site, null, null, null, null, null);
    assertEquals(
        CommandRemedy.APPLY, CommandRemedy.forBlockedCommand("checkEvidence", planned, false));
    assertEquals(
        CommandRemedy.RENDER, CommandRemedy.forBlockedCommand("receiptNote", planned, false));
    assertNull(CommandRemedy.forBlockedCommand("renderAll", planned, false));

    var withReceipts = CommandFixture.recorded(site, Map.of());
    assertEquals(
        CommandRemedy.FETCH_WORLD,
        CommandRemedy.forBlockedCommand("checkEvidence", withReceipts, false));
  }
}
