package org.assemblyengine.studio.workspace.inspector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import javax.swing.AbstractButton;
import javax.swing.JLabel;
import javax.swing.JTabbedPane;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServer.Element;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.schematic.SchematicView;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.kit.SegmentedChoice;
import org.assemblyengine.studio.workspace.ExtensionUiFixture;
import org.assemblyengine.studio.workspace.site.ElementSelection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Edits made while Studio is still checking the design. They wait for the check, and are refused
/// only when the setting they were made on no longer holds what the person saw.
class InspectorWaitingEditTest {
  private static final String PATH = "site.ae";

  @Test
  void aTypedValueWaitsForTheCheckAndIsThenWritten(@TempDir Path site) throws Exception {
    var fixture = open(site);
    try {
      edt(() -> {
        fixture.startCheck();
        fixture.type("rise", "3");
        assertTrue(fixture.prints.isEmpty());
        assertTrue(fixture.shows("Saving…"), "a waiting edit shows as pending");
        assertTrue(fixture.inspector.editWaiting(), "the window knows not to close over it");
      });
      finishCheck(fixture);
      edt(() -> assertEquals(1, fixture.prints.size()));
      answerAndWrite(fixture, "3");
      assertEquals("3\n", Files.readString(site.resolve(PATH)));
      edt(() -> assertTrue(fixture.withdrawn.isEmpty()));
    } finally {
      fixture.close();
    }
  }

  @Test
  void aTypedValueIsRefusedWhenTheSettingChangedAndStaysInTheField(@TempDir Path site)
      throws Exception {
    var fixture = open(site);
    try {
      saveChoice(fixture);
      edt(() -> {
        fixture.startCheck();
        fixture.type("rise", "3");
        fixture.rise = 2;
      });
      finishCheck(fixture);
      edt(() -> {
        assertEquals(1, fixture.prints.size(), "only the edit saved before is printed");
        assertNull(fixture.write);
        assertEquals("3", fixture.field("rise").getText());
        assertTrue(fixture.shows("because the design changed."));
        assertEquals(fixture.announced, fixture.withdrawn, "the older message is taken down");
      });
    } finally {
      fixture.close();
    }
  }

  @Test
  void aChoiceWaitsForTheCheckAndIsThenWritten(@TempDir Path site) throws Exception {
    var fixture = open(site);
    try {
      edt(() -> {
        fixture.startCheck();
        fixture.choose("truss");
        assertTrue(fixture.prints.isEmpty());
        assertEquals("truss", fixture.choice().value());
      });
      finishCheck(fixture);
      edt(() -> {
        assertEquals(1, fixture.prints.size());
        assertEquals("truss", fixture.choice().value());
      });
      answerAndWrite(fixture, "truss");
      assertEquals("truss\n", Files.readString(site.resolve(PATH)));
    } finally {
      fixture.close();
    }
  }

  @Test
  void aRefusedChoiceShowsTheDesignValueAgain(@TempDir Path site) throws Exception {
    var fixture = open(site);
    try {
      saveChoice(fixture);
      edt(() -> {
        fixture.startCheck();
        fixture.choose("piers");
        fixture.type = "arch";
      });
      finishCheck(fixture);
      edt(() -> {
        assertEquals(1, fixture.prints.size(), "only the edit saved before is printed");
        assertEquals("arch", fixture.choice().value());
        assertTrue(fixture.shows("because the design changed."));
        assertEquals(fixture.announced, fixture.withdrawn);
      });
    } finally {
      fixture.close();
    }
  }

  @Test
  void aNewerValueReplacesTheOneStillWaiting(@TempDir Path site) throws Exception {
    var fixture = open(site);
    try {
      edt(() -> {
        fixture.startCheck();
        fixture.type("block", "minecraft:dirt");
        fixture.type("block", "minecraft:sand");
      });
      finishCheck(fixture);
      // The print for the first value was already asked for. Its reply is dropped unwritten.
      edt(() -> fixture.answer("minecraft:dirt"));
      settle();
      edt(() -> {
        assertNull(fixture.write);
        assertEquals(2, fixture.prints.size(), fixture::told);
        assertEquals("minecraft:sand", String.valueOf(value(fixture.prints.getLast())));
        assertFalse(fixture.shows("wasn’t updated"), fixture::told);
      });
      answerAndWrite(fixture, "minecraft:sand");
      assertEquals("minecraft:sand\n", Files.readString(site.resolve(PATH)));
      edt(() -> assertTrue(fixture.withdrawn.isEmpty()));
    } finally {
      fixture.close();
    }
  }

  @Test
  void editsOfTwoSettingsAreBothWrittenInOrder(@TempDir Path site) throws Exception {
    var fixture = open(site);
    try {
      edt(() -> {
        fixture.startCheck();
        fixture.type("rise", "3");
        fixture.choose("truss");
      });
      finishCheck(fixture);
      edt(() -> {
        assertEquals(1, fixture.prints.size());
        assertEquals("rise", fixture.prints.getFirst().get("member"));
      });
      answerAndWrite(fixture, "3");
      edt(() -> {
        fixture.rise = 3;
        fixture.publish();
      });
      settle();
      edt(() -> {
        assertEquals(2, fixture.prints.size());
        assertEquals("type", fixture.prints.get(1).get("member"));
        assertTrue(fixture.withdrawn.isEmpty());
      });
    } finally {
      fixture.close();
    }
  }

  @Test
  void aWaitingEditStaysWithTheElementItWasMadeOn(@TempDir Path site) throws Exception {
    var fixture = open(site);
    try {
      edt(() -> {
        fixture.startCheck();
        fixture.type("rise", "3");
        fixture.selection.select("ramp");
      });
      finishCheck(fixture);
      edt(() -> {
        assertEquals(1, fixture.prints.size());
        assertEquals(
            Map.of("path", PATH, "start", position(0)), fixture.prints.getFirst().get("target"));
      });
      answerAndWrite(fixture, "3");
      assertEquals("3\n", Files.readString(site.resolve(PATH)));
    } finally {
      fixture.close();
    }
  }

  @Test
  void aWaitingEditOfARemovedElementIsRefusedAloud(@TempDir Path site) throws Exception {
    var fixture = open(site);
    try {
      edt(() -> {
        fixture.startCheck();
        fixture.type("rise", "3");
        fixture.elements = List.of(element("ramp", 2));
      });
      finishCheck(fixture);
      edt(() -> {
        assertTrue(fixture.prints.isEmpty());
        assertTrue(
            fixture.announced.getLast().contains("removed or renamed"),
            fixture.announced::toString);
      });
    } finally {
      fixture.close();
    }
  }

  @Test
  void aWaitingEditSaysWhenTheEngineRestarted(@TempDir Path site) throws Exception {
    var fixture = open(site);
    try {
      edt(() -> {
        fixture.startCheck();
        fixture.type("rise", "3");
        fixture.connection++;
      });
      finishCheck(fixture);
      edt(() -> {
        assertTrue(fixture.prints.isEmpty());
        assertEquals(
            "deck: Rise wasn’t updated because the engine restarted.", fixture.announced.getLast());
      });
    } finally {
      fixture.close();
    }
  }

  @Test
  void aWaitingEditSaysWhenTheCheckFailed(@TempDir Path site) throws Exception {
    var fixture = open(site);
    try {
      edt(() -> {
        fixture.startCheck();
        fixture.type("rise", "3");
        fixture.failed = true;
        // The text moved on, so only a finished check could say what it holds now.
        fixture.versions = Map.of(PATH, 2);
      });
      finishCheck(fixture);
      edt(() -> {
        assertTrue(fixture.prints.isEmpty());
        assertEquals("3", fixture.field("rise").getText(), fixture::told);
        assertTrue(fixture.shows("Studio couldn’t check the design."), fixture::told);
      });
    } finally {
      fixture.close();
    }
  }

  @Test
  void aChoiceRefusedWithoutANewReadingStillShowsTheDesignValue(@TempDir Path site)
      throws Exception {
    var fixture = open(site);
    try {
      edt(() -> {
        fixture.startCheck();
        fixture.choose("truss");
        fixture.failed = true;
        fixture.versions = Map.of(PATH, 2);
      });
      finishCheck(fixture);
      edt(() -> {
        assertTrue(fixture.prints.isEmpty());
        assertEquals("piers", fixture.choice().value(), fixture::told);
      });
    } finally {
      fixture.close();
    }
  }

  @Test
  void aSiteSettingWaitsForTheCheckAndIsThenWritten(@TempDir Path site) throws Exception {
    var fixture = openSiteSettings(site);
    try {
      edt(() -> {
        fixture.startCheck();
        fixture.type("interval", "6");
        assertTrue(fixture.prints.isEmpty());
      });
      finishCheck(fixture);
      edt(() -> assertEquals(1, fixture.prints.size()));
      answerAndWrite(fixture, "6");
      assertEquals("6\n", Files.readString(site.resolve(PATH)));
    } finally {
      fixture.close();
    }
  }

  @Test
  void aSiteSettingThatChangedIsRefusedAndStaysInTheField(@TempDir Path site) throws Exception {
    var fixture = openSiteSettings(site);
    try {
      edt(() -> {
        fixture.startCheck();
        fixture.type("interval", "6");
        fixture.interval = 9;
      });
      finishCheck(fixture);
      edt(() -> {
        assertTrue(fixture.prints.isEmpty());
        assertEquals("6", fixture.field("interval").getText());
        assertTrue(fixture.shows("because the design changed."), fixture::told);
      });
    } finally {
      fixture.close();
    }
  }

  @Test
  void anEditPrintedJustBeforeAnotherCheckIsPrintedAgainAfterIt(@TempDir Path site)
      throws Exception {
    var fixture = open(site);
    try {
      edt(() -> {
        fixture.startCheck();
        fixture.type("rise", "3");
      });
      finishCheck(fixture);
      edt(() -> {
        fixture.startCheck();
        fixture.answer("3");
      });
      settle();
      edt(() -> assertNull(fixture.write, "a print of the earlier design is not written"));
      finishCheck(fixture);
      edt(() -> assertEquals(2, fixture.prints.size()));
      answerAndWrite(fixture, "3");
      assertEquals("3\n", Files.readString(site.resolve(PATH)));
    } finally {
      fixture.close();
    }
  }

  @Test
  void anotherRowIsRefusedAloudWhileTheFirstWaitsForTheCheck(@TempDir Path site) throws Exception {
    var fixture = openList(site);
    try {
      edt(() -> {
        fixture.startCheck();
        fixture.type("extras-0-block", "minecraft:sand");
        fixture.type("extras-1-block", "minecraft:gravel");
        assertTrue(fixture.shows("Extras wasn’t updated because another edit is still saving."));
        assertEquals("minecraft:gravel", fixture.field("extras-1-block").getText());
      });
      finishCheck(fixture);
      edt(() -> {
        assertEquals(1, fixture.prints.size(), fixture::told);
        assertEquals(rows("minecraft:sand", "minecraft:dirt"), value(fixture.prints.getFirst()));
      });
      answerAndWrite(fixture, "sand");
      assertEquals("sand\n", Files.readString(site.resolve(PATH)));
    } finally {
      fixture.close();
    }
  }

  @Test
  void anotherRowIsRefusedAloudWhileTheFirstIsPrintedAndWritten(@TempDir Path site)
      throws Exception {
    var fixture = openList(site);
    try {
      edt(() -> {
        fixture.type("extras-0-block", "minecraft:sand");
        fixture.type("extras-1-block", "minecraft:gravel");
        assertTrue(fixture.shows("Extras wasn’t updated because another edit is still saving."));
      });
      edt(() -> fixture.answer("sand"));
      settle();
      edt(() -> {
        assertNotNull(fixture.write, fixture::told);
        fixture.type("extras-1-block", "minecraft:clay");
        assertTrue(fixture.shows("Extras wasn’t updated because another edit is still saving."));
        fixture.write();
      });
      settle();
      edt(() -> {
        assertEquals(1, fixture.prints.size(), fixture::told);
        assertEquals(rows("minecraft:sand", "minecraft:dirt"), value(fixture.prints.getFirst()));
      });
      assertEquals("sand\n", Files.readString(site.resolve(PATH)));
    } finally {
      fixture.close();
    }
  }

  @Test
  void aNewerValueOfTheSameRowReplacesTheOneStillWaiting(@TempDir Path site) throws Exception {
    var fixture = openList(site);
    try {
      edt(() -> {
        fixture.startCheck();
        fixture.type("extras-0-block", "minecraft:sand");
        fixture.type("extras-0-block", "minecraft:gravel");
      });
      finishCheck(fixture);
      edt(() -> fixture.answer("sand"));
      settle();
      edt(() -> {
        assertEquals(2, fixture.prints.size(), fixture::told);
        assertEquals(rows("minecraft:gravel", "minecraft:dirt"), value(fixture.prints.getLast()));
      });
    } finally {
      fixture.close();
    }
  }

  /// Saves the choice of truss, so there is an earlier success for a refusal to contradict.
  private static void saveChoice(Fixture fixture) throws Exception {
    edt(() -> fixture.choose("truss"));
    answerAndWrite(fixture, "truss");
    edt(() -> {
      fixture.type = "truss";
      fixture.startCheck();
    });
    finishCheck(fixture);
    edt(() -> assertEquals(1, fixture.announced.size(), fixture.announced::toString));
  }

  /// Ends the check and lets the replies it releases reach the event thread.
  private static void finishCheck(Fixture fixture) throws Exception {
    edt(fixture::finishCheck);
    settle();
  }

  private static void answerAndWrite(Fixture fixture, String text) throws Exception {
    edt(() -> fixture.answer(text));
    settle();
    edt(fixture::write);
    settle();
  }

  private static void settle() throws Exception {
    for (int turn = 0; turn < 5; turn++) edt(() -> {});
  }

  private static void edt(Step step) throws Exception {
    var failure = new ArrayList<Exception>();
    SwingUtilities.invokeAndWait(() -> {
      try {
        step.run();
      } catch (Exception exception) {
        failure.add(exception);
      }
    });
    if (!failure.isEmpty()) throw failure.getFirst();
  }

  private interface Step {
    void run() throws Exception;
  }

  private static Fixture open(Path site) throws Exception {
    Files.writeString(site.resolve(PATH), "1\n");
    return ExtensionUiFixture.edt(() -> new Fixture(site, false));
  }

  /// An element that also has a written list of two rows.
  private static Fixture openList(Path site) throws Exception {
    var fixture = open(site);
    edt(() -> {
      fixture.listed = true;
      fixture.publish();
    });
    settle();
    edt(() -> {
      // A new check makes the Inspector read the members again.
      fixture.startCheck();
      fixture.finishCheck();
    });
    settle();
    return fixture;
  }

  private static List<Map<String, Object>> rows(String first, String second) {
    return List.of(Map.of("block", first), Map.of("block", second));
  }

  private static Fixture openSiteSettings(Path site) throws Exception {
    Files.writeString(site.resolve(PATH), "1\n");
    var fixture = ExtensionUiFixture.edt(() -> new Fixture(site, true));
    settle();
    edt(fixture::showSiteSettings);
    return fixture;
  }

  private static Element element(String name, int character) {
    return new Element(name, "platform", "example", PATH, 0, 1, null, character, 0);
  }

  private static Map<String, Object> position(int character) {
    return Map.of("line", 0L, "character", (long) character);
  }

  private static Object value(Map<String, Object> print) {
    return print.get("value");
  }

  private static Map<String, Object> member(
      String name, String type, List<String> words, Object value) {
    var member = new LinkedHashMap<String, Object>();
    member.put("name", name);
    member.put("type", type);
    member.put("presence", "required");
    member.put("words", words);
    member.put("fields", null);
    member.put("value", value);
    member.put("range", Map.of("start", position(0), "end", position(1)));
    return member;
  }

  private static final class Fixture implements ServeChannel {
    final Path site;
    final ElementSelection selection = new ElementSelection();
    final List<Map<String, Object>> prints = new ArrayList<>();

    /// What the Inspector told the host, and what it then took back.
    final List<String> announced = new ArrayList<>();

    final List<String> withdrawn = new ArrayList<>();
    private final List<Runnable> listeners = new ArrayList<>();
    final ElementInspector inspector;
    List<Element> elements = List.of(element("deck", 0), element("ramp", 2));
    long rise = 1;
    long interval = 3;
    boolean listed;
    String type = "piers";
    long connection = 1;
    boolean checking;
    boolean failed;
    Map<String, Integer> versions = Map.of();
    private int checks;
    private CompletableFuture<Object> print = new CompletableFuture<>();
    private WorkspaceEdit edit;
    private Consumer<WorkspaceEditApplier.Outcome> write;

    Fixture(Path site, boolean siteSettings) {
      this.site = site;
      StudioTheme.install(Theme.DARK);
      inspector =
          new ElementInspector(
              server(),
              new SchematicView(),
              selection,
              new WorkspaceClient(this),
              (edit, done) -> {
                this.edit = edit;
                write = done;
              },
              id -> {},
              siteSettings);
      inspector.onDesignEdit(announced::add);
      inspector.onDesignEditWithdrawn(withdrawn::add);
      var shapes = new ElementShapes();
      inspector.onMembers(selected -> {
        if (selected == null) shapes.rebuild(List.of(), ElementShapes::fallbackName);
        else shapes.rebuild(selected.members());
      });
      inspector.configureShapes(shapes, null);
      selection.select("deck");
    }

    private LanguageServer server() {
      var fallback = new UnavailableLanguageServer();
      return (LanguageServer)
          Proxy.newProxyInstance(
              getClass().getClassLoader(),
              new Class<?>[] {LanguageServer.class},
              (proxy, method, args) ->
                  switch (method.getName()) {
                    case "state" -> LanguageServer.State.READY;
                    case "elements" -> elements;
                    case "elementsSnapshot" -> Optional.of(snapshot());
                    case "connectionGeneration" -> connection;
                    case "checkingDesign" -> checking;
                    case "designCurrent" -> !checking && !failed;
                    case "fileVersions" -> versions;
                    case "onChange" -> subscribe((Runnable) args[0]);
                    default -> method.invoke(fallback, args);
                  });
    }

    private Runnable subscribe(Runnable listener) {
      listeners.add(listener);
      return () -> listeners.remove(listener);
    }

    private String snapshot() {
      return Integer.toString(checks).repeat(64).substring(0, 64);
    }

    void startCheck() {
      checking = true;
      publish();
    }

    /// A check that failed leaves the reading the form was filled from in place.
    void finishCheck() {
      checking = false;
      if (!failed) checks++;
      publish();
    }

    void publish() {
      List.copyOf(listeners).forEach(Runnable::run);
      inspector.refresh();
    }

    JTextField field(String name) {
      return assertInstanceOf(
          JTextField.class, ExtensionUiFixture.named(inspector, "field-" + name));
    }

    void type(String name, String text) {
      var field = field(name);
      field.setText(text);
      field.postActionEvent();
    }

    SegmentedChoice<?> choice() {
      return assertInstanceOf(
          SegmentedChoice.class, ExtensionUiFixture.named(inspector, "field-type"));
    }

    void choose(String word) {
      var button = button(choice(), word);
      assertNotNull(button, word);
      button.doClick(0);
    }

    private static AbstractButton button(Component component, String text) {
      if (component instanceof AbstractButton button && text.equalsIgnoreCase(button.getText()))
        return button;
      if (component instanceof Container container)
        for (var child : container.getComponents()) {
          var found = button(child, text);
          if (found != null) return found;
        }
      return null;
    }

    /// What was said, for a failed assertion to quote.
    String told() {
      var texts = new ArrayList<String>(announced);
      collect(inspector, texts);
      return texts.toString();
    }

    private static void collect(Component component, List<String> texts) {
      if (component instanceof JLabel label && label.getText() != null) texts.add(label.getText());
      if (component instanceof JTextComponent text) texts.add(text.getText());
      if (component instanceof Container container)
        for (var child : container.getComponents()) collect(child, texts);
    }

    boolean shows(String words) {
      return shows(inspector, words);
    }

    private static boolean shows(Component component, String words) {
      if (component.isVisible()) {
        if (component instanceof JLabel label
            && label.getText() != null
            && label.getText().contains(words)) return true;
        if (component instanceof JTextComponent text && text.getText().contains(words)) return true;
      }
      if (component instanceof Container container)
        for (var child : container.getComponents()) if (shows(child, words)) return true;
      return false;
    }

    void answer(String text) {
      var reply = print;
      print = new CompletableFuture<>();
      reply.complete(printReply(text));
    }

    void write() {
      assertNotNull(write, "an edit is being written");
      var result = new WorkspaceEditApplier(site, file -> Optional.empty()).apply(edit);
      var done = write;
      write = null;
      done.accept(assertInstanceOf(WorkspaceEditApplier.Applied.class, result));
    }

    void close() throws Exception {
      SwingUtilities.invokeAndWait(inspector::dispose);
    }

    @Override
    public CompletableFuture<Object> request(String method, Map<String, Object> params) {
      return switch (method) {
        case "ae/workspace/members" -> CompletableFuture.completedFuture(members(params));
        case "ae/workspace/settings" -> CompletableFuture.completedFuture(settings());
        case "ae/workspace/print" -> {
          prints.add(params);
          yield print;
        }
        default -> throw new AssertionError(method);
      };
    }

    private Map<String, Object> members(Map<String, Object> params) {
      var name =
          elements.stream()
              .filter(candidate -> position(candidate.firstCharacter()).equals(params.get("start")))
              .findFirst()
              .orElseThrow()
              .name();
      return Map.of(
          "compile",
          1L,
          "snapshot",
          snapshot(),
          "versions",
          Map.of(),
          "stale",
          false,
          "element",
          Map.of("name", name, "kind", "platform", "component", "example"),
          "members",
          elementMembers());
    }

    private List<Map<String, Object>> elementMembers() {
      var members = new ArrayList<Map<String, Object>>();
      members.add(member("rise", "INTEGER", null, rise));
      members.add(member("block", "RESOURCE_ID", null, "minecraft:stone"));
      members.add(member("type", "CHOICE", List.of("piers", "truss", "arch"), type));
      if (listed) {
        var field = new LinkedHashMap<String, Object>();
        field.put("name", "block");
        field.put("type", "RESOURCE_ID");
        field.put("words", null);
        var extras = member("extras", "RECORDS", null, rows("minecraft:stone", "minecraft:dirt"));
        extras.put("fields", List.of(field));
        members.add(extras);
      }
      return members;
    }

    private Map<String, Object> settings() {
      var written = member("interval", "INTEGER", null, interval);
      written.put("presence", "optional");
      written.put("effectiveValue", interval);
      written.put("valueSource", "written");
      var group = new LinkedHashMap<String, Object>();
      group.put("group", "grading");
      group.put("component", "example");
      group.put("block", null);
      group.put("members", List.of(written));
      return Map.of(
          "compile",
          1L,
          "snapshot",
          snapshot(),
          "versions",
          Map.of(),
          "stale",
          false,
          "groups",
          List.of(group));
    }

    void showSiteSettings() {
      var tabs =
          assertInstanceOf(JTabbedPane.class, ExtensionUiFixture.named(inspector, "inspectorTabs"));
      tabs.setSelectedIndex(1);
    }

    private Map<String, Object> printReply(String text) {
      var document = new LinkedHashMap<String, Object>();
      document.put("uri", site.resolve(PATH).toUri().toString());
      document.put("version", null);
      return Map.of(
          "compile",
          1L,
          "snapshot",
          snapshot(),
          "versions",
          Map.of(),
          "stale",
          false,
          "text",
          text,
          "edit",
          Map.of(
              "documentChanges",
              List.of(
                  Map.of(
                      "textDocument",
                      document,
                      "edits",
                      List.of(
                          Map.of(
                              "range",
                              Map.of("start", position(0), "end", position(1)),
                              "newText",
                              text))))));
    }

    @Override
    public boolean notify(String method, Map<String, Object> params, Object key) {
      return false;
    }

    @Override
    public Runnable subscribe(String method, Consumer<Map<String, Object>> listener) {
      return () -> {};
    }
  }
}
