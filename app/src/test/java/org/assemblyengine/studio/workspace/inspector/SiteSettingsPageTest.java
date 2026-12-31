package org.assemblyengine.studio.workspace.inspector;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Container;
import java.awt.event.FocusEvent;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import javax.swing.JButton;
import javax.swing.JTabbedPane;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Contributions.LevelSettings;
import org.assemblyengine.studio.api.Jobs.Box;
import org.assemblyengine.studio.api.Jobs.Cell;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.forms.MemberForm;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServer.DesignCheck;
import org.assemblyengine.studio.lsp.LanguageServer.Element;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.schematic.SchematicView;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.kit.ReferenceList;
import org.assemblyengine.studio.workspace.site.ElementSelection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SiteSettingsPageTest {
  private static final String COMPONENT = "terrain";
  private static final String PROTECTION_FIELD =
      ",\"protections\":[{\"min\":[3,-1,5],\"max\":[4,0,6]}]";
  private static final List<Box> PROTECTIONS =
      List.of(new Box(new Cell(3, -1, 5), new Cell(4, 0, 6)));
  private static final List<Element> ELEMENTS =
      List.of(
          new Element("grade", "pad", COMPONENT, "grade.ae", 0, 2, null),
          new Element("berm", "pad", COMPONENT, "berm.ae", 0, 2, null));

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void assemblySettingsPrintReferencesInDesignSpelling(boolean record) throws Exception {
    var elements =
        List.of(
            new Element("yard.grade", "pad", COMPONENT, "yard/grade.ae", 0, 2, null),
            new Element(
                "catalog.berm",
                "pad",
                COMPONENT,
                ".ae-world/libraries/digest/berm.ae",
                0,
                2,
                null));
    try (var fixture = onEdt(() -> new Fixture(false, elements))) {
      SwingUtilities.invokeAndWait(() -> {
        fixture.inspector.useAssemblySettings("yard");
        fixture.inspector.onPickReference((picked, cancelled) -> {
          picked.accept("yard.grade");
          return () -> {};
        });
        fixture.deliverSettings(
            "",
            "",
            record
                ? """
                {"name":"rows","type":"RECORDS","presence":"optional","words":null,
                 "fields":[{"name":"source","type":"ELEMENT","words":null}],
                 "value":[{"source":"catalog.berm"},{"source":"catalog.berm"}],
                 "range":{"start":{"line":0,"character":0},"end":{"line":0,"character":1}},
                 "effectiveValue":[{"source":"catalog.berm"},{"source":"catalog.berm"}],"valueSource":"written"}
                """
                : """
                {"name":"sources","type":"ELEMENTS","presence":"optional","words":null,"fields":null,
                 "value":["catalog.berm"],
                 "range":{"start":{"line":0,"character":0},"end":{"line":0,"character":1}},
                 "effectiveValue":["catalog.berm"],"valueSource":"written"}
                """);
      });
      SwingUtilities.invokeAndWait(() -> {
        fixture.openSiteSettings();
        var list =
            assertInstanceOf(
                ReferenceList.class,
                named(fixture.siteTab(), record ? "field-rows-0-source" : "field-sources"));
        list.runAction("inspector.pickReference");
        var print = fixture.prints.getFirst().parameters();
        assertEquals(Map.of("group", "layout"), print.get("target"));
        var expected =
            record
                ? List.of(Map.of("source", "grade"), Map.of("source", "catalog.berm"))
                : List.of("catalog.berm", "grade");
        assertEquals(expected, print.get("value"));
      });
    }
  }

  @Test
  void aSiteTextSaveDeclinedDuringAnElementSaveCanRetryOnBlur(@TempDir Path site) throws Exception {
    var elementFile = Files.writeString(site.resolve("grade.ae"), "original.txt\n");
    var settingsFile = Files.writeString(site.resolve("settings.ae"), "site.txt\n");
    try (var fixture = onEdt(() -> new Fixture(true))) {
      SwingUtilities.invokeAndWait(() -> fixture.deliverDataFile());
      SwingUtilities.invokeAndWait(() -> {
        fixture.inspector.onNamedEdit((edit, name, done) -> {
          var applied = new WorkspaceEditApplier(site, path -> Optional.empty()).apply(edit);
          done.accept(assertInstanceOf(WorkspaceEditApplier.Applied.class, applied));
        });
        var element = assertInstanceOf(JTextField.class, named(fixture.inspector, "field-source"));
        element.setText("element-edit.txt");
        element.postActionEvent();
        assertEquals(1, fixture.prints.size());

        fixture.openSiteSettings();
        var field = fixture.field("source");
        field.setText("site-edit.txt");
        field.postActionEvent();
        assertEquals(1, fixture.prints.size());
        assertNull(fixture.inspector.recoveryDetails());
        var print = fixture.prints.getFirst();
        assertEquals("element-edit.txt", print.parameters().get("value"));
        print.reply().complete(fixture.filePrint(elementFile, "original.txt", "element-edit.txt"));
      });
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(1, fixture.tabs().getSelectedIndex());
        assertEquals("grade", fixture.selection.current());
        var field = fixture.field("source");
        assertEquals("site-edit.txt", field.getText());
        var escape = field.getInputMap().get(KeyStroke.getKeyStroke("ESCAPE"));
        assertTrue(field.getActionMap().get(escape).isEnabled());
        var blur = new FocusEvent(field, FocusEvent.FOCUS_LOST, false, fixture.tabs());
        for (var listener : field.getFocusListeners()) listener.focusLost(blur);
        assertEquals(2, fixture.prints.size());
        var print = fixture.prints.getLast();
        assertEquals("source", print.parameters().get("member"));
        assertEquals("site-edit.txt", print.parameters().get("value"));
        assertEquals(Map.of("group", "layout"), print.parameters().get("target"));
        print.reply().complete(fixture.filePrint(settingsFile, "site.txt", "site-edit.txt"));
      });
      SwingUtilities.invokeAndWait(() -> assertNull(fixture.inspector.recoveryDetails()));
      assertEquals("element-edit.txt\n", Files.readString(elementFile));
      assertEquals("site-edit.txt\n", Files.readString(settingsFile));
    }
  }

  /// The element and site tabs each keep the recovery of their own failed edit, so a failed site
  /// edit does not replace the Retry the element's failed edit offers.
  @Test
  void aFailedSiteEditLeavesTheElementEditItsOwnRetry() throws Exception {
    try (var fixture = onEdt(() -> new Fixture(true))) {
      SwingUtilities.invokeAndWait(() -> fixture.deliverDataFile());
      SwingUtilities.invokeAndWait(() -> {
        var element = assertInstanceOf(JTextField.class, named(fixture.inspector, "field-source"));
        element.setText("element-edit.txt");
        element.postActionEvent();
        fixture.prints.getLast().reply().completeExceptionally(new IllegalStateException("one"));
      });
      SwingUtilities.invokeAndWait(() -> {
        assertNull(fixture.inspector.recoveryUnavailable("inspector.retry-edit"));
        fixture.openSiteSettings();
        var field = fixture.field("source");
        field.setText("site-edit.txt");
        field.postActionEvent();
        assertEquals(2, fixture.prints.size());
        fixture.prints.getLast().reply().completeExceptionally(new IllegalStateException("two"));
      });
      SwingUtilities.invokeAndWait(() -> {
        assertNull(fixture.inspector.recoveryUnavailable("inspector.retry-edit"));
        fixture.tabs().setSelectedIndex(0);
        assertNull(fixture.inspector.recoveryUnavailable("inspector.retry-edit"));
        fixture.inspector.runRecovery("inspector.retry-edit");
        assertEquals(3, fixture.prints.size());
        var retried = fixture.prints.getLast().parameters();
        assertEquals("element-edit.txt", retried.get("value"));
        assertEquals("grade.ae", ((Map<?, ?>) retried.get("target")).get("path"));
      });
    }
  }

  @Test
  void elementSelectionsReadCurrentSiteFactsBeforeSiteControlsExist() throws Exception {
    try (var fixture = onEdt(Fixture::new)) {
      SwingUtilities.invokeAndWait(() -> fixture.deliver(3));
      SwingUtilities.invokeAndWait(() -> {
        fixture.assertHiddenFacts("grade", "3");
        fixture.select("berm");
      });
      SwingUtilities.invokeAndWait(() -> {
        fixture.assertHiddenFacts("berm", "3");
        assertEquals(1, fixture.loads.size());
        fixture.recheck();
        fixture.deliver(7);
      });
      SwingUtilities.invokeAndWait(() -> {
        fixture.assertHiddenFacts("berm", "7");
        fixture.select("grade");
      });
      SwingUtilities.invokeAndWait(() -> {
        fixture.assertHiddenFacts("grade", "7");
        assertEquals(2, fixture.loads.size());
        fixture
            .tabs()
            .addChangeListener(event -> assertEquals("7", fixture.field("interval").getText()));
        fixture.openSiteSettings();
        assertEquals("7", fixture.field("interval").getText());
      });
    }
  }

  @Test
  void anEngineReplacementInvalidatesLevelProtectionsEvenAtTheSameSnapshot() throws Exception {
    try (var fixture = onEdt(Fixture::new)) {
      SwingUtilities.invokeAndWait(() -> fixture.deliver(3, PROTECTION_FIELD));
      SwingUtilities.invokeAndWait(() -> {
        fixture.assertProtections(Optional.of(PROTECTIONS));
        fixture.generation++;
        assertTrue(fixture.inspector.levelSettings(COMPONENT, "grade").isEmpty());
        fixture.inspector.refreshFromLanguage();
      });
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(fixture.inspector.levelSettings(COMPONENT, "grade").isEmpty());
        fixture.deliver(5, ",\"protections\":[]");
      });
      SwingUtilities.invokeAndWait(() -> {
        fixture.assertHiddenFacts("grade", "5");
        fixture.assertProtections(Optional.of(List.of()));
      });
    }
  }

  @Test
  void aClosedFileCheckCanOvertakeProtectionsWithoutChangingOpenVersions() throws Exception {
    try (var fixture = onEdt(Fixture::new)) {
      SwingUtilities.invokeAndWait(() -> {
        fixture.stale = true;
        fixture.completed = Optional.of(new DesignCheck(1, true));
        fixture.inspector.refresh();
        fixture.deliver(3, PROTECTION_FIELD);
      });
      SwingUtilities.invokeAndWait(() -> {
        fixture.assertProtections(Optional.of(PROTECTIONS));
        fixture.checking = true;
        assertTrue(fixture.inspector.levelSettings(COMPONENT, "grade").isEmpty());

        fixture.checking = false;
        fixture.completed = Optional.of(new DesignCheck(2, false));
        fixture.assertHiddenFacts("grade", "3");
        fixture.assertProtections(Optional.empty());

        // A newer status can arrive before the matching elements and inspector replies.
        fixture.completed = Optional.of(new DesignCheck(3, true));
        fixture.assertProtections(Optional.empty());
      });
    }
  }

  @Test
  void aNewSourceCheckWithdrawsProtectionsBeforeStatusChanges() throws Exception {
    try (var fixture = onEdt(Fixture::new)) {
      SwingUtilities.invokeAndWait(() -> {
        fixture.completed = Optional.of(new DesignCheck(1, true));
        fixture.deliver(3, PROTECTION_FIELD);
      });
      SwingUtilities.invokeAndWait(() -> {
        fixture.assertProtections(Optional.of(PROTECTIONS));
        // The elements read has settled, but Studio still has the previous compile's status.
        fixture.designCheckRevision++;
        fixture.assertProtections(Optional.empty());
        fixture.inspector.refreshFromLanguage();
      });
      SwingUtilities.invokeAndWait(() -> {
        fixture.assertProtections(Optional.empty());
        fixture.completed = Optional.of(new DesignCheck(2, true));
        fixture.recheck();
        fixture.deliver(7, ",\"protections\":[]");
      });
      SwingUtilities.invokeAndWait(() -> {
        fixture.assertHiddenFacts("grade", "7");
        fixture.assertProtections(Optional.of(List.of()));
      });
    }
  }

  @Test
  void aQueuedSettingsReplyCannotPublishAfterItsRequestIsSuperseded() throws Exception {
    try (var fixture = onEdt(Fixture::new)) {
      SwingUtilities.invokeAndWait(() -> {
        fixture.deliver(3, PROTECTION_FIELD);
        fixture.inspector.refresh();
      });
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(fixture.inspector.levelSettings(COMPONENT, "grade").isEmpty());
        fixture.deliver(5);
      });
      SwingUtilities.invokeAndWait(() -> {
        fixture.assertHiddenFacts("grade", "5");
        fixture.assertProtections(Optional.empty());
      });
    }
  }

  @Test
  void anOvertakenSettingsReplyCannotPublishBeforeTheNextRequestStarts() throws Exception {
    try (var fixture = onEdt(Fixture::new)) {
      var published = new ArrayList<LevelSettings>();
      SwingUtilities.invokeAndWait(() -> {
        fixture.inspector.onLevelSettingsChanged(
            () -> published.add(fixture.inspector.levelSettings(COMPONENT, "grade").orElseThrow()));
        fixture.deliver(3, PROTECTION_FIELD);
        // The engine can start a closed-file check before the EDT sees its notification.
        fixture.designCheckRevision++;
      });
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(fixture.inspector.levelSettings(COMPONENT, "grade").isEmpty());
        fixture.inspector.refreshFromLanguage();
        fixture.deliver(5, ",\"protections\":[]");
      });
      SwingUtilities.invokeAndWait(() -> {
        fixture.assertHiddenFacts("grade", "5");
        fixture.assertProtections(Optional.of(List.of()));
        assertEquals(
            List.of(fixture.inspector.levelSettings(COMPONENT, "grade").orElseThrow()), published);
      });
    }
  }

  @Test
  void theSameFormKeepsItsDraftAcrossRefreshAndChangesToAnotherGroup() throws Exception {
    try (var fixture = onEdt(Fixture::new)) {
      SwingUtilities.invokeAndWait(() -> fixture.deliver(3));
      var draft =
          onEdt(() -> {
            fixture.openSiteSettings();
            var field = fixture.field("width");
            field.setText("12");
            fixture.inspector.refresh();
            fixture.deliver(3);
            return field;
          });
      SwingUtilities.invokeAndWait(() -> {
        assertSame(draft, fixture.field("width"));
        assertEquals("12", draft.getText());
        fixture.select("berm");
        fixture.recheck();
        fixture.deliver(7);
      });
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(0, fixture.prints.size());
        fixture.assertFacts("berm", "7");
        assertEquals("3", fixture.field("interval").getText());
        fixture.openSiteSettings();
        assertEquals("7", fixture.field("interval").getText());
        assertSame(draft, fixture.field("width"));
        assertEquals("12", draft.getText());
      });
    }
  }

  @Test
  void aChangedDeclarationDoesNotRestoreStagedSiteSettings() throws Exception {
    try (var fixture = onEdt(Fixture::new)) {
      SwingUtilities.invokeAndWait(() -> fixture.deliverRequiredWidth(MemberType.INTEGER));
      SwingUtilities.invokeAndWait(() -> {
        fixture.openSiteSettings();
        var form = fixture.widthSetup();
        form.runAction("inspector.addSiteSetting");
        fixture.field("width").setText("12");
        assertTrue(form.canRunAction("inspector.saveRequiredSiteSettings"));
        fixture.recheck();
        fixture.deliverRequiredWidth(MemberType.NUMBER);
      });
      SwingUtilities.invokeAndWait(() -> {
        assertNull(named(fixture.siteTab(), "field-width"));
        fixture.widthSetup().runAction("inspector.addSiteSetting");
        assertEquals("", fixture.field("width").getText());
        assertEquals(0, fixture.prints.size());
      });
    }
  }

  @Test
  void aSupersededHiddenSaveOffersRecoveryAfterTheNextReply() throws Exception {
    try (var fixture = onEdt(Fixture::new)) {
      SwingUtilities.invokeAndWait(() -> fixture.deliver(3));
      var old =
          onEdt(() -> {
            fixture.openSiteSettings();
            var field = fixture.field("interval");
            field.setText("5");
            field.postActionEvent();
            assertEquals(1, fixture.prints.size());
            fixture.select("berm");
            fixture.inspector.refresh();
            fixture.deliver(7);
            return field;
          });
      SwingUtilities.invokeAndWait(() -> {
        fixture.prints.getFirst().reply().complete(fixture.printReply());
        assertNull(fixture.inspector.recoveryDetails());
      });
      SwingUtilities.invokeAndWait(() -> {
        old.setText("9");
        old.postActionEvent();
        assertEquals(1, fixture.prints.size());
        fixture.openSiteSettings();
        var recovery =
            assertInstanceOf(JButton.class, named(fixture.siteTab(), "designMessageAction"));
        assertEquals("inspector.recover-setting", recovery.getActionCommand());
        assertNull(fixture.inspector.recoveryUnavailable("inspector.recover-setting"));
        assertEquals("7", fixture.field("interval").getText());
        fixture.inspector.runRecovery("inspector.recover-setting");
        assertEquals(3, fixture.loads.size());
        fixture.select("grade");
        fixture.deliverUnset();
      });
      SwingUtilities.invokeAndWait(() -> {
        assertEquals("7", fixture.field("interval").getText());
        fixture.openSiteSettings();
        var picker = assertInstanceOf(JTextField.class, named(fixture.siteTab(), "settingSearch"));
        assertEquals("Interval", picker.getText());
        assertNull(fixture.inspector.recoveryDetails());
      });
    }
  }

  @Test
  void aHiddenLoadFailureCanBeRetriedFromTheSiteTab() throws Exception {
    try (var fixture = onEdt(Fixture::new)) {
      SwingUtilities.invokeAndWait(() ->
          fixture.loads.getFirst().completeExceptionally(new IllegalStateException("offline")));
      SwingUtilities.invokeAndWait(() -> {
        assertNull(fixture.inspector.recoveryDetails());
        fixture.openSiteSettings();
        var details = fixture.inspector.recoveryDetails();
        assertNotNull(details);
        var retry = assertInstanceOf(JButton.class, named(details, "designMessageAction"));
        assertEquals("inspector.retry-settings", retry.getActionCommand());
        retry.doClick(0);
        assertEquals(2, fixture.loads.size());
        fixture.deliver(3);
      });
      SwingUtilities.invokeAndWait(() -> {
        assertEquals("3", fixture.field("interval").getText());
        assertNull(fixture.inspector.recoveryDetails());
      });
    }
  }

  @Test
  void closingTheInspectorRetiresTheOutstandingSiteRead() throws Exception {
    var fixture = onEdt(Fixture::new);
    fixture.close();
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(fixture.loads.getFirst().isCancelled());
      assertNull(named(fixture.siteTab(), "memberForm"));
    });
  }

  private record PendingPrint(Map<String, Object> parameters, CompletableFuture<Object> reply) {}

  private static final class Fixture implements ServeChannel, AutoCloseable {
    private final UnavailableLanguageServer fallback = new UnavailableLanguageServer();
    private final List<CompletableFuture<Object>> loads = new ArrayList<>();
    private final List<PendingPrint> prints = new ArrayList<>();
    private int revision = 1;
    private long generation = 1;
    private long designCheckRevision = 1;
    private boolean stale;
    private boolean checking;
    private Optional<DesignCheck> completed = Optional.empty();
    private final ElementSelection selection = new ElementSelection();
    private final ElementInspector inspector;
    private final boolean withDataFile;
    private final List<Element> elements;

    Fixture() {
      this(false);
    }

    Fixture(boolean withDataFile) {
      this(withDataFile, ELEMENTS);
    }

    Fixture(boolean withDataFile, List<Element> elements) {
      this.withDataFile = withDataFile;
      this.elements = elements;
      StudioTheme.install(Theme.DARK);
      inspector =
          new ElementInspector(
              language(),
              new SchematicView(),
              selection,
              new WorkspaceClient(this),
              (edit, done) -> fail("A superseded print must never apply an edit."),
              id -> fail("Unexpected action " + id));
      select(elements.getFirst().name());
    }

    private LanguageServer language() {
      return (LanguageServer)
          Proxy.newProxyInstance(
              Fixture.class.getClassLoader(),
              new Class<?>[] {LanguageServer.class},
              (proxy, method, args) ->
                  switch (method.getName()) {
                    case "state" -> LanguageServer.State.READY;
                    case "elements" -> elements;
                    case "elementsSnapshot" -> Optional.of(snapshot());
                    case "elementsRevision" -> (long) revision;
                    case "designCheckRevision" -> designCheckRevision;
                    case "connectionGeneration" -> generation;
                    case "completedDesignCheck" -> completed;
                    case "checkingDesign" -> checking;
                    case "designCurrent" -> InvocationHandler.invokeDefault(proxy, method, args);
                    default -> method.invoke(fallback, args);
                  });
    }

    private String snapshot() {
      return "%064x".formatted(revision);
    }

    void recheck() {
      revision++;
      inspector.refreshFromLanguage();
    }

    void select(String name) {
      selection.select(name);
    }

    private JTabbedPane tabs() {
      return assertInstanceOf(JTabbedPane.class, named(inspector, "inspectorTabs"));
    }

    private Container siteTab() {
      return (Container) tabs().getComponentAt(1);
    }

    void openSiteSettings() {
      tabs().setSelectedIndex(1);
    }

    JTextField field(String member) {
      return assertInstanceOf(JTextField.class, named(siteTab(), "field-" + member));
    }

    MemberForm widthSetup() {
      return assertInstanceOf(MemberForm.class, named(siteTab(), "memberForm"));
    }

    void assertHiddenFacts(String element, String interval) {
      assertEquals(0, tabs().getSelectedIndex());
      assertNull(named(siteTab(), "memberForm"));
      assertFacts(element, interval);
    }

    void assertFacts(String element, String interval) {
      var facts = inspector.levelSettings(COMPONENT, element).orElseThrow();
      assertEquals(interval, facts.groups().get("grading").get("interval"));
    }

    void assertProtections(Optional<List<Box>> expected) {
      var facts = inspector.levelSettings(COMPONENT, "grade").orElseThrow();
      assertEquals(expected, facts.protections());
    }

    @Override
    public long generation() {
      return generation;
    }

    @Override
    public CompletableFuture<Object> request(String method, Map<String, Object> params) {
      return switch (method) {
        case "ae/workspace/settings" -> defer(loads);
        case "ae/workspace/members" -> CompletableFuture.completedFuture(members(params));
        case "ae/workspace/print" -> {
          var reply = new CompletableFuture<Object>();
          prints.add(new PendingPrint(params, reply));
          yield reply;
        }
        default -> throw new AssertionError(method);
      };
    }

    private static CompletableFuture<Object> defer(List<CompletableFuture<Object>> requests) {
      var result = new CompletableFuture<Object>();
      requests.add(result);
      return result;
    }

    private Object members(Map<String, Object> params) {
      String path = (String) params.get("path");
      return Json.parse(
          """
          {"compile":%d,"snapshot":"%s","versions":{},"stale":%b,
           "element":{"name":"%s","kind":"pad","component":"terrain"},"members":[%s]}
          """
              .formatted(
                  revision,
                  snapshot(),
                  stale,
                  path.substring(0, path.lastIndexOf('.')),
                  withDataFile ? dataFile("original.txt", "") : ""));
    }

    void deliverDataFile() {
      deliverSettings(
          "",
          "",
          dataFile("site.txt", ",\"effectiveValue\":\"site.txt\",\"valueSource\":\"written\""));
    }

    private static String dataFile(String name, String effective) {
      return """
      {"name":"source","type":"DATA_FILE","presence":"optional","words":null,"fields":null,
       "value":"%s","range":{"start":{"line":0,"character":0},"end":{"line":0,"character":%d}}%s}
      """
          .formatted(name, name.length(), effective);
    }

    void deliver(int interval) {
      deliver(interval, "");
    }

    void deliver(int interval, String protections) {
      deliverInterval(
          """
          ,"default":%d,"effectiveValue":%d,"valueSource":"default"
          """
              .formatted(interval, interval),
          protections);
    }

    void deliverUnset() {
      deliverInterval(
          """
          ,"effectiveValue":null,"valueSource":"unset"
          """,
          "");
    }

    private void deliverInterval(String effective, String protections) {
      deliverSettings(
          """
          {"name":"interval","type":"INTEGER","presence":"optional","words":null,
           "fields":null,"value":null,"range":null%s}
          """
              .formatted(effective),
          protections,
          """
          {"name":"width","type":"INTEGER","presence":"optional","words":null,
           "fields":null,"value":null,"range":null,
           "default":4,"effectiveValue":4,"valueSource":"default"}
          """);
    }

    void deliverRequiredWidth(MemberType type) {
      deliverSettings(
          "",
          "",
          """
          {"name":"width","type":"%s","presence":"required","words":null,
           "fields":null,"value":null,"range":null,"effectiveValue":null,"valueSource":"unset"}
          """
              .formatted(type));
    }

    private void deliverSettings(String interval, String protections, String width) {
      var settings =
          Json.parse(
              """
              {"compile":%d,"snapshot":"%s","versions":{},"stale":%b,
               "groups":[
                 {"group":"grading","component":"terrain","block":null,"members":[%s]},
                 {"group":"layout","component":"terrain","block":null,"members":[%s]}]%s}
              """
                  .formatted(revision, snapshot(), stale, interval, width, protections));
      assertTrue(loads.getLast().complete(settings));
    }

    Object printReply() {
      return Json.parse(
          """
          {"compile":%d,"snapshot":"%s","versions":{},"stale":false,"text":"5",
           "edit":{"documentChanges":[{
             "textDocument":{"uri":"file:/settings.ae","version":null},
             "edits":[{"range":{"start":{"line":0,"character":0},"end":{"line":0,"character":0}},
                       "newText":"settings grading { interval = 5 }"}]}]}}
          """
              .formatted(revision, snapshot()));
    }

    Object filePrint(Path file, String before, String value) {
      return Json.parse(
          """
          {"compile":%d,"snapshot":"%s","versions":{},"stale":false,"text":%s,
           "edit":{"documentChanges":[{
             "textDocument":{"uri":"%s","version":null},
             "edits":[{"range":{"start":{"line":0,"character":0},"end":{"line":0,"character":%d}},
                       "newText":%s}]}]}}
          """
              .formatted(
                  revision,
                  snapshot(),
                  Json.encode(value),
                  file.toUri(),
                  before.length(),
                  Json.encode(value)));
    }

    @Override
    public boolean notify(String method, Map<String, Object> params, Object key) {
      return false;
    }

    @Override
    public Runnable subscribe(String method, Consumer<Map<String, Object>> listener) {
      return () -> {};
    }

    @Override
    public void close() {
      try {
        SwingUtilities.invokeAndWait(inspector::dispose);
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        throw new AssertionError(interrupted);
      } catch (java.lang.reflect.InvocationTargetException failure) {
        throw new AssertionError(failure.getCause());
      }
    }
  }
}
