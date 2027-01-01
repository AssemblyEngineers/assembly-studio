package org.assemblyengine.studio.extensions;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.awt.Graphics;
import java.awt.GridLayout;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import javax.imageio.ImageIO;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import javax.tools.ToolProvider;
import org.assemblyengine.studio.diagnostics.CapturedLog;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Disclosure;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(20)
class ExtensionFailuresTest {
  private static final String BROKEN_ROADS = "Broken roads";
  private static final String BLOCKED_CLASS = "failurefixture.Blocked";
  private static final Duration STALL_THRESHOLD = Duration.ofSeconds(3);

  @TempDir Path temporary;

  @Test
  void throwingActionIsContainedAndReportsTheExtensionAndCause() throws Exception {
    var reports = new ArrayList<ExtensionCalls.Notice>();
    SwingUtilities.invokeAndWait(() -> {
      try (var ignored = ExtensionCalls.listen("Broken roads", reports::add)) {
        assertNotNull(ignored);
        assertDoesNotThrow(() ->
            ExtensionCalls.run(
                "Broken roads",
                "Action pave",
                () -> {
                  throw new NoSuchMethodError("fixture.Road.rightOfWay()");
                }));
      } catch (Exception failure) {
        throw new AssertionError(failure);
      }
    });
    assertEquals(1, reports.size());
    assertFalse(reports.getFirst().message().contains("NoSuchMethodError"));
    assertEquals(
        "Action pave\njava.lang.NoSuchMethodError: fixture.Road.rightOfWay()",
        reports.getFirst().details());
  }

  @Test
  void aFailureIsLoggedWithItsClassesAndFramesButNotWhatItSays() throws Exception {
    var log = new CapturedLog();

    ExtensionCalls.report(
        BROKEN_ROADS,
        "Action pave",
        new IllegalStateException(
            "made-up design text", new IOException("made-up server address")));

    var logged = log.from(ExtensionCalls.class);
    assertEquals(1, logged.size(), logged.toString());
    var entry = logged.getFirst();
    assertTrue(entry.contains(BROKEN_ROADS + ": Action pave"), entry);
    assertTrue(entry.contains("java.lang.IllegalStateException"), entry);
    assertTrue(entry.contains("Caused by: java.io.IOException"), entry);
    assertTrue(entry.contains("at " + ExtensionFailuresTest.class.getName()), entry);
    assertFalse(log.text().contains("made-up"), log.text());
  }

  @Test
  void brokenPaneCreationAndPaintBecomeInPlaceErrorsInEveryTheme() throws Exception {
    Path screenshots = Path.of(System.getProperty("studio.root"), "app/build/screenshots");
    Files.createDirectories(screenshots);
    for (Theme theme : Theme.values()) {
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        var create =
            ExtensionCalls.pane(
                "Broken roads",
                "Pane creation",
                () -> {
                  throw new IllegalArgumentException("No road selected");
                });
        var paint =
            ExtensionCalls.pane(
                "Broken bridges",
                "Pane",
                () ->
                    new JPanel() {
                      @Override
                      public void paint(Graphics graphics) {
                        throw new AssertionError("Bridge paint failed");
                      }
                    });
        var panel = new JPanel(new GridLayout(2, 1));
        panel.add(create);
        panel.add(paint);
        panel.setSize(640, 360);
        layout(panel);
        var image = new BufferedImage(640, 360, BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        try {
          assertDoesNotThrow(() -> panel.paint(graphics));
          layout(panel);
          panel.paint(graphics);
          assertTrue(text(create).contains("Broken roads"));
          assertFalse(text(create).contains("No road selected"));
          assertTrue(text(paint).contains("Broken bridges"));
          assertFalse(text(paint).contains("Bridge paint failed"));
          assertEquals("extension-error", create.getName());
          assertEquals("extension-error", paint.getName());
          ImageIO.write(
              image, "png", screenshots.resolve("extension-error-" + theme.id() + ".png").toFile());
          var details = disclosure(create);
          assertFalse(details.toggle().isSelected());
          assertEquals(
              "Pane creation\njava.lang.IllegalArgumentException: No road selected",
              detailText(details));
          details.setExpanded(true);
          layout(panel);
          panel.paint(graphics);
          ImageIO.write(
              image,
              "png",
              screenshots.resolve("extension-error-details-" + theme.id() + ".png").toFile());
        } catch (java.io.IOException failure) {
          throw new AssertionError(failure);
        } finally {
          graphics.dispose();
        }
      });
    }
  }

  @Test
  void recoveryPromptRetainsTheCopyLocationInEveryTheme() throws Exception {
    Path screenshots = Path.of(System.getProperty("studio.root"), "app/build/screenshots");
    Files.createDirectories(screenshots);
    String recovery = "1 recovery copy\n" + temporary.resolve("extension-recovery");
    for (Theme theme : Theme.values())
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        var prompt =
            ExtensionRecovery.recoveryPrompt(
                "Broken roads",
                "Studio saved recovery copies without overwriting the original files.",
                recovery);
        var details = disclosure(prompt);
        assertFalse(details.toggle().isSelected());
        assertFalse(prompt.introText().getText().contains(temporary.toString()));
        assertEquals(recovery, detailText(details));
        details.setExpanded(true);
        prompt.setSize(480, prompt.getPreferredSize().height);
        layout(prompt);
        var image =
            new BufferedImage(prompt.getWidth(), prompt.getHeight(), BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        try {
          prompt.printAll(graphics);
          ImageIO.write(
              image,
              "png",
              screenshots.resolve("extension-recovery-details-" + theme.id() + ".png").toFile());
        } catch (java.io.IOException failure) {
          throw new AssertionError(failure);
        } finally {
          graphics.dispose();
        }
      });
  }

  @Test
  void watchdogAttributesRealStalledEdtStackAndSavesCopiesBeforeRestartAdvice() throws Exception {
    try (var loader = new ModuleClassLoader(compileBlockedExtension())) {
      var blocked = loader.loadClass(BLOCKED_CLASS);
      var identity =
          new ExtensionWatchdog.Identity(
              BROKEN_ROADS, "sha256:" + "a".repeat(64), loader.getName(), Set.of(BLOCKED_CLASS));
      assertStallSavesRecoveryCopies(identity, blocked);
      assertUncaughtButtonFailureIsAttributed(identity, blocked);
    }
    SwingUtilities.invokeAndWait(() -> {});
  }

  private Map<String, byte[]> compileBlockedExtension() throws IOException {
    Path source = temporary.resolve("Blocked.java");
    Files.writeString(
        source,
        """
        package failurefixture;
        public class Blocked implements Runnable {
          public static void block(java.util.concurrent.CountDownLatch entered,
              java.util.concurrent.CountDownLatch release) throws Exception {
            entered.countDown();
            release.await();
          }
          public static void explode() { throw new IllegalStateException("Button listener failed"); }
          public void run() { explode(); }
        }
        """);
    assertEquals(
        0,
        ToolProvider.getSystemJavaCompiler()
            .run(null, null, null, "-d", temporary.toString(), source.toString()));
    return Map.of(
        "failurefixture/Blocked.class",
        Files.readAllBytes(temporary.resolve("failurefixture/Blocked.class")));
  }

  private void assertStallSavesRecoveryCopies(ExtensionWatchdog.Identity identity, Class<?> blocked)
      throws Exception {
    var block = blocked.getMethod("block", CountDownLatch.class, CountDownLatch.class);
    var eventThread = new AtomicReference<Thread>();
    SwingUtilities.invokeAndWait(() -> eventThread.set(Thread.currentThread()));
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var clock = new AtomicLong();
    var report = new AtomicReference<ExtensionRecovery.Report>();
    var identified = new AtomicReference<ExtensionWatchdog.Stall>();
    Path original = temporary.resolve("road.ae");
    Files.writeString(original, "saved");
    var recovery =
        new ExtensionRecovery(
            temporary.resolve("config"),
            () -> List.of(new ExtensionRecovery.Copy(original, "unsaved road")));
    try (var watchdog =
        new ExtensionWatchdog(
            eventThread.get(),
            STALL_THRESHOLD,
            clock::get,
            SwingUtilities::invokeLater,
            stall -> {
              identified.set(stall);
              try {
                report.set(recovery.prepare(stall));
              } catch (IOException failure) {
                throw new AssertionError(failure);
              }
            })) {
      watchdog.add(identity);
      SwingUtilities.invokeLater(() -> {
        try {
          block.invoke(null, entered, release);
        } catch (ReflectiveOperationException failure) {
          throw new AssertionError(failure);
        }
      });
      try {
        assertTrue(entered.await(5, TimeUnit.SECONDS), "The extension must enter its EDT handler");
        watchdog.tick();
        clock.set(STALL_THRESHOLD.minusMillis(1).toNanos());
        watchdog.tick();
        assertNull(identified.get());
        clock.set(STALL_THRESHOLD.toNanos());
        watchdog.tick();
        var stall = identified.get();
        assertNotNull(stall, "The watchdog must report at the stall threshold");
        assertEquals(identity, stall.extension());
        assertTrue(
            stall.stack().stream()
                .anyMatch(frame ->
                    BLOCKED_CLASS.equals(frame.getClassName())
                        && "block".equals(frame.getMethodName())
                        && identity.loaderName().equals(frame.getClassLoaderName())),
            () -> "The stalled handler should be in the extension's stack: " + stall.stack());
        assertEquals("saved", Files.readString(original));
        assertNotNull(report.get(), "Recovery must be prepared while the EDT is stalled");
        var copies = report.get().copies();
        assertEquals(1, copies.size());
        assertEquals("unsaved road", Files.readString(copies.getFirst()));
      } finally {
        release.countDown();
      }
    }
    SwingUtilities.invokeAndWait(() -> {});
  }

  private static void assertUncaughtButtonFailureIsAttributed(
      ExtensionWatchdog.Identity identity, Class<?> blocked) throws Exception {
    var reported = new CompletableFuture<ExtensionCalls.Notice>();
    try (var listener = ExtensionCalls.listen(BROKEN_ROADS, reported::complete)) {
      assertNotNull(listener);
      SwingUtilities.invokeAndWait(() -> ExtensionCalls.loaded(identity));
      try {
        SwingUtilities.invokeLater((Runnable) blocked.getConstructor().newInstance());
        var notice = reported.get(5, TimeUnit.SECONDS);
        assertTrue(notice.message().contains(BROKEN_ROADS));
        assertFalse(notice.message().contains("Button listener failed"));
        assertTrue(notice.details().contains("Button listener failed"));
      } finally {
        SwingUtilities.invokeAndWait(() -> ExtensionCalls.unloaded(identity));
      }
    }
  }

  @Test
  void disabledChoiceReplacesPriorConsentAndSurvivesStoreInstances() throws Exception {
    Path state = temporary.resolve("config");
    String fingerprint = "sha256:" + "a".repeat(64);
    var store = new ExtensionConsent(state.resolve("extension-consent"));
    assertTrue(
        store
            .request("Broken roads", fingerprint, (name, digest) -> true)
            .answer()
            .get(5, TimeUnit.SECONDS));
    ExtensionRecovery.disable(state, fingerprint);
    assertFalse(
        store
            .request("Broken roads", fingerprint, (name, digest) -> fail("Must not ask again"))
            .answer()
            .get(5, TimeUnit.SECONDS));
    assertFalse(
        new ExtensionConsent(state.resolve("extension-consent"))
            .request(
                "Broken roads", fingerprint, (name, digest) -> fail("Disable choice must persist"))
            .answer()
            .get(5, TimeUnit.SECONDS));
  }

  private static void layout(Container container) {
    container.doLayout();
    for (Component child : container.getComponents())
      if (child instanceof Container nested) layout(nested);
  }

  private static String text(Component component) {
    if (component instanceof JLabel label) return label.getText();
    if (component instanceof Container container) {
      var text = new StringBuilder();
      for (Component child : container.getComponents()) text.append(text(child)).append('\n');
      return text.toString();
    }
    return "";
  }

  private static Disclosure disclosure(Component component) {
    if (component instanceof Disclosure details) return details;
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var details = disclosure(child);
        if (details != null) return details;
      }
    return null;
  }

  private static String detailText(Disclosure details) {
    var content = details.content();
    var scroll = assertInstanceOf(javax.swing.JScrollPane.class, content.getComponent(0));
    return assertInstanceOf(javax.swing.JTextArea.class, scroll.getViewport().getView()).getText();
  }
}
