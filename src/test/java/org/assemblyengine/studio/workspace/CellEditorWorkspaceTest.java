package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.KeyboardFocusManager;
import java.awt.event.ActionEvent;
import java.awt.event.FocusEvent;
import java.awt.event.HierarchyEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JTextField;
import javax.swing.JTree;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.undo.UndoManager;
import org.assemblyengine.studio.FixtureSite;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.findings.Findings.Finding;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageContext.Change;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.lsp.WorldServeFixture;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.QuickPicker;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.command.CommandTestHooks;
import org.assemblyengine.studio.workspace.command.StoredInputs;
import org.assemblyengine.studio.workspace.engine.EngineTestHooks;
import org.assemblyengine.studio.workspace.findings.FindingsTestHooks;
import org.assemblyengine.studio.workspace.inspector.InspectorTestHooks;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class CellEditorWorkspaceTest {
  private static final String CHOOSE = "studio.choose-block";
  private static final Path DEMO = Path.of("demo/sites/neotrains-east").toAbsolutePath();
  private static final Path BLOCKS = Path.of("bay/blocks.ae");
  private static final String STONE = "minecraft:stone";
  private static final String UNLISTED = "minecraft:stnoe";
  private static final String DIRT = "minecraft:dirt";
  private static final Path BLOCK_FINDING_INPUTS =
      Path.of("app/src/test/resources/contracts/plan-directory/one-box");
  private static final String SOURCE =
      """
      cells first {
        box = { min = [1, 1, 1] max = [1, 1, 1] }
        block = "minecraft:stone"
      }
      cells second {
        box = { min = [2, 1, 1] max = [2, 1, 1] }
        block = "minecraft:stone"
      }
      """;
  private static final String FINDING_SOURCE = SOURCE.replace(STONE, UNLISTED);

  @Test
  void aPathWithoutTheDemoLayoutGetsTheNormalOpenFailure() {
    for (var site : List.of(DEMO.getRoot(), DEMO.getRoot().resolve("copied-demo"))) {
      var failure = assertThrows(IllegalArgumentException.class, () -> DemoSite.open(site));
      assertTrue(failure.getMessage().contains("recorded demo"));
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void demoCatalogBrowsesTheSelectedBlockInTheInspector(Theme theme) throws Exception {
    var surface = open(DemoSite.open(DEMO), theme);
    try {
      var file = Path.of("plots/east.ae");
      var source = surface.model().read(file);
      surface.inspect(file, "platform_deck");
      edt(() -> {
        assertNull(surface.view().blockListFile());
        assertFalse(surface.view().hasPlanInputs());
        assertNull(surface.view().commandLine(CHOOSE));
        assertFalse(surface.block().isEditable());
        // The pane says once that the demo is read-only, so the block field carries its own
        // reason in its tooltip and accessible description rather than a second line.
        assertEquals("", surface.notice());
        var reason = "This demo block setting is read-only.";
        assertTrue(surface.block().getToolTipText().contains(reason));
        assertTrue(
            surface.block().getAccessibleContext().getAccessibleDescription().contains(reason));
        assertEquals("Browse blocks…", surface.choose().getText());
        checkRecordedCells(surface, source);
        paint(surface.view().elementInspector(), "demo-block-inspector-" + theme.id());
        assertSectionsSpacedAlike(surface.view().elementInspector());
        var menu = find(MenuBars.build(surface.view()), JMenuItem.class, CHOOSE);
        assertNotNull(menu);
        assertTrue(menu.isEnabled());
        menu.doClick(0);
      });
      await("demo block picker", () -> surface.picker().get() != null);
      edt(() -> {
        var picker = surface.picker().get();
        assertEquals(10, picker.rows().size());
        assertEquals("minecraft:smooth_stone", surface.block().getText());
        assertEquals(surface.block().getText(), picker.results().getSelectedValue());
        paint(picker, "demo-block-picker-" + theme.id());
        key(picker.search(), "DOWN");
        assertEquals("minecraft:spruce_fence", picker.results().getSelectedValue());
        picker.search().setText("bricks");
        assertEquals(List.of("minecraft:stone_bricks"), picker.rows());
        key(picker.search(), "ENTER");
        assertEquals("minecraft:smooth_stone", surface.block().getText());
        assertEquals(source, surface.view().editorPanel().currentText());
      });
    } finally {
      surface.close();
    }
  }

  private static void checkRecordedCells(Surface surface, String source) {
    var view = surface.view();
    var inspector = view.elementInspector();
    var minimum = find(inspector, JTextField.class, "Box Min Y");
    assertNotNull(minimum);
    assertEquals("64", minimum.getText());
    assertFalse(minimum.isEnabled());
    key(minimum, "ENTER");
    assertNull(find(inspector, JButton.class, "addSetting"));
    assertNull(find(inspector, JButton.class, "adoptSetting"));
    assertNull(find(inspector, JButton.class, "remove-adopt--1"));
    for (var action :
        List.of(
            "inspector.addSetting",
            "inspector.adoptSetting",
            "inspector.removeSetting",
            "inspector.redraw",
            "inspector.changeHeight",
            "inspector.editWithKeys",
            "handles.right")) {
      assertNotNull(view.unavailableReason(action), action);
      MenuBars.dispatch(view, action);
    }
    assertTrue(view.unavailableReason("inspector.redraw").contains("Open a local site"));
    assertTrue(view.unavailableReason("handles.right").contains("Open a local site"));
    assertNull(InspectorTestHooks.recoveryDetails(inspector));
    checkRecordedGrip(view);
    assertEquals(source, view.editorPanel().currentText());
  }

  private static void checkRecordedGrip(WorkspaceView view) {
    var preview = view.view3dPane();
    preview.setMode(ViewMode.PLAN);
    var shapes = view.shapesForTest();
    var box = new ShapeId("box", -1, null);
    shapes.select(box, view);
    var before = shapes.currentShape().orElseThrow().value();
    layout(view);
    var canvas = preview.sliceView();
    var from = canvas.shapePixel(112, 64, -32);
    var to = canvas.shapePixel(113, 64, -32);
    assertTrue(canvas.drawingBounds().contains(from[0], from[1]));
    mouse(canvas, MouseEvent.MOUSE_PRESSED, from, MouseEvent.BUTTON1_DOWN_MASK, MouseEvent.BUTTON1);
    mouse(canvas, MouseEvent.MOUSE_DRAGGED, to, MouseEvent.BUTTON1_DOWN_MASK, MouseEvent.NOBUTTON);
    assertEquals(before, shapes.currentShape().orElseThrow().value());
    mouse(canvas, MouseEvent.MOUSE_RELEASED, to, 0, MouseEvent.BUTTON1);
    key(canvas, "RIGHT");
    assertEquals(before, shapes.currentShape().orElseThrow().value());
  }

  private static void mouse(
      JComponent canvas, int id, double[] position, int modifiers, int button) {
    canvas.dispatchEvent(
        new MouseEvent(
            canvas,
            id,
            0,
            modifiers,
            (int) Math.round(position[0]),
            (int) Math.round(position[1]),
            1,
            false,
            button));
  }

  @Test
  @EnabledIfEnvironmentVariable(named = "AE_TEST_RUNTIME", matches = ".+")
  void aLocalSiteWithoutAListOffersTheRegisteredChooserAndAcceptsManualEdits(@TempDir Path site)
      throws Exception {
    var local = localSite(site);
    var surface = open(local, Theme.DARK);
    try {
      connect(local);
      surface.inspect(BLOCKS, "first");
      edt(() -> {
        assertNull(surface.view().blockListFile());
        assertTrue(surface.block().isEditable());
        surface.choose().doClick(0);
        assertTrue(surface.notice().contains("No block list is selected"));
        assertRecovery(surface);
        assertNull(surface.picker().get());
      });
      for (var theme : Theme.values())
        edt(() -> {
          StudioTheme.switchTo(theme);
          SwingUtilities.updateComponentTreeUI(surface.view());
          var inspector = surface.view().elementInspector();
          paint(inspector, "missing-block-list-" + theme.id());
        });
      edt(() -> {
        verifyRecoveryControls(surface);
        surface.block().setEnabled(false);
        surface.choose().doClick(0);
        assertTrue(surface.notice().contains("can’t be edited right now"));
        assertFalse(surface.notice().contains("type a block ID"));
        assertEquals("Browse blocks…", surface.choose().getText());
        surface.block().setEnabled(true);
        assertTrue(surface.notice().contains("type a block ID"));
        assertEquals("Choose block…", surface.choose().getText());
        surface.block().setText(DIRT);
        key(surface.block(), "ENTER");
      });
      await(
          "manual block written",
          () -> surface.view().editorPanel().currentText().equals(firstBlock(DIRT)));
      var view = surface.view();
      await(
          "Block edit available to undo",
          () -> view.unavailableReason("edit.undo-workspace-edit") == null);
      edt(() -> view.run("edit.undo-workspace-edit"));
      await(
          "Undo restores source and Block",
          () ->
              SOURCE.equals(view.editorPanel().currentText())
                  && surface.block() != null
                  && STONE.equals(surface.block().getText()));
    } finally {
      surface.close();
    }
  }

  @Test
  @EnabledIfEnvironmentVariable(named = "AE_TEST_RUNTIME", matches = ".+")
  void sameElementFindingKeepsTheBlockDraftOnPermanentFocusLoss(@TempDir Path site)
      throws Exception {
    var surface = openBlockFindings(site);
    try {
      surface.inspect(BLOCKS, "first");
      var origin = onEdt(surface::block);
      edt(() -> surface.view().editorPanel().caret(1, 1));
      await(
          "the next finding command",
          () -> surface.view().unavailableReason("go.next-finding") == null);
      edt(() -> {
        var view = surface.view();
        var block = surface.block();
        assertTrue(block.isEditable());
        block.setText(STONE);

        var shortcut = KeyStroke.getKeyStroke("F8");
        var action = view.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).get(shortcut);
        assertNotNull(action);
        view.getActionMap()
            .get(action)
            .actionPerformed(new ActionEvent(block, 0, action.toString()));
      });
      // The Engine reports the declaration, but F8 opens the checked repair on the block literal.
      await(
          "the first finding",
          () ->
              "bay/blocks.ae:3".equals(surface.view().caretPlace())
                  && surface.view().editorPanel().caretColumn() == 11);
      edt(() -> {
        var view = surface.view();
        var finding = FindingsTestHooks.selectedLiveFinding(view.allFindings());
        assertNotNull(finding);
        assertEquals("bay/blocks.ae:1:7", finding.place());
        var block = surface.block();
        assertSame(origin, block, "The finding should leave the Block field mounted");

        var card = find(view.editorPanel(), FindingsTestHooks.CARD, null);
        assertNotNull(card);
        var blur = new FocusEvent(block, FocusEvent.FOCUS_LOST, false, card);
        for (var listener : block.getFocusListeners()) listener.focusLost(blur);
        assertNotNull(view.unavailableReason("design.cancel-save"), "Blur started a Block save");
        assertEquals(FINDING_SOURCE, view.editorPanel().currentText());
        assertEquals(STONE, block.getText());
        assertTrue(find(view.elementInspector(), Prose.class, "blockDraft").isVisible());
        key(block, "ESCAPE");
        assertEquals(UNLISTED, block.getText());
        assertFalse(find(view.elementInspector(), Prose.class, "blockDraft").isVisible());
      });
    } finally {
      surface.close();
    }
  }

  @ParameterizedTest(name = "{0}, draft present = {1}")
  @CsvSource({"NEXT, false", "NEXT, true", "PREVIOUS, false", "PREVIOUS, true"})
  @EnabledIfSystemProperty(named = "java.awt.headless", matches = "false")
  @EnabledIfEnvironmentVariable(named = "AE_TEST_RUNTIME", matches = ".+")
  void findingKeysFromFocusedBlockKeepSourceAndDraft(
      FindingDirection direction, boolean draft, @TempDir Path site) throws Exception {
    var surface = openBlockFindings(site);
    try {
      surface.inspect(BLOCKS, direction.element);
      var window = onEdt(() -> showWorkspace(surface.view()));
      verifyFindingKeys(surface, window, direction, draft);
    } finally {
      surface.close();
    }
  }

  @Test
  @EnabledIfSystemProperty(named = "java.awt.headless", matches = "false")
  void closesTheWorkspaceBeforeRemovingItsFramePeer() throws Exception {
    var window = onEdt(JFrame::new);
    var surface = open(DemoSite.open(DEMO), Theme.DARK);
    var view = surface.view();
    var reasonWhenPeerRemoved = new AtomicReference<String>();
    try {
      edt(() -> {
        window.setContentPane(view);
        view.addHierarchyListener(event -> {
          if ((event.getChangeFlags() & HierarchyEvent.DISPLAYABILITY_CHANGED) != 0
              && !view.isDisplayable()) {
            reasonWhenPeerRemoved.set(view.unavailableReason(CHOOSE));
          }
        });
        window.pack();
        assertTrue(view.isDisplayable());
        assertFalse(window.isShowing());
      });
    } finally {
      surface.close();
    }
    assertEquals("This site is closed.", reasonWhenPeerRemoved.get());
    edt(() -> assertFalse(window.isDisplayable()));
  }

  private enum FindingDirection {
    NEXT(0, 0, "first", "second"),
    PREVIOUS(1, InputEvent.SHIFT_DOWN_MASK, "second", "first");

    private final int index;
    private final int modifiers;
    private final String element;
    private final String otherElement;

    FindingDirection(int index, int modifiers, String element, String otherElement) {
      this.index = index;
      this.modifiers = modifiers;
      this.element = element;
      this.otherElement = otherElement;
    }
  }

  static JFrame showWorkspace(WorkspaceView view) {
    var window = new JFrame("Cells inspector");
    // Give Surface.close access to the frame before setup can create its peer.
    window.setContentPane(view);
    window.setJMenuBar(MenuBars.build(view));
    window.setSize(view.getSize());
    window.setLocationRelativeTo(null);
    window.setVisible(true);
    window.toFront();
    return window;
  }

  private static void verifyFindingKeys(
      Surface surface, JFrame window, FindingDirection direction, boolean draft) throws Exception {
    var findings = onEdt(() -> FindingsTestHooks.navigable(surface.view().allFindings()));
    var same = findings.get(direction.index);
    var other = findings.get(1 - direction.index);
    var expected = draft ? STONE : UNLISTED;
    await("native workspace focus", window::isFocused);
    var origin = jumpFromBlock(surface, window, direction, draft ? STONE : null);
    awaitFindingFocus(surface, same, direction.element, expected);
    edt(() -> assertSame(origin, surface.block()));

    jumpFromBlock(surface, window, direction, null);
    awaitFindingFocus(surface, other, direction.otherElement, UNLISTED);

    jumpFromBlock(surface, window, direction, null);
    awaitFindingFocus(surface, same, direction.element, expected);
  }

  private static JTextField jumpFromBlock(
      Surface surface, JFrame window, FindingDirection direction, String draft) throws Exception {
    var field =
        onEdt(() -> {
          var block = surface.block();
          assertTrue(block.isShowing() && block.isEditable());
          assertTrue(block.requestFocusInWindow());
          return block;
        });
    await("native Block focus", () -> field.isFocusOwner() && permanentFocusOwner() == field);
    edt(() -> {
      if (draft != null) field.setText(draft);
      var keyboard = KeyboardFocusManager.getCurrentKeyboardFocusManager();
      assertSame(field, surface.block());
      assertSame(window, SwingUtilities.getWindowAncestor(field));
      assertSame(window, keyboard.getActiveWindow());
      assertSame(window, keyboard.getFocusedWindow());
      assertSame(field, keyboard.getFocusOwner());
      assertSame(field, keyboard.getPermanentFocusOwner());
      for (int id : new int[] {KeyEvent.KEY_PRESSED, KeyEvent.KEY_RELEASED})
        keyboard.dispatchEvent(
            new KeyEvent(
                field,
                id,
                System.currentTimeMillis(),
                direction.modifiers,
                KeyEvent.VK_F8,
                KeyEvent.CHAR_UNDEFINED));
    });
    return field;
  }

  private static void awaitFindingFocus(
      Surface surface, Finding finding, String element, String expectedBlock) throws Exception {
    var view = surface.view();
    await(
        "source focus for the finding on " + element,
        () ->
            finding.equals(FindingsTestHooks.selectedLiveFinding(view.allFindings()))
                && permanentFocusOwner() instanceof JComponent card
                && FindingsTestHooks.CARD.isInstance(card)
                && SwingUtilities.isDescendingFrom(card, view.editorPanel())
                && card.isFocusOwner()
                && inspectorShowsBlock(surface, element, expectedBlock));
    edt(() -> {
      assertNotNull(
          view.unavailableReason("design.cancel-save"), "The shortcut started a Block save");
      assertEquals(FINDING_SOURCE, view.editorPanel().currentText());
    });
  }

  private static boolean inspectorShowsBlock(Surface surface, String element, String text) {
    var current = surface.view().elementInspector().currentMembers();
    var field = surface.block();
    return current != null
        && surface.name(element).equals(current.members().element().name())
        && field != null
        && field.isShowing()
        && field.isEditable()
        && text.equals(field.getText());
  }

  private static Component permanentFocusOwner() {
    return KeyboardFocusManager.getCurrentKeyboardFocusManager().getPermanentFocusOwner();
  }

  @Test
  @EnabledIfEnvironmentVariable(named = "AE_TEST_RUNTIME", matches = ".+")
  @EnabledIfEnvironmentVariable(named = "STUDIO_NEXT_EARTHWORKS", matches = ".+")
  void aLocalPickerRejectsChangesToItsSettingAndList(@TempDir Path site) throws Exception {
    var registry = storedRegistry(site);
    var local = localSite(site);
    registry = local.root().resolve(".ae-world/registry").resolve(registry.getFileName());
    var contents = Files.readAllBytes(registry);
    var surface = open(local, Theme.LIGHT);
    try {
      selectBlockList(local, registry);
      surface.inspect(BLOCKS, "first");
      assertEquals(registry, onEdt(surface.view()::blockListFile));

      rejectsChangedDraft(surface);
      rejectsChangedElement(surface);
      browsesReadOnlyField(surface);
      Files.delete(registry);
      edt(() -> surface.view().run(CHOOSE));
      await("missing selected list", () -> surface.notice().contains("couldn’t verify"));
      edt(() -> assertRecovery(surface));
      Files.write(registry, contents);

      edt(() -> {
        var browse = surface.choose().getAccessibleContext().getAccessibleAction();
        assertTrue(browse.doAccessibleAction(0));
        assertEquals("Reading the block list…", surface.notice());
      });
      await("local block picker", () -> surface.picker().get() != null);
      edt(() -> checkWritableBlockNames(surface.picker().get()));
      Files.writeString(registry, "{}");
      edt(() -> chooseDirt(surface.picker().get()));
      await("changed list refused", () -> surface.notice().contains("couldn’t verify"));
      edt(() -> {
        assertEquals(STONE, surface.block().getText());
        assertEquals(SOURCE, surface.view().editorPanel().currentText());
        assertRecovery(surface);
        surface.picker().set(null);
      });

      Files.write(registry, contents);
      edt(() -> {
        surface.block().setText(DIRT);
        surface.choose().doClick(0);
      });
      await("restored list picker", () -> surface.picker().get() != null);
      edt(() -> chooseDirt(surface.picker().get()));
      await(
          "picked block written when it matches the draft",
          () -> surface.view().editorPanel().currentText().equals(firstBlock(DIRT)));
    } finally {
      surface.close();
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  @EnabledIfEnvironmentVariable(named = "AE_TEST_RUNTIME", matches = ".+")
  @EnabledIfEnvironmentVariable(named = "STUDIO_NEXT_EARTHWORKS", matches = ".+")
  void choosingTheWrittenBlockReplacesOnlyTheDraftAfterVerification(
      boolean listChanged, @TempDir Path site) throws Exception {
    var registry = storedRegistry(site);
    var local = localSite(site);
    registry = local.root().resolve(".ae-world/registry").resolve(registry.getFileName());
    var surface = open(local, Theme.LIGHT);
    try {
      selectBlockList(local, registry);
      surface.inspect(BLOCKS, "first");
      var draftUndo = new UndoManager();
      edt(() -> {
        var field = surface.block();
        field.setText(DIRT);
        field.getDocument().addUndoableEditListener(draftUndo);
        surface.choose().doClick(0);
      });
      await("block picker opened over a draft", () -> surface.picker().get() != null);
      if (listChanged) Files.writeString(registry, "{}");
      edt(() -> {
        var picker = surface.picker().get();
        picker.search().setText(STONE);
        picker.results().setSelectedValue(STONE, true);
        assertEquals(STONE, picker.results().getSelectedValue());
        key(picker.search(), "ENTER");
      });
      if (listChanged)
        await("changed list refused", () -> surface.notice().contains("couldn’t verify"));
      else await("written block in the field", () -> STONE.equals(surface.block().getText()));
      edt(() -> {
        assertEquals(SOURCE, surface.view().editorPanel().currentText());
        assertNotNull(surface.view().unavailableReason("edit.undo-workspace-edit"));
        assertEquals(listChanged ? DIRT : STONE, surface.block().getText());
        assertEquals(!listChanged, draftUndo.canUndo());
        while (draftUndo.canUndo()) draftUndo.undo();
        assertEquals(DIRT, surface.block().getText());
      });
    } finally {
      surface.close();
    }
  }

  private static void selectBlockList(DemoSite local, Path registry) throws Exception {
    String digest = registry.getFileName().toString().replace(".json", "");
    connect(local).setContext(Change.KEEP, Change.select(digest)).get(12, TimeUnit.SECONDS);
  }

  private static void rejectsChangedDraft(Surface surface) throws Exception {
    edt(() -> {
      surface.choose().doClick(0);
      surface.block().setText(DIRT);
    });
    await(
        "changed setting acknowledged",
        () -> surface.notice().contains("setting or block list changed"));
    edt(() -> {
      assertNull(surface.picker().get());
      assertEquals(DIRT, surface.block().getText());
      assertEquals(SOURCE, surface.view().editorPanel().currentText());
      key(surface.block(), "ESCAPE");
      assertEquals(STONE, surface.block().getText());
    });
  }

  private static void rejectsChangedElement(Surface surface) throws Exception {
    edt(() -> {
      surface.choose().doClick(0);
      surface.view().reveal(surface.name("second"));
    });
    await(
        "second element selected",
        () ->
            surface
                    .name("second")
                    .equals(InspectorTestHooks.shownElement(surface.view().elementInspector()))
                && surface.view().unavailableReason(CHOOSE) == null);
    edt(() -> {
      assertNull(surface.picker().get());
      assertEquals(STONE, surface.block().getText());
    });
    surface.inspect(BLOCKS, "first");
  }

  private static void browsesReadOnlyField(Surface surface) throws Exception {
    edt(() -> {
      surface.block().setEditable(false);
      surface.choose().doClick(0);
    });
    await("read-only block picker", () -> surface.picker().get() != null);
    edt(() -> {
      assertTrue(surface.notice().contains("read-only"));
      assertEquals("Browse blocks…", surface.choose().getText());
      var results = surface.picker().get().results();
      var selection = results.getAccessibleContext().getAccessibleSelection();
      var selected = selection.getAccessibleSelection(0).getAccessibleContext();
      assertEquals(
          "Stone, " + STONE + ", This block setting is read-only.", selected.getAccessibleName());
      assertEquals(
          STONE + ". This block setting is read-only.", selected.getAccessibleDescription());
      chooseDirt(surface.picker().get());
      assertEquals(STONE, surface.block().getText());
      assertEquals(SOURCE, surface.view().editorPanel().currentText());
      surface.block().setEditable(true);
      surface.picker().set(null);
    });
  }

  private static void checkWritableBlockNames(QuickPicker<String> picker) {
    var results = picker.results();
    results.setSelectedValue(STONE, true);
    assertEquals(STONE, results.getSelectedValue());
    var list = results.getAccessibleContext();
    var dirt = list.getAccessibleChild(picker.rows().indexOf(DIRT)).getAccessibleContext();
    assertEquals("Dirt, " + DIRT, dirt.getAccessibleName());
    assertEquals(DIRT, dirt.getAccessibleDescription());
    var selection = list.getAccessibleSelection();
    var stone = selection.getAccessibleSelection(0).getAccessibleContext();
    assertEquals("Stone, " + STONE, stone.getAccessibleName());
    assertEquals(STONE, stone.getAccessibleDescription());

    picker.search().setText("no-matching-block");
    assertEquals(0, list.getAccessibleChildrenCount());
    assertEquals(0, selection.getAccessibleSelectionCount());
    assertTrue(picker.message().getParent().isVisible());
    assertEquals(
        "No blocks match this search.",
        picker.message().getAccessibleContext().getAccessibleName());
  }

  private static void assertRecovery(Surface surface) {
    var action = recoveryAction(surface);
    assertNotNull(action);
    assertTrue(action.isVisible());
    assertTrue(Buttons.acts(action));
    assertTrue(action.isFocusable());
    assertEquals("engine.change-block-list", action.getClientProperty("studio.actionId"));
    assertNull(surface.view().commandLine("engine.change-block-list"));
  }

  private static JButton recoveryAction(Surface surface) {
    return find(surface.view().elementInspector(), JButton.class, "engine.change-block-list");
  }

  private static void verifyRecoveryControls(Surface surface) {
    var connection = surface.view().engineConnection();
    try {
      assertTrue(hasBlockListChooser(connection));
    } finally {
      EngineTestHooks.close(connection);
    }
  }

  private static boolean hasBlockListChooser(Container parent) {
    for (var component : parent.getComponents()) {
      if (!component.isVisible()) continue;
      if (component instanceof JComboBox<?> choice
          && "Block list".equals(choice.getAccessibleContext().getAccessibleName())) return true;
      if (component instanceof Container nested && hasBlockListChooser(nested)) return true;
    }
    return false;
  }

  private static void chooseDirt(QuickPicker<String> picker) {
    picker.search().setText("dirt");
    assertEquals(List.of(DIRT), picker.rows());
    key(picker.search(), "ENTER");
  }

  static void key(JComponent control, String stroke) {
    var binding = control.getInputMap().get(KeyStroke.getKeyStroke(stroke));
    assertNotNull(binding);
    control.getActionMap().get(binding).actionPerformed(new ActionEvent(control, 0, stroke));
  }

  private static String firstBlock(String block) {
    return SOURCE.replaceFirst(STONE, block);
  }

  private static DemoSite localSite(Path root) throws Exception {
    return localSite(root, SOURCE);
  }

  private static DemoSite localSite(Path root, String source) throws Exception {
    Files.writeString(
        root.resolve("site.ae"),
        """
        site example {
          language = 1
          dimension = "minecraft:overworld"
          bounds = { min = [0, 0, 0] max = [15, 15, 15] }
        }
        """);
    Files.writeString(root.resolve("blocks.ae"), source);
    return world(root);
  }

  static DemoSite world(Path root) throws Exception {
    var executable = Path.of(System.getenv("AE_TEST_RUNTIME"), "ae");
    WorldServeFixture.convert(executable, root);
    return DemoSite.openWorld(WorldServeFixture.scope(executable, root).inspection());
  }

  private static Surface openBlockFindings(Path site) throws Exception {
    var inputs = StoredInputs.list(BLOCK_FINDING_INPUTS);
    var snapshot = CommandTestHooks.newestSnapshot(inputs).orElseThrow().digest();
    var registry = inputs.newestRegistry().orElseThrow().digest();
    for (var file :
        List.of(
            Path.of(".ae/snapshots", snapshot + ".json"),
            Path.of(".ae/registry", registry + ".json"))) {
      Files.createDirectories(site.resolve(file).getParent());
      Files.copy(BLOCK_FINDING_INPUTS.resolve(file), site.resolve(file));
    }
    var model = localSite(site, FINDING_SOURCE);
    var surface = open(model, Theme.DARK);
    try {
      connect(model)
          .setContext(Change.select(snapshot), Change.select(registry))
          .get(12, TimeUnit.SECONDS);
      await(
          "two block findings",
          () -> FindingsTestHooks.navigable(surface.view().allFindings()).size() == 2);
      return surface;
    } catch (Exception | AssertionError failure) {
      surface.close();
      throw failure;
    }
  }

  static Path storedRegistry(Path site) throws Exception {
    var fixture = Path.of(System.getenv("STUDIO_NEXT_EARTHWORKS"));
    // StoredInputs refuses to list a world, so the newest dump is found by its file time.
    Path newest;
    try (var dumps = Files.list(FixtureSite.store(fixture).resolve("registry"))) {
      newest =
          dumps.max(Comparator.comparingLong(dump -> dump.toFile().lastModified())).orElseThrow();
    }
    var copy = site.toRealPath().resolve(".ae/registry").resolve(newest.getFileName());
    Files.createDirectories(copy.getParent());
    return Files.copy(newest, copy);
  }

  /// The Earthworks fixture's registry lists only air, dirt and stone. This keeps its entry for
  /// stone, adds the given blocks under it and stores the result under its own digest, so a test
  /// site can offer blocks the fixture does not.
  static Path registryWithBlocks(Path site, String... blocks) throws Exception {
    var fixture = storedRegistry(site);
    var registry = Json.object(Json.read(fixture));
    var listed = new TreeMap<>(Json.object(registry.get("blocks")));
    for (var block : blocks) listed.put(block, listed.get("minecraft:stone"));
    registry.put("blocks", listed);
    var bytes = Json.encode(registry).getBytes(StandardCharsets.UTF_8);
    var digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    return Files.write(fixture.resolveSibling(digest + ".json"), bytes);
  }

  static LanguageServerSession connect(DemoSite site) throws Exception {
    var session = (LanguageServerSession) site.lsp();
    var engine = Path.of(System.getenv("AE_TEST_RUNTIME"), "ae");
    if (!session.connected()) new SiteScope(site).connect(session, Engine.of(engine));
    try {
      await("Engine source check", session::designCurrent);
    } catch (AssertionError failure) {
      throw new AssertionError(
          "Engine state "
              + session.state()
              + " "
              + session.notice()
              + " "
              + session.noticeDetails()
              + " "
              + session.diagnostics()
              + " "
              + session.completedDesignCheck(),
          failure);
    }
    return session;
  }

  static StudioPreferences preferences(DemoSite model) throws IOException {
    if (model.world().isEmpty()) return null;
    var preferences =
        new StudioPreferences(model.root().resolve(".studio-test/preferences.properties"));
    preferences.setSiteTrust(model.root(), true);
    preferences.setEnginePath(Path.of(System.getenv("AE_TEST_RUNTIME"), "ae"));
    return preferences;
  }

  static Surface open(DemoSite model, Theme theme) throws Exception {
    return open(model, theme, true);
  }

  static Surface open(DemoSite model, Theme theme, boolean capturePicker) throws Exception {
    var preferences = preferences(model);
    return onEdt(() -> {
      StudioTheme.install(theme);
      var previous = WorkspaceView.hostFactory;
      StudioDesk.install();
      WorkspaceView view;
      try {
        view =
            preferences == null
                ? new WorkspaceView(model)
                : WorkspaceView.of(model).preferences(preferences).build();
      } finally {
        WorkspaceView.hostFactory = previous;
      }
      view.setSize(1440, 900);
      layout(view);
      var picker = new AtomicReference<QuickPicker<String>>();
      if (capturePicker)
        ((CellEditor) view.elementInspector().cellControls())
            .pickerDisplayForTest((content, anchor) -> {
              assertTrue(SwingUtilities.isDescendingFrom(anchor, view.elementInspector()));
              picker.set(content);
              return null;
            });
      return new Surface(model, view, picker);
    });
  }

  record Surface(DemoSite model, WorkspaceView view, AtomicReference<QuickPicker<String>> picker) {
    String name(String element) {
      return model.world().map(world -> world.assembly().name() + "." + element).orElse(element);
    }

    void inspect(Path file, String element) throws Exception {
      var name = name(element);
      if (model.world().isPresent()) {
        edt(() -> view.editorPanel().open(file));
        await(
            "the design tab",
            () -> file.equals(view.editorPanel().currentFile()) && !view.editorPanel().isBusy());
      }
      edt(() -> view.dockHost().showPane("site"));
      await(name + " in the site tree", () -> selectFromTree(view, file, name));
      edt(() -> view.dockHost().showPane("inspector"));
      try {
        await(
            element + " block setting",
            () ->
                name.equals(InspectorTestHooks.shownElement(view.elementInspector()))
                    && view.unavailableReason(CHOOSE) == null);
      } catch (AssertionError failure) {
        throw new AssertionError(
            "Inspector "
                + InspectorTestHooks.shownElement(view.elementInspector())
                + ", block action "
                + view.unavailableReason(CHOOSE)
                + ", file "
                + view.editorPanel().currentFile()
                + ", members "
                + view.elementInspector().currentMembers()
                + ", diagnostics "
                + model.lsp().diagnostics(),
            failure);
      }
    }

    JTextField block() {
      return find(view.elementInspector(), JTextField.class, "field-block");
    }

    JButton choose() {
      return find(view.elementInspector(), JButton.class, CHOOSE);
    }

    String notice() {
      var message = find(view.elementInspector(), Prose.class, "blockListMessage");
      return message == null ? "" : message.getText();
    }

    void close() throws Exception {
      edt(() -> StudioDeskTest.closeWorkspace(view, SwingUtilities.getWindowAncestor(view)));
      WorkspaceFrame.closeWrites(StudioPreferences.flushPendingWrites())
          .completion()
          .get(5, TimeUnit.SECONDS);
    }
  }

  private static boolean selectFromTree(WorkspaceView view, Path file, String element) {
    var tree = find(view, JTree.class, null);
    if (tree == null) return false;
    for (int row = 0; row < tree.getRowCount(); row++) {
      var path = tree.getPathForRow(row);
      var node = (DefaultMutableTreeNode) path.getLastPathComponent();
      if (!(node.getUserObject() instanceof SiteTree.Item item) || !file.equals(item.file()))
        continue;
      if (item.declaration() == null) {
        tree.expandPath(path);
      } else if (element.equals(item.declaration().name())) {
        tree.setSelectionPath(path);
        return true;
      }
    }
    return false;
  }

  /// "Existing blocks" starts a section as "Block" does, so it is set apart from the help above it
  /// by at least the section padding, not only the gap between the rows of one setting.
  private static void assertSectionsSpacedAlike(JComponent inspector) {
    int section = StudioTheme.px("space-8");
    assertTrue(gapAbove(inspector, "Block") >= section);
    int existing = gapAbove(inspector, "Existing blocks");
    assertTrue(existing >= section, "Existing blocks is " + existing + " px below the text above");
  }

  private static int gapAbove(JComponent root, String title) {
    var heading = findText(root, title);
    assertNotNull(heading, title);
    int top = SwingUtilities.convertRectangle(heading.getParent(), heading.getBounds(), root).y;
    int above = Integer.MIN_VALUE;
    for (var text : texts(root, new ArrayList<>())) {
      if (text == heading) continue;
      var bounds = SwingUtilities.convertRectangle(text.getParent(), text.getBounds(), root);
      if (bounds.y + bounds.height <= top) above = Math.max(above, bounds.y + bounds.height);
    }
    return top - above;
  }

  private static JComponent findText(Component component, String text) {
    for (var candidate : texts(component, new ArrayList<>()))
      if (candidate instanceof JLabel label && text.equals(label.getText())) return candidate;
    return null;
  }

  private static List<JComponent> texts(Component component, List<JComponent> found) {
    if (!component.isVisible() || component.getHeight() == 0) return found;
    if (component instanceof JLabel || component instanceof JTextComponent)
      found.add((JComponent) component);
    else if (component instanceof Container parent)
      for (var child : parent.getComponents()) texts(child, found);
    return found;
  }

  static <T extends Component> T find(Component component, Class<T> type, String name) {
    if (type.isInstance(component)
        && (name == null
            || name.equals(component.getName())
            || component instanceof JComponent control
                && name.equals(control.getClientProperty("studio.actionId"))))
      return type.cast(component);
    if (component instanceof JMenu menu) return findIn(menu.getMenuComponents(), type, name);
    if (component instanceof Container parent) return findIn(parent.getComponents(), type, name);
    return null;
  }

  private static <T extends Component> T findIn(Component[] children, Class<T> type, String name) {
    for (var child : children) {
      var match = find(child, type, name);
      if (match != null) return match;
    }
    return null;
  }

  static void paint(JComponent component, String name) {
    var size = component.getSize();
    if (size.width <= 0 || size.height <= 0) size = component.getPreferredSize();
    component.setSize(size);
    layout(component);
    var shot = new BufferedImage(size.width, size.height, BufferedImage.TYPE_INT_RGB);
    var graphics = shot.createGraphics();
    try {
      graphics.setColor(StudioTheme.color("surface-panel"));
      graphics.fillRect(0, 0, size.width, size.height);
      component.printAll(graphics);
    } finally {
      graphics.dispose();
    }
    try {
      var folder = Files.createDirectories(Path.of("app/build/screenshots/workspace"));
      ImageIO.write(shot, "png", folder.resolve(name + ".png").toFile());
    } catch (IOException failure) {
      throw new AssertionError(failure);
    }
  }

  static void layout(Container parent) {
    parent.doLayout();
    for (var child : parent.getComponents())
      if (child.isVisible() && child instanceof Container panel) layout(panel);
  }

  static void await(String state, BooleanSupplier ready) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
    while (System.nanoTime() < deadline) {
      if (onEdt(ready::getAsBoolean)) return;
      Thread.sleep(20);
    }
    assertTrue(onEdt(ready::getAsBoolean), "Timed out waiting for " + state);
  }

  static void edt(Runnable task) throws Exception {
    SwingUtilities.invokeAndWait(task);
  }

  static <T> T onEdt(Callable<T> task) throws Exception {
    var result = new FutureTask<>(task);
    SwingUtilities.invokeAndWait(result);
    return result.get();
  }
}
