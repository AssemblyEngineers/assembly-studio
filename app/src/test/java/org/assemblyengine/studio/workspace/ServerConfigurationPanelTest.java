package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.Point;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.JList;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.contracts.ServerConfiguration;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ServerConfigurationPanelTest {
  @TempDir Path temporary;

  @org.junit.jupiter.api.BeforeEach
  void installTheme() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
  }

  @Test
  void loadingThroughAnAliasShowsAndSavesTheRealFile() throws Exception {
    var root = temporary.toRealPath();
    var directory = Files.createDirectory(root.resolve("configuration"));
    var file = directory.resolve("servers.json");
    Files.writeString(
        file, "{\"alpha\":{\"key\":\"a\",\"port\":1,\"sandbox\":true,\"sites\":[\"/site\"]}}");
    var alias = Files.createSymbolicLink(root.resolve("alias"), directory);
    var savedPath = new AtomicReference<Path>();
    var panel = new AtomicReference<ServerConfigurationPanel>();
    SwingUtilities.invokeAndWait(() -> {
      panel.set(
          new ServerConfigurationPanel(
              ServerConfiguration::read, (path, name) -> savedPath.set(path), null));
      field(panel.get()).setText(alias.resolve("servers.json").toString());
      button(panel.get(), "Load").doClick();
    });
    waitFor(() -> list(panel.get()).getModel().getSize() == 1);
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(file.toString(), field(panel.get()).getText());
      list(panel.get()).setSelectedIndex(0);
      button(panel.get(), "Remember").doClick();
    });
    waitFor(() -> savedPath.get() != null);
    assertEquals(file, savedPath.get());
    SwingUtilities.invokeAndWait(panel.get()::close);
  }

  @Test
  void reloadPreservesSurvivingSelectionAndRejectsRemovedOrUnreadableSelection() throws Exception {
    Path file = temporary.resolve("servers.json");
    String alpha = "\"alpha\":{\"key\":\"a\",\"port\":1,\"sandbox\":true,\"sites\":[\"/a\"]}";
    String beta = "\"beta\":{\"key\":\"b\",\"port\":2,\"sandbox\":false,\"sites\":[\"/b\"]}";
    Files.writeString(file, "{" + alpha + "," + beta + "}");
    var panel = new AtomicReference<ServerConfigurationPanel>();
    SwingUtilities.invokeAndWait(() -> {
      panel.set(new ServerConfigurationPanel(ServerConfiguration::read, (path, name) -> {}, null));
      field(panel.get()).setText(file.toString());
      button(panel.get(), "Load").doClick();
    });
    waitFor(() -> list(panel.get()).getModel().getSize() == 2);
    SwingUtilities.invokeAndWait(() -> {
      list(panel.get()).setSelectedIndex(1);
      assertTrue(button(panel.get(), "Remember").isEnabled());
      button(panel.get(), "Load").doClick();
      assertTrue(
          org.assemblyengine.studio.ui.Buttons.isBlocked(
              (javax.swing.AbstractButton) button(panel.get(), "Remember")));
    });
    waitFor(() ->
        ((JTextArea) find(panel.get(), "serverConfigurationStatus"))
            .getText()
            .contains("Selection restored"));
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(
          "beta", ((ServerConfiguration.Server) list(panel.get()).getSelectedValue()).name());
      assertTrue(button(panel.get(), "Remember").isEnabled());
      assertTrue(
          ((JTextArea) find(panel.get(), "serverConfigurationDetails")).getText().contains("beta"));
      field(panel.get()).setText(temporary.resolve("other.json").toString());
      assertNull(list(panel.get()).getSelectedValue());
      assertEquals(0, list(panel.get()).getModel().getSize());
      assertTrue(
          org.assemblyengine.studio.ui.Buttons.isBlocked(
              (javax.swing.AbstractButton) button(panel.get(), "Remember")));
      field(panel.get()).setText(file.toString());
      button(panel.get(), "Load").doClick();
    });
    waitFor(() -> list(panel.get()).getModel().getSize() == 2);
    SwingUtilities.invokeAndWait(() -> list(panel.get()).setSelectedIndex(1));
    Files.writeString(file, "{" + alpha + "}");
    SwingUtilities.invokeAndWait(() -> button(panel.get(), "Load").doClick());
    waitFor(() ->
        ((JTextArea) find(panel.get(), "serverConfigurationStatus"))
            .getText()
            .contains("no longer"));
    SwingUtilities.invokeAndWait(() -> {
      assertNull(list(panel.get()).getSelectedValue());
      assertTrue(
          org.assemblyengine.studio.ui.Buttons.isBlocked(
              (javax.swing.AbstractButton) button(panel.get(), "Remember")));
      list(panel.get()).setSelectedIndex(0);
    });
    Files.delete(file);
    SwingUtilities.invokeAndWait(() -> button(panel.get(), "Load").doClick());
    waitFor(() ->
        ((JTextArea) find(panel.get(), "serverConfigurationStatus"))
            .getText()
            .contains("could not load the servers file"));
    SwingUtilities.invokeAndWait(() -> {
      assertNull(list(panel.get()).getSelectedValue());
      assertEquals(0, list(panel.get()).getModel().getSize());
      assertTrue(
          org.assemblyengine.studio.ui.Buttons.isBlocked(
              (javax.swing.AbstractButton) button(panel.get(), "Remember")));
      field(panel.get()).setText(temporary.resolve("other.json").toString());
      assertEquals(0, list(panel.get()).getModel().getSize());
      assertTrue(
          org.assemblyengine.studio.ui.Buttons.isBlocked(
              (javax.swing.AbstractButton) button(panel.get(), "Remember")));
      panel.get().close();
    });
  }

  @Test
  void inspectsWithoutCredentialsAndInvalidatesChangedPath() throws Exception {
    Path file = temporary.resolve("servers.json");
    Files.writeString(
        file,
        "{\"alpha\":{\"key\":\"secret-token\",\"port\":25565,\"sandbox\":true,\"sites\":[\"/site\"]}}");
    var panel = new AtomicReference<ServerConfigurationPanel>();
    SwingUtilities.invokeAndWait(() -> {
      panel.set(new ServerConfigurationPanel(null));
      field(panel.get()).setText(file.toString());
      button(panel.get(), "Load").doClick();
    });
    waitFor(() -> list(panel.get()).getModel().getSize() == 1);
    SwingUtilities.invokeAndWait(() -> {
      list(panel.get()).setSelectedIndex(0);
      String details = ((JTextArea) find(panel.get(), "serverConfigurationDetails")).getText();
      assertTrue(details.contains("alpha"));
      assertTrue(details.contains("25565"));
      assertTrue(details.contains("/site"));
      assertFalse(details.contains("secret-token"));
      assertTrue(
          org.assemblyengine.studio.ui.Buttons.isBlocked(
              (javax.swing.AbstractButton) button(panel.get(), "Remember")));
      field(panel.get()).setText(temporary.resolve("other").toString());
      assertEquals(0, list(panel.get()).getModel().getSize());
      assertTrue(((JTextArea) find(panel.get(), "serverConfigurationDetails")).getText().isEmpty());
      panel.get().close();
    });
  }

  @Test
  void saveBindsLoadedSelectionAndFailureKeepsPriorReference() throws Exception {
    Path file = temporary.resolve("servers.json");
    Files.writeString(
        file,
        "{\"alpha\":{\"key\":\"secret\",\"port\":1,\"sandbox\":false,\"sites\":[\"/site\"]}}");
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var captured = new AtomicReference<String>();
    var panel = new AtomicReference<ServerConfigurationPanel>();
    SwingUtilities.invokeAndWait(() -> {
      panel.set(
          new ServerConfigurationPanel(
              ServerConfiguration::read,
              (path, name) -> {
                captured.set(path + "/" + name);
                entered.countDown();
                try {
                  release.await();
                } catch (InterruptedException e) {
                  Thread.currentThread().interrupt();
                }
                throw new IOException("secret");
              },
              new org.assemblyengine.studio.settings.StudioPreferences.ServerSelection(
                  temporary.resolve("old"), "old")));
      field(panel.get()).setText(file.toString());
      button(panel.get(), "Load").doClick();
    });
    waitFor(() -> list(panel.get()).getModel().getSize() == 1);
    SwingUtilities.invokeAndWait(() -> {
      list(panel.get()).setSelectedIndex(0);
      button(panel.get(), "Remember").doClick();
      assertFalse(field(panel.get()).isEnabled());
      assertFalse(list(panel.get()).isEnabled());
    });
    assertTrue(entered.await(5, TimeUnit.SECONDS));
    assertEquals(file.toRealPath() + "/alpha", captured.get());
    release.countDown();
    waitFor(() ->
        ((JTextArea) find(panel.get(), "serverConfigurationStatus"))
            .getText()
            .contains("couldn’t save"));
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(
          ((JTextArea) find(panel.get(), "serverConfigurationSaved")).getText().contains("old"));
      assertFalse(
          ((JTextArea) find(panel.get(), "serverConfigurationStatus"))
              .getText()
              .contains("secret"));
      panel.get().close();
    });
  }

  @Test
  void useThisServerTellsTheOpenSiteOnlyOnceTheChoiceIsSaved() throws Exception {
    Path file = temporary.resolve("servers.json");
    Files.writeString(
        file,
        "{\"alpha\":{\"key\":\"secret\",\"port\":1,\"sandbox\":false,\"sites\":[\"/site\"]}}");
    var fail = new AtomicBoolean(true);
    var used = new java.util.concurrent.CopyOnWriteArrayList<String>();
    // The file's one server lists /site.
    var openSite = new AtomicReference<>(Path.of("/site"));
    var panel = new AtomicReference<ServerConfigurationPanel>();
    SwingUtilities.invokeAndWait(() -> {
      panel.set(
          new ServerConfigurationPanel(
              ServerConfiguration::read,
              (path, name) -> {
                if (fail.get()) throw new IOException("disk");
              },
              null));
      panel
          .get()
          .onUsed(
              openSite.get(),
              (path, server, answer) -> {
                used.add(path + " " + server.name());
                answer.accept(SiteServerChoice.Outcome.USED);
              });
      // A form that could not read a file opens it here, already loading.
      panel.get().inspect(file);
    });
    waitFor(() -> list(panel.get()).getModel().getSize() == 1);
    SwingUtilities.invokeAndWait(() -> {
      list(panel.get()).setSelectedIndex(0);
      button(panel.get(), "Remember").doClick();
    });
    waitFor(() ->
        ((JTextArea) find(panel.get(), "serverConfigurationStatus"))
            .getText()
            .contains("couldn’t save"));
    assertEquals(java.util.List.of(), used);
    fail.set(false);
    SwingUtilities.invokeAndWait(() -> button(panel.get(), "Remember").doClick());
    waitFor(() -> !used.isEmpty());
    assertEquals(java.util.List.of(file.toRealPath() + " alpha"), used);
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(
          "This site now uses alpha. It is also the default for sites that remember no server."
              + " Server readiness is not checked.",
          status(panel.get()));
      panel.get().close();
    });
  }

  /// The site checks where the servers file is before it takes a server, and answers afterwards.
  /// The window says the site uses the server only once it has answered that it does, says why when
  /// it does not, and shows the answer to the latest choice only.
  @Test
  void useThisServerSaysTheSiteUsesItOnlyWhenTheSiteAnswers() throws Exception {
    Path file = temporary.resolve("servers.json");
    Files.writeString(
        file,
        "{\"alpha\":{\"key\":\"secret\",\"port\":1,\"sandbox\":false,\"sites\":[\"/site\"]}}");
    var answers =
        new java.util.concurrent.CopyOnWriteArrayList<
            java.util.function.Consumer<SiteServerChoice.Outcome>>();
    var panel = new AtomicReference<ServerConfigurationPanel>();
    SwingUtilities.invokeAndWait(() -> {
      panel.set(new ServerConfigurationPanel(ServerConfiguration::read, (path, name) -> {}, null));
      panel.get().onUsed(Path.of("/site"), (path, server, answer) -> answers.add(answer));
      panel.get().inspect(file);
    });
    waitFor(() -> list(panel.get()).getModel().getSize() == 1);
    String isDefault = "alpha is now the default for sites that remember no server.";
    String waiting = isDefault + " Checking it for this site…";
    String uses =
        "This site now uses alpha. It is also the default for sites that remember no server."
            + " Server readiness is not checked.";
    SwingUtilities.invokeAndWait(() -> {
      list(panel.get()).setSelectedIndex(0);
      button(panel.get(), "Remember").doClick();
    });
    waitFor(() -> answers.size() == 1);
    SwingUtilities.invokeAndWait(() -> {
      // The choice is saved and the site has not answered: nothing is claimed for the site.
      assertEquals(waiting, status(panel.get()));
      // Chosen again before the first answer came.
      button(panel.get(), "Remember").doClick();
    });
    waitFor(() -> answers.size() == 2);
    Path real = file.toRealPath();
    String inSite =
        isDefault
            + " This site’s server is unchanged, because "
            + file.toRealPath()
            + " is in this site’s folder. A servers file holds keys and must not be in a site"
            + " folder.";
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(waiting, status(panel.get()));
      // The answer to the earlier choice comes late, and is not what the window shows.
      answers.get(0).accept(SiteServerChoice.Outcome.USED);
      assertEquals(waiting, status(panel.get()));
      answers.get(1).accept(SiteServerChoice.Outcome.IN_SITE);
      assertEquals(inSite, status(panel.get()));
      button(panel.get(), "Remember").doClick();
    });
    waitFor(() -> answers.size() == 3);
    SwingUtilities.invokeAndWait(() -> {
      answers.get(2).accept(SiteServerChoice.Outcome.REPLACED);
      assertEquals(waiting, status(panel.get()), "the later choice has its own answer");
      answers.get(2).accept(SiteServerChoice.Outcome.USED);
      assertEquals(uses, status(panel.get()));
      button(panel.get(), "Remember").doClick();
    });
    waitFor(() -> answers.size() == 4);
    SwingUtilities.invokeAndWait(() -> {
      answers.get(3).accept(SiteServerChoice.Outcome.NOT_KEPT);
      assertEquals(
          isDefault
              + " This site’s server is unchanged, because Studio’s preferences are"
              + " unavailable.",
          status(panel.get()));
      button(panel.get(), "Remember").doClick();
    });
    waitFor(() -> answers.size() == 5);
    SwingUtilities.invokeAndWait(() -> {
      answers.get(4).accept(SiteServerChoice.Outcome.NOT_CHECKED);
      assertEquals(
          isDefault
              + " This site’s server is unchanged, because Studio could not check where "
              + real
              + " is. Choose Use this server to try again.",
          status(panel.get()),
          "a check that failed is said, and the window does not go on saying it is checking");
      panel.get().close();
      // A window that is closed shows nothing more.
      answers.get(3).accept(SiteServerChoice.Outcome.USED);
      assertFalse(status(panel.get()).startsWith("This site now uses"));
    });
  }

  @Test
  void useThisServerLeavesASiteTheServerDoesNotListAsItWasAndSaysSo() throws Exception {
    Path file = temporary.resolve("servers.json");
    Files.writeString(
        file,
        "{\"alpha\":{\"key\":\"secret\",\"port\":1,\"sandbox\":false,\"sites\":[\"/site\"]}}");
    var saved = new java.util.concurrent.CopyOnWriteArrayList<String>();
    var used = new java.util.concurrent.CopyOnWriteArrayList<String>();
    var panel = new AtomicReference<ServerConfigurationPanel>();
    SwingUtilities.invokeAndWait(() -> {
      panel.set(
          new ServerConfigurationPanel(
              ServerConfiguration::read, (path, name) -> saved.add(name), null));
      panel
          .get()
          .onUsed(
              Path.of("/another-site"),
              (path, server, answer) -> {
                used.add(server.name());
                answer.accept(SiteServerChoice.Outcome.USED);
              });
      panel.get().inspect(file);
    });
    waitFor(() -> list(panel.get()).getModel().getSize() == 1);
    SwingUtilities.invokeAndWait(() -> {
      list(panel.get()).setSelectedIndex(0);
      button(panel.get(), "Remember").doClick();
    });
    waitFor(() -> status(panel.get()).contains("default"));
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(
          "alpha is now the default for sites that remember no server. This site’s server is"
              + " unchanged, because alpha does not list it. Choose Add site to use it here.",
          status(panel.get()));
      panel.get().close();
    });
    // Studio's own default is still saved; only the open site is left alone.
    assertEquals(java.util.List.of("alpha"), saved);
    assertEquals(java.util.List.of(), used);
  }

  // ---- what a command form sends here to be put right ----

  private static final String OTHER =
      "{\"other\":{\"key\":\"b3RoZXI=\",\"port\":2,\"sandbox\":false,\"sites\":[\"/elsewhere\"]}}";

  /// The open site's folder, as a form gives it.
  private Path site() {
    try {
      return temporary.toRealPath().resolve("site");
    } catch (IOException failure) {
      throw new java.io.UncheckedIOException(failure);
    }
  }

  /// What the open site was offered, as `file server`.
  private final java.util.List<String> taken = new java.util.concurrent.CopyOnWriteArrayList<>();

  /// A panel whose edits are confirmed as a person would, adding a server called `added`.
  private ServerConfigurationPanel recovering(java.util.List<String> edits) throws Exception {
    var panel = new AtomicReference<ServerConfigurationPanel>();
    SwingUtilities.invokeAndWait(() -> {
      panel.set(new ServerConfigurationPanel(ServerConfiguration::read, (path, name) -> {}, null));
      panel
          .get()
          .onUsed(
              site(),
              (path, server, answer) -> {
                taken.add(path + " " + server.name());
                answer.accept(SiteServerChoice.Outcome.USED);
              });
      panel
          .get()
          .editing((parent, file, mode, selected, newSite, written) -> {
            edits.add(mode + " " + file.path() + " " + newSite);
            try {
              var plan =
                  mode == ServerEditPanel.Mode.ADD_SITE
                      ? file.addSite(selected.name(), newSite)
                      : file.add(
                          new ServerConfiguration.Server(
                              "added",
                              25575,
                              true,
                              java.util.List.of(newSite),
                              new org.assemblyengine.studio.contracts.ServerKey("YWRkZWQ=")));
              assertTrue(plan.valid(), plan.problems().toString());
              plan.write();
            } catch (IOException failure) {
              throw new java.io.UncheckedIOException(failure);
            }
            written.run();
            return null;
          });
    });
    return panel.get();
  }

  private static java.util.List<String> names(Path file) throws Exception {
    return ServerConfiguration.read(file).servers().stream()
        .map(ServerConfiguration.Server::name)
        .sorted()
        .toList();
  }

  private void recover(
      ServerConfigurationPanel panel,
      Path configuration,
      ServerChoices.Trouble trouble,
      Path folder)
      throws Exception {
    SwingUtilities.invokeAndWait(
        () -> panel.recover(new ServerInputs.Recovery(configuration, trouble), site(), folder));
  }

  private static String status(ServerConfigurationPanel panel) {
    return ((JTextArea) find(panel, "serverConfigurationStatus")).getText();
  }

  @Test
  void addingAServerToAFileThatLostOneKeepsTheServersItStillHas() throws Exception {
    Path file = temporary.toRealPath().resolve("servers.json");
    Files.writeString(file, OTHER);
    var edits = new java.util.concurrent.CopyOnWriteArrayList<String>();
    var panel = recovering(edits);
    recover(panel, file, ServerChoices.Trouble.SERVER_GONE, null);
    waitFor(() -> list(panel).getModel().getSize() == 2);
    assertEquals(java.util.List.of("ADD_SERVER " + file + " " + site()), edits);
    assertEquals(java.util.List.of("added", "other"), names(file));
    SwingUtilities.invokeAndWait(panel::close);
  }

  @Test
  void aServerAddedForAFormBecomesTheSitesSoTheFormOpensUnblocked() throws Exception {
    Path root = temporary.toRealPath();
    Path site = root.resolve("site");
    Path file = root.resolve("servers.json");
    Files.writeString(file, OTHER);
    var before = SiteState.empty().withServers(file, "sandbox", null);
    var blocked = ServerChoices.initial(site, null, before);
    assertEquals(ServerChoices.Trouble.SERVER_GONE, blocked.problem().kind());

    var panel = recovering(new java.util.concurrent.CopyOnWriteArrayList<>());
    SwingUtilities.invokeAndWait(() ->
        panel.recover(
            new ServerInputs.Recovery(blocked.configuration(), blocked.problem().kind()),
            site,
            null));
    waitFor(() -> !taken.isEmpty());
    assertEquals(java.util.List.of(file + " added"), taken);
    SwingUtilities.invokeAndWait(() -> {
      assertEquals("This site now uses added. Open the command again to continue.", status(panel));
      assertEquals("added", list(panel).getSelectedValue() == null ? null : selected(panel));
      panel.close();
    });
    // What the site was told is what its next form starts with.
    var after = ServerChoices.initial(site, null, before.withServers(file, "added", null));
    assertNull(after.problem());
    assertEquals("added", after.preferred());
  }

  private static String selected(ServerConfigurationPanel panel) {
    return ((ServerConfiguration.Server) list(panel).getSelectedValue()).name();
  }

  @Test
  void addingAServerWhereTheFileUsedToBeMakesItThereWhileTheFolderRemains() throws Exception {
    Path gone = temporary.toRealPath().resolve("servers.json");
    var edits = new java.util.concurrent.CopyOnWriteArrayList<String>();
    var panel = recovering(edits);
    recover(panel, gone, ServerChoices.Trouble.FILE_GONE, null);
    waitFor(() -> list(panel).getModel().getSize() == 1);
    assertEquals(java.util.List.of("added"), names(gone));
    SwingUtilities.invokeAndWait(panel::close);
  }

  @Test
  void aFirstServerGoesInStudiosFolderAndNeverInTheSiteOrOverAFileThatIsThere() throws Exception {
    Path root = temporary.toRealPath();
    Path site = Files.createDirectory(root.resolve("site"));
    Path folder = Files.createDirectory(root.resolve("config"));
    Files.writeString(folder.resolve("servers.json"), OTHER);
    var edits = new java.util.concurrent.CopyOnWriteArrayList<String>();
    var panel = recovering(edits);
    recover(panel, null, ServerChoices.Trouble.NO_FILE, folder);
    waitFor(() -> list(panel).getModel().getSize() == 2);
    assertEquals(java.util.List.of("added", "other"), names(folder.resolve("servers.json")));
    SwingUtilities.invokeAndWait(panel::close);

    // With no folder of Studio's to use, nothing is made, least of all in the site.
    var nowhere = recovering(edits);
    recover(nowhere, null, ServerChoices.Trouble.NO_FILE, null);
    SwingUtilities.invokeAndWait(() -> {
      assertEquals("Choose a servers file to add the server to.", status(nowhere));
      nowhere.close();
    });
    assertEquals(1, edits.size());
    assertFalse(Files.exists(site.resolve("servers.json")));
  }

  @Test
  void aServersFileInTheOpenSiteIsNeverReadAddedToOrMadeHere() throws Exception {
    Path site = Files.createDirectories(site());
    Path inside = site.resolve("servers.json");
    Path folder = Files.createDirectories(temporary.toRealPath().resolve("studio"));
    var edits = new java.util.concurrent.CopyOnWriteArrayList<String>();
    var rule = " A servers file holds keys and must not be in a site folder.";
    // The window is not one site's, so the site is named.
    var refusal =
        "The servers file "
            + inside
            + " is in the site folder "
            + site
            + "."
            + rule
            + " Move it out of the site, then choose it again.";

    // A request that names a file in the site, as an older state could, makes nothing there.
    var panel = recovering(edits);
    recover(panel, inside, ServerChoices.Trouble.FILE_GONE, null);
    // Where the file would be is read off the event thread, so the answer comes a moment later.
    waitFor(() -> "Choose a servers file to add the server to.".equals(status(panel)));
    assertFalse(Files.exists(inside));
    recover(panel, inside, ServerChoices.Trouble.FILE_GONE, folder);
    waitFor(() -> list(panel).getModel().getSize() == 1);
    assertFalse(Files.exists(inside));
    assertEquals(
        java.util.List.of("ADD_SERVER " + folder.resolve("servers.json") + " " + site), edits);

    // One that is there is not read, whether a form asks or the person types its path.
    Files.writeString(inside, OTHER);
    for (var trouble :
        java.util.List.of(ServerChoices.Trouble.NOT_LISTED, ServerChoices.Trouble.UNREADABLE)) {
      recover(panel, inside, trouble, folder);
      waitFor(() -> refusal.equals(status(panel)));
      assertEquals(0, list(panel).getModel().getSize());
    }
    Path link = Files.createSymbolicLink(temporary.toRealPath().resolve("link.json"), inside);
    SwingUtilities.invokeAndWait(() -> {
      field(panel).setText(link.toString());
      button(panel, "Load").doClick();
    });
    var linked =
        "The servers file "
            + link
            + " leads to "
            + inside
            + ", which is in the site folder "
            + site
            + "."
            + rule
            + " Move "
            + inside
            + " out of the site, then choose it again.";
    waitFor(() -> linked.equals(status(panel)));
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(0, list(panel).getModel().getSize());
    });
    assertEquals(OTHER, Files.readString(inside));
    assertEquals(1, edits.size());
    SwingUtilities.invokeAndWait(panel::close);
  }

  @Test
  void addingTheSiteSelectsTheOnlyServerAndWaitsForThePerson() throws Exception {
    Path file = temporary.toRealPath().resolve("servers.json");
    Files.writeString(file, OTHER);
    var edits = new java.util.concurrent.CopyOnWriteArrayList<String>();
    var panel = recovering(edits);
    recover(panel, file, ServerChoices.Trouble.NOT_LISTED, null);
    waitFor(() -> list(panel).getSelectedIndex() == 0);
    SwingUtilities.invokeAndWait(() -> {
      assertEquals("Select a server, then choose Add site.", status(panel));
      assertEquals(java.util.List.of(), edits);
      button(panel, "AddSite").doClick();
    });
    assertEquals(java.util.List.of("ADD_SITE " + file + " " + site()), edits);
    waitFor(() -> !taken.isEmpty());
    assertEquals(java.util.List.of(file + " other"), taken);
    assertTrue(ServerConfiguration.read(file).servers().get(0).sites().contains(site().toString()));
    SwingUtilities.invokeAndWait(panel::close);
  }

  @Test
  void aFileAFormCouldNotReadIsLoadedHereToShowWhy() throws Exception {
    Path file = temporary.toRealPath().resolve("servers.json");
    Files.writeString(file, "not json");
    var edits = new java.util.concurrent.CopyOnWriteArrayList<String>();
    var panel = recovering(edits);
    recover(panel, file, ServerChoices.Trouble.UNREADABLE, null);
    waitFor(() -> find(panel, "serverConfigurationReadDetails") != null);
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(status(panel).startsWith("Studio could not load the servers file."));
      assertEquals(file.toString(), field(panel).getText());
      assertEquals(java.util.List.of(), edits);
      panel.close();
    });
  }

  @Test
  void closingDuringLoadSuppressesLatePublication() throws Exception {
    Files.writeString(temporary.resolve("servers"), "{}");
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var panel = new AtomicReference<ServerConfigurationPanel>();
    SwingUtilities.invokeAndWait(() -> {
      panel.set(
          new ServerConfigurationPanel(
              path -> {
                entered.countDown();
                while (true) {
                  try {
                    release.await();
                    break;
                  } catch (InterruptedException ignored) {
                  }
                }
                return new ServerConfiguration(
                    java.util.List.of(
                        new ServerConfiguration.Server(
                            "late",
                            1,
                            true,
                            java.util.List.of("/site"),
                            new org.assemblyengine.studio.contracts.ServerKey("k"))));
              },
              null,
              null));
      field(panel.get()).setText(temporary.resolve("servers").toString());
      button(panel.get(), "Load").doClick();
    });
    assertTrue(entered.await(5, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(() -> panel.get().close());
    release.countDown();
    SwingUtilities.invokeAndWait(() -> assertEquals(0, list(panel.get()).getModel().getSize()));
  }

  @Test
  void savedReferenceRequiresReloadAndEmptyOrFailedLoadsRecover() throws Exception {
    Path empty = temporary.resolve("empty.json");
    Files.writeString(empty, "{}");
    var panel = new AtomicReference<ServerConfigurationPanel>();
    SwingUtilities.invokeAndWait(() -> {
      panel.set(
          new ServerConfigurationPanel(
              ServerConfiguration::read,
              (path, name) -> {},
              new org.assemblyengine.studio.settings.StudioPreferences.ServerSelection(
                  empty, "old")));
      assertEquals(empty.toString(), field(panel.get()).getText());
      assertEquals(0, list(panel.get()).getModel().getSize());
      assertTrue(
          org.assemblyengine.studio.ui.Buttons.isBlocked(
              (javax.swing.AbstractButton) button(panel.get(), "Remember")));
      assertSame(button(panel.get(), "Load"), panel.get().defaultButton());
      assertFalse(list(panel.get()).getParent().getParent().getParent().isVisible());
      assertTrue(
          ((JTextArea) find(panel.get(), "serverConfigurationSaved"))
              .getToolTipText()
              .contains(empty.toString()));
      button(panel.get(), "Load").doClick();
    });
    waitFor(() ->
        ((JTextArea) find(panel.get(), "serverConfigurationStatus"))
            .getText()
            .contains("No servers"));
    SwingUtilities.invokeAndWait(() -> {
      field(panel.get()).setText(temporary.resolve("missing").toString());
      button(panel.get(), "Load").doClick();
    });
    waitFor(() ->
        ((JTextArea) find(panel.get(), "serverConfigurationStatus"))
            .getText()
            .contains("could not load the servers file"));
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(button(panel.get(), "Load").isEnabled());
      assertEquals("Retry", button(panel.get(), "Load").getText());
      var details =
          (javax.swing.AbstractButton) find(panel.get(), "serverConfigurationReadDetails");
      assertFalse(details.isSelected());
      details.doClick();
      assertTrue(
          ((JTextArea) find(panel.get(), "serverConfigurationReadDetailsOutput"))
              .getText()
              .contains("Server configuration:"));
    });
    Files.writeString(temporary.resolve("missing"), "{}");
    SwingUtilities.invokeAndWait(() -> button(panel.get(), "Load").doClick());
    waitFor(() ->
        ((JTextArea) find(panel.get(), "serverConfigurationStatus"))
            .getText()
            .contains("No servers"));
    SwingUtilities.invokeAndWait(() -> {
      assertEquals("Load", button(panel.get(), "Load").getText());
      assertNull(find(panel.get(), "serverConfigurationReadDetails"));
      assertTrue(
          org.assemblyengine.studio.ui.Buttons.isBlocked(
              (javax.swing.AbstractButton) button(panel.get(), "Remember")));
      panel.get().close();
    });
  }

  @Test
  void theEditCommandsNeedALoadedFileAndASelectedServerAndSayWhenTheyDoNot() throws Exception {
    Path file = temporary.resolve("servers.json");
    Files.writeString(
        file,
        "{\"alpha\":{\"key\":\"secret-token\",\"port\":25565,\"sandbox\":true,\"sites\":[\"/site\"]}}");
    var panel = new AtomicReference<ServerConfigurationPanel>();
    SwingUtilities.invokeAndWait(() -> {
      panel.set(new ServerConfigurationPanel(null));
      field(panel.get()).setText(file.toString());
      for (var name : java.util.List.of("AddServer", "EditServer", "AddSite"))
        assertTrue(
            org.assemblyengine.studio.ui.Buttons.isBlocked(
                (javax.swing.AbstractButton) find(panel.get(), "serverConfiguration" + name)),
            name);
      panel.get().edit(ServerEditPanel.Mode.EDIT_SERVER);
      assertEquals(
          "Load a configuration file first.",
          ((JTextArea) find(panel.get(), "serverConfigurationStatus")).getText());
      button(panel.get(), "Load").doClick();
    });
    waitFor(() -> list(panel.get()).getModel().getSize() == 1);
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(find(panel.get(), "serverConfigurationAddServer").isEnabled());
      assertTrue(
          org.assemblyengine.studio.ui.Buttons.isBlocked(
              (javax.swing.AbstractButton) find(panel.get(), "serverConfigurationEditServer")));
      assertTrue(
          org.assemblyengine.studio.ui.Buttons.isBlocked(
              (javax.swing.AbstractButton) find(panel.get(), "serverConfigurationAddSite")));
      panel.get().edit(ServerEditPanel.Mode.ADD_SITE);
      assertEquals(
          "Select a server first.",
          ((JTextArea) find(panel.get(), "serverConfigurationStatus")).getText());
      list(panel.get()).setSelectedIndex(0);
      assertTrue(find(panel.get(), "serverConfigurationEditServer").isEnabled());
      assertTrue(find(panel.get(), "serverConfigurationAddSite").isEnabled());
      field(panel.get()).setText(temporary.resolve("other.json").toString());
      assertTrue(
          org.assemblyengine.studio.ui.Buttons.isBlocked(
              (javax.swing.AbstractButton) find(panel.get(), "serverConfigurationAddServer")));
      panel.get().close();
    });
    assertEquals(
        "{\"alpha\":{\"key\":\"secret-token\",\"port\":25565,\"sandbox\":true,\"sites\":[\"/site\"]}}",
        Files.readString(file));
  }

  @Test
  void screenshotsInAllThemesKeepControlsAndLongTextReachable() throws Exception {
    Path output = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
    Files.createDirectories(output);
    String longSite = "/site/" + "long-directory/".repeat(20);
    Path file = temporary.resolve("servers.json");
    Files.writeString(
        file,
        "{\"alpha\":{\"key\":\"secret\",\"port\":1,\"sandbox\":true,\"sites\":[\""
            + longSite
            + "\"]}}");
    for (Theme theme : Theme.values()) {
      var panel = new AtomicReference<ServerConfigurationPanel>();
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        panel.set(
            new ServerConfigurationPanel(
                ServerConfiguration::read,
                (path, name) -> {},
                new org.assemblyengine.studio.settings.StudioPreferences.ServerSelection(
                    temporary.resolve("long-directory/".repeat(20)), "saved")));
        field(panel.get()).setText(file.toString());
        button(panel.get(), "Load").doClick();
      });
      waitFor(() -> list(panel.get()).getModel().getSize() == 1);
      SwingUtilities.invokeAndWait(() -> list(panel.get()).setSelectedIndex(0));
      var image = new AtomicReference<BufferedImage>();
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.refreshTree(panel.get());
        assertEquals(StudioTheme.px("dialog-width-wide"), panel.get().getPreferredSize().width);
        var size = new Dimension(panel.get().getPreferredSize());
        panel.get().setSize(size);
        layout(panel.get());
        layout(panel.get());
        assertInside(panel.get(), button(panel.get(), "Remember"));
        assertInside(panel.get(), button(panel.get(), "Browse"));
        assertInside(panel.get(), button(panel.get(), "Close"));
        assertTrue(
            ((JTextArea) find(panel.get(), "serverConfigurationDetails"))
                .getText()
                .contains(longSite));
        for (String name : java.util.List.of("Boundary", "Saved", "Status", "Details")) {
          var text = (JTextArea) find(panel.get(), "serverConfiguration" + name);
          assertFalse(text.isEditable());
          assertEquals(0, text.getCaret().getBlinkRate(), name + " shows no caret");
        }
        image.set(new BufferedImage(size.width, size.height, BufferedImage.TYPE_INT_ARGB));
        var graphics = image.get().createGraphics();
        panel.get().printAll(graphics);
        graphics.dispose();
      });
      ImageIO.write(
          image.get(),
          "png",
          output.resolve("server-configuration-" + theme.id() + ".png").toFile());
      SwingUtilities.invokeAndWait(() -> {
        field(panel.get()).setText(temporary.resolve("missing.json").toString());
        button(panel.get(), "Load").doClick();
      });
      waitFor(() -> find(panel.get(), "serverConfigurationReadDetails") != null);
      var failureSize = StartHarness.onEdt(() -> new Dimension(panel.get().getPreferredSize()));
      ReviewScreenshotTest.shoot(
          "server-configuration-read-failure", theme, panel.get(), failureSize);
      SwingUtilities.invokeAndWait(() -> panel.get().close());
    }
  }

  /// What the window says while the site checks a chosen server, and when the site does not take
  /// it, in each theme. The sentences are long and name a path, and each is shown whole.
  @Test
  void theStatusOfUseThisServerIsWholeWhileCheckingAndWhenRefused() throws Exception {
    Path folder = Files.createDirectories(temporary.resolve("long-directory/".repeat(6)));
    Path file = folder.resolve("servers.json");
    Files.writeString(
        file,
        "{\"alpha\":{\"key\":\"secret\",\"port\":1,\"sandbox\":false,\"sites\":[\"/site\"]}}");
    for (Theme theme : Theme.values()) {
      var answers =
          new java.util.concurrent.CopyOnWriteArrayList<
              java.util.function.Consumer<SiteServerChoice.Outcome>>();
      var panel = new AtomicReference<ServerConfigurationPanel>();
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        panel.set(
            new ServerConfigurationPanel(ServerConfiguration::read, (path, name) -> {}, null));
        panel.get().onUsed(Path.of("/site"), (path, server, answer) -> answers.add(answer));
        panel.get().inspect(file);
      });
      waitFor(() -> list(panel.get()).getModel().getSize() == 1);
      var states = new java.util.LinkedHashMap<String, SiteServerChoice.Outcome>();
      states.put("checking", null);
      states.put("in-site", SiteServerChoice.Outcome.IN_SITE);
      states.put("not-checked", SiteServerChoice.Outcome.NOT_CHECKED);
      states.put("not-kept", SiteServerChoice.Outcome.NOT_KEPT);
      states.put("used", SiteServerChoice.Outcome.USED);
      for (var state : states.entrySet()) {
        int asked = answers.size();
        SwingUtilities.invokeAndWait(() -> {
          list(panel.get()).setSelectedIndex(0);
          button(panel.get(), "Remember").doClick();
        });
        waitFor(() -> answers.size() == asked + 1);
        var size = new AtomicReference<Dimension>();
        SwingUtilities.invokeAndWait(() -> {
          if (state.getValue() != null) answers.getLast().accept(state.getValue());
          else assertTrue(status(panel.get()).endsWith("Checking it for this site…"));
          size.set(new Dimension(panel.get().getPreferredSize()));
          panel.get().setSize(size.get());
          layout(panel.get());
          layout(panel.get());
          var said = (JTextArea) find(panel.get(), "serverConfigurationStatus");
          assertTrue(said.isVisible());
          assertEquals(
              said.getPreferredSize().height, said.getHeight(), state.getKey() + " is whole");
          assertInside(panel.get(), said);
          assertInside(panel.get(), button(panel.get(), "Remember"));
        });
        ReviewScreenshotTest.shoot(
            "server-configuration-use-" + state.getKey(), theme, panel.get(), size.get());
      }
      SwingUtilities.invokeAndWait(() -> panel.get().close());
    }
  }

  private static void layout(Component component) {
    component.doLayout();
    if (component instanceof Container container)
      for (Component child : container.getComponents()) layout(child);
  }

  private static void assertInside(Container root, Component child) {
    Point point = SwingUtilities.convertPoint(child.getParent(), child.getLocation(), root);
    assertTrue(point.x >= 0 && point.y >= 0);
    assertTrue(point.x + child.getWidth() <= root.getWidth());
    assertTrue(point.y + child.getHeight() <= root.getHeight());
  }

  private static void waitFor(java.util.function.BooleanSupplier condition) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (System.nanoTime() < deadline) {
      var ready = new AtomicBoolean();
      SwingUtilities.invokeAndWait(() -> ready.set(condition.getAsBoolean()));
      if (ready.get()) return;
      Thread.sleep(10);
    }
    fail("Timed out waiting for Swing completion");
  }

  private static JTextField field(Container panel) {
    return (JTextField) find(panel, "serverConfigurationPath");
  }

  private static JButton button(Container panel, String suffix) {
    return (JButton) find(panel, "serverConfiguration" + suffix);
  }

  private static JList<?> list(Container panel) {
    return (JList<?>) find(panel, "serverConfigurationServers");
  }

  private static Component find(Container parent, String name) {
    for (var child : parent.getComponents()) {
      if (name.equals(child.getName())) return child;
      if (child instanceof Container container) {
        var found = find(container, name);
        if (found != null) return found;
      }
    }
    return null;
  }
}
