package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/// A window with no preferences hosts no extensions, but the parts that ask about extensions are
/// built all the same. They must get "none" for every question, and the window shows no extension
/// notices. A window that does host them shows a module's places once it loads after opening.
@Timeout(30)
class ExtensionlessWindowTest {
  private static final String[] NOTICES = {
    "extensionLoadNotice", "extensionProblem", "extensionSolveNotice"
  };

  @TempDir Path temporary;

  @Test
  void aWindowWithoutPreferencesAnswersEveryExtensionQuestionWithNone() throws Exception {
    Path site = ExtensionUiFixture.copySite(temporary.resolve("site"));
    var model = DemoSite.openLocal(site);
    WorkspaceView view =
        edt(() -> {
          StudioTheme.install(Theme.DARK);
          return WorkspaceView.of(model)
              .onQuit(() -> {})
              .mutationRuns(new MutationRuns())
              .engine(WorkspaceEngine.none())
              .build();
        });
    try {
      assertNull(edt(view::extensionSession));
      assertNull(edt(view::extensionPresentation));
      var extensions = edt(view::extensions);
      var address = new Jobs.Subject("pad", "solution", OptionalInt.empty(), Optional.empty());
      assertEquals(
          Optional.empty(), edt(() -> extensions.pictures("earthworks", "cells", "solution")));
      assertEquals(Map.of(), edt(() -> extensions.cellRoleNames("fixture.test")));
      assertNull(edt(() -> extensions.levelReach("fixture.test", address)));
      assertEquals(List.of(), edt(() -> extensions.stopsFor("pad")));
      assertFalse(edt(extensions::busy));
      assertNull(edt(extensions::activeJob));
      assertEquals(Optional.empty(), edt(extensions::anyStop));
      assertNull(edt(extensions::solving));
      for (String notice : NOTICES) assertNull(edt(() -> ExtensionUiFixture.named(view, notice)));
    } finally {
      edt(() -> {
        view.dispose();
        return null;
      });
    }
  }

  @Test
  void anExtensionLoadedAfterTheWindowOpensShowsItsToolbarGroupAndSection() throws Exception {
    WorkspaceView view = ExtensionUiFixture.open(temporary, Theme.DARK).view();
    try {
      String greet = "extension-action-" + ExtensionPresentation.actionId("fixture.test", "greet");
      assertNotNull(
          edt(() -> ExtensionUiFixture.named(view.workspaceToolbar().previewTools(), greet)));
      assertFalse(edt(() -> view.extensionSession().loadedModules().isEmpty()));
      assertNotNull(
          edt(() ->
              ExtensionUiFixture.named(
                  view.elementInspector(), "extension-inspector-fixture.test/details")));
      assertFalse(
          edt(() ->
              view.extensionSession().loadedModules().getFirst().context().overlays().isEmpty()));
      for (String notice : NOTICES) assertNull(edt(() -> ExtensionUiFixture.named(view, notice)));
    } finally {
      edt(() -> {
        view.dispose();
        return null;
      });
    }
  }
}
