package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.List;
import org.assemblyengine.studio.artifacts.PlanDesignInputs;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.workspace.command.CommandFlow;
import org.assemblyengine.studio.workspace.command.CommandTestHooks;
import org.assemblyengine.studio.workspace.command.PlanDesignMatch;
import org.assemblyengine.studio.workspace.plan.PlanFreshness;
import org.assemblyengine.studio.workspace.plan.PlanTestHooks;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// A later file date can outlast the edit that caused it. Read the same files and confirmation a
/// reopened workspace would use.
class OlderPlanDesignTest {
  private static final String OLDER = "p-0384289e78dc43de";
  private static final String NEWEST = "p-2946c3aafc6437e4";
  private static final String MODEL =
      "4ad9871261c853a9472950b22b45a3afd937f85db107731d996d1f2c6457d70e";
  private static final String DESIGN = "cells platform {\n  block = \"minecraft:stone\"\n}\n";
  @TempDir Path site;

  private void plan(String id, String model, Instant modified) throws Exception {
    PlanConfirmationTest.writeManifest(site, id, "a".repeat(64), model, null, modified);
  }

  private PlanFreshness freshness(List<Path> designs, SiteState.Planned confirmed)
      throws Exception {
    var artifacts = SiteArtifacts.read(site);
    var facts = CommandTestHooks.readFacts(site, designs, artifacts, confirmed);
    return new PlanFreshness(facts, artifacts, confirmed, CommandFlow.Inputs.UNKNOWN);
  }

  @Test
  void anEditUndoneAndSavedIsNotADesignChangeAfterARestart() throws Exception {
    var file = site.resolve("platform.ae");
    var designs = List.of(Path.of("platform.ae"));
    Files.writeString(file, DESIGN);
    Files.setLastModifiedTime(file, FileTime.from(Instant.parse("2026-12-10T20:30:00Z")));
    plan(OLDER, MODEL, Instant.parse("2026-12-10T20:33:00Z"));
    plan(NEWEST, MODEL, Instant.parse("2026-12-10T20:36:00Z"));
    // Create plan made the newest plan from the design as saved.
    var confirmed =
        new SiteState.Planned(
            NEWEST,
            CommandTestHooks.designFingerprint(site, designs),
            Instant.parse("2026-12-10T20:36:00Z").toEpochMilli());
    assertEquals(PlanDesignMatch.SAME_MODEL, freshness(designs, confirmed).facts().design(OLDER));

    // Without a matching confirmation, only the older plan's date gives evidence of the edit.
    Files.writeString(file, DESIGN + "\n");
    Files.setLastModifiedTime(file, FileTime.from(Instant.parse("2026-12-10T20:38:00Z")));
    assertEquals(PlanDesignMatch.NEWER_FILES, freshness(designs, confirmed).facts().design(OLDER));

    // Undo and save: the file is newer than either plan, and holds the design they were made from.
    Files.writeString(file, DESIGN);
    Files.setLastModifiedTime(file, FileTime.from(Instant.parse("2026-12-10T20:39:00Z")));
    // A restart reads the plans and the design again, and the confirmation as the site's saved
    // state keeps it (SiteStateStoreTest round-trips it).
    assertEquals(PlanDesignMatch.SAME_MODEL, freshness(designs, confirmed).facts().design(OLDER));
  }

  @Test
  void anOlderPlanOfAnotherDesignSaysTheDesignChanged() throws Exception {
    var file = site.resolve("platform.ae");
    var designs = List.of(Path.of("platform.ae"));
    Files.writeString(file, DESIGN);
    Files.setLastModifiedTime(file, FileTime.from(Instant.parse("2026-12-10T20:30:00Z")));
    plan(OLDER, "c".repeat(64), Instant.parse("2026-12-10T20:33:00Z"));
    plan(NEWEST, MODEL, Instant.parse("2026-12-10T20:36:00Z"));
    var confirmed =
        new SiteState.Planned(
            NEWEST,
            CommandTestHooks.designFingerprint(site, designs),
            Instant.parse("2026-12-10T20:36:00Z").toEpochMilli());
    // The older plan's manifest is newer than the design file, and still of another design.
    var evidence = freshness(designs, confirmed);
    assertEquals(
        PlanDesignMatch.CHANGED.note(), PlanTestHooks.compare(evidence, OLDER, false).sentence());
  }

  @Test
  void anOlderPlanWithRestoredDependentBytesReportsOnlyTheNewerFile() throws Exception {
    var before = Instant.parse("2026-12-10T20:30:00Z");
    var older = before.plusSeconds(60);
    var newer = older.plusSeconds(60);
    var design = Path.of("platform.ae");
    Files.writeString(site.resolve(design), DESIGN);
    Files.setLastModifiedTime(site.resolve(design), FileTime.from(before));
    String dependency = "data/ground.json";
    var data = site.resolve(dependency);
    Files.createDirectories(data.getParent());
    Files.writeString(data, "{}");
    Files.setLastModifiedTime(data, FileTime.from(before));
    String snapshot = "a".repeat(64);
    PlanConfirmationTest.writeManifest(site, OLDER, snapshot, MODEL, dependency, older);
    PlanConfirmationTest.writeManifest(site, NEWEST, snapshot, MODEL, dependency, newer);
    var manifest = PlanDesignInputs.read(site, NEWEST);
    var designs = List.of(design);
    var confirmed =
        new SiteState.Planned(
            NEWEST,
            CommandTestHooks.designFingerprint(site, designs, manifest),
            newer.toEpochMilli(),
            snapshot,
            null,
            manifest.manifestFingerprint());

    Files.writeString(data, "{\"changed\":true}");
    Files.setLastModifiedTime(data, FileTime.from(before));
    var changed = freshness(designs, confirmed);
    assertEquals(PlanDesignMatch.CHANGED, changed.facts().design(NEWEST));
    assertEquals(
        PlanDesignMatch.CHANGED.note(), PlanTestHooks.compare(changed, NEWEST, false).sentence());

    Files.writeString(data, "{}");
    Files.setLastModifiedTime(data, FileTime.from(newer.plusSeconds(60)));

    var evidence = freshness(designs, confirmed);
    assertEquals(PlanDesignMatch.CONFIRMED, evidence.facts().design(NEWEST));
    assertEquals(PlanDesignMatch.NEWER_FILES, evidence.facts().design(OLDER));
    assertEquals(
        PlanTestHooks.designNote(evidence, OLDER, false),
        PlanTestHooks.compare(evidence, OLDER, false).sentence());
  }
}
