package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import javax.swing.AbstractButton;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSiteFixture;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.settings.SiteStateStore;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.BlockedButtons;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Dates;
import org.assemblyengine.studio.workspace.command.CommandFlow;
import org.assemblyengine.studio.workspace.command.CommandFlow.Activity;
import org.assemblyengine.studio.workspace.command.CommandFlow.Design;
import org.assemblyengine.studio.workspace.command.CommandFlowFacts;
import org.assemblyengine.studio.workspace.command.CommandTestHooks;
import org.assemblyengine.studio.workspace.command.PlanDesignMatch;
import org.assemblyengine.studio.workspace.command.PlanOutOfDate;
import org.assemblyengine.studio.workspace.command.SnapshotAge;
import org.assemblyengine.studio.workspace.command.StoredInputs;
import org.assemblyengine.studio.workspace.plan.PlanTestHooks;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.assemblyengine.studio.workspace.worldchange.MutationPanel;
import org.assemblyengine.studio.workspace.worldchange.WorldChangeTestHooks;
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
    var whole = CommandTestHooks.stored(FETCHED_LATER, "manifest", fetched.plusMillis(250));
    var planned = new CommandFlow.Inputs(MADE_FROM, LIST);
    var used = new CommandFlow.Inputs(FETCHED_LATER, LIST);
    assertEquals(
        "World snapshot file modified "
            + Dates.format(fetched)
            + ". This plan was made from a snapshot of a tile, bda553f6. The site now uses one"
            + " of the whole site, cccccccc, with the same file time."
            + PLAN_AGAIN,
        CommandTestHooks.planLine(planned, tile, used, whole));
    // Not older to the builder, whose dates show the same minute for both.
    assertEquals("Another world snapshot", SnapshotAge.pickerNote(planned, tile, used, whole));
    assertEquals("Other snapshot", SnapshotAge.rowNote(planned, tile, used, whole));
    assertEquals(
        "This plan was made from a different world snapshot than the site uses now.",
        SnapshotAge.outOfDate(planned, tile, used, whole));
    var otherList = new CommandFlow.Inputs(FETCHED_LATER, "d".repeat(64));
    assertTrue(
        CommandTestHooks.planLine(planned, tile, otherList, whole)
            .endsWith(
                "with the same file time, and another block list. Create a new plan to compare"
                    + " the design with them."));
    assertEquals(
        "Another world snapshot and another block list",
        SnapshotAge.pickerNote(planned, tile, otherList, whole));
    assertEquals("Other world inputs", SnapshotAge.rowNote(planned, tile, otherList, whole));
  }

  @Test
  void theLineSaysWhenTheSiteUsesAnotherSnapshotAndNewerOnlyWhenTheDatesShowIt() {
    var early = Instant.now().minus(2, ChronoUnit.HOURS);
    var late = early.plus(9, ChronoUnit.MINUTES);
    var made = CommandTestHooks.stored(MADE_FROM, "manifest", early);
    var later = CommandTestHooks.stored(FETCHED_LATER, "manifest", late);
    var planned = new CommandFlow.Inputs(MADE_FROM, LIST);
    var moved = new CommandFlow.Inputs(FETCHED_LATER, LIST);
    String plain = "World snapshot file modified " + Dates.format(early) + ".";

    assertEquals(plain, CommandTestHooks.planLine(planned, made, planned, made));
    // No engine is checking the site, so nothing says which snapshot it uses.
    assertEquals(plain, CommandTestHooks.planLine(planned, made, CommandFlow.Inputs.UNKNOWN, null));
    assertEquals(
        plain
            + " The site now uses a newer world snapshot, file modified "
            + Dates.format(late)
            + "."
            + PLAN_AGAIN,
        CommandTestHooks.planLine(planned, made, moved, later));
    // A site set back to an earlier snapshot is not on a newer one.
    assertEquals(
        "World snapshot file modified "
            + Dates.format(late)
            + ". The site now uses another world snapshot, file modified "
            + Dates.format(early)
            + "."
            + PLAN_AGAIN,
        CommandTestHooks.planLine(moved, later, planned, made));
    // Files that are gone give no dates, and the difference is still said.
    assertEquals(
        "The site now uses another world snapshot." + PLAN_AGAIN,
        CommandTestHooks.planLine(planned, null, moved, null));
    // A block list alone puts a plan out of date too.
    var otherList = new CommandFlow.Inputs(MADE_FROM, "e".repeat(64));
    assertEquals(
        plain + " The site now uses another block list. Create a new plan to use it.",
        CommandTestHooks.planLine(planned, made, otherList, made));
    assertEquals(
        plain
            + " The site now uses a newer world snapshot, file modified "
            + Dates.format(late)
            + ", and another block list. Create a new plan to compare the design with them.",
        CommandTestHooks.planLine(
            planned, made, new CommandFlow.Inputs(FETCHED_LATER, "e".repeat(64)), later));
    assertEquals("", CommandTestHooks.planLine(CommandFlow.Inputs.UNKNOWN, null, moved, later));

    // Offering the newest plan does not establish which inputs it was made from.
    assertEquals(
        plain
            + " The site now uses a newer world snapshot, file modified "
            + Dates.format(late)
            + ". Review plan p-12345678.",
        CommandTestHooks.planLine(planned, made, moved, later, "p-12345678"));
    assertEquals(
        plain + " The site now uses another block list. Review plan p-12345678.",
        CommandTestHooks.planLine(planned, made, otherList, made, "p-12345678"));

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

    assertEquals(MADE_FROM, CommandTestHooks.snapshotDigest("sha256:" + MADE_FROM));
    assertNull(CommandTestHooks.snapshotDigest("sha256:short"));
    assertNull(CommandTestHooks.snapshotDigest(null));
  }

  /// A plan is out of date when the design, the world snapshot or the block list it was made from
  /// is not the one in use, and Create plan is then the next step.
  @Test
  void aPlanIsCurrentOnlyWhileEveryInputIsTheOneInUse() {
    var stored = List.of(CommandTestHooks.stored(MADE_FROM, "manifest", Instant.now()));
    var planned = new CommandFlow.Inputs(MADE_FROM, LIST);
    var facts =
        new CommandFlow.Facts(
            stored, true, PLAN, false, planned, Map.of(PLAN, PlanDesignMatch.CONFIRMED));
    var apply = List.of(CommandFlow.RENDER, CommandFlow.APPLY);
    var plan = List.of(CommandFlow.PLAN);
    assertEquals(apply, new CommandFlow(facts, planned, Activity.READY, Design.SAVED).next());
    assertEquals(
        apply,
        new CommandFlow(facts, CommandFlow.Inputs.UNKNOWN, Activity.READY, Design.SAVED).next(),
        "nothing is known of what the site uses, so nothing is called out of date");
    assertEquals(
        plan,
        new CommandFlow(
                facts, new CommandFlow.Inputs(FETCHED_LATER, LIST), Activity.READY, Design.SAVED)
            .next());
    assertEquals(
        plan,
        new CommandFlow(
                facts,
                new CommandFlow.Inputs(MADE_FROM, "e".repeat(64)),
                Activity.READY,
                Design.SAVED)
            .next());
    assertEquals(plan, new CommandFlow(facts, planned, Activity.READY, Design.EDITED).next());
    assertTrue(CommandTestHooks.designCurrent(facts, false));

    // Create plan says that nothing changed only when both sides are known. Otherwise it says
    // which side is not, and what would make it known.
    var unknown = CommandFlow.Inputs.UNKNOWN;
    assertEquals(
        PlanTestHooks.PLAN_IS_CURRENT, PlanTestHooks.currentReason(planned, planned, true));
    for (var used : List.of(unknown, new CommandFlow.Inputs(MADE_FROM, null))) {
      String open = PlanTestHooks.currentReason(planned, used, true);
      assertTrue(open.startsWith(PlanDesignMatch.CONFIRMED.note()));
      assertTrue(open.contains("can’t confirm both the world snapshot and the block list"));
      assertTrue(
          open.endsWith("Use Change world snapshot… and Change block list… to choose them."), open);
      assertTrue(
          PlanTestHooks.currentReason(planned, used, false)
              .endsWith("Trust this site so the engine can report them."));
    }
    // A plan that does not record what it was made from cannot be shown to be current, so with
    // the site's side known Create plan is allowed: a new plan records them.
    assertNull(PlanTestHooks.currentReason(unknown, planned, true));
    assertNull(PlanTestHooks.currentReason(new CommandFlow.Inputs(MADE_FROM, null), planned, true));
    assertFalse(CommandFlow.current(facts, false, new CommandFlow.Inputs(FETCHED_LATER, null)));
  }

  /// The catalog reads what a plan's manifest records, and a later Create plan that returned the
  /// same plan is the later word on what it was made from.
  @Test
  void whatAPlanWasMadeFromComesFromItsManifestOrTheLastCreatePlan() throws Exception {
    Path site = Path.of("src/test/resources/contracts/plan-directory/one-box");
    var plan =
        SiteArtifacts.read(site).plans().stream()
            .filter(p -> p.id().equals(PLAN))
            .findFirst()
            .orElseThrow();
    assertEquals(MADE_FROM, plan.snapshot());
    assertEquals(LIST, plan.registry());
    assertEquals(
        new CommandFlow.Inputs(MADE_FROM, LIST), CommandFlowFacts.lastMadeFrom(plan, null));
    var again =
        new SiteState.Planned(
            PLAN, "f".repeat(64), plan.modified().toEpochMilli() + 1, FETCHED_LATER, null);
    assertEquals(
        new CommandFlow.Inputs(FETCHED_LATER, LIST), CommandFlowFacts.lastMadeFrom(plan, again));
    var other = new SiteState.Planned("p-0000000000000000", "f".repeat(64), 1, FETCHED_LATER, null);
    assertEquals(
        new CommandFlow.Inputs(MADE_FROM, LIST), CommandFlowFacts.lastMadeFrom(plan, other));
    assertEquals(CommandFlow.Inputs.UNKNOWN, CommandFlowFacts.lastMadeFrom(null, again));
    var facts =
        CommandTestHooks.readFacts(
            site, List.of(Path.of("site.ae"), Path.of("floor.ae")), SiteArtifacts.read(site), null);
    assertEquals(new CommandFlow.Inputs(MADE_FROM, LIST), facts.planInputs());

    // A manifest written after the confirmation is the later word, and the confirmation is passed
    // over: a later run made the plan's files anew.
    var before =
        new SiteState.Planned(
            PLAN, "f".repeat(64), plan.modified().toEpochMilli() - 1, FETCHED_LATER, null);
    assertNull(CommandFlowFacts.confirmation(plan, before));
    assertEquals(
        new CommandFlow.Inputs(MADE_FROM, LIST), CommandFlowFacts.lastMadeFrom(plan, before));
    var sameMoment =
        new SiteState.Planned(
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
    var recordedFile = CommandTestHooks.stored(MADE_FROM, "manifest", early);
    var laterFile = CommandTestHooks.stored(FETCHED_LATER, "manifest", late);
    var plan = new SiteArtifacts.Plan(PLAN, early, false, true, MADE_FROM, LIST);
    var again =
        new SiteState.Planned(PLAN, "f".repeat(64), when.toEpochMilli(), FETCHED_LATER, LIST);
    var moved = new CommandFlow.Inputs(FETCHED_LATER, LIST);
    String confirmed =
        "Confirmed "
            + Dates.format(when)
            + ": Create plan gave this same plan for the world snapshot the site uses now.";

    assertEquals(confirmed, CommandTestHooks.snapshotConfirmation(plan, again, moved));
    var made = CommandFlowFacts.lastMadeFrom(plan, again);
    assertEquals(
        "World snapshot file modified " + Dates.format(early) + ". " + confirmed,
        SnapshotAge.planLine(recordedFile, confirmed, made, laterFile, moved, laterFile, null));
    // The recorded snapshot's file is gone: the confirmation still stands on its own.
    assertEquals(
        confirmed, SnapshotAge.planLine(null, confirmed, made, laterFile, moved, laterFile, null));

    // Nothing is said where it would explain nothing or would not be true.
    var planned = new CommandFlow.Inputs(MADE_FROM, LIST);
    assertEquals("", CommandTestHooks.snapshotConfirmation(plan, null, moved));
    assertEquals(
        "",
        CommandTestHooks.snapshotConfirmation(plan, again, planned),
        "confirmed for a snapshot not in use");
    assertEquals(
        "", CommandTestHooks.snapshotConfirmation(plan, again, CommandFlow.Inputs.UNKNOWN));
    var same = new SiteState.Planned(PLAN, "f".repeat(64), when.toEpochMilli(), MADE_FROM, LIST);
    assertEquals(
        "",
        CommandTestHooks.snapshotConfirmation(plan, same, planned),
        "the manifest already records it");
    var unnamed = new SiteState.Planned(PLAN, "f".repeat(64), when.toEpochMilli());
    assertEquals("", CommandTestHooks.snapshotConfirmation(plan, unnamed, moved));
    var rewritten = new SiteArtifacts.Plan(PLAN, when.plusSeconds(1), false, true, MADE_FROM, LIST);
    assertEquals(
        "",
        CommandTestHooks.snapshotConfirmation(rewritten, again, moved),
        "a manifest written since the confirmation is the later word");

    // The site has moved on again since the confirmation: the summary shows the manifest's
    // snapshot and judges the move by the confirmed one.
    var third =
        CommandTestHooks.stored("e".repeat(64), "manifest", when.plus(5, ChronoUnit.MINUTES));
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
            CommandTestHooks.snapshotConfirmation(plan, again, now),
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
    Path site = copyOneBoxSite();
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
    var preferences = new StudioPreferences(temporary.resolve("config/preferences.properties"));
    SiteStateStore.open(preferences.siteStatesDirectory(), site)
        .save(
            SiteState.empty()
                .withPlanned(
                    new SiteState.Planned(
                        PLAN,
                        CommandTestHooks.designFingerprint(site, designs),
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
        assertEquals(
            PlanDesignMatch.LEGACY_SOURCE.note()
                + " The plan and site name the same world snapshot and block list.",
            view.unavailableReason("plan.again"));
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
    Path site = copyOneBoxSite();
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
        assertEquals(PlanTestHooks.PLAN_DATES_CURRENT, view[0].unavailableReason("plan.again"));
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
      SwingUtilities.invokeAndWait(() -> assertOlderSnapshotActions(view[0]));

      awaitNote(view[0], "p-49bcd844 · Older world snapshot");

      // While the engine is stopped the plan cannot be made, and no button sits disabled under a
      // sentence that says to make one. It is back with the engine.
      state.set(LanguageServer.State.STOPPED);
      listeners.forEach(Runnable::run);
      awaitAgain(view[0], false);
      SwingUtilities.invokeAndWait(() -> assertOlderSnapshotWaitsForEngine(view[0]));
      state.set(LanguageServer.State.READY);
      listeners.forEach(Runnable::run);
      awaitAgain(view[0], true);

      // Back on the plan's snapshot, with another block list.
      used.set(MADE_FROM);
      list.set("e".repeat(64));
      listeners.forEach(Runnable::run);
      awaitLine(
          view[0], plain + " The site now uses another block list. Create a new plan to use it.");
      awaitNote(view[0], "p-49bcd844 · Another block list");
      SwingUtilities.invokeAndWait(
          () -> assertEquals(List.of("plan.again"), view[0].toolbarCommands()));

      // Losing the block list clears the comparison without claiming it matches the old input.
      list.set(null);
      listeners.forEach(Runnable::run);
      awaitLine(view[0], plain);
      awaitNote(view[0], "Plan p-49bcd844");
      awaitWarning(view[0], null);
      awaitAgain(view[0], false);
      SwingUtilities.invokeAndWait(() -> assertSiteInputsUnknown(view[0]));

      list.set(LIST);
      listeners.forEach(Runnable::run);
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(PlanTestHooks.PLAN_DATES_CURRENT, view[0].unavailableReason("plan.again"));
        assertEquals(List.of("plan.render", "server.apply"), view[0].toolbarCommands());
      });
    } finally {
      SwingUtilities.invokeAndWait(view[0]::dispose);
    }
  }

  private static void assertSiteInputsUnknown(WorkspaceView view) {
    String reason = view.unavailableReason(CommandFlow.PLAN);
    assertTrue(reason.startsWith(PlanDesignMatch.DATES.note()), reason);
    assertTrue(reason.contains("can’t confirm both the world snapshot and the block list"), reason);
    assertEquals("", view.planOutOfDateSentence(PLAN));
    assertFalse(view.primaryCommand(CommandFlow.PLAN));
    assertTrue(Buttons.acts((JButton) find(view.planPane(), "applyPlan")));
    view.run(CommandFlow.PLAN);
    assertEquals(reason, view.statusBar().message());
  }

  /// Each case modifies an independent copy of the plan and its stored inputs.
  private Path copyOneBoxSite() throws IOException {
    Path site = Files.createDirectory(temporary.toRealPath().resolve("site"));
    copyTree(Path.of("src/test/resources/contracts/plan-directory/one-box"), site);
    return site;
  }

  private static void copyTree(Path source, Path destination) throws IOException {
    try (var paths = Files.walk(source)) {
      for (Path path : paths.toList()) {
        Path target = destination.resolve(source.relativize(path));
        if (Files.isDirectory(path)) Files.createDirectories(target);
        else Files.copy(path, target);
      }
    }
  }

  /// All surfaces agree that the snapshot changed, while Apply can still check the server.
  private static void assertOlderSnapshotActions(WorkspaceView view) {
    assertNull(view.unavailableReason("plan.again"), "the plan can be made again");
    assertOlderSnapshotRow(view);
    assertEquals(List.of("plan.again"), view.toolbarCommands());
    assertTrue(view.primaryCommand("plan.again"));
    var again = (JButton) find(view, "selectedPlanAgain");
    assertTrue(again.getParent().isVisible() && Buttons.acts(again));
    assertEquals("Create plan…", again.getText());
    assertNull(view.unavailableReason("server.apply"));
    var warning = find(view.view3dPane().renders(), "renderPlanWarning");
    assertTrue(warning.isVisible());
    assertTrue(
        says(warning, "This plan was made from an older world snapshot than the site uses now."),
        "the render identifies the changed snapshot");
    assertFalse(says(warning, "The design changed"));
  }

  /// A stopped engine leaves the selected snapshot in place and Create plan waiting.
  private static void assertOlderSnapshotWaitsForEngine(WorkspaceView view) {
    assertEquals(PlanTestHooks.PLAN_NEEDS_ENGINE, view.unavailableReason("plan.again"));
    assertEquals(List.of(), view.toolbarCommands());
    assertEquals(PlanTestHooks.PLAN_NEEDS_ENGINE, view.toolbarWaitReason("plan.again"));
    assertOlderSnapshotRow(view);
    var line = ((JTextComponent) find(view, "selectedPlanSnapshotLine")).getText();
    assertTrue(line.contains("The site now uses a newer world snapshot"));
    assertTrue(
        line.endsWith(PLAN_AGAIN + " " + PlanTestHooks.PLAN_NEEDS_ENGINE),
        "the summary explains why the plan cannot be made now");
    // This site has no engine to start, so no button offers to.
    assertTrue(view.unavailableReason("language.restart") != null);
  }

  /// The accessible row identifies the snapshot discrepancy even when its marker must be short.
  private static void assertOlderSnapshotRow(WorkspaceView view) {
    var rows = (JList<?>) find(view, "planRecords");
    assertTrue(
        rows.getAccessibleContext()
            .getAccessibleChild(0)
            .getAccessibleContext()
            .getAccessibleName()
            .endsWith(". This plan was made from an older world snapshot than the site uses now."),
        "the plan's row says what is out of date");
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
    Path site = copyOneBoxSite();
    Files.setLastModifiedTime(
        site.resolve(".ae/plans").resolve(PLAN).resolve("manifest.json"),
        FileTime.from(Instant.now().minus(1, ChronoUnit.HOURS)));
    Files.writeString(site.resolve(".ae/snapshots").resolve(FETCHED_LATER + ".json"), "{}");
    var config = Files.createDirectories(root.resolve("config"));
    var preferences = new StudioPreferences(config.resolve("preferences.properties"));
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
          CommandTestHooks.loadDefaults(site, preferences, null, null, null, SiteState.empty());
      SwingUtilities.invokeAndWait(() -> {
        panel[0] =
            new MutationPanel(
                site,
                new MutationRuns(),
                MutationReview.Mode.APPLY,
                WorkspaceEngine.fixed(new Engine(exe)),
                MutationReview::capture);
        view.mutationFormForTest(panel[0]);
        WorldChangeTestHooks.open(panel[0], defaults);
      });
      awaitReview(panel[0], true);
      SwingUtilities.invokeAndWait(() -> {
        var notice = (JTextComponent) find(panel[0], "mutationPlanOutOfDate");
        assertTrue(notice.isVisible());
        assertTrue(
            notice.getText().startsWith(PlanDesignMatch.NEWER_FILES.note()), notice::getText);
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
              WorldChangeTestHooks.INPUTS_MOVED,
              ((JTextComponent) find(panel[0], "mutationSummary")).getText()));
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
  void anOlderPlanPointsToThePreferredPlanWhenThatOneIsCurrent() throws Exception {
    Path site = copyOneBoxSite();
    // An older plan of the same site, made from a snapshot the site has moved on from.
    String older = "p-4013f2f5601069e5";
    Path from =
        Path.of("src/test/resources/contracts/plan-directory/adopt-all-in-place/.ae/plans", older);
    copyTree(from, site.resolve(".ae/plans").resolve(older));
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
        assertEquals(PlanTestHooks.PLAN_DATES_CURRENT, view.unavailableReason("plan.again"));
        var rows = (JList<?>) find(view, "planRecords");
        assertEquals(2, rows.getModel().getSize());
        rows.setSelectedIndex(1);
      });
      String dateConcern = PlanDesignMatch.NEWER_FILES.note();
      awaitLine(
          view,
          dateConcern
              + " The site now uses another world snapshot, file modified "
              + Dates.format(when)
              + ". Review plan p-49bcd844.");
      SwingUtilities.invokeAndWait(() -> {
        var note = find(view.view3dPane(), "previewSourceState").getAccessibleContext();
        var description = note.getAccessibleDescription();
        assertTrue(description.contains(older), description);
        assertTrue(description.contains(dateConcern), description);
        assertTrue(description.contains("different world snapshot"), description);
        ((AbstractButton) find(view, "planDetailsDisclosure")).doClick(0);
        assertEquals(dateConcern, ((JTextComponent) find(view, "selectedPlanDesign")).getText());
      });
      // The render still explains the older plan while the summary offers the preferred plan.
      SwingUtilities.invokeAndWait(() -> view.view3dPane().renders().showPlan(older));
      awaitWarning(
          view,
          dateConcern
              + " This plan was made from a different world"
              + " snapshot than the site uses now.");
      SwingUtilities.invokeAndWait(() ->
          assertNull(view.unavailableReason("server.apply"), "the older plan can be applied"));
      SwingUtilities.invokeAndWait(() -> {
        var button = (JButton) find(view, "selectedPlanAgain");
        assertTrue(button.getParent().isVisible() && Buttons.acts(button));
        assertEquals("Open preferred plan", button.getText());
        button.doClick(0);
      });
      // The offered plan's summary has no reason to recommend another plan.
      awaitLine(view, "World snapshot file modified " + Dates.format(when) + ".");
      SwingUtilities.invokeAndWait(
          () -> assertFalse(find(view, "selectedPlanAgain").getParent().isVisible()));
      // The preferred plan's render has no warning either.
      SwingUtilities.invokeAndWait(() -> view.view3dPane().renders().showPlan(PLAN));
      awaitWarning(view, null);
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void restoredDesignBytesStillCountAsNewerFilesWhenOnlyDatesAreKnown() throws Exception {
    Path site = copyOneBoxSite();
    var design = site.resolve("floor.ae");
    var bytes = Files.readAllBytes(design);
    Files.writeString(design, "Temporary design text");
    Files.write(design, bytes);
    var afterCopy = Instant.now().plus(1, ChronoUnit.HOURS);
    Files.setLastModifiedTime(
        site.resolve(".ae/plans").resolve(PLAN).resolve("manifest.json"), FileTime.from(afterCopy));
    Files.setLastModifiedTime(design, FileTime.from(afterCopy.plus(1, ChronoUnit.MINUTES)));
    var view =
        open(
            site,
            new AtomicReference<>(MADE_FROM),
            new AtomicReference<>(LIST),
            new CopyOnWriteArrayList<>(),
            new AtomicReference<>(LanguageServer.State.READY));
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      awaitRow(view, ". " + PlanDesignMatch.NEWER_FILES.note());
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(PlanDesignMatch.NEWER_FILES, view.planFreshness().facts().design(PLAN));
        assertEquals(PlanOutOfDate.DESIGN_MAY_DIFFER, rowChip(view));
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  /// A rolled back plan says it can be applied again only while Apply would open for it and it is
  /// not out of date. Without an engine its Apply is disabled, and after a fetch it is from an
  /// older world snapshot: in both the row says so and the summary has no "can be applied again".
  @Test
  void aRolledBackPlanSaysItCanBeAppliedAgainOnlyWhenItCan() throws Exception {
    Path site = copyOneBoxSite();
    copyTree(Path.of("src/test/resources/contracts/receipt-store/rolled-back"), site);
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
        BlockedButtons.assertInert((AbstractButton) find(view, "applyPlan"));
        assertEquals(PlanTestHooks.ROLLED_BACK, rowChip(view));
        assertNoReapply(rowName(view));
        assertNoReapply(rolledBackSentence(view));
      });
      // With an engine Apply opens, and both say it can be applied again.
      SwingUtilities.invokeAndWait(() -> engines.use(new Engine(site.resolve("ae"))));
      awaitRow(view, name -> name.endsWith(". " + PlanTestHooks.APPLY_AGAIN));
      awaitRolledBack(view, line -> line.endsWith(" " + PlanTestHooks.APPLY_AGAIN));
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(Buttons.acts((AbstractButton) find(view, "applyPlan")));
        var chip = rowChip(view);
        assertTrue(
            chip.equals(PlanTestHooks.ROLLED_BACK_AGAIN) || chip.equals(PlanTestHooks.CAN_REAPPLY),
            chip);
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
      awaitRolledBack(view, line -> !line.contains(PlanTestHooks.APPLY_AGAIN));
      SwingUtilities.invokeAndWait(() -> {
        var chip = rowChip(view);
        assertTrue(chip.equals("Older snapshot") || chip.equals(PlanTestHooks.OUT_OF_DATE), chip);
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
    var rows = (JList<Object>) find(view, "planRecords");
    var row =
        (Container)
            rows.getCellRenderer()
                .getListCellRendererComponent(
                    rows, rows.getModel().getElementAt(0), 0, false, false);
    return ((JLabel) ((BorderLayout) row.getLayout()).getLayoutComponent(BorderLayout.EAST))
        .getText();
  }

  private static void assertNoReapply(String said) {
    assertFalse(said.contains("reapply") || said.contains("applied again"), said);
  }

  private static String rolledBackSentence(WorkspaceView view) {
    return ((JTextComponent) find(view, "selectedPlanRolledBack")).getText();
  }

  private static String rowName(WorkspaceView view) {
    return ((JList<?>) find(view, "planRecords"))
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
      StudioPreferences preferences)
      throws Exception {
    return open(site, used, list, listeners, state, preferences, WorkspaceEngine.none(), true);
  }

  private static WorkspaceView open(
      Path site,
      AtomicReference<String> used,
      AtomicReference<String> list,
      CopyOnWriteArrayList<Runnable> listeners,
      AtomicReference<LanguageServer.State> state,
      StudioPreferences preferences,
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
    var local =
        DemoSiteFixture.localWithFakeLanguage(
            site, language, List.of(Path.of("site.ae"), Path.of("floor.ae")));
    var runs = new MutationRuns();
    var view = new WorkspaceView[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      view[0] =
          WorkspaceView.of(local)
              .changeTheme(theme -> {})
              .preferences(preferences)
              .mutationRuns(runs)
              .engine(engines)
              .build();
      if (withEngine) engines.use(new Engine(site.resolve("ae")));
      view[0].setSize(1440, 900);
    });
    return view[0];
  }

  private static boolean says(Component root, String words) {
    if (root instanceof JLabel label && label.getText() != null && label.getText().contains(words))
      return true;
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
  private static void awaitRow(WorkspaceView view, Predicate<String> expected) throws Exception {
    long deadline = System.nanoTime() + 20_000_000_000L;
    var shown = new String[1];
    while (System.nanoTime() < deadline) {
      SwingUtilities.invokeAndWait(() -> {
        var rows = (JList<?>) find(view, "planRecords");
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
  private static void awaitRolledBack(WorkspaceView view, Predicate<String> expected)
      throws Exception {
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
    if (root instanceof JLabel label && label.getText() != null)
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
      SwingUtilities.invokeAndWait(
          () -> shown[0] = ((JLabel) find(view.view3dPane(), "previewSourceState")).getText());
      if (expected.equals(shown[0])) return;
      Thread.sleep(25);
    }
    fail("expected <" + expected + "> but the note over the plan says <" + shown[0] + ">");
  }
}
