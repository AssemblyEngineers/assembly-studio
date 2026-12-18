package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.CellEditorWorkspaceTest.await;
import static org.assemblyengine.studio.workspace.CellEditorWorkspaceTest.connect;
import static org.assemblyengine.studio.workspace.CellEditorWorkspaceTest.edt;
import static org.assemblyengine.studio.workspace.CellEditorWorkspaceTest.find;
import static org.assemblyengine.studio.workspace.CellEditorWorkspaceTest.key;
import static org.assemblyengine.studio.workspace.CellEditorWorkspaceTest.onEdt;
import static org.assemblyengine.studio.workspace.CellEditorWorkspaceTest.open;
import static org.assemblyengine.studio.workspace.CellEditorWorkspaceTest.paint;
import static org.assemblyengine.studio.workspace.CellEditorWorkspaceTest.showWorkspace;
import static org.assemblyengine.studio.workspace.CellEditorWorkspaceTest.storedRegistry;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.KeyboardFocusManager;
import java.awt.event.KeyEvent;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageContext.Change;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.workspace.findings.FindingsTestHooks;
import org.assemblyengine.studio.workspace.inspector.InspectorTestHooks;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

@EnabledIfEnvironmentVariable(named = "AE_TEST_RUNTIME", matches = ".+")
@EnabledIfEnvironmentVariable(named = "STUDIO_NEXT_EARTHWORKS", matches = ".+")
class CellsInspectorEditingTest {
  private static final Path DESIGN = Path.of("platform_east.ae");
  private static final String LEG = "platform_east_leg_nw";
  private static final String STONE = "minecraft:stone";
  private static final String GLASS = "minecraft:glass";
  private static final String LIGHT_BLUE_GLASS = "minecraft:light_blue_stained_glass";
  private static final String SOURCE =
      """
      cells platform_east {
        box = { min = [34, 70, 99] max = [42, 70, 107] }
        block = "minecraft:stone"
      }

      cells platform_east_leg_nw {
        box = { min = [34, 66, 99] max = [34, 69, 99] }
        block = "minecraft:stone"
      }
      """;

  @Test
  void aPrintedCoordinateEditKeepsTheSameDeclarationReadyForBlockEdits(@TempDir Path root)
      throws Exception {
    var surface = openRailYard(root);
    try {
      edt(() -> {
        assertEditableBlock(surface, STONE);
        var minY = find(surface.view().elementInspector(), JTextField.class, "Box Min Y");
        assertNotNull(minY);
        assertTrue(minY.isEnabled());
        assertEquals("66", minY.getText());
        minY.setText("65");
        minY.postActionEvent();
      });
      var edited = SOURCE.replace("[34, 66, 99]", "[34, 65, 99]");
      awaitEdit(
          surface,
          "coordinate applied and current Inspector rebound",
          () ->
              edited.equals(surface.view().editorPanel().currentText()) && currentMembers(surface));
      for (var theme : Theme.values()) {
        edt(() -> {
          StudioTheme.switchTo(theme);
          SwingUtilities.updateComponentTreeUI(surface.view());
          assertEditableBlock(surface, STONE);
          paint(surface.view().elementInspector(), "local-cells-after-edit-" + theme.id());
        });
      }
      verifyDraftReturnsToItsDeclaration(surface);
      var choose =
          onEdt(() -> {
            var button = surface.choose();
            button.doClick(0);
            return button;
          });
      await("live block picker", () -> surface.picker().get() != null);
      edt(() -> {
        var picker = surface.picker().get();
        picker.search().setText("light blue stained glass");
        assertEquals(LIGHT_BLUE_GLASS, picker.results().getSelectedValue());
        key(picker.search(), "ENTER");
      });
      var glass = withLightBlueGlass(edited);
      awaitEdit(
          surface,
          "glass applied to the northwest leg only",
          () ->
              glass.equals(surface.view().editorPanel().currentText()) && currentMembers(surface));
      edt(() -> {
        assertEditableBlock(surface, LIGHT_BLUE_GLASS);
        assertSame(choose, surface.choose(), "The chooser stays mounted through the block write");
        assertFalse(draftNote(surface).isVisible());
      });
    } finally {
      surface.close();
    }
  }

  @Test
  void aRefusedAdoptionRemainsUnsetUntilAnEditIsApplied(@TempDir Path root) throws Exception {
    var surface = openRailYard(root);
    try {
      var inspector = surface.view().elementInspector();
      var printed = new AtomicReference<Consumer<WorkspaceEditApplier.Outcome>>();
      edt(() -> {
        inspector.onNamedEdit((edit, title, done) -> printed.set(done));
        var adopt = find(inspector, JButton.class, "addSetting");
        assertNotNull(adopt);
        assertEquals("Adopt matching blocks", adopt.getText());
        adopt.doClick(0);
        assertAdoptionUnset(surface);
      });
      await("Engine returned the printed adoption edit", () -> printed.get() != null);
      var refusedControl = onEdt(() -> find(inspector, JButton.class, "addSetting"));
      edt(() -> {
        assertAdoptionUnset(surface);
        printed
            .get()
            .accept(
                new WorkspaceEditApplier.Refused(
                    "The design changed.", "The file version changed.", null));
        assertAdoptionUnset(surface);
        assertNotNull(InspectorTestHooks.recoveryDetails(inspector));
        surface.view().run("inspector.recover-setting");
        assertAdoptionUnset(surface);
        inspector.onNamedEdit(surface.view().editorPanel()::applyPrintedEdit);
      });
      await(
          "adoption action ready after recovery",
          () ->
              find(inspector, JButton.class, "addSetting") != refusedControl
                  && surface.view().unavailableReason("inspector.addSetting") == null);
      edt(() -> surface.view().run("inspector.addSetting"));
      awaitEdit(
          surface,
          "written adoption",
          () ->
              surface.view().editorPanel().currentText().contains("adopt = in_place")
                  && find(inspector, JButton.class, "remove-adopt--1") != null);
    } finally {
      surface.close();
    }
  }

  @Test
  @EnabledIfSystemProperty(named = "java.awt.headless", matches = "false")
  void undoAfterChoosingABlockLeavesTheFindingsFilterAlone(@TempDir Path root) throws Exception {
    var surface = openRailYard(root, false);
    try {
      var window =
          onEdt(() -> {
            MenuBars.installNativeAppMenu();
            surface.view().setSize(960, 640);
            return showWorkspace(surface.view());
          });
      verifyBlockChoiceUndo(surface, window);
    } finally {
      surface.close();
    }
  }

  private static void verifyBlockChoiceUndo(CellEditorWorkspaceTest.Surface surface, JFrame window)
      throws Exception {
    var view = surface.view();
    await("workspace focus", window::isFocused);
    var filter =
        onEdt(() -> {
          find(view, JButton.class, "view.findings").doClick(0);
          return find(
              FindingsTestHooks.surface(view.allFindings()), JTextField.class, "findingsQuery");
        });
    await("empty Findings filter focus", () -> filter.isFocusOwner() && filter.getText().isEmpty());
    var search = openNativeBlockPicker(surface, window);
    edt(() -> press(search, KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0)));
    await("Findings filter focus after Escape", filter::isFocusOwner);

    chooseLightBlueGlass(openNativeBlockPicker(surface, window));
    var changed = withLightBlueGlass(SOURCE);
    awaitEdit(
        surface,
        "block written with Undo available",
        () ->
            changed.equals(view.editorPanel().currentText())
                && view.unavailableReason("edit.undo-workspace-edit") == null);
    var undo = Actions.get("edit.undo").keyStroke();
    await("Undo starts at the block chooser", () -> surface.choose().isFocusOwner());
    edt(() -> press(surface.choose(), undo));
    awaitEdit(
        surface,
        "Undo restored the block",
        () -> SOURCE.equals(view.editorPanel().currentText()) && currentMembers(surface));
    verifyNavigationKeepsFilterUndo(surface, window, filter, undo, changed);
    verifyReselectKeepsFilterUndo(surface, window, filter, undo, changed);
  }

  private static JTextField openNativeBlockPicker(
      CellEditorWorkspaceTest.Surface surface, JFrame window) throws Exception {
    // Activating the button can leave focus on the filter until the picker takes it.
    edt(() -> surface.choose().doClick(0));
    return awaitPickerSearch(window, "blocksSearch");
  }

  private static JTextField awaitPickerSearch(JFrame window, String name) throws Exception {
    await(name + " focus", () -> focusedPickerSearch(window, name) != null);
    return onEdt(() -> focusedPickerSearch(window, name));
  }

  private static JTextField focusedPickerSearch(JFrame window, String name) {
    var focused = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
    return focused instanceof JTextField field
            && name.equals(field.getName())
            && SwingUtilities.getWindowAncestor(field) instanceof JDialog picker
            && picker.getOwner() == window
        ? field
        : null;
  }

  private static void chooseLightBlueGlass(JTextField search) throws Exception {
    edt(() -> {
      search.setText("light blue stained glass");
      press(search, KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0));
    });
  }

  private static String withLightBlueGlass(String source) {
    return source.replace(
        "[34, 69, 99] }\n  block = \"minecraft:stone\"",
        "[34, 69, 99] }\n  block = \"" + LIGHT_BLUE_GLASS + "\"");
  }

  private static void verifyNavigationKeepsFilterUndo(
      CellEditorWorkspaceTest.Surface surface,
      JFrame window,
      JTextField filter,
      KeyStroke undo,
      String changed)
      throws Exception {
    var view = surface.view();
    var inspector = view.elementInspector();
    var write = new AtomicReference<Runnable>();
    // Let the user leave the chooser before the printed edit reaches the source.
    edt(() ->
        inspector.onNamedEdit((edit, title, done) ->
            write.set(() -> view.editorPanel().applyPrintedEdit(edit, title, done))));
    try {
      chooseLightBlueGlass(openNativeBlockPicker(surface, window));
      await("printed block edit waiting to write", () -> write.get() != null);
      await("chooser focus before navigation", () -> surface.choose().isFocusOwner());
      finishBlockEditFromFilter(surface, filter, undo, changed, write.get());
    } finally {
      edt(() -> inspector.onNamedEdit(view.editorPanel()::applyPrintedEdit));
    }
  }

  private static void finishBlockEditFromFilter(
      CellEditorWorkspaceTest.Surface surface,
      JTextField filter,
      KeyStroke undo,
      String changed,
      Runnable write)
      throws Exception {
    var view = surface.view();
    edt(() -> assertTrue(filter.requestFocusInWindow()));
    await("Findings filter focus while the block edit is pending", filter::isFocusOwner);
    edt(() -> {
      filter.replaceSelection("platform");
      write.run();
    });
    awaitEdit(
        surface,
        "block written while Filter has focus",
        () -> changed.equals(view.editorPanel().currentText()) && currentMembers(surface));
    edt(() -> {
      assertEquals("platform", filter.getText());
      press(filter, undo);
      assertEquals("", filter.getText());
      assertEquals(changed, view.editorPanel().currentText());
    });
  }

  private static void verifyReselectKeepsFilterUndo(
      CellEditorWorkspaceTest.Surface surface,
      JFrame window,
      JTextField filter,
      KeyStroke undo,
      String changed)
      throws Exception {
    var view = surface.view();
    edt(() -> {
      assertEditableBlock(surface, LIGHT_BLUE_GLASS);
      assertNull(view.unavailableReason("edit.undo-workspace-edit"));
      filter.replaceSelection("platform");
      press(filter, Actions.get("app.palette").keyStroke());
    });
    var palette = awaitPickerSearch(window, "commandPaletteSearch");
    edt(() -> {
      palette.setText("Choose block");
      press(palette, KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0));
    });
    var search = awaitPickerSearch(window, "blocksSearch");
    chooseLightBlueGlass(search);
    await(
        "Findings filter focus after reselecting the current block",
        () -> !search.isShowing() && filter.isFocusOwner());
    edt(() -> {
      assertEquals("platform", filter.getText());
      press(filter, undo);
      assertEquals("", filter.getText());
      assertEquals(changed, view.editorPanel().currentText());
      assertNull(view.unavailableReason("edit.undo-workspace-edit"));
    });
  }

  private static void press(Component target, KeyStroke stroke) {
    assertTrue(target.isFocusOwner(), () -> "Expected focus on " + target.getName());
    var keys = KeyboardFocusManager.getCurrentKeyboardFocusManager();
    for (int id : new int[] {KeyEvent.KEY_PRESSED, KeyEvent.KEY_RELEASED})
      keys.dispatchEvent(
          new KeyEvent(
              target,
              id,
              System.currentTimeMillis(),
              stroke.getModifiers(),
              stroke.getKeyCode(),
              KeyEvent.CHAR_UNDEFINED));
  }

  private static void awaitEdit(
      CellEditorWorkspaceTest.Surface surface, String state, BooleanSupplier ready)
      throws Exception {
    try {
      await(state, ready);
    } catch (AssertionError waiting) {
      var detail =
          onEdt(() -> {
            var inspector = surface.view().elementInspector();
            var refusal = find(inspector, JTextComponent.class, "designMessageText");
            return "Checked: "
                + currentMembers(surface)
                + "\n"
                + (refusal == null ? "" : refusal.getText() + "\n")
                + surface.view().editorPanel().currentText();
          });
      throw new AssertionError(detail, waiting);
    }
  }

  private static void assertAdoptionUnset(CellEditorWorkspaceTest.Surface surface) {
    var inspector = surface.view().elementInspector();
    assertNull(find(inspector, JButton.class, "remove-adopt--1"));
    assertNotNull(find(inspector, JButton.class, "addSetting"));
    assertEquals(SOURCE, surface.view().editorPanel().currentText());
  }

  private static void verifyDraftReturnsToItsDeclaration(CellEditorWorkspaceTest.Surface surface)
      throws Exception {
    edt(() -> {
      surface.block().setText(GLASS);
      assertTrue(draftNote(surface).isVisible());
    });
    surface.inspect(DESIGN, "platform_east");
    edt(() -> assertEquals(STONE, surface.block().getText()));
    surface.inspect(DESIGN, LEG);
    edt(() -> {
      assertEditableBlock(surface, GLASS);
      assertTrue(draftNote(surface).isVisible());
      key(surface.block(), "ESCAPE");
      assertEditableBlock(surface, STONE);
      assertFalse(draftNote(surface).isVisible());
    });
  }

  private static void assertEditableBlock(CellEditorWorkspaceTest.Surface surface, String text) {
    assertEquals(text, surface.block().getText());
    assertTrue(surface.block().isEditable());
    assertEquals("Choose block…", surface.choose().getText());
    assertEquals("", surface.notice());
    assertNull(surface.view().unavailableReason("studio.choose-block"));
  }

  private static Prose draftNote(CellEditorWorkspaceTest.Surface surface) {
    return find(surface.view().elementInspector(), Prose.class, "blockDraft");
  }

  private static boolean currentMembers(CellEditorWorkspaceTest.Surface surface) {
    var selected = surface.view().elementInspector().currentMembers();
    return surface.model().lsp().designCurrent()
        && selected != null
        && LEG.equals(selected.members().element().name())
        && selected.members().retained().versions().equals(surface.model().lsp().fileVersions());
  }

  private static CellEditorWorkspaceTest.Surface openRailYard(Path site) throws Exception {
    return openRailYard(site, true);
  }

  private static CellEditorWorkspaceTest.Surface openRailYard(Path site, boolean capturePicker)
      throws Exception {
    Files.writeString(
        site.resolve("site.ae"),
        """
        site rail_yard {
          language = 1
          dimension = "minecraft:overworld"
          bounds = { min = [0, -64, 0] max = [255, 319, 255] }
        }
        """);
    Files.writeString(site.resolve(DESIGN), SOURCE);
    var registry = railYardRegistry(site);
    var local = DemoSite.openLocal(site);
    var surface = open(local, Theme.DARK, capturePicker);
    try {
      var session = connect(local);
      var digest = registry.getFileName().toString().replace(".json", "");
      session.setContext(Change.KEEP, Change.select(digest)).get(12, TimeUnit.SECONDS);
      surface.inspect(DESIGN, LEG);
      await(
          "Rail yard design and registry",
          () -> currentMembers(surface) && registry.equals(surface.view().blockListFile()));
      return surface;
    } catch (Exception | AssertionError failure) {
      surface.close();
      throw failure;
    }
  }

  private static Path railYardRegistry(Path site) throws Exception {
    var fixture = storedRegistry(site);
    var registry = Json.object(Json.read(fixture));
    var blocks = new TreeMap<>(Json.object(registry.get("blocks")));
    blocks.put(GLASS, blocks.get(STONE));
    blocks.put(LIGHT_BLUE_GLASS, blocks.get(STONE));
    registry.put("blocks", blocks);
    var bytes = Json.encode(registry).getBytes(StandardCharsets.UTF_8);
    var digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    return Files.write(fixture.resolveSibling(digest + ".json"), bytes);
  }
}
