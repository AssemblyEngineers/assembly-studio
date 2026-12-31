package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.CellEditorWorkspaceTest.await;
import static org.assemblyengine.studio.workspace.CellEditorWorkspaceTest.connect;
import static org.assemblyengine.studio.workspace.CellEditorWorkspaceTest.edt;
import static org.assemblyengine.studio.workspace.CellEditorWorkspaceTest.find;
import static org.assemblyengine.studio.workspace.CellEditorWorkspaceTest.onEdt;
import static org.assemblyengine.studio.workspace.CellEditorWorkspaceTest.open;
import static org.assemblyengine.studio.workspace.CellEditorWorkspaceTest.paint;
import static org.assemblyengine.studio.workspace.CellEditorWorkspaceTest.showWorkspace;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import javax.swing.JComboBox;
import javax.swing.JTextField;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageContext.Change;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.command.StoredInputs;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// A door's properties, offered from the selected block list and written by the engine.
@EnabledIfEnvironmentVariable(named = "AE_TEST_RUNTIME", matches = ".+")
class BlockPropertiesWorkspaceTest {
  private static final Path INPUTS =
      Path.of("app/src/test/resources/contracts/plan-directory/one-box");
  private static final Path DESIGN = Path.of("bay/door.ae");
  private static final String SITE =
      """
      site example {
        language = 1
        dimension = "minecraft:overworld"
        bounds = { min = [0, 0, 0] max = [15, 15, 15] }
      }
      """;
  private static final String SOURCE =
      """
      cells door {
        box = { min = [1, 1, 1] max = [1, 2, 1] }
        block = "minecraft:oak_door"
        properties = { facing = north hinge = left open = false }
      }
      """;
  private static final String DOOR =
      """
      {"mod":"minecraft","states":{
        "default":{"facing":"north","half":"lower","hinge":"left","open":"false","powered":"false"},
        "properties":{
          "facing":["north","south","west","east"],
          "half":["upper","lower"],
          "hinge":["left","right"],
          "open":["true","false"],
          "powered":["true","false"]}},
      "traits":{"block_entity":false}}
      """;

  @ParameterizedTest
  @EnumSource(Theme.class)
  void choosingAValueWritesOnlyThatProperty(Theme theme, @TempDir Path site) throws Exception {
    Files.writeString(site.resolve("site.ae"), SITE);
    Files.writeString(site.resolve("door.ae"), SOURCE);
    var list = blockListWithADoor(site);
    var model = CellEditorWorkspaceTest.world(site);
    var surface = open(model, theme);
    try {
      connect(model).setContext(Change.KEEP, Change.select(list)).get(12, TimeUnit.SECONDS);
      surface.inspect(DESIGN, "door");
      await("a row for each property", () -> menu(surface, "facing") != null);
      edt(() -> {
        var inspector = surface.view().elementInspector();
        assertNull(find(inspector, JTextField.class, "field-properties"));
        assertEquals("Not set (Lower)", shown(surface, "half"));
        paint(inspector, "block-properties-" + theme.id());
        menu(surface, "facing").setSelectedIndex(4);
      });
      awaitSource(surface, SOURCE.replace("facing = north", "facing = east"));
      await("the edited design checked", () -> current(surface));
      edt(() -> assertEquals("East", shown(surface, "facing")));
      await(
          "the refreshed hinge menu",
          () -> menu(surface, "hinge") != null && menu(surface, "hinge").isEnabled());
      edt(() -> menu(surface, "hinge").setSelectedIndex(0));
      awaitSource(
          surface, SOURCE.replace("facing = north", "facing = east").replace(" hinge = left", ""));
    } finally {
      surface.close();
    }
  }

  private static void awaitSource(CellEditorWorkspaceTest.Surface surface, String expected)
      throws Exception {
    try {
      await(
          "the printed design",
          () -> expected.equals(spaced(surface.view().editorPanel().currentText())));
    } catch (AssertionError waiting) {
      throw new AssertionError(surface.view().editorPanel().currentText(), waiting);
    }
  }

  /// Setting several properties by keyboard needs focus to stay on the menu through each save,
  /// which builds the rows again. Hinge is not the first row, which is where a lost focus could
  /// land.
  @Test
  @EnabledIfSystemProperty(named = "java.awt.headless", matches = "false")
  void focusStaysOnTheMenuThatWasChanged(@TempDir Path site) throws Exception {
    Files.writeString(site.resolve("site.ae"), SITE);
    Files.writeString(site.resolve("door.ae"), SOURCE);
    var list = blockListWithADoor(site);
    var model = CellEditorWorkspaceTest.world(site);
    var surface = open(model, Theme.DARK);
    try {
      connect(model).setContext(Change.KEEP, Change.select(list)).get(12, TimeUnit.SECONDS);
      surface.inspect(DESIGN, "door");
      await("a row for each property", () -> menu(surface, "hinge") != null);
      var window = onEdt(() -> showWorkspace(surface.view()));
      await("workspace focus", window::isFocused);
      var before =
          onEdt(() -> {
            var hinge = menu(surface, "hinge");
            hinge.requestFocusInWindow();
            return hinge;
          });
      await("focus on Hinge", before::isFocusOwner);
      edt(() -> before.setSelectedIndex(2));
      awaitSource(surface, SOURCE.replace("hinge = left", "hinge = right"));
      await("the edited design checked", () -> current(surface));
      await(
          "focus on the rebuilt Hinge menu",
          () -> menu(surface, "hinge") != before && menu(surface, "hinge").isFocusOwner());
    } finally {
      surface.close();
    }
  }

  // The engine can leave two spaces where it removed an entry.
  private static String spaced(String design) {
    return design.replaceAll("(?<=\\S) +", " ");
  }

  private static boolean current(CellEditorWorkspaceTest.Surface surface) {
    var selected = surface.view().elementInspector().currentMembers();
    var engine = surface.model().lsp();
    return engine.designCurrent()
        && selected != null
        && selected.members().retained().versions().equals(engine.fileVersions());
  }

  private static JComboBox<?> menu(CellEditorWorkspaceTest.Surface surface, String property) {
    return find(surface.view().elementInspector(), JComboBox.class, "field-properties-" + property);
  }

  private static String shown(CellEditorWorkspaceTest.Surface surface, String property) {
    var menu = menu(surface, property);
    return menu == null ? null : String.valueOf(menu.getSelectedItem());
  }

  private static String blockListWithADoor(Path site) throws Exception {
    var entry = StoredInputs.list(INPUTS).newestRegistry().orElseThrow();
    var stored = Path.of(".ae/registry");
    var list = Json.object(Json.read(INPUTS.resolve(stored).resolve(entry.digest() + ".json")));
    var blocks = new TreeMap<>(Json.object(list.get("blocks")));
    blocks.put("minecraft:oak_door", Json.parse(DOOR));
    list.put("blocks", blocks);
    var bytes = Json.encode(list).getBytes(StandardCharsets.UTF_8);
    var digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    Files.createDirectories(site.resolve(stored));
    Files.write(site.resolve(stored).resolve(digest + ".json"), bytes);
    return digest;
  }
}
