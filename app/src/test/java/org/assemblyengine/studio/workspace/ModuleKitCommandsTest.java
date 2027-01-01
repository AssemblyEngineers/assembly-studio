package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.event.ActionEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.AbstractButton;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.LinkSite;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.actions.CommandPaletteTest;
import org.assemblyengine.studio.actions.StudioAction;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.extensions.ModuleContext;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.Prose;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// A module that opens the selected structure's kit and adds a section to it, from its toolbar
/// button, the palette and the keyboard, in the window and against the engine Studio is pinned to.
class ModuleKitCommandsTest {
  private static final String MODULE = "fixture.kits";
  private static final String LIBRARY_KIT = "fixture.test:kits/plain.aekit";
  private static final String YARD =
      """
      kit yard {
        version = 1
        roles = { stone = "minecraft:stone" }
        legend = { s = stone }
      }

      section low {
        bay = 1
        at = [0, 0]
        rows = [ "sss" ]
      }
      """;

  @TempDir Path temporary;

  private final StandIns standIns = new StandIns();
  private final AtomicReference<DialogScaffold> dialog = new AtomicReference<>();
  private Path site;
  private ExtensionUiFixture.Open open;
  private WorkspaceView view;
  private ModuleContext module;

  @BeforeEach
  void openSite() throws Exception {
    var ae = LinkSite.runtime().resolve("ae");
    assumeTrue(Files.isExecutable(ae), "pinned runtime absent at " + ae);
    site = ExtensionUiFixture.copySite(temporary.resolve("site"));
    write("data/kits/yard.aekit", YARD);
    write("data/kits/other.aekit", YARD.replace("kit yard", "kit other"));
    write("data/kits/broken.aekit", YARD.replace("s = stone", "s = stone q = rim"));
    write("data/a/b/c/d/e/f/g/deep.aekit", YARD);
    write("data/tables/rows.csv", "a\n");
    write("data/kits/huge.aekit", "#".repeat(1024 * 1024 + 1));
    write(
        "deck.ae",
        """
        test_deck yard_deck {
          kit = "kits/yard.aekit"
        }

        test_deck plain_deck {}
        """);
    var state = temporary.resolve("state");
    standIns.fileDialog.set((title, shown) -> dialog.set(shown));
    open = ExtensionUiFixture.openWorld(site, state, Theme.DARK, ae, standIns);
    view = open.view();
    module = edt(() -> register(ExtensionUiFixture.extra(open, MODULE)));
    var server = open.site().lsp();
    org.assemblyengine.studio.lsp.EngineWaits.await(
        server,
        () -> server.elements().stream().anyMatch(e -> e.name().equals("bay.plain_deck")),
        java.time.Duration.ofSeconds(30),
        () -> "the decks: " + server.diagnostics());
  }

  @AfterEach
  void close() throws Exception {
    if (view != null) SwingUtilities.invokeAndWait(view::dispose);
  }

  // Plant: a module that can't read the default, or a command that acts on the kit on screen.
  @Test
  void theSelectedStructuresKitOpensAndTakesASectionFromEveryPath() throws Exception {
    select("yard_deck", "kits/yard.aekit");

    press("open");
    awaitKit("yard.aekit");
    openOther();
    press("section");
    addSection("north");
    assertTrue(text("bay/data/kits/yard.aekit").contains("section north"));
    assertEquals(YARD, Files.readString(site.resolve("bay/data/kits/yard.aekit")), "not saved yet");

    openOther();
    palette("section");
    addSection("east");
    openOther();
    palette("open");
    awaitTarget("yard.aekit");

    openOther();
    type("section");
    addSection("south");
    openOther();
    type("open");
    awaitTarget("yard.aekit");

    // The unsaved text is the kit's only copy, in one tab.
    var text = text("bay/data/kits/yard.aekit");
    for (var name : List.of("north", "east", "south"))
      assertTrue(text.contains("section " + name), name);
    assertEquals(1, tabs("bay/data/kits/yard.aekit"));
    assertEquals(YARD, Files.readString(site.resolve("bay/data/kits/yard.aekit")));
    assertEquals(
        YARD.replace("kit yard", "kit other"), text("bay/data/kits/other.aekit"), "left alone");
  }

  @Test
  void cancellingTheSectionLeavesTheKitOpenAndUnchanged() throws Exception {
    openOther();
    ask("kit.new-section", "kits/yard.aekit");
    awaitState(() -> dialog.get() != null, "the section dialog", 30);
    edt(() -> {
      assertTrue(dialog.get().headingText().contains("yard.aekit"), dialog.get().headingText());
      dialog.get().closeButton().doClick(0);
      return null;
    });
    awaitTarget("yard.aekit");
    assertEquals(YARD, text("bay/data/kits/yard.aekit"));
    assertEquals(2, edt(() -> view.kitPanes().editors().size()));
  }

  @Test
  void aLibraryKitOpensForReadingSaysWhyAndOffersACopy() throws Exception {
    // The design leaves the member out, so the module gets the component's default.
    select("plain_deck", LIBRARY_KIT);
    var locked = "This kit is in the locked library fixture.test, so Studio opens it read-only.";

    edt(() -> {
      assertEquals(Optional.of(locked), unavailable("kit.new-section", LIBRARY_KIT));
      assertEquals(Optional.empty(), unavailable("kit.open", LIBRARY_KIT));
      return null;
    });
    press("open");
    awaitState(() -> view.kitPanes().editors().size() == 1, "the library's grid", 30);
    ask("kit.new-section", LIBRARY_KIT);
    awaitStatus(locked);
    assertEquals(null, dialog.get());

    var copy =
        edt(() -> {
          var editor = view.kitPanes().editors().getFirst();
          assertEquals(locked, ((Prose) named(editor, "kitReadOnly")).getText());
          var link = (AbstractButton) named(editor, "kitCopy");
          assertTrue(link.isFocusable());
          link.doClick(0);
          return link;
        });
    assertNotNull(copy);
    awaitState(() -> dialog.get() != null, "New kit", 30);
    edt(() -> {
      var from = (JComboBox<?>) named(dialog.get(), "kitCopyFrom");
      assertEquals(LIBRARY_KIT, from.getSelectedItem());
      ((JTextField) named(dialog.get(), "kitName")).setText("mine");
      dialog.get().primaryButton().doClick(0);
      return null;
    });
    awaitState(() -> Files.exists(site.resolve("bay/data/kits/mine.aekit")), "the copy", 30);
    awaitTarget("mine.aekit");
  }

  @Test
  void aKitStudiosChooserWouldNotOpenIsRefusedWithASentence() throws Exception {
    write("bay/.cache/hidden.aekit", YARD);
    write("bay/data/.old/kept.aekit", YARD.replace("kit yard", "kit kept"));
    var outside = Files.writeString(temporary.resolve("outside.aekit"), YARD);
    Files.createSymbolicLink(site.resolve("bay/data/kits/away.aekit"), outside);
    // Seen without searching the site, so the module has the sentence as its own reason too.
    var known =
        Map.of(
            "tables/rows.csv", "tables/rows.csv isn’t a kit. Kits are .aekit files.",
            "kits/nowhere.aekit", "There’s no kit kits/nowhere.aekit in this site.",
            "nolib:kits/a.aekit", "There’s no kit nolib:kits/a.aekit in this site.");
    for (var refusal : known.entrySet()) {
      edt(() -> {
        assertEquals(Optional.of(refusal.getValue()), unavailable("kit.open", refusal.getKey()));
        return null;
      });
      assertRefused(refusal.getKey(), refusal.getValue());
    }
    // There is a file at each of these, and only the command finds that Studio doesn't open it.
    var searched =
        Map.of(
            "../../../outside.aekit", "There’s no kit ../../../outside.aekit in this site.",
            "../.cache/hidden.aekit", "There’s no kit ../.cache/hidden.aekit in this site.",
            "a/b/c/d/e/f/g/deep.aekit", "There’s no kit a/b/c/d/e/f/g/deep.aekit in this site.",
            "kits/huge.aekit", "Studio couldn’t read bay/data/kits/huge.aekit.");
    var data = site.resolve("bay/data");
    assertTrue(Files.isSameFile(outside, data.resolve("../../../outside.aekit")));
    for (var refusal : searched.entrySet()) {
      var file = data.resolve(refusal.getKey()).normalize();
      assertTrue(Files.isRegularFile(file), file.toString());
      assertRefused(refusal.getKey(), refusal.getValue());
    }
    // An absolute path is no name a design writes.
    var absolute = temporary.resolve("outside.aekit").toString();
    ask("kit.open", absolute);
    awaitStatus("There’s no kit " + absolute + " in this site.");

    // A world excludes linked and hidden paths from the kit chooser.
    assertRefused("kits/away.aekit", "There’s no kit kits/away.aekit in this site.");
    assertRefused(".old/kept.aekit", "There’s no kit .old/kept.aekit in this site.");
    assertEquals(List.of(), panes());

    // A file that reads with findings opens to them, and takes no section.
    ask("kit.new-section", "kits/broken.aekit");
    awaitState(() -> status().contains("finding"), "the finding’s refusal", 30);
    assertEquals(null, dialog.get());
    // Now that it is open, the module hears what the kit's own New section says.
    edt(() -> {
      assertEquals(
          Optional.of("Fix the kit’s findings first."),
          unavailable("kit.new-section", "kits/broken.aekit"));
      return null;
    });
  }

  @Test
  void aModuleThatClosesBeforeTheRunRunsNothing() throws Exception {
    edt(() -> {
      view.status("");
      module.runHostAction("kit.open", "kits/yard.aekit");
      module.runHostAction("kit.new-section", "kits/other.aekit");
      module.runHostAction("kit.open", "kits/nowhere.aekit");
      module.close();
      return null;
    });
    // Longer than any of the three would take to say or show something.
    openFromStudio("bay/data/kits/broken.aekit");
    assertEquals(List.of("Kit broken.aekit"), panes());
    assertEquals(null, dialog.get());
    assertTrue(!status().contains("nowhere"), status());
  }

  /// The module's two commands, on the kit of the selected structure.
  private ModuleContext register(ModuleContext context) {
    for (var command :
        List.of(
            new String[] {"open", "kit.open", "primary alt shift F7"},
            new String[] {"section", "kit.new-section", "primary alt shift F8"})) {
      context.action(
          new Contributions.Action(
              command[0],
              "Structure kit: " + command[0],
              "Acts on the selected structure’s kit",
              Optional.of("inspect"),
              Optional.of(command[2]),
              () ->
                  kit(context)
                      .map(kit -> context.hostActionUnavailableReason(command[1], kit))
                      .orElse(Optional.of("Select a structure with a kit.")),
              () -> context.runHostAction(command[1], kit(context).orElseThrow())));
    }
    context.toolbar(
        new Contributions.ToolbarGroup("kits", "Structure kit", List.of("open", "section")));
    // The structure's kit arrives after the selection, and again after each check of the design.
    context.selection().listen(selected -> context.refreshActionAvailability());
    return context;
  }

  private static Optional<String> kit(ModuleContext context) {
    var selection = context.selection();
    var elements = selection.current().elements();
    return elements.size() == 1
        ? selection.dataFile(elements.getFirst().id(), "kit")
        : Optional.empty();
  }

  private void select(String element, String kit) throws Exception {
    WorkspaceTestSupport.awaitLoaded(view);
    SwingUtilities.invokeAndWait(() -> view.reveal("bay." + element));
    awaitState(() -> kit(module).equals(Optional.of(kit)), "the kit of " + element, 60);
  }

  private static String action(String local) {
    return ExtensionPresentation.actionId(MODULE, local);
  }

  private Optional<String> unavailable(String command, String kit) {
    return module.hostActionUnavailableReason(command, kit);
  }

  private void assertRefused(String kit, String sentence) throws Exception {
    edt(() -> {
      view.status("");
      return null;
    });
    ask("kit.open", kit);
    awaitStatus(sentence);
    assertEquals(List.of(), edt(this::panes), kit);
  }

  private void ask(String command, String kit) throws Exception {
    edt(() -> {
      module.runHostAction(command, kit);
      return null;
    });
  }

  private AbstractButton button(String local) {
    return (AbstractButton) named(view.view3dPane(), "extension-action-" + action(local));
  }

  /// Whether the module has the structure's kit and its toolbar button can run the command. The
  /// button follows the kit a turn later.
  private boolean ready(String local) {
    var button = button(local);
    return kit(module).isPresent() && button != null && Buttons.acts((JButton) button);
  }

  /// Presses the module's toolbar button.
  private void press(String local) throws Exception {
    awaitState(
        () -> {
          if (!ready(local)) return false;
          button(local).doClick(0);
          return true;
        },
        "the button of " + local,
        30);
  }

  /// Chooses the module's command in the palette.
  private void palette(String local) throws Exception {
    awaitState(
        () -> {
          if (!ready(local)) return false;
          CommandPaletteTest.choose(view, action(local));
          return true;
        },
        "the palette entry of " + local,
        30);
  }

  /// Types the module's shortcut in the window.
  private void type(String local) throws Exception {
    awaitState(
        () -> {
          var id = action(local);
          if (!ready(local)) return false;
          KeyStroke key = keys(view.siteActions().find(id).orElseThrow());
          var bound = view.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).get(key);
          assertEquals(id, bound);
          view.getActionMap().get(bound).actionPerformed(new ActionEvent(view, 0, id));
          return true;
        },
        "the shortcut of " + local,
        30);
  }

  private static KeyStroke keys(StudioAction action) {
    var key = action.keyStroke();
    assertNotNull(key, action.id());
    return key;
  }

  private void addSection(String name) throws Exception {
    awaitState(() -> dialog.get() != null, "the section dialog", 30);
    edt(() -> {
      var asked = dialog.getAndSet(null);
      assertTrue(asked.headingText().contains("yard.aekit"), asked.headingText());
      ((JTextField) named(asked, "kitName")).setText(name);
      assertTrue(asked.primaryButton().isEnabled());
      asked.primaryButton().doClick(0);
      return null;
    });
    awaitState(() -> read("bay/data/kits/yard.aekit").contains("section " + name), name, 30);
  }

  private void openOther() throws Exception {
    openFromStudio("bay/data/kits/other.aekit");
  }

  private void openFromStudio(String file) throws Exception {
    edt(() -> view.kitPanes() == null ? null : view.kitPanes().openKit(Path.of(file), true));
    awaitKit(Path.of(file).getFileName().toString());
  }

  private void awaitKit(String name) throws Exception {
    awaitState(() -> panes().contains("Kit " + name), "the pane of " + name, 30);
    awaitTarget(name);
  }

  private void awaitTarget(String name) throws Exception {
    awaitState(
        () ->
            view.kitPanes()
                .target()
                .filter(target -> target.file().getFileName().toString().equals(name))
                .filter(target -> target.text().reading() != null)
                .isPresent(),
        name + " as the kit on screen",
        30);
  }

  private List<String> panes() {
    return view.extensionPanes().panes().stream()
        .map(pane -> pane.title().replace(" · 1 element", ""))
        .filter(title -> title.startsWith("Kit "))
        .sorted()
        .toList();
  }

  private String status() {
    return ((JLabel) named(view, "statusMessage")).getText();
  }

  private void awaitStatus(String message) throws Exception {
    awaitState(() -> status().equals(message), message, 30);
  }

  private String text(String file) throws Exception {
    return edt(() -> read(file));
  }

  /// The kit's text as its tab holds it, or the file's where there is none.
  private String read(String file) {
    return view.editorPanel().openTabs().stream()
        .filter(tab -> tab.editor.file().equals(Path.of(file)))
        .map(tab -> tab.editor.area().getText())
        .findFirst()
        .orElse("");
  }

  private long tabs(String file) throws Exception {
    return edt(() ->
        view.editorPanel().openTabs().stream()
            .filter(tab -> tab.editor.file().equals(Path.of(file)))
            .count());
  }

  private void write(String file, String text) throws IOException {
    var path = site.resolve(file);
    Files.createDirectories(path.getParent());
    Files.writeString(path, text);
  }
}
