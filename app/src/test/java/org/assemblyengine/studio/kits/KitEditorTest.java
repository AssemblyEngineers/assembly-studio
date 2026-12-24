package org.assemblyengine.studio.kits;

import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.event.ActionEvent;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import javax.imageio.ImageIO;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.documents.StudioDocument;
import org.assemblyengine.studio.extensions.SpanTypesFixture;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.ServeRefusal;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Prose;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/// The grid editor: it paints a kit section from the keyboard and round-trips it to its file,
/// through the engine's two kit requests or through a kit format only the test extension knows.
class KitEditorTest {
  private static final Path OUT =
      Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
  private static final String KIT = "kits/stone.testkit";
  // Both line endings and a lone carriage return, which the engine also counts as a line break.
  private static final String WALL =
      "# a wall\r\n# kept 🧱\rstone=s wood=w ~tie=t\r\n[wall]\r\n"
          + "🧱 |s.| right\r\nleft |.w| right\n\n# tail\n";

  @TempDir Path temporary;

  private enum PromptChange {
    BEFORE_ASKING,
    WHILE_ASKING,
    CLOSE_WHILE_ASKING
  }

  @Test
  void paintsASectionAndRoundTripsItToItsFile() throws Exception {
    try (var fixture = SpanTypesFixture.start(temporary.resolve("site"))) {
      var file = fixture.site.resolve(KIT);
      var before = Files.readString(file);
      var saved = new AtomicReference<CompletableFuture<Optional<String>>>();
      var editor = new KitEditor[1];
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(Theme.DARK);
        editor[0] = editor(fixture, format(fixture));
        var grid = editor[0].grid();
        assertFalse(editor[0].changed());
        // Down to the leg row, a leg in the middle by keyboard only.
        press(grid, "DOWN");
        press(grid, "DOWN");
        press(grid, "DOWN");
        press(grid, "RIGHT");
        press(grid, "RIGHT");
        press(grid, "RIGHT");
        press(grid, "4");
        assertEquals("Leg", editor[0].palette().getSelectedValue());
        press(grid, "SPACE");
        assertTrue(editor[0].changed());
        // Shift and an arrow move and paint, Delete empties the cell under the cursor.
        press(grid, "1");
        press(grid, "shift DOWN");
        press(grid, "RIGHT");
        press(grid, "RIGHT");
        press(grid, "DELETE");
        saved.set(editor[0].save());
        assertTrue(editor[0].saving(), "the file is written away from the event thread");
      });
      assertEquals(Optional.empty(), saved.get().get(10, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> assertFalse(editor[0].changed()));
      var after = Files.readString(file, StandardCharsets.UTF_8);
      var kit = format(fixture).read(after);
      var section = kit.sections().getFirst();
      assertEquals("deck_7", section.name());
      assertEquals(
          List.of(
              "barrier . . . . . barrier",
              "barrier surface surface surface surface surface barrier",
              "deck deck deck deck deck deck deck",
              ". leg . leg . leg .",
              ". leg . deck . . ."),
          rows(section));
      assertEquals(
          rows(format(fixture).read(before).sections().get(1)),
          rows(kit.sections().get(1)),
          "a section left alone is written as it was");
      for (var line : before.lines().toList())
        if (line.startsWith("#") || line.startsWith("blocks") || line.startsWith("fill"))
          assertTrue(after.lines().toList().contains(line), "kept: " + line);
    }
  }

  @Test
  void theSectionListChangesWhichSectionIsPaintedAndNothingSavesUntilAsked() throws Exception {
    try (var fixture = SpanTypesFixture.start(temporary.resolve("site"))) {
      var file = fixture.site.resolve(KIT);
      var before = Files.readString(file);
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(Theme.DARK);
        var format = format(fixture);
        var editor = editor(fixture, format);
        editor.sections().setSelectedIndex(1);
        editor.chooseFill("");
        editor.moveTo(1, 1);
        editor.paintCell();
        assertEquals("", editor.kit().sections().get(1).cell(1, 1));
      });
      assertEquals(before, Files.readString(file), "painting alone never writes the file");
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void showsTheGridPaletteAndOneBayInEveryTheme(Theme theme) throws Exception {
    try (var fixture = SpanTypesFixture.start(temporary.resolve("site"))) {
      var file = fixture.site.resolve(KIT);
      var text = Files.readString(file);
      var shot = new BufferedImage(960, 300, BufferedImage.TYPE_INT_RGB);
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        var editor = editor(fixture, format(fixture));
        editor.moveTo(2, 1);
        editor.chooseFill("surface");
        editor.setSize(shot.getWidth(), shot.getHeight());
        layout(editor);
        var g = shot.createGraphics();
        try {
          editor.paint(g);
        } finally {
          g.dispose();
        }
        var preview = named(editor, "kitPreview");
        assertNotNull(preview);
        assertTrue(preview.getWidth() > 0, "the bay preview is laid out");
        var at = SwingUtilities.convertPoint(preview, 0, 0, editor);
        var area = shot.getSubimage(at.x, at.y, preview.getWidth(), preview.getHeight());
        var canvas = StudioTheme.color("surface-canvas");
        var surface = StudioTheme.color("cad-role-2");
        // The deck's top shows Surface leaning toward the canvas, never a washed out tint.
        assertTrue(
            contains(area, KitEditor.shade(surface, canvas, KitEditor.TOP_SHADE).getRGB()),
            "the top faces are shaded from the theme's own colors");
        assertFalse(
            contains(area, surface.brighter().getRGB()),
            "no face is a lighter tint the theme doesn't name");
        assertTrue(
            contains(area, StudioTheme.color("accent").getRGB()),
            "the grid's cursor shows on the bay");
      });
      Files.createDirectories(OUT);
      ImageIO.write(
          shot,
          "png",
          OUT.resolve("kit-editor-" + theme.name().toLowerCase(Locale.ROOT) + ".png").toFile());
    }
  }

  @Test
  void theHeaderNamesTheCellByColumnAndRowAndSaysSavedOnlyAfterASave() throws Exception {
    try (var fixture = SpanTypesFixture.start(temporary.resolve("site"))) {
      var saved = new AtomicReference<CompletableFuture<Optional<String>>>();
      var editor = new KitEditor[1];
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(Theme.DARK);
        editor[0] = editor(fixture, format(fixture));
        var status = (JLabel) named(editor[0], "kitStatus");
        var cursor = (JLabel) named(editor[0], "kitCursor");
        assertEquals("", status.getText(), "a file just opened has nothing to report");
        assertEquals("Column 1, row 1: Barrier", cursor.getText());
        editor[0].moveTo(2, 1);
        assertEquals("Column 3, row 2: Surface", cursor.getText());
        assertEquals(
            "deck_7, column 3, row 2, Surface",
            editor[0].grid().getAccessibleContext().getAccessibleDescription());
        var help = (JComponent) named(editor[0], "kitHelp");
        assertTrue(
            help.getAccessibleContext().getAccessibleName().contains("0 chooses Empty"),
            "the help says how to choose the empty cell");
        assertEquals(
            named(editor[0], "kitPalette").getAlignmentX(),
            help.getAlignmentX(),
            "the help lines up with the palette");
        editor[0].paintCell();
        assertEquals("Not saved", status.getText());
        saved.set(editor[0].save());
      });
      assertEquals(Optional.empty(), saved.get().get(10, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(
          () -> assertEquals("Saved", ((JLabel) named(editor[0], "kitStatus")).getText()));
    }
  }

  @Test
  void aKitThatDoesNotReadBackAsPaintedIsNotSaved() throws Exception {
    try (var fixture = SpanTypesFixture.start(temporary.resolve("site"))) {
      var file = fixture.site.resolve(KIT);
      var before = Files.readString(file);
      var format = format(fixture);
      // A format that forgets the painting when it writes, so the written kit reads back unpainted.
      var forgetful =
          new Contributions.KitFormat() {
            @Override
            public String extension() {
              return format.extension();
            }

            @Override
            public Contributions.Kit read(String text) {
              return format.read(text);
            }

            @Override
            public String write(String original, Contributions.Kit kit) {
              return original + "# rewritten\n";
            }
          };
      var saved = new AtomicReference<CompletableFuture<Optional<String>>>();
      var editor = new KitEditor[1];
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(Theme.DARK);
        editor[0] = editor(fixture, forgetful);
        editor[0].chooseFill("leg");
        editor[0].moveTo(0, 0);
        editor[0].paintCell();
        saved.set(editor[0].save());
      });
      assertEquals(
          Optional.of(
              "The extension wrote a kit that doesn’t read back as painted. Nothing saved."),
          saved.get().get(10, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> assertTrue(editor[0].changed(), "the paint stays"));
      assertEquals(before, Files.readString(file), "nothing written");
    }
  }

  @Test
  void aKitFileChangedOnDiskIsNotOverwrittenUnasked() throws Exception {
    try (var fixture = SpanTypesFixture.start(temporary.resolve("site"))) {
      var file = fixture.site.resolve(KIT);
      var editor = new KitEditor[1];
      var asked = new ArrayList<Path>();
      var answer = new int[] {KitEditor.KEEP};
      var reloaded = new boolean[1];
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(Theme.DARK);
        editor[0] = editor(fixture, format(fixture));
        editor[0].onConflict(
            path -> {
              asked.add(path);
              return answer[0];
            },
            () -> reloaded[0] = true);
        editor[0].chooseFill("leg");
        editor[0].moveTo(0, 0);
        editor[0].paintCell();
      });
      // Someone else changes the kit after Studio opened it.
      var theirs = Files.readString(file) + "# their change\n";
      Files.writeString(file, theirs);
      var saved = new AtomicReference<CompletableFuture<Optional<String>>>();
      SwingUtilities.invokeAndWait(() -> saved.set(editor[0].save()));
      assertEquals(
          Optional.of(KIT + " changed on disk. Nothing saved; your painting is still open."),
          saved.get().get(10, TimeUnit.SECONDS));
      assertEquals(1, asked.size(), "the builder is asked");
      assertEquals(theirs, Files.readString(file), "their change is kept");
      SwingUtilities.invokeAndWait(() -> assertTrue(editor[0].changed()));

      answer[0] = KitEditor.RELOAD;
      SwingUtilities.invokeAndWait(() ->
          saved.set(
              editor[0]
                  .save()
                  .thenApply(outcome -> {
                    assertTrue(SwingUtilities.isEventDispatchThread());
                    assertFalse(editor[0].saving());
                    assertTrue(reloaded[0], "the host reopens the file before completion");
                    return outcome;
                  })));
      assertEquals(
          Optional.of("Reloaded " + KIT + " from disk."), saved.get().get(10, TimeUnit.SECONDS));
      assertTrue(reloaded[0], "the host reopens the file");
      assertEquals(theirs, Files.readString(file));

      answer[0] = KitEditor.OVERWRITE;
      SwingUtilities.invokeAndWait(() -> saved.set(editor[0].save()));
      assertEquals(Optional.empty(), saved.get().get(10, TimeUnit.SECONDS));
      var after = Files.readString(file);
      assertTrue(after.startsWith("# A hand-written kit"), after);
      assertTrue(after.contains("\nleg . . . . . barrier\n"), after);
      assertFalse(after.contains("# their change"), "overwritten only when asked to");
    }
  }

  @RepeatedTest(6)
  void overwriteMustNotReplaceASecondSaveDuringTheKitPrompt() throws Exception {
    try (var fixture = SpanTypesFixture.start(temporary.resolve("site"))) {
      var file = fixture.site.resolve(KIT);
      var original = Files.readString(file);
      var later = original + "# second writer\n";
      var editor = new KitEditor[1];
      var asked = new ArrayList<Path>();
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(Theme.DARK);
        editor[0] = editor(fixture, format(fixture));
        editor[0].chooseFill("leg");
        editor[0].moveTo(0, 0);
        editor[0].paintCell();
        editor[0].onConflict(
            path -> {
              asked.add(path);
              try {
                Files.writeString(file, later);
              } catch (IOException failure) {
                throw new UncheckedIOException(failure);
              }
              return KitEditor.OVERWRITE;
            },
            () -> {});
      });
      Files.writeString(file, original + "# first writer\n");
      var saved = new AtomicReference<CompletableFuture<Optional<String>>>();
      SwingUtilities.invokeAndWait(() -> saved.set(editor[0].save()));
      var result = saved.get().get(10, TimeUnit.SECONDS);
      assertEquals(later, Files.readString(file));
      assertEquals(1, asked.size());
      assertTrue(result.orElseThrow().contains("changed again"));
      SwingUtilities.invokeAndWait(() -> assertTrue(editor[0].changed()));
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void aFailingReloadFinishesTheSaveEvenIfTheHostClosesTheEditor(boolean closes) throws Exception {
    try (var fixture = SpanTypesFixture.start(temporary.resolve("site"))) {
      var file = fixture.site.resolve(KIT);
      var document = StudioDocument.openInSite(fixture.site, Path.of(KIT));
      var theirs = Files.readString(file) + "# disk edit\n";
      Files.writeString(file, theirs);
      var saved = new AtomicReference<CompletableFuture<Optional<String>>>();
      var unload = new AtomicReference<CompletableFuture<Optional<String>>>();
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(Theme.DARK);
        var editor = new KitEditor(document, KIT, format(fixture));
        editor.chooseFill("leg");
        editor.paintCell();
        editor.onConflict(
            path -> KitEditor.RELOAD,
            () -> {
              assertEquals(Optional.of("The kit is still saving."), editor.save().getNow(null));
              editor.moveTo(1, 0);
              editor.paintCell();
              unload.set(editor.saveOnUnload());
              if (closes) editor.releaseFormat();
              throw new IllegalStateException("Reopen failed");
            });
        saved.set(
            editor
                .save()
                .thenApply(outcome -> {
                  assertFalse(editor.saving());
                  assertTrue(editor.changed());
                  return outcome;
                }));
      });

      var failure = Optional.of("Studio couldn’t reload " + KIT + " from disk.");
      assertEquals(failure, saved.get().get(10, TimeUnit.SECONDS));
      assertEquals(failure, unload.get().get(10, TimeUnit.SECONDS));
      assertEquals(theirs, Files.readString(file));
    }
  }

  @Test
  void aSaveOnUnloadAsksEvenWhileASaveThatAsksNothingIsUnderWay() throws Exception {
    try (var fixture = SpanTypesFixture.start(temporary.resolve("site"))) {
      var file = fixture.site.resolve(KIT);
      var document = StudioDocument.openInSite(fixture.site, Path.of(KIT));
      var before = Files.readString(file);
      Files.writeString(file, before + "# disk edit\n");
      var asked = new AtomicInteger();
      var quiet = new AtomicReference<CompletableFuture<Optional<String>>>();
      var unload = new AtomicReference<CompletableFuture<Optional<String>>>();
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(Theme.DARK);
        var editor = new KitEditor(document, KIT, format(fixture));
        editor.chooseFill("leg");
        editor.paintCell();
        editor.onConflict(
            path -> {
              asked.incrementAndGet();
              return KitEditor.OVERWRITE;
            },
            () -> {});
        quiet.set(editor.saveWithoutAsking(() -> {}));
        unload.set(editor.saveOnUnload());
      });

      assertTrue(quiet.get().get(10, TimeUnit.SECONDS).isPresent());
      assertEquals(Optional.empty(), unload.get().get(10, TimeUnit.SECONDS));
      assertEquals(1, asked.get());
      assertEquals(
          before.replace("\nbarrier . . . . . barrier\n", "\nleg . . . . . barrier\n"),
          Files.readString(file));
    }
  }

  @ParameterizedTest
  @EnumSource(PromptChange.class)
  void aReloadAnswerCannotOutliveItsPrompt(PromptChange change) throws Exception {
    try (var fixture = SpanTypesFixture.start(temporary.resolve("site"))) {
      var file = fixture.site.resolve(KIT);
      var document = StudioDocument.openInSite(fixture.site, Path.of(KIT));
      var theirs = Files.readString(file) + "# disk edit\n";
      Files.writeString(file, theirs);
      var reloaded = new ArrayList<String>();
      var saved = new AtomicReference<CompletableFuture<Optional<String>>>();
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(Theme.DARK);
        var editor = new KitEditor(document, KIT, format(fixture));
        editor.chooseFill("leg");
        editor.paintCell();
        Runnable replace =
            () -> editor.onConflict(ignored -> KitEditor.RELOAD, () -> reloaded.add("replacement"));
        editor.onConflict(
            path -> {
              if (change == PromptChange.CLOSE_WHILE_ASKING) editor.releaseFormat();
              else replace.run();
              return KitEditor.RELOAD;
            },
            () -> reloaded.add("original"));
        saved.set(
            editor
                .save()
                .thenApply(outcome -> {
                  assertTrue(reloaded.isEmpty());
                  assertFalse(editor.saving());
                  assertTrue(editor.changed());
                  return outcome;
                }));
        if (change == PromptChange.BEFORE_ASKING) replace.run();
      });

      var message =
          change == PromptChange.CLOSE_WHILE_ASKING
              ? "Reopen " + KIT + " once its extension is on."
              : "Reopen " + KIT + " to read it from disk.";
      assertEquals(Optional.of(message), saved.get().get(10, TimeUnit.SECONDS));
      assertEquals(theirs, Files.readString(file));
    }
  }

  @RepeatedTest(6)
  void parallelConflictSavesUseOnlyTheirOwnDecisions() throws Exception {
    try (var fixture = SpanTypesFixture.start(temporary.resolve("site"))) {
      var file = fixture.site.resolve(KIT);
      var other = Files.copy(file, file.resolveSibling("brick.testkit"));
      var keepDocument = StudioDocument.openInSite(fixture.site, Path.of(KIT));
      var otherPath = fixture.site.relativize(other);
      var overwriteDocument = StudioDocument.openInSite(fixture.site, otherPath);
      var before = Files.readString(file);
      var theirs = before + "# disk edit\n";
      Files.writeString(file, theirs);
      Files.writeString(other, before + "# another disk edit\n");
      var kept = new AtomicReference<CompletableFuture<Optional<String>>>();
      var overwritten = new AtomicReference<CompletableFuture<Optional<String>>>();
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(Theme.DARK);
        var format = format(fixture);
        var keep = new KitEditor(keepDocument, KIT, format);
        var overwrite = new KitEditor(overwriteDocument, "kits/brick.testkit", format);
        keep.chooseFill("");
        keep.paintCell();
        overwrite.chooseFill("leg");
        overwrite.paintCell();
        keep.onConflict(path -> KitEditor.KEEP, () -> {});
        overwrite.onConflict(path -> KitEditor.OVERWRITE, () -> {});
        kept.set(
            keep.save()
                .thenApply(outcome -> {
                  assertFalse(keep.saving());
                  assertTrue(keep.changed());
                  return outcome;
                }));
        overwritten.set(
            overwrite
                .save()
                .thenApply(outcome -> {
                  assertFalse(overwrite.saving());
                  assertFalse(overwrite.changed());
                  return outcome;
                }));
        assertTrue(keep.saving());
        assertTrue(overwrite.saving());
      });

      assertEquals(
          Optional.of(KIT + " changed on disk. Nothing saved; your painting is still open."),
          kept.get().get(10, TimeUnit.SECONDS));
      assertEquals(Optional.empty(), overwritten.get().get(10, TimeUnit.SECONDS));
      assertEquals(theirs, Files.readString(file));
      assertEquals(
          before.replace("\nbarrier . . . . . barrier\n", "\nleg . . . . . barrier\n"),
          Files.readString(other));
    }
  }

  @Test
  void aPaintedCellChangesOnlyItsLetterInTheText() throws Exception {
    var engine = new FakeKitEngine();
    var grid = wall(engine);
    onEdt(() -> {
      assertEquals(3, grid.editor.palette().getModel().getSize() - 1, "roles, then braces");
      assertEquals("tie", grid.editor.palette().getModel().getElementAt(2));
      assertEquals("", ((JLabel) named(grid.editor, "kitStatus")).getText());
      grid.editor.chooseFill("tie");
      grid.editor.moveTo(1, 0);
      grid.editor.paintCell();
      assertEquals("tie", grid.editor.kit().sections().getFirst().cell(1, 0), "at once");
      return null;
    });
    await(() -> !grid.kit.pending() && grid.kit.current());
    onEdt(() -> {
      assertEquals(WALL.replace("|s.|", "|st|"), grid.text());
      assertTrue(grid.editor.changed());
      assertEquals("Not saved", ((JLabel) named(grid.editor, "kitStatus")).getText());
      return null;
    });
    assertEquals(1, engine.paints().size());
  }

  @Test
  void aPaintTheEngineReadsDifferentlyIsNotApplied() throws Exception {
    var engine = new FakeKitEngine();
    engine.paintSomethingElse();
    assertEquals(
        "The engine reads the painted kit differently from your painting. Nothing was painted.",
        refusedStroke(engine));
  }

  @Test
  void aPaintThatChangesTheLegendIsNotApplied() throws Exception {
    var engine = new FakeKitEngine();
    engine.reletterPaints();
    assertEquals(
        "The engine reads the painted kit differently from your painting. Nothing was painted.",
        refusedStroke(engine));
  }

  @Test
  void aPaintWithNoLetterLeftSaysWhichPaintHasNone() throws Exception {
    var engine = new FakeKitEngine();
    engine.refusePaints(new ServeRefusal(-32803, "No letter left", Map.of("paint", "tie")));
    assertEquals(
        "The legend already uses all 26 letters, so tie can’t have one. Free a letter in the"
            + " legend, in the kit’s text. Nothing was painted.",
        refusedStroke(engine));
  }

  @Test
  void nothingIsPaintedWhileTheEngineStarts() throws Exception {
    var engine = new FakeKitEngine();
    var grid = wall(engine);
    onEdt(() -> {
      engine.state(LanguageServer.State.RELOADING);
      return null;
    });
    onEdt(() -> {
      paintFirst(grid.editor);
      assertEquals("stone", grid.editor.kit().sections().getFirst().cell(0, 0));
      assertEquals(
          "The engine is starting. Painting waits for it.",
          ((JLabel) named(grid.editor, "kitStatus")).getText());
      assertFalse(grid.editor.changed());
      return null;
    });
    assertTrue(engine.paints().isEmpty());
  }

  @Test
  void aReplyFromAReplacedConnectionIsNotApplied() throws Exception {
    var engine = new FakeKitEngine();
    var grid = wall(engine);
    engine.hold();
    onEdt(() -> {
      paintFirst(grid.editor);
      engine.state(LanguageServer.State.STOPPED);
      return null;
    });
    onEdt(() -> {
      engine.state(LanguageServer.State.READY);
      return null;
    });
    engine.release();
    onEdt(() -> {
      assertEquals(WALL, grid.text());
      assertFalse(grid.editor.changed());
      assertEquals("stone", grid.editor.kit().sections().getFirst().cell(0, 0));
      assertEquals(
          "The engine stopped. Nothing was painted.",
          ((JLabel) named(grid.editor, "kitStatus")).getText());
      return null;
    });
  }

  @Test
  void aReadAnsweredAfterARestartIsDropped() throws Exception {
    var engine = new FakeKitEngine();
    var kits = new EngineKits(engine.server());
    engine.hold();
    var reading = onEdt(() -> kits.read("stone=s\n"));
    engine.state(LanguageServer.State.STOPPED);
    engine.state(LanguageServer.State.READY);
    engine.release();
    var failure = assertThrows(ExecutionException.class, () -> reading.get(10, TimeUnit.SECONDS));
    assertInstanceOf(LanguageServer.EngineRestartedException.class, failure.getCause());
  }

  @Test
  void aStrokeAnsweredAfterItsTabClosedGoesNowhere() throws Exception {
    var engine = new FakeKitEngine();
    var grid = wall(engine);
    engine.hold();
    onEdt(() -> {
      paintFirst(grid.editor);
      grid.kit.close();
      return null;
    });
    engine.release();
    onEdt(() -> {
      assertEquals(WALL, grid.text());
      assertFalse(grid.kit.pending());
      return null;
    });
  }

  @Test
  void aGridWhoseDocumentClosedTakesTheCellBackAndSaysWhy() throws Exception {
    var grid = wall(new FakeKitEngine());
    onEdt(() -> {
      grid.kit.close();
      paintFirst(grid.editor);
      assertEquals("stone", grid.editor.kit().sections().getFirst().cell(0, 0));
      assertFalse(grid.editor.changed());
      assertEquals(
          "The kit’s tab was closed. Nothing was painted.",
          ((JLabel) named(grid.editor, "kitStatus")).getText());
      assertEquals(WALL, grid.text());
      return null;
    });
  }

  @Test
  void aReadOnlyKitTakesNoPaintAndSaysWhy() throws Exception {
    var engine = new FakeKitEngine();
    Files.writeString(temporary.resolve("wall.aekit"), WALL);
    var grid =
        TextGrid.open(
            engine.server(), temporary.resolve("wall.aekit"), WALL, "It is in a library.");
    onEdt(() -> {
      var editor = grid.editor;
      var before = editor.kit();
      editor.chooseFill("wood");
      editor.moveTo(1, 0);
      editor.paintCell();
      press(editor.grid(), "SPACE");
      assertEquals(before, editor.kit());
      assertFalse(editor.changed());
      assertFalse(named(editor, "kitSave").isVisible());
      assertFalse(editor.palette().isEnabled());
      assertEquals("Read-only", ((JLabel) named(editor, "kitStatus")).getText());
      assertNotNull(named(editor, "kitReadOnly"));
      return null;
    });
    assertTrue(engine.paints().isEmpty());
  }

  @Test
  void aLongBayIsDrawnInPartAndSaysSo() throws Exception {
    var engine = new FakeKitEngine();
    engine.bay(200_000);
    var editor = wall(engine).editor;
    onEdt(() -> {
      var note = (Prose) named(editor, "kitBayNote");
      assertTrue(note.isVisible());
      assertEquals("The preview shows 16 of this bay’s 200,000 cells.", note.getText());
      editor.setSize(1200, 300);
      layout(editor);
      var image = new BufferedImage(1200, 300, BufferedImage.TYPE_INT_ARGB);
      editor.paint(image.createGraphics());
      return null;
    });
    assertEquals(16, KitEditor.repeatsDrawn(section(4, 200_000)));
    assertEquals(3, KitEditor.repeatsDrawn(section(4, 3)));
    assertEquals(3, KitEditor.repeatsDrawn(section(5_000, 200_000)), "a large section");
    assertEquals(1, KitEditor.repeatsDrawn(section(40_000, 200_000)));
  }

  @Test
  void aShortBayIsDrawnWholeWithNoNote() throws Exception {
    var engine = new FakeKitEngine();
    engine.bay(16);
    var editor = wall(engine).editor;
    onEdt(() -> {
      assertFalse(named(editor, "kitBayNote").isVisible());
      return null;
    });
  }

  @Test
  void aBayPastWhatStudioCanHoldSaysSoInPlaceOfTheReply() throws Exception {
    var engine = new FakeKitEngine();
    engine.bay(3_000_000_000L);
    var kits = new EngineKits(engine.server());
    var reading = onEdt(() -> kits.read(WALL)).get(10, TimeUnit.SECONDS);
    assertEquals(
        new EngineKits.TooLarge(
            "The section wall has a bay of 3000000000 cells, which is more than Studio can show."),
        reading);
  }

  @Test
  void aGridTakesNoPaintOnceClosedOrWhileItsTextTakesNoEdits() throws Exception {
    var engine = new FakeKitEngine();
    var locked = wall(engine);
    var closed = wall(engine);
    onEdt(() -> {
      locked.locked = "This file takes no edits now.";
      paintFirst(locked.editor);
      assertFalse(locked.editor.changed());
      assertEquals(
          "This file takes no edits now.", ((JLabel) named(locked.editor, "kitStatus")).getText());
      locked.locked = null;
      paintFirst(locked.editor);
      assertTrue(locked.editor.changed());
      closed.editor.releaseFormat();
      paintFirst(closed.editor);
      assertFalse(closed.editor.changed());
      assertEquals("stone", closed.editor.kit().sections().getFirst().cell(0, 0));
      return null;
    });
  }

  private static Contributions.Section section(int cells, int bay) {
    return new Contributions.Section("wall", cells, 1, bay, Collections.nCopies(cells, "stone"));
  }

  // What the grid says of a stroke the engine gave no text for.
  private String refusedStroke(FakeKitEngine engine) throws Exception {
    var grid = wall(engine);
    onEdt(() -> paintFirst(grid.editor));
    await(() -> !grid.kit.pending());
    return onEdt(() -> {
      assertEquals(WALL, grid.text(), "nothing applied");
      assertFalse(grid.editor.changed());
      assertEquals("stone", grid.editor.kit().sections().getFirst().cell(0, 0), "the grid returns");
      return ((JLabel) named(grid.editor, "kitStatus")).getText();
    });
  }

  private static void await(BooleanSupplier settled) throws Exception {
    var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (!onEdt(settled::getAsBoolean)) {
      assertTrue(System.nanoTime() < deadline, "the grid did not settle");
      Thread.sleep(5);
    }
  }

  private static KitEditor paintFirst(KitEditor editor) {
    editor.chooseFill("wood");
    editor.moveTo(0, 0);
    editor.paintCell();
    return editor;
  }

  private TextGrid wall(FakeKitEngine engine) throws Exception {
    Files.writeString(temporary.resolve("wall.aekit"), WALL);
    return TextGrid.open(engine.server(), temporary.resolve("wall.aekit"), WALL, null);
  }

  private static KitEditor editor(SpanTypesFixture fixture, Contributions.KitFormat format) {
    try {
      return new KitEditor(StudioDocument.openInSite(fixture.site, Path.of(KIT)), KIT, format);
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
  }

  private static Contributions.KitFormat format(SpanTypesFixture fixture) {
    var format = new Contributions.KitFormat[1];
    Runnable read = () -> format[0] = fixture.context.kitFormat().orElseThrow();
    if (SwingUtilities.isEventDispatchThread()) read.run();
    else
      try {
        SwingUtilities.invokeAndWait(read);
      } catch (Exception failure) {
        throw new IllegalStateException(failure);
      }
    return format[0];
  }

  private static boolean contains(BufferedImage image, int color) {
    for (int y = 0; y < image.getHeight(); y++)
      for (int x = 0; x < image.getWidth(); x++) if (image.getRGB(x, y) == color) return true;
    return false;
  }

  private static List<String> rows(Contributions.Section section) {
    var rows = new ArrayList<String>();
    for (int row = 0; row < section.height(); row++) {
      var words = new ArrayList<String>();
      for (int column = 0; column < section.width(); column++) {
        var cell = section.cell(column, row);
        words.add(cell.isEmpty() ? "." : cell);
      }
      rows.add(String.join(" ", words));
    }
    return rows;
  }

  private static void press(JComponent component, String key) {
    var binding = component.getInputMap().get(KeyStroke.getKeyStroke(key));
    assertNotNull(binding, key);
    component.getActionMap().get(binding).actionPerformed(new ActionEvent(component, 0, key));
  }

  private static Component named(Component component, String name) {
    if (name.equals(component.getName())) return component;
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var found = named(child, name);
        if (found != null) return found;
      }
    return null;
  }

  private static void layout(Component component) {
    component.doLayout();
    if (component instanceof Container container)
      for (var child : container.getComponents()) layout(child);
  }
}
