package org.assemblyengine.studio.workspace.inspector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.KeyboardFocusManager;
import java.awt.Point;
import java.awt.event.FocusEvent;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import javax.imageio.ImageIO;
import javax.swing.AbstractButton;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTabbedPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.JViewport;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.api.Workspace.SolveState;
import org.assemblyengine.studio.demo.RecordedServe;
import org.assemblyengine.studio.findings.Findings;
import org.assemblyengine.studio.forms.EarthworkFixture;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.EngineWaits;
import org.assemblyengine.studio.lsp.FakeServers;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic;
import org.assemblyengine.studio.lsp.LanguageServer.Element;
import org.assemblyengine.studio.lsp.LanguageServer.ElementCells;
import org.assemblyengine.studio.lsp.LiveLanguageServer;
import org.assemblyengine.studio.schematic.SchematicView;
import org.assemblyengine.studio.serve.JobClient;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.serve.StopPlace;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.shapes.DesignAddress;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.shapes.ElementShapes.LevelId;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.shapes.MemberNames;
import org.assemblyengine.studio.shapes.ShapeDrawing;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.view3d.HandleLayer;
import org.assemblyengine.studio.view3d.SwitchingScene;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.ExtensionUiFixture;
import org.assemblyengine.studio.workspace.ReviewScreenshotTest;
import org.assemblyengine.studio.workspace.run.JobReport;
import org.assemblyengine.studio.workspace.site.ElementSelection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

public class ElementInspectorTest {
  @RegisterExtension final FakeServers servers = new FakeServers();

  private static final Path GRADE = Path.of("grade.ae");
  private static final Duration FIXTURE_TIMEOUT = Duration.ofSeconds(5);
  private static final String RPC_FRAMING =
      """
      import json, sys
      def reply(i, **body):
        b=json.dumps(dict(jsonrpc='2.0',id=i,**body)).encode()
        sys.stdout.buffer.write(('Content-Length: %d\\r\\n\\r\\n'%len(b)).encode()+b)
        sys.stdout.buffer.flush()
      def read():
        length=None
        while (line:=sys.stdin.buffer.readline()).strip():
          if line.lower().startswith(b'content-length:'): length=int(line.split(b':')[1])
        if length is None: sys.exit()
        return json.loads(sys.stdin.buffer.read(length))
      """;
  private static final String DEFERRED_CELLS =
      """
      version=0; pending={}; fail_members=False; stale_members=False
      def retained(v):
        return dict(snapshot=str(v)*64,versions={'grade.ae':v},stale=False)
      span={'start':{'line':0,'character':0},'end':{'line':0,'character':9}}
      element=dict(name='grade',kind='cells',component='kernel')
      while True:
        m=read(); method=m['method']; i=m.get('id'); p=m.get('params') or {}
        if method=='initialize': reply(i,result={'capabilities':{'positionEncoding':'utf-16'}})
        elif method in ('textDocument/didOpen','textDocument/didChange'): version=p['textDocument']['version']
        elif method=='ae/elements':
          if version: reply(i,result=dict(retained(version),elements=[dict(element,path='grade.ae',range=span,lowered=True)]))
          else: reply(i,result=dict(snapshot=None,versions={},stale=True,elements=[]))
        elif method=='ae/elementCells': pending[p['snapshot']]=(i,version)
        elif method=='ae/workspace/settings': reply(i,result=dict(retained(version),compile=version,groups=[]))
        elif method=='ae/workspace/members':
          if version==1 or stale_members: reply(i,error=dict(code=-32801,message='Content modified'))
          elif fail_members:
            fail_members=False; reply(i,error=dict(code=-32602,message='Invalid params'))
          else: reply(i,result=dict(retained(version),compile=version,element=element,members=[],solved={"answer":"current"}))
        elif method=='test/release':
          j,v=pending.pop(str(p['version'])*64)
          runs=[dict(x=0,y=0,z=z,length=1,role='write',block='minecraft:stone') for z in range(v)]
          reply(j,result=dict(retained(v),runs=runs))
          reply(i,result=None)
        elif method=='test/staleMembers':
          stale_members=True; reply(i,result=None)
        elif method=='test/failMembers':
          fail_members=True; stale_members=False; reply(i,result=None)
        elif method in ('test/barrier','shutdown'): reply(i,result=None)
        elif method=='exit': break
      """;
  private static final String OLDER_BINDING =
      """
      version=0; bound=0; binds=True
      def retained():
        # Every reply is stale: another design file keeps a finding the whole time.
        return dict(snapshot=str(bound)*64,versions={'grade.ae':bound},stale=True)
      span={'start':{'line':0,'character':0},'end':{'line':0,'character':9}}
      element=dict(name='grade',kind='cells',component='kernel')
      block=dict(name='block',type='RESOURCE_ID',presence='required',words=None,fields=None,value='minecraft:smooth_stone',range={'start':{'line':0,'character':6},'end':{'line':0,'character':28}})
      while True:
        m=read(); method=m['method']; i=m.get('id'); p=m.get('params') or {}
        if method=='initialize': reply(i,result={'capabilities':{'positionEncoding':'utf-16'}})
        elif method in ('textDocument/didOpen','textDocument/didChange'):
          version=p['textDocument']['version']
          if binds: bound=version
          else:
            finding=dict(range=span,severity=1,code='AE1',message='Example error')
            params=dict(uri=p['textDocument']['uri'],version=version,diagnostics=[finding])
            b=json.dumps(dict(jsonrpc='2.0',method='textDocument/publishDiagnostics',params=params)).encode()
            sys.stdout.buffer.write(('Content-Length: %d\\r\\n\\r\\n'%len(b)).encode()+b)
            sys.stdout.buffer.flush()
        elif method=='ae/elements': reply(i,result=dict(retained(),elements=[dict(element,path='grade.ae',range=span,lowered=True)]))
        elif method=='ae/elementCells': reply(i,result=dict(retained(),runs=[]))
        elif method=='ae/workspace/settings': reply(i,result=dict(retained(),compile=bound,groups=[]))
        elif method=='ae/workspace/members': reply(i,result=dict(retained(),compile=bound,element=element,members=[block]))
        elif method=='test/stopBinding': binds=False; reply(i,result=None)
        elif method in ('test/barrier','shutdown'): reply(i,result=None)
        elif method=='exit': break
      """;

  @Test
  void supersededDetailsStaySilentAndCurrentCellsRender(@TempDir Path directory) throws Exception {
    try (var server = startInspectorServer(directory, "inspector.py", DEFERRED_CELLS)) {
      server.openDocument(GRADE, "grade 1");
      awaitGrade(server, 1);
      var selection = new ElementSelection();
      var extension = selection.forExtension(server);
      var inspector =
          ExtensionUiFixture.edt(() -> {
            StudioTheme.install(Theme.DARK);
            var panel = readingInspector(server, selection, ServeChannel.over(server));
            selection.select("grade");
            return panel;
          });
      try {
        fixtureRequest(server, "test/barrier", Map.of());
        SwingUtilities.invokeAndWait(() -> {
          assertTrue(extension.current().elements().getFirst().solved().isEmpty());
          assertNull(inspector.recoveryDetails());
          assertNull(inspector.currentMembers());
        });

        server.changeDocument(GRADE, "grade 2");
        awaitGrade(server, 2);
        SwingUtilities.invokeAndWait(inspector::refresh);
        fixtureRequest(server, "test/release", Map.of("version", 1));
        SwingUtilities.invokeAndWait(() -> {
          assertFalse(labelTexts(inspector).contains("Content modified"));
          assertFalse(placementFacts(inspector).contains("Writes 1 cell"));
        });

        fixtureRequest(server, "test/release", Map.of("version", 2));
        SwingUtilities.invokeAndWait(inspector::refresh);
        fixtureRequest(server, "test/barrier", Map.of());
        SwingUtilities.invokeAndWait(() -> {
          assertTrue(
              placementFacts(inspector)
                  .contains("Writes 2 cells, clears 0 cells, adopts 0 cells."));
          assertEquals(
              Map.of("answer", SolveState.CURRENT),
              extension.current().elements().getFirst().solved());
          assertTrue(
              components(inspector, Container.class)
                  .anyMatch(c -> "memberForm".equals(c.getName())));
        });

        fixtureRequest(server, "test/staleMembers", Map.of());
        SwingUtilities.invokeAndWait(inspector::refresh);
        fixtureRequest(server, "test/barrier", Map.of());
        SwingUtilities.invokeAndWait(
            () -> assertTrue(extension.current().elements().getFirst().solved().isEmpty()));

        retryAfterMemberFailure(server, inspector);
        SwingUtilities.invokeAndWait(() -> assertEquals("grade", selection.current()));
      } finally {
        SwingUtilities.invokeAndWait(inspector::dispose);
      }
    }
  }

  private static void retryAfterMemberFailure(LiveLanguageServer server, ElementInspector inspector)
      throws Exception {
    fixtureRequest(server, "test/failMembers", Map.of());
    SwingUtilities.invokeAndWait(inspector::refresh);
    fixtureRequest(server, "test/barrier", Map.of());
    SwingUtilities.invokeAndWait(() -> {
      assertNull(inspector.currentMembers());
      var message = inspector.recoveryDetails();
      assertNotNull(message);
      var retry = (JButton) ExtensionUiFixture.named(message, "designMessageAction");
      assertEquals("Retry", retry.getText());
      assertEquals("inspector.retry-settings", retry.getActionCommand());
      retry.doClick(0);
    });
    fixtureRequest(server, "test/barrier", Map.of());
    SwingUtilities.invokeAndWait(() -> {
      assertNotNull(inspector.currentMembers());
      assertNull(inspector.recoveryDetails());
    });
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void settingsStayEditableWhileTheDesignHasFindingsAndExplainOlderText(
      Theme theme, @TempDir Path directory) throws Exception {
    try (var server = startInspectorServer(directory, "findings.py", OLDER_BINDING)) {
      server.openDocument(GRADE, "grade 1");
      awaitGrade(server, 1);
      var selected = new AtomicReference<ElementInspector.MemberSelection>();
      var openedFinding = new AtomicReference<Diagnostic>();
      var inspector =
          ExtensionUiFixture.edt(() -> {
            StudioTheme.install(theme);
            var selection = new ElementSelection();
            var panel = readingInspector(server, selection, ServeChannel.over(server));
            panel.onRecoveryNavigation(openedFinding::set, null, () -> false);
            panel.onMembers(selected::set);
            selection.select("grade");
            return panel;
          });
      var openFinding = "inspector.open-blocking-finding";
      try {
        fixtureRequest(server, "test/barrier", Map.of());
        SwingUtilities.invokeAndWait(() -> {
          assertNotNull(inspector.recoveryUnavailable(openFinding));
          assertFalse(selected.get().readOnly());
          assertTrue(selected.get().members().retained().stale());
        });
        capture(inspector, "element-inspector-findings-" + theme.id() + "-current.png");

        fixtureRequest(server, "test/stopBinding", Map.of());
        server.changeDocument(GRADE, "grade 2 with an error");
        EngineWaits.await(
            server,
            () ->
                !server.checkingDesign()
                    && server.diagnostics().stream()
                        .anyMatch(finding -> "AE1".equals(finding.code())),
            FIXTURE_TIMEOUT,
            () -> "The edited source did not publish AE1: " + server.diagnostics());
        SwingUtilities.invokeAndWait(inspector::refresh);
        fixtureRequest(server, "test/barrier", Map.of());
        SwingUtilities.invokeAndWait(() -> {
          assertNull(inspector.recoveryUnavailable(openFinding));
          inspector.runRecovery(openFinding);
          assertEquals("grade.ae", openedFinding.get().file());
          assertEquals("AE1", openedFinding.get().code());
          assertTrue(selected.get().readOnly());
        });
        capture(inspector, "element-inspector-findings-" + theme.id() + "-older.png");
      } finally {
        SwingUtilities.invokeAndWait(inspector::dispose);
      }
    }
  }

  private LiveLanguageServer startInspectorServer(Path directory, String fileName, String scenario)
      throws Exception {
    var script = directory.resolve(fileName);
    Files.writeString(script, RPC_FRAMING + scenario);
    return servers.track(new LiveLanguageServer(List.of("python3", script.toString()), directory));
  }

  private static void awaitGrade(LiveLanguageServer server, int version) throws Exception {
    EngineWaits.await(
        server,
        () ->
            !server.checkingDesign()
                && Integer.valueOf(version).equals(server.elementVersions().get(GRADE.toString()))
                && server.elements().stream().anyMatch(element -> "grade".equals(element.name())),
        FIXTURE_TIMEOUT,
        () -> "Grade version " + version + " was not retained: " + server.elementVersions());
  }

  private static void fixtureRequest(
      LiveLanguageServer server, String method, Map<String, Object> fields) throws Exception {
    server.request(method, fields).get(FIXTURE_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
  }

  private static ElementInspector readingInspector(
      LanguageServer server, ElementSelection selection, ServeChannel channel) {
    return new ElementInspector(
        server,
        new SchematicView(),
        selection,
        new WorkspaceClient(channel),
        (edit, done) -> {
          throw new AssertionError("Unexpected edit");
        },
        action -> {});
  }

  @Test
  void theTooltipTotalsAndTheVisibleCountLeaveOutCellsTheElementLost() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var floor =
          new Element(
              "floor",
              "cells",
              "kernel",
              "site.ae",
              0,
              3,
              null,
              0,
              1,
              List.of(new LanguageServer.Taken("gate", 3)));
      var runs =
          List.of(
              new LanguageServer.Run(64, 0, 0, 2, "write", "minecraft:stone"),
              new LanguageServer.Run(64, 0, 2, 3, "write", "minecraft:stone", "gate"));
      var view = new SchematicView();
      view.setSize(600, 400);
      view.setSite(List.of(floor), Map.of("floor", runs), List.of());
      view.setLayerY(64);
      var selection = new ElementSelection();
      var server = fakeLanguageServer(floor, null, "site.ae", runs);
      var inspector =
          new ElementInspector(
              server,
              view,
              selection,
              new WorkspaceClient(
                  new org.assemblyengine.studio.demo.RecordedServe(
                      Path.of(System.getProperty("studio.root"), "demo/serve"))),
              (edit, done) -> {
                throw new AssertionError("Unexpected edit");
              },
              action -> {});
      selection.select("floor");
      var name =
          assertInstanceOf(
              JLabel.class, ExtensionUiFixture.named(inspector, "inspectorElementName"));
      var tip = name.getToolTipText();
      assertTrue(tip.contains("Writes 2 cells"), tip);
      assertTrue(tip.contains("2 visible cells in this section"), tip);
      inspector.dispose();
    });
  }

  @Test
  void anElementThatLostCellsShowsASentenceNamingWhoTookThem() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var lost =
          new Element(
              "floor",
              "cells",
              "kernel",
              "site.ae",
              0,
              3,
              null,
              0,
              1,
              List.of(new LanguageServer.Taken("gate", 3)));
      var kept = new Element("roof", "cells", "kernel", "site.ae", 4, 6, null);
      var selection = new ElementSelection();
      var server =
          fakeLanguageServer(List.of(lost, kept), List::of, "site.ae", List.of(), Optional.empty());
      var inspector =
          readingInspector(
              server,
              selection,
              (InspectorReplies)
                  (method, params) ->
                      new RecordedServe(Path.of(System.getProperty("studio.root"), "demo/serve"))
                          .request(method, params));
      var note =
          assertInstanceOf(
              org.assemblyengine.studio.ui.Prose.class,
              ExtensionUiFixture.named(inspector, "inspectorTakenCells"));
      assertFalse(note.isVisible());

      selection.select("floor");
      assertTrue(note.isVisible());
      assertEquals("Lost 3 cells to gate, a later element in this file.", note.getText());

      selection.select("roof");
      assertFalse(note.isVisible());
      inspector.dispose();
    });
  }

  @Test
  void aSentenceNamingSeveralTakersWrapsInANarrowInspectorAndHasTheFullTextTooltip()
      throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var lost =
          new Element(
              "floor",
              "cells",
              "kernel",
              "site.ae",
              0,
              3,
              null,
              0,
              1,
              List.of(
                  new LanguageServer.Taken("north_gate_frame", 40),
                  new LanguageServer.Taken("south_gate_frame", 31),
                  new LanguageServer.Taken("service_window", 12)));
      var selection = new ElementSelection();
      var server =
          fakeLanguageServer(List.of(lost), List::of, "site.ae", List.of(), Optional.empty());
      var inspector =
          readingInspector(
              server,
              selection,
              (InspectorReplies)
                  (method, params) ->
                      new RecordedServe(Path.of(System.getProperty("studio.root"), "demo/serve"))
                          .request(method, params));
      var note =
          assertInstanceOf(
              org.assemblyengine.studio.ui.Prose.class,
              ExtensionUiFixture.named(inspector, "inspectorTakenCells"));
      selection.select("floor");
      inspector.setSize(360, 320);
      // The paragraph's height follows the width it was given, so a second pass settles it.
      layoutTree(inspector);
      layoutTree(inspector);
      var oneLine = Ui.small("Lost", "text-secondary").getPreferredSize().height;
      assertTrue(note.getHeight() >= 2 * oneLine, "wrapped to several lines: " + note.getHeight());
      assertTrue(note.getWidth() <= 360);
      assertEquals(note.getText(), note.getToolTipText());
      assertTrue(note.getText().contains("service_window (12 cells)"), note.getText());
      inspector.dispose();
    });
  }

  @Test
  void extensionSelectionFollowsEngineSolveFactsWithoutASecondInspectorLine() throws Exception {
    var element = new Element("grade", "earthwork", "earthworks", "grade.ae", 0, 2, null);
    var channel = new SolveFactsReplies();
    var lsp =
        fakeLanguageServer(element, null, "grade.ae", List.of(), Optional.of(channel.snapshot));
    var selection = new ElementSelection();
    var extension = selection.forExtension(lsp);
    var changes = new ArrayList<Workspace.Selected>();
    var registration = ExtensionUiFixture.edt(() -> extension.listen(changes::add));
    var inspector =
        ExtensionUiFixture.edt(() -> {
          StudioTheme.install(Theme.DARK);
          var panel = readingInspector(lsp, selection, channel);
          selection.select("grade");
          return panel;
        });
    record Expected(String wire, SolveState state) {}
    try {
      var expected =
          List.of(
              new Expected("absent", SolveState.ABSENT),
              new Expected("current", SolveState.CURRENT),
              new Expected("stale", SolveState.STALE),
              new Expected("invalid", SolveState.INVALID));
      for (var fact : expected) {
        SwingUtilities.invokeAndWait(() -> {
          channel.report(fact.wire());
          inspector.refresh();
        });
        SwingUtilities.invokeAndWait(() -> {
          assertFalse(
              components(inspector, JTextArea.class)
                  .anyMatch(c -> "elementSolveState".equals(c.getName())));
          assertEquals(
              Map.of("solved", fact.state()), extension.current().elements().getFirst().solved());
          assertEquals(extension.current(), changes.getLast());
        });
      }
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(
            List.of(
                Map.of(),
                Map.of("solved", SolveState.ABSENT),
                Map.of("solved", SolveState.CURRENT),
                Map.of("solved", SolveState.STALE),
                Map.of("solved", SolveState.INVALID)),
            changes.stream().map(value -> value.elements().getFirst().solved()).toList());
      });
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        registration.close();
        inspector.dispose();
      });
    }
  }

  private static final class SolveFactsReplies implements ServeChannel {
    private final String snapshot = "a".repeat(64);
    private String solveState = "absent";

    void report(String state) {
      solveState = state;
    }

    @Override
    public CompletableFuture<Object> request(String method, Map<String, Object> params) {
      var reply = new LinkedHashMap<>(retainedReply(snapshot));
      switch (method) {
        case "ae/workspace/members" -> {
          reply.put(
              "element", Map.of("name", "grade", "kind", "earthwork", "component", "earthworks"));
          reply.put("members", List.of());
          reply.put("solved", Map.of("solved", solveState));
        }
        case "ae/workspace/settings" -> reply.put("groups", List.of());
        default -> throw new AssertionError(method);
      }
      return CompletableFuture.completedFuture(reply);
    }

    @Override
    public boolean notify(String method, Map<String, Object> params, Object key) {
      throw new AssertionError(method);
    }

    @Override
    public Runnable subscribe(String method, Consumer<Map<String, Object>> listener) {
      throw new AssertionError(method);
    }
  }

  private static Map<String, Object> retainedReply(String snapshot) {
    return Map.of("compile", 1L, "snapshot", snapshot, "versions", Map.of(), "stale", false);
  }

  @Test
  void solvedFindingGetsAPlainTitleWithoutChangingTheEngineMessage() {
    String message =
        "The solved data for grade is stale.\nRun the solver again and accept its new result.";
    var finding =
        new Findings.Finding(
            "grade.ae", "error", "AE3005", "", "stale", message, "grade.ae:1:11", null);
    assertEquals(
        "The design or the ground changed since the last solve", FindingCopy.title(finding));
    assertTrue(FindingCopy.details(finding).contains(message), "Details keeps the exact message");
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void findingRefreshKeepsTheScrollAndADifferentElementStartsAtTheHeader(Theme theme)
      throws Exception {
    var scenario = ExtensionUiFixture.edt(() -> new FindingScrollScenario(theme));
    try {
      SwingUtilities.invokeAndWait(scenario::startScrolled);
      var pending = ExtensionUiFixture.edt(scenario::refreshWhileMembersArePending);
      scenario.deliverMembers(pending);
      SwingUtilities.invokeAndWait(scenario::assertScrollAndReturnToHeader);
      capture(scenario.inspector, "element-inspector-finding-scroll-" + theme.id() + ".png");
      SwingUtilities.invokeAndWait(scenario::assertFindingsAndSwitchElement);
    } finally {
      SwingUtilities.invokeAndWait(scenario.inspector::dispose);
    }
  }

  private static final class FindingScrollScenario {
    private static final Element CROSSING =
        new Element("crossing", "deck", "fixture.gate", "decks.ae", 0, 20, null);
    private static final Element STEEP =
        new Element("steep", "deck", "fixture.gate", "decks.ae", 26, 34, null);
    private static final int SCROLLED_Y = 80;

    private final RecordedServe recorded =
        new RecordedServe(Path.of(System.getProperty("studio.root"), "demo/serve"));
    private final ElementSelection selection = new ElementSelection();
    private final ElementInspector inspector;
    private Diagnostic finding;
    private CompletableFuture<Object> pendingMembers;
    private JViewport viewport;

    FindingScrollScenario(Theme theme) {
      StudioTheme.install(theme);
      var server =
          fakeLanguageServer(
              List.of(CROSSING, STEEP),
              () -> finding == null ? List.of() : List.of(finding),
              "decks.ae",
              List.of(),
              Optional.empty());
      inspector = readingInspector(server, selection, (InspectorReplies) this::request);
      // A long extension report supplies scroll room regardless of how many settings appear.
      inspector.extensionSection(
          "counts",
          "fixture.gate",
          "Counts",
          Ui.column(
              0,
              IntStream.range(1, 16)
                  .mapToObj(i -> Ui.label("Section " + i, "text-secondary"))
                  .toArray(Component[]::new)));
      selection.select(CROSSING.name());
    }

    private CompletableFuture<Object> request(String method, Map<String, Object> params) {
      return method.equals("ae/workspace/members") && pendingMembers != null
          ? pendingMembers
          : recorded.request(method, params);
    }

    void startScrolled() {
      inspector.setSize(360, 320);
      layoutTree(inspector);
      viewport = components(inspector, JScrollPane.class).findFirst().orElseThrow().getViewport();
      assertTrue(viewport.getViewSize().height - viewport.getExtentSize().height >= SCROLLED_Y);
      viewport.setViewPosition(new Point(0, SCROLLED_Y));
    }

    CompletableFuture<Object> refreshWhileMembersArePending() {
      pendingMembers = new CompletableFuture<>();
      finding =
          new Diagnostic("decks.ae", 0, 5, 13, 1, "AE3005", "crossing", "stale", "Solve again.");
      inspector.refresh();
      layoutTree(inspector);
      assertEquals(
          new Point(0, SCROLLED_Y), viewport.getViewPosition(), "While members are loading");
      return pendingMembers;
    }

    void deliverMembers(CompletableFuture<Object> pending) {
      var params =
          Map.<String, Object>of("path", "decks.ae", "start", Map.of("line", 0L, "character", 0L));
      // Complete off the EDT, as a language server reply would.
      pending.complete(recorded.request("ae/workspace/members", params).join());
    }

    void assertScrollAndReturnToHeader() {
      layoutTree(inspector);
      assertEquals(new Point(0, SCROLLED_Y), viewport.getViewPosition(), "After members arrive");
      viewport.setViewPosition(new Point());
      pendingMembers = null;
      inspector.refresh();
    }

    void assertFindingsAndSwitchElement() {
      assertEquals(new Point(), viewport.getViewPosition());
      for (String cause : Arrays.asList("stale", "absent", "invalid", null)) {
        finding =
            new Diagnostic("decks.ae", 0, 5, 13, 1, "AE3005", "crossing", cause, "Solve finding.");
        inspector.refresh();
        assertEquals(
            !"stale".equals(cause) && !"absent".equals(cause),
            inspector.firstFinding() != null,
            "AE3005 cause: " + cause);
      }
      viewport.setViewPosition(new Point(0, SCROLLED_Y));
      var pane = components(inspector, JScrollPane.class).findFirst().orElseThrow();
      var paneBounds = pane.getBounds();
      int contentWidth = viewport.getView().getWidth();
      selection.select(STEEP.name());
      layoutTree(inspector);
      assertEquals(new Point(), viewport.getViewPosition());
      // Choosing another element changes what the form shows, never where the form sits.
      assertEquals(paneBounds, pane.getBounds(), "The settings area keeps its frame");
      assertEquals(contentWidth, viewport.getView().getWidth(), "The form keeps its width");
    }
  }

  @FunctionalInterface
  private interface InspectorReplies extends ServeChannel {
    @Override
    default boolean notify(String method, Map<String, Object> params, Object key) {
      return false;
    }

    @Override
    default Runnable subscribe(String method, Consumer<Map<String, Object>> listener) {
      return () -> {};
    }
  }

  private static void capture(ElementInspector inspector, String name) throws Exception {
    var output = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
    Files.createDirectories(output);
    var image = new BufferedImage(360, 320, BufferedImage.TYPE_INT_RGB);
    SwingUtilities.invokeAndWait(() -> {
      inspector.setSize(image.getWidth(), image.getHeight());
      layoutTree(inspector);
      var graphics = image.createGraphics();
      inspector.printAll(graphics);
      graphics.dispose();
    });
    ImageIO.write(image, "png", output.resolve(name).toFile());
  }

  @Test
  void selectionAndEngineGatesRunTheirFixActions() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var element = new Element("site", "structure", "kernel", "site.ae", 0, 0, null);
      var delegate = fakeLanguageServer(element, null, "site.ae");
      var state = new LanguageServer.State[] {LanguageServer.State.READY};
      var canHelp = new boolean[] {true};
      var lsp =
          (LanguageServer)
              Proxy.newProxyInstance(
                  getClass().getClassLoader(),
                  new Class<?>[] {LanguageServer.class},
                  (proxy, method, args) ->
                      switch (method.getName()) {
                        case "state" -> state[0];
                        case "restartCanHelp" -> canHelp[0];
                        default -> method.invoke(delegate, args);
                      });
      var runs = new ArrayList<String>();
      var inspector =
          new ElementInspector(
              lsp, new SchematicView(), new ElementSelection(), null, null, runs::add);
      var fix =
          components(inspector, JButton.class)
              .filter(button -> "Go to element…".equals(button.getText()))
              .findFirst()
              .orElseThrow();
      assertTrue(fix.isVisible());
      assertEquals("Go to element…", fix.getText());
      fix.doClick();
      state[0] = LanguageServer.State.UNAVAILABLE;
      inspector.refresh();
      assertEquals("Choose engine…", fix.getText());
      fix.doClick();
      state[0] = LanguageServer.State.STOPPED;
      inspector.refresh();
      assertEquals("Restart engine", fix.getText());
      fix.doClick();
      assertEquals(List.of("go.element", "language.choose-engine", "language.restart"), runs);
      // An engine that refused what a restart can't change.
      canHelp[0] = false;
      inspector.refresh();
      assertFalse(fix.isVisible());
      assertTrue(
          components(inspector, javax.swing.text.JTextComponent.class)
                  .anyMatch(text -> text.getText().contains("element details can’t be shown"))
              || components(inspector, javax.swing.JLabel.class)
                  .anyMatch(label -> String.valueOf(label.getText()).contains("can’t be shown")));
      inspector.dispose();
    });
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void engineEmptyStatesOfferTheCorrectAction(Theme theme) throws Exception {
    var runs = new ArrayList<String>();
    var trusted = new boolean[] {false};
    var inspector =
        ExtensionUiFixture.edt(() -> {
          StudioTheme.install(theme);
          var delegate =
              fakeLanguageServer(
                  new Element("site", "structure", "kernel", "site.ae", 0, 0, null),
                  null,
                  "site.ae");
          var lsp =
              (LanguageServer)
                  Proxy.newProxyInstance(
                      getClass().getClassLoader(),
                      new Class<?>[] {LanguageServer.class},
                      (proxy, method, args) ->
                          method.getName().equals("state")
                              ? LanguageServer.State.UNAVAILABLE
                              : method.invoke(delegate, args));
          var panel =
              new ElementInspector(
                  lsp, new SchematicView(), new ElementSelection(), null, null, runs::add);
          panel.trustState(() -> trusted[0]);
          assertTrue(labelTexts(panel).contains("Site not trusted"));
          assertTrue(
              labelTexts(panel).stream()
                  .anyMatch(t -> t.contains("Trust this site before starting its engine.")));
          var button =
              components(panel, JButton.class)
                  .filter(b -> "language.trust".equals(b.getActionCommand()))
                  .findFirst()
                  .orElseThrow();
          assertTrue(button.isVisible());
          button.doClick(0);
          return panel;
        });
    capture(inspector, "inspector-untrusted-" + theme.id() + ".png");
    SwingUtilities.invokeAndWait(() -> {
      trusted[0] = true;
      inspector.refreshFromLanguage();
      assertTrue(labelTexts(inspector).contains("No engine chosen"));
      assertTrue(
          labelTexts(inspector).stream()
              .anyMatch(t -> t.contains("Choose an engine to see element details.")));
      var button =
          components(inspector, JButton.class)
              .filter(b -> "language.choose-engine".equals(b.getActionCommand()))
              .findFirst()
              .orElseThrow();
      assertTrue(button.isVisible());
      button.doClick(0);
      assertEquals(List.of("language.trust", "language.choose-engine"), runs);
    });
    capture(inspector, "inspector-no-engine-" + theme.id() + ".png");
    SwingUtilities.invokeAndWait(inspector::dispose);
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void elementCountsUseTheSingularUnitForEachSingleCell(Theme theme) throws Exception {
    var inspector =
        ExtensionUiFixture.edt(() -> {
          StudioTheme.install(theme);
          var element = new Element("grade", "earthwork", "earthworks", "grade.ae", 0, 2, null);
          var runs =
              List.of(
                  new LanguageServer.Run(64, 0, 0, 1, "write", "stone"),
                  new LanguageServer.Run(64, 0, 1, 1, "clear", "air"),
                  new LanguageServer.Run(64, 0, 2, 1, "adopt", "stone"));
          var selection = new ElementSelection();
          var panel =
              new ElementInspector(
                  fakeLanguageServer(element, null, "grade.ae", runs),
                  new SchematicView(),
                  selection);
          selection.select(element.name());
          return panel;
        });
    try {
      SwingUtilities.invokeAndWait(() ->
          assertTrue(
              placementFacts(inspector).contains("Writes 1 cell, clears 1 cell, adopts 1 cell.")));
      capture(inspector, "element-inspector-counts-" + theme.id() + ".png");
    } finally {
      SwingUtilities.invokeAndWait(inspector::dispose);
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void warningKeepsPlacementAndUsesTheSharedRepairMessage(Theme theme) throws Exception {
    var warning =
        new Diagnostic("grade.ae", 0, 0, 0, 2, "AE5007", "", "sets_no_cells", "Sets no cells.");
    var actions = new ArrayList<String>();
    var inspector =
        ExtensionUiFixture.edt(() -> {
          StudioTheme.install(theme);
          var element = new Element("grade", "earthwork", "earthworks", "grade.ae", 0, 2, null);
          var selection = new ElementSelection();
          var panel =
              new ElementInspector(
                  fakeLanguageServer(element, warning, "grade.ae"),
                  new SchematicView(),
                  selection,
                  null,
                  null,
                  actions::add);
          selection.select("grade");
          var finding = Findings.fromDiagnostic(warning);
          panel.showDesignMessage(
              new DesignMessagePanel(
                  new DesignMessage(
                      DesignMessage.Kind.WARNING,
                      "grade: " + FindingCopy.title(finding),
                      FindingCopy.details(finding),
                      new DesignMessage.Action(
                          "finding.go-to-setting",
                          "Go to setting",
                          () -> actions.add("finding.go-to-setting")))),
              false);
          return panel;
        });
    try {
      capture(inspector, "element-inspector-warning-" + theme.id() + ".png");
      SwingUtilities.invokeAndWait(() -> {
        assertFalse(placementFacts(inspector).contains("Writes 0"));
        assertEquals(warning, inspector.firstFinding());
        var action =
            assertInstanceOf(
                JButton.class, ExtensionUiFixture.named(inspector, "designMessageAction"));
        assertEquals("Go to setting", action.getText());
        var center =
            SwingUtilities.convertPoint(
                action, action.getWidth() / 2, action.getHeight() / 2, inspector);
        clickAt(inspector, center);
        assertEquals(List.of("finding.go-to-setting"), actions);
      });
    } finally {
      SwingUtilities.invokeAndWait(inspector::dispose);
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void siteSettingsUseTheSamePaneInset(Theme theme) throws Exception {
    var inspector =
        ExtensionUiFixture.edt(() -> {
          StudioTheme.install(theme);
          var root = Path.of(System.getProperty("studio.root", "."));
          var workspace = new WorkspaceClient(new RecordedServe(root.resolve("demo/serve")));
          var element = new Element("grade", "earthwork", "earthworks", "grade.ae", 0, 2, null);
          var panel =
              new ElementInspector(
                  fakeLanguageServer(element, null, "grade.ae"),
                  new SchematicView(),
                  new ElementSelection(),
                  workspace,
                  null,
                  action -> {});
          components(panel, JTabbedPane.class).findFirst().orElseThrow().setSelectedIndex(1);
          return panel;
        });
    try {
      capture(inspector, "inspector-site-settings-" + theme.id() + ".png");
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(
            components(inspector, JButton.class)
                .anyMatch(b -> "Add site setting…".equals(b.getText())));
        assertTrue(
            components(inspector, JTextField.class)
                .anyMatch(f -> "field-clearance".equals(f.getName()) && "3".equals(f.getText())));
        assertFalse(
            components(inspector, JTextField.class)
                .anyMatch(f -> "field-slope".equals(f.getName())));
      });
    } finally {
      SwingUtilities.invokeAndWait(inspector::dispose);
    }
  }

  @Test
  void longUntrustedFactsKeepTheirFullTextWithoutPushingTheHeaderToAnotherLine() throws Exception {
    var output = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
    Files.createDirectories(output);
    for (var theme : List.of(Theme.LIGHT, Theme.DARK, Theme.HIGH_CONTRAST)) {
      var captures = new BufferedImage[2];
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        var elementName = "bridge_" + "very_long_element_name_".repeat(5);
        var invalidPath = "nested/".repeat(24) + "bad\u0000name.ae";
        var element =
            new Element(
                elementName,
                "structure",
                "kernel",
                invalidPath,
                0,
                10,
                new LanguageServer.Box(0, 0, 0, 2, 3, 4));
        var conflictText = "element " + elementName + " <html> & literal message";
        var diagnostic =
            new Diagnostic(
                invalidPath, 0, 0, 0, 1, SchematicView.CONFLICT_CODE, "", "", conflictText);
        var lsp = fakeLanguageServer(element, diagnostic, invalidPath);
        var selection = new ElementSelection();
        var panel = new ElementInspector(lsp, new SchematicView(), selection);
        selection.select(elementName);

        var name = (JLabel) ExtensionUiFixture.named(panel, "inspectorElementName");
        var source = (JLabel) ExtensionUiFixture.named(panel, "inspectorElementSource");
        assertTrue(source.getToolTipText().contains(invalidPath));
        assertEquals(elementName, name.getAccessibleContext().getAccessibleName());

        var widths = List.of(320, 600, 320, 600);
        int preferredHeight = panel.getPreferredSize().height;
        for (int index = 0; index < widths.size(); index++) {
          int width = widths.get(index);
          panel.setSize(width, 300);
          layoutTree(panel);
          assertEquals(
              preferredHeight,
              panel.getPreferredSize().height,
              "detail height stays bounded through repeated resizes");
          assertTrue(name.getWidth() <= panel.getWidth());
          assertEquals(name.getY(), source.getY());
          assertEquals(name.getHeight(), source.getHeight());
          assertTrue(name.getWidth() > source.getWidth(), "The title has priority over the source");
          if (index < 2) {
            captures[index] = new BufferedImage(width, 300, BufferedImage.TYPE_INT_RGB);
            var graphics = captures[index].createGraphics();
            panel.printAll(graphics);
            graphics.dispose();
          }
        }
      });
      var widths = List.of(320, 600);
      for (int index = 0; index < widths.size(); index++) {
        ImageIO.write(
            captures[index],
            "png",
            output
                .resolve("element-inspector-" + theme.id() + "-" + widths.get(index) + ".png")
                .toFile());
      }
    }
  }

  @Test
  void rootAndEmptyPathsHaveReadableFallbacks() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      for (var path : List.of("/", "")) {
        var element =
            new Element(
                "site",
                "structure",
                "kernel",
                path,
                0,
                0,
                new LanguageServer.Box(0, 0, 0, 0, 0, 0));
        var selection = new ElementSelection();
        var inspector =
            new ElementInspector(
                fakeLanguageServer(element, null, path), new SchematicView(), selection);
        selection.select("site");
        var what =
            components(inspector, JLabel.class)
                .filter(label -> "inspectorElementSource".equals(label.getName()))
                .findFirst()
                .orElseThrow();
        assertTrue(what.getText().contains("· " + path + ":1"));
      }
    });
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void selectedElementFactsStayReadableAboveAContributedSection(Theme theme) throws Exception {
    var inspector =
        ExtensionUiFixture.edt(() -> {
          StudioTheme.install(theme);
          var element =
              new Element(
                  "sample",
                  "test_piece",
                  "fixture.test",
                  "piece.ae",
                  0,
                  7,
                  new LanguageServer.Box(2, 3, 4, 6, 5, 8));
          var selection = new ElementSelection();
          var panel =
              new ElementInspector(
                  fakeLanguageServer(element, null, "piece.ae"),
                  new SchematicView(),
                  selection,
                  null,
                  null,
                  action -> {});
          var section =
              Ui.column(
                  StudioTheme.px("space-8"),
                  Ui.label("Sample", "text-primary"),
                  Ui.label("Fitted elements", "text-secondary"),
                  Ui.label("Saved solution", "text-secondary"),
                  Ui.label("Cut: 1 cell", "text-secondary"),
                  Ui.label("Fill: 1 cell", "text-secondary"));
          panel.extensionSection("details", "fixture.test", "Test extension details", section);
          selection.select("sample");
          return panel;
        });
    try {
      ReviewScreenshotTest.shoot(
          "extension-inspector-selected", theme, inspector, new Dimension(500, 300));
      ExtensionUiFixture.edt(() -> {
        var heading =
            assertInstanceOf(
                JLabel.class,
                ExtensionUiFixture.named(inspector, "extension-inspector-heading-details"));
        String attribution = "From the Test extension";
        assertEquals("Test extension details", heading.getText());
        assertEquals(attribution, heading.getToolTipText());
        assertEquals(attribution, heading.getAccessibleContext().getAccessibleDescription());
        assertTrue(
            components(inspector, JLabel.class)
                .noneMatch(label -> "fixture.test".equals(label.getText())));
        for (var area : components(inspector, JTextArea.class).toList()) {
          if (area.getText().isBlank()) continue;
          assertTrue(
              area.getVisibleRect().height >= area.getFontMetrics(area.getFont()).getHeight(),
              area.getText() + " has at least one readable line");
        }
        return null;
      });
    } finally {
      ExtensionUiFixture.edt(() -> {
        inspector.dispose();
        return null;
      });
    }
  }

  @Test
  void findingWithoutSettingMovesToSourceRatherThanCallingASettingAction() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var element = new Element("grade", "cells", "kernel", "grade.ae", 0, 8, null);
      var diagnostic = new Diagnostic("grade.ae", 2, 2, 6, 1, "AE1", "", "", "Check the design.");
      var lsp = fakeLanguageServer(element, diagnostic, "grade.ae");
      var selection = new ElementSelection();
      selection.select("grade", Path.of("grade.ae"));
      var inspector = new ElementInspector(lsp, new SchematicView(), selection);
      var source = new AtomicReference<Diagnostic>();
      var messages =
          new DesignMessages(
              inspector,
              panel -> {},
              lsp,
              null,
              selection,
              (place, action) -> fail(action),
              name -> List.of(),
              (span, setting) -> fail("No solve stop"),
              finding -> source.set(finding.diagnostic()));
      messages.refresh();
      var action = (JButton) ExtensionUiFixture.named(inspector, "designMessageAction");
      assertEquals("Go to source", action.getText());
      assertEquals("finding.go-to-source", action.getActionCommand());
      action.doClick(0);
      assertEquals(diagnostic, source.get());
      assertEquals(Path.of("grade.ae"), selection.file());
      inspector.dispose();
    });
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void unaddressedSolveStopNamesAndKeepsTheSelectionAndFramesTheReportedBox(Theme theme)
      throws Exception {
    var panel =
        ExtensionUiFixture.edt(() -> {
          StudioTheme.install(theme);
          var element = new Element("grade", "cells", "kernel", "grade.ae", 0, 8, null);
          var lsp = fakeLanguageServer(element, null, "grade.ae");
          var selection = new ElementSelection();
          var file = Path.of("grade.ae");
          selection.select("grade", file);
          var inspector = new ElementInspector(lsp, new SchematicView(), selection);
          var point = new org.assemblyengine.studio.serve.Point(1, 2, 3);
          var bounds = new Span(point, point);
          var stop = new JobClient.Stop("raw reason", bounds, Optional.empty());
          var framed = new AtomicReference<Span>();
          new DesignMessages(
                  inspector,
                  view -> {},
                  lsp,
                  null,
                  selection,
                  (address, action) -> fail(action),
                  name -> List.of(new ReportedStop(stop, false, false)),
                  (span, setting) -> framed.set(span),
                  finding -> fail("No finding"))
              .refresh();
          var headline = (JTextArea) ExtensionUiFixture.named(inspector, "designMessageText");
          assertTrue(headline.getText().contains("grade"));
          assertFalse(headline.getText().contains("raw reason"));
          var action = (JButton) ExtensionUiFixture.named(inspector, "designMessageAction");
          assertEquals("Show in view", action.getText());
          action.doClick(0);
          assertEquals(bounds, framed.get());
          assertEquals(file, selection.file());
          return inspector;
        });
    capture(panel, "inspector-unaddressed-stop-" + theme.id() + ".png");
    SwingUtilities.invokeAndWait(() -> {
      var action = (JButton) ExtensionUiFixture.named(panel, "designMessageAction");
      assertEquals(action.getSize(), action.getVisibleRect().getSize());
      assertTrue(action.getWidth() >= action.getPreferredSize().width);
    });
    SwingUtilities.invokeAndWait(panel::dispose);
  }

  @Test
  void aStopSourceLinkKeepsItsReasonAndSubjectAndExpiresWithTheDesign() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var element = new Element("sample", "cells", "kernel", "piece.ae", 0, 8, null);
      var lsp = fakeLanguageServer(element, null, "piece.ae");
      var selection = new ElementSelection();
      var file = Path.of("piece.ae");
      selection.select("sample", file);
      var inspector = new ElementInspector(lsp, new SchematicView(), selection);
      var point = new org.assemblyengine.studio.serve.Point(1, 2, 3);
      var place =
          new StopPlace(file, new StopPlace.Point(2, 2), new StopPlace.Point(2, 4), "0".repeat(64));
      var stop =
          new JobClient.Stop(
              "Too wide",
              new Span(point, point),
              Optional.of(
                  new Jobs.Subject("sample", "rows", OptionalInt.of(1), Optional.of("width"))),
              Optional.of(place));
      var current = new AtomicReference<>(new ReportedStop(stop, true, false));
      var opened = new AtomicReference<ReportedStop>();
      var messages =
          new DesignMessages(
              inspector,
              view -> {},
              lsp,
              null,
              selection,
              (address, action) -> fail(action),
              name -> List.of(current.get()),
              (span, setting) -> {},
              finding -> fail("No finding"));
      messages.onStopSource(opened::set);
      messages.refresh();
      var panel = components(inspector, DesignMessagePanel.class).findFirst().orElseThrow();
      panel.toggleDetails();
      var link =
          components(panel, AbstractButton.class)
              .filter(button -> DesignMessages.GO_TO_SOURCE.equals(button.getActionCommand()))
              .findFirst()
              .orElseThrow();
      assertTrue(link.getToolTipText().contains(stop.reason()));
      link.doClick(0);
      assertEquals(current.get(), opened.get());
      current.set(new ReportedStop(stop, true, true));
      messages.refresh();
      assertTrue(
          components(inspector, AbstractButton.class)
              .noneMatch(button -> DesignMessages.GO_TO_SOURCE.equals(button.getActionCommand())));
      inspector.dispose();
    });
  }

  @Test
  void saysWhyThereIsNothingToShow() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var element =
          new Element(
              "site",
              "structure",
              "kernel",
              "site.ae",
              0,
              0,
              new LanguageServer.Box(0, 0, 0, 0, 0, 0));
      var selection = new ElementSelection();
      var inspector =
          new ElementInspector(
              fakeLanguageServer(element, null, "site.ae"), new SchematicView(), selection);
      assertNull(inspector.shownElement());
      assertTrue(labelTexts(inspector).contains("No element selected"));
      assertTrue(
          components(inspector, JLabel.class)
              .anyMatch(label ->
                  "Select an element to see its settings, cells and findings."
                      .equals(label.getAccessibleContext().getAccessibleName())));

      selection.select("site");
      assertEquals("site", inspector.shownElement());

      selection.select("gone");
      assertNull(inspector.shownElement());
      assertTrue(labelTexts(inspector).contains("Element not found"));
      assertTrue(
          components(inspector, JLabel.class)
              .anyMatch(label ->
                  "The engine does not list gone."
                      .equals(label.getAccessibleContext().getAccessibleName())));

      selection.select(null);
      assertNull(inspector.shownElement());
      assertTrue(labelTexts(inspector).contains("No element selected"));
    });
  }

  @Test
  void emptyInspectorUsesPreviewWordingBelowTheNativeHeaderInEveryTheme() throws Exception {
    var output = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
    Files.createDirectories(output);
    for (var theme : Theme.values()) {
      var image = new BufferedImage(320, 500, BufferedImage.TYPE_INT_ARGB);
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        var element =
            new Element(
                "site",
                "structure",
                "kernel",
                "site.ae",
                0,
                0,
                new LanguageServer.Box(0, 0, 0, 0, 0, 0));
        var actionsRun = new ArrayList<String>();
        var inspector =
            new ElementInspector(
                fakeLanguageServer(element, null, "site.ae"),
                new SchematicView(),
                new ElementSelection(),
                null,
                null,
                actionsRun::add);
        var goToElement =
            components(inspector, JButton.class)
                .filter(button -> "Go to element…".equals(button.getText()))
                .findFirst()
                .orElseThrow();
        assertTrue(goToElement.isVisible());
        goToElement.doClick();
        assertEquals(List.of("go.element"), actionsRun);
        inspector.hideTitle();
        var host = new JPanel(new BorderLayout());
        host.add(Ui.toolHeader("Inspector"), BorderLayout.NORTH);
        host.add(inspector, BorderLayout.CENTER);
        host.setSize(320, 500);
        layoutTree(host);
        var reason =
            components(inspector, JLabel.class)
                .filter(label ->
                    "Select an element to see its settings, cells and findings."
                        .equals(label.getAccessibleContext().getAccessibleName()))
                .findFirst()
                .orElseThrow();
        var insets = reason.getInsets();
        assertTrue(reason.getWidth() > insets.left + insets.right);
        assertTrue(
            reason.getHeight() - insets.top - insets.bottom
                >= reason.getFontMetrics(reason.getFont()).getHeight());
        var graphics = image.createGraphics();
        host.printAll(graphics);
        graphics.dispose();
        inspector.dispose();
      });
      ImageIO.write(
          image,
          "png",
          output.resolve("element-inspector-empty-native-" + theme.id() + ".png").toFile());
    }
  }

  /// The state line shows only while it holds a section, and each id names one section.
  @Test
  void removingTheLastStateSectionHidesTheStateLineAndADuplicateIdIsRefused() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var element = new Element("site", "structure", "kernel", "site.ae", 0, 0, null);
      var selection = new ElementSelection();
      var inspector =
          new ElementInspector(
              fakeLanguageServer(element, null, "site.ae"), new SchematicView(), selection);
      selection.select("site");
      var stateLine = ExtensionUiFixture.named(inspector, "inspectorStateLine");
      var first =
          inspector.extensionSection("first", "fixture.test", "First", new JLabel("First"), true);
      var second =
          inspector.extensionSection(
              "second", "fixture.test", "Second", new JLabel("Second"), true);
      assertTrue(stateLine.isVisible());
      assertThrows(
          IllegalArgumentException.class,
          () -> inspector.extensionSection("first", "fixture.test", "Again", new JLabel(), true));
      first.close();
      assertTrue(stateLine.isVisible(), "one section is left");
      second.close();
      assertFalse(stateLine.isVisible());
      first.close();
      assertFalse(stateLine.isVisible());
      inspector.dispose();
    });
  }

  @Test
  void stopsFollowingTheSelectionWhenDisposed() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var element =
          new Element(
              "site",
              "structure",
              "kernel",
              "site.ae",
              0,
              0,
              new LanguageServer.Box(0, 0, 0, 0, 0, 0));
      var selection = new ElementSelection();
      var inspector =
          new ElementInspector(
              fakeLanguageServer(element, null, "site.ae"), new SchematicView(), selection);
      inspector.dispose();
      selection.select("site");
      assertNull(inspector.shownElement());
    });
  }

  public static JComponent earthworkExample(String state) {
    return earthworkExample(state, new ElementShapes(), new SchematicView(), null);
  }

  private static ElementInspector earthworkExample(
      String name, ElementShapes shapes, SchematicView slice, HandleLayer handles) {
    var state = EarthworkState.from(name);
    var fixture = earthworkFixture(state);
    var lsp = earthworkLanguageServer(state, fixture.kind);
    var selected = new ElementSelection();
    var ref = new AtomicReference<ElementInspector>();
    var inspector =
        new ElementInspector(
            lsp,
            slice,
            selected,
            new WorkspaceClient(earthworkReplies(fixture)),
            (edit, done) -> {
              throw new AssertionError("Unexpected earthwork edit");
            },
            id -> ref.get().runFormAction(id));
    ref.set(inspector);
    inspector.presentationProvider(fixture);
    inspector.configureGripFocus(() -> null);
    showEarthworkSolveSection(inspector, state == EarthworkState.STOPPED);
    wireEarthworkShapes(inspector, shapes, handles, fixture, state);
    inspector.configureShapes(shapes, new ScreenshotShapeDrawing());
    selected.select("east_hill");
    if (state == EarthworkState.STOPPED) showStoppedPadMessage(inspector);
    inspector.hideTitle();
    return inspector;
  }

  private enum EarthworkState {
    STANDARD,
    EMPTY,
    HELP,
    LOCKED,
    DENSE,
    INHERITED_INTERVAL,
    ELEMENT_SELECTED,
    PAD_SELECTED,
    LANDFORM_POINTS,
    STOPPED,
    CUT_SLOPE_SELECTED;

    static EarthworkState from(String name) {
      return switch (name) {
        case "empty" -> EMPTY;
        case "help" -> HELP;
        case "locked" -> LOCKED;
        case "density" -> DENSE;
        case "override" -> INHERITED_INTERVAL;
        case "strip-none" -> ELEMENT_SELECTED;
        case "strip-pad" -> PAD_SELECTED;
        case "strip-points" -> LANDFORM_POINTS;
        case "strip-stop" -> STOPPED;
        case "strip-override" -> CUT_SLOPE_SELECTED;
        default -> STANDARD;
      };
    }
  }

  private static EarthworkFixture earthworkFixture(EarthworkState state) {
    boolean landform = state == EarthworkState.HELP || state == EarthworkState.LANDFORM_POINTS;
    var fixture = new EarthworkFixture(state == EarthworkState.EMPTY, landform);
    if (state == EarthworkState.INHERITED_INTERVAL) fixture.inheritBenchInterval(6);
    if (!landform) {
      fixture.inheritCutSlope();
      fixture.padFootprint();
    }
    if (state == EarthworkState.DENSE) {
      fixture.inspectorDensity();
      fixture.fitLandform("berm");
    }
    if (state == EarthworkState.LANDFORM_POINTS) fixture.longPointName();
    return fixture;
  }

  private static LanguageServer earthworkLanguageServer(EarthworkState state, String kind) {
    String path = state == EarthworkState.LOCKED ? ".ae/libraries/earthworks/grade.ae" : "grade.ae";
    var element = new Element("east_hill", kind, "earthworks", path, 0, 20, null);
    var elements =
        state == EarthworkState.DENSE
            ? List.of(element, new Element("berm", "landform", "earthworks", "berm.ae", 0, 0, null))
            : List.of(element);
    return fakeLanguageServer(elements, List::of, path, List.of(), Optional.empty());
  }

  private static InspectorReplies earthworkReplies(EarthworkFixture fixture) {
    return (method, params) ->
        CompletableFuture.completedFuture(
            switch (method) {
              case "ae/workspace/members" -> fixture.reply();
              case "ae/workspace/settings" -> {
                var reply = new LinkedHashMap<>(retainedReply("0".repeat(64)));
                reply.put("groups", List.of());
                yield reply;
              }
              default -> throw new AssertionError(method);
            });
  }

  private static void showEarthworkSolveSection(ElementInspector inspector, boolean stopped) {
    inspector.extensionSection(
        "earthworks-form-fixture",
        "earthworks",
        "Earthworks",
        Ui.row(
            StudioTheme.px("space-6"),
            Ui.label(
                stopped ? "Solve stopped" : "Solved", stopped ? "warning-text" : "text-primary"),
            Ui.small(
                stopped ? "Last solve: Cut 0 · Fill 20 cells" : "Cut 0",
                stopped ? "text-secondary" : "earth-cut"),
            stopped ? Ui.small("", "text-secondary") : Ui.small("Fill 20 cells", "earth-fill"),
            Buttons.secondary("Solve", Buttons.Height.COMPACT)),
        true);
  }

  private static void wireEarthworkShapes(
      ElementInspector inspector,
      ElementShapes shapes,
      HandleLayer handles,
      EarthworkFixture fixture,
      EarthworkState state) {
    // In the combined view the handle layer owns the shared shape model.
    if (handles != null) {
      inspector.onMembers(reply -> {
        if (reply == null) handles.show(null, null, true);
        else handles.show(reply.target(), reply.members(), reply.readOnly());
      });
      return;
    }
    inspector.onMembers(reply -> {
      if (reply == null) return;
      shapes.rebuild(
          reply.members(),
          (member, singular) ->
              singular ? fixture.member(member).singularLabel() : fixture.member(member).label());
      switch (state) {
        case ELEMENT_SELECTED -> shapes.select(null, inspector);
        case PAD_SELECTED, STOPPED -> shapes.select(new ShapeId("pads", 0, "box"), inspector);
        case CUT_SLOPE_SELECTED -> shapes.select(new ShapeId("cut_slope", -1, null), inspector);
        default -> {}
      }
    });
  }

  private static void showStoppedPadMessage(ElementInspector inspector) {
    inspector.showDesignMessage(
        new DesignMessagePanel(
            new DesignMessage(
                DesignMessage.Kind.STOP,
                "Pad 1 is above the ground the area can reach.",
                "collision: minimum Y -59 exceeds maximum Y -61",
                new DesignMessage.Action(
                    "inspector.pickLevel",
                    "Pick pad level",
                    () ->
                        inspector.runAddressAction(
                            new ShapeId("pads", 0, "level"), "inspector.pickLevel")))),
        true);
  }

  private static final class ScreenshotShapeDrawing implements ShapeDrawing {
    @Override
    public void redraw(ShapeId id) {
      throw new AssertionError("Unexpected redraw: " + id);
    }

    @Override
    public void add(String member) {
      throw new AssertionError("Unexpected shape addition: " + member);
    }

    @Override
    public String pickReason(ShapeId id) {
      return null;
    }

    @Override
    public String addReason(String member) {
      return null;
    }

    @Override
    public void pickLevel(LevelId id) {
      throw new AssertionError("Unexpected level pick: " + id);
    }

    @Override
    public String pickLevelReason(LevelId id) {
      return null;
    }

    @Override
    public void changeHeight(ShapeId id) {}

    @Override
    public String changeHeightReason(ShapeId id) {
      return null;
    }

    @Override
    public void addPoint(ShapeId id) {}

    @Override
    public String addPointReason(ShapeId id) {
      return null;
    }
  }

  @Test
  void realOutsideAreasStopDoesNotOfferACollectionAsARepair() throws Exception {
    // Captured from ae solve grade on the Earthworks fixture with Area 1 min Y at -61.
    var event =
        Json.object(
            Json.parse(
                """
                {"event":"refused","findings":[{"cause":"stopped","code":"AE8026","message":"The solve for grade cannot finish: stopped.","name":"grade"}],"result":{"edit":null,"files":[],"job":"4178d9d1080467903c67a299dc657b3a497b94f10ecbd9f6d352cf5a1c47afed","outcome":"stopped","refused":null,"report":{"stops":[{"box":{"max":[5,-63,5],"min":[5,-63,5]},"reason":"The terrain change is outside Areas.","subject":{"element":"grade","member":"areas"}}],"summary":"The terrain change is outside Areas."}}}
                """));
    // CLI writes refused:null; the serve result omits that optional field.
    var wireResult = Json.object(event.get("result"));
    wireResult.remove("refused");
    var channel =
        (ServeChannel)
            Proxy.newProxyInstance(
                ServeChannel.class.getClassLoader(),
                new Class<?>[] {ServeChannel.class},
                (proxy, method, args) -> CompletableFuture.completedFuture(wireResult));
    var result =
        new JobClient(channel)
            .result("4178d9d1080467903c67a299dc657b3a497b94f10ecbd9f6d352cf5a1c47afed")
            .get(5, TimeUnit.SECONDS);
    var areas =
        new Member("areas", MemberType.RECORDS, false, List.of(), List.of(), Optional.empty());
    var members =
        new WorkspaceClient.Members(
            null,
            new WorkspaceClient.ElementRef("grade", "earthwork", "earthworks"),
            List.of(areas),
            Map.of(),
            Map.of(),
            List.of());
    var stop = result.report().stops().getFirst();
    assertEquals("The terrain change is outside Areas.", stop.reason());
    assertEquals("areas", stop.subject().orElseThrow().member());
    assertNull(DesignMessages.stopAddress("grade", members, stop).part());
  }

  @Test
  void realAreaFloorStopGoesToTheAddressedBox() throws Exception {
    assertRealStopGoesToAreaBox(
        """
        {"event":"refused","findings":[{"cause":"stopped","code":"AE8026","message":"The solve for grade cannot finish: stopped.","name":"grade"}],"result":{"edit":null,"files":[],"job":"f6bef98ea1c393431e1d89eb9472d704ed42d97e3c259be601b53fe0ddcb82fb","outcome":"stopped","refused":null,"report":{"stops":[{"box":{"max":[5,-63,5],"min":[5,-63,5]},"reason":"The terrain change at Y -63 is below Area 1, which starts at Y -61.","subject":{"element":"grade","field":"box","member":"areas","row":0}}],"summary":"The terrain change at Y -63 is below Area 1, which starts at Y -61."}}}
        """,
        "f6bef98ea1c393431e1d89eb9472d704ed42d97e3c259be601b53fe0ddcb82fb");
  }

  @Test
  void realRetiredWriteBelowTheAreaFloorGoesToTheAddressedBox() throws Exception {
    // Captured from ae solve grade on the fixture after Pad 1 moved to X 4 at the ground level -61
    // and Area 1's min Y rose to -61. The new solution writes nothing, so the stop comes from
    // restoring the saved solution's writes at Y -63, the other way a solve refuses a write.
    assertRealStopGoesToAreaBox(
        """
        {"event":"refused","findings":[{"cause":"stopped","code":"AE8026","message":"The solve for grade cannot finish: stopped.","name":"grade"}],"result":{"edit":null,"files":[],"job":"6983052e4addd2eaadb88bdf67dfca6c79b961417a0da22adceb91c0da623fce","outcome":"stopped","refused":null,"report":{"stops":[{"box":{"max":[5,-63,5],"min":[5,-63,5]},"reason":"The terrain change at Y -63 is below Area 1, which starts at Y -61. Details: history write outside areas or inside keep/protection.","subject":{"element":"grade","field":"box","member":"areas","row":0}}],"summary":"The terrain change at Y -63 is below Area 1, which starts at Y -61. Details: history write outside areas or inside keep/protection."}}}
        """,
        "6983052e4addd2eaadb88bdf67dfca6c79b961417a0da22adceb91c0da623fce");
  }

  private static void assertRealStopGoesToAreaBox(String cliEvent, String job) throws Exception {
    var event = Json.object(Json.parse(cliEvent));
    var wireResult = Json.object(event.get("result"));
    wireResult.remove("refused");
    var channel =
        (ServeChannel)
            Proxy.newProxyInstance(
                ServeChannel.class.getClassLoader(),
                new Class<?>[] {ServeChannel.class},
                (proxy, method, args) -> CompletableFuture.completedFuture(wireResult));
    var stop =
        new JobClient(channel).result(job).get(5, TimeUnit.SECONDS).report().stops().getFirst();
    assertEquals(
        "The terrain change at Y -63 is below Area 1, which starts at Y -61. At 5, -63, 5.",
        JobReport.stopSummary("Area 1", stop, true));
    var box =
        new MemberValue.BoxValue(
            new Span(
                new org.assemblyengine.studio.serve.Point(4, -61, 4),
                new org.assemblyengine.studio.serve.Point(10, -56, 10)));
    var areas =
        new Member(
            "areas",
            MemberType.RECORDS,
            false,
            List.of(),
            List.of(new Member.Field("box", MemberType.BOX, true, List.of())),
            Optional.of(
                new Member.Written(
                    new MemberValue.RecordsValue(List.of(Map.of("box", box))), null)));
    var members =
        new WorkspaceClient.Members(
            null,
            new WorkspaceClient.ElementRef("grade", "earthwork", "earthworks"),
            List.of(areas),
            Map.of(),
            Map.of(),
            List.of());
    var address = DesignMessages.stopAddress("grade", members, stop);
    assertEquals(new ElementShapes.ShapeId("areas", 0, "box"), address.part());
    var selected = new AtomicReference<DesignAddress>();
    var actionId = new AtomicReference<String>();
    var messages =
        new DesignMessages(
            null,
            null,
            null,
            null,
            null,
            (target, id) -> {
              selected.set(target);
              actionId.set(id);
            },
            null,
            null,
            null);
    var repair = messages.repair(members, address);
    assertEquals("Go to setting", repair.label());
    repair.run().run();
    assertEquals(address, selected.get());
    assertEquals(DesignMessages.GO_TO_SETTING, actionId.get());
  }

  @Test
  void stopAddressedToAFitsRowNamesTheReferencedElement() {
    var fits =
        new Member(
            "fits",
            MemberType.ELEMENTS,
            false,
            List.of(),
            List.of(),
            Optional.of(
                new Member.Written(
                    new MemberValue.ElementsValue(List.of("berm", "bern", "")), null)));
    var reply =
        new WorkspaceClient.Members(
            null,
            new WorkspaceClient.ElementRef("grade", "earthwork", "earthworks"),
            List.of(fits),
            Map.of(),
            Map.of(),
            List.of());
    var point = new org.assemblyengine.studio.serve.Point(4, -61, 6);
    var rowNames = List.of("berm", "bern (no such element)", "Fit 3");
    for (int row = 0; row < rowNames.size(); row++) {
      var stop =
          new JobClient.Stop(
              "The connection leaves the work area.",
              new Span(point, point),
              Optional.of(
                  new Jobs.Subject("grade", "fits", OptionalInt.of(row), Optional.empty())));
      var address = DesignMessages.stopAddress("grade", reply, stop);
      assertEquals(new ElementShapes.ShapeId("fits", row, null), address.part());
      String name = MemberNames.address(reply, address.part(), "berm"::equals);
      assertEquals(rowNames.get(row), name);
      assertEquals(
          name + " could not be solved here. At 4, -61, 6.",
          JobReport.stopSummary(name, stop, false));
    }
  }

  @Test
  void realMouseHitsOnRowChildrenKeepTheirGripsAcrossSliceAndMemberRefresh() throws Exception {
    var shapes = new ElementShapes();
    var preview =
        ExtensionUiFixture.edt(() -> {
          StudioTheme.install(Theme.DARK);
          return new View3dPane(new SwitchingScene(null), s -> {});
        });
    var handles =
        ExtensionUiFixture.edt(
            () -> new HandleLayer(preview, shapes, p -> "", (n, v, g, d) -> fail()));
    var inspector =
        ExtensionUiFixture.edt(
            () -> earthworkExample("summary", shapes, preview.sliceView(), handles));
    try {
      SwingUtilities.invokeAndWait(() -> {
        inspector.setSize(420, 400);
        layoutTree(inspector);
        var area = new ElementShapes.ShapeId("areas", 0, "box");
        var pad = new ElementShapes.ShapeId("pads", 0, "box");
        var row = (JPanel) ExtensionUiFixture.named(inspector, "shape-areas-0-box");
        var name = ExtensionUiFixture.named(row, "shape-summary-name");
        var size =
            components(row, JLabel.class)
                .filter(l -> "7×9×7".equals(l.getText()))
                .findFirst()
                .orElseThrow();
        var start =
            components(row, JLabel.class)
                .filter(l -> l.getText().startsWith("from "))
                .findFirst()
                .orElseThrow();
        for (var point :
            List.of(
                SwingUtilities.convertPoint(
                    name, name.getWidth() / 2, name.getHeight() / 2, inspector),
                SwingUtilities.convertPoint(
                    name, name.getWidth() / 2, name.getHeight() - 2, inspector),
                SwingUtilities.convertPoint(
                    size, size.getWidth() / 2, size.getHeight() / 2, inspector),
                SwingUtilities.convertPoint(
                    start, start.getWidth() / 2, start.getHeight() / 2, inspector),
                SwingUtilities.convertPoint(
                    row, row.getWidth() - 1, name.getHeight() / 2, inspector))) {
          shapes.select(pad, preview);
          clickAt(inspector, point);
          assertEquals(Optional.of(area), shapes.current(), "Hit at " + point);
          assertNotNull(ExtensionUiFixture.named(row, "Area 1 Max X"));
        }
        var expanded = ExtensionUiFixture.named(inspector, "shape-areas-0-box");
        assertTrue(expanded.isFocusable());
        KeyboardFocusManager.getCurrentKeyboardFocusManager()
            .redispatchEvent(expanded, new FocusEvent(expanded, FocusEvent.FOCUS_GAINED));
        assertEquals(Optional.of(area), shapes.current());
        preview.setMode(ViewMode.PLAN);
        preview.sliceView().setLayerY(-62);
        inspector.refresh();
        assertEquals(
            "Focus a grip in the preview first.",
            handles.unavailableReason("handles.next"),
            "The current shape still has grips during a same-source refresh");
        var hint = (JTextArea) ExtensionUiFixture.named(preview, "previewGripHint");
        assertTrue(hint.isVisible(), "The floating hint is still available for the current shape");
      });
      SwingUtilities.invokeAndWait(() ->
          assertEquals(
              "Focus a grip in the preview first.", handles.unavailableReason("handles.next")));
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        inspector.dispose();
        preview.close();
      });
    }
  }

  private static void clickAt(Container root, java.awt.Point point) {
    var hit = SwingUtilities.getDeepestComponentAt(root, point.x, point.y);
    assertNotNull(hit);
    var local = SwingUtilities.convertPoint(root, point, hit);
    for (int type :
        List.of(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED, MouseEvent.MOUSE_CLICKED)) {
      hit.dispatchEvent(
          new MouseEvent(
              hit,
              type,
              System.currentTimeMillis(),
              type == MouseEvent.MOUSE_PRESSED ? MouseEvent.BUTTON1_DOWN_MASK : 0,
              local.x,
              local.y,
              1,
              false,
              MouseEvent.BUTTON1));
    }
  }

  private static String placementFacts(ElementInspector inspector) {
    var title = ExtensionUiFixture.named(inspector, "inspectorElementName");
    return title.getAccessibleContext().getAccessibleDescription();
  }

  private static List<String> labelTexts(Component component) {
    return components(component, JLabel.class).map(JLabel::getText).toList();
  }

  private static LanguageServer fakeLanguageServer(
      Element element, Diagnostic diagnostic, String versionedPath) {
    return fakeLanguageServer(element, diagnostic, versionedPath, List.of());
  }

  private static LanguageServer fakeLanguageServer(
      Element element, Diagnostic diagnostic, String versionedPath, List<LanguageServer.Run> runs) {
    return fakeLanguageServer(element, diagnostic, versionedPath, runs, Optional.empty());
  }

  private static LanguageServer fakeLanguageServer(
      Element element,
      Diagnostic diagnostic,
      String versionedPath,
      List<LanguageServer.Run> runs,
      Optional<String> snapshot) {
    return fakeLanguageServer(
        List.of(element),
        () -> diagnostic == null ? List.of() : List.of(diagnostic),
        versionedPath,
        runs,
        snapshot);
  }

  private static LanguageServer fakeLanguageServer(
      List<Element> elements,
      Supplier<List<Diagnostic>> diagnostics,
      String versionedPath,
      List<LanguageServer.Run> runs,
      Optional<String> snapshot) {
    return (LanguageServer)
        Proxy.newProxyInstance(
            LanguageServer.class.getClassLoader(),
            new Class<?>[] {LanguageServer.class},
            (proxy, method, args) ->
                switch (method.getName()) {
                  case "state" -> LanguageServer.State.READY;
                  case "elementsSnapshot" -> snapshot;
                  case "connectionGeneration", "elementsRevision", "designCheckRevision" -> 0L;
                  case "fileVersions" -> Map.of(versionedPath, 1);
                  case "checkingDesign" -> false;
                  case "elements" -> elements;
                  case "components" ->
                      List.of(new LanguageServer.Component("kernel", "1.0", "kernel"));
                  case "elementCells" ->
                      Optional.of(
                          new ElementCells(
                              elements.getFirst().name(), Map.of(versionedPath, 1), runs));
                  case "diagnostics" -> diagnostics.get();
                  case "toString" -> "test language server";
                  default -> throw new AssertionError("Unexpected language server call: " + method);
                });
  }

  private static <T extends Component> Stream<T> components(Component component, Class<T> type) {
    var self = type.isInstance(component) ? Stream.of(type.cast(component)) : Stream.<T>empty();
    if (component instanceof Container container) {
      return Stream.concat(
          self, Stream.of(container.getComponents()).flatMap(child -> components(child, type)));
    }
    return self;
  }

  private static void layoutTree(Container parent) {
    parent.doLayout();
    for (var child : parent.getComponents()) {
      if (child instanceof Container container) {
        layoutTree(container);
      }
    }
  }
}
