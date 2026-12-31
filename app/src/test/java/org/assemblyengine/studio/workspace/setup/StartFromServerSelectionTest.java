package org.assemblyengine.studio.workspace.setup;

import static org.assemblyengine.studio.workspace.setup.StartHarness.find;
import static org.assemblyengine.studio.workspace.setup.StartHarness.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.FakeAe;
import org.assemblyengine.studio.artifacts.WorldPlanFixtures;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.contracts.ServersFile;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.settings.SiteStateStore;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.workspace.command.CommandForm;
import org.assemblyengine.studio.workspace.command.CommandTestHooks;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.assemblyengine.studio.workspace.worldchange.MutationPanel;
import org.assemblyengine.studio.workspace.worldchange.WorldChangeTestHooks;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// Carries the server named in the editor's confirmation through the first workspace review.
class StartFromServerSelectionTest {
  @TempDir Path temp;

  private StartHarness harness;
  private ServerEditPanel editor;
  private boolean saved;

  @AfterEach
  void closeWizard() throws Exception {
    if (harness != null) harness.close();
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void theConfirmedServerReachesTheWorkspace(boolean addServer) throws Exception {
    start(ServersFile.Plan::write, !addServer);
    reviewBeta();
    if (addServer) fillNewServer();
    confirm();

    assertEquals(2, harness.step());
    assertTrue(harness.text("startInfoPreview").contains("--server beta"));
    assertTrue(harness.calls().isEmpty());
    finishFetch();
    assertEquals(List.of(harness.site()), harness.opened);

    SiteStateStore.flushWrites().get(20, TimeUnit.SECONDS);
    var state = SiteStateStore.open(harness.worldSettings(), harness.site()).load();
    assertEquals(harness.servers, state.serversFile());
    assertEquals("beta", state.server());
    assertEquals(new SiteState.ServerFacts(true, 25576), state.serverFacts());
    checkApplyReview(state);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void aConfirmedServerMustStillListTheSiteOnReadback(boolean betaRemoved) throws Exception {
    start(
        plan -> {
          plan.write();
          writeServers(betaRemoved ? null : temp.resolve("elsewhere"));
        },
        true);
    reviewBeta();
    confirm();

    assertEquals(1, harness.step());
    var outcome = harness.text("startSiteOutcome");
    assertTrue(
        outcome.contains(betaRemoved ? "beta is no longer" : "beta no longer lists"), outcome);
    assertFalse(Files.exists(harness.site()));
    assertTrue(harness.calls().isEmpty());
    assertTrue(harness.enabled("startBack"));
    harness.click("startBack");
    assertEquals(
        betaRemoved ? 2 : 3, onEdt(() -> harness.list("startServers").getModel().getSize()));
  }

  @Test
  void aMissingServersFileStopsSiteCreation() throws Exception {
    start(
        plan -> {
          plan.write();
          Files.delete(harness.servers);
        },
        true);
    reviewBeta();
    confirm();

    assertEquals(1, harness.step());
    assertTrue(harness.text("startSiteOutcome").contains("couldn’t read it back"));
    assertFalse(Files.exists(harness.site()));
    assertTrue(harness.calls().isEmpty());
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void readbackRejectsAReplacementDefinitionUnderTheConfirmedAlias(boolean addServer)
      throws Exception {
    start(
        plan -> {
          plan.write();
          writeServers(harness.sites.toRealPath().resolve("harbor"), 25577);
        },
        !addServer);
    reviewBeta();
    if (addServer) fillNewServer();
    confirm();

    assertEquals(1, harness.step());
    assertTrue(harness.text("startSiteOutcome").contains("server beta changed"));
    assertFalse(Files.exists(harness.site()));
    assertTrue(harness.calls().isEmpty());
    assertTrue(harness.enabled("startBack"));
  }

  @Test
  void anAlreadyListedServerMustStillBeInTheFileWhenCreatingTheSite() throws Exception {
    start(ServersFile.Plan::write, true);
    writeServers(harness.site());
    reloadServers();
    chooseBetaAndNameSite();
    assertEquals("Use world folder", harness.wizardNextLabel());
    writeServers(null);

    harness.click("startNext");
    assertEquals(1, harness.step());
    assertTrue(harness.text("startSiteOutcome").contains("beta is no longer"));
    assertFalse(Files.exists(harness.site()));
    assertTrue(harness.calls().isEmpty());
    assertNull(onEdt(() -> editor));
  }

  private void start(ServerEditPanel.Writer writer, boolean withBeta) throws Exception {
    harness =
        new StartHarness(
            temp,
            new FakeAe(temp.resolve("bin"), "beta"),
            (parent, file, mode, selected, site, written) ->
                editor =
                    new ServerEditPanel(
                        file,
                        mode,
                        selected,
                        site,
                        plan -> {
                          written.accept(plan);
                          saved = true;
                        },
                        writer));
    writeServers(withBeta ? temp.resolve("elsewhere") : null);
    reloadServers();
  }

  private void reloadServers() throws Exception {
    onEdt(((ServerStep) harness.wizard.step(0))::load);
  }

  private void writeServers(Path betaSite) throws IOException {
    writeServers(betaSite, 25576);
  }

  private void writeServers(Path betaSite, int betaPort) throws IOException {
    var servers = new LinkedHashMap<String, Map<String, Object>>();
    servers.put("alpha", entry(25575, harness.sites.toRealPath().resolve("harbor")));
    if (betaSite != null) servers.put("beta", entry(betaPort, betaSite));
    Files.writeString(harness.servers, Json.encode(servers));
  }

  private static Map<String, Object> entry(int port, Path site) {
    return Map.of(
        "key", StartHarness.KEY, "port", port, "sandbox", true, "sites", List.of(site.toString()));
  }

  private void reviewBeta() throws Exception {
    chooseBetaAndNameSite();
    harness.click("startNext");
    assertFalse(Files.exists(harness.site()));
  }

  private void chooseBetaAndNameSite() throws Exception {
    // The second row is beta when it exists, and the add-server row otherwise.
    onEdt(() -> harness.list("startServers").setSelectedIndex(1));
    harness.click("startNext");
    harness.set("startSiteParent", harness.sites.toString());
    harness.set("startSiteName", "harbor");
  }

  private void fillNewServer() throws Exception {
    onEdt(() -> {
      find(editor, JTextComponent.class, "serverEditName").setText("beta");
      find(editor, JTextComponent.class, "serverEditPort").setText("25576");
      find(editor, JTextComponent.class, "serverEditKey").setText(StartHarness.KEY);
      find(editor, JCheckBox.class, "serverEditSandbox").setSelected(true);
      find(editor, JButton.class, "serverEditReview").doClick();
    });
  }

  private void confirm() throws Exception {
    onEdt(() -> {
      var write = find(editor, JButton.class, "serverEditWrite");
      assertTrue(Buttons.acts(write));
      write.doClick();
    });
    harness.await("the confirmed edit callback", () -> saved && !harness.journey.checkingServer());
  }

  private void finishFetch() throws Exception {
    harness.goTo(4);
    harness.click("startNext");
    var preview = harness.text("startFetchPreview");
    assertTrue(
        preview.contains("fetch snapshot --servers " + harness.servers + " --server beta "),
        preview);
    assertTrue(
        preview.contains("fetch registry --servers " + harness.servers + " --server beta"),
        preview);
    harness.click("startNext");
    harness.await(
        "both fetches to finish",
        () -> harness.journey.registry != null && !harness.journey.running());
    var commands = List.of("info", "fetch snapshot", "fetch registry");
    var calls = harness.calls();
    assertEquals(commands.size(), calls.size(), calls.toString());
    for (int i = 0; i < commands.size(); i++) {
      var call = calls.get(i);
      assertTrue(
          call.contains(
              " --json " + commands.get(i) + " --servers " + harness.servers + " --server beta"),
          call);
    }
    harness.click("startNext");
  }

  private void checkApplyReview(SiteState state) throws Exception {
    var site = harness.opened.getFirst();
    var scope = new SiteScope(site, harness.journey.world);
    WorldPlanFixtures.current(site, "harbor", "main");
    var defaults =
        CommandTestHooks.loadDefaults(
            scope, harness.preferences, null, state, Set.of(CommandForm.APPLY));
    assertEquals(List.of("alpha", "beta"), defaults.serverChoices().matching());
    assertEquals("beta", defaults.serverChoices().preferred());
    var panel =
        onEdt(() -> {
          var apply =
              new MutationPanel(
                  site,
                  new MutationRuns(),
                  MutationReview.Mode.APPLY,
                  WorkspaceEngine.fixed(harness.journey.engine),
                  MutationReview::capture);
          WorldChangeTestHooks.open(apply, defaults);
          return apply;
        });
    try {
      harness.await(
          "the Apply review", () -> WorldChangeTestHooks.button(panel, "mutationEdit").isEnabled());
      var preview = onEdt(() -> find(panel, JTextComponent.class, "mutationPreview").getText());
      assertTrue(preview.contains("--json apply"), preview);
      assertTrue(preview.endsWith("--server beta"), preview);
      assertEquals(3, harness.calls().size());
    } finally {
      onEdt(panel::close);
    }
    writeServers(temp.resolve("elsewhere"));
    var changed =
        CommandTestHooks.loadDefaults(
            scope, harness.preferences, null, state, Set.of(CommandForm.APPLY));
    assertEquals(List.of("alpha"), changed.serverChoices().matching());
    assertEquals("", changed.serverChoices().preferred());
  }
}
