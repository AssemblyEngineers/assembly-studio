package org.assemblyengine.studio.kits;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import javax.accessibility.AccessibleContext;
import javax.swing.Icon;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import org.assemblyengine.studio.documents.StudioDocument;
import org.assemblyengine.studio.lsp.ServeRefusal;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// The palette and grid of a `.aekit` kit: what each paint says of itself, and which paints the
/// legend has no letter for. The letters here are the stand-in's, which names them its own way.
class KitPaletteTest {
  // One role and one brace with a letter, and one of each without.
  private static final String KIT = "stone=s lamp ~tie=t ~web\n[wall]\nleft |s.| right\n";

  @TempDir Path temporary;
  private final FakeKitEngine engine = new FakeKitEngine();

  private void heights(String height) {
    engine.surfaces(
        List.of(
            Map.of(
                "name",
                "stone",
                "variants",
                List.of(
                    Map.of(
                        "height",
                        "1/8",
                        "block",
                        Map.of("id", "demo:layer", "properties", Map.of("count", "1"))),
                    Map.of(
                        "height",
                        height,
                        "block",
                        Map.of(
                            "id",
                            "minecraft:stone_slab",
                            "properties",
                            Map.of("type", "bottom")))))));
  }

  @Test
  void heightsStayWithTheirRoleAndRefreshWithoutChangingTheChosenPaint() throws Exception {
    heights("1/2");
    var grid = TextGrid.open(engine.server(), write(KIT).path(), KIT, null);
    var editor = grid.editor;
    onEdt(() -> {
      assertEquals(
          List.of(
              "stone",
              "1",
              "1 block",
              "fake:stone",
              "1/8",
              "demo:layer[count=1]",
              "1/2",
              "stone_slab[type=bottom]"),
          words(cell(editor, 0)).stream().filter(word -> !word.equals("Roles")).toList());
      assertEquals(
          "Height 1, full block fake:stone, Height 1/8, demo:layer[count=1], Height 1/2, minecraft:stone_slab[type=bottom]",
          described(editor, 0));
      assertTrue(cell(editor, 0).getToolTipText().contains("minecraft:stone_slab[type=bottom]"));
      assertEquals("Block fake:lamp", described(editor, 1));
      assertTrue(described(editor, 2).contains("Flat: fake:tie_flat"));
      assertEquals(5, editor.palette().getModel().getSize());
      editor.chooseFill("stone");
      heights("2/3");
      grid.text.area().insert("# changed height\n", 0);
      return null;
    });
    awaitState(() -> described(editor, 0).contains("Height 2/3"), "the changed height");
    onEdt(() -> {
      assertEquals("stone", editor.palette().getSelectedValue());
      assertFalse(words(cell(editor, 0)).contains("1/2"));
      assertTrue(words(cell(editor, 0)).contains("2/3"));
      return null;
    });
  }

  @Test
  void aLockedKitWithoutSectionsShowsHeightsAndRefreshesThem() throws Exception {
    heights("1/2");
    var file = write("stone=s").path();
    var grid = TextGrid.document(engine.server(), file, "stone=s");
    var view = sectionless(grid, file, "Locked library");
    onEdt(() -> {
      assertNull(view.editor());
      assertTrue(words(view).contains("Locked library"));
      assertTrue(heightsDescription(view).contains("Height 1/2"));
      heights("2/3");
      grid.text.area().insert("# changed height\n", 0);
      return null;
    });
    awaitState(() -> heightsDescription(view).contains("Height 2/3"), "the changed height");
  }

  @Test
  void changingOnlyTheLegendRefreshesTheLetterOfASectionlessRole() throws Exception {
    heights("1/2");
    var file = write("stone=s").path();
    var grid = TextGrid.document(engine.server(), file, "stone=s");
    var view = sectionless(grid, file, "Locked library");
    onEdt(() -> {
      assertEquals("stone, role, letter s", heightsName(view));
      grid.text.area().replaceRange("t", 6, 7);
      return null;
    });
    awaitState(() -> heightsName(view).equals("stone, role, letter t"), "the new legend letter");
  }

  private KitView sectionless(TextGrid grid, Path file, String readOnly) throws Exception {
    var view =
        onEdt(() -> {
          var pane =
              new KitView(
                  grid.kit, file, "wall.aekit", readOnly, engine.server(), KitEditorTest.idle());
          pane.start();
          return pane;
        });
    awaitState(
        () -> named((Component) view, "kitHeights") != null, "the heights of a sectionless kit");
    return view;
  }

  private static String heightsName(KitView view) {
    return firstHeight(view).getAccessibleName();
  }

  private static String heightsDescription(KitView view) {
    return firstHeight(view).getAccessibleDescription();
  }

  private static AccessibleContext firstHeight(KitView view) {
    var list = (JList<?>) named((Component) view, "kitHeights");
    return list.getAccessibleContext().getAccessibleChild(0).getAccessibleContext();
  }

  @Test
  void eachPaintSaysWhatItIsItsBlockAndItsLetter() throws Exception {
    var editor = open(KIT);
    awaitRow(editor, 1, "lamp, role, new letter a if painted, key 2");
    onEdt(() -> {
      assertEquals("stone, role, letter s, key 1", spoken(editor, 0));
      assertEquals("tie, brace, letter t, key 3", spoken(editor, 2));
      assertEquals("Empty, key 0", spoken(editor, 4));
      assertEquals("Block fake:stone", described(editor, 0));
      assertEquals("fake:stone", cell(editor, 0).getToolTipText());
      assertEquals(
          "Changes with the slope. Flat: fake:tie_flat, Gentle: fake:tie_gentle,"
              + " Diagonal: fake:tie_diagonal, Steep: fake:tie_steep",
          described(editor, 2));
      assertEquals(
          "<html>Flat: fake:tie_flat<br>Gentle: fake:tie_gentle<br>Diagonal: fake:tie_diagonal"
              + "<br>Steep: fake:tie_steep</html>",
          cell(editor, 2).getToolTipText());
      assertTrue(words(cell(editor, 2)).contains("Changes with the slope"));
      assertTrue(words(cell(editor, 1)).contains("New letter a if painted"));
      // A heading stands on the first row of each group, and nowhere else.
      assertTrue(words(cell(editor, 0)).contains("Roles"));
      assertTrue(words(cell(editor, 2)).contains("Braces"));
      for (int row : new int[] {1, 3, 4}) {
        assertFalse(words(cell(editor, row)).contains("Roles"), "row " + row);
        assertFalse(words(cell(editor, row)).contains("Braces"), "row " + row);
      }
      return null;
    });
  }

  @Test
  void aPaintedPaintSaysTheLetterItsStrokeAddedInTheRowAndOfTheCell() throws Exception {
    var editor = open(KIT);
    onEdt(() -> {
      paint(editor, "lamp", 1, 0);
      return null;
    });
    awaitRow(editor, 1, "lamp, role, letter a, key 2");
    onEdt(() -> {
      assertEquals(
          "wall, column 2, row 1, lamp, letter a",
          editor.grid().getAccessibleContext().getAccessibleDescription());
      editor.moveTo(0, 0);
      assertEquals(
          "wall, column 1, row 1, stone, letter s, on the path",
          editor.grid().getAccessibleContext().getAccessibleDescription());
      return null;
    });
    // The paint not in use is told of the next free letter.
    awaitRow(editor, 3, "web, brace, new letter b if painted, key 4");
  }

  @Test
  void fivePaintsAreInViewInTheDefaultDock() throws Exception {
    var editor = open("a=a b=b c=c d=d e=e f=f g=g\n[wall]\nleft |a.| right\n");
    onEdt(() -> {
      // What the dock gives the editor in a 1440 by 900 window.
      editor.setSize(1124, 189);
      layOut(editor);
      var list = editor.palette();
      var fifth = list.getCellBounds(4, 4);
      assertTrue(
          list.getVisibleRect().contains(fifth),
          "the fifth paint " + fifth + " lies in " + list.getVisibleRect());
      return null;
    });
  }

  @Test
  void aRowLeavesTheVanillaNamespaceOutAndItsTooltipKeepsIt() throws Exception {
    var details =
        new KitDetails(
            List.of(
                new KitDetails.Paint("stone", false, List.of("minecraft:stone")),
                new KitDetails.Paint("beam", false, List.of("create:metal_girder"))),
            List.of(new KitDetails.Letter("s", "stone"), new KitDetails.Letter("b", "beam")),
            List.of());
    onEdt(() -> {
      StudioTheme.install(Theme.DARK);
      var fills =
          List.of(
              new Kit.Fill("stone", "stone", "kit-paint-1"),
              new Kit.Fill("beam", "beam", "kit-paint-2"));
      var rows =
          new PaintRows(fills, details.paints(), new KitLetters(null, details, () -> {}), true);
      var list = new JList<>(new String[] {"stone", "beam", "Empty"});
      var stone = (JComponent) rows.getListCellRendererComponent(list, "stone", 0, false, false);
      assertTrue(texts(stone).contains("stone"), texts(stone).toString());
      assertFalse(texts(stone).contains("minecraft:stone"), texts(stone).toString());
      assertEquals("minecraft:stone", stone.getToolTipText());
      assertEquals(
          "Block minecraft:stone", stone.getAccessibleContext().getAccessibleDescription());
      var beam = (JComponent) rows.getListCellRendererComponent(list, "beam", 1, false, false);
      assertTrue(texts(beam).contains("create:metal_girder"), texts(beam).toString());
      return null;
    });
  }

  @Test
  void paintingSaysWhatTheCellUnderTheCursorNowHolds() throws Exception {
    var editor = open(KIT);
    onEdt(() -> {
      editor.moveTo(1, 0);
      var said = named(editor, "kitCursor");
      assertEquals("Column 2, row 1: Empty", said.getText());
      editor.chooseFill("stone");
      editor.paintCell();
      assertEquals("Column 2, row 1: stone", said.getText());
      assertEquals(
          "wall, column 2, row 1, stone, letter s",
          editor.grid().getAccessibleContext().getAccessibleDescription());
      return null;
    });
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void theChosenRowOfAPaintedListShowsItAndStaysReadable(Theme theme) throws Exception {
    // Twenty-five letters taken and one of the two paints without in use, so the palette has a
    // row for the letter a save adds and one with none left.
    var roles =
        IntStream.range(0, 25)
            .mapToObj(i -> "r" + i + "=" + (char) ('a' + i))
            .collect(Collectors.joining(" "));
    var editor = open(roles + " lamp post\n[wall]\nleft |...| right\n");
    awaitRow(editor, 26, "post, role, new letter z if painted");
    engine.hold();
    onEdt(() -> {
      paint(editor, "lamp", 0, 0);
      return null;
    });
    awaitRow(editor, 26, "post, role, no letter left");
    onEdt(() -> {
      StudioTheme.install(theme);
      for (int index : new int[] {25, 26})
        for (boolean focused : new boolean[] {true, false}) {
          var list = paletteWithKeys(editor, focused);
          list.setSelectedIndex(index);
          var shown = selectionPixel(list, index);
          var fill = focused ? "surface-selected-focus" : "surface-selected";
          assertEquals(StudioTheme.color(fill).getRGB(), shown, theme + " " + focused);
          assertEquals(
              StudioTheme.color("surface-panel").getRGB(), selectionPixel(list, index - 1));
          assertReadable(list, index, new Color(shown));
        }
      return null;
    });
  }

  /// A list painted by the palette's renderer, displayable as on screen, which is what has the
  /// theme refresh each row that joins it.
  private static JList<String> paletteWithKeys(KitEditor editor, boolean focused) {
    var list =
        new JList<>(editor.palette().getModel()) {
          @Override
          public boolean hasFocus() {
            return focused;
          }
        };
    list.setCellRenderer(editor.palette().getCellRenderer());
    StudioTheme.bg(list, "surface-panel");
    list.addNotify();
    list.setSize(StudioTheme.px("dock-navigation-width"), list.getPreferredSize().height);
    return list;
  }

  /// The pixel of a row left of its swatch, where only the selection is drawn.
  private static int selectionPixel(JList<String> list, int index) {
    var image = drawn(list, list.getSize());
    var row = list.getCellBounds(index, index);
    return image.getRGB(StudioTheme.px("space-4") + 2, row.y + row.height - 8);
  }

  private static void assertReadable(JList<String> list, int index, Color behind) {
    var cell =
        list.getCellRenderer()
            .getListCellRendererComponent(
                list, list.getModel().getElementAt(index), index, true, list.hasFocus());
    var holder = new JPanel();
    holder.addNotify();
    holder.add(cell);
    var labels = labels((Container) cell);
    assertTrue(labels.size() >= 3, "a name, a block and a message");
    for (var label : labels)
      assertTrue(
          KitColors.contrast(label.getForeground(), behind) >= 4.5,
          label.getText() + " on " + behind);
  }

  private static List<JLabel> labels(Container container) {
    var labels = new ArrayList<JLabel>();
    for (var child : container.getComponents()) {
      // The swatch is a label with a picture and no words.
      if (child instanceof JLabel label && label.getText() != null && !label.getText().isEmpty())
        labels.add(label);
      if (child instanceof Container inner) labels.addAll(labels(inner));
    }
    return labels;
  }

  @Test
  void aDigitKeyBringsItsPaintIntoView() throws Exception {
    var editor = open("a=a b=b c=c d=d e=e f=f g=g h=h i=i j=j\n[wall]\nleft |a.| right\n");
    onEdt(() -> {
      editor.setSize(1124, 189);
      layOut(editor);
      var list = editor.palette();
      var digit = editor.grid().getActionMap();
      digit.get("fill9").actionPerformed(null);
      assertTrue(list.getVisibleRect().contains(list.getCellBounds(8, 8)), "the ninth paint");
      // Scrolled away from the chosen paint, the same key brings it back.
      list.scrollRectToVisible(list.getCellBounds(0, 0));
      digit.get("fill9").actionPerformed(null);
      assertTrue(list.getVisibleRect().contains(list.getCellBounds(8, 8)), "the ninth again");
      return null;
    });
  }

  @Test
  void eachCellShowsItsLetterAndTheCellOnThePathItsCorner() throws Exception {
    var editor = open(KIT);
    onEdt(() -> {
      editor.moveTo(1, 0);
      var grid = editor.grid();
      var image = drawn(grid, grid.getPreferredSize());
      int size = StudioTheme.px("row-height-compact");
      int left = StudioTheme.px("stroke-focus");
      assertTrue(marked(image, left, left, size), "the stone cell has its letter");
      assertFalse(marked(image, left + size, left, size), "an empty cell has none");
      // The first cell is on the path, so its bottom right corner is not its paint.
      int fill = StudioTheme.color("kit-paint-1").getRGB();
      assertEquals(fill, image.getRGB(left + 4, left + 4));
      assertTrue(image.getRGB(left + size - 4, left + size - 4) != fill);
      return null;
    });
  }

  @Test
  void eachSwatchShowsItsPaintsLetter() throws Exception {
    var editor = open(KIT);
    onEdt(() -> {
      var image = swatchImage(editor, 0);
      assertTrue(marked(image, 0, 0, image.getWidth()), "the stone swatch has its letter");
      return null;
    });
  }

  @Test
  void aBraceHasAnotherSwatchThanARole() throws Exception {
    var editor = open(KIT);
    onEdt(() -> {
      assertEquals(StudioTheme.color("kit-paint-1").getRGB(), corner(editor, 0), "a square");
      assertTrue(corner(editor, 2) != StudioTheme.color("kit-paint-3").getRGB(), "a disc");
      return null;
    });
  }

  @Test
  void whereTheSectionLiesStandsBesideIt() throws Exception {
    engine.bay(4);
    var editor = open(KIT);
    onEdt(() -> {
      assertEquals("Column 1, row 1", label(editor, "kitPathCell").getText());
      assertEquals("4 blocks long", label(editor, "kitBay").getText());
      return null;
    });
  }

  @Test
  void aPaintPastTheLastLetterIsNotPaintedAndSaysWhy() throws Exception {
    // Twenty-five letters taken, so one of the two paints without can have the last.
    var roles =
        IntStream.range(0, 25)
            .mapToObj(i -> "r" + i + "=" + (char) ('a' + i))
            .collect(Collectors.joining(" "));
    var editor = open(roles + " lamp post\n[wall]\nleft |...| right\n");
    awaitRow(editor, 26, "post, role, new letter z if painted");
    onEdt(() -> {
      paint(editor, "lamp", 0, 0);
      paint(editor, "post", 1, 0);
      assertEquals("", editor.kit().sections().getFirst().cell(1, 0), "nothing painted");
      assertEquals(
          "Your new paints take the last of the 26 letters, so post can’t have one.",
          label(editor, "kitStatus").getText());
      assertEquals("No letter left", words(cell(editor, 26)).getLast());
      return null;
    });
    awaitRow(editor, 25, "lamp, role, letter z");
    onEdt(() -> {
      // The legend keeps the letter though no cell uses it, as the text does.
      paint(editor, "", 0, 0);
      paint(editor, "post", 1, 0);
      assertEquals("", editor.kit().sections().getFirst().cell(1, 0));
      assertEquals(
          "The legend already uses all 26 letters, so post can’t have one.",
          label(editor, "kitStatus").getText());
      return null;
    });
  }

  @Test
  void aFullLegendSaysSoBeforeAnyPainting() throws Exception {
    var roles =
        IntStream.range(0, 26)
            .mapToObj(i -> "r" + i + "=" + (char) ('a' + i))
            .collect(Collectors.joining(" "));
    var editor = open(roles + " lamp\n[wall]\nleft |.| right\n");
    onEdt(() -> {
      assertEquals("lamp, role, no letter left", spoken(editor, 26));
      paint(editor, "lamp", 0, 0);
      assertFalse(editor.changed());
      assertEquals(
          "The legend already uses all 26 letters, so lamp can’t have one.",
          label(editor, "kitStatus").getText());
      return null;
    });
    assertTrue(engine.paints().isEmpty(), "there is no letter to ask about");
  }

  @Test
  void anAnswerToAnOlderPaintingIsDropped() {
    var asked = new ArrayList<CompletableFuture<KitPainting.Painted>>();
    var paints =
        List.of(
            new KitDetails.Paint("lamp", false, List.of("minecraft:lantern")),
            new KitDetails.Paint("web", true, List.of("minecraft:cobweb")));
    var details = new KitDetails(paints, List.of(), List.of(new KitDetails.Spot(0, 0)));
    var fills =
        List.of(
            new Kit.Fill("lamp", "lamp", "kit-paint-1"), new Kit.Fill("web", "web", "kit-paint-2"));
    var letters =
        new KitLetters(
            (original, grids) -> {
              var answer = new CompletableFuture<KitPainting.Painted>();
              asked.add(answer);
              return answer;
            },
            details,
            () -> {});
    letters.follow(KIT, details, wall(fills, "lamp", ""));
    letters.follow(KIT, details, wall(fills, "web", "lamp"));

    asked.getLast().complete(lettered(details, "web", "a", "lamp", "b"));
    asked.getFirst().complete(lettered(details, "lamp", "a"));

    assertEquals(Optional.of("b"), letters.letter("lamp"), "the newer painting's letter");
  }

  private static Kit wall(List<Kit.Fill> fills, String... cells) {
    return new Kit(fills, List.of(new Kit.Section("wall", cells.length, 1, 1, List.of(cells))));
  }

  /// The engine's answer that adds these paint and letter pairs to the legend.
  private static KitPainting.Painted lettered(KitDetails details, String... pairs) {
    var added = new ArrayList<KitDetails.Letter>();
    for (int i = 0; i < pairs.length; i += 2)
      added.add(new KitDetails.Letter(pairs[i + 1], pairs[i]));
    return KitPainting.Painted.of(
        "painted", List.of(), new KitDetails(details.paints(), added, details.spots()));
  }

  @Test
  void lettersTheEngineCouldNotGiveAreAskedForAgain() throws Exception {
    engine.refusePaints(new ServeRefusal(-32803, "Unreadable kit", Map.of()));
    var editor = open(KIT);
    awaitRow(editor, 1, "lamp, role, new letter if painted, key 2");
    engine.refusePaints(null);
    onEdt(() -> {
      editor.engineChanged();
      return null;
    });
    awaitRow(editor, 1, "lamp, role, new letter a if painted, key 2");
  }

  @Test
  void aClosedKitAsksForNoMoreLetters() throws Exception {
    var editor = open(KIT);
    awaitRow(editor, 3, "web, brace, new letter a if painted, key 4");
    engine.hold();
    onEdt(() -> {
      paint(editor, "lamp", 1, 0);
      editor.release();
      return null;
    });
    int asked = engine.paints().size();
    engine.release();
    // The reply passes to the event thread once, and anything it led to would be asked there.
    onEdt(() -> null);
    onEdt(() -> null);
    assertEquals(asked, engine.paints().size());
  }

  @Test
  void aReadOnlyKitShowsNoLetterToComeAndAsksForNone() throws Exception {
    var file = write(KIT).path();
    var editor = TextGrid.open(engine.server(), file, KIT, "It is in a library.").editor;
    onEdt(() -> {
      assertEquals("lamp, role, no letter", spoken(editor, 1));
      assertEquals("stone, role, letter s", spoken(editor, 0));
      assertNull(cell(editor, 4).getToolTipText());
      return null;
    });
    assertTrue(engine.paints().isEmpty());
  }

  @Test
  void aPaintedTextMustKeepTheLegendAndGiveEachNewPaintOneLetter() {
    var paints =
        List.of(
            new KitDetails.Paint("stone", false, List.of("minecraft:stone")),
            new KitDetails.Paint("lamp", false, List.of("minecraft:lantern")));
    var had = new KitDetails.Letter("s", "stone");
    var spots = List.of(new KitDetails.Spot(0, 0));
    var before = new KitDetails(paints, List.of(had), spots);
    var painted =
        new Kit(
            List.of(new Kit.Fill("lamp", "lamp", "kit-paint-2")),
            List.of(new Kit.Section("wall", 1, 1, 1, List.of("lamp"))));
    var added = new KitDetails.Letter("l", "lamp");
    assertTrue(new KitDetails(paints, List.of(had, added), spots).follows(before, painted));
    for (var wrong :
        List.of(
            List.of(had),
            List.of(added),
            List.of(new KitDetails.Letter("t", "stone"), added),
            List.of(had, added, new KitDetails.Letter("m", "lamp")),
            List.of(had, new KitDetails.Letter("l", "stone"))))
      assertFalse(new KitDetails(paints, wrong, spots).follows(before, painted), wrong.toString());
    assertFalse(
        new KitDetails(paints.reversed(), List.of(had, added), spots).follows(before, painted));
    assertFalse(
        new KitDetails(paints, List.of(had, added), List.of(new KitDetails.Spot(1, 0)))
            .follows(before, painted));
  }

  private StudioDocument write(String kit) {
    try {
      Files.writeString(temporary.resolve("wall.aekit"), kit);
      return StudioDocument.openInSite(temporary, Path.of("wall.aekit"));
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
  }

  private KitEditor open(String kit) throws Exception {
    return TextGrid.open(engine.server(), write(kit).path(), kit, null).editor;
  }

  private static JLabel named(Container container, String name) {
    for (var child : container.getComponents()) {
      if (child instanceof JLabel label && name.equals(label.getName())) return label;
      if (child instanceof Container inner) {
        var found = named(inner, name);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static void layOut(Container container) {
    container.doLayout();
    for (var child : container.getComponents()) if (child instanceof Container inner) layOut(inner);
  }

  private static List<String> texts(Container container) {
    var texts = new ArrayList<String>();
    for (var child : container.getComponents()) {
      if (child instanceof JLabel label) texts.add(label.getText());
      if (child instanceof Container inner) texts.addAll(texts(inner));
    }
    return texts;
  }

  private static BufferedImage drawn(Component component, Dimension size) {
    component.setSize(size);
    var image = new BufferedImage(size.width, size.height, BufferedImage.TYPE_INT_ARGB);
    var graphics = image.createGraphics();
    component.paint(graphics);
    graphics.dispose();
    return image;
  }

  /// Whether anything is drawn over the fill in the middle of the cell at `x`, `y`.
  private static boolean marked(BufferedImage image, int x, int y, int size) {
    int fill = image.getRGB(x + 4, y + 4);
    for (int dx = 7; dx < size - 7; dx++)
      for (int dy = 5; dy < size - 5; dy++) if (image.getRGB(x + dx, y + dy) != fill) return true;
    return false;
  }

  /// The pixel just inside the top left corner of a row's swatch.
  private static int corner(KitEditor editor, int row) {
    return swatchImage(editor, row).getRGB(2, 2);
  }

  private static BufferedImage swatchImage(KitEditor editor, int row) {
    var icon = swatch(cell(editor, row));
    var image =
        new BufferedImage(icon.getIconWidth(), icon.getIconHeight(), BufferedImage.TYPE_INT_ARGB);
    var graphics = image.createGraphics();
    icon.paintIcon(null, graphics, 0, 0);
    graphics.dispose();
    return image;
  }

  private static Icon swatch(Component component) {
    if (component instanceof JLabel label && label.getIcon() != null) return label.getIcon();
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var found = swatch(child);
        if (found != null) return found;
      }
    return null;
  }

  private static void paint(KitEditor editor, String fill, int column, int row) {
    editor.chooseFill(fill);
    editor.moveTo(column, row);
    editor.paintCell();
  }

  /// Waits for a row to say `name`.
  private static void awaitRow(KitEditor editor, int row, String name) throws Exception {
    awaitState(() -> spoken(editor, row).equals(name), "row " + row + " to say " + name);
  }

  private static JComponent cell(KitEditor editor, int row) {
    var list = editor.palette();
    return (JComponent)
        list.getCellRenderer()
            .getListCellRendererComponent(
                list, list.getModel().getElementAt(row), row, false, false);
  }

  private static String spoken(KitEditor editor, int row) {
    return cell(editor, row).getAccessibleContext().getAccessibleName();
  }

  private static String described(KitEditor editor, int row) {
    return cell(editor, row).getAccessibleContext().getAccessibleDescription();
  }

  /// The text of every label under `component`, from the top down.
  private static List<String> words(Component component) {
    if (component instanceof JLabel label)
      return label.getText() == null ? List.of() : List.of(label.getText());
    var words = new ArrayList<String>();
    if (component instanceof Container container)
      for (var child : container.getComponents()) words.addAll(words(child));
    return words;
  }

  private static JLabel label(Component component, String name) {
    return (JLabel) named(component, name);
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
}
