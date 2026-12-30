package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.event.ActionEvent;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.imageio.ImageIO;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.documents.NewDesignFile;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.workspace.editor.BlockMove;
import org.assemblyengine.studio.workspace.setup.ExampleDesign;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class NewDesignFileDialogTest {
  @TempDir Path root;
  private final List<Path> created = new ArrayList<>();
  private final List<Path> left = new ArrayList<>();
  private String blocked;

  @BeforeEach
  void site() throws IOException {
    Files.writeString(root.resolve("site.ae"), "site demo {}\n");
  }

  private DialogScaffold dialog(String suggested) {
    return dialog(suggested, INLINE);
  }

  private DialogScaffold dialog(String suggested, NewDesignFileDialog.Io io) {
    return NewDesignFileDialog.createScaffold(
        root, suggested, () -> blocked, io, created::add, left::add);
  }

  /// Does the work at once, for the tests that are not about waiting.
  static final NewDesignFileDialog.Io INLINE =
      new NewDesignFileDialog.Io() {
        @Override
        public <T> void run(Supplier<T> work, Consumer<T> done) {
          done.accept(work.get());
        }
      };

  /// A worker the test steps by hand: each piece of work waits to be run, and its result waits to
  /// be delivered.
  private static final class Stepped implements NewDesignFileDialog.Io {
    private final List<Supplier<Runnable>> waiting = new ArrayList<>();

    @Override
    public <T> void run(Supplier<T> work, Consumer<T> done) {
      waiting.add(() -> {
        T result = work.get();
        return () -> done.accept(result);
      });
    }

    /// Runs the oldest waiting work and returns what delivers its result.
    Runnable work() {
      return waiting.removeFirst().get();
    }
  }

  private List<String> siteFiles() {
    try (var files = Files.walk(root)) {
      return files
          .filter(file -> !file.equals(root))
          .map(file -> root.relativize(file).toString().replace('\\', '/'))
          .sorted()
          .toList();
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
  }

  @Test
  void createMakesTheEmptyFileClosesAndHandsItOver() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var dialog = dialog("");
      var field = field(dialog);
      assertSame(dialog.primaryButton(), dialog.defaultButton(), "Return creates the file");
      assertEquals("Create", dialog.primaryButton().getText());
      assertEquals("Cancel", dialog.closeButton().getText());
      assertEquals(NewDesignFileDialog.ACTION, dialog.primaryButton().getActionCommand());
      field.setText("platform");
      dialog.primaryButton().doClick();
      assertTrue(dialog.dismissed());
      assertEquals(List.of(Path.of("platform.ae")), created);
      assertEquals(List.of("platform.ae", "site.ae"), siteFiles());
      assertEquals("", read("platform.ae"));
    });
  }

  @Test
  void aFolderInTheNameIsCreatedWithTheFile() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var dialog = dialog("plots/");
      var field = field(dialog);
      assertEquals("plots/", field.getText());
      assertEquals(6, field.getCaretPosition(), "the name is typed after the folder");
      assertNull(field.getSelectedText());
      field.setText("plots/east.ae");
      dialog.primaryButton().doClick();
      assertEquals(List.of(Path.of("plots", "east.ae")), created);
      assertEquals(List.of("plots", "plots/east.ae", "site.ae"), siteFiles());
    });
  }

  @Test
  void worldFolderSuggestionsAndExampleUseTheInspectedAssembly() throws Exception {
    root = root.toRealPath();
    Files.delete(root.resolve("site.ae"));
    Files.createDirectories(root.resolve("bay/bay/inner"));
    Files.writeString(root.resolve("world.ae"), "world hall { format = 2 language = 1 }");
    Files.writeString(
        root.resolve("bay/assembly.ae"),
        "assembly bay { dimension = \"minecraft:overworld\" bounds = { min = [3,4,5] max = [3,9,5] } }");
    Files.writeString(
        Files.createDirectory(root.resolve(".ae-world")).resolve("format.json"),
        "{\"features\":[],\"format\":2,\"world\":\"hall\"}");
    var world =
        new WorldInspection.World(
            WorldFormat.read(root, "hall", "bay"),
            new WorldInspection.Assembly(
                "bay",
                "minecraft:overworld",
                new WorldInspection.Point(3, 4, 5),
                new WorldInspection.Point(3, 9, 5)),
            null);
    var site = DemoSite.openWorld(world);
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var names = new NewDesignFile.Names(site);
      var folder =
          NewDesignFileDialog.createScaffold(
              names,
              names.suggestion("bay/bay/inner/"),
              () -> blocked,
              INLINE,
              created::add,
              left::add);
      assertEquals("bay/inner/", field(folder).getText());
      field(folder).setText(field(folder).getText() + "door");
      folder.primaryButton().doClick();
      var example =
          NewDesignFileDialog.exampleScaffold(
              site,
              () -> blocked,
              INLINE,
              bounds -> ExampleDesign.text(bounds, (x, z) -> 6),
              created::add,
              left::add);
      example.primaryButton().doClick();
    });
    assertEquals(List.of(Path.of("bay/bay/inner/door.ae"), Path.of("bay/example.ae")), created);
    assertTrue(read("bay/example.ae").contains("box = { min = [3, 7, 5] max = [3, 7, 5] }"));
  }

  @Test
  void aSuggestedNameIsSelectedSoTypingReplacesIt() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      assertEquals("platform.ae", field(dialog("platform.ae")).getSelectedText());
    });
  }

  @Test
  void aSuggestedNameTheSiteAlreadyHasIsRefusedAsTheDialogOpens() throws Exception {
    Files.writeString(root.resolve("platform.ae"), "cells platform {}\n");
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var worker = new Stepped();
      var dialog = dialog("platform.ae", worker);
      assertEquals(1, worker.waiting.size(), "the check starts with the dialog");
      assertTrue(Buttons.acts(dialog.primaryButton()), "and does not hold the dialog up");
      worker.work().run();
      assertEquals("platform.ae already exists. Choose another name.", problem(dialog).getText());
      assertEquals(StudioTheme.color("danger-text"), problem(dialog).getForeground());
      assertFalse(dialog.dismissed());
      assertEquals("cells platform {}\n", read("platform.ae"));

      // A free name, a folder and no suggestion say nothing, and the last two check nothing.
      var free = dialog("deck.ae", worker);
      worker.work().run();
      assertTrue(hint(free).getText().startsWith("Put a folder before the name"));
      assertFalse(problem(free).isVisible());
      dialog("plots/", worker);
      dialog("", worker);
      assertTrue(worker.waiting.isEmpty());

      // An answer that arrives after the builder typed another name is not shown for it.
      var retyped = dialog("platform.ae", worker);
      field(retyped).setText("deck");
      worker.work().run();
      assertTrue(hint(retyped).getText().startsWith("Put a folder before the name"));
      assertFalse(problem(retyped).isVisible());
      assertTrue(created.isEmpty());
    });
  }

  @Test
  void aRefusedNameStaysOpenSaysWhyAndWritesNothing() throws Exception {
    Files.writeString(root.resolve("platform.ae"), "cells platform {}\n");
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var dialog = dialog("");
      var field = field(dialog);
      var refusals =
          List.of(
              List.of("", "Enter a name for the design file."),
              List.of("platform", "platform.ae already exists. Choose another name."),
              List.of("site", "site.ae holds the site block. Choose another name."),
              List.of(
                  "data/roads",
                  "The engine reads the files in data as data, not as design files."
                      + " Choose another folder."),
              List.of(
                  "../outside",
                  "The name can’t use . or .. as a folder. A design file stays in the site"
                      + " folder."));
      for (var refusal : refusals) {
        field.setText(refusal.get(0));
        dialog.primaryButton().doClick();
        assertFalse(dialog.dismissed(), refusal.get(0));
        assertEquals(refusal.get(1), problem(dialog).getText());
        assertEquals(StudioTheme.color("danger-text"), problem(dialog).getForeground());
        assertEquals(refusal.get(1), field.getAccessibleContext().getAccessibleDescription());
      }
      assertTrue(created.isEmpty());
      assertEquals(List.of("platform.ae", "site.ae"), siteFiles());
      assertEquals("cells platform {}\n", read("platform.ae"));
      // The corrected name goes through in the same dialog.
      field.setText("deck");
      dialog.primaryButton().doClick();
      assertTrue(dialog.dismissed());
      assertEquals(List.of(Path.of("deck.ae")), created);
    });
  }

  @Test
  void cancelWritesNothing() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var dialog = dialog("");
      field(dialog).setText("plots/east");
      dialog.closeButton().doClick();
      assertTrue(dialog.dismissed());
      assertTrue(created.isEmpty());
      assertEquals(List.of("site.ae"), siteFiles());

      var escaped = dialog("");
      field(escaped).setText("plots/east");
      escaped
          .getActionMap()
          .get(DialogScaffold.DISMISS)
          .actionPerformed(new ActionEvent(escaped, 0, ""));
      assertTrue(escaped.dismissed());
      assertTrue(created.isEmpty());
      assertEquals(List.of("site.ae"), siteFiles());
    });
  }

  @Test
  void aSiteThatBecameBusyRefusesAndWritesNothing() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var dialog = dialog("");
      field(dialog).setText("platform");
      blocked = "Wait for the agent to finish before creating a design file.";
      dialog.primaryButton().doClick();
      assertFalse(dialog.dismissed());
      assertEquals(blocked, problem(dialog).getText());
      assertTrue(created.isEmpty());
      assertEquals(List.of("site.ae"), siteFiles());
      blocked = null;
      dialog.primaryButton().doClick();
      assertEquals(List.of(Path.of("platform.ae")), created);
    });
  }

  @Test
  void createWaitsOnTheWorkerWithCancelStillWorking() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var worker = new Stepped();
      var dialog = dialog("", worker);
      var field = field(dialog);
      field.setText("platform");
      dialog.primaryButton().doClick();
      // The press returns with nothing read or written yet.
      assertEquals(List.of("site.ae"), siteFiles());
      assertFalse(dialog.dismissed());
      assertFalse(dialog.primaryButton().isEnabled(), "Create waits for the answer");
      assertFalse(field.isEditable(), "the name being created cannot change");
      assertTrue(Buttons.acts(dialog.closeButton()), "Cancel still works");
      dialog.primaryButton().doClick();
      assertEquals(1, worker.waiting.size(), "a second press starts no second file");

      var deliver = worker.work();
      assertEquals(List.of("platform.ae", "site.ae"), siteFiles());
      assertTrue(created.isEmpty(), "the file is handed over on the event thread");
      deliver.run();
      assertTrue(dialog.dismissed());
      assertEquals(List.of(Path.of("platform.ae")), created);
    });
  }

  @Test
  void anExampleReadsBoundsAndWritesOnTheWorkerWithTerrainSampledBetweenThem() throws Exception {
    var worker = new Stepped();
    var dialog = openExample(worker);
    SwingUtilities.invokeAndWait(worker.work());

    SwingUtilities.invokeAndWait(() -> {
      dialog.primaryButton().doClick();
      assertFalse(dialog.primaryButton().isEnabled());
      assertTrue(Buttons.acts(dialog.closeButton()));
    });
    var manifest = root.resolve("site.ae");
    Files.writeString(manifest, "site demo { bounds = { min = [3, 4, 5] max = [3, 9, 5] } }\n");
    var boundsRead = worker.work();
    Files.writeString(manifest, "site demo {}\n");
    SwingUtilities.invokeAndWait(boundsRead);
    assertFalse(Files.exists(root.resolve("example.ae")), "rendering does not take the name");

    var written = worker.work();
    assertTrue(read("example.ae").contains("box = { min = [3, 7, 5] max = [3, 7, 5] }"));
    assertTrue(created.isEmpty(), "publication waits for the event thread");
    SwingUtilities.invokeAndWait(written);
    assertEquals(List.of(Path.of("example.ae")), created);
    SwingUtilities.invokeAndWait(() -> assertTrue(dialog.dismissed()));
  }

  @Test
  void aNameTakenWhileTheExampleIsPreparedStaysWithItsWriter() throws Exception {
    var worker = new Stepped();
    var dialog = openExample(worker);
    SwingUtilities.invokeAndWait(worker.work());
    SwingUtilities.invokeAndWait(() -> dialog.primaryButton().doClick());
    SwingUtilities.invokeAndWait(worker.work());

    Files.writeString(root.resolve("example.ae"), "cells mine {}\n");
    SwingUtilities.invokeAndWait(worker.work());
    SwingUtilities.invokeAndWait(() -> {
      assertEquals("example.ae already exists. Choose another name.", problem(dialog).getText());
      assertTrue(Buttons.acts(dialog.primaryButton()));
      assertFalse(dialog.dismissed());
    });
    assertEquals("cells mine {}\n", read("example.ae"));
    assertTrue(created.isEmpty());
  }

  @Test
  void cancellingWhileExampleBoundsAreReadStartsNoWrite() throws Exception {
    var worker = new Stepped();
    var dialog = openExample(worker);
    SwingUtilities.invokeAndWait(worker.work());
    SwingUtilities.invokeAndWait(() -> dialog.primaryButton().doClick());
    var boundsRead = worker.work();
    SwingUtilities.invokeAndWait(() -> {
      dialog.closeButton().doClick();
      boundsRead.run();
    });
    assertTrue(worker.waiting.isEmpty());
    assertEquals(List.of("site.ae"), siteFiles());
  }

  @Test
  void anExampleWrittenBeforeCancelIsListedWithoutBeingOpened() throws Exception {
    var worker = new Stepped();
    var dialog = openExample(worker);
    SwingUtilities.invokeAndWait(worker.work());
    SwingUtilities.invokeAndWait(() -> dialog.primaryButton().doClick());
    SwingUtilities.invokeAndWait(worker.work());
    var written = worker.work();
    SwingUtilities.invokeAndWait(() -> {
      dialog.closeButton().doClick();
      written.run();
    });
    SwingUtilities.invokeAndWait(worker.work());
    assertTrue(created.isEmpty());
    assertEquals(List.of(Path.of("example.ae")), left);
    assertTrue(read("example.ae").contains("cells example_floor"));
  }

  @Test
  void anExampleRechecksAdmissionAfterReadingBounds() throws Exception {
    var worker = new Stepped();
    var dialog = openExample(worker);
    SwingUtilities.invokeAndWait(worker.work());
    SwingUtilities.invokeAndWait(() -> dialog.primaryButton().doClick());
    var boundsRead = worker.work();
    SwingUtilities.invokeAndWait(() -> {
      blocked = "Wait for the agent to finish before creating a design file.";
      boundsRead.run();
      assertEquals(blocked, problem(dialog).getText());
      assertTrue(Buttons.acts(dialog.primaryButton()));
    });
    assertTrue(worker.waiting.isEmpty());
    assertEquals(List.of("site.ae"), siteFiles());
  }

  private DialogScaffold openExample(Stepped worker) throws Exception {
    return ExtensionUiFixture.edt(() -> {
      StudioTheme.install(Theme.DARK);
      return NewDesignFileDialog.exampleScaffold(
          root,
          () -> blocked,
          worker,
          bounds ->
              ExampleDesign.text(
                  bounds,
                  (x, z) -> {
                    assertTrue(SwingUtilities.isEventDispatchThread());
                    return 6;
                  }),
          created::add,
          left::add);
    });
  }

  @Test
  void aNameRefusedByTheWorkerGivesTheFieldBack() throws Exception {
    Files.writeString(root.resolve("platform.ae"), "");
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var worker = new Stepped();
      var dialog = dialog("", worker);
      var field = field(dialog);
      field.setText("platform");
      dialog.primaryButton().doClick();
      worker.work().run();
      assertFalse(dialog.dismissed());
      assertEquals("platform.ae already exists. Choose another name.", problem(dialog).getText());
      assertTrue(Buttons.acts(dialog.primaryButton()));
      assertTrue(field.isEditable());
      // A misspelt name is refused without the worker.
      field.setText("../east");
      dialog.primaryButton().doClick();
      assertTrue(worker.waiting.isEmpty());
      assertTrue(Buttons.acts(dialog.primaryButton()));
    });
  }

  @Test
  void cancelBeforeTheWorkerStartsWritesNothing() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var worker = new Stepped();
      var dialog = dialog("", worker);
      field(dialog).setText("plots/east");
      dialog.primaryButton().doClick();
      dialog.closeButton().doClick();
      assertTrue(dialog.dismissed());
      worker.work().run();
      assertEquals(List.of("site.ae"), siteFiles());
      assertTrue(created.isEmpty());
      assertTrue(worker.waiting.isEmpty(), "there is nothing to take back");
    });
  }

  @Test
  void aFileMadeWhileCancelWasPressedIsTakenBack() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var worker = new Stepped();
      var dialog = dialog("", worker);
      field(dialog).setText("plots/east");
      dialog.primaryButton().doClick();
      var deliver = worker.work();
      assertEquals(List.of("plots", "plots/east.ae", "site.ae"), siteFiles());
      dialog.closeButton().doClick();
      deliver.run();
      assertTrue(created.isEmpty(), "a cancelled dialog opens nothing");
      // The removal is file work too, so it waits its turn on the worker.
      assertEquals(List.of("plots", "plots/east.ae", "site.ae"), siteFiles());
      worker.work().run();
      assertEquals(List.of("site.ae"), siteFiles());
    });
  }

  @Test
  void aFileThatCannotBeTakenBackIsHandedOverAsLeft() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var worker = new Stepped();
      var refusing = new boolean[1];
      NewDesignFileDialog.Io io =
          new NewDesignFileDialog.Io() {
            @Override
            public <T> void run(Supplier<T> work, Consumer<T> done) {
              if (refusing[0]) throw new IllegalStateException("locked");
              worker.run(work, done);
            }
          };
      var dialog = dialog("", io);
      field(dialog).setText("plots/east");
      dialog.primaryButton().doClick();
      var deliver = worker.work();
      dialog.closeButton().doClick();
      assertTrue(left.isEmpty());
      // The worker takes no more work, so the removal cannot start.
      refusing[0] = true;
      deliver.run();
      assertTrue(created.isEmpty(), "a cancelled dialog opens nothing");
      assertEquals(List.of(Path.of("plots/east.ae")), left);
      assertEquals(List.of("plots", "plots/east.ae", "site.ae"), siteFiles());
    });
  }

  @Test
  void aFileTheRemovalKeptIsHandedOverAsLeftAndARemovedOneIsNot() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var worker = new Stepped();
      var dialog = dialog("", worker);
      field(dialog).setText("east");
      dialog.primaryButton().doClick();
      var deliver = worker.work();
      dialog.closeButton().doClick();
      deliver.run();
      worker.work().run();
      assertEquals(List.of("site.ae"), siteFiles());
      assertTrue(left.isEmpty(), "a file that was taken back is not in the site to list");

      // The removal starts and keeps the file, here because it gained text meanwhile.
      var kept = dialog("", worker);
      field(kept).setText("west");
      kept.primaryButton().doClick();
      var made = worker.work();
      try {
        Files.writeString(root.resolve("west.ae"), "cells west {}\n");
      } catch (IOException failure) {
        throw new UncheckedIOException(failure);
      }
      kept.closeButton().doClick();
      made.run();
      assertTrue(left.isEmpty(), "not before the removal has been tried");
      worker.work().run();
      assertEquals(List.of("site.ae", "west.ae"), siteFiles());
      assertEquals(List.of(Path.of("west.ae")), left);
      assertTrue(created.isEmpty());
    });
  }

  @Test
  void takingBackLeavesAFolderThatWasThereAndAFileThatGainedText() throws Exception {
    Files.createDirectories(root.resolve("plots"));
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var worker = new Stepped();
      var dialog = dialog("", worker);
      field(dialog).setText("plots/north/east");
      dialog.primaryButton().doClick();
      var deliver = worker.work();
      dialog.closeButton().doClick();
      deliver.run();
      worker.work().run();
      assertEquals(List.of("plots", "site.ae"), siteFiles());

      var kept = dialog("", worker);
      field(kept).setText("yards/west");
      kept.primaryButton().doClick();
      var late = worker.work();
      try {
        Files.writeString(root.resolve("yards/west.ae"), "cells west {}\n");
      } catch (IOException failure) {
        throw new UncheckedIOException(failure);
      }
      kept.closeButton().doClick();
      late.run();
      worker.work().run();
      assertEquals("cells west {}\n", read("yards/west.ae"));
    });
  }

  @Test
  void aWorkerThatCannotStartIsSaidAndTheNameCanBeTriedAgain() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var closed =
          new NewDesignFileDialog.Io() {
            @Override
            public <T> void run(Supplier<T> work, Consumer<T> done) {
              throw new IllegalStateException("locked");
            }
          };
      var dialog = dialog("", closed);
      field(dialog).setText("platform");
      dialog.primaryButton().doClick();
      assertFalse(dialog.dismissed());
      assertEquals("Studio couldn’t check the name. Try again.", problem(dialog).getText());
      assertTrue(Buttons.acts(dialog.primaryButton()));
      assertTrue(field(dialog).isEditable());
      assertEquals(List.of("site.ae"), siteFiles());
    });
  }

  @Test
  void theDialogFitsAllThemesEmptyAndRefused() throws Exception {
    var output = Path.of(System.getProperty("studio.screenshots"));
    Files.createDirectories(output);
    for (var theme : Theme.values()) {
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        var empty = dialog("");
        paint(empty, output.resolve("new-design-file-" + theme.id() + ".png"));
        var refused = dialog("");
        field(refused).setText("data/roads/curve");
        refused.primaryButton().doClick();
        paint(refused, output.resolve("new-design-file-refused-" + theme.id() + ".png"));
        var said = problem(refused);
        assertTrue(
            said.getHeight() >= said.getPreferredSize().height, "the whole reason is visible");
        assertTrue(created.isEmpty());
      });
    }
  }

  /// What Move block was asked to do, and what it answers: a reason, or the move made.
  private final List<Path> moves = new ArrayList<>();

  private String refusal;

  private String notSaved;

  private static final String SOURCE_UNSAVED =
      "site.ae has unsaved edits. Moving the block saves both files, so those edits are saved too.";
  private static final String BOTH_UNSAVED =
      "site.ae and platform.ae have unsaved edits. Moving the block saves both files, so those"
          + " edits are saved too.";

  private DialogScaffold move(Path existing, String unsaved) {
    return move(existing, unsaved, INLINE);
  }

  private DialogScaffold move(Path existing, String unsaved, NewDesignFileDialog.Io io) {
    return NewDesignFileDialog.moveScaffold(
        root,
        "platform.ae",
        existing,
        unsaved,
        null,
        () -> blocked,
        io,
        (destination, active, done) -> {
          moves.add(destination.file());
          if (refusal != null) done.accept(new BlockMove.Outcome.Declined(refusal));
          else if (notSaved != null) done.accept(new BlockMove.Outcome.MovedNotSaved(notSaved));
          else done.accept(new BlockMove.Outcome.Saved());
        });
  }

  @Test
  void moveBlockSaysUnsavedEditsAreSavedAndMakesNothingItself() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var note = SOURCE_UNSAVED;
      var dialog = move(null, note);
      assertEquals(note, dialog.introText().getText());
      assertEquals("Save and move", dialog.primaryButton().getText());
      dialog.primaryButton().doClick();
      assertEquals(List.of(Path.of("platform.ae")), moves);
      assertTrue(dialog.dismissed());
      // The move makes the file, not the dialog.
      assertEquals(List.of("site.ae"), siteFiles());
      assertTrue(created.isEmpty());
      assertEquals("Move", move(null, null).primaryButton().getText());
    });
  }

  @Test
  void aRefusedMoveIsSaidInTheDialogWhichStaysOpen() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      refusal = "Studio couldn’t move the block. platform.ae already exists.";
      var named = move(null, null);
      named.primaryButton().doClick();
      assertFalse(named.dismissed());
      assertEquals(refusal, problem(named).getText());
      assertTrue(Buttons.acts(named.primaryButton()));
      assertTrue(field(named).isEditable());

      var existing = move(Path.of("platform.ae"), null);
      assertNull(field(existing));
      existing.primaryButton().doClick();
      assertFalse(existing.dismissed());
      var said = (Prose) named(existing, "moveBlockProblem");
      assertEquals(refusal, said.getText());
      assertTrue(said.isVisible());
      assertEquals(List.of(Path.of("platform.ae"), Path.of("platform.ae")), moves);
    });
  }

  /// A move that is made but not saved is said in place of the promise, and can't be made again.
  @Test
  void aMoveThatIsNotSavedIsSaidAndNotOfferedAgain() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      notSaved = "The block was moved, but Studio couldn’t save site.ae.";
      var named = move(null, SOURCE_UNSAVED);
      named.primaryButton().doClick();
      assertFalse(named.dismissed());
      assertEquals(notSaved, problem(named).getText());
      assertFalse(named.primaryButton().isEnabled());
      assertEquals("Close", named.closeButton().getText());
      var existing = move(Path.of("platform.ae"), null);
      existing.primaryButton().doClick();
      assertFalse(existing.dismissed());
      assertEquals(notSaved, ((Prose) named(existing, "moveBlockProblem")).getText());
      assertFalse(existing.primaryButton().isEnabled());
    });
  }

  /// Once the move has happened partway, the dialog no longer asks whether to move or promises that
  /// both files are saved.
  @Test
  void aMoveThatStoppedPartwayStopsAskingAndDropsTheSavePromise() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      notSaved = "The block is still in site.ae. Studio couldn’t save platform.ae yet.";
      for (var existing : new Path[] {null, Path.of("platform.ae")}) {
        var dialog = move(existing, SOURCE_UNSAVED);
        assertTrue(dialog.headingText().endsWith("?") || existing == null);
        dialog.primaryButton().doClick();
        assertEquals("The block move stopped partway.", dialog.headingText());
        assertFalse(dialog.introText().isVisible(), "the promise to save both files is gone");
      }
    });
  }

  @Test
  void aNameTheSiteCannotHoldIsRefusedBeforeAnyMove() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var dialog = move(null, null);
      field(dialog).setText("site");
      dialog.primaryButton().doClick();
      assertFalse(dialog.dismissed());
      assertTrue(moves.isEmpty());
      assertFalse(problem(dialog).getText().isEmpty());
    });
  }

  @Test
  void aMoveToANewFileRechecksAdmissionAfterCheckingItsName() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var worker = new Stepped();
      var dialog = move(null, null, worker);
      dialog.primaryButton().doClick();
      var checked = worker.work();
      blocked = "Finish the open review before creating a design file.";
      checked.run();
      assertEquals(blocked, problem(dialog).getText());
      assertTrue(Buttons.acts(dialog.primaryButton()));
      assertTrue(moves.isEmpty());
    });
  }

  @Test
  void theMoveDialogFitsAllThemes() throws Exception {
    var output = Path.of(System.getProperty("studio.screenshots"));
    Files.createDirectories(output);
    for (var theme : Theme.values()) {
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        paint(move(null, SOURCE_UNSAVED), output.resolve("move-block-new-" + theme.id() + ".png"));
        refusal = "Studio couldn’t move the block. platform.ae changed after it was read.";
        var existing = move(Path.of("platform.ae"), BOTH_UNSAVED);
        existing.primaryButton().doClick();
        paint(existing, output.resolve("move-block-existing-" + theme.id() + ".png"));
        refusal = null;
      });
    }
  }

  /// A refusal is said under the buttons, so the button pressed again to retry stays where it was.
  @Test
  void aRefusalLeavesThePrimaryButtonWhereItWas() throws Exception {
    Files.writeString(root.resolve("platform.ae"), "cells platform {}\n");
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var create = dialog("");
      int before = primaryTop(create);
      field(create).setText("platform");
      create.primaryButton().doClick();
      assertEquals(before, primaryTop(create), "New design file");
      assertEquals(
          "platform.ae already exists. Choose another name.",
          field(create).getAccessibleContext().getAccessibleDescription());

      refusal = "Studio couldn’t move the block. platform.ae already exists.";
      var named = move(null, null);
      before = primaryTop(named);
      named.primaryButton().doClick();
      assertEquals(before, primaryTop(named), "Move block to a new design file");
      assertTrue(problem(named).isVisible());
      assertEquals(
          problem(named).getText(), field(named).getAccessibleContext().getAccessibleDescription());

      var existing = move(Path.of("platform.ae"), BOTH_UNSAVED);
      before = primaryTop(existing);
      existing.primaryButton().doClick();
      assertEquals(before, primaryTop(existing), "Move block to a design file");
    });
  }

  private static int primaryTop(DialogScaffold scaffold) {
    scaffold.setSize(scaffold.getPreferredSize());
    layout(scaffold);
    return SwingUtilities.convertPoint(scaffold.primaryButton(), 0, 0, scaffold).y;
  }

  private static void paint(DialogScaffold scaffold, Path file) {
    scaffold.setSize(scaffold.getPreferredSize());
    layout(scaffold);
    assertEquals(DialogScaffold.Width.COMPACT.pixels(), scaffold.getWidth());
    var create = scaffold.primaryButton();
    assertTrue(create.getWidth() >= create.getPreferredSize().width);
    assertTrue(create.getX() > scaffold.closeButton().getX(), "the primary action is last");
    var image =
        new BufferedImage(scaffold.getWidth(), scaffold.getHeight(), BufferedImage.TYPE_INT_ARGB);
    var graphics = image.createGraphics();
    scaffold.paint(graphics);
    graphics.dispose();
    try {
      ImageIO.write(image, "png", file.toFile());
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
  }

  private String read(String file) {
    try {
      return Files.readString(root.resolve(file));
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
  }

  private static void layout(Container root) {
    root.doLayout();
    for (Component child : root.getComponents())
      if (child instanceof Container nested) layout(nested);
  }

  private static JTextField field(Container root) {
    return (JTextField) named(root, NewDesignFileDialog.FIELD);
  }

  /// The line under the buttons that says why a name or a move was refused.
  private static Prose problem(Container root) {
    var said = named(root, NewDesignFileDialog.PROBLEM);
    return (Prose) (said != null ? said : named(root, NewDesignFileDialog.MOVE_PROBLEM));
  }

  /// The line under the field, which explains how to name a file.
  private static Prose hint(Container root) {
    return ((FormLayout.Form) SwingUtilities.getAncestorOfClass(FormLayout.Form.class, field(root)))
        .hintAt(0, 0);
  }

  private static Component named(Container root, String name) {
    for (Component child : root.getComponents()) {
      if (name.equals(child.getName())) return child;
      if (child instanceof Container nested) {
        var found = named(nested, name);
        if (found != null) return found;
      }
    }
    return null;
  }
}
