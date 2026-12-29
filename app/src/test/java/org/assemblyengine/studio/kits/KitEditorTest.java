package org.assemblyengine.studio.kits;

import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.event.ActionEvent;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.ServeRefusal;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Prose;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// The grid editor: it paints a kit section into the kit's text, through the engine's two kit
/// requests.
class KitEditorTest {
  private static final Path OUT =
      Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
  // Both line endings and a lone carriage return, which the engine also counts as a line break.
  private static final String WALL =
      "# a wall\r\n# kept 🧱\rstone=s wood=w ~tie=t\r\n[wall]\r\n"
          + "🧱 |s.| right\r\nleft |.w| right\n\n# tail\n";

  @TempDir Path temporary;

  @Test
  void theKeyboardPaintsAndEmptiesCellsAndTheRestOfTheTextStays() throws Exception {
    var source =
        "# a wall\nstone=s wood=w\n[wall]\none |s..| right\ntwo |...| right\n"
            + "[post]\none |w| right\n";
    var file = temporary.resolve("wall.aekit");
    Files.writeString(file, source);
    var grid = TextGrid.open(new FakeKitEngine().server(), file, source, null);
    onEdt(() -> {
      var cells = grid.editor.grid();
      press(cells, "DOWN");
      press(cells, "RIGHT");
      press(cells, "2");
      assertEquals("wood", grid.editor.palette().getSelectedValue());
      press(cells, "SPACE");
      // Shift and an arrow move and paint.
      press(cells, "1");
      press(cells, "shift RIGHT");
      press(cells, "UP");
      press(cells, "ENTER");
      press(cells, "LEFT");
      press(cells, "LEFT");
      press(cells, "DELETE");
      press(cells, "0");
      assertEquals("Empty", grid.editor.palette().getSelectedValue());
      return null;
    });
    await(() -> !grid.kit.pending() && grid.kit.current());
    onEdt(() -> {
      assertEquals(source.replace("|s..|", "|..s|").replace("|...|", "|.ws|"), grid.text());
      return null;
    });
    assertEquals(source, Files.readString(file), "painting alone never writes the file");
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void showsTheGridPaletteAndOneBayInEveryTheme(Theme theme) throws Exception {
    var editor = wall(new FakeKitEngine()).editor;
    var shot = new BufferedImage(960, 300, BufferedImage.TYPE_INT_RGB);
    onEdt(() -> {
      StudioTheme.install(theme);
      SwingUtilities.updateComponentTreeUI(editor);
      editor.moveTo(1, 0);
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
      var stone = StudioTheme.color("kit-paint-1");
      // The top face shows the paint leaning toward the canvas, never a washed out tint.
      assertTrue(
          contains(area, KitEditor.shade(stone, canvas, KitEditor.TOP_SHADE).getRGB()),
          "the top faces are shaded from the theme's own colors");
      assertFalse(
          contains(area, stone.brighter().getRGB()),
          "no face is a lighter tint the theme doesn't name");
      assertTrue(
          contains(area, StudioTheme.color("accent").getRGB()),
          "the grid's cursor shows on the bay");
      return null;
    });
    Files.createDirectories(OUT);
    ImageIO.write(
        shot,
        "png",
        OUT.resolve("kit-editor-" + theme.name().toLowerCase(Locale.ROOT) + ".png").toFile());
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
      closed.editor.release();
      paintFirst(closed.editor);
      assertFalse(closed.editor.changed());
      assertEquals("stone", closed.editor.kit().sections().getFirst().cell(0, 0));
      return null;
    });
  }

  @Test
  void aGridKeepsTheTextItShowsWhileAFailedReadIsTriedAgain() throws Exception {
    var engine = new FakeKitEngine();
    var grid = wall(engine);
    engine.unreadable("ae/workspace/kit", new StackOverflowError());
    onEdt(() -> {
      grid.text.area().insert("# more\n", 0);
      return null;
    });
    await(() -> grid.kit.failure() != null);
    engine.hold();
    onEdt(() -> {
      var shown = grid.editor.text();
      grid.kit.retry();
      assertEquals(shown, grid.editor.text());
      return null;
    });
  }

  @Test
  void aGridOpenedOnAFailedReadShowsItsLastReadingWhileTryAgainReads() throws Exception {
    var engine = new FakeKitEngine();
    var view = openedOnAFailedRead(engine);
    onEdt(() -> {
      ((JButton) named(view, "kitRetry")).doClick();
      assertEquals(WALL, view.editor().text());
      return null;
    });
  }

  @Test
  void aGridOpenedOnAFailedReadShowsItsLastReadingWhileANewConnectionReads() throws Exception {
    var engine = new FakeKitEngine();
    var view = openedOnAFailedRead(engine);
    onEdt(() -> {
      engine.restart();
      assertEquals(WALL, view.editor().text());
      return null;
    });
  }

  // A grid pane closed and opened again after a read failed: the document keeps its last reading,
  // and the new view has no grid yet. The engine holds its replies from here on.
  private KitView openedOnAFailedRead(FakeKitEngine engine) throws Exception {
    var file = temporary.resolve("wall.aekit");
    Files.writeString(file, WALL);
    var grid = TextGrid.document(engine.server(), file, WALL);
    // The document reads its text while anyone listens, as it did for the pane's first view.
    onEdt(() -> grid.kit.onChange(() -> {}));
    await(() -> grid.kit.reading() != null);
    engine.unreadable("ae/workspace/kit", new StackOverflowError());
    onEdt(() -> {
      grid.text.area().insert("# more\n", 0);
      return null;
    });
    await(() -> grid.kit.failure() != null);
    return onEdt(() -> {
      var view = new KitView(grid.kit, file, "wall.aekit", null, engine.server(), idle());
      view.start();
      assertNull(view.editor());
      engine.hold();
      return view;
    });
  }

  /// A workspace that offers every action and does none of them.
  private static KitView.Host idle() {
    return new KitView.Host() {
      @Override
      public String unavailableReason(String actionId) {
        return null;
      }

      @Override
      public void run(String actionId) {}

      @Override
      public void openAsText(int line, int column) {}

      @Override
      public void openAsText(KitDocument.InText painted, EngineKits.Cell cell) {}

      @Override
      public void opened(KitEditor grid) {}

      @Override
      public void save() {}
    };
  }

  private static Kit.Section section(int cells, int bay) {
    return new Kit.Section("wall", cells, 1, bay, Collections.nCopies(cells, "stone"));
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

  private static boolean contains(BufferedImage image, int color) {
    for (int y = 0; y < image.getHeight(); y++)
      for (int x = 0; x < image.getWidth(); x++) if (image.getRGB(x, y) == color) return true;
    return false;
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
