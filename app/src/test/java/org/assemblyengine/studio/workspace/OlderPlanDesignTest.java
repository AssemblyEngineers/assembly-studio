package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.List;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.settings.SiteState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// An older plan's render says the design changed only when the design saved now is not the one it
/// was made from. A design file edited, undone and saved is newer on disk but holds the same
/// design, and after a restart, with everything read again from the site's files, it is still the
/// same.
class OlderPlanDesignTest {
  private static final String OLDER = "p-0384289e78dc43de";
  private static final String NEWEST = "p-2946c3aafc6437e4";
  private static final String MODEL =
      "4ad9871261c853a9472950b22b45a3afd937f85db107731d996d1f2c6457d70e";
  private static final String DESIGN = "cells platform {\n  block = \"minecraft:stone\"\n}\n";
  @TempDir Path site;

  private void plan(String id, String model, Instant modified) throws Exception {
    var directory = Files.createDirectories(site.resolve(".ae/plans/" + id));
    var manifest = directory.resolve("manifest.json");
    Files.writeString(
        manifest,
        "{\"blocking\":false,\"dimension\":\"minecraft:overworld\",\"model\":\"sha256:"
            + model
            + "\",\"plan_id\":\""
            + id
            + "\"}");
    Files.setLastModifiedTime(manifest, FileTime.from(modified));
  }

  /// What the render notice decides for the older plan, read from the files as a restarted Studio
  /// reads them.
  private boolean olderSaysChanged(List<Path> designs, SiteState.Planned confirmed)
      throws Exception {
    var artifacts = SiteArtifacts.read(site);
    var facts = CommandFlowFacts.read(site, designs, artifacts, confirmed);
    return CommandFlow.olderPlanDesignChanged(
        artifacts.plans(),
        OLDER,
        facts.newestPlan(),
        CommandFlow.designCurrent(facts, false),
        facts.designTime());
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
            DesignFingerprint.read(site, designs),
            Instant.parse("2026-12-10T20:36:00Z").toEpochMilli());
    assertFalse(olderSaysChanged(designs, confirmed));

    // Edit and save: the design differs from both plans.
    Files.writeString(file, DESIGN + "\n");
    Files.setLastModifiedTime(file, FileTime.from(Instant.parse("2026-12-10T20:38:00Z")));
    assertTrue(olderSaysChanged(designs, confirmed));

    // Undo and save: the file is newer than either plan, and holds the design they were made from.
    Files.writeString(file, DESIGN);
    Files.setLastModifiedTime(file, FileTime.from(Instant.parse("2026-12-10T20:39:00Z")));
    // A restart reads the plans and the design again, and the confirmation as the site's saved
    // state keeps it (SiteStateStoreTest round-trips it).
    assertFalse(olderSaysChanged(designs, confirmed));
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
            DesignFingerprint.read(site, designs),
            Instant.parse("2026-12-10T20:36:00Z").toEpochMilli());
    // The older plan's manifest is newer than the design file, and still of another design.
    assertTrue(olderSaysChanged(designs, confirmed));
  }
}
