package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.nio.file.Path;
import java.util.stream.Stream;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.dock.DockArea;
import org.assemblyengine.studio.workspace.preview.PreviewTestHooks;
import org.junit.jupiter.api.Test;

class WorkspaceNavigationTest {
  private static final Path ROOT = Path.of(System.getProperty("studio.root", "."));

  @Test
  void validNavigationStillOpensTheSourceAndInvalidLocationsReportInStatus() throws Exception {
    var viewRef = new WorkspaceView[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      viewRef[0] = new WorkspaceView(DemoSite.open(ROOT.resolve("demo/sites/neotrains-east")));
    });
    WorkspaceTestSupport.awaitLoaded(viewRef[0]);

    SwingUtilities.invokeAndWait(() -> {
      var view = viewRef[0];
      view.goTo(diagnostic("plots/approach.ae", 4, 5, 18));
      assertEquals("plots/approach.ae:5", view.caretPlace());

      for (var diagnostic : invalidDiagnostics().toList()) {
        view.goTo(diagnostic);
        assertEquals("plots/approach.ae:5", view.caretPlace());
        assertFalse(view.statusBar().message().isEmpty());
      }
      view.dispose();
    });
  }

  @Test
  void findingPreviewActionReportsCurrentLimitAndRecovers() throws Exception {
    var site = DemoSite.open(ROOT.resolve("demo/sites/neotrains-east"));
    var ref = new WorkspaceView[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      ref[0] = new WorkspaceView(site);
    });
    WorkspaceTestSupport.awaitLoaded(ref[0]);
    SwingUtilities.invokeAndWait(() -> {
      var view = ref[0];
      var dock =
          descendants(view)
              .filter(DockArea.class::isInstance)
              .map(DockArea.class::cast)
              .findFirst()
              .orElseThrow();
      var elements =
          java.util.List.of(
              new org.assemblyengine.studio.lsp.LanguageServer.Element(
                  "a", "k", "c", "site.ae", 0, 0, null),
              new org.assemblyengine.studio.lsp.LanguageServer.Element(
                  "b", "k", "c", "site.ae", 0, 0, null));
      var hit = new org.assemblyengine.studio.lsp.LanguageServer.Run(0, 0, 0, 1, "write", "stone");
      var miss = new org.assemblyengine.studio.lsp.LanguageServer.Run(0, 1, 0, 1, "write", "stone");
      var many = new java.util.ArrayList<org.assemblyengine.studio.lsp.LanguageServer.Run>();
      many.add(hit);
      many.addAll(java.util.Collections.nCopies(PreviewTestHooks.RUN_LIMIT - 1, miss));
      var cells = java.util.Map.of("a", java.util.List.of(hit), "b", java.util.List.copyOf(many));
      var lsp =
          (org.assemblyengine.studio.lsp.LanguageServer)
              java.lang.reflect.Proxy.newProxyInstance(
                  getClass().getClassLoader(),
                  new Class<?>[] {org.assemblyengine.studio.lsp.LanguageServer.class},
                  (proxy, method, args) ->
                      switch (method.getName()) {
                        case "elements" -> elements;
                        case "catalog" -> java.util.Optional.empty();
                        case "elementCells" ->
                            java.util.Optional.of(
                                new org.assemblyengine.studio.lsp.LanguageServer.ElementCells(
                                    (String) args[0], java.util.Map.of(), cells.get(args[0])));
                        default -> throw new AssertionError(method.getName());
                      });
      var snapshot = PreviewTestHooks.collect(lsp, elements);
      assertEquals("LIMIT_EXCEEDED", snapshot.status());
      PreviewTestHooks.useSite(
          view.previewData(), snapshot, org.assemblyengine.studio.schematic.Overlaps.limited());
      var caret = view.caretPlace();
      view.showConflict("a");
      assertEquals(caret, view.caretPlace());
      assertFalse(view.statusBar().message().isEmpty());
      var small = java.util.Map.of("a", java.util.List.of(hit), "b", java.util.List.of(hit));
      PreviewTestHooks.useSite(
          view.previewData(),
          PreviewTestHooks.complete(elements, small),
          org.assemblyengine.studio.schematic.Overlaps.of(small, java.util.List.of("a")));
      view.showConflict("a");
      assertFalse(dock.bottomExpanded());
      assertEquals("a", view.previewSlice().selected());
      assertTrue(view.statusBar().message().isEmpty());
      view.showConflict("missing");
      assertFalse(dock.bottomExpanded());
      assertTrue(
          labels(view)
              .map(JLabel::getText)
              .anyMatch("Conflict is not available in the current preview."::equals));
      site.demoLsp().setState(org.assemblyengine.studio.lsp.LanguageServer.State.STOPPED);
      view.showConflict("a");
      assertFalse(dock.bottomExpanded());
      assertTrue(view.statusBar().hasAction("engine.settings"));
      view.dispose();
    });
  }

  private static Stream<Component> descendants(Component component) {
    if (component instanceof Container container) {
      return Stream.concat(
          Stream.of(component),
          Stream.of(container.getComponents()).flatMap(WorkspaceNavigationTest::descendants));
    }
    return Stream.of(component);
  }

  private static Stream<Diagnostic> invalidDiagnostics() {
    return Stream.of(
        diagnostic("plots/east.ae", -1, 0, 0),
        diagnostic("plots/east.ae", 0, -1, 0),
        diagnostic("plots/east.ae", 0, 8, 7),
        diagnostic("plots/east.ae", 999999, 0, 0),
        diagnostic("plots/east.ae", 0, 999999, 999999),
        diagnostic("plots/east.ae", 0, 0, 999999),
        diagnostic("plots/east.ae", Integer.MAX_VALUE, 0, 0),
        diagnostic("bad\u0000path.ae", 0, 0, 0));
  }

  private static Diagnostic diagnostic(String file, int line, int start, int end) {
    return new Diagnostic(file, line, start, end, 1, "AE1000", "", "", "");
  }

  private static Stream<JLabel> labels(Component component) {
    var self = component instanceof JLabel label ? Stream.of(label) : Stream.<JLabel>empty();
    if (component instanceof Container container) {
      return Stream.concat(
          self, Stream.of(container.getComponents()).flatMap(WorkspaceNavigationTest::labels));
    }
    return self;
  }
}
