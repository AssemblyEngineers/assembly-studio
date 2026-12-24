package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import javax.swing.JLabel;
import org.assemblyengine.studio.kits.FakeKitEngine;
import org.assemblyengine.studio.lsp.DesignState;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.workspace.editor.TabTitle;
import org.assemblyengine.studio.workspace.plan.PlanSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// What a finding in a kit's own file does. It refuses nothing (R-LSP-180), and it still shows.
class KitFindingsTest {
  @TempDir Path temporary;

  @Test
  void anErrorInAKitStopsNoPlanSolveOrPreviewAndAnErrorInADesignStillDoes() {
    var engine = new FakeKitEngine();
    var server = engine.server();
    engine.diagnostics(List.of(error("data/kits/spare.aekit")));

    var facts = DesignState.site(server, false);
    var state = new DesignState(facts);
    assertFalse(PlanSource.hasErrors(server));
    assertEquals(0, facts.errors());
    assertEquals(Optional.empty(), state.runReason());
    assertFalse(state.standing() == DesignState.Standing.BROKEN_SOURCE);
    var counted = DesignState.withKitErrors(facts, server.diagnostics());
    assertEquals(Optional.of("1 error"), new DesignState(counted).status());

    engine.diagnostics(List.of(error("site.ae")));

    var broken = DesignState.site(server, false);
    assertTrue(PlanSource.hasErrors(server));
    assertTrue(new DesignState(broken).runReason().isPresent());
    assertEquals(
        Optional.of("1 error"),
        new DesignState(DesignState.withKitErrors(broken, server.diagnostics())).status());
  }

  @Test
  void anErrorInAKitStillMarksItsTabAndItsLineAndIsCounted() throws Exception {
    try (var site = KitSite.open(temporary, KitSite.TEXT)) {
      edt(() -> {
        site.view.editorPanel().open(KitSite.KIT);
        return null;
      });
      awaitState(
          () -> KitSite.KIT.equals(site.view.editorPanel().currentFile()), "the kit's text tab");
      site.engine.diagnostics(List.of(error(KitSite.KIT.toString())));
      site.engine.state(LanguageServer.State.READY);

      awaitState(() -> site.view.unavailableReason("view.findings") == null, "the findings");
      edt(() -> {
        var panel = site.view.editorPanel();
        var area = panel.current().editor.area();
        area.setCaretPosition(area.getText().indexOf('\n') + 1);
        // An error's line keeps its own tint in place of the current line's.
        assertFalse(area.getHighlightCurrentLine(), "the line is marked");
        assertTrue(
            described(panel).contains("Has errors"),
            () -> "the tab is marked: " + described(panel));
        assertEquals("1 error", ((JLabel) named(site.view, "findingCounts")).getText());
        return null;
      });
    }
  }

  private static LanguageServer.Diagnostic error(String file) {
    return new LanguageServer.Diagnostic(file, 1, 0, 3, 1, "AE9999", "", "", "A finding.");
  }

  private static String described(Component component) {
    var found = new StringBuilder();
    if (component instanceof TabTitle title)
      found.append(title.getAccessibleContext().getAccessibleDescription()).append('\n');
    if (component instanceof javax.swing.JTabbedPane tabs)
      for (int i = 0; i < tabs.getTabCount(); i++)
        if (tabs.getTabComponentAt(i) != null) found.append(described(tabs.getTabComponentAt(i)));
    if (component instanceof Container container)
      for (var child : container.getComponents()) found.append(described(child));
    return found.toString();
  }

  private static Component named(Container container, String name) {
    for (var child : container.getComponents()) {
      if (name.equals(child.getName())) return child;
      if (child instanceof Container inner) {
        var found = named(inner, name);
        if (found != null) return found;
      }
    }
    return null;
  }
}
