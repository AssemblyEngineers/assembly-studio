package org.assemblyengine.studio.workspace.setup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import javax.imageio.ImageIO;
import javax.swing.AbstractButton;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JTextField;
import javax.swing.JToggleButton;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.cli.MutationTestRuns;
import org.assemblyengine.studio.cli.ProcessLifecycleFixtures;
import org.assemblyengine.studio.cli.ProcessRunner;
import org.assemblyengine.studio.cli.RenderBatch;
import org.assemblyengine.studio.cli.SiteCommandOwnership;
import org.assemblyengine.studio.contracts.ServerConfiguration;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.settings.SiteStateStore;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.workspace.command.CommandDefaults;
import org.assemblyengine.studio.workspace.command.CommandTestHooks;
import org.assemblyengine.studio.workspace.command.FileBrowser;
import org.assemblyengine.studio.workspace.command.LocalCommandPanel;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.command.ServerChoices;
import org.assemblyengine.studio.workspace.command.ServerFileLocation;
import org.assemblyengine.studio.workspace.command.ServerInputs;
import org.assemblyengine.studio.workspace.command.SiteServerChoice;
import org.assemblyengine.studio.workspace.plan.PlanTestHooks;
import org.assemblyengine.studio.workspace.site.SiteMemory;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.assemblyengine.studio.workspace.worldchange.MutationPanel;
import org.assemblyengine.studio.workspace.worldchange.WorldChangeTestHooks;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// A site remembers the servers file and server it was made from or last ran a command with, and
/// Apply, Roll back, the dry run and Fetch world all start from them and say the same thing when
/// they are gone.
class SiteServersTest {
  private static final String KEY = "c2l0ZS1zZXJ2ZXJzLXRlc3Qta2V5";
  private static final String PLAN = "p-49bcd844612d72ac";

  @TempDir Path temporary;
  private Path temp;

  @BeforeEach
  void installTheme() throws Exception {
    temp = temporary.toRealPath();
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
  }

  // ---- a site made by the wizard ----

  @Test
  void aSiteMadeFromAServerOpensEveryServerFormOnThatFileAndServer() throws Exception {
    // As in the first-use journey: Studio's own folder has no servers file, and the person
    // chooses one that lives somewhere else.
    var h = new StartHarness(temp, false);
    var file = Files.createDirectories(temp.resolve("machine")).resolve("servers.json");
    Files.writeString(file, entry("main", StartHarness.KEY, temp.resolve("elsewhere")));
    h.chosenFile = file;
    h.click("startServersChoose");
    h.await("the chosen servers file", () -> "main".equals(h.journey.serverName));
    h.goTo(5);
    h.click("startNext");
    h.await("the fetch", () -> h.journey.registry != null && !h.journey.running());

    var state = SiteMemory.prepare(h.worldSettings(), h.site()).saved();
    assertEquals(file, state.serversFile());
    assertEquals("main", state.server());
    assertEquals(new SiteState.ServerFacts(true, 25575), state.serverFacts());

    var scope = new org.assemblyengine.studio.workspace.site.SiteScope(h.site(), h.journey.world);
    var defaults =
        CommandTestHooks.loadDefaults(
            scope,
            h.preferences,
            null,
            state,
            java.util.EnumSet.allOf(org.assemblyengine.studio.workspace.command.CommandForm.class));
    assertNull(defaults.serverChoices().problem());
    onEdt(() -> {
      for (var form : forms(h.site(), h.preferences)) {
        try {
          form.refresh(defaults);
          assertEquals(file.toString(), form.text("Configuration"), form.prefix);
          assertEquals("main", form.text("Server"), form.prefix);
          assertTrue(visibleIn(form.panel, form.find("ConfigurationDisplay")), form.prefix);
          assertFalse(visibleIn(form.panel, form.find("ConfigurationProblem")), form.prefix);
          assertFalse(form.inputs().blocked(), form.prefix);
        } finally {
          form.close();
        }
      }
    });

    // What was remembered is a path and a name. The key stays in the servers file alone.
    SiteStateStore.flushWrites().get(10, TimeUnit.SECONDS);
    var saved = new ArrayList<String>();
    try (var files = Files.walk(h.config)) {
      for (var path : files.filter(Files::isRegularFile).toList()) {
        var text = Files.readString(path, StandardCharsets.ISO_8859_1);
        assertFalse(text.contains(StartHarness.KEY), path + " holds the key");
        saved.add(text);
      }
    }
    assertTrue(saved.stream().anyMatch(text -> text.contains(file.toString())), "path is saved");
  }

  @Test
  void aSiteThatRemembersNoFileIsOfferedAFileToChooseBeforeAServerToAdd() throws Exception {
    var site = site();
    var preferences = preferences();
    var defaults =
        CommandTestHooks.loadDefaults(site, preferences, null, null, null, SiteState.empty());
    var file = Files.createDirectories(temp.resolve("machine")).resolve("servers.json");
    Files.writeString(file, entry("main", KEY, site));
    for (var prefix : List.of("mutation", "rollback", "applyDryRun", "fetchWorld")) {
      var held = new AtomicReference<Form>();
      var recoveries = new ArrayList<ServerInputs.Recovery>();
      onEdt(() -> {
        var form = form(prefix, site, preferences);
        held.set(form);
        form.onRecovery(recoveries::add);
        form.refresh(defaults);
        assertEquals("No servers file found.", form.text("ConfigurationProblem"));
        assertEquals(List.of("Choose a servers file…", "Add server…"), form.offers());
        assertTrue(form.inputs().blocked());
        assertFalse(Buttons.acts((AbstractButton) form.find(form.command())));
        // The second offer adds a server to the file Studio makes by default.
        ((JButton) form.find("ConfigurationRecovery")).doClick();
        assertEquals(
            List.of(new ServerInputs.Recovery(null, ServerChoices.Trouble.NO_FILE)), recoveries);
        // The first offer reads a chosen file in place, and the form stays open.
        CommandTestHooks.browser(form.inputs(), choosing(file));
        ((JButton) form.find("ConfigurationChooseFile")).doClick();
      });
      var form = held.get();
      try {
        await("the chosen file in " + prefix, () -> !form.inputs().blocked());
        onEdt(() -> {
          assertEquals(file.toString(), form.text("Configuration"));
          assertEquals("main", form.text("Server"));
          assertFalse(visibleIn(form.panel, form.find("ConfigurationProblem")));
          assertFalse(visibleIn(form.panel, form.find("ConfigurationChooseFile")));
        });
      } finally {
        onEdt(form::close);
      }
    }
  }

  @Test
  void everyTroubleWithAFileNamesTheFile() throws Exception {
    var site = site();
    var file = Files.createDirectories(temp.resolve("machine")).resolve("servers.json");
    Files.writeString(file, entry("main", KEY, temp.resolve("elsewhere")));
    var state = SiteState.empty().withServers(file, "main", null);
    assertEquals(
        "No server in " + file + " lists this site.",
        CommandTestHooks.problemMessage(ServerChoices.initial(site, null, state)));
    Files.writeString(file, "not json");
    var unreadable = ServerChoices.initial(site, null, state);
    assertEquals(ServerChoices.Trouble.UNREADABLE, CommandTestHooks.problemKind(unreadable));
    assertEquals(
        "Studio couldn’t read the servers file " + file + ".",
        CommandTestHooks.problemMessage(unreadable));
  }

  @Test
  void aServersFileInTheSiteFolderIsNeverRead() throws Exception {
    var site = site();
    // The file holds keys and a site folder is shared, so one left there is not picked up.
    Files.writeString(site.resolve("servers.json"), listed(site));
    for (var preferences : new StudioPreferences[] {null, preferences()}) {
      var choices = ServerChoices.initial(site, preferences, SiteState.empty());
      assertEquals(ServerChoices.Trouble.NO_FILE, CommandTestHooks.problemKind(choices));
      assertNull(choices.configuration());
    }
  }

  private static final String RULE = " A servers file holds keys and must not be in a site folder.";

  private static String inSite(Path file) {
    return "The servers file "
        + file
        + " is in this site’s folder."
        + RULE
        + " Move it out of the site, then choose it again.";
  }

  @Test
  void aFileInTheSiteIsToldFromOneOutsideThroughLinksAndBeforeItIsMade() throws Exception {
    var site = site();
    var inside = Files.writeString(site.resolve("servers.json"), listed(site));
    var outside = Files.writeString(temp.resolve("servers.json"), listed(site));
    assertTrue(ServerFileLocation.inSite(site, inside));
    assertTrue(ServerFileLocation.inSite(site, site.resolve("deep/not-made-yet.json")));
    assertTrue(ServerFileLocation.inSite(site, site.resolve("../site/servers.json")));
    assertFalse(ServerFileLocation.inSite(site, outside));
    assertFalse(ServerFileLocation.inSite(site, temp.resolve("site-beside/servers.json")));
    assertFalse(ServerFileLocation.inSite(site, null));

    // A link elsewhere to the file in the site still leaves the key in the site.
    var linkToInside = Files.createSymbolicLink(temp.resolve("link.json"), inside);
    assertTrue(ServerFileLocation.inSite(site, linkToInside));
    // A link in the site to a file elsewhere is in the folder that gets shared.
    var linkInside = Files.createSymbolicLink(site.resolve("linked.json"), outside);
    assertTrue(ServerFileLocation.inSite(site, linkInside));
    // The site opened through a link, and the file named by its real path, and the other way.
    var alias = Files.createSymbolicLink(temp.resolve("alias"), site);
    assertTrue(ServerFileLocation.inSite(alias, inside));
    assertTrue(ServerFileLocation.inSite(site, alias.resolve("servers.json")));
    assertTrue(ServerFileLocation.inSite(alias, site.resolve("not-made-yet.json")));
  }

  @Test
  void aPathIsFollowedThroughItsLinksBeforeItsDotsAreTakenOut() throws Exception {
    var site = site();
    Files.createDirectories(site.resolve("deep"));
    var inside = Files.writeString(site.resolve("servers.json"), listed(site));
    var out = Files.createDirectories(temp.resolve("out"));
    // out/d is the site's deep folder, so out/d/.. is the site and not out.
    Files.createSymbolicLink(out.resolve("d"), site.resolve("deep"));
    var through = out.resolve("d").resolve("..").resolve("servers.json");
    assertEquals(inside, through.toRealPath());
    assertTrue(ServerFileLocation.inSite(site, through));
    var choices = CommandTestHooks.serverChoicesFromFile(site, through, null, null);
    assertEquals(ServerChoices.Trouble.IN_SITE, CommandTestHooks.problemKind(choices));
    assertTrue(choices.matching().isEmpty(), "the file in the site is not read");
    assertEquals(
        "The servers file "
            + through
            + " leads to "
            + inside
            + ", which is in this site’s folder."
            + RULE
            + " Move "
            + inside
            + " out of the site, then choose it again.",
        CommandTestHooks.problemMessage(choices));
    // The same spelling where d is a plain folder stays outside.
    var plain = Files.createDirectories(temp.resolve("plain/d")).resolve("../servers.json");
    assertFalse(ServerFileLocation.inSite(site, plain));
  }

  @Test
  void aLinkToAFileNotYetMadeInTheSiteIsFollowedByWhatItSays() throws Exception {
    var site = site();
    var target = site.resolve("later.json");
    var dangling = Files.createSymbolicLink(temp.resolve("dangling.json"), target);
    assertFalse(Files.exists(dangling));
    assertTrue(ServerFileLocation.inSite(site, dangling));
    assertEquals(
        dangling
            + " leads to "
            + target
            + ", which would be in this site’s folder."
            + RULE
            + " Choose a place outside the site.",
        ServerFileLocation.refusal(site, dangling, false));
    // A link to a link, the first relative, ends in the same place.
    Files.createSymbolicLink(temp.resolve("second.json"), Path.of("dangling.json"));
    assertTrue(ServerFileLocation.inSite(site, temp.resolve("second.json")));
    // One that leads nowhere near the site, and one that loops, are not in it.
    Files.createSymbolicLink(temp.resolve("away.json"), temp.resolve("nowhere/servers.json"));
    assertFalse(ServerFileLocation.inSite(site, temp.resolve("away.json")));
    Files.createSymbolicLink(temp.resolve("a.json"), temp.resolve("b.json"));
    Files.createSymbolicLink(temp.resolve("b.json"), temp.resolve("a.json"));
    assertFalse(ServerFileLocation.inSite(site, temp.resolve("a.json")));
  }

  @Test
  void eachWayAFileCanBeInTheSiteIsSaidAsWhatItIs() throws Exception {
    var site = site();
    var inside = Files.writeString(site.resolve("servers.json"), listed(site));
    var outside = Files.writeString(temp.resolve("servers.json"), listed(site));
    assertEquals(inSite(inside), ServerFileLocation.refusal(site, inside, false));
    // Not made yet, so there is nothing to move.
    var later = site.resolve("later.json");
    assertEquals(
        later + " would be in this site’s folder." + RULE + " Choose a place outside the site.",
        ServerFileLocation.refusal(site, later, false));
    // A link in the site whose file is elsewhere: the file is not in the site, the link is.
    var link = Files.createSymbolicLink(site.resolve("linked.json"), outside);
    assertEquals(
        link
            + " is a link in this site’s folder to a file elsewhere."
            + RULE
            + " Choose the file itself, by the path it really has.",
        ServerFileLocation.refusal(site, link, false));
    // Where "this site" would not say which, the folder is named.
    assertEquals(
        "The servers file "
            + inside
            + " is in the site folder "
            + site
            + "."
            + RULE
            + " Move it out of the site, then choose it again.",
        ServerFileLocation.refusal(site, inside, true));
    assertNull(ServerFileLocation.refusal(site, outside, false));
  }

  @Test
  void aSiteThatRemembersAFileInItsOwnFolderHasNoneAndSaysWhy() throws Exception {
    var site = site();
    var preferences = preferences();
    var inside = Files.writeString(site.resolve("servers.json"), listed(site));
    var linked = Files.createSymbolicLink(temp.resolve("link.json"), inside);
    var missing = site.resolve("gone.json");
    var said =
        Map.of(
            inside,
            inSite(inside),
            linked,
            "The servers file "
                + linked
                + " leads to "
                + inside
                + ", which is in this site’s folder."
                + RULE
                + " Move "
                + inside
                + " out of the site, then choose it again.",
            missing,
            missing
                + " would be in this site’s folder."
                + RULE
                + " Choose a place outside the site.");
    for (var file : List.of(inside, linked, missing)) {
      var state =
          SiteState.empty().withServers(file, "main", new SiteState.ServerFacts(true, 25575));
      var defaults = CommandTestHooks.loadDefaults(site, preferences, null, null, null, state);
      // No path is kept, so nothing can be added to the file or made where it was.
      blockedEverywhere(
          site,
          preferences,
          defaults,
          said.get(file),
          new ServerInputs.Recovery(null, ServerChoices.Trouble.IN_SITE));
    }
    // The file chosen in the Servers window is refused the same way.
    preferences.setServerSelection(inside, "main");
    var chosen = ServerChoices.initial(site, preferences, SiteState.empty());
    assertEquals(ServerChoices.Trouble.IN_SITE, CommandTestHooks.problemKind(chosen));
    assertNull(chosen.configuration());
    assertTrue(chosen.matching().isEmpty());
  }

  @Test
  void lateFormChoicesCannotReplaceTheSitesNewerServer() throws Exception {
    var site = site();
    var preferences = preferences();
    var file = Files.writeString(preferences.directory().resolve("servers.json"), listed(site));
    var memory = memory(preferences, site);
    var pending = new ArrayList<Runnable>();
    var open = new AtomicReference<List<Form>>();
    var facts = new SiteState.ServerFacts(true, 25575);
    try {
      onEdt(() -> {
        open.set(forms(site, preferences));
        for (var form : open.get()) {
          form.inputs().rememberIn(memory);
          CommandTestHooks.readDiskOn(form.inputs(), pending::add);
        }
        CommandTestHooks.remember(open.get().getFirst().inputs(), file, "first", facts, false);
        CommandTestHooks.remember(open.get().getLast().inputs(), file, "second", facts, false);
        pending.removeLast().run();
        pending.removeFirst().run();
      });
      onEdt(() -> assertEquals("second", memory.state().server()));

      onEdt(() -> {
        CommandTestHooks.remember(open.get().getFirst().inputs(), file, "third", facts, false);
        new SiteServerChoice(memory, site, Runnable::run, Runnable::run)
            .use(
                file,
                "chosen",
                facts,
                answer -> assertEquals(SiteServerChoice.Outcome.USED, answer));
        pending.removeFirst().run();
      });
      onEdt(() -> assertEquals("chosen", memory.state().server()));
    } finally {
      onEdt(() -> {
        open.get().forEach(Form::close);
        memory.close();
      });
    }
  }

  @Test
  void aFileInTheSiteChosenInAFormIsRefusedAndNeverRemembered() throws Exception {
    var site = site();
    var preferences = preferences();
    var good = Files.writeString(preferences.directory().resolve("servers.json"), listed(site));
    var inside = Files.writeString(site.resolve("servers.json"), listed(site));
    var memory = memory(preferences, site);
    var defaults =
        CommandTestHooks.loadDefaults(site, preferences, null, null, null, memory.state());
    var forms = new AtomicReference<List<Form>>();
    onEdt(() -> forms.set(forms(site, preferences)));
    try {
      for (var form : forms.get()) {
        onEdt(() -> {
          form.refresh(defaults);
          assertEquals(good.toString(), form.text("Configuration"));
          form.inputs().rememberIn(memory);
          CommandTestHooks.browser(form.inputs(), choosing(inside));
          ((JButton) form.find("ConfigurationChoose")).doClick();
        });
        await(form.prefix + " to refuse the file", () -> form.inputs().blocked());
        await(
            form.prefix + " to say why",
            () -> inSite(inside).equals(form.text("ConfigurationProblem")));
        onEdt(() -> {
          assertEquals("", form.text("Configuration"));
          assertEquals("", form.text("Server"));
          assertFalse(Buttons.acts((AbstractButton) form.find(form.command())));
          // Whether a file may be remembered is read from the disk. Read here and not on a
          // thread of its own, the answer is queued for the event thread before this returns,
          // so the next block sees what was remembered and waits for nothing.
          CommandTestHooks.readDiskOn(form.inputs(), Runnable::run);
          CommandTestHooks.remember(form.inputs(), false);
          CommandTestHooks.remember(
              form.inputs(), inside, "main", new SiteState.ServerFacts(true, 25575), false);
        });
        onEdt(() -> assertNull(memory.state().serversFile()));
      }
    } finally {
      onEdt(() -> {
        forms.get().forEach(Form::close);
        memory.close();
      });
    }
  }

  @Test
  void aSiteWithNoPlanSaysSoOnceInApplyAndInTheDryRun() throws Exception {
    var site = site();
    var preferences = preferences();
    Files.writeString(preferences.directory().resolve("servers.json"), listed(site));
    var defaults =
        CommandTestHooks.loadDefaults(site, preferences, null, null, null, SiteState.empty());
    assertTrue(defaults.plans().ids().isEmpty());
    var noPlan = "This site has no plan yet. Choose Create plan… to make one.";
    onEdt(() -> {
      for (var prefix : List.of("mutation", "applyDryRun")) {
        var form = form(prefix, site, preferences);
        try {
          form.refresh(defaults);
          assertFalse(form.inputs().blocked(), prefix);
          assertFalse(Buttons.acts((AbstractButton) form.find(form.command())), prefix);
          assertEquals(noPlan, form.text("RunReason"), prefix);
          assertTrue(visibleIn(form.panel, form.find("RunReason")), prefix);
          var said = new ArrayList<String>();
          shownText(form.panel, said);
          assertEquals(
              List.of(noPlan),
              said.stream().filter(text -> text.contains("no plan")).toList(),
              prefix + " says it once");
          assertTrue(
              said.stream().noneMatch(text -> text.contains("Choose a saved plan")),
              prefix + ": " + said);
          assertTrue(
              said.stream().noneMatch(text -> text.contains("couldn’t use")), prefix + ": " + said);
        } finally {
          form.close();
        }
      }
    });
  }

  /// The sentences a form shows: its paragraphs, and not its labels, fields or buttons.
  private static void shownText(Container root, List<String> into) {
    for (var child : root.getComponents()) {
      if (!child.isVisible()) continue;
      if (child instanceof JTextComponent text
          && !(child instanceof JTextField)
          && !text.getText().isBlank()) into.add(text.getText());
      if (child instanceof Container nested) shownText(nested, into);
    }
  }

  // ---- what was remembered is no longer there ----

  @Test
  void aRememberedFileThatIsGoneIsSaidSoAndNoOtherFileTakesItsPlace() throws Exception {
    var site = site();
    var preferences = preferences();
    // Another file that lists the site is in every place Studio would otherwise look.
    var other = Files.writeString(preferences.directory().resolve("servers.json"), listed(site));
    preferences.setServerSelection(other, "main");
    var gone = Files.createDirectories(temp.resolve("machine")).resolve("servers.json");
    var state = SiteState.empty().withServers(gone, "main", null);
    var defaults = CommandTestHooks.loadDefaults(site, preferences, null, null, null, state);
    assertEquals(
        ServerChoices.Trouble.FILE_GONE, CommandTestHooks.problemKind(defaults.serverChoices()));

    blockedEverywhere(
        site,
        preferences,
        defaults,
        "This site’s servers file is no longer at " + gone + ".",
        new ServerInputs.Recovery(gone, ServerChoices.Trouble.FILE_GONE));

    // With its folder gone too, a new server goes in the file Studio makes by default.
    Files.delete(gone.getParent());
    var folderGone = CommandTestHooks.loadDefaults(site, preferences, null, null, null, state);
    assertNull(folderGone.serverChoices().configuration());
    assertEquals(
        "This site’s servers file is no longer at " + gone + ".",
        CommandTestHooks.problemMessage(folderGone.serverChoices()));
  }

  @Test
  void aRememberedServerThatLeftTheFileIsSaidSoAndNoOtherServerTakesItsPlace() throws Exception {
    var site = site();
    var preferences = preferences();
    var file = Files.createDirectories(temp.resolve("machine")).resolve("servers.json");
    // The only server left is not the one the site remembers, and does not list the site.
    Files.writeString(file, entry("live", KEY, temp.resolve("elsewhere")));
    var state = SiteState.empty().withServers(file, "sandbox", null);
    var defaults = CommandTestHooks.loadDefaults(site, preferences, null, null, null, state);
    assertEquals(
        ServerChoices.Trouble.SERVER_GONE, CommandTestHooks.problemKind(defaults.serverChoices()));
    assertEquals(List.of(), defaults.serverChoices().matching());

    blockedEverywhere(
        site,
        preferences,
        defaults,
        "The server sandbox is no longer in " + file + ".",
        new ServerInputs.Recovery(file, ServerChoices.Trouble.SERVER_GONE));
  }

  @Test
  void aRememberedServerThatLeftAFileWithOthersIsSaidSoAndOneIsPickedInPlace() throws Exception {
    var site = site();
    var preferences = preferences();
    var file = Files.createDirectories(temp.resolve("machine")).resolve("servers.json");
    Files.writeString(file, entry("live", KEY, site));
    var state = SiteState.empty().withServers(file, "sandbox", null);
    var defaults = CommandTestHooks.loadDefaults(site, preferences, null, null, null, state);
    assertNull(defaults.serverChoices().problem());
    onEdt(() -> {
      for (var form : forms(site, preferences)) {
        try {
          form.refresh(defaults);
          assertEquals(
              "The server sandbox is no longer in "
                  + file
                  + ". Choose a server that lists this site, or choose another servers file.",
              form.text("ConfigurationProblem"),
              form.prefix);
          assertTrue(visibleIn(form.panel, form.find("ConfigurationProblem")), form.prefix);
          assertEquals(file.toString(), form.text("Configuration"), form.prefix);
          // The one server that lists the site is offered, and the person picks it.
          var picker = (JComboBox<?>) form.find("ServerPicker");
          assertTrue(visibleIn(form.panel, picker), form.prefix);
          assertEquals(1, picker.getItemCount(), form.prefix);
          assertNull(picker.getSelectedItem(), form.prefix);
          assertEquals("", form.text("Server"), form.prefix);
          assertFalse(Buttons.acts((AbstractButton) form.find(form.command())), form.prefix);
          picker.setSelectedItem("live");
          assertEquals("live", form.text("Server"), form.prefix);
        } finally {
          form.close();
        }
      }
    });
  }

  @Test
  void aRememberedServerThatNoLongerListsTheSiteIsNotSwappedForOneThatDoes() throws Exception {
    var site = site();
    var file = Files.createDirectories(temp.resolve("machine")).resolve("servers.json");
    Files.writeString(
        file,
        "{"
            + body("sandbox", KEY, temp.resolve("elsewhere"))
            + ","
            + body("live", KEY, site)
            + "}");
    var choices =
        ServerChoices.initial(site, null, SiteState.empty().withServers(file, "sandbox", null));
    assertNull(choices.problem());
    assertEquals(List.of("live"), choices.matching());
    assertEquals("", choices.preferred(), "the person chooses the other server");
  }

  // ---- the file changed under the name the site remembers ----

  @Test
  void aServerThatStoppedBeingASandboxIsSaidSoInEveryFormWithItsInputsStillShown()
      throws Exception {
    var site = site();
    var preferences = preferences();
    var file = Files.createDirectories(temp.resolve("machine")).resolve("servers.json");
    Files.writeString(file, entry("main", KEY, site));
    var state = SiteState.empty().withServers(file, "main", new SiteState.ServerFacts(true, 25575));
    assertNull(ServerChoices.initial(site, preferences, state).notice());

    // Replaced at the same path: the same name, and no longer a sandbox.
    Files.writeString(file, "{" + body("main", KEY, site, false, 25575) + "}");
    var defaults = CommandTestHooks.loadDefaults(site, preferences, null, null, null, state);
    var notice =
        "Since this site last used it, the server main is no longer marked as a sandbox in "
            + file
            + ". Check that it is still the server you mean before you run a command.";
    assertEquals(notice, defaults.serverChoices().notice());
    assertNull(defaults.serverChoices().problem());
    onEdt(() -> {
      for (var form : forms(site, preferences)) {
        try {
          form.refresh(defaults);
          assertEquals(notice, form.text("ConfigurationProblem"), form.prefix);
          assertTrue(visibleIn(form.panel, form.find("ConfigurationProblem")), form.prefix);
          assertTrue(visibleIn(form.panel, form.find("ConfigurationDisplay")), form.prefix);
          assertFalse(form.inputs().blocked(), form.prefix);
          assertEquals(file.toString(), form.text("Configuration"), form.prefix);
          assertEquals("main", form.text("Server"), form.prefix);
        } finally {
          form.close();
        }
      }
    });

    // Each change is named, and a file that says what the site remembers says nothing.
    Files.writeString(file, "{" + body("main", KEY, site, false, 25580) + "}");
    assertEquals(
        "Since this site last used it, the server main is no longer marked as a sandbox and is"
            + " now on port 25580, not 25575 in "
            + file
            + ". Check that it is still the server you mean before you run a command.",
        ServerChoices.initial(site, preferences, state).notice());
    var live = SiteState.empty().withServers(file, "main", new SiteState.ServerFacts(false, 25580));
    assertNull(ServerChoices.initial(site, preferences, live).notice());
    Files.writeString(file, "{" + body("main", KEY, site, true, 25580) + "}");
    assertEquals(
        "Since this site last used it, the server main is now marked as a sandbox in "
            + file
            + ". Check that it is still the server you mean before you run a command.",
        ServerChoices.initial(site, preferences, live).notice());
    // A site from before Studio kept these has nothing to compare, and is not warned.
    assertNull(
        ServerChoices.initial(site, preferences, live.withServers(file, "main", null)).notice());
  }

  @Test
  void anApplyOpensOnItsReviewOnlyWhenTheServerIsWhatTheSiteRemembers() throws Exception {
    var site = planned();
    var exe = Files.writeString(temp.resolve("exe"), "fake");
    assertTrue(exe.toFile().setExecutable(true));
    var preferences = preferences();
    var file = Files.createDirectories(temp.resolve("machine")).resolve("servers.json");
    Files.writeString(file, "{" + body("main", KEY, site, false, 25575) + "}");
    var same = SiteState.empty().withServers(file, "main", new SiteState.ServerFacts(false, 25575));
    var was = SiteState.empty().withServers(file, "main", new SiteState.ServerFacts(true, 25575));
    for (var state : List.of(was, same)) {
      var defaults = CommandTestHooks.loadDefaults(site, preferences, null, null, null, state);
      var captures = new AtomicInteger();
      var panel = new AtomicReference<MutationPanel>();
      onEdt(() -> {
        panel.set(
            new MutationPanel(
                site,
                new MutationRuns(),
                MutationReview.Mode.APPLY,
                WorkspaceEngine.fixed(new Engine(exe)),
                (m, e, s, c, n, id) -> {
                  captures.incrementAndGet();
                  return MutationReview.capture(m, e, s, c, n, id);
                }));
        WorldChangeTestHooks.open(panel.get(), defaults);
      });
      try {
        if (state == same) {
          await("the review of an unchanged server", () -> captures.get() == 1);
        } else {
          // Nothing is reviewed until the person has read the notice and asked. Opening decides
          // that before it returns, and a form that prepares a review cannot be asked for one:
          // the button that still can be is what shows none was started, with no waiting.
          onEdt(() -> {
            assertTrue(find(panel.get(), "mutationInputFields").isVisible());
            assertTrue(find(panel.get(), "mutationReview").isEnabled());
            assertEquals(0, captures.get());
            ((JButton) find(panel.get(), "mutationReview")).doClick();
          });
          await("the review the person asked for", () -> captures.get() == 1);
        }
      } finally {
        onEdt(() -> panel.get().close());
      }
    }
  }

  // ---- what a person chooses is remembered ----

  @Test
  void aFetchWithAnotherFileAndServerIsWhatTheSiteRemembersNext() throws Exception {
    var site = site();
    var first = Files.createDirectories(temp.resolve("machine")).resolve("servers.json");
    Files.writeString(first, entry("main", KEY, site));
    var second = Files.createDirectories(temp.resolve("other")).resolve("servers.json");
    Files.writeString(second, entry("beta", KEY, site));
    var memory =
        SiteMemory.open(
            SiteMemory.prepare(temp.resolve("config/sites"), site), 10, (failure, retry) -> {});
    var owner = new LocalCommandRuns();
    var panel = new AtomicReference<LocalCommandPanel>();
    onEdt(() -> {
      memory.begin(state -> state);
      memory.update(state ->
          state
              .withServers(first, "main", null)
              .withRegion(new SiteState.Region("minecraft:overworld", 1, 2, 3, 4)));
    });
    var defaults = CommandTestHooks.loadDefaults(site, null, null, null, null, memory.state());
    onEdt(() -> {
      panel.set(PlanTestHooks.fetchWorldPanel(site, null, () -> {}, SiteServersTest::succeeding));
      var p = LocalCommandPanel.withOwner(panel.get(), owner);
      CommandTestHooks.remember(p, memory);
      LocalCommandPanel.withEngine(p, WorkspaceEngine.fixed(new Engine(temp.resolve("ae"))));
      LocalCommandPanel.withDefaults(p, defaults);
      assertEquals(first.toString(), text(p, "fetchWorldConfiguration"));
      assertEquals("main", text(p, "fetchWorldServer"));
      CommandTestHooks.browser(CommandTestHooks.serverInputs(p), choosing(second));
      ((JButton) find(p, "fetchWorldConfigurationChoose")).doClick();
    });
    try {
      await(
          "the second file",
          () ->
              !CommandTestHooks.serverInputs(panel.get()).blocked()
                  && "beta".equals(text(panel.get(), "fetchWorldServer")));
      onEdt(() -> {
        // Choosing is not yet using: nothing is remembered until a command is confirmed.
        assertEquals(first, memory.state().serversFile());
        ((JButton) find(panel.get(), "fetchWorldRun")).doClick();
      });
      await(
          "the confirmed file to be remembered", () -> second.equals(memory.state().serversFile()));
      onEdt(() -> {
        assertEquals(second, memory.state().serversFile());
        assertEquals("beta", memory.state().server());
        assertEquals(new SiteState.ServerFacts(true, 25575), memory.state().serverFacts());
      });
      var next = CommandTestHooks.loadDefaults(site, null, null, null, null, memory.state());
      assertEquals(second, next.serverChoices().configuration());
      assertEquals("beta", next.serverChoices().preferred());
    } finally {
      onEdt(() -> {
        panel.get().close();
        memory.close();
      });
    }
  }

  @Test
  void anApplyShowsThePrefilledFileInItsReviewAndRemembersWhatWasReviewed() throws Exception {
    var site = planned();
    var exe = Files.writeString(temp.resolve("exe"), "fake");
    assertTrue(exe.toFile().setExecutable(true));
    var preferences = preferences();
    // Found the old way, in Studio's folder, so nothing is remembered for the site yet.
    var file = Files.writeString(preferences.directory().resolve("servers.json"), listed(site));
    var memory =
        SiteMemory.open(
            SiteMemory.prepare(preferences.siteStatesDirectory(), site),
            10,
            (failure, retry) -> {});
    onEdt(() -> memory.begin(state -> state));
    var defaults =
        CommandTestHooks.loadDefaults(site, preferences, null, null, null, memory.state());
    var runs =
        MutationTestRuns.create(
            () ->
                new MutationRuns.Command() {
                  public ProcessRunner.Result run(Invocation invocation) {
                    return new ProcessRunner.Nonzero(1, "", "", ProcessLifecycleFixtures.exited());
                  }

                  public void cancel() {}
                },
            Duration.ofMinutes(1));
    var panel = new AtomicReference<MutationPanel>();
    onEdt(() -> {
      panel.set(
          new MutationPanel(
              site,
              runs,
              MutationReview.Mode.APPLY,
              WorkspaceEngine.fixed(new Engine(exe)),
              MutationReview::capture));
      panel.get().serverInputs().rememberIn(memory);
      panel.get().refreshDefaults(defaults);
      assertEquals(file.toString(), text(panel.get(), "mutationConfiguration"));
      assertEquals("main", text(panel.get(), "mutationServer"));
      assertEquals(PLAN, text(panel.get(), "mutationArtifact"));
      ((JButton) find(panel.get(), "mutationReview")).doClick();
    });
    try {
      await("the review", () -> find(panel.get(), "mutationEdit").isEnabled());
      onEdt(() -> {
        // The file nobody typed is named in full before anything can run.
        ((JToggleButton) find(panel.get(), "mutationExact")).doClick();
        assertEquals(file.toString(), fact(panel.get(), "Servers file"));
        var command = ((JTextComponent) find(panel.get(), "mutationArguments")).getText();
        assertTrue(command.contains("--servers"), command);
        assertTrue(command.contains(file.toString()), command);
        assertTrue(command.contains("main"), command);
        assertFalse(command.contains(KEY), command);
        assertNull(memory.state().serversFile(), "a review alone remembers nothing");
        assertFalse(find(panel.get(), "mutationAcknowledgement").isVisible());
        ((JButton) find(panel.get(), "mutationSubmit")).doClick();
      });
      // Remembered once the run has checked the review again, which it does off this thread.
      await("the run to be let through", () -> memory.state().serversFile() != null);
      onEdt(() -> {
        assertEquals(file, memory.state().serversFile());
        assertEquals("main", memory.state().server());
        assertEquals(new SiteState.ServerFacts(true, 25575), memory.state().serverFacts());
      });
    } finally {
      onEdt(() -> {
        panel.get().close();
        memory.close();
      });
    }
    SiteStateStore.flushWrites().get(10, TimeUnit.SECONDS);
    try (var files = Files.walk(preferences.siteStatesDirectory())) {
      for (var path : files.filter(Files::isRegularFile).toList()) {
        assertFalse(Files.readString(path).contains(KEY), path + " holds the key");
      }
    }
  }

  @Test
  void theDryRunInsideApplyRemembersItsServerWhenItStarts() throws Exception {
    var site = planned();
    var exe = Files.writeString(temp.resolve("exe"), "#!/bin/sh\nexit 1\n");
    assertTrue(exe.toFile().setExecutable(true));
    var preferences = preferences();
    var file = Files.writeString(preferences.directory().resolve("servers.json"), listed(site));
    var memory =
        SiteMemory.open(
            SiteMemory.prepare(preferences.siteStatesDirectory(), site),
            10,
            (failure, retry) -> {});
    onEdt(() -> memory.begin(state -> state));
    var defaults =
        CommandTestHooks.loadDefaults(site, preferences, null, null, null, memory.state());
    var panel = new AtomicReference<MutationPanel>();
    onEdt(() -> {
      panel.set(
          new MutationPanel(
              site,
              new MutationRuns(),
              MutationReview.Mode.APPLY,
              WorkspaceEngine.fixed(new Engine(exe)),
              MutationReview::capture));
      panel.get().serverInputs().rememberIn(memory);
      WorldChangeTestHooks.open(panel.get(), defaults);
    });
    try {
      await("the review", () -> find(panel.get(), "mutationEdit").isEnabled());
      onEdt(() -> {
        assertNull(memory.state().serversFile());
        ((JButton) find(panel.get(), "mutationDryRun")).doClick();
      });
      await("the dry run's inputs to be checked", () -> memory.state().serversFile() != null);
      onEdt(() -> {
        assertEquals(file, memory.state().serversFile());
        assertEquals("main", memory.state().server());
        assertEquals(new SiteState.ServerFacts(true, 25575), memory.state().serverFacts());
      });
      await("the dry run to end", () -> find(panel.get(), "mutationDryRun").isEnabled());
    } finally {
      onEdt(() -> {
        panel.get().close();
        memory.close();
      });
    }
  }

  @ParameterizedTest(name = "dry run = {0}")
  @ValueSource(booleans = {false, true})
  void aConfirmedApplyCannotReplaceALaterChoiceInServers(boolean dryRun) throws Exception {
    var site = planned();
    var preferences = preferences();
    var reviewed = Files.writeString(preferences.directory().resolve("servers.json"), listed(site));
    var chosen =
        Files.writeString(
            temp.resolve("other.json"), "{" + body("other", KEY, site, false, 25576) + "}");
    var exe =
        Files.writeString(
            temp.resolve("ae"),
            """
            #!/bin/sh
            printf '%s\\n' "$@" > "${0%/*}/rehearsed-arguments"
            exit 1
            """);
    assertTrue(exe.toFile().setExecutable(true));
    var memory = memory(preferences, site);
    var gate = new ValidationGate();
    var applied = new AtomicReference<Invocation>();
    var runs = recordingApply(gate, applied);
    var defaults =
        CommandTestHooks.loadDefaults(site, preferences, null, null, null, memory.state());
    var opened = new AtomicReference<MutationPanel>();
    onEdt(() -> {
      var panel =
          new MutationPanel(
              site,
              runs,
              MutationReview.Mode.APPLY,
              WorkspaceEngine.fixed(new Engine(exe)),
              MutationReview::capture);
      opened.set(panel);
      panel.serverInputs().rememberIn(memory);
      CommandTestHooks.readDiskOn(panel.serverInputs(), Runnable::run);
      WorldChangeTestHooks.open(panel, defaults);
    });
    var panel = opened.get();
    try {
      await("the review", () -> find(panel, "mutationEdit").isEnabled());
      onEdt(() -> confirmApply(panel, dryRun));
      assertTrue(gate.entered.await(10, TimeUnit.SECONDS), "command reached validation");
      onEdt(() -> assertNull(memory.state().serversFile(), "validation has yet to run"));
      useThisServer(site, memory, chosen);
      gate.release.countDown();
      assertReviewedDestination(panel, runs, site, reviewed, applied, dryRun);
      assertServerDefaults(site, preferences, memory, chosen);
    } finally {
      gate.release.countDown();
      onEdt(() -> {
        panel.close();
        memory.close();
      });
    }
  }

  // Command ownership resolves the site on the worker before either mode checks the frozen files.
  private static final class ValidationGate {
    private final CountDownLatch entered = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);

    Path resolve(Path path) throws IOException {
      // History also resolves the site, on a SwingWorker, and remains independent of this gate.
      if (Thread.currentThread().isVirtual()) {
        entered.countDown();
        try {
          if (!release.await(10, TimeUnit.SECONDS))
            throw new IOException("Validation held too long");
        } catch (InterruptedException interrupted) {
          Thread.currentThread().interrupt();
          throw new IOException(interrupted);
        }
      }
      return path.toRealPath();
    }
  }

  private static MutationRuns recordingApply(
      ValidationGate gate, AtomicReference<Invocation> seen) {
    return MutationTestRuns.create(
        new SiteCommandOwnership(gate::resolve),
        () ->
            new MutationRuns.Command() {
              public ProcessRunner.Result run(Invocation invocation) {
                seen.set(invocation);
                return new ProcessRunner.Nonzero(1, "", "", ProcessLifecycleFixtures.exited());
              }

              public void cancel() {}
            },
        Duration.ofMinutes(1));
  }

  private static void confirmApply(MutationPanel panel, boolean dryRun) {
    assertEquals("main", text(panel, "mutationServer"));
    if (dryRun) {
      ((JButton) find(panel, "mutationDryRun")).doClick();
    } else {
      ((JButton) find(panel, "mutationSubmit")).doClick();
    }
  }

  private static void useThisServer(Path site, SiteMemory memory, Path file) throws Exception {
    var opened = new AtomicReference<ServerConfigurationPanel>();
    onEdt(() -> {
      var servers =
          new ServerConfigurationPanel(ServerConfiguration::read, (path, name) -> {}, null);
      opened.set(servers);
      var choice = new SiteServerChoice(memory, site, Runnable::run, Runnable::run);
      servers.onUsed(
          site,
          (path, server, answer) ->
              choice.use(
                  path,
                  server.name(),
                  new SiteState.ServerFacts(server.sandbox(), server.port()),
                  answer));
      servers.inspect(file);
    });
    var servers = opened.get();
    var list = (JList<?>) find(servers, "serverConfigurationServers");
    try {
      await("the server in Servers", () -> list.getModel().getSize() == 1);
      onEdt(() -> {
        list.setSelectedIndex(0);
        var use = (JButton) find(servers, "serverConfigurationRemember");
        assertEquals("Use this server", use.getText());
        use.doClick();
      });
      await(
          "the explicit site choice",
          () -> text(servers, "serverConfigurationStatus").startsWith("This site now uses other."));
      onEdt(() -> assertEquals(file, memory.state().serversFile()));
    } finally {
      onEdt(servers::close);
    }
  }

  private void assertReviewedDestination(
      MutationPanel panel,
      MutationRuns runs,
      Path site,
      Path reviewed,
      AtomicReference<Invocation> applied,
      boolean dryRun)
      throws Exception {
    if (dryRun) {
      await(
          "the dry run result",
          () ->
              find(panel, "mutationDryRun").isEnabled()
                  && !text(panel, "mutationDryResult").contains("asking the server"));
      assertEquals(
          List.of(
              "--json",
              "apply",
              PLAN,
              "--dry-run",
              "--server",
              "main",
              "--servers",
              reviewed.toString()),
          Files.readAllLines(temp.resolve("rehearsed-arguments")));
    } else {
      runs.history(site).getFirst().completion().toCompletableFuture().get(10, TimeUnit.SECONDS);
      assertNotNull(applied.get(), "the reviewed command reached the fake runner");
      assertEquals(
          List.of("--json", "apply", PLAN, "--servers", reviewed.toString(), "--server", "main"),
          applied.get().arguments());
    }
  }

  private static void assertServerDefaults(
      Path site, StudioPreferences preferences, SiteMemory memory, Path chosen) throws Exception {
    var remembered = new AtomicReference<SiteState>();
    // Drain the validation callback before reading the result it may have queued on the EDT.
    onEdt(() -> {});
    onEdt(() -> remembered.set(memory.state()));
    assertEquals("other", remembered.get().server());
    assertEquals(chosen, remembered.get().serversFile());
    assertEquals(new SiteState.ServerFacts(false, 25576), remembered.get().serverFacts());

    var defaults =
        CommandTestHooks.loadDefaults(site, preferences, null, null, null, remembered.get());
    onEdt(() -> {
      for (var form : forms(site, preferences)) {
        try {
          form.refresh(defaults);
          assertEquals(chosen.toString(), form.text("Configuration"), form.prefix);
          assertEquals("other", form.text("Server"), form.prefix);
        } finally {
          form.close();
        }
      }
    });
  }

  /// An Apply form for `site`, whose runs end at once without reaching anything.
  private MutationPanel applyForm(
      Path site, StudioPreferences preferences, SiteMemory memory, MutationRuns runs)
      throws Exception {
    var exe = Files.writeString(temp.resolve("exe"), "#!/bin/sh\nexit 1\n");
    assertTrue(exe.toFile().setExecutable(true));
    var panel = new AtomicReference<MutationPanel>();
    onEdt(() -> {
      panel.set(
          new MutationPanel(
              site,
              runs,
              MutationReview.Mode.APPLY,
              WorkspaceEngine.fixed(new Engine(exe)),
              MutationReview::capture));
      panel.get().serverInputs().rememberIn(memory);
    });
    return panel.get();
  }

  private static MutationRuns endingAtOnce() {
    return MutationTestRuns.create(
        () ->
            new MutationRuns.Command() {
              public ProcessRunner.Result run(Invocation invocation) {
                return new ProcessRunner.Nonzero(1, "", "", ProcessLifecycleFixtures.exited());
              }

              public void cancel() {}
            },
        Duration.ofMinutes(1));
  }

  private SiteMemory memory(StudioPreferences preferences, Path site) throws Exception {
    var memory =
        SiteMemory.open(
            SiteMemory.prepare(preferences.siteStatesDirectory(), site),
            10,
            (failure, retry) -> {});
    onEdt(() -> memory.begin(state -> state));
    return memory;
  }

  @Test
  void aFileReplacedAfterTheReviewIsRefusedAndNothingOfItIsRemembered() throws Exception {
    var site = planned();
    var preferences = preferences();
    var file = Files.writeString(preferences.directory().resolve("servers.json"), listed(site));
    var memory = memory(preferences, site);
    var defaults =
        CommandTestHooks.loadDefaults(site, preferences, null, null, null, memory.state());
    var runs = endingAtOnce();
    var panel = applyForm(site, preferences, memory, runs);
    onEdt(() -> WorldChangeTestHooks.open(panel, defaults));
    try {
      await("the review", () -> find(panel, "mutationEdit").isEnabled());
      // Replaced at the same path, after the person read the review of the old one.
      Files.writeString(file, "{" + body("main", KEY, site, false, 25575) + "}");
      onEdt(() -> ((JButton) find(panel, "mutationDryRun")).doClick());
      await(
          "the dry run to be refused",
          () ->
              ((JTextComponent) find(panel, "mutationDryResult"))
                  .getText()
                  .contains("Inputs changed"));
      await("the dry run to end", () -> find(panel, "mutationSubmit").isVisible());
      onEdt(() -> {
        assertNull(memory.state().serversFile(), "a refused dry run remembers nothing");
        ((JButton) find(panel, "mutationSubmit")).doClick();
      });
      await(
          "the run to be refused",
          () -> runs.history(site).size() == 1 && !runs.history(site).get(0).running());
      assertEquals(
          MutationReview.Failure.CHANGED,
          runs.history(site).get(0).observation().orElseThrow().reviewFailure());
      onEdt(() -> assertNull(memory.state().serversFile(), "a refused run remembers nothing"));
    } finally {
      onEdt(() -> {
        panel.close();
        memory.close();
      });
    }
  }

  @Test
  void aFileReplacedWhileApplyIsOpenIsSaidInTheNextReviewBeforeItsFactsAreKept() throws Exception {
    var site = planned();
    var preferences = preferences();
    var file = Files.createDirectories(temp.resolve("machine")).resolve("servers.json");
    Files.writeString(file, entry("main", KEY, site));
    var memory = memory(preferences, site);
    var was = new SiteState.ServerFacts(true, 25575);
    onEdt(() -> memory.update(state -> state.withServers(file, "main", was)));
    var defaults =
        CommandTestHooks.loadDefaults(site, preferences, null, null, null, memory.state());
    assertNull(defaults.serverChoices().notice());
    var panel = applyForm(site, preferences, memory, endingAtOnce());
    onEdt(() -> WorldChangeTestHooks.open(panel, defaults));
    try {
      await("the first review", () -> find(panel, "mutationEdit").isEnabled());
      onEdt(() -> assertNull(find(panel, "mutationServerNotice")));

      Files.writeString(file, "{" + body("main", KEY, site, false, 25575) + "}");
      onEdt(() -> {
        ((JButton) find(panel, "mutationEdit")).doClick();
        ((JButton) find(panel, "mutationReview")).doClick();
      });
      await("the second review", () -> find(panel, "mutationServerNotice") != null);
      onEdt(() -> {
        var notice = (JTextComponent) find(panel, "mutationServerNotice");
        assertTrue(visibleIn(panel, notice));
        assertEquals(
            "Since this site last used it, the server main is no longer marked as a sandbox"
                + " in "
                + file
                + ". Check that it is still the server you mean before you run a command.",
            notice.getText());
        assertEquals(was, memory.state().serverFacts(), "reading the notice keeps nothing");
        ((JCheckBox) find(panel, "mutationAcknowledgement")).doClick();
        ((JButton) find(panel, "mutationSubmit")).doClick();
      });
      // Confirmed with the notice on show, so the new facts are now the site's.
      await("the run to be let through", () -> !was.equals(memory.state().serverFacts()));
      onEdt(() ->
          assertEquals(new SiteState.ServerFacts(false, 25575), memory.state().serverFacts()));
    } finally {
      onEdt(() -> {
        panel.close();
        memory.close();
      });
    }
  }

  @Test
  void aDryRunKeepsWhatTheSiteKnewOfTheServerSoTheNoticeIsStillThereAfterIt() throws Exception {
    var site = planned();
    var preferences = preferences();
    var file = Files.createDirectories(temp.resolve("machine")).resolve("servers.json");
    // The site last used main as a sandbox. The file now says it is not one.
    Files.writeString(file, "{" + body("main", KEY, site, false, 25575) + "}");
    var memory = memory(preferences, site);
    var was = new SiteState.ServerFacts(true, 25575);
    onEdt(() -> memory.update(state -> state.withServers(file, "main", was)));
    var defaults =
        CommandTestHooks.loadDefaults(site, preferences, null, null, null, memory.state());
    var panel = applyForm(site, preferences, memory, endingAtOnce());
    onEdt(() -> {
      // The disk is read where remembering is asked for, on the event thread, so what the dry
      // run remembers is settled before its end is on show.
      CommandTestHooks.readDiskOn(panel.serverInputs(), Runnable::run);
      WorldChangeTestHooks.open(panel, defaults);
      ((JButton) find(panel, "mutationReview")).doClick();
    });
    try {
      await("the review", () -> find(panel, "mutationServerNotice") != null);
      onEdt(() -> ((JButton) find(panel, "mutationDryRun")).doClick());
      await(
          "the dry run to end",
          () ->
              find(panel, "mutationDryRun").isEnabled()
                  && !((JTextComponent) find(panel, "mutationDryResult"))
                      .getText()
                      .contains("asking the server"));
      onEdt(() -> {
        assertEquals(file, memory.state().serversFile());
        assertEquals("main", memory.state().server());
        assertEquals(was, memory.state().serverFacts(), "a dry run confirms no change");
        ((JButton) find(panel, "mutationEdit")).doClick();
        ((JButton) find(panel, "mutationReview")).doClick();
      });
      await(
          "the next review",
          () -> {
            var submit = find(panel, "mutationSubmit");
            return submit != null && submit.isVisible();
          });
      onEdt(() -> {
        var notice = (JTextComponent) find(panel, "mutationServerNotice");
        assertNotNull(notice, "the change is still said after a dry run");
        assertTrue(visibleIn(panel, notice));
        assertTrue(notice.getText().contains("no longer marked as a sandbox"));
        ((JCheckBox) find(panel, "mutationAcknowledgement")).doClick();
        ((JButton) find(panel, "mutationSubmit")).doClick();
      });
      // A real run confirmed with the notice on show is what makes the new facts the known ones.
      await(
          "the run to be let through",
          () -> new SiteState.ServerFacts(false, 25575).equals(memory.state().serverFacts()));
    } finally {
      onEdt(() -> {
        panel.close();
        memory.close();
      });
    }
  }

  // ---- how the states look ----

  @Test
  void theStatesOfALostOrChangedServerAreShotInEveryTheme() throws Exception {
    var site = site();
    var preferences = preferences();
    var folder = Files.createDirectories(temp.resolve("machine"));
    var gone = SiteState.empty().withServers(folder.resolve("moved.json"), "sandbox", null);
    var fileGone = CommandTestHooks.loadDefaults(site, preferences, null, null, null, gone);
    var file = folder.resolve("servers.json");
    var remembered =
        SiteState.empty().withServers(file, "sandbox", new SiteState.ServerFacts(true, 25575));
    Files.writeString(file, entry("live", KEY, temp.resolve("elsewhere")));
    var serverGone = CommandTestHooks.loadDefaults(site, preferences, null, null, null, remembered);
    Files.writeString(file, entry("live", KEY, site));
    var pick = CommandTestHooks.loadDefaults(site, preferences, null, null, null, remembered);
    Files.writeString(file, "{" + body("sandbox", KEY, site, false, 25575) + "}");
    var changed = CommandTestHooks.loadDefaults(site, preferences, null, null, null, remembered);
    assertNotNull(changed.serverChoices().notice());

    var output = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
    Files.createDirectories(output);
    for (var theme : Theme.values()) {
      onEdt(() -> {
        StudioTheme.install(theme);
        var shots =
            Map.of(
                "apply-servers-file-gone", fileGone,
                "apply-server-gone", serverGone,
                "apply-server-gone-pick", pick,
                "apply-server-changed", changed);
        for (var shot : shots.entrySet()) {
          var form = form("mutation", site, preferences);
          try {
            // As in a workspace, where the second offer has a Servers window to open.
            form.onRecovery(request -> {});
            form.refresh(shot.getValue());
            var panel = form.panel;
            panel.setSize(panel.getPreferredSize());
            layout(panel);
            // The message wraps to the width it was given, so the height is asked again.
            panel.setSize(panel.getWidth(), panel.getPreferredSize().height);
            layout(panel);
            var message = form.find("ConfigurationProblem");
            assertTrue(visibleIn(panel, message), shot.getKey());
            var bounds =
                SwingUtilities.convertRectangle(message.getParent(), message.getBounds(), panel);
            assertTrue(
                bounds.x >= 0 && bounds.x + bounds.width <= panel.getWidth(),
                shot.getKey() + " message stays inside the form: " + bounds);
            var image =
                new BufferedImage(panel.getWidth(), panel.getHeight(), BufferedImage.TYPE_INT_RGB);
            var graphics = image.createGraphics();
            panel.printAll(graphics);
            graphics.dispose();
            ImageIO.write(
                image, "png", output.resolve(shot.getKey() + "-" + theme.id() + ".png").toFile());
          } finally {
            form.close();
          }
        }
      });
    }
  }

  private static void layout(Component component) {
    component.doLayout();
    if (component instanceof Container container) {
      for (var child : container.getComponents()) layout(child);
    }
  }

  // ---- the forms ----

  /// One of the forms that name a server, behind what the tests ask of each alike.
  private static final class Form {
    final String prefix;
    final JComponent panel;

    Form(String prefix, JComponent panel) {
      this.prefix = prefix;
      this.panel = panel;
    }

    private String field() {
      return panel instanceof MutationPanel ? "mutation" : prefix;
    }

    Component find(String suffix) {
      var found = SiteServersTest.find(panel, field() + suffix);
      assertNotNull(found, field() + suffix);
      return found;
    }

    String text(String suffix) {
      return ((JTextComponent) find(suffix)).getText();
    }

    String command() {
      return panel instanceof MutationPanel ? "Review" : "Run";
    }

    ServerInputs inputs() {
      return panel instanceof MutationPanel mutation
          ? mutation.serverInputs()
          : CommandTestHooks.serverInputs((LocalCommandPanel) panel);
    }

    void refresh(CommandDefaults defaults) {
      if (panel instanceof MutationPanel mutation) mutation.refreshDefaults(defaults);
      else ((LocalCommandPanel) panel).refreshDefaults(defaults);
    }

    void onRecovery(Consumer<ServerInputs.Recovery> recover) {
      inputs().onRecovery(recover);
    }

    /// The offers a blocked form shows, in the order it shows them.
    List<String> offers() {
      var row = find("ConfigurationChooseFile").getParent();
      assertTrue(visibleIn(panel, row));
      var labels = new ArrayList<String>();
      for (var child : row.getComponents()) {
        if (child instanceof JButton button && button.isVisible()) labels.add(button.getText());
      }
      return labels;
    }

    void close() {
      if (panel instanceof MutationPanel mutation) mutation.close();
      else ((LocalCommandPanel) panel).close();
    }
  }

  private static Form form(String prefix, Path site, StudioPreferences preferences) {
    var engine = WorkspaceEngine.fixed(new Engine(site.resolve("ae")));
    switch (prefix) {
      case "mutation", "rollback" -> {
        return new Form(
            prefix,
            new MutationPanel(
                site,
                new MutationRuns(),
                prefix.equals("mutation")
                    ? MutationReview.Mode.APPLY
                    : MutationReview.Mode.ROLLBACK,
                engine,
                (m, e, s, c, n, id) -> fail("No world command should run")));
      }
      case "applyDryRun" -> {
        var panel = WorldChangeTestHooks.dryRunPanel(site, preferences, () -> {});
        CommandTestHooks.attachEngine(panel, engine);
        return new Form(prefix, panel);
      }
      default -> {
        var panel =
            PlanTestHooks.fetchWorldPanel(
                site, preferences, () -> {}, ignored -> fail("No fetch should run"));
        CommandTestHooks.attachEngine(panel, engine);
        return new Form(prefix, panel);
      }
    }
  }

  private static List<Form> forms(Path site, StudioPreferences preferences) {
    return List.of(
        form("mutation", site, preferences),
        form("rollback", site, preferences),
        form("applyDryRun", site, preferences),
        form("fetchWorld", site, preferences));
  }

  /// Every form says `message`, offers a file to choose and then a server to add, and runs nothing.
  private void blockedEverywhere(
      Path site,
      StudioPreferences preferences,
      CommandDefaults defaults,
      String message,
      ServerInputs.Recovery added)
      throws Exception {
    onEdt(() -> {
      for (var form : forms(site, preferences)) {
        try {
          var recoveries = new ArrayList<ServerInputs.Recovery>();
          form.onRecovery(recoveries::add);
          form.refresh(defaults);
          assertEquals(message, form.text("ConfigurationProblem"), form.prefix);
          assertTrue(visibleIn(form.panel, form.find("ConfigurationProblem")), form.prefix);
          assertEquals(
              List.of("Choose a servers file…", "Add server…"), form.offers(), form.prefix);
          assertTrue(form.inputs().blocked(), form.prefix);
          assertFalse(Buttons.acts((AbstractButton) form.find(form.command())), form.prefix);
          assertEquals("", form.text("Server"), form.prefix);
          assertFalse(visibleIn(form.panel, form.find("Server")), form.prefix);
          ((JButton) form.find("ConfigurationRecovery")).doClick();
          assertEquals(List.of(added), recoveries, form.prefix);
        } finally {
          form.close();
        }
      }
    });
  }

  // ---- fixtures ----

  private Path site() throws Exception {
    var site = Files.createDirectories(temp.resolve("site"));
    Files.writeString(site.resolve("site.ae"), "site s {}\n");
    return site;
  }

  /// A site with one plan, which an Apply can review.
  private Path planned() throws Exception {
    var site = site();
    Path source = Path.of("src/test/resources/contracts/plan-directory/one-box/.ae");
    try (var paths = Files.walk(source)) {
      for (Path path : paths.toList()) {
        Path target = site.resolve(".ae").resolve(source.relativize(path).toString());
        if (Files.isDirectory(path)) Files.createDirectories(target);
        else Files.copy(path, target);
      }
    }
    return site;
  }

  private StudioPreferences preferences() throws Exception {
    var config = Files.createDirectories(temp.resolve("config"));
    return new StudioPreferences(config.resolve("preferences.properties"));
  }

  private static String listed(Path site) {
    return entry("main", KEY, site);
  }

  private static String entry(String name, String key, Path site) {
    return "{" + body(name, key, site) + "}\n";
  }

  private static String body(String name, String key, Path site) {
    return body(name, key, site, true, 25575);
  }

  private static String body(String name, String key, Path site, boolean sandbox, int port) {
    return "\""
        + name
        + "\":{\"key\":\""
        + key
        + "\",\"port\":"
        + port
        + ",\"sandbox\":"
        + sandbox
        + ",\"sites\":[\""
        + site.toAbsolutePath()
        + "\"]}";
  }

  private static FileBrowser choosing(Path file) {
    return new FileBrowser() {
      public Optional<Path> folder(Component parent, String title, String result, Path start) {
        return Optional.empty();
      }

      public Optional<Path> file(
          Component parent, String title, String result, Path start, String extension) {
        return Optional.of(file);
      }
    };
  }

  private static LocalCommandRuns.BatchRun succeeding(List<Invocation> frozen) {
    return new LocalCommandRuns.BatchRun() {
      public List<Invocation> invocations() {
        return frozen;
      }

      public RenderBatch.Result run(LocalCommandRuns.Entry progress) {
        return new RenderBatch.Result(
            frozen.stream()
                .map(invocation ->
                    new RenderBatch.Child(
                        invocation,
                        RenderBatch.Status.RENDERED,
                        new CommandReport("Stored", "", "")))
                .toList(),
            false,
            false);
      }

      public void cancel() {}
    };
  }

  /// The value of a fact in a review, by the label beside it.
  private static String fact(Container root, String label) {
    for (var child : root.getComponents()) {
      // The hidden input form has a label of the same name, over the file's short name.
      if (!child.isVisible()) continue;
      if (child instanceof JLabel found
          && label.equals(found.getText())
          && found.getLabelFor() instanceof JTextComponent value) {
        return value.getText();
      }
      if (child instanceof Container nested) {
        var value = fact(nested, label);
        if (value != null) return value;
      }
    }
    return null;
  }

  private static String text(Container root, String name) {
    return ((JTextComponent) find(root, name)).getText();
  }

  private static boolean visibleIn(Container root, Component component) {
    while (component != root) {
      if (!component.isVisible()) return false;
      component = component.getParent();
    }
    return true;
  }

  private static Component find(Container root, String name) {
    for (var child : root.getComponents()) {
      if (name.equals(child.getName())) return child;
      if (child instanceof Container nested) {
        var found = find(nested, name);
        if (found != null) return found;
      }
    }
    return null;
  }

  private interface Task {
    void run() throws Exception;
  }

  private static void onEdt(Task task) throws Exception {
    var failure = new AtomicReference<Throwable>();
    SwingUtilities.invokeAndWait(() -> {
      try {
        task.run();
      } catch (Throwable thrown) {
        failure.set(thrown);
      }
    });
    if (failure.get() instanceof Error error) throw error;
    if (failure.get() instanceof Exception exception) throw exception;
  }

  private static void await(String what, BooleanSupplier condition) throws Exception {
    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (System.nanoTime() < end) {
      var met = new AtomicReference<>(false);
      SwingUtilities.invokeAndWait(() -> met.set(condition.getAsBoolean()));
      if (met.get()) return;
      Thread.sleep(10);
    }
    throw new AssertionError("timed out waiting for " + what);
  }

  /// "Use this server" is where a servers file becomes the site's, so a file in the site's folder
  /// is refused there too, whatever let it through before. Where the file is is read from the disk
  /// off the event thread, so two choices made close together can be checked in either order: the
  /// later one is the site's all the same, and each choice is answered with what became of it.
  @Test
  void useThisServerTakesTheLatestChoiceAndNeverAServersFileInTheSite(@TempDir Path temporary)
      throws Exception {
    Path temp = temporary.toRealPath();
    Path site = Files.createDirectories(temp.resolve("site"));
    Path outside = Files.createDirectories(temp.resolve("machine")).resolve("servers.json");
    Path inside = site.resolve("servers.json");
    Files.writeString(outside, "{}");
    Files.writeString(inside, "{}");
    var memory =
        SiteMemory.open(
            SiteMemory.prepare(temp.resolve("config/sites"), site), 10, (failure, retry) -> {});
    var facts = new SiteState.ServerFacts(true, 25575);
    // The checks wait here for the test to run them in the order it wants, on the event thread.
    var checks = new ArrayList<Runnable>();
    var answers = new ArrayList<String>();
    var choice = new SiteServerChoice(memory, site, checks::add, Runnable::run);
    SwingUtilities.invokeAndWait(() -> {
      memory.begin(state -> state);
      choice.use(inside, "main", facts, outcome -> answers.add("inside " + outcome));
      assertEquals(List.of(), answers, "nothing is answered before the check");
      checks.removeFirst().run();
      assertEquals(List.of("inside IN_SITE"), answers);
      assertNull(memory.state().serversFile());

      // Two choices, and the check of the later one ends first.
      answers.clear();
      choice.use(outside, "first", facts, outcome -> answers.add("first " + outcome));
      choice.use(outside, "second", facts, outcome -> answers.add("second " + outcome));
      checks.removeLast().run();
      assertEquals(List.of("second USED"), answers);
      assertEquals("second", memory.state().server());
      checks.removeLast().run();
      assertEquals(List.of("second USED", "first REPLACED"), answers);
      assertEquals("second", memory.state().server(), "the earlier choice does not land late");

      // The same two with their checks ending in the order they were made.
      answers.clear();
      choice.use(outside, "third", facts, outcome -> answers.add("third " + outcome));
      choice.use(outside, "fourth", facts, outcome -> answers.add("fourth " + outcome));
      checks.removeFirst().run();
      assertEquals(List.of("third REPLACED"), answers);
      assertEquals("second", memory.state().server(), "not the site's even for a moment");
      checks.removeFirst().run();
      assertEquals(List.of("third REPLACED", "fourth USED"), answers);
      assertEquals("fourth", memory.state().server());

      // A file in the site chosen last is refused, and the site keeps what it had.
      answers.clear();
      choice.use(inside, "other", facts, outcome -> answers.add("other " + outcome));
      checks.removeFirst().run();
      assertEquals(List.of("other IN_SITE"), answers);
      assertEquals(outside, memory.state().serversFile());
      assertEquals("fourth", memory.state().server());
      assertEquals(facts, memory.state().serverFacts());

      // A site Studio keeps nothing for is answered at once, with no check to wait for.
      new SiteServerChoice(null, site, checks::add, Runnable::run)
          .use(outside, "main", facts, outcome -> answers.add("none " + outcome));
      assertEquals(List.of("other IN_SITE", "none NOT_KEPT"), answers);
      assertEquals(List.of(), checks);

      // A check that fails is answered for, and the file it could not place is not taken.
      answers.clear();
      for (Throwable thrown :
          List.of(new IllegalStateException("no disk"), new StackOverflowError())) {
        var failing =
            CommandTestHooks.serverChoice(
                memory,
                site,
                checks::add,
                Runnable::run,
                (root, file) -> {
                  if (thrown instanceof Error error) throw error;
                  throw (RuntimeException) thrown;
                });
        failing.use(
            temp.resolve("other.json"), "late", facts, outcome -> answers.add("" + outcome));
        checks.removeFirst().run();
      }
      assertEquals(List.of("NOT_CHECKED", "NOT_CHECKED"), answers);
      assertEquals(outside, memory.state().serversFile());
      assertEquals("fourth", memory.state().server());
      memory.close();
    });
  }
}
