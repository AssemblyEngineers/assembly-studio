package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.event.ActionEvent;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.stream.Stream;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.documents.NewKitFile;
import org.assemblyengine.studio.kits.Kit;
import org.assemblyengine.studio.kits.KitChanges;
import org.assemblyengine.studio.kits.KitDetails;
import org.assemblyengine.studio.kits.KitUses;
import org.assemblyengine.studio.kits.KitView;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.WorldServeFixture;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Making a kit and changing its sections and roles from the commands, over the pinned engine.
class KitCommandsTest {
  private static final Path KIT = Path.of("bay/data/kits/wall.aekit");

  private static final String TEXT =
      """
      # A low wall.
      kit wall {
        version = 1
        roles = { stone = "minecraft:stone" }
        legend = { s = stone }
      }

      section low { # the low one
        bay = 1
        at = [0, 0]
        rows = [ "s." ]
      }
      """;

  private static final String BRIDGES =
      """
      structure main_span {
        kit = "kits/wall.aekit"
        section = low
      }
      """;

  @TempDir Path temporary;

  @Test
  void fromAnEmptySiteAKitASectionAndARoleArePaintedAndSavedWithNoTextTyped() throws Exception {
    try (var site = open()) {
      var created = site.root().resolve("bay/data/kits/new_kit.aekit");
      site.ask("kit.new");
      site.press();
      awaitState(() -> Files.exists(created), "the new kit's file");
      awaitState(() -> site.inPane("kit.new-section") != null, "the empty kit's pane");

      // The site lists it, as it does a design file it has just made.
      awaitState(
          () -> site.demo().editorFiles().contains(Path.of("bay/data/kits/new_kit.aekit")),
          "the new kit in the site's files");
      assertEquals(
          "kit new_kit {\n  version = 1\n  roles = {}\n  legend = {}\n}\n",
          Files.readString(created));

      site.ask("kit.new-section");
      site.press();
      awaitState(() -> !site.view.kitPanes().editors().isEmpty(), "the grid");
      var editor = edt(() -> site.view.kitPanes().editors().getFirst());
      edt(() -> {
        assertEquals("section", editor.selectedSection());
        assertEquals(10, editor.kit().sections().getFirst().cells().size());
        return null;
      });

      site.ask("kit.add-role");
      site.press();
      awaitState(() -> "Added role stone.".equals(site.status()), "the role", 30);
      edt(() -> {
        assertEquals("stone", editor.kit().fills().getFirst().id());
        editor.moveTo(2, 1);
        editor.paintCell();
        return null;
      });
      site.awaitText(text -> text.contains("..s.."), "the painted cell");
      edt(() -> {
        site.view.kitPanes().save(editor);
        return null;
      });

      var painted =
          """
          kit new_kit {
            version = 1
            roles = {
              stone = "minecraft:stone"
            }
            legend = { s = stone }
          }

          section section {
            bay = 1
            at = [2, 1]
            rows = [
              ".....",
              "..s.."
            ]
          }
          """;
      awaitState(() -> painted.equals(read(created)), "the saved kit", 30);
    }
  }

  @Test
  void aCopyTakesAnotherSizeAndSaysWhatItLeavesOut() throws Exception {
    try (var site = open(KIT, TEXT.replace("\"s.\"", "\"s.s\""))) {
      site.openGrid();

      var dialog = site.ask("kit.duplicate-section");
      var lost = edt(() -> (JTextComponent) named(dialog, "kitLost"));
      edt(() -> {
        assertEquals("3", ((JTextField) named(dialog, "kitWidth")).getText());
        assertEquals("1", ((JTextField) named(dialog, "kitHeight")).getText());
        assertFalse(lost.isVisible());
        return null;
      });
      site.type("kitWidth", "1");
      edt(() -> {
        // The path cell is the first of three, which a copy one wide drops with that column.
        assertFalse(lost.isVisible());
        dialog.primaryButton().doClick(0);
        assertEquals(
            "This size cuts off the cell the path runs through, in column 1, row 1 of low.",
            ((JTextComponent) named(dialog, KitForm.PROBLEM)).getText());
        assertFalse(dialog.dismissed());
        return null;
      });
      site.type("kitWidth", "2");
      edt(() -> {
        assertTrue(lost.isVisible());
        assertEquals(
            "1 painted cell of low is outside this size and won’t be in the copy.", lost.getText());
        return null;
      });
      site.type("kitWidth", "6");
      site.type("kitHeight", "2");
      edt(() -> {
        assertFalse(lost.isVisible());
        return null;
      });
      site.press();
      site.awaitText(
          text -> text.contains("section low_2") && text.contains("\".s.s..\""), "the copy");
    }
  }

  @Test
  void eachSectionCommandIsOneStepThatUndoTakesBack() throws Exception {
    try (var site = open(KIT, TEXT)) {
      site.openGrid();

      site.ask("kit.duplicate-section");
      site.press();
      site.awaitText(text -> text.contains("section low_2"), "the copy");

      site.ask("kit.rename-section");
      site.type("kitName", "deck");
      site.awaitUses();
      site.press();
      site.awaitText(text -> text.contains("section deck {"), "the new name");

      site.ask("kit.delete-section");
      site.awaitUses();
      site.press();
      site.awaitText(text -> !text.contains("section deck {"), "the section to go");

      try (var focus = new KitGuardsTest.Focus()) {
        var grid = edt(() -> site.view.kitPanes().editors().getFirst().grid());
        edt(() -> {
          focus.grant(grid);
          return null;
        });
        for (var step :
            List.of(
                new Step("Delete section", text -> text.contains("section deck {")),
                new Step("Rename section", text -> text.contains("section low_2")),
                new Step("Duplicate section", TEXT::equals))) {
          awaitState(
              () -> ("Undo " + step.name()).equals(site.view.historyActionName(false, grid)),
              "the next step back",
              30);
          edt(() -> {
            var key = Actions.get("edit.undo").keyStroke();
            var bound = site.view.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).get(key);
            site.view
                .getActionMap()
                .get(bound)
                .actionPerformed(
                    new ActionEvent(site.view, ActionEvent.ACTION_PERFORMED, "edit.undo"));
            return null;
          });
          site.awaitText(step.left(), "the text before " + step.name());
        }
      }
    }
  }

  private record Step(String name, Predicate<String> left) {}

  @Test
  void deletingASectionABridgeNamesWarnsAndNamesTheBridge() throws Exception {
    try (var site = open(KIT, TEXT)) {
      Files.writeString(site.root().resolve("bay/bridges.ae"), BRIDGES);
      site.openGrid();
      awaitState(
          () -> site.demo().designFiles().contains(Path.of("bay/bridges.ae")),
          "the bridge's file to be listed");

      var dialog = site.ask("kit.delete-section");
      site.awaitUses();

      var said = edt(() -> texts(named(dialog, KitUsesPanel.NAME)));
      assertTrue(said.contains("1 element names low:"), said.toString());
      assertTrue(said.contains("structure main_span in bay/bridges.ae"), said.toString());
      edt(() -> {
        assertTrue(dialog.primaryButton().isEnabled());
        assertEquals(dialog.closeButton(), dialog.defaultButton());
        return null;
      });
    }
  }

  @Test
  void aRefusedNewKitSaysWhyInItsDialogAndWritesNothing() throws Exception {
    try (var site = open(KIT, TEXT)) {
      var dialog = site.ask("kit.new");
      for (var refused :
          List.of(
              new String[] {"kits", "wall", "data/kits/wall.aekit already exists."},
              new String[] {"Kits", "other", "A design can’t name a kit in Kits."},
              new String[] {"solved", "other", "data/solved holds what solvers write."},
              new String[] {"stores/deep", "other", "data/stores holds what solvers write."},
              new String[] {"..", "other", "A folder’s name can’t start with a dot."},
              new String[] {"kits", "Wall", "A name starts with a lowercase letter"})) {
        site.type("kitFolder", refused[0]);
        site.type("kitName", refused[1]);
        site.press();
        awaitState(
            () ->
                named(dialog, KitForm.PROBLEM) instanceof JTextComponent note
                    && note.isVisible()
                    && note.getText().startsWith(refused[2]),
            "the refusal of " + refused[0] + "/" + refused[1]);
      }
      edt(() -> {
        assertFalse(dialog.dismissed());
        return null;
      });
      try (var files = Files.walk(site.root().resolve("bay/data"))) {
        assertEquals(1, files.filter(Files::isRegularFile).count());
      }
    }
  }

  @Test
  void aCopiedKitTakesItsNameAndKeepsItsText() throws Exception {
    try (var site = open(KIT, TEXT)) {
      var dialog = site.ask("kit.new");
      edt(() -> {
        ((JComboBox<?>) named(dialog, "kitCopyFrom")).setSelectedIndex(1);
        return null;
      });
      site.type("kitName", "fence");
      site.press();
      var copy = site.root().resolve("bay/data/kits/fence.aekit");
      awaitState(() -> Files.exists(copy), "the copy");

      assertEquals(TEXT.replace("kit wall", "kit fence"), Files.readString(copy));
      assertEquals(TEXT, Files.readString(site.root().resolve(KIT)));
    }
  }

  @Test
  void aRoleIsPickedFromTheSitesBlockList() throws Exception {
    var list = temporary.resolve("registry.json");
    Files.writeString(
        list,
        """
        {"blocks": {"minecraft:andesite": {}, "minecraft:stone": {}, "a:mossy-wall": {}}}
        """);
    var asked = new ArrayList<String>();
    var dialog =
        edt(() -> {
          StudioTheme.install(Theme.DARK);
          return KitDialogs.addRole(
                  "wall.aekit",
                  Set.of("stone"),
                  KitCommands.blocks(list),
                  (name, block) -> {
                    asked.add(name + " = " + block);
                    return wanted -> CompletableFuture.completedFuture(Optional.empty());
                  },
                  () -> {})
              .dialog();
        });
    edt(() -> {
      @SuppressWarnings("unchecked")
      var blocks = (JList<String>) named(dialog, "kitBlocks");
      var search = (JTextField) named(dialog, "kitBlockSearch");
      var name = (JTextField) named(dialog, "kitName");
      assertEquals(3, blocks.getModel().getSize());
      assertEquals("minecraft:stone", blocks.getSelectedValue());
      // The kit has a role called stone, so the suggestion is the next free name.
      assertEquals("stone_2", name.getText());
      search.getActionMap().get("kit.block.UP").actionPerformed(null);
      assertEquals("minecraft:andesite", blocks.getSelectedValue());
      search.setText("mossy");
      assertEquals("a:mossy-wall", blocks.getSelectedValue());
      assertEquals("mossy_wall", name.getText());
      // A name of the builder's own stays.
      name.setText("wall");
      search.setText("andesite");
      assertEquals("wall", name.getText());
      search.setText("none of them");
      dialog.primaryButton().doClick(0);
      assertEquals("Choose a block.", ((JTextComponent) named(dialog, KitForm.PROBLEM)).getText());
      search.setText("andesite");
      dialog.primaryButton().doClick(0);
      return null;
    });
    assertEquals(List.of("wall = minecraft:andesite"), asked);
  }

  @Test
  void withNoBlockListARoleTakesTheIdTyped() throws Exception {
    var asked = new ArrayList<String>();
    edt(() -> {
      StudioTheme.install(Theme.DARK);
      var dialog =
          KitDialogs.addRole(
                  "wall.aekit",
                  Set.of(),
                  KitCommands.blocks(null),
                  (name, block) -> {
                    asked.add(name + " = " + block);
                    return wanted -> CompletableFuture.completedFuture(Optional.empty());
                  },
                  () -> {})
              .dialog();
      assertNull(named(dialog, "kitBlocks"));
      var block = (JTextField) named(dialog, "kitBlockSearch");
      assertEquals("minecraft:stone", block.getText());
      block.setText("stone bricks");
      dialog.primaryButton().doClick(0);
      assertTrue(
          ((JTextComponent) named(dialog, KitForm.PROBLEM))
              .getText()
              .startsWith("A block is written as"));
      block.setText("minecraft:stone_bricks");
      dialog.primaryButton().doClick(0);
      return null;
    });
    assertEquals(List.of("stone_bricks = minecraft:stone_bricks"), asked);
  }

  @Test
  void theCommandsSayWhyTheyCannotRun() throws Exception {
    try (var site = open(KIT, TEXT)) {
      edt(() -> {
        assertEquals("Open a kit first.", site.view.unavailableReason("kit.new-section"));
        assertEquals("Open a kit first.", site.view.unavailableReason("kit.add-role"));
        assertNull(site.view.unavailableReason("kit.new"));
        return null;
      });
      site.openGrid();
      edt(() -> {
        for (var id :
            List.of(
                "kit.new-section",
                "kit.duplicate-section",
                "kit.rename-section",
                "kit.delete-section",
                "kit.add-role")) assertNull(site.view.unavailableReason(id), id);
        return null;
      });
      site.ask("kit.delete-section");
      site.awaitUses();
      site.press();
      awaitState(() -> site.inPane("kitState") != null, "the empty kit", 30);
      edt(() -> {
        assertEquals(
            "This kit has no sections yet.", site.view.unavailableReason("kit.delete-section"));
        assertNull(site.view.unavailableReason("kit.new-section"));
        return null;
      });
    }
  }

  @Test
  void aModulesRequestRunsTheCommandAsItsMenuDoes() throws Exception {
    try (var site = open(KIT, TEXT)) {
      var host = edt(() -> ExtensionWorkspace.hostActions(site.view.extensionHost()));
      edt(() -> {
        assertEquals(Optional.of("Open a kit first."), host.unavailableReason("kit.add-role"));
        host.run("kit.add-role");
        assertEquals("Open a kit first.", site.status());
        return null;
      });

      site.openGrid();
      var dialog = new AtomicReference<DialogScaffold>();
      site.standIns.fileDialog.set((title, shown) -> dialog.set(shown));
      edt(() -> {
        assertEquals(Optional.empty(), host.unavailableReason("kit.add-role"));
        host.run("kit.add-role");
        return null;
      });
      awaitState(() -> dialog.get() != null, "the dialog the module asked for");
    }
  }

  @Test
  void aModuleOpensKitsByNameAsStudiosOwnCommandsAllow() throws Exception {
    try (var site = open(KIT, TEXT)) {
      var host = edt(() -> ExtensionWorkspace.hostActions(site.view.extensionHost()));
      edt(() -> {
        assertEquals(Optional.empty(), host.unavailableReason("kit.open"));
        // With one kit in the site, Studio's chooser opens it.
        host.run("kit.open");
        return null;
      });
      awaitState(() -> !site.view.kitPanes().editors().isEmpty(), "the chooser's kit", 30);

      var other = site.root().resolve(KIT).resolveSibling("other.aekit");
      Files.writeString(other, TEXT.replace("kit wall", "kit other"));
      site.ask("kit.new-section");
      edt(() -> {
        // A kit command's dialog is up, so it is answered first. Nothing else is looked at, not
        // even a kit that isn't there.
        host.run("kit.open", "kits/other.aekit");
        host.run("kit.open", "kits/nowhere.aekit");
        assertFalse(site.status().contains("nowhere"), site.status());
        return null;
      });
      edt(() -> {
        site.dialog().get().closeButton().doClick(0);
        return null;
      });
      edt(() -> site.view.kitPanes().openKit(KIT, true));
      assertEquals(1, edt(() -> site.view.kitPanes().editors().size()));

      edt(() -> {
        site.view.run("language.disconnect");
        return null;
      });
      awaitState(
          () -> site.demo().lsp().state() != LanguageServer.State.READY, "the engine to stop", 30);
      edt(() -> {
        assertEquals(Optional.empty(), host.unavailableReason("kit.open", "kits/other.aekit"));
        assertTrue(host.unavailableReason("kit.new-section", "kits/other.aekit").isPresent());
        return null;
      });
    }
  }

  @Test
  void theRecordedDemoRefusesAModulesKitCommandsAsItRefusesItsOwn() throws Exception {
    var demo = DemoSite.open(TestEngine.projectRoot().resolve("demo/sites/neotrains-east"));
    var view =
        edt(() -> {
          StudioTheme.install(Theme.DARK);
          return new WorkspaceView(demo);
        });
    try {
      var refused = "Open a site of your own to paint kits.";
      edt(() -> {
        var host = ExtensionWorkspace.hostActions(view.extensionHost());
        assertEquals(Optional.of(refused), host.unavailableReason("kit.open"));
        for (var id : List.of("kit.open", "kit.new-section"))
          assertEquals(Optional.of(refused), host.unavailableReason(id, "kits/a.aekit"), id);
        return null;
      });
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void aLibrarysKitWithNoSectionSaysItIsReadOnlyAndOffersTheCopy() throws Exception {
    var bare = TEXT.substring(0, TEXT.indexOf("section low")).replace("kit wall", "kit bare");
    try (var site = openLibrary(Map.of("data/kits/bare.aekit", bare))) {
      var held = site.libraryKit("bare.aekit");
      edt(() -> site.view.kitPanes().openKit(held, true));
      awaitState(() -> site.inPane("kitCopy") != null, "the empty library kit", 30);

      var dialog =
          edt(() -> {
            var reason =
                "This kit is in the locked library fixture.halls, so Studio opens it read-only.";
            assertTrue(says(site.inPane("kitState"), reason));
            var opened = new AtomicReference<DialogScaffold>();
            site.standIns.fileDialog.set((title, shown) -> opened.set(shown));
            ((JButton) site.inPane("kitCopy")).doClick(0);
            return opened;
          });
      awaitState(() -> dialog.get() != null, "New kit");
      edt(() -> {
        var from = (JComboBox<?>) named(dialog.get(), "kitCopyFrom");
        assertEquals("fixture.halls:kits/bare.aekit", from.getSelectedItem());
        return null;
      });
    }
  }

  @Test
  void theWayToCopyALibraryKitFollowsWhyNewKitCantRun() throws Exception {
    var empty = TEXT.substring(0, TEXT.indexOf("section low")).replace("kit wall", "kit bare");
    try (var site =
        openLibrary(
            Map.of(
                "data/kits/deck.aekit",
                TEXT.replace("kit wall", "kit deck"),
                "data/kits/bare.aekit",
                empty))) {
      var grid = site.libraryKit("deck.aekit");
      var bare = site.libraryKit("bare.aekit");
      // A review that is open, as far as New kit asks.
      var reviewing = new AtomicBoolean(true);
      var workflow = WorkspaceView.class.getDeclaredField("designFileWorkflow");
      workflow.setAccessible(true);
      var asked = DesignFileWorkflow.class.getDeclaredField("reviewOpen");
      asked.setAccessible(true);
      asked.set(workflow.get(site.view), (BooleanSupplier) reviewing::get);
      edt(() -> site.view.kitPanes().openKit(grid, true));
      awaitState(() -> site.pane(grid, "kitCopy") != null, "the library kit's grid", 30);
      edt(() -> site.view.kitPanes().openKit(bare, true));
      awaitState(() -> site.pane(bare, "kitCopy") != null, "the empty library kit", 30);

      var reason = "Finish the open review before creating a kit.";
      var buttons = edt(() -> List.of(site.pane(grid, "kitCopy"), site.pane(bare, "kitCopy")));
      for (var open : List.of(true, false, true)) {
        edt(() -> {
          reviewing.set(open);
          // The window says that what it can do has changed, as when a review opens or closes.
          site.view.refreshExtensionAvailability();
          for (var kit : List.of(grid, bare)) {
            var copy = (JButton) site.pane(kit, "kitCopy");
            assertEquals(!open, Buttons.acts(copy), kit + " " + open);
            if (open) assertTrue(copy.getToolTipText().contains(reason), copy.getToolTipText());
            assertTrue(buttons.contains(copy), "a button in place keeps the keys");
          }
          return null;
        });
      }
    }
  }

  @Test
  void aSectionAskedOfAKitThatCantBeReadSaysWhyItCantBeRead() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      site.engine.unreadable("ae/workspace/kit", new OutOfMemoryError("Java heap space"));
      var field = WorkspaceView.class.getDeclaredField("namedKits");
      field.setAccessible(true);
      var kits = (NamedKits) field.get(site.view);
      var dialog = new AtomicReference<DialogScaffold>();
      site.standIns.fileDialog.set((title, shown) -> dialog.set(shown));

      edt(() -> {
        kits.run("kit.new-section", "kits/wall.aekit");
        return null;
      });
      awaitState(() -> site.inPane("kitRetry") != null, "the kit that can't be read", 30);

      var said = site.status();
      assertTrue(edt(() -> says(site.inPane("kitState"), said)), said);
      assertNull(dialog.get(), "no section is asked for");
    }
  }

  @Test
  void aLibrarysKitRefusesEveryChangeAndNewKitCopiesIt() throws Exception {
    try (var site =
        openLibrary(Map.of("data/kits/deck.aekit", TEXT.replace("kit wall", "kit deck")))) {
      var held = site.libraryKit("deck.aekit");
      edt(() -> site.view.kitPanes().openKit(held, true));
      awaitState(() -> !site.view.kitPanes().editors().isEmpty(), "the library kit's grid", 30);

      var reason = "This kit is in the locked library fixture.halls, so Studio opens it read-only.";
      edt(() -> {
        for (var id :
            List.of(
                "kit.new-section",
                "kit.duplicate-section",
                "kit.rename-section",
                "kit.delete-section",
                "kit.add-role")) assertEquals(reason, site.view.unavailableReason(id), id);
        for (var id : List.of("kit.new-section", "kit.add-role")) {
          var button = (JButton) named(site.view.kitPanes().editors().getFirst(), id);
          assertFalse(Buttons.acts(button), id);
        }
        return null;
      });

      var dialog = site.ask("kit.new");
      edt(() -> {
        ((JComboBox<?>) named(dialog, "kitCopyFrom")).setSelectedIndex(1);
        return null;
      });
      site.type("kitName", "deck");
      site.press();
      var copy = site.root().resolve("bay/data/kits/deck.aekit");
      awaitState(() -> Files.exists(copy), "the copy");
      assertEquals(TEXT.replace("kit wall", "kit deck"), Files.readString(copy));

      // What is true of the file for good is said ahead of what is true of the engine for now.
      edt(() -> {
        site.view.run("language.disconnect");
        return null;
      });
      awaitState(() -> site.demo().lsp().state() != LanguageServer.State.READY, "no engine", 30);
      edt(() -> {
        site.view
            .kitPanes()
            .focusOwnerForTest(() -> site.view.kitPanes().editors().getFirst().grid());
        assertEquals(reason, site.view.unavailableReason("kit.new-section"));
        return null;
      });
    }
  }

  @Test
  void aKitWithNoSectionIsSavedFromItsPageByTheKeyAndByItsButton() throws Exception {
    try (var site = open(KIT, "kit wall {\n  version = 1\n  roles = {}\n  legend = {}\n}\n")) {
      var file = site.root().resolve(KIT);
      edt(() -> site.view.kitPanes().openKit(KIT, true));
      awaitState(() -> site.inPane("kit.new-section") != null, "the empty kit", 30);
      edt(() -> {
        assertNull(site.inPane("kitSave"), "nothing to save yet");
        return null;
      });

      site.ask("kit.add-role");
      site.press();
      awaitState(() -> site.inPane("kitSave") != null, "Save kit", 30);
      edt(() -> {
        site.view.kitPanes().focusOwnerForTest(() -> site.inPane("kitPage"));
        assertNull(site.view.unavailableReason("file.save"));
        site.view.run("file.save");
        return null;
      });
      awaitState(() -> read(file).contains("stone = \"minecraft:stone\""), "the first role", 30);
      // The tab hears of the save a moment after the file holds it.
      awaitState(() -> site.inPane("kitSave") == null, "the save to finish", 30);

      site.ask("kit.add-role");
      site.press();
      awaitState(() -> "Added role stone_2.".equals(site.status()), "the second role", 30);
      awaitState(() -> site.inPane("kitSave") != null, "Save kit again", 30);
      edt(() -> {
        ((JButton) site.inPane("kitSave")).doClick(0);
        return null;
      });
      awaitState(() -> read(file).contains("stone_2"), "the second role saved", 30);
      awaitState(() -> site.inPane("kitSave") == null, "nothing left to save", 30);
    }
  }

  @Test
  void theSectionListTakesF2AndDeleteAndDeleteWaitsForWhatNamesTheSection() throws Exception {
    try (var site = open(KIT, TEXT)) {
      site.openGrid();
      var dialog = new AtomicReference<DialogScaffold>();
      var offered = new AtomicReference<Boolean>();
      site.standIns.fileDialog.set((title, shown) -> {
        offered.set(shown.primaryButton().isEnabled());
        dialog.set(shown);
      });
      edt(() -> {
        var list = site.view.kitPanes().editors().getFirst().sections();
        for (var key : List.of("shift F10", "CONTEXT_MENU")) {
          var bound = list.getInputMap().get(KeyStroke.getKeyStroke(key));
          assertNotNull(bound, "the section menu has no " + key);
          assertNotNull(list.getActionMap().get(bound), key);
        }
        return null;
      });
      pressOnSections(site, "F2");
      awaitState(() -> dialog.get() != null, "the rename dialog");
      edt(() -> {
        assertEquals("low", ((JTextField) named(dialog.get(), "kitName")).getText());
        assertEquals("Rename", dialog.get().primaryButton().getText());
        dialog.get().dismiss();
        return null;
      });

      dialog.set(null);
      pressOnSections(site, "DELETE");
      awaitState(() -> dialog.get() != null, "the delete dialog");
      assertFalse(offered.get(), "not before it says what names the section");
      awaitState(() -> dialog.get().primaryButton().isEnabled(), "Delete");
      assertEquals("Delete", edt(() -> dialog.get().primaryButton().getText()));
    }
  }

  @Test
  void aKitsOwnButtonsAreAboutThatKitWhereverTheKeysAre() throws Exception {
    try (var site = open(KIT, TEXT)) {
      var blank = Path.of("bay/data/kits/blank.aekit");
      Files.writeString(site.root().resolve(blank), KitChanges.emptyKit("blank"));
      edt(() -> site.view.kitPanes().openKit(blank, true));
      awaitState(() -> site.pane(blank, "kit.new-section") != null, "the empty kit", 30);
      site.openGrid();

      // The empty kit's page is behind the grid, which the keys and the menus would act on.
      var page = edt(() -> (JButton) site.pane(blank, "kit.new-section"));
      var asked = site.clicked(page);
      assertEquals("Add a section to blank.aekit", edt(asked::headingText));
      edt(() -> {
        asked.dismiss();
        return null;
      });

      // And the grid is behind the page, after its text changed there.
      edt(() -> site.view.kitPanes().openKit(blank, true));
      edt(() -> {
        site.view.editorPanel().open(KIT);
        return null;
      });
      awaitState(() -> KIT.equals(site.view.editorPanel().currentFile()), "the kit's text");
      edt(() -> {
        site.view.editorPanel().selectedEditor().area().append("# more\n");
        return null;
      });
      var plus =
          edt(() -> (JButton) named(site.view.kitPanes().editors().getFirst(), "kit.add-role"));
      awaitState(() -> Buttons.acts(plus), "the grid's button");
      var other = site.clicked(plus);
      assertEquals("Add a role to wall.aekit", edt(other::headingText));
    }
  }

  @Test
  void aKitsButtonsAreAskedAgainWhenItsGridComesBack() throws Exception {
    try (var site = open(KIT, TEXT)) {
      site.openGrid();
      var plus =
          edt(() -> (JButton) named(site.view.kitPanes().editors().getFirst(), "kit.add-role"));
      edt(() -> {
        site.view.editorPanel().open(KIT);
        return null;
      });
      awaitState(() -> KIT.equals(site.view.editorPanel().currentFile()), "the kit's text");
      edt(() -> {
        assertTrue(Buttons.acts(plus));
        // Its standing changes with nothing to tell the view.
        site.view.editorPanel().selectedEditor().area().setEditable(false);
        var view = SwingUtilities.getAncestorOfClass(KitView.class, plus);
        // With no window, the view is shown by itself, out of the dock.
        view.getParent().remove(view);
        view.setVisible(false);
        view.addNotify();
        view.setVisible(true);
        return null;
      });

      // Asked for on the next turn, before anything from the engine could have told the view.
      assertFalse(edt(() -> Buttons.acts(plus)));
    }
  }

  @Test
  void aCopyTakesTheOpenTextAndNotTheFile() throws Exception {
    try (var site = open(KIT, TEXT)) {
      site.openGrid();
      var editor = edt(() -> site.view.kitPanes().editors().getFirst());
      edt(() -> {
        editor.moveTo(1, 0);
        editor.paintCell();
        return null;
      });
      site.awaitText(text -> text.contains("\"ss\""), "the painted cell");
      assertEquals(TEXT, read(site.root().resolve(KIT)), "not saved");

      site.copyOf(KIT, "fence");
      var copy = site.root().resolve("bay/data/kits/fence.aekit");
      awaitState(() -> Files.exists(copy), "the copy");
      assertTrue(Files.readString(copy).contains("\"ss\""), Files.readString(copy));

      // What the tab holds now does not read, so there is nothing to copy.
      edt(() -> {
        site.view.editorPanel().open(KIT);
        return null;
      });
      awaitState(() -> KIT.equals(site.view.editorPanel().currentFile()), "the kit's text");
      edt(() -> {
        var area = site.view.editorPanel().selectedEditor().area();
        area.replaceRange(
            "bay = 0", area.getText().indexOf("bay = 1"), area.getText().indexOf("bay = 1") + 7);
        return null;
      });
      var dialog = site.copyOf(KIT, "gate");
      site.awaitProblem(dialog, "bay/data/kits/wall.aekit doesn’t read as a kit:");
      assertFalse(Files.exists(site.root().resolve("bay/data/kits/gate.aekit")));
    }
  }

  @Test
  void theWarningReadsWhatAnOpenDesignHoldsNow() throws Exception {
    try (var site = open(KIT, TEXT)) {
      var bridges = Path.of("bay/bridges.ae");
      Files.writeString(site.root().resolve(bridges), "structure main_span {}\n");
      site.openGrid();
      awaitState(() -> site.demo().designFiles().contains(bridges), "the file to be listed");
      edt(() -> {
        site.view.editorPanel().open(bridges);
        return null;
      });
      awaitState(() -> bridges.equals(site.view.editorPanel().currentFile()), "the design's tab");
      edt(() -> {
        site.view.editorPanel().selectedEditor().area().setText(BRIDGES);
        return null;
      });

      var dialog = site.ask("kit.delete-section");
      site.awaitUses();

      var said = edt(() -> texts(named(dialog, KitUsesPanel.NAME)));
      assertTrue(said.contains("structure main_span in bay/bridges.ae"), said.toString());
    }
  }

  @Test
  void closingTheSiteClosesTheKitDialog() throws Exception {
    try (var site = open(KIT, TEXT)) {
      site.openGrid();
      var dialog = site.ask("kit.rename-section");

      edt(() -> {
        site.view.dispose();
        return null;
      });

      assertTrue(edt(dialog::dismissed));
    }
  }

  @Test
  void aNewKitCalledOffOrNoLongerAllowedIsNotWritten() throws Exception {
    try (var site = open(KIT, TEXT)) {
      var dialog = site.ask("kit.new");
      site.type("kitName", "called_off");
      edt(() -> {
        dialog.primaryButton().doClick(0);
        dialog.dismiss();
        return null;
      });
      // One asked for after it is written, so the first has had its answer from the engine.
      var second = site.ask("kit.new");
      site.type("kitName", "second");
      site.press();
      // The file is there a moment before its dialog closes, and New kit only raises an open one.
      awaitState(second::dismissed, "the second kit's dialog to close");
      assertTrue(Files.exists(site.root().resolve("bay/data/kits/second.aekit")));
      assertFalse(Files.exists(site.root().resolve("bay/data/kits/called_off.aekit")));

      var refused = site.ask("kit.new");
      site.type("kitName", "during_a_turn");
      var review =
          org.assemblyengine.studio.workspace.review.ReviewTestHooks.proposals(
              site.view.proposals());
      awaitState(
          () -> {
            if (review.agentTurnUnavailableReason() != null) return false;
            refused.primaryButton().doClick(0);
            // An agent begins before the engine has answered.
            site.view.proposals().prepareAgentTurn();
            assertTrue(site.view.proposals().agentOwnsDisk());
            return true;
          },
          "agent checkpoint controls");
      var destination = site.root().resolve("bay/data/kits/during_a_turn.aekit");
      awaitState(
          () ->
              refused.dismissed()
                  || named(refused, KitForm.PROBLEM) instanceof JTextComponent note
                      && note.isVisible()
                      && !note.getText().isBlank(),
          "the result of starting a turn during the kit read");
      assertFalse(Files.exists(destination));
      assertFalse(refused.dismissed());
      var problem = edt(() -> ((JTextComponent) named(refused, KitForm.PROBLEM)).getText());
      assertTrue(
          problem.startsWith("Wait for the agent to finish before creating a kit."), problem);
    }
  }

  @Test
  void theNameOfferedForANewKitIsNotOneThatIsTaken() throws Exception {
    try (var site = open(Path.of("bay/data/kits/new_kit.aekit"), TEXT)) {
      var dialog = site.ask("kit.new");

      assertEquals("new_kit_2", edt(() -> ((JTextField) named(dialog, "kitName")).getText()));
    }
  }

  @Test
  void openKitListsAKitAsDeepAsNewKitMakesOne() throws IOException {
    var root = temporary.toRealPath();
    var deepest = NewKitFile.spelled("a/b/c/d/e/f", "wall");
    var file = ((NewKitFile.Accepted) deepest).file();
    NewKitFile.create(root, file, TEXT);

    assertEquals(List.of(file), KitFiles.list(root).stream().map(KitFiles.Entry::file).toList());
  }

  @Test
  void theSectionDialogsNameTheirKitAndWaitForWhatNamesTheSection() throws Exception {
    edt(() -> {
      StudioTheme.install(Theme.DARK);
      var nothing = new KitUses.Found(List.of(), List.of());
      var renaming = new KitUsesPanel("low", "");
      var rename =
          KitDialogs.rename("wall.aekit", "low", Set.of("low"), renaming, name -> null, () -> {});
      var deleting = new KitUsesPanel("low", "");
      var delete = KitDialogs.delete("wall.aekit", "low", deleting, null, () -> {});
      assertEquals("Rename the section low of wall.aekit", rename.dialog().headingText());
      assertEquals("Delete the section low of wall.aekit?", delete.dialog().headingText());
      assertFalse(rename.action().isEnabled());
      assertFalse(delete.action().isEnabled());
      renaming.show(nothing);
      deleting.show(nothing);
      assertTrue(rename.action().isEnabled());
      assertTrue(delete.action().isEnabled());
      return null;
    });
  }

  @Test
  void aCopyMayKeepASizeOverTheLimitAndTakeNoOtherOverIt() throws Exception {
    var wide = new Kit.Section("low", 70, 1, 1, Collections.nCopies(70, ""));
    var asked = new ArrayList<Integer>();
    edt(() -> {
      StudioTheme.install(Theme.DARK);
      var form =
          KitDialogs.duplicate(
              "wall.aekit",
              wide,
              new KitDetails.Spot(0, 0),
              Set.of("low"),
              copy -> {
                asked.add(copy.width());
                return wanted -> CompletableFuture.completedFuture(Optional.of("Not now."));
              },
              () -> {});
      var dialog = form.dialog();
      assertEquals("Copy the section low of wall.aekit", dialog.headingText());
      var width = (JTextField) named(dialog, "kitWidth");
      dialog.primaryButton().doClick(0);
      width.setText("71");
      form.action().setEnabled(true);
      dialog.primaryButton().doClick(0);
      assertEquals(
          "Width must be a whole number from 1 to 64, or 70 as in low.",
          ((JTextComponent) named(dialog, KitForm.PROBLEM)).getText());
      return null;
    });
    assertEquals(List.of(70), asked);
  }

  @Test
  void theWarningSaysWhatItCouldNotReadAndWhereItDidNotLook() throws Exception {
    var said =
        edt(() -> {
          StudioTheme.install(Theme.DARK);
          var panel = new KitUsesPanel("low", "");
          var use = new KitUses.Use("structure", "span", Path.of("bridges.ae"), List.of(), true);
          panel.show(new KitUses.Found(List.of(use), List.of(Path.of("broken.ae"))));
          return String.join("\n", texts(panel));
        });

    assertTrue(said.contains("structure span in bridges.ae (names no kit)"), said);
    assertTrue(said.contains("Studio couldn’t read broken.ae."), said);
    assertTrue(said.contains("It doesn’t look in locked libraries"), said);
  }

  private static void pressOnSections(Opened site, String key) throws Exception {
    edt(() -> {
      var list = site.view.kitPanes().editors().getFirst().sections();
      var bound = list.getInputMap().get(KeyStroke.getKeyStroke(key));
      list.getActionMap().get(bound).actionPerformed(new ActionEvent(list, 0, key));
      return null;
    });
  }

  private static String read(Path file) {
    try {
      return Files.readString(file);
    } catch (IOException failure) {
      return null;
    }
  }

  /// Whether a label in the component reads exactly this.
  private static boolean says(Component component, String text) {
    if (component instanceof JLabel label && text.equals(label.getText())) return true;
    return component instanceof Container container
        && Stream.of(container.getComponents()).anyMatch(child -> says(child, text));
  }

  private static List<String> texts(Component component) {
    var texts = new ArrayList<String>();
    if (component instanceof JTextComponent text) texts.add(text.getText());
    if (component instanceof Container container)
      for (var child : container.getComponents()) texts.addAll(texts(child));
    return texts;
  }

  private Opened open() throws Exception {
    return open(null, null);
  }

  /// A trusted site with one kit, or none, over the real engine.
  private Opened open(Path kit, String text) throws Exception {
    return open(kit, text, Map.of());
  }

  private Opened openLibrary(Map<String, String> files) throws Exception {
    return open(null, null, files);
  }

  private Opened open(Path kit, String text, Map<String, String> library) throws Exception {
    var ae = TestEngine.runtime().resolve("ae");
    assumeTrue(Files.isExecutable(ae), "pinned runtime not present at " + ae);
    var root = Files.createDirectories(temporary.resolve("site")).toRealPath();
    Files.writeString(
        root.resolve("site.ae"),
        """
        site kit_yard {
          language = 1
          dimension = "minecraft:overworld"
          bounds = { min = [0, 0, 0] max = [15, 15, 15] }
        }
        """);
    if (kit != null) {
      var original = root.resolve(Path.of("bay").relativize(kit));
      Files.createDirectories(original.getParent());
      Files.writeString(original, text);
    }
    var lock =
        library.isEmpty()
            ? "{\"components\":{},\"libraries\":{}}\n"
            : KitTextEngineTest.library(root, library).lock();
    Files.writeString(root.resolve("ae.lock"), lock);
    WorldServeFixture.convert(ae, root);
    var preferences = new StudioPreferences(temporary.resolve("state/preferences.properties"));
    preferences.setEnginePath(ae);
    preferences.setSiteTrust(root, true);
    var demo = DemoSite.openWorld(WorldServeFixture.scope(ae, root).inspection());
    var standIns = new StandIns();
    var view =
        edt(() -> {
          StudioTheme.install(Theme.DARK);
          return WorkspaceView.of(demo)
              .onQuit(() -> {})
              .preferences(preferences)
              .mutationRuns(new MutationRuns())
              .prompts(standIns.prompts())
              .deliveries(standIns.deliveries())
              .build();
        });
    var opened = new Opened(view, demo, standIns, new AtomicReference<>());
    try {
      awaitState(() -> demo.lsp().state() == LanguageServer.State.READY, "the engine", 60);
      awaitState(() -> !view.loading(), "the site to open");
      return opened;
    } catch (Exception | Error failure) {
      opened.close();
      throw failure;
    }
  }

  private record Opened(
      WorkspaceView view, DemoSite demo, StandIns standIns, AtomicReference<DialogScaffold> dialog)
      implements AutoCloseable {
    Path root() {
      return demo.root();
    }

    Path libraryKit(String name) {
      var folder =
          org.assemblyengine.studio.contracts.LibraryStore.folders(root(), true)
              .get("fixture.halls");
      return root().relativize(folder.resolve("data/kits").resolve(name));
    }

    /// Runs a command and gives the dialog it asks in.
    DialogScaffold ask(String command) throws Exception {
      dialog.set(null);
      standIns.fileDialog.set((title, shown) -> dialog.set(shown));
      // Run in the same turn that finds it available. Studio can be busy again by the next one.
      awaitState(
          () -> {
            if (view.unavailableReason(command) != null) return false;
            view.run(command);
            return true;
          },
          command);
      try {
        awaitState(() -> dialog.get() != null, "the dialog of " + command);
      } catch (AssertionError never) {
        throw new AssertionError(
            never.getMessage() + "; on screen: " + edt(() -> texts(view)), never);
      }
      return dialog.get();
    }

    void type(String field, String text) throws Exception {
      edt(() -> {
        ((JTextField) named(dialog.get(), field)).setText(text);
        return null;
      });
    }

    /// Clicks a button and gives the dialog it asks in.
    DialogScaffold clicked(JButton button) throws Exception {
      dialog.set(null);
      standIns.fileDialog.set((title, shown) -> dialog.set(shown));
      edt(() -> {
        assertTrue(Buttons.acts(button), button.getToolTipText());
        button.doClick(0);
        return null;
      });
      awaitState(() -> dialog.get() != null, "the dialog of " + button.getName());
      return dialog.get();
    }

    DialogScaffold copyOf(Path kit, String name) throws Exception {
      var asked = ask("kit.new");
      edt(() -> {
        ((JComboBox<?>) named(asked, "kitCopyFrom")).setSelectedItem(kit.toString());
        return null;
      });
      type("kitName", name);
      press();
      return asked;
    }

    void awaitProblem(DialogScaffold asked, String start) throws Exception {
      awaitState(
          () ->
              named(asked, KitForm.PROBLEM) instanceof JTextComponent note
                  && note.isVisible()
                  && note.getText().startsWith(start),
          start);
    }

    /// The component of this name in the pane of `kit`, or null.
    Component pane(Path kit, String name) {
      return view.extensionPanes().panes().stream()
          .filter(pane -> pane.title().equals("Kit " + kit.getFileName()))
          .map(pane -> named(pane.component(), name))
          .filter(found -> found != null)
          .findFirst()
          .orElse(null);
    }

    void press() throws Exception {
      edt(() -> {
        JButton button = dialog.get().primaryButton();
        assertNotNull(button);
        assertTrue(button.isEnabled(), button.getText());
        button.doClick(0);
        return null;
      });
    }

    void awaitUses() throws Exception {
      awaitState(
          () -> texts(named(dialog.get(), KitUsesPanel.NAME)).size() > 1, "what names the section");
    }

    void openGrid() throws Exception {
      edt(() -> view.kitPanes().openKit(KIT, true));
      awaitState(() -> !view.kitPanes().editors().isEmpty(), "the kit's grid", 30);
    }

    Component inPane(String name) {
      return view.extensionPanes().panes().stream()
          .filter(pane -> pane.title().startsWith("Kit "))
          .map(pane -> named(pane.component(), name))
          .filter(found -> found != null)
          .findFirst()
          .orElse(null);
    }

    EditorPanel.Tab tab() {
      return view.editorPanel().openTabs().stream()
          .filter(tab -> tab.editor.file().toString().endsWith(".aekit"))
          .findFirst()
          .orElseThrow();
    }

    String status() {
      return ((JLabel) named(view, "statusMessage")).getText();
    }

    void awaitText(Predicate<String> wanted, String what) throws Exception {
      awaitState(() -> wanted.test(tab().editor.area().getText()), what, 30);
    }

    @Override
    public void close() {
      try {
        SwingUtilities.invokeAndWait(view::dispose);
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException(interrupted);
      } catch (InvocationTargetException failure) {
        throw new IllegalStateException(failure.getCause());
      }
    }
  }
}
