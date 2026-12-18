package org.assemblyengine.studio.workspace.setup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.JComponent;
import org.assemblyengine.studio.FakeAe;
import org.assemblyengine.studio.contracts.ServersFile;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.workspace.ReviewScreenshotTest;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// Paints each screen of the way from a server to a site in each theme into `build/screenshots`,
/// with no window, so the flow can be looked at step by step.
class StartFromServerScreenshotTest {
  private static final Path OUT =
      Path.of(System.getProperty("studio.screenshots", "build/screenshots"));

  @TempDir Path temp;

  private void shoot(String name, Theme theme, JComponent screen) throws Exception {
    var painted = new java.util.concurrent.atomic.AtomicReference<BufferedImage>();
    StartHarness.onEdt(() -> {
      // Both the steps and the form of servers.json are wide dialogs.
      assertEquals(StudioTheme.px("dialog-width-wide"), screen.getPreferredSize().width);
      var size = new Dimension(screen.getPreferredSize());
      screen.setSize(size);
      // Wrapped text takes its height from the width it is laid out at, so lay out until the
      // widths settle, as a window that is resized does.
      for (int pass = 0; pass < 4; pass++) layout(screen);
      painted.set(new BufferedImage(size.width, size.height, BufferedImage.TYPE_INT_RGB));
      var graphics = painted.get().createGraphics();
      screen.printAll(graphics);
      graphics.dispose();
    });
    var image = painted.get();
    Files.createDirectories(OUT);
    ImageIO.write(image, "png", OUT.resolve("start-" + name + "-" + theme.id() + ".png").toFile());
    var seen = new HashSet<Integer>();
    for (int y = 0; y < image.getHeight(); y += 7) {
      for (int x = 0; x < image.getWidth(); x += 7) seen.add(image.getRGB(x, y));
    }
    assertTrue(seen.size() > 8, name + " in " + theme.id() + " painted almost nothing");
  }

  private static void layout(Component component) {
    component.invalidate();
    component.doLayout();
    if (component instanceof Container container) {
      for (var child : container.getComponents()) layout(child);
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void everyStepOfTheFlow(Theme theme) throws Exception {
    var h = new StartHarness(temp, true, false, theme);

    shoot("1-server", theme, h.wizard);
    h.click("startNext");
    h.set("startSiteParent", h.sites.toString());
    h.set("startSiteName", "harbor");
    shoot("2-site", theme, h.wizard);

    // The confirmation is the form of the servers file, with the new site's folder listed.
    var panel = confirmation(h);
    shoot("2-confirm", theme, panel);

    h.click("startNext");
    shoot("3-dimension-command", theme, h.wizard);
    h.click("startRunInfo");
    h.await("the dimensions", () -> h.journey.dimension != null);
    Thread.sleep(300);
    shoot("3-dimension-chosen", theme, h.wizard);
    h.click("startNext");

    h.set("startRegionX", "5");
    h.set("startRegionZ", "-3");
    h.set("startRegionCountX", "100");
    h.set("startRegionCountZ", "100");
    h.set("startRegionName", "harbor mouth");
    h.click("startRegionSave");
    shoot("4-region", theme, h.wizard);
    h.set("startRegionCountX", "2049");
    h.set("startRegionCountZ", "2048");
    shoot("4-region-too-large", theme, h.wizard);
    h.set("startRegionCountX", "100");
    h.set("startRegionCountZ", "100");
    h.click("startNext");

    awaitArchiveLookup(h);
    shoot("5-assets-unknown", theme, h.wizard);
    var jar = Files.writeString(temp.resolve("client.jar"), "jar");
    h.click("startAssetsBuild");
    h.set("startAssetsClient", jar.toString());
    shoot("5-assets-build", theme, h.wizard);
    h.click("startRunAssets");
    h.await("the archive", () -> h.journey.archive != null && !h.journey.running());
    Thread.sleep(300);
    shoot("5-assets-built", theme, h.wizard);
    h.click("startNext");

    shoot("6-fetch-command", theme, h.wizard);
    h.click("startNext");
    h.await("the fetch", () -> h.journey.registry != null && !h.journey.running());
    Thread.sleep(300);
    shoot("6-fetch-done", theme, h.wizard);
    StartHarness.onEdt(() ->
        h.journey.starterProbe = (engine, site, query) -> StarterExampleTest.flatGround(query, 63));
    h.click("startAddExample");
    h.await("the example", () -> h.shown("startExampleNote").contains("Added plots/post.ae"));
    shoot("6-fetch-example", theme, h.wizard);
    h.close();
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void optionalTexturesAtCompactSize(Theme theme) throws Exception {
    var h = new StartHarness(temp, true, false, theme);
    try {
      h.goTo(3);
      shootRecallAtCompactSize(h, theme);
      awaitArchiveLookup(h);
      shootCompact(h, theme, "empty", "startAssetsChoose", "startAssetsBuild", "startNext");
      h.click("startAssetsBuild");
      h.set("startAssetsClient", "relative-client.jar");
      shootCompact(h, theme, "invalid-build-path", "startAssetsClient", "startNext");
      checkWrongArchiveAtCompactSize(h, theme);
      shootCompact(h, theme, "failed", "startAssetsChoose", "startNext");

      var matching = FakeAe.archive(temp.resolve("matching.zip"), "1.20.1");
      h.chosenFile = matching;
      h.click("startAssetsChoose");
      h.await("the checked archive", () -> matching.equals(h.journey.archive));
      shootCompact(h, theme, "checked", "startAssetsWithout", "startNext");
      h.click("startAssetsWithout");
      assertEquals("Fetch world", h.wizardNextLabel());
      ReviewScreenshotTest.shoot(
          "start-textures-fetch-review",
          theme,
          h.wizard,
          new Dimension(DialogScaffold.Width.WIDE.pixels(), compactSize().height),
          () -> assertFullyVisible(h, "startBack", "startNext"));
    } finally {
      h.close();
    }
  }

  private static void shootRecallAtCompactSize(StartHarness h, Theme theme) throws Exception {
    var frame =
        StartHarness.onEdt(() -> {
          h.wizard.primaryButton().doClick(0);
          return ReviewScreenshotTest.capture(
              h.wizard,
              compactSize(),
              () -> assertFullyVisible(h, "startAssetsChoose", "startAssetsBuild", "startNext"));
        });
    ReviewScreenshotTest.writeCapture("start-textures-compact-recalling", theme, frame);
  }

  private static void awaitArchiveLookup(StartHarness h) throws Exception {
    h.await(
        "the archive lookup to finish",
        () -> h.shown("startAssetsStatus").startsWith("No asset archive is selected"));
  }

  private static void checkWrongArchiveAtCompactSize(StartHarness h, Theme theme) throws Exception {
    h.chosenFile = FakeAe.archive(h.root.resolve("wrong-game.zip"), "1.19");
    var frame =
        StartHarness.onEdt(() -> {
          // Paint before the worker can deliver the result on the event thread.
          h.find(JButton.class, "startAssetsChoose").doClick(0);
          return ReviewScreenshotTest.capture(
              h.wizard,
              compactSize(),
              () -> assertFullyVisible(h, "startAssetsCancelCheck", "startNext"));
        });
    ReviewScreenshotTest.writeCapture("start-textures-compact-checking", theme, frame);
    h.await("the version mismatch", () -> h.shown("startAssetsProblem").contains("1.19"));
  }

  private static void shootCompact(StartHarness h, Theme theme, String state, String... controls)
      throws Exception {
    ReviewScreenshotTest.shoot(
        "start-textures-compact-" + state,
        theme,
        h.wizard,
        compactSize(),
        () -> assertFullyVisible(h, controls));
  }

  private static Dimension compactSize() {
    return new Dimension(DialogScaffold.Width.COMPACT.pixels(), 640);
  }

  private static void assertFullyVisible(StartHarness h, String... names) {
    for (var name : names) {
      var control = h.find(JComponent.class, name);
      assertTrue(control.isVisible(), name);
      assertTrue(control.getWidth() >= control.getMinimumSize().width, name + " fits its label");
      assertEquals(control.getSize(), control.getVisibleRect().getSize(), name + " is unclipped");
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void aPersonWithNoServersFile(Theme theme) throws Exception {
    var h = new StartHarness(temp, false, false, theme);
    assertEquals("Continue with a new server", h.wizardNextLabel());
    assertTrue(
        h.text("startServersNote").contains("review of changes to servers.json never shows keys"));
    shoot("1-server-new-user", theme, h.wizard);
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void whenTheSyncModIsTooOld(Theme theme) throws Exception {
    var h = new StartHarness(temp, true, false, theme);
    h.ae.refuse(
        "info",
        "info",
        "AE6018",
        "too_old",
        "The sync mod does not speak the protocol of this engine: too_old.");
    h.goTo(2);
    h.click("startRunInfo");
    h.await("the answer", () -> !h.shown("startTooOld").isEmpty() && !h.journey.running());
    Thread.sleep(300);
    shoot("3-sync-mod-too-old", theme, h.wizard);
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void whenTheServerCannotBeReached(Theme theme) throws Exception {
    var h = new StartHarness(temp, true, false, theme);
    h.ae.unreachable("info", "info");
    h.goTo(2);
    h.click("startRunInfo");
    h.await("the answer", () -> !h.shown("startInfoProblem").isEmpty() && !h.journey.running());
    Thread.sleep(300);
    shoot("3-unreachable", theme, h.wizard);
    h.click("startInfoDetails");
    shoot("3-unreachable-details", theme, h.wizard);
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void whenTheAssetJarIsForTheWrongGameVersion(Theme theme) throws Exception {
    var h = new StartHarness(temp, true, false, theme);
    h.ae.refuse(
        "assets", "assets build", "AE7020", "wrong_game", "The input client.jar cannot be used.");
    h.goTo(4);
    h.click("startAssetsBuild");
    h.set("startAssetsClient", Files.writeString(temp.resolve("client.jar"), "jar").toString());
    h.click("startRunAssets");
    h.await("the answer", () -> !h.shown("startAssetsProblem").isEmpty() && !h.journey.running());
    shoot("5-assets-wrong-game", theme, h.wizard);
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void whenTheFetchEndsEarly(Theme theme) throws Exception {
    var h = new StartHarness(temp, true, false, theme);
    h.ae.refuse(
        "snapshot", "fetch snapshot", "AE6017", "unfinished", "The server stopped sending tiles.");
    h.goTo(5);
    h.click("startNext");
    h.await("the answer", () -> !h.shown("startFetchProblem").isEmpty() && !h.journey.running());
    shoot("6-fetch-unfinished", theme, h.wizard);
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void aChangedDestinationReturnsToServerReview(Theme theme) throws Exception {
    var h = new StartHarness(temp, true, false, theme);
    try {
      h.goTo(4);
      h.click("startNext");
      Files.writeString(
          h.servers, Files.readString(h.servers).replace("\"port\":25575", "\"port\":25576"));
      h.click("startNext");
      assertEquals("Review server again", h.wizardNextLabel());
      shoot("6-fetch-server-changed", theme, h.wizard);
      h.click("startNext");
      h.click("startRunInfo");
      assertTrue(h.text("startInfoServer").contains("25576"));
      shoot("3-dimension-server-reviewed", theme, h.wizard);
    } finally {
      h.close();
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void whenTheSiteFolderCannotBeCreatedRetryDoesNotWriteServersAgain(Theme theme) throws Exception {
    var h = new StartHarness(temp, true, false, theme);
    h.goTo(1);
    h.set("startSiteParent", h.sites.toString());
    h.set("startSiteName", "harbor");
    var occupied = Files.writeString(h.sites.resolve("harbor"), "in the way");
    h.click("startNext");
    assertEquals(1, h.step());
    assertEquals("Retry", h.wizardNextLabel());
    assertTrue(h.text("startSiteOutcome").contains("already lists this folder"));
    h.click("startSiteDetails");
    assertTrue(h.text("startSiteDetailsOutput").contains("is not a folder"));
    assertEquals("in the way", Files.readString(occupied));
    shoot("2-site-create-failed", theme, h.wizard);

    Files.delete(occupied);
    var configured = Files.readString(h.servers);
    var edits = h.edits.size();
    h.click("startNext");
    assertEquals(2, h.step());
    assertTrue(Files.isRegularFile(occupied.resolve("site.ae")));
    assertEquals(edits, h.edits.size());
    assertEquals(configured, Files.readString(h.servers));
  }

  /// The form of the servers file as the flow opens it for a new site, at its confirmation.
  private ServerEditPanel confirmation(StartHarness h) throws Exception {
    return StartHarness.onEdt(() -> {
      try {
        var file = ServersFile.open(h.servers);
        var site = h.sites.resolve("harbor").toString();
        var panel =
            new ServerEditPanel(
                file,
                ServerEditPanel.Mode.ADD_SITE,
                file.configuration().servers().get(0),
                site,
                ignored -> {},
                ServersFile.Plan::write);
        panel.review();
        return panel;
      } catch (Exception failure) {
        throw new AssertionError(failure);
      }
    });
  }
}
