package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionWorkspace.PendingCatalog.FAILED;
import static org.assemblyengine.studio.workspace.ExtensionWorkspace.PendingCatalog.LOADING;
import static org.assemblyengine.studio.workspace.ExtensionWorkspace.SolveControl.OPTIONS;
import static org.assemblyengine.studio.workspace.ExtensionWorkspace.SolveControl.SOLVE;
import static org.assemblyengine.studio.workspace.ExtensionWorkspace.SolveEngine.READY;
import static org.assemblyengine.studio.workspace.ExtensionWorkspace.SolveEngine.STARTING;
import static org.assemblyengine.studio.workspace.ExtensionWorkspace.SolveEngine.UNAVAILABLE;
import static org.assemblyengine.studio.workspace.ExtensionWorkspace.missingSolveReason;
import static org.assemblyengine.studio.workspace.review.ReviewTestHooks.proposals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.Component;
import java.awt.Container;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;
import javax.swing.AbstractButton;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JMenu;
import javax.swing.JMenuBar;
import javax.swing.JMenuItem;
import javax.swing.JTabbedPane;
import javax.swing.event.MenuEvent;
import org.assemblyengine.studio.EarthworksSite;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.CommandPaletteTest;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.actions.SiteActions;
import org.assemblyengine.studio.actions.StudioAction;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.ProfileSource;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.checkpoint.FileChange;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.demo.RecordedServe;
import org.assemblyengine.studio.extensions.ModuleContext;
import org.assemblyengine.studio.lsp.EngineWaits;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.serve.JobClient;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.InspectorViewTest;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.dock.PaneRegion;
import org.assemblyengine.studio.workspace.site.ElementSelection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(30)
class ExtensionContributionsTest {
  private static final Duration ENGINE_WAIT = Duration.ofSeconds(20);
  private static final Path WORLD_PIECE = Path.of("bay/piece.ae");
  private static final String WORLD_SAMPLE = "bay.sample";
  private static final String NO_OPTIONS = "Studio has no solve options for sample.";
  private static final String ELEMENT_LOADING =
      "Loading sample. Solve is offered when it has loaded.";
  private static final LanguageServer.Element SAMPLE =
      new LanguageServer.Element("sample", "test_piece", "fixture.test", "piece.ae", 0, 12, null);

  @TempDir Path temporary;

  @Test
  void catalogueIncludesRealTestExtension() throws Exception {
    auditCatalogue(null);
  }

  @Test
  void aProfileNamedAsInTheDesignFollowsTheWorldSelection() throws Exception {
    var engine = TestEngine.runtime().resolve("ae");
    assumeTrue(Files.isExecutable(engine));
    var view = ExtensionUiFixture.openWorld(temporary, Theme.DARK, engine).view();
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      ExtensionUiFixture.edt(() -> {
        var context = view.extensionSession().loadedModules().getFirst().context();
        context.profile(
            "section",
            new ProfileSource() {
              @Override
              public Optional<String> element() {
                return Optional.of("sample");
              }

              @Override
              public List<Line> lines() {
                return List.of(new Line("Section", List.of(new Point(0, 1), new Point(9, 1))));
              }

              @Override
              public Registration listen(Runnable changed) {
                return () -> {};
              }
            });
        view.view3dPane().selectElement(WORLD_SAMPLE);
        view.run("scene.mode-profile");
        return null;
      });
      var readout = ExtensionUiFixture.edt(() -> view.view3dPane().readoutText());
      assertTrue(readout.contains("2 profile lines, 1 band, 4 markers."), readout);
    } finally {
      ExtensionUiFixture.edt(() -> {
        view.dispose();
        return null;
      });
    }
  }

  @Test
  void liveTestExtensionReportsSolveOptionsAfterEngineIsReady() throws Exception {
    var engine = TestEngine.runtime().resolve("ae");
    assumeTrue(Files.isExecutable(engine));
    var opened = ExtensionUiFixture.openWorld(temporary, Theme.DARK, engine);
    var view = opened.view();
    var language = opened.site().lsp();
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      ExtensionUiFixture.edt(() -> {
        view.editorPanel().open(WORLD_PIECE);
        return null;
      });
      EngineWaits.await(
          language,
          () ->
              language.elements().stream()
                  .anyMatch(e ->
                      e.name().equals(WORLD_SAMPLE) && e.component().equals(SAMPLE.component())),
          ENGINE_WAIT,
          () -> "The engine did not publish " + WORLD_SAMPLE);
      ExtensionUiFixture.edt(() -> {
        view.reveal(WORLD_SAMPLE);
        return null;
      });
      assertTrue(
          WorkspaceStateTestSupport.await(
              view,
              ENGINE_WAIT,
              () -> !ExtensionUiFixture.edt(view.extensionHost()::solveElementLoading)),
          () -> "Sample members did not load: " + language.diagnostics());
      var solvers = new JobClient(ServeChannel.over(language)).list().get(10, TimeUnit.SECONDS);
      assertSampleSolverOwnership(view, solvers);
      assertTrue(
          WorkspaceStateTestSupport.await(
              view,
              ENGINE_WAIT,
              () ->
                  ExtensionUiFixture.edt(() -> {
                    var reason = view.unavailableReason("solve.options");
                    return reason == null || !reason.startsWith("Loading solve options");
                  })),
          () ->
              "Studio didn’t finish loading solve options. Engine: "
                  + language.state()
                  + ", solvers: "
                  + solvers);
      assertEquals(
          "Studio has no solve options for bay.sample.",
          ExtensionUiFixture.edt(() -> view.unavailableReason("solve.options")),
          "engine=" + language.state() + ", solvers=" + solvers);
      var noStudioSolve = "The extension doesn’t offer Solve in Studio for bay.sample.";
      assertEquals(
          noStudioSolve,
          ExtensionUiFixture.edt(() -> view.unavailableReason("solve.last-element")));
      var solveButton =
          assertInstanceOf(
              JButton.class,
              ExtensionUiFixture.edt(() -> ExtensionUiFixture.named(view, "workspaceSolve")));
      assertFalse(ExtensionUiFixture.edt(solveButton::isEnabled));
      assertNull(ExtensionUiFixture.edt(() -> solveButton.getClientProperty("studio.actionId")));
      assertEquals(
          "Needs solve. " + noStudioSolve, ExtensionUiFixture.edt(solveButton::getToolTipText));
      ExtensionUiFixture.edt(() -> {
        assertPublishedTestExtensionDetail(view);
        return null;
      });
    } finally {
      ExtensionUiFixture.edt(() -> {
        view.dispose();
        return null;
      });
    }
  }

  private static void assertPublishedTestExtensionDetail(WorkspaceView view) {
    var module = view.extensionSession().loadedModules().getFirst().context();
    module.publishSolveStatus(
        Optional.of(
            new Contributions.SolveStatus(
                WORLD_SAMPLE,
                Contributions.SolveStanding.NEEDS_SOLVE,
                Optional.empty(),
                Optional.of("greet"),
                Optional.empty())));
    module.refreshActionAvailability();
    var menu = SolveOwnershipLiveTest.keyboardSolveOptions(view);
    var details = assertInstanceOf(JMenuItem.class, menu.getComponent(0));
    assertEquals(
        "extension.fixture.test.action.greet", details.getClientProperty("studio.actionId"));
    assertEquals("Greet from test extension (fixture.test)", details.getText());
    assertTrue(details.isEnabled());
    var undo = assertInstanceOf(JMenuItem.class, menu.getComponent(1));
    assertEquals("edit.undo-workspace-edit", undo.getClientProperty("studio.actionId"));
    assertFalse(undo.isEnabled());
    details.doClick(0);
    var activity =
        assertInstanceOf(
            JLabel.class,
            ExtensionUiFixture.named(view.elementInspector(), "fixture.test.activity"));
    assertEquals("Action invocations: 1", activity.getText());
  }

  private static void assertSampleSolverOwnership(
      WorkspaceView view, List<JobClient.Solver> solvers) throws Exception {
    assertTrue(
        solvers.contains(new JobClient.Solver("fixture.test", "trace", List.of("test_piece"))));
    assertTrue(
        solvers.contains(new JobClient.Solver("fixture.test", "link", List.of("test_link"))));
    ExtensionUiFixture.edt(() -> {
      var selected = view.elementInspector().currentMembers();
      assertEquals(WORLD_PIECE.toString(), selected.target().path());
      var element = selected.members().element();
      assertEquals(WORLD_SAMPLE, element.name());
      assertEquals(SAMPLE.kind(), element.kind());
      assertEquals(SAMPLE.component(), element.component());
      var module =
          view.extensionSession().loadedModules().stream()
              .filter(item -> item.name().equals(element.component()))
              .findFirst()
              .orElseThrow();
      assertTrue(view.siteActions().has(ModuleContext.actionId(element.component(), "greet")));
      assertTrue(module.context().solveStatus().isEmpty());
      return null;
    });
  }

  @Test
  void solveReasonsDistinguishSelectionSolverAndEngineWithRealModule() throws Exception {
    var opened = ExtensionUiFixture.open(temporary, Theme.DARK);
    try {
      ExtensionUiFixture.edt(() -> {
        var module =
            opened.view().extensionSession().loadedModules().stream()
                .filter(item -> item.name().equals("fixture.test"))
                .findFirst()
                .orElseThrow();
        assertTrue(module.context().solveStatus().isEmpty());
        return null;
      });
      var recordings = TestEngine.projectRoot().resolve("fixtures/test-extension/recordings");
      var solvers = new JobClient(new RecordedServe(recordings)).list().get(10, TimeUnit.SECONDS);
      assertSelectionAndSolverReasons(solvers);
      assertEngineAndCatalogFailureReasons();
    } finally {
      ExtensionUiFixture.edt(() -> {
        opened.view().dispose();
        return null;
      });
    }
  }

  private static void assertSelectionAndSolverReasons(List<JobClient.Solver> solvers) {
    var other =
        new LanguageServer.Element("other", "other_kind", "fixture.test", "piece.ae", 0, 1, null);
    var foreign =
        new LanguageServer.Element("foreign", "test_piece", "earthworks", "piece.ae", 0, 1, null);
    assertEquals(
        ElementSelection.SELECT_TO_SOLVE,
        missingSolveReason(READY, null, null, solvers, LOADING, OPTIONS));
    assertEquals(
        ELEMENT_LOADING, missingSolveReason(READY, SAMPLE.name(), null, solvers, LOADING, OPTIONS));
    assertEquals(
        "Loading solve options for sample.",
        missingSolveReason(READY, SAMPLE.name(), SAMPLE, null, LOADING, OPTIONS));
    assertEquals(
        "There is nothing to solve for other (other_kind).",
        missingSolveReason(READY, other.name(), other, solvers, LOADING, OPTIONS));
    assertEquals(
        "There is nothing to solve for foreign (test_piece).",
        missingSolveReason(READY, foreign.name(), foreign, solvers, LOADING, OPTIONS),
        "Matching the kind alone must not cross component namespaces");
    assertEquals(
        NO_OPTIONS, missingSolveReason(READY, SAMPLE.name(), SAMPLE, solvers, LOADING, OPTIONS));
  }

  private static void assertEngineAndCatalogFailureReasons() {
    assertEquals(
        "The engine is starting.", missingSolveReason(STARTING, null, null, null, LOADING, SOLVE));
    assertEquals(
        "The engine is starting.",
        missingSolveReason(STARTING, SAMPLE.name(), SAMPLE, null, FAILED, OPTIONS));
    assertEquals(
        "Studio couldn’t load solve options for sample.",
        missingSolveReason(READY, SAMPLE.name(), SAMPLE, null, FAILED, OPTIONS));
    assertEquals(
        ELEMENT_LOADING,
        missingSolveReason(UNAVAILABLE, SAMPLE.name(), null, null, LOADING, SOLVE));
    assertEquals(
        "The engine is not ready.",
        missingSolveReason(UNAVAILABLE, SAMPLE.name(), SAMPLE, null, FAILED, SOLVE));
  }

  @Test
  void catalogueIncludesRealTestAndEarthworksModules() throws Exception {
    var component = EarthworksSite.component();
    assumeTrue(component.isPresent(), "Earthworks component is not installed");
    auditCatalogue(component.orElseThrow());
  }

  private void auditCatalogue(EarthworksSite.Component component) throws Exception {
    var opened =
        ExtensionUiFixture.open(temporary, Theme.DARK, component == null ? null : component.jar());
    var view = opened.view();
    try {
      ExtensionUiFixture.edt(() -> {
        var modules = view.extensionSession().loadedModules();
        var names = modules.stream().map(module -> module.name()).toList();
        assertTrue(names.contains("fixture.test"), names.toString());
        assertTrue(view.siteActions().has("extension.fixture.test.action.greet"));
        if (component != null) {
          var earthworks =
              modules.stream().filter(module -> module.name().equals("earthworks")).findFirst();
          assertTrue(earthworks.isPresent(), names.toString());
          assertEquals("sha256:" + component.sha256(), earthworks.orElseThrow().fingerprint());
          assertTrue(view.siteActions().has("extension.earthworks.action.solve"));
        }
        var paneAction =
            view.siteActions().actions().stream()
                .filter(action -> action.id().equals("extension.fixture.test.pane.status"))
                .findFirst()
                .orElseThrow();
        assertEquals("Go to test extension (Test)", paneAction.name());
        var rows = CommandPaletteTest.auditWorkspaceRegistry(view);
        assertTrue(rows.stream().anyMatch(row -> row.contains("Test extension")));
        if (component != null)
          assertTrue(rows.stream().anyMatch(row -> row.contains("Earthworks extension")));
        if (System.getenv("STUDIO_CATALOGUE_AUDIT") != null) {
          System.out.println("CATALOGUE_BEGIN");
          rows.forEach(System.out::println);
          System.out.println("CATALOGUE_END");
        }
        view.dispose();
        for (var module : modules) {
          assertTrue(module.context().isClosed(), module.name());
          assertTrue(
              view.siteActions().actions().stream()
                  .noneMatch(action -> action.id().startsWith("extension." + module.name() + ".")),
              module.name());
        }
        return null;
      });
    } finally {
      ExtensionUiFixture.edt(() -> {
        view.dispose();
        return null;
      });
    }
  }

  @Test
  void paletteOnlyActionsInEachGroupBuildWorkspaceSurfacesAndRunWithoutAKey() throws Exception {
    var opened = ExtensionUiFixture.open(temporary, Theme.DARK);
    var view = opened.view();
    try {
      ExtensionUiFixture.edt(() -> {
        var executed = new ArrayList<String>();
        var groups =
            Actions.all().stream()
                .map(action -> action.id().substring(0, action.id().indexOf('.')))
                .distinct()
                .toList();
        for (String group : groups) {
          String id = group + ".palette-only-test";
          view.siteActions()
              .register(
                  SiteActions.SiteAction.of(id, "Test action: " + group, () -> executed.add(id)));
        }
        String menuId = "view.menu-without-key-test";
        view.siteActions()
            .register(
                SiteActions.SiteAction.of(menuId, "Test action in View", () -> executed.add(menuId))
                    .inMenu("View"));
        assertNull(Actions.get("handles.open-design-file").keyStroke());
        view.setSize(1280, 900);
        layoutTree(view);
        assertNotNull(ExtensionUiFixture.named(view.elementInspector(), "inspectorSelectionStrip"));
        assertNotNull(ExtensionUiFixture.named(view.view3dPane(), "previewGripStatus"));
        InspectorViewTest.assertGripSurfaceBuildsWithoutAKey();
        assertNotNull(
            ExtensionUiFixture.named(
                view.workspaceToolbar().previewTools(),
                "extension-action-" + ExtensionPresentation.actionId("fixture.test", "greet")));
        var menus = MenuBars.build(view);
        var viewMenu =
            IntStream.range(0, menus.getMenuCount())
                .mapToObj(menus::getMenu)
                .filter(menu -> menu.getText().equals("View"))
                .findFirst()
                .orElseThrow();
        var menuAction =
            IntStream.range(0, viewMenu.getItemCount())
                .mapToObj(viewMenu::getItem)
                .filter(Objects::nonNull)
                .filter(item -> item.getText().equals("Test action in View"))
                .findFirst()
                .orElseThrow();
        assertNull(menuAction.getAccelerator());
        for (String group : groups)
          // A real site offers no Demo group action, so Find action leaves it out.
          if (!group.equals("demo"))
            CommandPaletteTest.chooseWithoutShortcut(view, group + ".palette-only-test");
        assertEquals(
            groups.stream()
                // A real site cannot run the Demo group's actions.
                .filter(group -> !group.equals("demo"))
                .map(group -> group + ".palette-only-test")
                .toList(),
            executed);
        return null;
      });
    } finally {
      ExtensionUiFixture.edt(() -> {
        view.dispose();
        return null;
      });
    }
  }

  private static void layoutTree(Container container) {
    container.doLayout();
    for (var child : container.getComponents())
      if (child instanceof Container nested) layoutTree(nested);
  }

  @Test
  void realFixtureUsesPaneActionInspectorAndToolbarRegistriesAndReleasesThemOnClose()
      throws Exception {
    var opened = ExtensionUiFixture.open(temporary, Theme.DARK);
    var view = opened.view();
    try {
      ExtensionUiFixture.edt(() -> {
        ModuleContext context = view.extensionSession().loadedModules().getFirst().context();
        String action = ExtensionPresentation.actionId("fixture.test", "greet");
        String paneId = "extension.fixture.test.status";
        String paneAction = ExtensionPresentation.paneActionId("fixture.test", "status");
        assertTrue(view.siteActions().has(action));
        var registered =
            view.siteActions().actions().stream()
                .filter(item -> item.id().equals(action))
                .findFirst()
                .orElseThrow();
        assertEquals(StudioAction.WorldEffect.NONE, registered.worldEffect());
        assertNull(registered.mac());
        assertNull(registered.other());
        assertNull(view.unavailableReason(action));
        assertTrue(view.view3dPane().hasExtensionProfiles());
        assertNull(view.unavailableReason("scene.mode-profile"));
        view.run("scene.mode-profile");
        assertEquals(ViewMode.PROFILE, view.view3dPane().mode());
        var pane = view.extensionPanes().find(paneId);
        assertNotNull(pane);
        assertEquals(PaneRegion.RIGHT, pane.region());
        assertNotNull(ExtensionUiFixture.named(view.elementInspector(), "fixture.test.activity"));
        assertNotNull(ExtensionUiFixture.named(view.view3dPane(), "extension-action-" + action));
        JMenu viewMenu = viewMenu(MenuBars.build(view));
        for (var listener : viewMenu.getMenuListeners())
          listener.menuSelected(new MenuEvent(viewMenu));
        var paneItems = new ArrayList<JMenuItem>();
        for (Component component : viewMenu.getMenuComponents()) {
          if (component instanceof JMenuItem item
              && paneAction.equals(item.getClientProperty("studio.actionId"))) {
            paneItems.add(item);
          }
        }
        assertEquals(1, paneItems.size(), "View menu must list the registered pane exactly once");
        assertTrue(paneItems.getFirst().isEnabled());
        paneItems.getFirst().doClick();
        assertTrue(view.dockHost().isOpen(paneId));
        assertTrue(selectedInTabs(pane.component()));
        view.run(action);
        var status = (JLabel) ExtensionUiFixture.named(pane.component(), "fixture.test.status");
        assertEquals("Action invoked 1", status.getText());
        view.dispose();
        assertTrue(context.actions().isEmpty());
        assertTrue(context.panes().isEmpty());
        assertTrue(context.toolbarGroups().isEmpty());
        assertTrue(context.inspectorSections().isEmpty());
        assertTrue(context.overlays().isEmpty());
        assertTrue(context.profiles().isEmpty());
        assertFalse(view.view3dPane().hasExtensionProfiles());
        assertTrue(view.siteActions().actions().isEmpty());
        assertTrue(
            view.extensionPanes().panes().stream()
                .noneMatch(item -> item.id().startsWith("extension.")));
        assertNull(ExtensionUiFixture.named(view.elementInspector(), "fixture.test.activity"));
        assertNull(ExtensionUiFixture.named(view.view3dPane(), "extension-action-" + action));
        return null;
      });
    } finally {
      ExtensionUiFixture.edt(() -> {
        view.dispose();
        return null;
      });
    }
  }

  @Test
  void moduleReadsTheLiveOpenDesignBufferAndFallsBackToDiskWhenItCloses() throws Exception {
    var opened = ExtensionUiFixture.open(temporary, Theme.DARK);
    var view = opened.view();
    var file = Path.of("site.ae");
    var disk = Files.readString(opened.site().root().resolve(file));
    try {
      var files =
          ExtensionUiFixture.edt(
              () -> view.extensionSession().loadedModules().getFirst().context().siteFiles());
      assertTrue(
          WorkspaceStateTestSupport.await(
              view,
              Duration.ofSeconds(5),
              () -> ExtensionUiFixture.edt(() -> file.equals(view.editorPanel().currentFile()))),
          "The design file did not open.");
      assertEquals(disk, files.readDesignText("site.ae"));
      var next = disk + "\n# unsaved drawing\n";
      ExtensionUiFixture.edt(() -> {
        ExtensionUiFixture.currentEditor(view.editorPanel()).setText(next);
        return null;
      });
      assertEquals(next, files.readDesignText("site.ae", next.length()));
      assertEquals(disk, Files.readString(opened.site().root().resolve(file)));
      ExtensionUiFixture.edt(() -> {
        ExtensionUiFixture.currentEditor(view.editorPanel()).setText(disk);
        assertTrue(view.editorPanel().closeCurrent());
        return null;
      });
      var newDisk =
          Files.writeString(opened.site().root().resolve(file), disk + "\n# saved text\n");
      assertEquals(Files.readString(newDisk), files.readDesignText("site.ae"));
    } finally {
      ExtensionUiFixture.edt(() -> {
        view.dispose();
        return null;
      });
    }
  }

  @Test
  void lockedModuleStoreAppearsInReviewAndRejectRestoresOnlyItsScope() throws Exception {
    var opened = ExtensionUiFixture.open(temporary, Theme.DARK);
    var view = opened.view();
    try {
      var context =
          ExtensionUiFixture.edt(
              () -> view.extensionSession().loadedModules().getFirst().context());
      ExtensionUiFixture.edt(() -> {
        for (var invalid :
            List.of(
                ".ae/components", ".ae/../outside", ".ae/fixture.test/sub", ".ae/FIXTURE.TEST")) {
          assertThrows(IllegalArgumentException.class, () -> context.checkpointStore(invalid));
        }
        return null;
      });
      var store = Files.createDirectories(opened.site().root().resolve(".ae/fixture.test"));
      var existing = Files.writeString(store.resolve("result.json"), "{}");
      var sibling = Files.writeString(store.resolveSibling("other.json"), "original");
      var proposal = ExtensionUiFixture.edt(() -> proposals(view.proposals()).proposal());
      assertNotNull(proposal);
      proposal.start(Optional.empty());

      Files.writeString(existing, "{\"solved\":true}");
      var added = Files.writeString(store.resolve("new.json"), "{}");
      Files.writeString(sibling, "untracked");
      var files = proposal.review(Optional.empty(), "").files();
      assertEquals(
          List.of(".ae/fixture.test/new.json", ".ae/fixture.test/result.json"),
          files.stream().map(file -> file.path()).toList());
      var diff = files.getLast();
      assertEquals(FileChange.Kind.CHANGED, diff.kind());
      assertEquals("{}", diff.before());
      assertEquals("{\"solved\":true}", diff.after());
      ExtensionUiFixture.edt(() -> {
        context.close();
        return null;
      });

      proposal.reject();
      assertEquals("{}", Files.readString(existing));
      assertFalse(Files.exists(added));
      assertEquals("untracked", Files.readString(sibling));

      proposal.start(Optional.empty());
      Files.writeString(existing, "not covered after module close");
      assertTrue(proposal.review(Optional.empty(), "").files().isEmpty());
      proposal.reject();
      assertEquals("not covered after module close", Files.readString(existing));
    } finally {
      ExtensionUiFixture.edt(() -> {
        view.dispose();
        return null;
      });
    }
  }

  @Test
  void liveActionsAndGroupsFollowRegistrationAndAvailability() throws Exception {
    var opened = ExtensionUiFixture.open(temporary, Theme.LIGHT);
    var view = opened.view();
    ModuleContext extra =
        ExtensionUiFixture.edt(() -> ExtensionUiFixture.extra(opened, "fixture.inspection"));
    try {
      ExtensionUiFixture.edt(() -> {
        var heard = new AtomicInteger();
        var unavailable = new AtomicReference<String>();
        var registration =
            extra.action(
                new Contributions.Action(
                    "inspect",
                    "Inspect extension data",
                    "Inspect the selected element.",
                    Optional.of("inspect"),
                    Optional.empty(),
                    () -> Optional.ofNullable(unavailable.get()),
                    heard::incrementAndGet));
        extra.toolbar(
            new Contributions.ToolbarGroup("tools", "Inspection tools", List.of("inspect")));
        String primary = ExtensionPresentation.actionId("fixture.test", "greet");
        String secondary = ExtensionPresentation.actionId("fixture.inspection", "inspect");
        assertNotNull(ExtensionUiFixture.named(view.view3dPane(), "extension-action-" + primary));
        ((AbstractButton)
                ExtensionUiFixture.named(view.view3dPane(), "extension-action-" + secondary))
            .doClick();
        assertEquals(1, heard.get());
        String buttonId = "extension-action-" + secondary;
        var button = ExtensionUiFixture.named(view.view3dPane(), buttonId);
        assertNotNull(button);
        assertTrue(button.isVisible());
        unavailable.set("Choose a design file.");
        assertTrue(button.isVisible());
        extra.refreshActionAvailability();
        assertSame(button, ExtensionUiFixture.named(view.view3dPane(), buttonId));
        assertTrue(button.isVisible());
        assertTrue(button.isEnabled());
        assertEquals(
            "Inspect extension data\nChoose a design file.",
            ((JComponent) button).getToolTipText());
        ((AbstractButton) button).doClick();
        assertEquals(1, heard.get());
        unavailable.set(null);
        extra.refreshActionAvailability();
        ((AbstractButton) button).doClick();
        assertEquals(2, heard.get());
        assertTrue(button.isVisible());
        assertNotNull(ExtensionUiFixture.named(view.view3dPane(), "extension-action-" + primary));
        registration.close();
        assertFalse(view.siteActions().has(secondary));
        assertNull(ExtensionUiFixture.named(view.view3dPane(), "extension-action-" + secondary));
        extra.close();
        assertThrows(IllegalStateException.class, extra::refreshActionAvailability);
        assertNotNull(ExtensionUiFixture.named(view.view3dPane(), "extension-action-" + primary));
        return null;
      });
    } finally {
      ExtensionUiFixture.edt(() -> {
        extra.close();
        view.dispose();
        return null;
      });
    }
  }

  @Test
  void usingAModuleWithoutAToolbarLeavesOtherGroupsInPlace() throws Exception {
    var opened = ExtensionUiFixture.open(temporary, Theme.DARK);
    var view = opened.view();
    ModuleContext extra =
        ExtensionUiFixture.edt(() -> ExtensionUiFixture.extra(opened, "fixture.inspection"));
    try {
      ExtensionUiFixture.edt(() -> {
        var heard = new AtomicInteger();
        extra.action(
            new Contributions.Action(
                "inspect",
                "Inspect extension data",
                "Inspect the selected element.",
                Optional.of("inspect"),
                Optional.empty(),
                Optional::empty,
                heard::incrementAndGet));
        view.run(ExtensionPresentation.actionId("fixture.inspection", "inspect"));
        assertEquals(1, heard.get());
        assertNotNull(
            ExtensionUiFixture.named(
                view.view3dPane(),
                "extension-action-" + ExtensionPresentation.actionId("fixture.test", "greet")));
        return null;
      });
    } finally {
      ExtensionUiFixture.edt(() -> {
        extra.close();
        view.dispose();
        return null;
      });
    }
  }

  @Test
  void selectingAnElementKeepsEveryExtensionButtonInPlace() throws Exception {
    var opened = ExtensionUiFixture.open(temporary, Theme.DARK);
    var view = opened.view();
    var recorded =
        DemoSite.open(Path.of(System.getProperty("studio.root"), "demo/sites/neotrains-east"));
    var element = recorded.lsp().elements().getFirst();
    var selected = new ElementSelection();
    var presentation =
        ExtensionUiFixture.edt(() ->
            new ExtensionPresentation(
                view.extensionPlaces(),
                view,
                view::refreshExtensionAvailability,
                selected,
                recorded.lsp()));
    var primary =
        ExtensionUiFixture.edt(
            () -> ExtensionUiFixture.extra(opened, element.component(), presentation));
    var secondary =
        ExtensionUiFixture.edt(
            () -> ExtensionUiFixture.extra(opened, "fixture.secondary", presentation));
    try {
      ExtensionUiFixture.edt(() -> {
        for (var context : List.of(primary, secondary)) {
          var count = new AtomicInteger();
          context.action(
              new Contributions.Action(
                  "inspect",
                  "Inspect component",
                  "Inspect the selected element.",
                  Optional.of("inspect"),
                  Optional.empty(),
                  Optional::empty,
                  count::incrementAndGet));
          context.toolbar(
              new Contributions.ToolbarGroup("tools", "Component tools", List.of("inspect")));
        }
        String first = ExtensionPresentation.actionId(element.component(), "inspect");
        String second = ExtensionPresentation.actionId("fixture.secondary", "inspect");
        var button = ExtensionUiFixture.named(view.view3dPane(), "extension-action-" + first);
        assertNotNull(button);
        view.run(second);
        assertNotNull(ExtensionUiFixture.named(view.view3dPane(), "extension-action-" + second));
        selected.select(element.name());
        assertSame(
            button, ExtensionUiFixture.named(view.view3dPane(), "extension-action-" + first));
        view.run(second);
        assertNotNull(ExtensionUiFixture.named(view.view3dPane(), "extension-action-" + first));
        selected.select(null);
        assertNotNull(ExtensionUiFixture.named(view.view3dPane(), "extension-action-" + second));
        return null;
      });
    } finally {
      ExtensionUiFixture.edt(() -> {
        primary.close();
        secondary.close();
        presentation.close();
        selected.dispose();
        recorded.lsp().close();
        view.dispose();
        return null;
      });
    }
  }

  private static JMenu viewMenu(JMenuBar bar) {
    for (int index = 0; index < bar.getMenuCount(); index++) {
      JMenu menu = bar.getMenu(index);
      if (menu != null && menu.getText().equals("View")) return menu;
    }
    throw new AssertionError("Missing View menu");
  }

  private static boolean selectedInTabs(Component component) {
    for (Component child = component, parent = child.getParent();
        parent != null;
        child = parent, parent = parent.getParent()) {
      if (parent instanceof JTabbedPane tabs && tabs.getSelectedComponent() != child) return false;
    }
    return true;
  }
}
