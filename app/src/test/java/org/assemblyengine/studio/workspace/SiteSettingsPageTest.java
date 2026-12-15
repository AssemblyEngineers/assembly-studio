package org.assemblyengine.studio.workspace;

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
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import javax.swing.JButton;
import javax.swing.JTabbedPane;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Jobs.Box;
import org.assemblyengine.studio.api.Jobs.Cell;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServer.Element;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.schematic.SchematicView;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;

class SiteSettingsPageTest {
  private static final String COMPONENT = "terrain";
  private static final List<Element> ELEMENTS =
      List.of(
          new Element("grade", "pad", COMPONENT, "grade.ae", 0, 2, null),
          new Element("berm", "pad", COMPONENT, "berm.ae", 0, 2, null));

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
      SwingUtilities.invokeAndWait(
          () -> fixture.deliver(3, ",\"protections\":[{\"min\":[3,-1,5],\"max\":[4,0,6]}]"));
      SwingUtilities.invokeAndWait(() -> {
        var settings = fixture.inspector.levelSettings(COMPONENT, "grade").orElseThrow();
        assertEquals(
            Optional.of(List.of(new Box(new Cell(3, -1, 5), new Cell(4, 0, 6)))),
            settings.protections());
        fixture.generation++;
        assertTrue(fixture.inspector.levelSettings(COMPONENT, "grade").isEmpty());
        fixture.inspector.refreshFromLanguage();
        fixture.deliver(5, ",\"protections\":[]");
      });
      SwingUtilities.invokeAndWait(() -> {
        fixture.assertHiddenFacts("grade", "5");
        var settings = fixture.inspector.levelSettings(COMPONENT, "grade").orElseThrow();
        assertEquals(Optional.of(List.of()), settings.protections());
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
        fixture.prints.getFirst().complete(fixture.printReply());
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

  private static final class Fixture implements ServeChannel, AutoCloseable {
    private final UnavailableLanguageServer fallback = new UnavailableLanguageServer();
    private final List<CompletableFuture<Object>> loads = new ArrayList<>();
    private final List<CompletableFuture<Object>> prints = new ArrayList<>();
    private int revision = 1;
    private long generation = 1;
    private final ElementSelection selection = new ElementSelection();
    private final ElementInspector inspector;

    Fixture() {
      StudioTheme.install(Theme.DARK);
      inspector =
          new ElementInspector(
              language(),
              new SchematicView(),
              selection,
              new WorkspaceClient(this),
              (edit, done) -> fail("A superseded print must never apply an edit."),
              id -> fail("Unexpected action " + id));
      select("grade");
    }

    private LanguageServer language() {
      return (LanguageServer)
          Proxy.newProxyInstance(
              Fixture.class.getClassLoader(),
              new Class<?>[] {LanguageServer.class},
              (proxy, method, args) ->
                  switch (method.getName()) {
                    case "state" -> LanguageServer.State.READY;
                    case "elements" -> ELEMENTS;
                    case "elementsSnapshot" -> Optional.of(snapshot());
                    case "elementsRevision" -> (long) revision;
                    case "connectionGeneration" -> generation;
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

    void assertHiddenFacts(String element, String interval) {
      assertEquals(0, tabs().getSelectedIndex());
      assertNull(named(siteTab(), "memberForm"));
      assertFacts(element, interval);
    }

    void assertFacts(String element, String interval) {
      var facts = inspector.levelSettings(COMPONENT, element).orElseThrow();
      assertEquals(interval, facts.groups().get("grading").get("interval"));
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
        case "ae/workspace/print" -> defer(prints);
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
          {"compile":%d,"snapshot":"%s","versions":{},"stale":false,
           "element":{"name":"%s","kind":"pad","component":"terrain"},"members":[]}
          """
              .formatted(revision, snapshot(), path.substring(0, path.lastIndexOf('.'))));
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
      var settings =
          Json.parse(
              """
              {"compile":%d,"snapshot":"%s","versions":{},"stale":false,
               "groups":[
                 {"group":"grading","component":"terrain","block":null,"members":[
                   {"name":"interval","type":"INTEGER","presence":"optional","words":null,
                    "fields":null,"value":null,"range":null%s}]},
                 {"group":"layout","component":"terrain","block":null,"members":[
                   {"name":"width","type":"INTEGER","presence":"optional","words":null,
                    "fields":null,"value":null,"range":null,
                    "default":4,"effectiveValue":4,"valueSource":"default"}]}]%s}
              """
                  .formatted(revision, snapshot(), effective, protections));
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
