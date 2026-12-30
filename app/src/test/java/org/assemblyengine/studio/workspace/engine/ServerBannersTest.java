package org.assemblyengine.studio.workspace.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.image.BufferedImage;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Banner;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Html;
import org.junit.jupiter.api.Test;

final class ServerBannersTest {
  private static final int[] WIDTHS = {1000, 580, 320, 580, 1000};

  @Test
  void pausedLocationAndStoppedDetailsRemainCopyableAndVisible() throws Exception {
    var output = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
    Files.createDirectories(output);

    for (var theme : Theme.values()) {
      var imagesRef = new AtomicReference<Map<String, BufferedImage>>();
      SwingUtilities.invokeAndWait(() -> imagesRef.set(verifyBanners(theme)));
      for (var state : List.of("paused", "stopped")) {
        for (var width : new int[] {320, 580, 1000}) {
          var image = imagesRef.get().get(state + "-" + width);
          var file =
              output.resolve(
                  "server-banner-"
                      + state
                      + "-"
                      + theme.name().toLowerCase()
                      + "-"
                      + width
                      + ".png");
          ImageIO.write(image, "png", file.toFile());
          assertTrue(Files.size(file) > 0);
        }
      }
    }
  }

  @Test
  void thePausedBannerSaysWhetherAKitOrADesignFileHasTheFinding() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var kinds =
          Map.of(
              "data/kits/bad.aekit", "A kit file has a syntax finding.",
              "plots/east.ae", "A design file has a syntax finding.");
      kinds.forEach((file, expected) -> {
        var finding =
            new LanguageServer.Diagnostic(
                file, 0, 0, 1, 1, "AE1001", "Syntax", "parse", "Syntax error");
        var shown =
            text(
                banner(
                    LanguageServer.State.PAUSED,
                    List.of(finding),
                    Optional.empty(),
                    new AtomicReference<>()));
        assertTrue(shown.contains(expected), shown);
      });
    });
  }

  @Test
  void thePausedBannerNamesTheDesignFilesFindingBeforeAKits() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var findings =
          List.of("data/kits/bad.aekit", "plots/east.ae").stream()
              .map(file ->
                  new LanguageServer.Diagnostic(
                      file, 0, 0, 1, 1, "AE1001", "Syntax", "parse", "Syntax error"))
              .toList();
      var shown =
          text(
              banner(
                  LanguageServer.State.PAUSED,
                  findings,
                  Optional.empty(),
                  new AtomicReference<>()));
      assertTrue(shown.contains("A design file has a syntax finding."), shown);
    });
  }

  @Test
  void aKitsSyntaxFindingIsNotBlamedForAPauseTheDesignExplains() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var kit =
          new LanguageServer.Diagnostic(
              "data/kits/bad.aekit", 0, 0, 1, 1, "AE1001", "Syntax", "parse", "Syntax error");
      var design =
          new LanguageServer.Diagnostic(
              "floor.ae", 0, 0, 1, 1, "AE2002", "Kind", "kind", "No such kind.");

      assertNull(
          new ServerBanners(
                  server(
                      LanguageServer.State.PAUSED,
                      List.of(design, kit),
                      Optional.empty(),
                      () -> {},
                      Optional.empty()),
                  diagnostic -> {},
                  false)
              .bannerFor(Path.of("site.ae")));
    });
  }

  private static Map<String, BufferedImage> verifyBanners(Theme theme) {
    StudioTheme.install(theme);
    var pausedCapture = new AtomicReference<LanguageServer.Diagnostic>();
    var pausedPath =
        "designs/"
            + "unbroken-design-file-name-that-must-wrap-even-without-spaces-".repeat(5)
            + "0123456789abcdefghijklmnopqrstuvwxyz.ae";
    var diagnostic =
        new LanguageServer.Diagnostic(
            pausedPath, 41, 0, 1, 1, "AE1001", "Syntax", "parse", "Syntax error");
    var pausedBanner =
        banner(LanguageServer.State.PAUSED, List.of(diagnostic), Optional.empty(), pausedCapture);
    var goToLabel = "Go to " + Path.of(pausedPath).getFileName() + ":42";
    var paused =
        new ScrollableBanner(
            pausedBanner,
            "Finding location",
            "findingLocationScroll",
            goToLabel,
            pausedPath + ":42");
    assertEquals(goToLabel, paused.action().getToolTipText());

    var exit = longEngineExit();
    var restarts = new int[1];
    var stoppedBanner =
        banner(
            LanguageServer.State.STOPPED,
            List.of(),
            Optional.of(exit),
            new AtomicReference<>(),
            () -> restarts[0]++);
    var stopped =
        new ScrollableBanner(
            stoppedBanner,
            "Engine details",
            "languageServiceDetailsScroll",
            "Restart engine",
            String.join("\n", exit.stderr()) + "\n\n" + exit.command() + " · in " + exit.cwd());

    var images = new LinkedHashMap<String, BufferedImage>();
    for (var width : WIDTHS) {
      paused.verify(width, 3);
      if (width == 320) assertTrue(pausedBanner.getHeight() < width);
      images.put("paused-" + width, capture(pausedBanner, width));

      stopped.verify(width, 5);
      var details = stopped.text();
      details.setCaretPosition(details.getDocument().getLength());
      assertEquals(details.getDocument().getLength(), details.getCaretPosition());
      images.put("stopped-" + width, capture(stoppedBanner, width));
    }

    paused.action().doClick();
    assertEquals(diagnostic, pausedCapture.get());
    stopped.action().doClick();
    assertEquals(1, restarts[0]);
    return images;
  }

  private static LanguageServer.Exit longEngineExit() {
    var stderr =
        IntStream.range(0, 19)
            .mapToObj(line ->
                "could not load /very/long/unbroken/path/"
                    + "stderr-segment-that-must-wrap-".repeat(5)
                    + line
                    + "-0123456789abcdefghijklmnopqrstuvwxyz.so")
            .collect(Collectors.toCollection(ArrayList::new));
    stderr.add("decoder reported <invalid> & unbound input");
    stderr.add("last stderr line remains reachable");
    var command =
        "ae lsp --site /Volumes/work/"
            + "very-long-command-site-path-segment-".repeat(4)
            + "assembly-studio";
    var cwd =
        "/Volumes/work/"
            + "very-long-working-directory-path-segment-".repeat(4)
            + "assembly-studio";
    return new LanguageServer.Exit(command, cwd, 17, stderr);
  }

  private record ScrollableBanner(
      Banner banner, JTextArea text, JScrollPane scroll, JButton action, String expectedText) {
    ScrollableBanner(
        Banner banner,
        String areaName,
        String scrollName,
        String actionLabel,
        String expectedText) {
      this(
          banner,
          findArea(banner, areaName),
          findScrollPane(banner, scrollName),
          findButton(banner, actionLabel),
          expectedText);
      assertNotNull(text);
      assertNotNull(scroll);
      assertNotNull(action);
    }

    void verify(int width, int maxVisibleLines) {
      verifyLayout(banner, width);
      verifyArea(banner, text, expectedText);
      assertTrue(text.getWidth() <= scroll.getViewport().getWidth());
      assertTrue(
          scroll.getHeight() <= text.getFontMetrics(text.getFont()).getHeight() * maxVisibleLines);
      var vertical = scroll.getVerticalScrollBar();
      assertTrue(vertical.getMaximum() > vertical.getVisibleAmount());
      vertical.setValue(vertical.getMaximum());
      assertEquals(vertical.getMaximum(), vertical.getValue() + vertical.getVisibleAmount());
      assertBounds(banner, scroll);
      assertBounds(banner, action);
      assertEquals(Buttons.Height.COMPACT.pixels(), action.getHeight());
    }
  }

  @Test
  void stoppedBannerSaysWhyTheServiceWasNotStartedAgain() throws Exception {
    var notice = "The engine stopped 3 times in a minute and was not started again.";
    var exit = new LanguageServer.Exit("ae serve", "/site", 137, List.of());
    javax.swing.SwingUtilities.invokeAndWait(() -> {
      var withNotice =
          banner(
              LanguageServer.State.STOPPED,
              List.of(),
              Optional.of(exit),
              new AtomicReference<>(),
              () -> {},
              Optional.of(notice));
      assertTrue(text(withNotice).contains(notice), text(withNotice));
      var without =
          banner(
              LanguageServer.State.STOPPED, List.of(), Optional.of(exit), new AtomicReference<>());
      assertTrue(
          text(without).contains("will not update until you restart the engine"), text(without));
    });
  }

  @Test
  void stoppedWithoutExitDetailsStillOffersAWorkingRestart() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var restarted = new int[1];
      var stopped =
          banner(
              LanguageServer.State.STOPPED,
              List.of(),
              Optional.empty(),
              new AtomicReference<>(),
              () -> restarted[0]++);
      var restart = findButton(stopped, "Restart engine");
      assertNotNull(restart);
      assertTrue(text(stopped).contains("No exit details"));
      restart.doClick();
      assertEquals(1, restarted[0]);
    });
  }

  @Test
  void blockedBannersDispatchTheRegisteredNextStep() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var invoked = new java.util.ArrayList<String>();
      var actions =
          new ActionContext() {
            public void run(String id) {
              invoked.add(id);
            }

            public String commandLine(String id) {
              return null;
            }

            public void status(String text) {}
          };
      for (var state : List.of(LanguageServer.State.UNAVAILABLE, LanguageServer.State.STOPPED)) {
        var server =
            (LanguageServer)
                Proxy.newProxyInstance(
                    LanguageServer.class.getClassLoader(),
                    new Class<?>[] {LanguageServer.class},
                    (proxy, method, args) ->
                        switch (method.getName()) {
                          case "state" -> state;
                          case "exit", "notice" -> Optional.empty();
                          case "reloads" -> List.of();
                          case "startingSlowly" -> false;
                          default -> throw new AssertionError(method.getName());
                        });
        var banner =
            new ServerBanners(server, finding -> {}, false, null, actions)
                .bannerFor(Path.of("site.ae"));
        boolean unavailable = state == LanguageServer.State.UNAVAILABLE;
        var next = findButton(banner, unavailable ? "Choose engine…" : "Restart engine");
        assertNotNull(next);
        assertTrue(next.isEnabled());
        next.doClick();
        assertEquals(
            unavailable ? "language.choose-engine" : "language.restart", invoked.getLast());
      }
    });
  }

  @Test
  void anOrdinaryStartHasNoBannerAndASlowOneOffersWaitingAndStopping() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var invoked = new java.util.ArrayList<String>();
      var actions =
          new ActionContext() {
            public void run(String id) {
              invoked.add(id);
            }

            public String commandLine(String id) {
              return null;
            }

            public void status(String text) {}
          };
      for (boolean slow : List.of(false, true)) {
        var generation = new java.util.concurrent.atomic.AtomicLong(1);
        var server =
            (LanguageServer)
                Proxy.newProxyInstance(
                    LanguageServer.class.getClassLoader(),
                    new Class<?>[] {LanguageServer.class},
                    (proxy, method, args) ->
                        switch (method.getName()) {
                          case "state" -> LanguageServer.State.RELOADING;
                          case "exit", "notice" -> Optional.empty();
                          case "reloads" -> List.of();
                          case "startingSlowly" -> slow;
                          case "connectionGeneration" -> generation.get();
                          default -> throw new AssertionError(method.getName());
                        });
        var banners = new ServerBanners(server, finding -> {}, false, null, actions);
        var path = Path.of("site.ae");
        var banner = banners.bannerFor(path);
        if (!slow) {
          assertEquals(null, banner, "An ordinary start is not an update.");
          continue;
        }
        var shown = text(banner);
        assertTrue(shown.contains("Engine is starting slowly."), shown);
        assertTrue(
            shown.contains("Design checks and the preview will appear when it is ready."), shown);
        assertFalse(shown.contains("The engine is taking longer than usual to start."), shown);
        assertFalse(shown.contains("updating"), shown);
        var wait = findButton(banner, "Keep waiting");
        assertNotNull(wait);
        wait.doClick();
        assertEquals("engine.keep-waiting", invoked.getLast());
        var stop = findButton(banner, "Stop engine");
        assertNotNull(stop);
        stop.doClick();
        assertEquals("language.disconnect", invoked.getLast());
        banners.keepWaiting();
        assertEquals(null, banners.bannerFor(path));
        generation.incrementAndGet();
        assertNotNull(banners.bannerFor(path));
      }
    });
  }

  /// An engine's own reason is shown whole, without the advice a crash gets. Restart is offered
  /// only where starting again could change the answer.
  @Test
  void aRefusalToStartShowsTheEnginesMessageInFull() throws Exception {
    var said =
        "This folder can’t be served by this engine & the app that opened it <here>. "
            + "Update the app. ".repeat(12)
            + "Your files are unchanged.";
    var exit =
        new LanguageServer.Exit(
            "ae serve", "/site", -1, List.of("stderr line", "Error code -32602"));
    SwingUtilities.invokeAndWait(() -> {
      for (var restartCanHelp : new boolean[] {false, true}) {
        var banner =
            refused(exit, new LanguageServer.Refusal(said, "Error code -32602", restartCanHelp));
        var shown = text(banner);
        assertTrue(shown.contains("The engine didn’t start."), shown);
        assertTrue(shown.contains(Html.escape(said)), shown);
        assertTrue(shown.contains("stderr line\nError code -32602"), shown);
        assertFalse(shown.contains("until you restart the engine"), shown);
        assertEquals(restartCanHelp, findButton(banner, "Restart engine") != null);
      }
      var crashed =
          banner(
              LanguageServer.State.STOPPED,
              List.of(),
              Optional.of(new LanguageServer.Exit("ae serve", "/site", -1, List.of())),
              new AtomicReference<>());
      assertTrue(text(crashed).contains("until you restart the engine"), text(crashed));
      assertNotNull(findButton(crashed, "Restart engine"));
    });
  }

  private static Banner refused(LanguageServer.Exit exit, LanguageServer.Refusal refusal) {
    var server =
        (LanguageServer)
            Proxy.newProxyInstance(
                LanguageServer.class.getClassLoader(),
                new Class<?>[] {LanguageServer.class},
                (proxy, method, args) ->
                    switch (method.getName()) {
                      case "state" -> LanguageServer.State.STOPPED;
                      case "diagnostics", "reloads" -> List.of();
                      case "exit" -> Optional.of(exit);
                      case "notice" -> Optional.of("The engine didn’t start.");
                      case "refusal" -> Optional.of(refusal);
                      default -> throw new UnsupportedOperationException(method.getName());
                    });
    var banner =
        (Banner) new ServerBanners(server, diagnostic -> {}, false).bannerFor(Path.of("site.ae"));
    assertNotNull(banner);
    return banner;
  }

  /// All the text a banner shows, from its labels and text components.
  private static String text(java.awt.Container root) {
    var out = new StringBuilder();
    for (var child : root.getComponents()) {
      if (child instanceof javax.swing.JLabel label && label.getText() != null)
        out.append(label.getText()).append('\n');
      if (child instanceof javax.swing.text.JTextComponent area)
        out.append(area.getText()).append('\n');
      if (child instanceof java.awt.Container nested) out.append(text(nested));
    }
    return out.toString();
  }

  private static Banner banner(
      LanguageServer.State state,
      List<LanguageServer.Diagnostic> diagnostics,
      Optional<LanguageServer.Exit> exit,
      AtomicReference<LanguageServer.Diagnostic> goTo) {
    return banner(state, diagnostics, exit, goTo, () -> {});
  }

  private static Banner banner(
      LanguageServer.State state,
      List<LanguageServer.Diagnostic> diagnostics,
      Optional<LanguageServer.Exit> exit,
      AtomicReference<LanguageServer.Diagnostic> goTo,
      Runnable restart) {
    return banner(state, diagnostics, exit, goTo, restart, Optional.empty());
  }

  private static Banner banner(
      LanguageServer.State state,
      List<LanguageServer.Diagnostic> diagnostics,
      Optional<LanguageServer.Exit> exit,
      AtomicReference<LanguageServer.Diagnostic> goTo,
      Runnable restart,
      Optional<String> notice) {
    var banner =
        (Banner)
            new ServerBanners(
                    server(state, diagnostics, exit, restart, notice),
                    diagnostic -> goTo.set(diagnostic),
                    false)
                .bannerFor(Path.of("site.ae"));
    assertNotNull(banner);
    return banner;
  }

  private static LanguageServer server(
      LanguageServer.State state,
      List<LanguageServer.Diagnostic> diagnostics,
      Optional<LanguageServer.Exit> exit,
      Runnable restart,
      Optional<String> notice) {
    return (LanguageServer)
        Proxy.newProxyInstance(
            LanguageServer.class.getClassLoader(),
            new Class<?>[] {LanguageServer.class},
            (proxy, method, args) ->
                switch (method.getName()) {
                  case "state" -> state;
                  case "diagnostics" -> diagnostics;
                  case "exit" -> exit;
                  case "reloads" -> List.of();
                  case "notice" -> notice;
                  case "refusal" -> Optional.empty();
                  case "restart" -> {
                    restart.run();
                    yield null;
                  }
                  default -> throw new UnsupportedOperationException(method.getName());
                });
  }

  private static void verifyLayout(Banner banner, int width) {
    var editor = (JPanel) banner.getClientProperty("test.editor");
    if (editor == null) {
      editor = new JPanel(new BorderLayout());
      editor.add(banner, BorderLayout.NORTH);
      editor.add(new JPanel(), BorderLayout.CENTER);
      banner.putClientProperty("test.editor", editor);
    }
    editor.setSize(width, 720);
    for (int pass = 0; pass < 4; pass++) {
      editor.doLayout();
      layoutRecursively(banner);
    }
    assertTrue(banner.getHeight() >= banner.getPreferredSize().height);
  }

  private static void verifyArea(Banner banner, JTextArea area, String expectedText) {
    assertEquals(expectedText, area.getText());
    assertEquals(expectedText, area.getAccessibleContext().getAccessibleName());
    assertFalse(area.isEditable());
    assertTrue(area.isFocusable());
    area.select(0, area.getDocument().getLength());
    assertEquals(expectedText, area.getSelectedText());
    area.select(0, 0);
  }

  private static void assertBounds(Container parent, Component child) {
    var location = SwingUtilities.convertPoint(child, 0, 0, parent);
    assertTrue(location.x >= parent.getInsets().left);
    assertTrue(location.x + child.getWidth() <= parent.getWidth() - parent.getInsets().right);
    assertTrue(location.y >= parent.getInsets().top);
    assertTrue(location.y + child.getHeight() <= parent.getHeight() - parent.getInsets().bottom);
  }

  private static BufferedImage capture(Banner banner, int width) {
    var image = new BufferedImage(width, banner.getHeight(), BufferedImage.TYPE_INT_ARGB);
    var graphics = image.createGraphics();
    banner.paint(graphics);
    graphics.dispose();
    return image;
  }

  private static void layoutRecursively(Container container) {
    container.doLayout();
    for (var child : container.getComponents()) {
      if (child instanceof Container nested) layoutRecursively(nested);
    }
  }

  private static JTextArea findArea(Container root, String name) {
    if (root instanceof JTextArea area && name.equals(area.getName())) return area;
    for (var child : root.getComponents()) {
      if (child instanceof Container nested) {
        var found = findArea(nested, name);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static JButton findButton(Container root, String accessibleName) {
    if (root instanceof JButton button
        && accessibleName.equals(button.getAccessibleContext().getAccessibleName())) return button;
    for (var child : root.getComponents()) {
      if (child instanceof Container nested) {
        var found = findButton(nested, accessibleName);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static JScrollPane findScrollPane(Container root, String name) {
    if (root instanceof JScrollPane scroll && name.equals(scroll.getName())) return scroll;
    for (var child : root.getComponents()) {
      if (child instanceof Container nested) {
        var found = findScrollPane(nested, name);
        if (found != null) return found;
      }
    }
    return null;
  }
}
