package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.studio.UrbanInfrastructureSite;
import org.assemblyengine.studio.extensions.ExtensionSession;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/// Urban Infrastructure's fixture site in a window without an engine, with the two modules it pins.
/// Urban Infrastructure requires Earthworks. These tests say what Earthworks contributes and
/// nothing of what Urban Infrastructure does.
@Timeout(60)
class UrbanInfrastructureExtensionsTest {
  private static final String EARTHWORKS = "earthworks";
  private static final String URBAN = "urban_infrastructure";

  @TempDir Path temporary;

  private final StandIns standIns = new StandIns();
  private final List<String> asked = new ArrayList<>();

  @Test
  void bothModulesLoadAfterOneQuestionEachAndUnloadingOneLeavesEarthworks() throws Exception {
    var fixture = site();
    var view = open(fixture, fixture.preferences(temporary.resolve("state")));
    try {
      assertEquals(List.of(EARTHWORKS, URBAN), asked);
      assertEquals(List.of(EARTHWORKS, URBAN), edt(() -> loaded(view)));
      var before = edt(() -> earthworks(view));
      edt(() -> {
        var urban = view.extensionSession().loadedModules().getLast().context();
        view.extensionPresentation().unmount(URBAN);
        urban.close();
        return null;
      });
      assertEquals(before, edt(() -> earthworks(view)));
      edt(() -> {
        var context = view.extensionSession().loadedModules().getFirst().context();
        assertFalse(context.isClosed());
        context.refreshActionAvailability();
        view.run("scene.mode-profile");
        return null;
      });
    } finally {
      close(view);
    }
  }

  @Test
  void urbanInfrastructureDisabledForNextTimeLeavesEarthworks() throws Exception {
    var fixture = site();
    var preferences = fixture.consentedPreferences(temporary.resolve("state"));
    var first = open(fixture, preferences);
    Object before;
    try {
      assertEquals(List.of(), asked);
      before = edt(() -> earthworks(first));
      var disabled = "sha256:" + fixture.urbanInfrastructureDigest();
      edt(() -> first.extensionSession().disable(disabled)).get(10, TimeUnit.SECONDS);
    } finally {
      close(first);
    }
    var again = open(fixture, preferences);
    try {
      assertEquals(List.of(), asked);
      assertEquals(List.of(EARTHWORKS), edt(() -> loaded(again)));
      assertEquals(before, edt(() -> earthworks(again)));
    } finally {
      close(again);
    }
  }

  /// What Earthworks contributes at start, as the window shows it.
  private record Earthworks(List<String> tools, List<String> actions) {}

  private static Earthworks earthworks(WorkspaceView view) {
    var groups =
        view.workspaceToolbar().extensionGroups().stream()
            .filter(group -> group.componentId().equals(EARTHWORKS))
            .toList();
    assertEquals(List.of("Earthworks"), groups.stream().map(group -> group.title()).toList());
    var tools = groups.getFirst().commands().stream().map(command -> command.id()).toList();
    assertFalse(tools.isEmpty());
    for (var id : tools) assertNotNull(named(view.view3dPane(), "extension-action-" + id), id);
    for (var section : List.of("solve-state", "solve-repair"))
      assertNotNull(
          named(view.elementInspector(), "extension-inspector-" + EARTHWORKS + "/" + section),
          section);
    assertTrue(view.view3dPane().hasExtensionProfiles());
    var actions =
        view.siteActions().actions().stream()
            .map(action -> action.id())
            .filter(id -> id.startsWith("extension." + EARTHWORKS + "."))
            .toList();
    assertTrue(actions.contains("extension.earthworks.action.solve"), actions.toString());
    return new Earthworks(tools, actions);
  }

  private UrbanInfrastructureSite site() throws IOException {
    return UrbanInfrastructureSite.copyTo(temporary.resolve("site"));
  }

  private WorkspaceView open(UrbanInfrastructureSite fixture, StudioPreferences preferences)
      throws Exception {
    standIns.loadModule.set((name, fingerprint) -> {
      asked.add(name);
      return true;
    });
    return ExtensionUiFixture.openSite(fixture.site(), preferences, Theme.DARK, null, standIns)
        .view();
  }

  private static List<String> loaded(WorkspaceView view) {
    return view.extensionSession().loadedModules().stream()
        .map(ExtensionSession.LoadedModule::name)
        .toList();
  }

  private static void close(WorkspaceView view) throws Exception {
    edt(() -> {
      view.dispose();
      return null;
    });
  }
}
