package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.SwitchingScene;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.workspace.inspector.ElementInspector;
import org.assemblyengine.studio.workspace.site.ElementSelection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/// The inspector, tools and design messages ask the extensions questions from the moment they are
/// built, before any module has loaded. Those answers come from the loaded modules and their jobs
/// alone, so they are "none" without asking the window anything.
@Timeout(30)
class ExtensionWorkspaceBeforeMountTest {
  @TempDir Path temporary;

  @Test
  void questionsAskedBeforeAnyModuleLoadsAnswerNoneWithoutTheHost() throws Exception {
    var recorded =
        DemoSite.open(Path.of(System.getProperty("studio.root"), "demo/sites/neotrains-east"));
    Path site = Files.createDirectories(temporary.resolve("site"));
    List<String> asked = new ArrayList<>();
    edt(() -> {
      StudioTheme.install(Theme.DARK);
      var view = new View3dPane(new SwitchingScene(null), text -> {});
      ActionContext commands =
          new ActionContext() {
            @Override
            public void run(String id) {}

            @Override
            public String commandLine(String id) {
              return null;
            }

            @Override
            public void status(String text) {}
          };
      var host =
          (ExtensionHost)
              Proxy.newProxyInstance(
                  ExtensionHost.class.getClassLoader(),
                  new Class<?>[] {ExtensionHost.class},
                  (proxy, method, arguments) -> {
                    asked.add(method.getName());
                    return switch (method.getName()) {
                      case "view" -> view;
                      case "commands" -> commands;
                      default -> null;
                    };
                  });
      var extensions =
          new ExtensionWorkspace(
              site,
              temporary.resolve("state"),
              new ElementSelection(),
              recorded.lsp(),
              host,
              () -> true);
      try {
        // Building it reaches for the scene view and the window's commands, and nothing else.
        assertTrue(Set.of("view", "commands").containsAll(asked), asked::toString);
        asked.clear();
        var element = recorded.lsp().elements().getFirst();
        var address =
            new Jobs.Subject(element.name(), "solution", OptionalInt.empty(), Optional.empty());
        assertEquals(Optional.empty(), extensions.pictures(element.kind(), "solution"));
        assertEquals(java.util.Map.of(), extensions.cellRoleNames(element.component()));
        assertNull(extensions.levelReach(element.component(), address));
        assertEquals(List.of(), extensions.stopsFor(element.name()));
        assertFalse(
            extensions.memberWritten(
                new ElementInspector.MemberChange(element.name(), "solution", null, null)));
        assertFalse(extensions.busy());
        assertNull(extensions.activeJob());
        assertEquals(Optional.empty(), extensions.anyStop());
        assertFalse(extensions.solveWaitingForCheck());
        extensions.cancelRunning();
        extensions.cancelSolveWait();
        assertEquals(List.of(), asked);
      } finally {
        // Closing retires the presentation, which clears the window's toolbar; this host has none.
        extensions.session().close();
        view.close();
      }
      return null;
    });
  }
}
