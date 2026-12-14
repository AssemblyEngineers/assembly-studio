package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Dates;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The plan summary names the snapshot a plan was made from, and says when the site has moved on to
/// another one.
class PlanSnapshotLineTest {
  // The snapshot the fixture's plan records as `info.snapshot`.
  private static final String MADE_FROM =
      "bda553f67f242b910b86c6b2b82363ecbf609b26942769601719cf945125a3a7";
  private static final String FETCHED_LATER = "c".repeat(64);
  private static final String PLAN = "p-49bcd844612d72ac";
  // The block list the fixture's plan holds a copy of.
  private static final String LIST =
      "0fd2c7aea8b8fe911e218e2fc73dfbda98a8421aa3bb9d315ae9e4d4804c40e0";
  private static final String PLAN_AGAIN = " Create a new plan to compare the design with it.";
  @TempDir Path temporary;

  /// One fetch writes the whole site and its tiles in the same minute. A plan made from a tile
  /// while the site uses the whole site was said to be from an older snapshot, with the same time
  /// given for both, which told the builder nothing. The line says what each one is instead.
  @Test
  void twoSnapshotsWithTheSameTimeAreToldApartByWhatTheyAre() {
    var fetched = Instant.now().minus(2, ChronoUnit.HOURS).truncatedTo(ChronoUnit.MINUTES);
    var tile = new StoredInputs.Stored(MADE_FROM, "snapshot", fetched, true);
    var whole = new StoredInputs.Stored(FETCHED_LATER, "manifest", fetched.plusMillis(250));
    var planned = new CommandFlow.Inputs(MADE_FROM, LIST);
    var used = new CommandFlow.Inputs(FETCHED_LATER, LIST);
    assertEquals(
        "World snapshot file modified "
            + Dates.format(fetched)
            + ". This plan was made from a snapshot of a tile, bda553f6. The site now uses one"
            + " of the whole site, cccccccc, with the same file time."
            + PLAN_AGAIN,
        SnapshotAge.planLine(planned, tile, used, whole));
    // Not older to the builder, whose dates show the same minute for both.
    assertEquals("Another world snapshot", SnapshotAge.pickerNote(planned, tile, used, whole));
    assertEquals("Other snapshot", SnapshotAge.rowNote(planned, tile, used, whole));
    assertEquals(
        "This plan was made from a different world snapshot than the site uses now.",
        SnapshotAge.outOfDate(planned, tile, used, whole));
    var otherList = new CommandFlow.Inputs(FETCHED_LATER, "d".repeat(64));
    assertTrue(
        SnapshotAge.planLine(planned, tile, otherList, whole)
            .endsWith(
                "with the same file time, and another block list. Create a new plan to compare"
                    + " the design with them."));
  }

  @Test
  void theLineSaysWhenTheSiteUsesAnotherSnapshotAndNewerOnlyWhenTheDatesShowIt() {
    var early = Instant.now().minus(2, ChronoUnit.HOURS);
    var late = early.plus(9, ChronoUnit.MINUTES);
    var made = new StoredInputs.Stored(MADE_FROM, "manifest", early);
    var later = new StoredInputs.Stored(FETCHED_LATER, "manifest", late);
    var planned = new CommandFlow.Inputs(MADE_FROM, LIST);
    var moved = new CommandFlow.Inputs(FETCHED_LATER, LIST);
    String plain = "World snapshot file modified " + Dates.format(early) + ".";

    assertEquals(plain, SnapshotAge.planLine(planned, made, planned, made));
    // No engine is checking the site, so nothing says which snapshot it uses.
    assertEquals(plain, SnapshotAge.planLine(planned, made, CommandFlow.Inputs.UNKNOWN, null));
    assertEquals(
        plain
            + " The site now uses a newer world snapshot, file modified "
            + Dates.format(late)
            + "."
            + PLAN_AGAIN,
        SnapshotAge.planLine(planned, made, moved, later));
    // A site set back to an earlier snapshot is not on a newer one.
    assertEquals(
        "World snapshot file modified "
            + Dates.format(late)
            + ". The site now uses another world snapshot, file modified "
            + Dates.format(early)
            + "."
            + PLAN_AGAIN,
        SnapshotAge.planLine(moved, later, planned, made));
    // Files that are gone give no dates, and the difference is still said.
    assertEquals(
        "The site now uses another world snapshot." + PLAN_AGAIN,
        SnapshotAge.planLine(planned, null, moved, null));
    // A block list alone puts a plan out of date too.
    var otherList = new CommandFlow.Inputs(MADE_FROM, "e".repeat(64));
    assertEquals(
        plain + " The site now uses another block list. Create a new plan to use it.",
        SnapshotAge.planLine(planned, made, otherList, made));
    assertEquals(
        plain
            + " The site now uses a newer world snapshot, file modified "
            + Dates.format(late)
            + ", and another block list. Create a new plan to compare the design with them.",
        SnapshotAge.planLine(
            planned, made, new CommandFlow.Inputs(FETCHED_LATER, "e".repeat(64)), later));
    assertEquals("", SnapshotAge.planLine(CommandFlow.Inputs.UNKNOWN, null, moved, later));

    // An older plan whose site has a newest plan made from what it uses now has nothing to create.
    assertEquals(
        plain
            + " The site now uses a newer world snapshot, file modified "
            + Dates.format(late)
            + ". The newest plan, p-12345678, was made from it.",
        SnapshotAge.planLine(planned, made, moved, later, "p-12345678"));
    assertEquals(
        plain
            + " The site now uses another block list. The newest plan, p-12345678, was made from it.",
        SnapshotAge.planLine(planned, made, otherList, made, "p-12345678"));

    // The sentence for a tooltip tells older from different and names the block list with it.
    assertEquals("", SnapshotAge.outOfDate(planned, made, planned, made));
    assertEquals(
        "This plan was made from an older world snapshot than the site uses now.",
        SnapshotAge.outOfDate(planned, made, moved, later));
    assertEquals(
        "This plan was made from a different world snapshot than the site uses now.",
        SnapshotAge.outOfDate(moved, later, planned, made));
    assertEquals(
        "This plan was made from a different block list than the site uses now.",
        SnapshotAge.outOfDate(planned, made, otherList, made));
    assertEquals(
        "This plan was made from an older world snapshot and a different block list than the site"
            + " uses now.",
        SnapshotAge.outOfDate(
            planned, made, new CommandFlow.Inputs(FETCHED_LATER, "e".repeat(64)), later));

    assertEquals("", SnapshotAge.pickerNote(planned, made, planned, made));
    assertEquals("", SnapshotAge.pickerNote(planned, made, CommandFlow.Inputs.UNKNOWN, null));
    assertEquals("Older world snapshot", SnapshotAge.pickerNote(planned, made, moved, later));
    assertEquals("Another world snapshot", SnapshotAge.pickerNote(moved, later, planned, made));
    assertEquals("Another block list", SnapshotAge.pickerNote(planned, made, otherList, made));

    assertEquals(MADE_FROM, SnapshotAge.digest("sha256:" + MADE_FROM));
    assertNull(SnapshotAge.digest("sha256:short"));
    assertNull(SnapshotAge.digest(null));
  }

  /// A plan is out of date when the design, the world snapshot or the block list it was made from
  /// is not the one in use, and Create plan is then the next step.
  @Test
  void aPlanIsCurrentOnlyWhileEveryInputIsTheOneInUse() {
    var stored = List.of(new StoredInputs.Stored(MADE_FROM, "manifest", Instant.now()));
    var planned = new CommandFlow.Inputs(MADE_FROM, LIST);
    var facts =
        new CommandFlow.Facts(
            stored, true, "p-49bcd844612d72ac", Instant.now(), Instant.MIN, false, true, planned);
    var apply = List.of(CommandFlow.RENDER, CommandFlow.APPLY);
    var plan = List.of(CommandFlow.PLAN);
    assertEquals(apply, CommandFlow.next(facts, planned, false, false, false, false, false));
    assertEquals(
        apply,
        CommandFlow.next(facts, CommandFlow.Inputs.UNKNOWN, false, false, false, false, false),
        "nothing is known of what the site uses, so nothing is called out of date");
    assertEquals(
        plan,
        CommandFlow.next(
            facts, new CommandFlow.Inputs(FETCHED_LATER, LIST), false, false, false, false, false));
    assertEquals(
        plan,
        CommandFlow.next(
            facts,
            new CommandFlow.Inputs(MADE_FROM, "e".repeat(64)),
            false,
            false,
            false,
            false,
            false));
    assertEquals(plan, CommandFlow.next(facts, planned, true, false, false, false, false));
    assertTrue(CommandFlow.designCurrent(facts, false));

    // Create plan says that nothing changed only when both sides are known. Otherwise it says
    // which side is not, and what would make it known.
    var unknown = CommandFlow.Inputs.UNKNOWN;
    assertEquals(
        "The design, world snapshot and block list have not changed since the last plan.",
        WorkspaceView.planCurrentReason(planned, planned, true));
    for (var used : List.of(unknown, new CommandFlow.Inputs(MADE_FROM, null))) {
      String open = WorkspaceView.planCurrentReason(planned, used, true);
      assertTrue(open.startsWith("The design has not changed since the last plan. Studio does"));
      assertTrue(
          open.endsWith("Use Change world snapshot… and Change block list… to choose them."), open);
      assertTrue(
          WorkspaceView.planCurrentReason(planned, used, false)
              .endsWith("Trust this site so the engine can say."));
    }
    // A plan that does not record what it was made from cannot be shown to be current, so with
    // the site's side known Create plan is allowed: a new plan records them.
    assertNull(WorkspaceView.planCurrentReason(unknown, planned, true));
    assertNull(
        WorkspaceView.planCurrentReason(new CommandFlow.Inputs(MADE_FROM, null), planned, true));
    assertFalse(CommandFlow.current(facts, false, new CommandFlow.Inputs(FETCHED_LATER, null)));
  }

  /// The catalog reads what a plan's manifest records, and a later Create plan that returned the
  /// same plan is the later word on what it was made from.
  @Test
  void whatAPlanWasMadeFromComesFromItsManifestOrTheLastCreatePlan() throws Exception {
    Path site = Path.of("src/test/resources/contracts/plan-directory/one-box");
    var plan =
        org.assemblyengine.studio.artifacts.SiteArtifacts.read(site).plans().stream()
            .filter(p -> p.id().equals(PLAN))
            .findFirst()
            .orElseThrow();
    assertEquals(MADE_FROM, plan.snapshot());
    assertEquals(LIST, plan.registry());
    assertEquals(
        new CommandFlow.Inputs(MADE_FROM, LIST), CommandFlowFacts.lastMadeFrom(plan, null));
    var again =
        new org.assemblyengine.studio.settings.SiteState.Planned(
            PLAN, "f".repeat(64), plan.modified().toEpochMilli() + 1, FETCHED_LATER, null);
    assertEquals(
        new CommandFlow.Inputs(FETCHED_LATER, LIST), CommandFlowFacts.lastMadeFrom(plan, again));
    var other =
        new org.assemblyengine.studio.settings.SiteState.Planned(
            "p-0000000000000000", "f".repeat(64), 1, FETCHED_LATER, null);
    assertEquals(
        new CommandFlow.Inputs(MADE_FROM, LIST), CommandFlowFacts.lastMadeFrom(plan, other));
    assertEquals(CommandFlow.Inputs.UNKNOWN, CommandFlowFacts.lastMadeFrom(null, again));
    var facts =
        CommandFlowFacts.read(
            site,
            List.of(Path.of("site.ae"), Path.of("floor.ae")),
            org.assemblyengine.studio.artifacts.SiteArtifacts.read(site),
            null);
    assertEquals(new CommandFlow.Inputs(MADE_FROM, LIST), facts.planInputs());

    // A manifest written after the confirmation is the later word, and the confirmation is passed
    // over: a later run made the plan's files anew.
    var before =
        new org.assemblyengine.studio.settings.SiteState.Planned(
            PLAN, "f".repeat(64), plan.modified().toEpochMilli() - 1, FETCHED_LATER, null);
    assertNull(CommandFlowFacts.confirmation(plan, before));
    assertEquals(
        new CommandFlow.Inputs(MADE_FROM, LIST), CommandFlowFacts.lastMadeFrom(plan, before));
    var sameMoment =
        new org.assemblyengine.studio.settings.SiteState.Planned(
            PLAN, "f".repeat(64), plan.modified().toEpochMilli(), FETCHED_LATER, null);
    assertEquals(sameMoment, CommandFlowFacts.confirmation(plan, sameMoment));
    assertNull(CommandFlowFacts.confirmation(plan, other));
  }

  /// The summary names the snapshot the manifest records, as the Apply review does, and says the
  /// confirmation as a fact of its own. Only whether the site moved on goes by what was confirmed.
  @Test
  void theConfirmationIsSaidBesideTheManifestsSnapshotAndNeverInItsPlace() {
    var early = Instant.now().minus(2, ChronoUnit.HOURS);
    var late = early.plus(9, ChronoUnit.MINUTES);
    var when = late.plus(1, ChronoUnit.MINUTES);
    var recordedFile = new StoredInputs.Stored(MADE_FROM, "manifest", early);
    var laterFile = new StoredInputs.Stored(FETCHED_LATER, "manifest", late);
    var plan =
        new org.assemblyengine.studio.artifacts.SiteArtifacts.Plan(
            PLAN, early, false, true, MADE_FROM, LIST);
    var again =
        new org.assemblyengine.studio.settings.SiteState.Planned(
            PLAN, "f".repeat(64), when.toEpochMilli(), FETCHED_LATER, LIST);
    var moved = new CommandFlow.Inputs(FETCHED_LATER, LIST);
    String confirmed =
        "Confirmed "
            + Dates.format(when)
            + ": Create plan gave this same plan for the world snapshot the site uses now.";

    assertEquals(confirmed, SnapshotAge.confirmation(plan, again, moved));
    var made = CommandFlowFacts.lastMadeFrom(plan, again);
    assertEquals(
        "World snapshot file modified " + Dates.format(early) + ". " + confirmed,
        SnapshotAge.planLine(recordedFile, confirmed, made, laterFile, moved, laterFile, null));
    // The recorded snapshot's file is gone: the confirmation still stands on its own.
    assertEquals(
        confirmed, SnapshotAge.planLine(null, confirmed, made, laterFile, moved, laterFile, null));

    // Nothing is said where it would explain nothing or would not be true.
    var planned = new CommandFlow.Inputs(MADE_FROM, LIST);
    assertEquals("", SnapshotAge.confirmation(plan, null, moved));
    assertEquals(
        "", SnapshotAge.confirmation(plan, again, planned), "confirmed for a snapshot not in use");
    assertEquals("", SnapshotAge.confirmation(plan, again, CommandFlow.Inputs.UNKNOWN));
    var same =
        new org.assemblyengine.studio.settings.SiteState.Planned(
            PLAN, "f".repeat(64), when.toEpochMilli(), MADE_FROM, LIST);
    assertEquals(
        "", SnapshotAge.confirmation(plan, same, planned), "the manifest already records it");
    var unnamed =
        new org.assemblyengine.studio.settings.SiteState.Planned(
            PLAN, "f".repeat(64), when.toEpochMilli());
    assertEquals("", SnapshotAge.confirmation(plan, unnamed, moved));
    var rewritten =
        new org.assemblyengine.studio.artifacts.SiteArtifacts.Plan(
            PLAN, when.plusSeconds(1), false, true, MADE_FROM, LIST);
    assertEquals(
        "",
        SnapshotAge.confirmation(rewritten, again, moved),
        "a manifest written since the confirmation is the later word");

    // The site has moved on again since the confirmation: the summary shows the manifest's
    // snapshot and judges the move by the confirmed one.
    var third =
        new StoredInputs.Stored("e".repeat(64), "manifest", when.plus(5, ChronoUnit.MINUTES));
    var now = new CommandFlow.Inputs("e".repeat(64), LIST);
    assertEquals(
        "World snapshot file modified "
            + Dates.format(early)
            + ". The site now uses a newer world snapshot, file modified "
            + Dates.format(third.modified())
            + "."
            + PLAN_AGAIN,
        SnapshotAge.planLine(
            recordedFile,
            SnapshotAge.confirmation(plan, again, now),
            made,
            laterFile,
            now,
            third,
            null));
  }

  /// Create plan gave the site's plan again for a later snapshot. The Plan pane keeps naming the
  /// snapshot the manifest records, which is what the Apply review shows, and says the confirmation
  /// beside it. The plan is not out of date. Once the manifest is written anew, the confirmation
  /// says nothing of it.
  @Test
  void aPlanGivenAgainForALaterSnapshotKeepsItsManifestsSnapshotInTheSummary() throws Exception {
    Path site = Files.createDirectory(temporary.toRealPath().resolve("site"));
    Path source = Path.of("src/test/resources/contracts/plan-directory/one-box");
    try (var paths = Files.walk(source)) {
      for (Path path : paths.toList()) {
        Path target = site.resolve(source.relativize(path).toString());
        if (Files.isDirectory(path)) Files.createDirectories(target);
        else Files.copy(path, target);
      }
    }
    Path manifest = site.resolve(".ae/plans").resolve(PLAN).resolve("manifest.json");
    var written = Instant.now().plus(1, ChronoUnit.MINUTES).truncatedTo(ChronoUnit.SECONDS);
    Files.setLastModifiedTime(manifest, FileTime.from(written));
    var early = Instant.now().minus(2, ChronoUnit.HOURS).truncatedTo(ChronoUnit.SECONDS);
    var late = early.plus(9, ChronoUnit.MINUTES);
    Path snapshots = site.resolve(".ae/snapshots");
    Files.setLastModifiedTime(snapshots.resolve(MADE_FROM + ".json"), FileTime.from(early));
    Files.writeString(snapshots.resolve(FETCHED_LATER + ".json"), "{}");
    Files.setLastModifiedTime(snapshots.resolve(FETCHED_LATER + ".json"), FileTime.from(late));
    var designs = List.of(Path.of("site.ae"), Path.of("floor.ae"));
    var when = written.plus(1, ChronoUnit.MINUTES);
    var preferences =
        new org.assemblyengine.studio.settings.StudioPreferences(
            temporary.resolve("config/preferences.properties"));
    org.assemblyengine.studio.settings.SiteStateStore.open(preferences.siteStatesDirectory(), site)
        .save(
            org.assemblyengine.studio.settings.SiteState.empty()
                .withPlanned(
                    new org.assemblyengine.studio.settings.SiteState.Planned(
                        PLAN,
                        DesignFingerprint.read(site, designs),
                        when.toEpochMilli(),
                        FETCHED_LATER,
                        LIST)));
    String recorded = "World snapshot file modified " + Dates.format(early) + ".";
    String confirmed =
        "Confirmed "
            + Dates.format(when)
            + ": Create plan gave this same plan for the world snapshot the site uses now.";

    var view =
        open(
            site,
            new AtomicReference<>(FETCHED_LATER),
            new AtomicReference<>(LIST),
            new CopyOnWriteArrayList<>(),
            new AtomicReference<>(LanguageServer.State.READY),
            preferences);
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      SwingUtilities.invokeAndWait(() -> view.run("go.newest-plan"));
      awaitLine(view, recorded + " " + confirmed);
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(WorkspaceView.PLAN_IS_CURRENT, view.unavailableReason("plan.again"));
        assertEquals(List.of("plan.render", "server.apply"), view.toolbarCommands());
        assertFalse(find(view, "selectedPlanAgain").getParent().isVisible());
        assertEquals(
            confirmed.replace("the site uses now.", "the site used when this review was made."),
            view.planConfirmation(PLAN),
            "the Apply review says it of when it was made, since it stays as it was");
        assertEquals("", view.planConfirmation("p-0000000000000000"));
      });

      // The plan's files are made anew, after the confirmation. Its manifest is now the later
      // word, and it records the earlier snapshot.
      Files.setLastModifiedTime(manifest, FileTime.from(when.plus(1, ChronoUnit.MINUTES)));
      SwingUtilities.invokeAndWait(() -> view.run("file.refresh-site"));
      long deadline = System.nanoTime() + 20_000_000_000L;
      var said = new String[1];
      while (System.nanoTime() < deadline) {
        SwingUtilities.invokeAndWait(() -> {
          said[0] = view.planConfirmation(PLAN);
          if (said[0].isEmpty()) view.run("go.newest-plan");
        });
        if (said[0].isEmpty()) break;
        Thread.sleep(25);
      }
      assertEquals("", said[0]);
      awaitLine(
          view,
          recorded
              + " The site now uses a newer world snapshot, file modified "
              + Dates.format(late)
              + "."
              + PLAN_AGAIN);
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void thePlanSummaryFollowsTheSnapshotTheSiteUses() throws Exception {
    Path site = Files.createDirectory(temporary.toRealPath().resolve("site"));
    Path source = Path.of("src/test/resources/contracts/plan-directory/one-box");
    try (var paths = Files.walk(source)) {
      for (Path path : paths.toList()) {
        Path target = site.resolve(source.relativize(path).toString());
        if (Files.isDirectory(path)) Files.createDirectories(target);
        else Files.copy(path, target);
      }
    }
    // The copy dates every file now, in no set order. The plan was made after the design was saved.
    Files.setLastModifiedTime(
        site.resolve(".ae/plans").resolve(PLAN).resolve("manifest.json"),
        FileTime.from(Instant.now().plus(1, ChronoUnit.MINUTES)));
    var early = Instant.now().minus(2, ChronoUnit.HOURS).truncatedTo(ChronoUnit.SECONDS);
    var late = early.plus(9, ChronoUnit.MINUTES);
    Path snapshots = site.resolve(".ae/snapshots");
    Files.setLastModifiedTime(snapshots.resolve(MADE_FROM + ".json"), FileTime.from(early));
    Files.writeString(snapshots.resolve(FETCHED_LATER + ".json"), "{}");
    Files.setLastModifiedTime(snapshots.resolve(FETCHED_LATER + ".json"), FileTime.from(late));

    var used = new AtomicReference<>(MADE_FROM);
    var list = new AtomicReference<>(LIST);
    var listeners = new CopyOnWriteArrayList<Runnable>();
    var state = new AtomicReference<>(LanguageServer.State.READY);
    var view = new WorkspaceView[] {open(site, used, list, listeners, state)};
    try {
      WorkspaceTestSupport.awaitLoaded(view[0]);
      SwingUtilities.invokeAndWait(() -> view[0].run("go.newest-plan"));
      String plain = "World snapshot file modified " + Dates.format(early) + ".";
      awaitLine(view[0], plain);
      // The design is as it was when the plan was made, and so is everything else.
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(WorkspaceView.PLAN_IS_CURRENT, view[0].unavailableReason("plan.again"));
        assertEquals(List.of("plan.render", "server.apply"), view[0].toolbarCommands());
        view[0].view3dPane().renders().showPlan(PLAN);
      });

      // A fetch: the engine now checks the site against the later snapshot.
      used.set(FETCHED_LATER);
      listeners.forEach(Runnable::run);
      awaitLine(
          view[0],
          plain
              + " The site now uses a newer world snapshot, file modified "
              + Dates.format(late)
              + "."
              + PLAN_AGAIN);
      SwingUtilities.invokeAndWait(() -> {
        assertNull(view[0].unavailableReason("plan.again"), "the plan can be made again");
        var rows = (javax.swing.JList<?>) find(view[0], "planRecords");
        assertTrue(
            rows.getAccessibleContext()
                .getAccessibleChild(0)
                .getAccessibleContext()
                .getAccessibleName()
                .endsWith(
                    ". This plan was made from an older world snapshot than the site uses now."),
            "the plan's row says what is out of date");
        assertEquals(List.of("plan.again"), view[0].toolbarCommands());
        assertTrue(view[0].primaryCommand("plan.again"));
        var again = (javax.swing.JButton) find(view[0], "selectedPlanAgain");
        assertTrue(again.getParent().isVisible() && again.isEnabled());
        assertEquals("Create plan…", again.getText());
        // The engine checks the server itself, so the older plan can still be applied.
        assertNull(view[0].unavailableReason("server.apply"));
        var warning = find(view[0].view3dPane().renders(), "renderPlanWarning");
        assertTrue(warning.isVisible());
        assertTrue(
            says(
                warning, "This plan was made from an older world snapshot than the site uses now."),
            "the render says what changed, and it is not the design");
        assertFalse(says(warning, "The design changed"));
      });

      awaitNote(view[0], "p-49bcd844 · World snapshot changed");

      // While the engine is stopped the plan cannot be made, and no button sits disabled under a
      // sentence that says to make one. It is back with the engine.
      state.set(LanguageServer.State.STOPPED);
      listeners.forEach(Runnable::run);
      awaitAgain(view[0], false);
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(WorkspaceView.PLAN_NEEDS_ENGINE, view[0].unavailableReason("plan.again"));
        // A stopped engine has no context, and the plan is no less out of date for it: the
        // site still uses the later snapshot, which the next engine selects. The toolbar keeps
        // Create plan, waiting, and does not offer Apply in its place.
        assertEquals(List.of(), view[0].toolbarCommands());
        assertEquals(WorkspaceView.PLAN_NEEDS_ENGINE, view[0].toolbarWaitReason("plan.again"));
        var rows = (javax.swing.JList<?>) find(view[0], "planRecords");
        assertTrue(
            rows.getAccessibleContext()
                .getAccessibleChild(0)
                .getAccessibleContext()
                .getAccessibleName()
                .endsWith(
                    ". This plan was made from an older world snapshot than the site uses now."),
            "the plan's row still says what is out of date");
        assertTrue(
            ((JTextComponent) find(view[0], "selectedPlanSnapshotLine"))
                .getText()
                .contains("The site now uses a newer world snapshot"),
            "and so does its summary");
        assertTrue(
            ((JTextComponent) find(view[0], "selectedPlanSnapshotLine"))
                .getText()
                .endsWith(PLAN_AGAIN + " " + WorkspaceView.PLAN_NEEDS_ENGINE),
            "which says why the plan cannot be made now");
        // This site has no engine to start, so no button offers to.
        assertTrue(view[0].unavailableReason("language.restart") != null);
      });
      state.set(LanguageServer.State.READY);
      listeners.forEach(Runnable::run);
      awaitAgain(view[0], true);

      // Back on the plan's snapshot, with another block list.
      used.set(MADE_FROM);
      list.set("e".repeat(64));
      listeners.forEach(Runnable::run);
      awaitLine(
          view[0], plain + " The site now uses another block list. Create a new plan to use it.");
      awaitNote(view[0], "p-49bcd844 · Block list changed");
      SwingUtilities.invokeAndWait(
          () -> assertEquals(List.of("plan.again"), view[0].toolbarCommands()));

      list.set(LIST);
      listeners.forEach(Runnable::run);
      awaitLine(view[0], plain);
      awaitNote(view[0], "Plan p-49bcd844");
      SwingUtilities.invokeAndWait(() ->
          assertEquals(WorkspaceView.PLAN_IS_CURRENT, view[0].unavailableReason("plan.again")));

      // The engine names no block list, so Studio cannot say that nothing changed.
      list.set(null);
      listeners.forEach(Runnable::run);
      long deadline = System.nanoTime() + 20_000_000_000L;
      var reason = new String[1];
      while (System.nanoTime() < deadline) {
        SwingUtilities.invokeAndWait(() -> reason[0] = view[0].unavailableReason("plan.again"));
        if (WorkspaceView.SITE_INPUTS_UNKNOWN.equals(reason[0])) break;
        Thread.sleep(25);
      }
      assertEquals(WorkspaceView.SITE_INPUTS_UNKNOWN, reason[0]);
      list.set(LIST);
      listeners.forEach(Runnable::run);
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(List.of("plan.render", "server.apply"), view[0].toolbarCommands());
        assertFalse(find(view[0].view3dPane().renders(), "renderPlanWarning").isVisible());
      });
    } finally {
      SwingUtilities.invokeAndWait(view[0]::dispose);
    }
  }

  /// An older plan stays out of date whatever is made now. When the site's newest plan was made
  /// from what the site uses, the older plan's summary names that plan and offers to open it, and
  /// does not ask for a plan that Create plan would refuse to make. An Apply review names the world
  /// snapshot and says what Create plan confirmed for the one in use. A fetch that lands while it
  /// is open moves the site to another snapshot with the review still on show, so the review ends,
  /// as it does when a file of the site changes.
  @Test
  void anApplyReviewEndsWhenTheSiteComesToUseAnotherSnapshot() throws Exception {
    Path root = temporary.toRealPath();
    Path site = Files.createDirectory(root.resolve("site"));
    Path source = Path.of("src/test/resources/contracts/plan-directory/one-box");
    try (var paths = Files.walk(source)) {
      for (Path path : paths.toList()) {
        Path target = site.resolve(source.relativize(path).toString());
        if (Files.isDirectory(path)) Files.createDirectories(target);
        else Files.copy(path, target);
      }
    }
    Files.writeString(site.resolve(".ae/snapshots").resolve(FETCHED_LATER + ".json"), "{}");
    var config = Files.createDirectories(root.resolve("config"));
    var preferences =
        new org.assemblyengine.studio.settings.StudioPreferences(
            config.resolve("preferences.properties"));
    Files.writeString(
        config.resolve("servers.json"),
        "{\"main\":{\"key\":\"ZnJvemVu\",\"port\":25575,\"sandbox\":true,\"sites\":[\""
            + site
            + "\"]}}\n");
    var exe = Files.writeString(root.resolve("exe"), "#!/bin/sh\nexit 1\n");
    assertTrue(exe.toFile().setExecutable(true));

    var used = new AtomicReference<>(MADE_FROM);
    var list = new AtomicReference<>(LIST);
    var listeners = new CopyOnWriteArrayList<Runnable>();
    var state = new AtomicReference<>(LanguageServer.State.READY);
    var view = open(site, used, list, listeners, state, preferences);
    var panel = new MutationPanel[1];
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      var defaults =
          CommandDefaults.load(
              site,
              preferences,
              null,
              null,
              null,
              org.assemblyengine.studio.settings.SiteState.empty());
      SwingUtilities.invokeAndWait(() -> {
        panel[0] =
            new MutationPanel(
                site,
                preferences,
                new org.assemblyengine.studio.cli.MutationRuns(),
                org.assemblyengine.studio.cli.MutationReview.Mode.APPLY,
                WorkspaceEngine.fixed(new org.assemblyengine.studio.cli.Engine(exe)),
                org.assemblyengine.studio.cli.MutationReview::capture);
        view.mutationFormForTest(panel[0]);
        panel[0].open(defaults);
      });
      awaitReview(panel[0], true);
      SwingUtilities.invokeAndWait(() -> {
        // What the site uses is told again with nothing changed, and the review stays.
        listeners.forEach(Runnable::run);
      });
      SwingUtilities.invokeAndWait(
          () -> assertTrue(find(panel[0], "mutationSubmit").isVisible(), "the review stays"));

      used.set(FETCHED_LATER);
      listeners.forEach(Runnable::run);
      awaitReview(panel[0], false);
      SwingUtilities.invokeAndWait(() ->
          assertEquals(
              MutationPanel.INPUTS_MOVED,
              ((javax.swing.text.JTextComponent) find(panel[0], "mutationSummary")).getText()));
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        if (panel[0] != null) panel[0].close();
        view.dispose();
      });
    }
  }

  /// Waits for the form to be on its review, or back on its inputs.
  private static void awaitReview(MutationPanel panel, boolean reviewing) throws Exception {
    long deadline = System.nanoTime() + 20_000_000_000L;
    var is = new boolean[1];
    while (System.nanoTime() < deadline) {
      SwingUtilities.invokeAndWait(() -> {
        var submit = find(panel, "mutationSubmit");
        is[0] = submit != null && submit.isVisible() && find(panel, "mutationEdit").isEnabled();
      });
      if (is[0] == reviewing) return;
      Thread.sleep(10);
    }
    throw new AssertionError(reviewing ? "the review never came" : "the review never ended");
  }

  @Test
  void anOlderPlanPointsToTheNewestWhenThatOneIsCurrent() throws Exception {
    Path site = Files.createDirectory(temporary.toRealPath().resolve("site"));
    Path source = Path.of("src/test/resources/contracts/plan-directory/one-box");
    try (var paths = Files.walk(source)) {
      for (Path path : paths.toList()) {
        Path target = site.resolve(source.relativize(path).toString());
        if (Files.isDirectory(path)) Files.createDirectories(target);
        else Files.copy(path, target);
      }
    }
    // An older plan of the same site, made from a snapshot the site has moved on from.
    String older = "p-4013f2f5601069e5";
    Path from =
        Path.of("src/test/resources/contracts/plan-directory/adopt-all-in-place/.ae/plans", older);
    try (var paths = Files.walk(from)) {
      for (Path path : paths.toList()) {
        Path target =
            site.resolve(".ae/plans").resolve(older).resolve(from.relativize(path).toString());
        if (Files.isDirectory(path)) Files.createDirectories(target);
        else Files.copy(path, target);
      }
    }
    Path olderManifest = site.resolve(".ae/plans").resolve(older).resolve("manifest.json");
    Files.writeString(
        olderManifest, Files.readString(olderManifest).replace(MADE_FROM, "d".repeat(64)));
    Files.setLastModifiedTime(
        olderManifest, FileTime.from(Instant.now().minus(1, ChronoUnit.HOURS)));
    Files.setLastModifiedTime(
        site.resolve(".ae/plans").resolve(PLAN).resolve("manifest.json"),
        FileTime.from(Instant.now().plus(1, ChronoUnit.MINUTES)));
    var when = Instant.now().minus(2, ChronoUnit.HOURS).truncatedTo(ChronoUnit.SECONDS);
    Files.setLastModifiedTime(
        site.resolve(".ae/snapshots").resolve(MADE_FROM + ".json"), FileTime.from(when));

    var view =
        open(
            site,
            new AtomicReference<>(MADE_FROM),
            new AtomicReference<>(LIST),
            new CopyOnWriteArrayList<>(),
            new AtomicReference<>(LanguageServer.State.READY));
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(WorkspaceView.PLAN_IS_CURRENT, view.unavailableReason("plan.again"));
        var rows = (javax.swing.JList<?>) find(view, "planRecords");
        assertEquals(2, rows.getModel().getSize());
        rows.setSelectedIndex(1);
      });
      awaitLine(
          view,
          "The site now uses another world snapshot, file modified "
              + Dates.format(when)
              + ". The newest plan, p-49bcd844, was made from it.");
      // Journey 7: the older plan's render lost its warning once a newer plan was made, while its
      // Apply stayed on offer. It says what its summary says.
      SwingUtilities.invokeAndWait(() -> view.view3dPane().renders().showPlan(older));
      // The design files were saved after this plan was made, so the design is named first.
      awaitWarning(
          view,
          "The design changed since this plan was made, and it was made from a different world"
              + " snapshot than the site uses now.");
      SwingUtilities.invokeAndWait(() ->
          assertNull(view.unavailableReason("server.apply"), "the older plan can be applied"));
      SwingUtilities.invokeAndWait(() -> {
        var button = (javax.swing.JButton) find(view, "selectedPlanAgain");
        assertTrue(button.getParent().isVisible() && button.isEnabled());
        assertEquals("Open newest plan", button.getText());
        button.doClick(0);
      });
      // The newest plan is the plan of what the site uses: its summary has nothing to offer.
      awaitLine(view, "World snapshot file modified " + Dates.format(when) + ".");
      SwingUtilities.invokeAndWait(
          () -> assertFalse(find(view, "selectedPlanAgain").getParent().isVisible()));
      // The newest plan is current, and its render has no warning.
      SwingUtilities.invokeAndWait(() -> view.view3dPane().renders().showPlan(PLAN));
      awaitWarning(view, null);
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  /// Journey 8: a plan's row said "Rolled back" while its render said the design changed. Out of
  /// date comes first in the row whenever it is true, as it does in the render, here for a newest
  /// plan whose design files were saved after it was made, whose row said only that its design
  /// match was not checked.
  @Test
  void aPlanRowSaysOutOfDateWhenTheDesignChanged() throws Exception {
    Path site = Files.createDirectory(temporary.toRealPath().resolve("site"));
    Path source = Path.of("src/test/resources/contracts/plan-directory/one-box");
    try (var paths = Files.walk(source)) {
      for (Path path : paths.toList()) {
        Path target = site.resolve(source.relativize(path).toString());
        if (Files.isDirectory(path)) Files.createDirectories(target);
        else Files.copy(path, target);
      }
    }
    Files.setLastModifiedTime(
        site.resolve(".ae/plans").resolve(PLAN).resolve("manifest.json"),
        FileTime.from(Instant.now().minus(1, ChronoUnit.HOURS)));
    var view =
        open(
            site,
            new AtomicReference<>(MADE_FROM),
            new AtomicReference<>(LIST),
            new CopyOnWriteArrayList<>(),
            new AtomicReference<>(LanguageServer.State.READY));
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      awaitRow(
          view,
          ", "
              + PlanList.OUT_OF_DATE
              + ". "
              + org.assemblyengine.studio.ui.RenderPanel.DESIGN_CHANGED);
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  /// A rolled back plan says it can be applied again only while Apply would open for it and it is
  /// not out of date. Without an engine its Apply is disabled, and after a fetch it is from an
  /// older world snapshot: in both the row says so and the summary has no "can be applied again".
  @Test
  void aRolledBackPlanSaysItCanBeAppliedAgainOnlyWhenItCan() throws Exception {
    Path site = Files.createDirectory(temporary.toRealPath().resolve("site"));
    for (var source :
        List.of(
            Path.of("src/test/resources/contracts/plan-directory/one-box"),
            Path.of("src/test/resources/contracts/receipt-store/rolled-back"))) {
      try (var paths = Files.walk(source)) {
        for (Path path : paths.toList()) {
          Path target = site.resolve(source.relativize(path).toString());
          if (Files.isDirectory(path)) Files.createDirectories(target);
          else Files.copy(path, target);
        }
      }
    }
    Files.setLastModifiedTime(
        site.resolve(".ae/plans").resolve(PLAN).resolve("manifest.json"),
        FileTime.from(Instant.now().plus(1, ChronoUnit.MINUTES)));
    var early = Instant.now().minus(2, ChronoUnit.HOURS).truncatedTo(ChronoUnit.SECONDS);
    Path snapshots = site.resolve(".ae/snapshots");
    Files.setLastModifiedTime(snapshots.resolve(MADE_FROM + ".json"), FileTime.from(early));
    Files.writeString(snapshots.resolve(FETCHED_LATER + ".json"), "{}");
    Files.setLastModifiedTime(
        snapshots.resolve(FETCHED_LATER + ".json"),
        FileTime.from(early.plus(9, ChronoUnit.MINUTES)));
    var used = new AtomicReference<>(MADE_FROM);
    var listeners = new CopyOnWriteArrayList<Runnable>();
    var engines = WorkspaceEngine.none();
    var view =
        open(
            site,
            used,
            new AtomicReference<>(LIST),
            listeners,
            new AtomicReference<>(LanguageServer.State.READY),
            engines,
            false);
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      SwingUtilities.invokeAndWait(() -> view.run("go.newest-plan"));
      // No engine: Apply is disabled, and nothing says the plan can be applied again.
      awaitRow(view, name -> name.contains(". Rolled back by receipt r-2, "));
      awaitRolledBack(view, line -> line.startsWith("Rolled back by receipt r-2, "));
      SwingUtilities.invokeAndWait(() -> {
        assertFalse(find(view, "applyPlan").isEnabled());
        assertEquals(PlanList.ROLLED_BACK, rowChip(view));
        assertNoReapply(rowName(view));
        assertNoReapply(rolledBackSentence(view));
      });
      // With an engine Apply opens, and both say it can be applied again.
      SwingUtilities.invokeAndWait(
          () -> engines.use(new org.assemblyengine.studio.cli.Engine(site.resolve("ae"))));
      awaitRow(view, name -> name.endsWith(". " + PlanList.APPLY_AGAIN));
      awaitRolledBack(view, line -> line.endsWith(" " + PlanList.APPLY_AGAIN));
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(find(view, "applyPlan").isEnabled());
        var chip = rowChip(view);
        assertTrue(
            chip.equals(PlanList.ROLLED_BACK_AGAIN) || chip.equals(PlanList.CAN_REAPPLY), chip);
      });
      // A fetch: the plan is from an older world snapshot, which the row says first, and nothing
      // says it can be applied again.
      used.set(FETCHED_LATER);
      listeners.forEach(Runnable::run);
      awaitRow(
          view,
          name ->
              name.contains(
                  ". This plan was made from an older world snapshot than the site uses now."));
      awaitRolledBack(view, line -> !line.contains(PlanList.APPLY_AGAIN));
      SwingUtilities.invokeAndWait(() -> {
        var chip = rowChip(view);
        assertTrue(chip.equals("Older snapshot") || chip.equals(PlanList.OUT_OF_DATE), chip);
        assertNoReapply(rowName(view));
        assertNoReapply(rolledBackSentence(view));
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  // The words of the first plan row's status chip.
  @SuppressWarnings("unchecked")
  private static String rowChip(WorkspaceView view) {
    var rows = (javax.swing.JList<Object>) find(view, "planRecords");
    var row =
        (Container)
            rows.getCellRenderer()
                .getListCellRendererComponent(
                    rows, rows.getModel().getElementAt(0), 0, false, false);
    return ((javax.swing.JLabel)
            ((java.awt.BorderLayout) row.getLayout())
                .getLayoutComponent(java.awt.BorderLayout.EAST))
        .getText();
  }

  private static void assertNoReapply(String said) {
    assertFalse(said.contains("reapply") || said.contains("applied again"), said);
  }

  private static String rolledBackSentence(WorkspaceView view) {
    return ((JTextComponent) find(view, "selectedPlanRolledBack")).getText();
  }

  private static String rowName(WorkspaceView view) {
    return ((javax.swing.JList<?>) find(view, "planRecords"))
        .getAccessibleContext()
        .getAccessibleChild(0)
        .getAccessibleContext()
        .getAccessibleName();
  }

  /// Opens the site in a workspace whose engine is ready and checks it against the snapshot and
  /// block list the references name.
  private static WorkspaceView open(
      Path site,
      AtomicReference<String> used,
      AtomicReference<String> list,
      CopyOnWriteArrayList<Runnable> listeners,
      AtomicReference<LanguageServer.State> state)
      throws Exception {
    return open(site, used, list, listeners, state, null);
  }

  /// As above, with the engine choice the test holds.
  private static WorkspaceView open(
      Path site,
      AtomicReference<String> used,
      AtomicReference<String> list,
      CopyOnWriteArrayList<Runnable> listeners,
      AtomicReference<LanguageServer.State> state,
      WorkspaceEngine engines,
      boolean withEngine)
      throws Exception {
    return open(site, used, list, listeners, state, null, engines, withEngine);
  }

  /// As above, with the preferences whose folder holds what Studio remembers of the site.
  private static WorkspaceView open(
      Path site,
      AtomicReference<String> used,
      AtomicReference<String> list,
      CopyOnWriteArrayList<Runnable> listeners,
      AtomicReference<LanguageServer.State> state,
      org.assemblyengine.studio.settings.StudioPreferences preferences)
      throws Exception {
    return open(site, used, list, listeners, state, preferences, WorkspaceEngine.none(), true);
  }

  private static WorkspaceView open(
      Path site,
      AtomicReference<String> used,
      AtomicReference<String> list,
      CopyOnWriteArrayList<Runnable> listeners,
      AtomicReference<LanguageServer.State> state,
      org.assemblyengine.studio.settings.StudioPreferences preferences,
      WorkspaceEngine engines,
      boolean withEngine)
      throws Exception {
    var unavailable = new UnavailableLanguageServer();
    var language =
        (LanguageServer)
            Proxy.newProxyInstance(
                LanguageServer.class.getClassLoader(),
                new Class<?>[] {LanguageServer.class},
                (proxy, method, args) ->
                    switch (method.getName()) {
                      case "state" -> state.get();
                      // As the session does: a stopped engine has accepted no context, and the
                      // one it had is kept as the site's choice for the next engine.
                      case "context", "chosenContext" ->
                          method.getName().equals("context")
                                  && state.get() == LanguageServer.State.STOPPED
                              ? Optional.empty()
                              : Optional.of(
                                  new LanguageContext(
                                      1,
                                      new LanguageContext.Input(used.get(), "client"),
                                      list.get() == null
                                          ? null
                                          : new LanguageContext.Input(list.get(), "client")));
                      case "onChange" -> {
                        var listener = (Runnable) args[0];
                        listeners.add(listener);
                        yield (Runnable) () -> listeners.remove(listener);
                      }
                      default -> method.invoke(unavailable, args);
                    });
    var constructor =
        DemoSite.class.getDeclaredConstructor(
            Path.class, LanguageServer.class, boolean.class, List.class);
    constructor.setAccessible(true);
    var local =
        constructor.newInstance(
            site, language, false, List.of(Path.of("site.ae"), Path.of("floor.ae")));
    var runs = new org.assemblyengine.studio.cli.MutationRuns();
    var view = new WorkspaceView[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      view[0] =
          new WorkspaceView(
              local,
              path -> {},
              theme -> {},
              null,
              preferences,
              runs,
              new LocalCommandRuns(runs.ownership()),
              new SessionOperations(),
              LanguageStartup::forWorkspace,
              engines);
      if (withEngine) engines.use(new org.assemblyengine.studio.cli.Engine(site.resolve("ae")));
      view[0].setSize(1440, 900);
    });
    return view[0];
  }

  private static boolean says(Component root, String words) {
    if (root instanceof javax.swing.JLabel label
        && label.getText() != null
        && label.getText().contains(words)) return true;
    if (root instanceof JTextComponent text && text.getText().contains(words)) return true;
    if (root instanceof Container container)
      for (var child : container.getComponents()) if (says(child, words)) return true;
    return false;
  }

  private static void awaitLine(WorkspaceView view, String expected) throws Exception {
    long deadline = System.nanoTime() + 20_000_000_000L;
    var shown = new String[1];
    while (System.nanoTime() < deadline) {
      SwingUtilities.invokeAndWait(() ->
          shown[0] =
              find(view, "selectedPlanSnapshotLine") instanceof JTextComponent line
                      && line.isVisible()
                  ? line.getText()
                  : null);
      if (expected.equals(shown[0])) return;
      Thread.sleep(25);
    }
    fail("expected <" + expected + "> but the plan summary says <" + shown[0] + ">");
  }

  /// Waits for the first plan row's accessible name to end with `ending`.
  private static void awaitRow(WorkspaceView view, String ending) throws Exception {
    awaitRow(view, name -> name.endsWith(ending));
  }

  /// Waits for the first plan row's accessible name to be one `expected` accepts.
  private static void awaitRow(WorkspaceView view, java.util.function.Predicate<String> expected)
      throws Exception {
    long deadline = System.nanoTime() + 20_000_000_000L;
    var shown = new String[1];
    while (System.nanoTime() < deadline) {
      SwingUtilities.invokeAndWait(() -> {
        var rows = (javax.swing.JList<?>) find(view, "planRecords");
        shown[0] =
            rows.getModel().getSize() == 0
                ? null
                : rows.getAccessibleContext()
                    .getAccessibleChild(0)
                    .getAccessibleContext()
                    .getAccessibleName();
      });
      if (shown[0] != null && expected.test(shown[0])) return;
      Thread.sleep(25);
    }
    fail("the plan row says <" + shown[0] + ">");
  }

  /// Waits for the summary's roll back sentence to be one `expected` accepts.
  private static void awaitRolledBack(
      WorkspaceView view, java.util.function.Predicate<String> expected) throws Exception {
    long deadline = System.nanoTime() + 20_000_000_000L;
    var shown = new String[1];
    while (System.nanoTime() < deadline) {
      SwingUtilities.invokeAndWait(() ->
          shown[0] =
              find(view, "selectedPlanRolledBack") instanceof JTextComponent line
                      && line.isVisible()
                  ? line.getText()
                  : null);
      if (shown[0] != null && expected.test(shown[0])) return;
      Thread.sleep(25);
    }
    fail("the summary's roll back sentence says <" + shown[0] + ">");
  }

  private static Component find(Container root, String name) {
    for (var child : root.getComponents()) {
      if (name.equals(child.getName())) return child;
      if (child instanceof Container container) {
        var found = find(container, name);
        if (found != null) return found;
      }
    }
    return null;
  }

  /// Waits for the button under the summary's snapshot sentence to be offered, or to be gone.
  private static void awaitAgain(WorkspaceView view, boolean offered) throws Exception {
    long deadline = System.nanoTime() + 20_000_000_000L;
    var shown = new boolean[1];
    while (System.nanoTime() < deadline) {
      SwingUtilities.invokeAndWait(
          () -> shown[0] = find(view, "selectedPlanAgain").getParent().isVisible());
      if (shown[0] == offered) return;
      Thread.sleep(25);
    }
    fail("the button under the snapshot sentence is " + (offered ? "not offered" : "still there"));
  }

  /// Waits for the render's warning to say `expected`, or to be gone when it is null.
  private static void awaitWarning(WorkspaceView view, String expected) throws Exception {
    long deadline = System.nanoTime() + 20_000_000_000L;
    var shown = new String[1];
    while (System.nanoTime() < deadline) {
      SwingUtilities.invokeAndWait(() -> {
        var warning = find(view.view3dPane().renders(), "renderPlanWarning");
        shown[0] = warning == null || !warning.isVisible() ? null : text(warning);
      });
      if (expected == null ? shown[0] == null : shown[0] != null && shown[0].contains(expected))
        return;
      Thread.sleep(25);
    }
    fail("expected the render to warn <" + expected + "> but it warns <" + shown[0] + ">");
  }

  private static String text(Component root) {
    var all = new StringBuilder();
    if (root instanceof javax.swing.JLabel label && label.getText() != null)
      all.append(label.getText()).append(' ');
    if (root instanceof JTextComponent text) all.append(text.getText()).append(' ');
    if (root instanceof Container container)
      for (var child : container.getComponents()) all.append(text(child));
    return all.toString();
  }

  /// Waits for the note over the plan in the 3D view, which follows the plan being read.
  private static void awaitNote(WorkspaceView view, String expected) throws Exception {
    long deadline = System.nanoTime() + 20_000_000_000L;
    var shown = new String[1];
    while (System.nanoTime() < deadline) {
      SwingUtilities.invokeAndWait(() ->
          shown[0] =
              ((javax.swing.JLabel) find(view.view3dPane(), "previewSourceState")).getText());
      if (expected.equals(shown[0])) return;
      Thread.sleep(25);
    }
    fail("expected <" + expected + "> but the note over the plan says <" + shown[0] + ">");
  }
}
