package org.assemblyengine.studio.kits;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.lsp.EngineWaits;
import org.assemblyengine.studio.lsp.LiveLanguageServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The changes of a kit other than painting, placed in its text and read by the pinned engine.
class KitChangeEngineTest {
  private static final String PLAIN =
      """
      # The look of a wall.
      kit wall {
      \tlegend = { s = stone } # one paint
      \tversion = 1
      \troles = { stone = "minecraft:stone" }
      }

      brace rail {
        flat = "minecraft:stone_slab"
        gentle = "minecraft:stone_slab"
        diagonal = "minecraft:stone_stairs[facing=east]"
        steep = "minecraft:stone"
      }

      section low { # the low one
        at = [0, 1] # the path
        bay = 2
        rows = [ "s.", # top
          "ss" ]
      }

      part post {
        cells = [ { at = [0, 0, 0] role = stone } ]
      }
      """;

  @TempDir Path temporary;
  private LiveLanguageServer engine;

  @BeforeEach
  void start() throws IOException, InterruptedException {
    var ae = TestEngine.runtime().resolve("ae");
    assumeTrue(Files.isExecutable(ae), "pinned runtime not present at " + ae);
    var root = temporary.toRealPath();
    FakeKitEngine.writeSite(root, PLAIN);
    engine = new LiveLanguageServer(List.of(ae.toString(), "serve"), root);
    EngineWaits.awaitReady(engine);
  }

  @AfterEach
  void stop() {
    if (engine != null) engine.close();
  }

  @Test
  void eachChangeReadsAsItWasMeantAndIsOneStepOfTheText() throws Exception {
    var tab = tab(PLAIN);

    change(tab, "New section", KitChanges.newSection("high", 3, 2, new KitDetails.Spot(1, 1), 1));
    change(tab, "Duplicate section", KitChanges.duplicateSection("low", "wide", 2, 2));
    change(tab, "Rename section", KitChanges.renameSection("wide", "deck"));
    change(tab, "Add role", KitChanges.addRole("lamp", "minecraft:lantern[hanging=true]"));
    var kit = read(tab).kit();
    assertEquals(
        List.of("low", "deck", "high"),
        kit.sections().stream().map(Contributions.Section::name).toList());
    assertEquals(
        List.of("stone", "lamp", "rail"),
        kit.fills().stream().map(Contributions.Fill::id).toList());
    change(tab, "Delete section", KitChanges.deleteSection("low"));
    change(tab, "Delete section", KitChanges.deleteSection("deck"));
    change(tab, "Delete section", KitChanges.deleteSection("high"));

    assertEquals(List.of(), read(tab).kit().sections());
    var changed = onEdt(tab::text);
    for (var comment : List.of("# the low one", "# the path", "# top", "# one paint"))
      assertTrue(changed.contains(comment), comment + " in " + changed);
    for (int step = 0; step < 7; step++)
      onEdt(() -> {
        tab.text.area().undoLastAction();
        return null;
      });
    awaitState(() -> PLAIN.equals(tab.text()), "seven undos to give the first text back");
  }

  @Test
  void theFirstSectionAndRoleOfAnEmptyKitReadWithNoFinding() throws Exception {
    var tab = tab(KitChanges.emptyKit("blank"));

    var empty = read(tab);
    assertEquals(List.of(), empty.kit().sections());
    assertEquals(List.of(), empty.kit().fills());
    change(tab, "New section", KitChanges.newSection("deck", 5, 2, new KitDetails.Spot(2, 1), 1));
    change(tab, "Add role", KitChanges.addRole("stone", "minecraft:stone"));

    var grids = read(tab);
    assertEquals(10, grids.kit().sections().getFirst().cells().size());
    assertEquals(1, grids.kit().fills().size());
  }

  @Test
  void aKitEndedByCarriageReturnsIsChangedAndRead() throws Exception {
    var tab = tab(PLAIN.replace("\n", "\r\n"));

    change(tab, "New section", KitChanges.newSection("high", 2, 2, new KitDetails.Spot(0, 0), 1));
    change(tab, "Add role", KitChanges.addRole("lamp", "minecraft:lantern"));
    change(tab, "Duplicate section", KitChanges.duplicateSection("low", "wide", 2, 2));
    change(tab, "Delete section", KitChanges.deleteSection("wide"));

    var changed = onEdt(tab::text);
    assertEquals(
        changed.chars().filter(each -> each == '\n').count(),
        changed.split("\r\n", -1).length - 1,
        changed);
  }

  @Test
  void aChangeThatCannotBeMadeLeavesTheTextAndSaysWhy() throws Exception {
    var tab = tab(PLAIN);

    assertEquals(
        "The kit already has a section called low.",
        refused(tab, KitChanges.newSection("low", 1, 1, new KitDetails.Spot(0, 0), 1)));
    assertEquals(
        "The kit already has a role or a brace called rail.",
        refused(tab, KitChanges.addRole("rail", "minecraft:stone")));
    assertEquals(
        "The kit no longer has a section called gone.",
        refused(tab, KitChanges.deleteSection("gone")));
    // A cell on the path outside the grid is a finding of the engine's.
    var outside = refused(tab, KitChanges.newSection("off", 2, 2, new KitDetails.Spot(2, 0), 1));
    assertTrue(outside.startsWith("The engine doesn’t read the changed kit: "), outside);
    // An edit that reads well and does something else is refused too.
    var other =
        refused(
            tab,
            before ->
                KitDocument.Rewrite.of(
                    KitSource.rename(before.text(), "low", "other").orElseThrow(),
                    grids -> false,
                    new KitDocument.Subject("section", "low", "other")));
    assertEquals("The engine reads the changed kit differently from the change.", other);
    tab.locked = "This file is read-only.";
    assertEquals("This file is read-only.", refused(tab, KitChanges.renameSection("low", "other")));
    assertEquals(PLAIN, onEdt(tab::text));

    var broken = tab("kit k {");
    assertEquals(KitDocument.NO_KIT, refused(broken, KitChanges.deleteSection("low")));
  }

  @Test
  void aCopyOfAnotherSizeReadsWithItsCellsAboutTheCellOnThePath() throws Exception {
    var tab =
        tab(
            """
            kit k {
              version = 1
              roles = { stone = "minecraft:stone" }
              legend = { s = stone }
            }

            section low {
              bay = 1
              at = [1, 1]
              rows = [
                "s..", # top
                ".ss"
              ]
            }
            """);

    change(tab, "Duplicate section", KitChanges.duplicateSection("low", "wide", 6, 3));
    change(tab, "Duplicate section", KitChanges.duplicateSection("low", "thin", 1, 2));

    var read = read(tab);
    var wide = read.kit().sections().get(2);
    var s = "stone";
    assertEquals("wide", wide.name());
    assertEquals(
        List.of("", s, "", "", "", "", "", "", s, s, "", "", "", "", "", "", "", ""), wide.cells());
    assertEquals(new KitDetails.Spot(2, 1), read.details().spots().get(2));
    var thin = read.kit().sections().get(1);
    assertEquals(List.of("", s), thin.cells());
    assertEquals(new KitDetails.Spot(0, 1), read.details().spots().get(1));

    var low = read.kit().sections().getFirst();
    var at = read.details().spots().getFirst();
    assertEquals(0, KitChanges.lost(low, 6, 3));
    assertEquals(2, KitChanges.lost(low, 1, 2));
    assertEquals(2, KitChanges.lost(low, 3, 1));
    var before = onEdt(tab::text);
    for (var size : List.of(new int[] {3, 1}, new int[] {1, 1})) {
      assertEquals(Optional.empty(), KitChanges.moved(low, at, size[0], size[1]));
      assertEquals(
          "This size cuts off the cell the path runs through, in column 2, row 2 of low.",
          refused(tab, KitChanges.duplicateSection("low", "cut", size[0], size[1])));
    }
    assertEquals(before, onEdt(tab::text));
  }

  @Test
  void aChangeAsAStrokeIsPaintedWaitsForItAndIsPlannedOnItsText() throws Exception {
    var tab = tab(PLAIN);
    var done =
        onEdt(() -> {
          tab.kit.paint(
              new KitDocument.Stroke(
                  "low", 2, 2, java.util.Map.of(1, new KitDocument.Change("", "stone"))));
          return tab.kit.change(
              "Duplicate section", () -> true, KitChanges.duplicateSection("low", "wide", 2, 2));
        });

    assertEquals(Optional.empty(), done.get(30, TimeUnit.SECONDS));
    var sections = read(tab).kit().sections();
    assertEquals(List.of("stone", "stone", "stone", "stone"), sections.get(1).cells());
  }

  @Test
  void textTypedWhileTheEngineReadsTheChangeStays() throws Exception {
    var tab = tab(PLAIN);

    var refusal =
        refused(
            tab,
            before -> {
              var planned = KitChanges.deleteSection("low").apply(before);
              tab.text.area().append("# typed meanwhile\n");
              return planned;
            });

    assertEquals("The text changed while the engine read it. Try again.", refusal);
    assertEquals(PLAIN + "# typed meanwhile\n", onEdt(tab::text));
  }

  @Test
  void aTabThatClosedTakesNoChange() throws Exception {
    var tab = tab(PLAIN);

    var refusal =
        refused(
            tab,
            before -> {
              var planned = KitChanges.deleteSection("low").apply(before);
              tab.kit.close();
              return planned;
            });

    assertEquals("The kit’s tab was closed.", refusal);
    assertEquals(PLAIN, onEdt(tab::text));
  }

  @Test
  void aChangeThatWouldAlterAnotherPartOrCommentIsRefused() throws Exception {
    var tab = tab(PLAIN);
    int part = PLAIN.indexOf("part post");
    for (var lost :
        List.of(
            new KitPainting.Edit(part, PLAIN.length(), ""),
            new KitPainting.Edit(0, PLAIN.indexOf("kit wall"), ""))) {
      var refusal =
          refused(
              tab,
              before -> {
                var planned = KitChanges.deleteSection("low").apply(before);
                var edits = new ArrayList<>(planned.edits());
                edits.add(lost);
                edits.sort(Comparator.comparingInt(KitPainting.Edit::start));
                // A reading that says nothing of parts or comments is satisfied.
                return KitDocument.Rewrite.of(edits, grids -> true, planned.subject());
              });
      assertEquals(KitDocument.SPILLED, refusal);
    }
    assertEquals(PLAIN, onEdt(tab::text));
  }

  @Test
  void eachPartOfAChangeIsHeldToTheEnginesReading() throws Exception {
    var tab = tab(PLAIN);
    var before = new KitDocument.InText(PLAIN, read(tab));

    var renamed = KitChanges.renameSection("low", "deck").apply(before);
    var after = EngineKits.edited(PLAIN, renamed.edits());
    assertTrue(renamed.meant().test(reading(after)));
    for (var other :
        List.of(
            after.replace("at = [0, 1]", "at = [1, 1]"),
            after.replace("legend = { s = stone }", "legend = { s = stone q = rail }"),
            after.replace("stone = \"minecraft:stone\"", "stone = \"minecraft:andesite\"")))
      assertFalse(renamed.meant().test(reading(other)), other);

    var role = KitChanges.addRole("lamp", "minecraft:lantern").apply(before);
    var added = EngineKits.edited(PLAIN, role.edits());
    assertTrue(role.meant().test(reading(added)));
    for (var other :
        List.of(
            added.replace("minecraft:lantern", "minecraft:torch"),
            added.replace("lamp =", "torch ="),
            added.replace("rows = [ \"s.\"", "rows = [ \"ss\"")))
      assertFalse(role.meant().test(reading(other)), other);
  }

  @Test
  void aSectionIsDeletedFromATextOfMixedLineEnds() throws Exception {
    var head =
        "kit k {\r\n  version = 1\r\n  roles = {}\r\n  legend = {}\r\n}\r\n"
            + "# keep this in step with bridges.ae\n";
    var tab =
        tab(head + "\nsection low {\r\n  bay = 1\r\n  at = [0, 0]\r\n  rows = [\".\"]\r\n}\r\n");

    change(tab, "Delete section", KitChanges.deleteSection("low"));

    assertEquals(head, onEdt(tab::text));
  }

  @Test
  void aChangeCalledOffBeforeTheEngineAnswersIsNotMade() throws Exception {
    var tab = tab(PLAIN);

    var done =
        onEdt(() -> tab.kit.change("Delete section", () -> false, KitChanges.deleteSection("low")));

    assertEquals(Optional.of("Nothing was changed."), done.get(30, TimeUnit.SECONDS));
    assertEquals(PLAIN, onEdt(tab::text));
  }

  @Test
  void aRoleAddedToAGridThatIsOpenGetsItsRowInThePalette() throws Exception {
    var tab = TextGrid.open(engine, temporary.resolve("data/kits/wall.aekit"), PLAIN, null);

    change(tab, "Add role", KitChanges.addRole("lamp", "minecraft:lantern"));

    onEdt(() -> {
      tab.editor.chooseFill("lamp");
      tab.editor.moveTo(0, 0);
      tab.editor.paintCell();
      return null;
    });
    awaitState(() -> tab.text().contains("= lamp"), "the new role to be painted");
  }

  private TextGrid tab(String text) throws Exception {
    return TextGrid.document(engine, temporary.resolve("data/kits/wall.aekit"), text);
  }

  private static void change(
      TextGrid tab, String step, Function<KitDocument.InText, KitDocument.Rewrite> plan)
      throws Exception {
    var done = onEdt(() -> tab.kit.change(step, () -> true, plan));
    assertEquals(Optional.empty(), done.get(30, TimeUnit.SECONDS), step);
  }

  private static String refused(
      TextGrid tab, Function<KitDocument.InText, KitDocument.Rewrite> plan) throws Exception {
    var done = onEdt(() -> tab.kit.change("Change", () -> true, plan));
    return done.get(30, TimeUnit.SECONDS).orElse("made");
  }

  private EngineKits.Grids read(TextGrid tab) throws Exception {
    return reading(onEdt(tab::text));
  }

  private EngineKits.Grids reading(String text) throws Exception {
    var reading = onEdt(() -> new EngineKits(engine).read(text)).get(30, TimeUnit.SECONDS);
    return (EngineKits.Grids) reading;
  }
}
