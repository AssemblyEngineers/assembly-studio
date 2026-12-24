package org.assemblyengine.studio.diff;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.DefaultKeyboardFocusManager;
import java.awt.KeyboardFocusManager;
import java.awt.Rectangle;
import java.awt.event.KeyEvent;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicReference;
import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Chip;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

final class DiffViewTest {
  private static final String BEFORE = resource("east-before.ae");
  private static final String AFTER = resource("east-after.ae");
  private static final String LONG_PATH = "plots/a/very/long/path/of/folders/that/goes/on/east.ae";
  private static final int COMPACT_WIDTH = 195;

  @BeforeEach
  void installTheme() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
  }

  @Test
  void unchangedRunsFarFromAChangeAreFoldedIntoOneLineEach() throws Exception {
    var view = view("plots/east.ae", BEFORE, AFTER);

    var lines = shown(view);
    var folds = lines.stream().filter(line -> line.startsWith("… ")).toList();
    assertEquals(
        List.of("… 5 unchanged lines", "… 16 unchanged lines", "… 6 unchanged lines"), folds);
    // Every changed line and its neighbours stay.
    assertTrue(lines.contains("    max = [143, 64, -32]"));
    assertTrue(lines.contains("    max = [147, 64, -32]"));
    assertTrue(lines.contains("  roof = \"minecraft:spruce_slab\""));
    assertFalse(lines.contains("cells signal_posts {"));
  }

  @Test
  void aFoldOpensWhenItsLineIsClickedOrEntered() throws Exception {
    var view = view("plots/east.ae", BEFORE, AFTER);
    int fold = shown(view).indexOf("… 16 unchanged lines");

    assertTrue(call(() -> view.expandAt(fold)));

    var lines = shown(view);
    assertFalse(lines.contains("… 16 unchanged lines"));
    assertTrue(lines.contains("cells signal_posts {"));
    assertEquals(2, lines.stream().filter(line -> line.startsWith("… ")).count());
    // A line that is not a fold does nothing.
    assertFalse(call(() -> view.expandAt(0)));
    assertFalse(call(() -> view.expandAt(10_000)));
  }

  @Test
  void enterOnAFoldLineOpensIt() throws Exception {
    var view = view("plots/east.ae", BEFORE, AFTER);
    int fold = shown(view).indexOf("… 16 unchanged lines");

    run(() -> {
      view.area().setCaretPosition(view.area().getLineStartOffset(fold));
      return SwingUtilities.processKeyBindings(
          new KeyEvent(
              view.area(), KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_ENTER, KeyEvent.CHAR_UNDEFINED));
    });

    assertFalse(shown(view).contains("… 16 unchanged lines"));
  }

  @Test
  void sourceRangesRevealHunksOnEitherSideAndOpenFoldedContext() throws Exception {
    var view = view("site.ae", BEFORE, AFTER);
    var changes = view.diff().changes();
    var rows = view.diff().rows();
    var removed = rows.get(changes.getLast().start()).beforeNumber();
    assertTrue(call(() -> view.revealLines(DiffView.Side.BEFORE, removed, removed)));
    assertEquals(3, view.currentChange());

    var first = changes.getFirst();
    int added = rows.get(first.end() - 1).afterNumber();
    assertTrue(call(() -> view.revealLines(DiffView.Side.AFTER, added, added)));
    assertEquals(1, view.currentChange());

    int folded = rows.get(view.diff().folds().get(1).start()).afterNumber();
    assertTrue(call(() -> view.revealLines(DiffView.Side.AFTER, folded, folded)));
    assertEquals(0, view.currentChange());
    assertEquals(rows.get(view.diff().folds().get(1).start()).text(), currentLine(view));
  }

  @Test
  void afterLineMapsRemovedAddedAndContextRowsToTheSameFile() throws Exception {
    var view = view("gate.ae", "a\nold\ncontext\nlast\n", "a\nnew\ncontext\n");
    assertEquals(2, call(() -> view.afterLine("gate.ae").orElseThrow()));
    assertTrue(call(() -> view.afterLine("site.ae").isEmpty()));
    run(() -> {
      for (int row = 1; row < view.area().getLineCount(); row++) {
        view.area().setCaretPosition(view.area().getLineStartOffset(row));
        assertEquals(row <= 2 ? 2 : 3, view.afterLine("gate.ae").orElseThrow());
      }
      return null;
    });
    var deleted = view("gate.ae", "old", null);
    assertTrue(call(() -> deleted.afterLine("gate.ae").isEmpty()));
    var added = view("gate.ae", null, "one\ntwo");
    assertTrue(call(() -> added.revealLines(DiffView.Side.AFTER, 2, 2)));
    run(() -> {
      added.area().setCaretPosition(added.area().getLineStartOffset(1));
      assertEquals(2, added.afterLine("gate.ae").orElseThrow());
      return null;
    });
  }

  @Test
  void changedWordsAreMarkedAndNothingElseIs() throws Exception {
    var view = view("plots/east.ae", BEFORE, AFTER);

    var marked = new ArrayList<String>();
    run(() -> {
      for (var highlight : view.area().getHighlighter().getHighlights()) {
        marked.add(
            view.area()
                .getText(
                    highlight.getStartOffset(),
                    highlight.getEndOffset() - highlight.getStartOffset()));
      }
      return null;
    });
    assertEquals(
        List.of("143", "147", "37", "36", "oak_planks", "spruce_planks"),
        marked.stream().sorted(java.util.Comparator.comparingInt(DiffViewTest::order)).toList());
  }

  /// Orders the marked words by where they come in the file.
  private static int order(String word) {
    return List.of("143", "147", "37", "36", "oak_planks", "spruce_planks").indexOf(word);
  }

  @Test
  void nextAndPreviousChangeMoveBetweenTheChangesInOrder() throws Exception {
    var view = view("plots/east.ae", BEFORE, AFTER);
    assertEquals(3, view.changeCount());
    assertEquals(0, view.currentChange());
    assertFalse(call(view::canGoToPreviousChange));

    assertTrue(call(view::nextChange));
    assertEquals(1, view.currentChange());
    assertEquals("    max = [143, 64, -32]", currentLine(view));

    assertTrue(call(view::nextChange));
    assertEquals(2, view.currentChange());
    assertEquals("    [104, 62, -37]", currentLine(view));

    assertTrue(call(view::nextChange));
    assertEquals(3, view.currentChange());
    assertEquals("  block = \"minecraft:oak_planks\"", currentLine(view));

    assertFalse(call(view::canGoToNextChange));
    assertFalse(call(view::nextChange));
    assertEquals(3, view.currentChange());

    assertTrue(call(view::previousChange));
    assertEquals(2, view.currentChange());
    assertTrue(call(view::previousChange));
    assertEquals(1, view.currentChange());
    assertFalse(call(view::previousChange));
    assertEquals(1, view.currentChange());
  }

  @Test
  void aChangeOnTheFirstLineIsReachedByNext() throws Exception {
    var view = view("a.ae", "one\ntwo\n", "ONE\ntwo\n");

    assertTrue(call(view::nextChange));
    assertEquals(1, view.currentChange());
    assertFalse(call(view::nextChange));
  }

  @Test
  void previousChangeFromBelowTheLastChangeGoesToThatChange() throws Exception {
    var view =
        view(
            "a.ae",
            "one\ntwo\nthree\nfour\nfive\nsix\nseven\n",
            "ONE\ntwo\nthree\nfour\nfive\nsix\nseven\n");
    run(() -> {
      view.area().setCaretPosition(view.area().getText().length());
      return null;
    });

    assertEquals(0, view.currentChange());
    assertTrue(call(view::previousChange));
    assertEquals(1, view.currentChange());
  }

  @Test
  void theKeysOfTheChangeActionsMoveWhileTheDiffHasFocus() throws Exception {
    var view = view("plots/east.ae", BEFORE, AFTER);
    var next = Actions.get("diff.next-change").keyStroke();
    var previous = Actions.get("diff.prev-change").keyStroke();

    assertTrue(press(view, next.getKeyCode(), next.getModifiers()));
    assertTrue(press(view, next.getKeyCode(), next.getModifiers()));
    assertEquals(2, view.currentChange());
    assertTrue(press(view, previous.getKeyCode(), previous.getModifiers()));
    assertEquals(1, view.currentChange());
  }

  @Test
  void theChangeActionsHaveKeysOnEveryPlatform() {
    for (var id : List.of("diff.next-change", "diff.prev-change")) {
      var action = Actions.get(id);
      assertTrue(action.mac() != null && action.other() != null, id);
    }
  }

  @Test
  void theButtonsMoveAndAreDisabledWhereThereIsNowhereToGo() throws Exception {
    var view = view("plots/east.ae", BEFORE, AFTER);
    var previous = button(view, "Previous change");
    var next = button(view, "Next change");

    assertFalse(previous.isEnabled());
    assertTrue(next.isEnabled());
    run(() -> {
      next.doClick();
      return null;
    });
    assertEquals(1, view.currentChange());
    assertEquals("Change 1 of 3", positionText(view));
    assertFalse(previous.isEnabled());
    run(() -> {
      next.doClick();
      next.doClick();
      return null;
    });
    assertFalse(next.isEnabled());
    assertTrue(previous.isEnabled());
    assertTrue(next.getToolTipText().startsWith("Next change ("));
  }

  @Test
  void aFileThatDidNotExistShowsAsAllAdded() throws Exception {
    var view = view("plots/new.ae", null, "cells a {\n}\n");

    assertEquals(2, view.diff().added());
    assertEquals(0, view.diff().removed());
    assertTrue(view.diff().rows().stream().allMatch(row -> row.kind() == TextDiff.Kind.ADDED));
    assertTrue(texts(view).contains("Design file added"));
    assertEquals(List.of("cells a {", "}"), shown(view));
  }

  @Test
  void aFileThatNoLongerExistsShowsAsAllRemoved() throws Exception {
    var view = view("plots/old.ae", "cells a {\n}\n", null);

    assertEquals(2, view.diff().removed());
    assertEquals(0, view.diff().added());
    assertTrue(view.diff().rows().stream().allMatch(row -> row.kind() == TextDiff.Kind.REMOVED));
    assertTrue(texts(view).contains("Design file deleted"));
  }

  @Test
  void anEmptyAddedFileSaysSoInsteadOfShowingNothing() throws Exception {
    var view = view("plots/new.ae", null, "");

    assertTrue(texts(view).contains("Design file added"));
    assertEquals(List.of("… Empty file"), shown(view));
  }

  @Test
  void aFileThatIsTheSameIsLabeledAndFoldedWhole() throws Exception {
    var text = "one\ntwo\nthree\nfour\n";
    var view = view("plots/same.ae", text, text);

    assertTrue(texts(view).contains("No changes"));
    assertEquals(List.of("… 4 unchanged lines"), shown(view));
    assertEquals(0, view.changeCount());
    assertFalse(call(view::canGoToNextChange));
  }

  // Plant: a proposal labeled as a change says the file was written when nothing was.
  @Test
  void aProposalIsLabeledAndAnnouncedAsProposed() throws Exception {
    var changed = view("plots/east.ae", BEFORE, AFTER);
    var added = view("plots/new.ae", null, "cells a {\n}\n");
    SwingUtilities.invokeAndWait(() -> {
      changed.proposed();
      added.proposed();
      // A new pair of texts keeps the view a proposal.
      added.setTexts(null, "cells b {\n}\n");
    });

    assertTrue(texts(changed).contains("Proposed"));
    assertFalse(texts(changed).contains("Design file changed"));
    assertTrue(texts(added).contains("Proposed new file"));
    var announced =
        all(changed, Component.class).stream()
            .map(each -> each.getAccessibleContext())
            .filter(context -> context != null)
            .map(context -> context.getAccessibleName())
            .toList();
    assertTrue(announced.contains("Proposed"), announced.toString());
    assertTrue(announced.contains("Proposed changes to plots/east.ae"), announced.toString());
    assertFalse(announced.contains("Changes to plots/east.ae"), announced.toString());
  }

  @Test
  void aChangedFileIsLabeledWithItsKindOfFile() throws Exception {
    assertTrue(texts(view("plots/east.ae", BEFORE, AFTER)).contains("Design file changed"));
    assertTrue(texts(view("data/blocks.json", "{}\n", "{ }\n")).contains("File changed"));
  }

  @Test
  void theHeaderCountsAddedAndRemovedLines() throws Exception {
    var texts = texts(view("plots/east.ae", BEFORE, AFTER));

    assertTrue(texts.contains("+4"));
    assertTrue(texts.contains("-3"));
  }

  @Test
  void aNarrowHeaderKeepsEveryPartInsideItAndApartFromTheOthers() throws Exception {
    var view = view("plots/east.ae", BEFORE, AFTER);

    for (boolean moved : List.of(false, true)) {
      run(() -> {
        if (moved) {
          view.nextChange();
        }
        return null;
      });
      for (int width : List.of(420, 460)) {
        var header = layOut(view, width);
        var shape = "at " + width + " px, " + (moved ? "on a change" : "before moving");
        assertHeaderFits(header, shape);
        // The counts keep a gap from tokens between them.
        var added = part(header, "+4");
        var removed = part(header, "-3");
        int gap = StudioTheme.px("space-8");
        assertTrue(
            removed.x() - (added.x() + added.width()) >= gap
                || added.y() + added.height() <= removed.y(),
            shape + ": the counts run together");
      }
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void aCompactHeaderShowsSingleAndMultipleDigitChangeCounts(Theme theme) throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(theme));
    assertCompactHeader(
        view(LONG_PATH, BEFORE, AFTER), "Design file changed", "+4", "-3", "3 changes");

    var many = view(LONG_PATH, "old\nshared\n".repeat(12), "new\nshared\n".repeat(12));
    assertCompactHeader(many, "Design file changed", "+12", "-12", "12 changes");
    run(() -> {
      for (int change = 0; change < 10; change++) {
        assertTrue(many.nextChange());
      }
      return null;
    });
    assertCompactHeader(many, "Design file changed", "+12", "-12", "Change 10 of 12");
    captureCompactHeader(many, theme);
    assertEquals("Design file changed", all(layOut(many, 1000), Chip.class).getFirst().getText());
  }

  @Test
  void aCompactHeaderShowsAddedAndDeletedFilesWithLongPaths() throws Exception {
    var text = "line\n".repeat(120);
    assertCompactHeader(view(LONG_PATH, null, text), "Design file added", "+120", "1 change");
    assertCompactHeader(view(LONG_PATH, text, null), "Design file deleted", "-120", "1 change");
  }

  @Test
  void theHeaderIsOneRowWhereItFitsAndTwoWhereItDoesNot() throws Exception {
    var view = view("plots/east.ae", BEFORE, AFTER);
    int row = StudioTheme.px("header-height");
    int divider = StudioTheme.px("stroke-hairline");

    assertEquals(row, layOut(view, 1000).getHeight());
    assertEquals(2 * row - divider, layOut(view, 420).getHeight());
    assertEquals(row, layOut(view, 1000).getHeight());
  }

  @Test
  void theHeaderCanLayOutAtItsComputedMinimumWidth() throws Exception {
    var view = view(LONG_PATH, BEFORE, AFTER);
    assertTrue(call(view::nextChange));
    var header = layOut(view, COMPACT_WIDTH);
    int minimum = header.getMinimumSize().width;
    assertTrue(minimum < COMPACT_WIDTH);
    assertHeaderFits(layOut(view, minimum), "at the header's minimum width");
  }

  @Test
  void aNarrowHeaderShortensALongFileNameBeforeAnythingElse() throws Exception {
    var name = "plots/a/very/long/path/of/folders/that/goes/on/and/on/east.ae";
    var view = view(name, BEFORE, AFTER);
    var header = layOut(view, 420);
    var bounds = new Rectangle(0, 0, header.getWidth(), header.getHeight());

    for (var label : all(header, JLabel.class)) {
      var rectangle = SwingUtilities.convertRectangle(label.getParent(), label.getBounds(), header);
      assertTrue(bounds.contains(rectangle), describe(label));
    }
    var file = all(header, JLabel.class).stream().filter(l -> l.getText().equals(name)).findFirst();
    assertTrue(file.orElseThrow().getWidth() < file.orElseThrow().getPreferredSize().width);
    assertEquals(name, file.orElseThrow().getToolTipText());
  }

  @Test
  void theNarrowHeaderButtonsKeepTheirNamesAndKeys() throws Exception {
    var view = view("plots/east.ae", BEFORE, AFTER);
    layOut(view, 420);

    var next = button(view, "Next change");
    var previous = button(view, "Previous change");
    assertTrue(
        next.getToolTipText().endsWith("(" + Actions.get("diff.next-change").keyText() + ")"));
    assertTrue(
        previous.getToolTipText().endsWith("(" + Actions.get("diff.prev-change").keyText() + ")"));
  }

  @Test
  void eachNavigationButtonKeepsFocusWhenItsPresentationChanges() throws Exception {
    run(() -> {
      var view = new DiffView("plots/east.ae", BEFORE, AFTER);
      assertTrue(view.nextChange());
      assertTrue(view.nextChange());
      for (var id : List.of(DiffView.PREVIOUS_CHANGE, DiffView.NEXT_CHANGE)) {
        assertFocusAcrossResize(view, id);
      }
      return null;
    });
  }

  private static void assertFocusAcrossResize(DiffView view, String actionId) {
    var action = Actions.get(actionId);
    var button = button(view, action.name());
    var manager = KeyboardFocusManager.getCurrentKeyboardFocusManager();
    var focus = new Focus();
    KeyboardFocusManager.setCurrentKeyboardFocusManager(focus);
    try {
      focus.give(button);
      layoutAt(view, COMPACT_WIDTH);
      assertSame(button, focus.getFocusOwner());
      assertTrue(button.isEnabled());
      assertTrue(button.isFocusable());
      assertNull(button.getText());
      assertNotNull(button.getIcon());
      assertEquals(action.name(), button.getAccessibleContext().getAccessibleName());
      assertEquals(action.name() + " (" + action.keyText() + ")", button.getToolTipText());
      layoutAt(view, 1000);
      assertSame(button, focus.getFocusOwner());
      assertSame(button, button(view, action.name()));
      assertNull(button.getIcon());
    } finally {
      focus.give(null);
      KeyboardFocusManager.setCurrentKeyboardFocusManager(manager);
    }
  }

  private static final class Focus extends DefaultKeyboardFocusManager {
    void give(Component component) {
      setGlobalFocusOwner(component);
    }
  }

  @Test
  void compactButtonsAndShortcutsNavigateBetweenChanges() throws Exception {
    var view = view("plots/east.ae", BEFORE, AFTER);
    var header = layOut(view, COMPACT_WIDTH);
    var buttons = all(header, JButton.class);
    var previous = buttons.getFirst();
    var next = buttons.getLast();
    assertEquals("Previous change", previous.getAccessibleContext().getAccessibleName());
    assertEquals("Next change", next.getAccessibleContext().getAccessibleName());
    var nextKey = Actions.get(DiffView.NEXT_CHANGE).keyStroke();

    assertFalse(previous.isEnabled());
    assertTrue(press(view, nextKey.getKeyCode(), nextKey.getModifiers()));
    run(() -> {
      next.doClick(0);
      assertEquals(2, view.currentChange());
      previous.doClick(0);
      assertEquals(1, view.currentChange());
      return null;
    });
  }

  private static void captureCompactHeader(DiffView view, Theme theme) throws Exception {
    var image =
        call(() -> {
          var header = (Container) named(view, "diffHeader");
          var output =
              new BufferedImage(header.getWidth(), header.getHeight(), BufferedImage.TYPE_INT_RGB);
          var graphics = output.createGraphics();
          try {
            header.printAll(graphics);
          } finally {
            graphics.dispose();
          }
          return output;
        });
    var directory = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
    Files.createDirectories(directory);
    assertTrue(
        ImageIO.write(
            image,
            "png",
            directory.resolve("diff-header-compact-" + theme.id() + ".png").toFile()));
  }

  /// Layout is top down, as it is when Studio sizes a docked comparison.
  private static Container layOut(DiffView view, int width) throws Exception {
    return call(() -> {
      layoutAt(view, width);
      return (Container) named(view, "diffHeader");
    });
  }

  private static void layoutAt(DiffView view, int width) {
    view.setSize(width, 300);
    layOut((Component) view);
  }

  private static void layOut(Component component) {
    component.invalidate();
    component.doLayout();
    if (component instanceof Container container) {
      for (var child : container.getComponents()) {
        layOut(child);
      }
    }
  }

  private static Component named(Container root, String name) {
    return all(root, javax.swing.JPanel.class).stream()
        .filter(panel -> name.equals(panel.getName()))
        .findFirst()
        .orElseThrow();
  }

  private static void assertCompactHeader(DiffView view, String fileStatus, String... counts)
      throws Exception {
    var header = layOut(view, COMPACT_WIDTH);
    var insets = header.getInsets();
    int inner = header.getWidth() - insets.left - insets.right;
    assertTrue(inner < 180, "inner width is " + inner);
    var status = all(header, Chip.class).getFirst();
    assertEquals(fileStatus, status.getAccessibleContext().getAccessibleName());
    if (!fileStatus.equals(status.getText())) assertEquals(fileStatus, status.getToolTipText());
    assertTrue(texts(view).containsAll(List.of(counts)), texts(view).toString());
    int row = StudioTheme.px("header-height");
    assertTrue(header.getHeight() <= 2 * row - StudioTheme.px("stroke-hairline"));
    assertEquals(2, all(header, JButton.class).size());
    assertHeaderFits(header, fileStatus + ", " + String.join(", ", counts));
    var path =
        all(header, JLabel.class).stream()
            .filter(DiffViewTest::isFileName)
            .findFirst()
            .orElseThrow();
    assertTrue(path.getWidth() > 0);
    assertTrue(path.getWidth() < path.getPreferredSize().width);
    assertEquals(LONG_PATH, path.getToolTipText());
    assertEquals(LONG_PATH, path.getAccessibleContext().getAccessibleName());
  }

  private static void assertHeaderFits(Container header, String shape) {
    var insets = header.getInsets();
    var bounds =
        new Rectangle(
            insets.left,
            insets.top,
            header.getWidth() - insets.left - insets.right,
            header.getHeight() - insets.top - insets.bottom);
    var parts = new ArrayList<Component>();
    parts.addAll(all(header, JLabel.class));
    parts.addAll(all(header, JButton.class));
    var occupied = new ArrayList<Rectangle>();
    for (var part : parts) {
      var rectangle = SwingUtilities.convertRectangle(part.getParent(), part.getBounds(), header);
      var detail = shape + ": " + describe(part) + " at " + rectangle;
      assertTrue(bounds.contains(rectangle), detail);
      if (!isFileName(part)) {
        assertTrue(
            part.getWidth() >= part.getPreferredSize().width,
            detail + " needs " + part.getPreferredSize().width + " px");
      }
      assertTrue(part.getHeight() >= part.getPreferredSize().height, detail);
      assertTrue(
          occupied.stream().noneMatch(rectangle::intersects), detail + " overlaps another part");
      occupied.add(rectangle);
    }
  }

  private record Part(int x, int y, int width, int height) {}

  private static Part part(Container header, String text) {
    var label =
        all(header, JLabel.class).stream()
            .filter(candidate -> text.equals(candidate.getText()))
            .findFirst()
            .orElseThrow();
    var rectangle = SwingUtilities.convertRectangle(label.getParent(), label.getBounds(), header);
    return new Part(rectangle.x, rectangle.y, rectangle.width, rectangle.height);
  }

  private static boolean isFileName(Component part) {
    return part instanceof JLabel label && label.getText().endsWith(".ae");
  }

  private static String describe(Component part) {
    return part instanceof javax.swing.AbstractButton button
        ? "button " + button.getText()
        : part instanceof JLabel label ? "label " + label.getText() : part.toString();
  }

  @Test
  void aMissingFinalNewlineIsNotedBelowItsLine() throws Exception {
    var view = view("a.ae", "one\ntwo", "one\ntwo\n");

    assertEquals(List.of("one", "two", "… No newline at end of file", "two"), shown(view));
  }

  @Test
  void bothTextsNullIsRefused() {
    assertThrows(IllegalArgumentException.class, () -> new DiffView("a.ae", null, null));
  }

  @Test
  void settingNewTextsClosesFoldsAndStartsAgain() throws Exception {
    var view = view("plots/east.ae", BEFORE, AFTER);
    int fold = shown(view).indexOf("… 16 unchanged lines");
    run(() -> {
      view.nextChange();
      return view.expandAt(fold);
    });

    run(() -> {
      view.setTexts(BEFORE, AFTER);
      return null;
    });

    assertEquals(3, shown(view).stream().filter(line -> line.startsWith("… ")).count());
    assertEquals(0, view.currentChange());
  }

  @Test
  void noDiffHasFocusInATestWithNoWindow() throws Exception {
    assertNull(call(DiffView::focused));
  }

  private static boolean press(DiffView view, int keyCode, int modifiers) throws Exception {
    return call(() ->
        SwingUtilities.processKeyBindings(
            new KeyEvent(
                view.area(),
                KeyEvent.KEY_PRESSED,
                0,
                modifiers,
                keyCode,
                KeyEvent.CHAR_UNDEFINED)));
  }

  private static DiffView view(String name, String before, String after) throws Exception {
    return call(() -> new DiffView(name, before, after));
  }

  private static List<String> shown(DiffView view) throws Exception {
    return List.of(call(view::shownText).split("\n", -1));
  }

  private static String currentLine(DiffView view) throws Exception {
    return call(() -> {
      var area = view.area();
      int line = area.getLineOfOffset(area.getCaretPosition());
      return area.getText(
          area.getLineStartOffset(line),
          area.getLineEndOffset(line)
              - area.getLineStartOffset(line)
              - (line < area.getLineCount() - 1 ? 1 : 0));
    });
  }

  private static JButton button(DiffView view, String text) {
    return all(view, JButton.class).stream()
        .filter(button -> text.equals(button.getText()))
        .findFirst()
        .orElseThrow();
  }

  private static String positionText(DiffView view) {
    return all(view, JLabel.class).stream()
        .map(JLabel::getText)
        .filter(text -> text.startsWith("Change ") || text.endsWith(" changes"))
        .findFirst()
        .orElse("");
  }

  private static List<String> texts(DiffView view) {
    return all(view, JLabel.class).stream().map(JLabel::getText).toList();
  }

  private static <T extends Component> List<T> all(Container root, Class<T> type) {
    var found = new ArrayList<T>();
    for (var child : root.getComponents()) {
      if (type.isInstance(child)) {
        found.add(type.cast(child));
      }
      if (child instanceof Container container) {
        found.addAll(all(container, type));
      }
    }
    return found;
  }

  private static <T> T call(Callable<T> task) throws Exception {
    var result = new AtomicReference<T>();
    var failure = new AtomicReference<Exception>();
    SwingUtilities.invokeAndWait(() -> {
      try {
        result.set(task.call());
      } catch (Exception e) {
        failure.set(e);
      }
    });
    if (failure.get() != null) {
      throw failure.get();
    }
    return result.get();
  }

  private static void run(Callable<?> task) throws Exception {
    call(task);
  }

  private static String resource(String name) {
    try (var in = DiffViewTest.class.getResourceAsStream(name)) {
      return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
