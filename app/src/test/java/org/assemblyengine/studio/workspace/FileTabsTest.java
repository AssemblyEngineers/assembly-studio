package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.KeyboardFocusManager;
import java.awt.Point;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.imageio.ImageIO;
import javax.swing.AbstractButton;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.StatusBar;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.editor.FileTabs;
import org.assemblyengine.studio.workspace.editor.FileTabs.Hit;
import org.assemblyengine.studio.workspace.editor.SessionOperations;
import org.assemblyengine.studio.workspace.editor.TabTitle;
import org.assemblyengine.studio.workspace.site.WorkspaceProblems;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// The file strip as a person uses it: pressing, dragging and releasing on the tabs, and the close
/// prompt that follows. Events go to the strip itself, as AWT delivers them, and each test checks
/// that no decorative child takes a press first.
class FileTabsTest {
  private static final String SOURCE = "site example {\n  language = 1\n}\n";
  private static final Path A = Path.of("a.ae");
  private static final Path B = Path.of("b.ae");
  private static final Path C = Path.of("c.ae");

  @TempDir Path root;

  private Theme theme = Theme.DARK;
  private boolean shown;
  private EditorPanel panel;
  private FileTabs tabs;
  private DocumentActions actions;
  private final List<DialogScaffold> prompts = new ArrayList<>();
  private final AtomicReference<Answer> answer = new AtomicReference<>(Answer.CANCEL);
  private final List<Path> published = new ArrayList<>();
  private final List<String> messages = new ArrayList<>();

  private enum Answer {
    SAVE,
    DISCARD,
    CANCEL
  }

  @AfterEach
  void close() throws Exception {
    if (panel != null) {
      onEdt(() -> {
        panel.removeNotify();
        panel.dispose();
        return null;
      });
    }
  }

  // ---- hit areas

  @Test
  void textPaddingBadgesAndCloseMarkEachHitTheirOwnPart() throws Exception {
    open(A, B);
    onEdt(() -> {
      select(A);
      type("\n# unsaved\n");
      panel.current().saving(true);
      ((TabTitle) tabs.getTabComponentAt(0)).mark(true, true);
      layout();
      var title = (TabTitle) tabs.getTabComponentAt(0);
      var bounds = tabs.getBoundsAt(0);
      var parts = new ArrayList<Component>();
      for (var child : title.getComponents()) {
        if (child.isVisible()
            && child.getName() != null
            && !"closeDesignFile".equals(child.getName())) {
          parts.add(child);
        }
      }
      assertEquals(
          List.of("tabTitleName", "tabErrorMark", "unsavedDesignFile", "savingDesignFile"),
          parts.stream().map(Component::getName).toList());
      for (var part : parts) {
        var point = center(part);
        assertEquals(new Hit.Body(0), tabs.hit(point), part.getName());
        assertSame(tabs, pressTarget(point), "a decorative child must not take the press");
      }
      assertEquals(
          new Hit.Body(0), tabs.hit(new Point(bounds.x + 1, bounds.y + bounds.height / 2)));
      assertEquals(
          new Hit.Body(0),
          tabs.hit(new Point(bounds.x + bounds.width - 1, bounds.y + bounds.height / 2)));
      var mark = center(named(title, "closeDesignFile"));
      assertEquals(new Hit.Close(0), tabs.hit(mark));
      assertSame(tabs, pressTarget(mark));
      int reach = StudioTheme.px("space-4");
      var markBox = SwingUtilities.convertRectangle(title, title.closeBounds(), tabs);
      assertEquals(new Hit.Close(0), tabs.hit(new Point(markBox.x - reach + 1, mark.y)));
      assertEquals(new Hit.Body(0), tabs.hit(new Point(markBox.x - reach - 2, mark.y)));
      assertEquals(new Hit.Gap(), tabs.hit(new Point(tabs.getWidth() - 1, bounds.y + 1)));
      return null;
    });
  }

  // ---- close

  @Test
  void closingAnInactiveFileLeavesTheActiveDraftCaretAndHistoryAlone() throws Exception {
    open(A, B, C);
    onEdt(() -> {
      select(B);
      type("\n# draft\n");
      panel.selectedEditor().area().setCaretPosition(7);
      var editor = panel.selectedEditor();
      var text = editor.area().getText();
      layout();
      click(closeMark(0));
      assertEquals(List.of(B, C), files());
      assertEquals(B, panel.currentFile());
      assertSame(editor, panel.selectedEditor());
      assertEquals(text, editor.area().getText());
      assertEquals(7, editor.area().getCaretPosition());
      assertTrue(panel.currentDirty());
      assertTrue(editor.area().canUndo());
      assertEquals(List.of(), published, "no selection was published for the closed file");
      return null;
    });
  }

  @Test
  void closingADirtyFileThatIsNotActiveAsksAboutThatFileAndCancelChangesNothing() throws Exception {
    open(A, B, C);
    onEdt(() -> {
      select(A);
      type("\n# draft\n");
      select(C);
      var draft = tab(A).editor.area().getText();
      layout();
      answer.set(Answer.CANCEL);
      click(closeMark(0));
      assertEquals(1, prompts.size());
      assertEquals("Save changes to a.ae?", prompts.getFirst().headingText());
      assertEquals(List.of(A, B, C), files());
      assertEquals(C, panel.currentFile());
      assertEquals(draft, tab(A).editor.area().getText());
      assertTrue(tab(A).buffer.dirty());
      return null;
    });
  }

  @Test
  void discardingClosesOnlyThePressedFileAndKeepsTheActiveOne() throws Exception {
    open(A, B);
    onEdt(() -> {
      select(A);
      type("\n# draft\n");
      select(B);
      layout();
      answer.set(Answer.DISCARD);
      click(closeMark(0));
      assertEquals(List.of(B), files());
      assertEquals(B, panel.currentFile());
      return null;
    });
    assertEquals(SOURCE, Files.readString(root.resolve(A)), "discarding wrote nothing");
  }

  @Test
  void savingBeforeCloseWritesThePressedFileNotTheActiveOne() throws Exception {
    open(A, B);
    onEdt(() -> {
      select(A);
      type("\n# from a\n");
      select(B);
      type("\n# from b\n");
      layout();
      answer.set(Answer.SAVE);
      click(closeMark(0));
      return null;
    });
    awaitTrue(() -> onEdt(() -> files().equals(List.of(B))));
    assertEquals(SOURCE + "\n# from a\n", Files.readString(root.resolve(A)));
    assertEquals(SOURCE, Files.readString(root.resolve(B)));
    onEdt(() -> {
      assertEquals(B, panel.currentFile());
      assertTrue(panel.currentDirty(), "the active draft is still unsaved");
      return null;
    });
  }

  @Test
  void aSaveOrOtherFileOperationInFlightKeepsTheTabOpen() throws Exception {
    open(A, B);
    onEdt(() -> {
      layout();
      panel.setFileOperationBusy(true);
      click(closeMark(0));
      assertEquals(List.of(A, B), files());
      panel.setFileOperationBusy(false);
      click(closeMark(0));
      assertEquals(List.of(B), files());
      return null;
    });
  }

  @Test
  void pressingTheMarkAndReleasingElsewhereDoesNothing() throws Exception {
    open(A, B);
    onEdt(() -> {
      select(B);
      layout();
      var mark = center(named(tabs.getTabComponentAt(0), "closeDesignFile"));
      var elsewhere = center(named(tabs.getTabComponentAt(1), "tabTitleName"));
      send(MouseEvent.MOUSE_PRESSED, mark, MouseEvent.BUTTON1);
      send(MouseEvent.MOUSE_DRAGGED, elsewhere, MouseEvent.BUTTON1);
      send(MouseEvent.MOUSE_RELEASED, elsewhere, MouseEvent.BUTTON1);
      assertEquals(List.of(A, B), files());
      assertEquals(B, panel.currentFile(), "the press did not select the file either");
      return null;
    });
  }

  @Test
  void middleClickClosesTheFileUnderThePointerOnlyWhenReleasedOnIt() throws Exception {
    open(A, B, C);
    onEdt(() -> {
      select(C);
      layout();
      var onB = center(named(tabs.getTabComponentAt(1), "tabTitleName"));
      var onC = center(named(tabs.getTabComponentAt(2), "tabTitleName"));
      send(MouseEvent.MOUSE_PRESSED, onB, MouseEvent.BUTTON2);
      send(MouseEvent.MOUSE_RELEASED, onC, MouseEvent.BUTTON2);
      assertEquals(List.of(A, B, C), files());
      send(MouseEvent.MOUSE_PRESSED, onB, MouseEvent.BUTTON2);
      send(MouseEvent.MOUSE_RELEASED, onB, MouseEvent.BUTTON2);
      assertEquals(List.of(A, C), files());
      assertEquals(C, panel.currentFile());
      return null;
    });
  }

  @Test
  void duplicateNamesAndLongPathsCloseTheFileThatWasPressed() throws Exception {
    var north = Path.of("line_07", "sector_15", "piers.ae");
    var south = Path.of("line_06", "sector_15", "piers.ae");
    var long_ =
        Path.of(
            "a_very_long_folder_name_for_the_western_retaining_wall_sector_fourteen", "piers.ae");
    open(north, south, long_);
    onEdt(() -> {
      layout();
      assertEquals("Close " + south, tabs.getToolTipText(moveEvent(closeMark(1))));
      click(closeMark(1));
      assertEquals(List.of(north, long_), files());
      layout();
      click(closeMark(1));
      assertEquals(List.of(north), files());
      return null;
    });
  }

  // ---- reorder

  @Test
  void draggingShowsTheDropPositionAndDroppingMovesTheFileWithEverythingItHolds() throws Exception {
    open(A, B, C);
    onEdt(() -> {
      select(A);
      type("\n# draft\n");
      panel.selectedEditor().area().setCaretPosition(9);
      var editor = panel.selectedEditor();
      var text = editor.area().getText();
      published.clear();
      layout();
      var from = center(named(tabs.getTabComponentAt(0), "tabTitleName"));
      var end = rightHalf(2);
      send(MouseEvent.MOUSE_PRESSED, from, MouseEvent.BUTTON1);
      send(MouseEvent.MOUSE_DRAGGED, end, MouseEvent.BUTTON1);
      var bar = tabs.dropIndicator().orElseThrow();
      var last = tabs.getBoundsAt(2);
      assertTrue(Math.abs(bar.x - (last.x + last.width)) <= bar.width, "the bar is after c");
      assertEquals(List.of(A, B, C), files(), "nothing moves before the drop");
      send(MouseEvent.MOUSE_RELEASED, end, MouseEvent.BUTTON1);
      assertEquals(List.of(B, C, A), files());
      assertEquals(List.of(B, C, A), strip());
      assertEquals(A, panel.currentFile());
      assertSame(editor, panel.selectedEditor());
      assertEquals(text, editor.area().getText());
      assertEquals(9, editor.area().getCaretPosition());
      assertTrue(editor.area().canUndo());
      assertTrue(panel.currentDirty());
      assertEquals(List.of(), published, "no transient selection was published");
      assertTrue(tabs.dropIndicator().isEmpty());
      return null;
    });
  }

  @Test
  void escapeCancelsADragAndTheReleaseThatFollowsDoesNothing() throws Exception {
    open(A, B, C);
    onEdt(() -> {
      layout();
      var from = center(named(tabs.getTabComponentAt(0), "tabTitleName"));
      var end = rightHalf(2);
      send(MouseEvent.MOUSE_PRESSED, from, MouseEvent.BUTTON1);
      send(MouseEvent.MOUSE_DRAGGED, end, MouseEvent.BUTTON1);
      assertTrue(tabs.dropIndicator().isPresent());
      var escape =
          new KeyEvent(
              tabs, KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_ESCAPE, KeyEvent.CHAR_UNDEFINED);
      KeyboardFocusManager.getCurrentKeyboardFocusManager().dispatchEvent(escape);
      assertTrue(tabs.dropIndicator().isEmpty());
      send(MouseEvent.MOUSE_DRAGGED, end, MouseEvent.BUTTON1);
      send(MouseEvent.MOUSE_RELEASED, end, MouseEvent.BUTTON1);
      assertEquals(List.of(A, B, C), files());
      return null;
    });
  }

  @Test
  void aClickWithSlightMovementIsStillAClick() throws Exception {
    open(A, B, C);
    onEdt(() -> {
      select(C);
      layout();
      var press = center(named(tabs.getTabComponentAt(0), "tabTitleName"));
      var nudge = new Point(press.x + 2, press.y + 1);
      send(MouseEvent.MOUSE_PRESSED, press, MouseEvent.BUTTON1);
      send(MouseEvent.MOUSE_DRAGGED, nudge, MouseEvent.BUTTON1);
      assertTrue(tabs.dropIndicator().isEmpty());
      send(MouseEvent.MOUSE_RELEASED, nudge, MouseEvent.BUTTON1);
      assertEquals(List.of(A, B, C), files());
      assertEquals(A, panel.currentFile(), "the press selected the file");
      return null;
    });
  }

  @Test
  void draggingOverItsOwnPlaceMovesNothingAndShowsNoBar() throws Exception {
    open(A, B, C);
    onEdt(() -> {
      layout();
      var press = center(named(tabs.getTabComponentAt(1), "tabTitleName"));
      var nearby = new Point(press.x + 12, press.y);
      send(MouseEvent.MOUSE_PRESSED, press, MouseEvent.BUTTON1);
      send(MouseEvent.MOUSE_DRAGGED, nearby, MouseEvent.BUTTON1);
      assertTrue(tabs.dropIndicator().isEmpty());
      send(MouseEvent.MOUSE_RELEASED, nearby, MouseEvent.BUTTON1);
      assertEquals(List.of(A, B, C), files());
      return null;
    });
  }

  @Test
  void overflowingTabsScrollWhileDraggingNearTheEnd() throws Exception {
    var many = new ArrayList<Path>();
    for (int i = 0; i < 14; i++) many.add(Path.of("design_file_number_" + i + ".ae"));
    open(many.toArray(Path[]::new));
    onEdt(() -> {
      panel.setSize(520, 400);
      select(many.getFirst());
      layout();
      var viewport = tabs.tabViewport();
      assertTrue(viewport.getViewSize().width > viewport.getWidth(), "the tabs overflow");
      var from = center(named(tabs.getTabComponentAt(0), "tabTitleName"));
      send(MouseEvent.MOUSE_PRESSED, from, MouseEvent.BUTTON1);
      var nearEnd = new Point(viewport.getX() + viewport.getWidth() - 4, from.y);
      send(MouseEvent.MOUSE_DRAGGED, nearEnd, MouseEvent.BUTTON1);
      return null;
    });
    awaitTrue(() -> onEdt(() -> tabs.tabViewport().getViewPosition().x > 0));
    onEdt(() -> {
      var viewport = tabs.tabViewport();
      var release = new Point(viewport.getX() + viewport.getWidth() - 4, tabs.getBoundsAt(0).y + 4);
      send(MouseEvent.MOUSE_RELEASED, release, MouseEvent.BUTTON1);
      assertNotEquals(many.getFirst(), files().getFirst(), "the file moved past the first screen");
      assertEquals(many.size(), files().size());
      assertEquals(files(), strip());
      return null;
    });
  }

  // ---- tabs that change under the pointer

  @Test
  void aFileClosedElsewhereDuringAPressDoesNotPassTheCloseToItsNeighbour() throws Exception {
    open(A, B, C);
    onEdt(() -> {
      layout();
      var mark = closeMark(1);
      send(MouseEvent.MOUSE_PRESSED, mark, MouseEvent.BUTTON1);
      panel.removeTab(tab(A));
      layout();
      send(MouseEvent.MOUSE_RELEASED, closeMark(1), MouseEvent.BUTTON1);
      assertEquals(List.of(B, C), files(), "the press was on b, the release was on c");
      return null;
    });
  }

  @Test
  void aFileClosedElsewhereDuringADragStillMovesTheFileThatWasPickedUp() throws Exception {
    open(A, B, C);
    onEdt(() -> {
      layout();
      var from = center(named(tabs.getTabComponentAt(1), "tabTitleName"));
      send(MouseEvent.MOUSE_PRESSED, from, MouseEvent.BUTTON1);
      send(MouseEvent.MOUSE_DRAGGED, rightHalf(2), MouseEvent.BUTTON1);
      panel.removeTab(tab(A));
      layout();
      var end = rightHalf(1);
      send(MouseEvent.MOUSE_DRAGGED, end, MouseEvent.BUTTON1);
      send(MouseEvent.MOUSE_RELEASED, end, MouseEvent.BUTTON1);
      assertEquals(List.of(C, B), files());
      return null;
    });
  }

  @Test
  void closingTheDraggedFileElsewhereEndsItsDrag() throws Exception {
    open(A, B, C);
    onEdt(() -> {
      layout();
      var from = center(named(tabs.getTabComponentAt(0), "tabTitleName"));
      var end = rightHalf(2);
      send(MouseEvent.MOUSE_PRESSED, from, MouseEvent.BUTTON1);
      send(MouseEvent.MOUSE_DRAGGED, end, MouseEvent.BUTTON1);
      panel.removeTab(tab(A));
      assertTrue(tabs.dropIndicator().isEmpty());
      send(MouseEvent.MOUSE_RELEASED, end, MouseEvent.BUTTON1);
      assertEquals(List.of(B, C), files());
      return null;
    });
  }

  @Test
  void anotherButtonDuringADragEndsItAndGivesEscapeBack() throws Exception {
    open(A, B, C);
    onEdt(() -> {
      layout();
      var from = center(named(tabs.getTabComponentAt(0), "tabTitleName"));
      var end = rightHalf(2);
      send(MouseEvent.MOUSE_PRESSED, from, MouseEvent.BUTTON1);
      send(MouseEvent.MOUSE_DRAGGED, end, MouseEvent.BUTTON1);
      send(MouseEvent.MOUSE_PRESSED, end, MouseEvent.BUTTON2);
      assertTrue(tabs.dropIndicator().isEmpty());
      var escape =
          new KeyEvent(
              tabs, KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_ESCAPE, KeyEvent.CHAR_UNDEFINED);
      KeyboardFocusManager.getCurrentKeyboardFocusManager().dispatchEvent(escape);
      assertFalse(escape.isConsumed(), "Escape belongs to the rest of the window again");
      return null;
    });
  }

  // ---- keyboard

  @Test
  void movingByKeyboardKeepsTheActiveFileAndStopsAtTheEnds() throws Exception {
    open(A, B, C);
    onEdt(() -> {
      select(B);
      type("\n# draft\n");
      var editor = panel.selectedEditor();
      published.clear();
      assertNull(panel.moveTabReason(-1));
      assertTrue(panel.moveCurrentTab(-1));
      assertEquals(List.of(B, A, C), files());
      assertEquals(List.of(B, A, C), strip());
      assertEquals("This file is already first.", panel.moveTabReason(-1));
      assertFalse(panel.moveCurrentTab(-1));
      assertTrue(panel.moveCurrentTab(1));
      assertTrue(panel.moveCurrentTab(1));
      assertEquals(List.of(A, C, B), files());
      assertEquals("This file is already last.", panel.moveTabReason(1));
      assertSame(editor, panel.selectedEditor());
      assertEquals(B, panel.currentFile());
      assertTrue(panel.currentDirty());
      assertEquals(List.of(), published);
      return null;
    });
  }

  @Test
  void theMoveCommandsAreRegisteredWithKeysNoOtherActionUses() {
    for (var id : List.of("file.move-tab-left", "file.move-tab-right")) {
      var action = Actions.get(id);
      assertTrue(action.keyStroke() != null, id + " has a key");
      var sharing =
          Actions.all().stream()
              .filter(other -> !other.id().equals(id))
              .filter(other -> action.keyStroke().equals(other.keyStroke()))
              .map(other -> other.id())
              .toList();
      assertEquals(List.of(), sharing, id + " shares its key");
    }
    assertEquals("Move tab left", Actions.get("file.move-tab-left").name());
    assertEquals("Move tab right", Actions.get("file.move-tab-right").name());
  }

  @Test
  void afterAReorderSaveUndoAndCloseActOnTheFileNowShownThere() throws Exception {
    open(A, B, C);
    onEdt(() -> {
      for (var file : List.of(A, B, C)) {
        select(file);
        type("\n# edit " + file + "\n");
      }
      assertTrue(panel.moveTab(0, 2));
      assertEquals(List.of(B, C, A), files());
      select(A);
      panel.saveCurrent(outcome -> {});
      return null;
    });
    awaitTrue(() -> onEdt(() -> !panel.isBusy()));
    assertEquals(SOURCE + "\n# edit a.ae\n", Files.readString(root.resolve(A)));
    assertEquals(SOURCE, Files.readString(root.resolve(B)));
    onEdt(() -> {
      select(B);
      assertTrue(panel.textCommands().undo());
      assertEquals(SOURCE, tab(B).editor.area().getText());
      assertTrue(tab(C).editor.area().getText().contains("edit c.ae"));
      select(C);
      answer.set(Answer.DISCARD);
      actions.closeTab();
      assertEquals(List.of(B, A), files());
      return null;
    });
  }

  @Test
  void theReorderedOrderIsWhatTheNextOpenRestores() throws Exception {
    open(A, B, C);
    var saved =
        onEdt(() -> {
          panel.moveTab(2, 0);
          return panel.places();
        });
    assertEquals(
        List.of("c.ae", "a.ae", "b.ae"), saved.open().stream().map(tab -> tab.file()).toList());
    var reopened = new CountDownLatch(1);
    var second =
        onEdt(() -> {
          var next =
              new EditorPanel(
                  DemoSite.openLocal(root),
                  ignored -> {},
                  ignored -> null,
                  new SessionOperations(),
                  new UnavailableLanguageServer());
          next.restore(saved, reopened::countDown);
          return next;
        });
    try {
      assertTrue(reopened.await(5, TimeUnit.SECONDS));
      onEdt(() -> {
        assertEquals(
            List.of(C, A, B), second.openTabs().stream().map(t -> t.editor.file()).toList());
        return null;
      });
    } finally {
      onEdt(() -> {
        second.dispose();
        return null;
      });
    }
  }

  @Test
  void previousAndNextWrapAroundTheShownOrder() throws Exception {
    open(A, B, C);
    onEdt(() -> {
      select(A);
      assertTrue(panel.textCommands().previousTab());
      assertEquals(C, panel.currentFile());
      assertTrue(panel.textCommands().nextTab());
      assertEquals(A, panel.currentFile());
      return null;
    });
  }

  // ---- appearance

  @ParameterizedTest
  @EnumSource(Theme.class)
  void screenshotsShowTheCloseMarksBadgesAndDropBar(Theme shownTheme) throws Exception {
    theme = shownTheme;
    open(Path.of("site.ae"), Path.of("east-bank.ae"), Path.of("grade.ae"));
    onEdt(() -> {
      type("\n# draft\n");
      panel.setSize(640, 200);
      layout();
      capture("file-tabs-" + theme.id());
      var mark = closeMark(1);
      tabs.dispatchEvent(moveEvent(mark));
      capture("file-tabs-close-hover-" + theme.id());
      send(
          MouseEvent.MOUSE_PRESSED,
          center(named(tabs.getTabComponentAt(0), "tabTitleName")),
          MouseEvent.BUTTON1);
      send(MouseEvent.MOUSE_DRAGGED, rightHalf(1), MouseEvent.BUTTON1);
      assertTrue(tabs.dropIndicator().isPresent());
      capture("file-tabs-drag-" + theme.id());
      return null;
    });
  }

  private void capture(String name) throws Exception {
    var image = new BufferedImage(1280, 400, BufferedImage.TYPE_INT_RGB);
    var graphics = image.createGraphics();
    graphics.scale(2, 2);
    panel.printAll(graphics);
    graphics.dispose();
    var folder = Path.of("build", "screenshots");
    Files.createDirectories(folder);
    ImageIO.write(image, "png", folder.resolve(name + ".png").toFile());
  }

  // ---- harness

  private void open(Path... files) throws Exception {
    Files.writeString(root.resolve("site.ae"), SOURCE);
    for (var file : files) {
      var path = root.resolve(file);
      Files.createDirectories(path.getParent());
      Files.writeString(path, SOURCE);
    }
    onEdt(() -> {
      StudioTheme.install(theme);
      var site = DemoSite.openLocal(root);
      panel =
          new EditorPanel(
              site,
              messages::add,
              ignored -> null,
              new SessionOperations(),
              new UnavailableLanguageServer());
      tabs = (FileTabs) panel.paneHeader();
      var answers =
          new WorkspacePrompts(
              null,
              null,
              null,
              null,
              null,
              null,
              null,
              null,
              null,
              (title, dialog) -> {
                prompts.add(dialog);
                switch (answer.get()) {
                  case SAVE -> dialog.primaryButton().doClick(0);
                  case DISCARD -> button(dialog, "Discard changes").doClick(0);
                  case CANCEL -> dialog.closeButton().doClick(0);
                }
              },
              null,
              null);
      var dialogs = new DocumentDialogs(null, answers);
      var status = new StatusBar();
      var problems = new WorkspaceProblems(panel, status, () -> false);
      actions =
          new DocumentActions(
              root, panel, dialogs, problems, status, id -> {}, answers, Runnable::run, () -> null);
      panel.onCloseRequested(actions::closeTab);
      panel.onSelectedFileChanged(published::add);
      return null;
    });
    for (var file : files) {
      var opened = new CountDownLatch(1);
      SwingUtilities.invokeAndWait(() -> {
        panel.onStateChanged(() -> {
          if (file.equals(panel.currentFile()) && !panel.isBusy()) opened.countDown();
        });
        panel.open(file);
      });
      assertTrue(
          opened.await(5, TimeUnit.SECONDS),
          () ->
              "Editor did not open "
                  + file
                  + " current="
                  + onEdtQuiet(() ->
                      panel.currentFile()
                          + " busy="
                          + panel.isBusy()
                          + " tabs="
                          + panel.openTabs().size()
                          + " "
                          + messages));
    }
    published.clear();
  }

  /// Gives the editor a size and a peer so that the strip lays out as it does on screen. Caret
  /// moves made before this need no screen position for accessibility listeners.
  private void layout() {
    if (!shown) {
      panel.setSize(900, 600);
      panel.addNotify();
      shown = true;
    }
    layout(panel);
  }

  private List<Path> files() {
    return panel.openTabs().stream().map(tab -> tab.editor.file()).toList();
  }

  /// The order the strip shows, read from each title's own file name.
  private List<Path> strip() {
    var shown = new ArrayList<Path>();
    for (int i = 0; i < tabs.getTabCount(); i++) {
      shown.add(Path.of(tabs.getToolTipTextAt(i)));
    }
    return shown;
  }

  private EditorPanel.Tab tab(Path file) {
    return panel.openTabs().stream()
        .filter(t -> t.editor.file().equals(file))
        .findFirst()
        .orElseThrow();
  }

  private void select(Path file) {
    assertTrue(panel.selectPath(file));
    published.clear();
  }

  private void type(String text) {
    panel.selectedEditor().area().append(text);
  }

  private Point closeMark(int index) {
    return center(named(tabs.getTabComponentAt(index), "closeDesignFile"));
  }

  private Point rightHalf(int index) {
    var bounds = tabs.getBoundsAt(index);
    return new Point(bounds.x + bounds.width - 3, bounds.y + bounds.height / 2);
  }

  private void click(Point point) {
    send(MouseEvent.MOUSE_PRESSED, point, MouseEvent.BUTTON1);
    send(MouseEvent.MOUSE_RELEASED, point, MouseEvent.BUTTON1);
    layout();
  }

  private void send(int id, Point point, int button) {
    boolean down = id == MouseEvent.MOUSE_PRESSED || id == MouseEvent.MOUSE_DRAGGED;
    tabs.dispatchEvent(
        new MouseEvent(
            tabs,
            id,
            0,
            down ? InputEvent.getMaskForButton(button) : 0,
            point.x,
            point.y,
            0,
            0,
            1,
            false,
            id == MouseEvent.MOUSE_DRAGGED ? MouseEvent.NOBUTTON : button));
  }

  private MouseEvent moveEvent(Point point) {
    return new MouseEvent(
        tabs, MouseEvent.MOUSE_MOVED, 0, 0, point.x, point.y, 0, 0, 0, false, MouseEvent.NOBUTTON);
  }

  /// The component AWT would deliver a press to: the first at or above the deepest one that has any
  /// mouse listener.
  private Component pressTarget(Point point) {
    var hit = SwingUtilities.getDeepestComponentAt(tabs, point.x, point.y);
    for (var target = hit; target != null; target = target.getParent()) {
      if (target.getMouseListeners().length > 0
          || target.getMouseMotionListeners().length > 0
          || target instanceof FileTabs) return target;
    }
    throw new AssertionError("No mouse target at " + point);
  }

  private Point center(Component component) {
    assertTrue(component.isVisible());
    return SwingUtilities.convertPoint(
        component, component.getWidth() / 2, component.getHeight() / 2, tabs);
  }

  private static Component named(Component root, String name) {
    if (name.equals(root.getName())) return root;
    if (root instanceof Container container) {
      for (var child : container.getComponents()) {
        var found = findNamed(child, name);
        if (found != null) return found;
      }
    }
    throw new AssertionError("No component named " + name);
  }

  private static Component findNamed(Component root, String name) {
    if (name.equals(root.getName())) return root;
    if (root instanceof Container container) {
      for (var child : container.getComponents()) {
        var found = findNamed(child, name);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static AbstractButton button(Component root, String text) {
    if (root instanceof AbstractButton button && text.equals(button.getText())) return button;
    if (root instanceof Container container) {
      for (var child : container.getComponents()) {
        try {
          return button(child, text);
        } catch (AssertionError missing) {
          // Keep looking in the siblings.
        }
      }
    }
    throw new AssertionError("No button " + text);
  }

  private static void layout(Container parent) {
    parent.doLayout();
    for (var child : parent.getComponents()) {
      if (child instanceof Container container) layout(container);
    }
  }

  private static void awaitTrue(ThrowingCondition condition) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (!condition.met()) {
      if (System.nanoTime() > deadline) throw new AssertionError("Condition not met in time");
      Thread.sleep(20);
    }
  }

  private interface ThrowingCondition {
    boolean met() throws Exception;
  }

  private static String onEdtQuiet(Callable<String> c) {
    try {
      return onEdt(c);
    } catch (Exception e) {
      return e.toString();
    }
  }
}
