package org.assemblyengine.studio.workspace.plan;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitListSize;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitText;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.assemblyengine.studio.workspace.plan.ArtifactBrowserTest.named;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Container;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.JList;
import javax.swing.JTextArea;
import javax.swing.JToggleButton;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.artifacts.InspectionRecordInspection;
import org.assemblyengine.studio.artifacts.PlanInspection;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.workspace.command.CommandDefaults;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class PlanBrowserTest {
  @BeforeEach
  void installTheme() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
  }

  private static final String PLAN = "p-5160af9d302b9546";
  private static final InspectionRecordInspection.Result RECORD =
      new InspectionRecordInspection.Result(
          InspectionRecordInspection.Status.UNVERIFIED,
          "The saved render hashes match the files read. This does not prove who inspected them.",
          new InspectionRecordInspection.Record(
              "site-lead",
              PLAN,
              "sha256:" + "a".repeat(64),
              List.of(
                  new InspectionRecordInspection.Render(
                      ".ae/plans/" + PLAN + "/renders/iso.change.png",
                      "sha256:" + "b".repeat(64)))));

  @Test
  void inspectionRecordDetailsIdentifyRecordedEvidenceWithoutAttestation() {
    String text = PlanBrowser.formatRecord(RECORD);
    assertTrue(text.contains("Saved"));
    assertTrue(text.contains("Name recorded on the inspection: site-lead"));
    assertTrue(text.contains("iso.change.png"));
    assertTrue(text.contains("does not prove who inspected them"));
  }

  @Test
  void aMissingInspectionRecordIsOnlyReportedOnce() {
    var result =
        new InspectionRecordInspection.Result(
            InspectionRecordInspection.Status.ABSENT, "Inspection record is absent", null);
    assertEquals("No inspection record saved.", PlanBrowser.formatRecord(result).strip());
  }

  @Test
  void inspectionRecordDetailsInEachTheme() throws Exception {
    Path output = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
    Files.createDirectories(output);
    for (var theme : Theme.values()) {
      var browser = new AtomicReference<PlanBrowser>();
      var listed = new CountDownLatch(1);
      var read = new CountDownLatch(1);
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        var panel =
            new PlanBrowser(
                new PlanBrowser.Backend() {
                  public PlanInspection.Discovery discover() {
                    return new PlanInspection.Discovery(
                        PlanInspection.DiscoveryStatus.AVAILABLE, "Available", List.of(PLAN));
                  }

                  public PlanInspection.Result inspect(String id) {
                    return new PlanInspection.Result(
                        PlanInspection.Status.UNVERIFIED,
                        "Saved plan facts only.",
                        new PlanInspection.Manifest(
                            id,
                            false,
                            1,
                            new PlanInspection.Provenance("model", "snapshot", "build"),
                            List.of()));
                  }

                  public InspectionRecordInspection.Result inspectRecord(
                      String id, PlanInspection.Result plan) {
                    return RECORD;
                  }
                });
        browser.set(panel);
        details(panel)
            .getDocument()
            .addDocumentListener(
                listener(() -> {
                  if (details(panel).getText().startsWith("Select a plan")) listed.countDown();
                  if (details(panel).getText().startsWith("Saved plan " + PLAN)) read.countDown();
                }));
      });
      assertTrue(listed.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> plans(browser.get()).setSelectedIndex(0));
      assertTrue(read.await(5, TimeUnit.SECONDS));
      var image = new AtomicReference<BufferedImage>();
      SwingUtilities.invokeAndWait(() -> {
        var panel = browser.get();
        assertFalse(details(panel).getText().contains("site-lead"));
        var disclosure = named(panel, JToggleButton.class, "planBrowserRawDetails");
        disclosure.doClick();
        assertEquals(
            PlanBrowser.formatRecord(RECORD).stripLeading(),
            named(panel, JTextArea.class, "planBrowserRawDetailsOutput").getText());
        assertEquals(StudioTheme.px("dialog-width-wide"), panel.getPreferredSize().width);
        var size = panel.getPreferredSize();
        panel.setSize(size);
        layoutTree(panel);
        image.set(new BufferedImage(size.width, size.height, BufferedImage.TYPE_INT_ARGB));
        var graphics = image.get().createGraphics();
        panel.printAll(graphics);
        graphics.dispose();
        panel.close();
      });
      ImageIO.write(
          image.get(),
          "png",
          output.resolve("plan-inspection-record-" + theme.id() + ".png").toFile());
    }
  }

  private static void layoutTree(Container container) {
    container.doLayout();
    for (var child : container.getComponents())
      if (child instanceof Container nested) layoutTree(nested);
  }

  @TempDir Path temporary;

  @ParameterizedTest
  @EnumSource(Theme.class)
  void standaloneDirectoryShowsEvidenceAndRefusal(Theme theme) throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(theme));
    Path source =
        Path.of(getClass().getResource("/contracts/plan-directory/one-box/.ae/plans").toURI());
    Path original;
    try (var children = Files.newDirectoryStream(source)) {
      original = children.iterator().next();
    }
    Path selected = temporary.resolve(original.getFileName());
    try (var paths = Files.walk(original)) {
      for (Path path : paths.toList()) {
        Path target = selected.resolve(original.relativize(path).toString());
        if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) Files.createDirectories(target);
        else Files.copy(path, target, StandardCopyOption.COPY_ATTRIBUTES);
      }
    }
    assertStandaloneShows(
        selected, "Saved plan " + selected.getFileName(), null, null, theme, "standalone-read");
    Path invalid = Files.createDirectory(temporary.resolve("not-a-plan"));
    assertStandaloneShows(
        invalid,
        "Studio couldn’t read plan",
        "file.open-plan",
        "Invalid plan directory name",
        theme,
        "standalone-invalid");
    Path missing = Files.createDirectory(temporary.resolve("p-0000000000000000"));
    assertStandaloneShows(
        missing,
        "is missing files.",
        "file.open-plan",
        "Plan or manifest is absent",
        theme,
        "standalone-missing");
    Files.createFile(selected.resolve("legacy.json.gz"));
    assertStandaloneShows(
        selected,
        "This plan uses an older file format.",
        null,
        "legacy.json.gz",
        theme,
        "standalone-older-format");
  }

  private void assertStandaloneShows(
      Path path, String expected, String action, String diagnostic, Theme theme, String state)
      throws Exception {
    var loaded = new CountDownLatch(1);
    var shown = new CountDownLatch(1);
    var browser = new AtomicReference<PlanBrowser>();
    var dispatched = new AtomicReference<String>();
    SwingUtilities.invokeAndWait(() -> {
      var panel = new PlanBrowser(path, () -> {});
      panel.attachActions(
          new ActionContext() {
            public void run(String id) {
              dispatched.set(id);
            }

            public String commandLine(String id) {
              return null;
            }

            public void status(String text) {}
          });
      browser.set(panel);
      details(panel)
          .getDocument()
          .addDocumentListener(
              listener(() -> {
                String text = details(panel).getText();
                if (text.contains("Select the plan to see")) loaded.countDown();
                if (text.contains(expected)) shown.countDown();
              }));
    });
    try {
      assertTrue(loaded.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {
        var select = named(browser.get(), JButton.class, "planBrowserNext");
        assertEquals("Select plan", select.getText());
        assertTrue(Buttons.acts(select) && select.isVisible());
        select.doClick();
      });
      assertTrue(shown.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(
            details(browser.get())
                .getText()
                .contains(path.toAbsolutePath().normalize().toString()));
        assertTrue(
            details(browser.get())
                .getText()
                .contains("Plan ID from folder name: " + path.getFileName()));
        if (diagnostic != null) {
          assertFalse(details(browser.get()).getText().contains(diagnostic));
          var raw = named(browser.get(), JTextArea.class, "planBrowserRawDetailsOutput");
          assertTrue(raw.getText().contains(diagnostic));
          assertTrue(raw.getText().contains("Plan ID: " + path.getFileName()));
        }
        var next = named(browser.get(), JButton.class, "planBrowserNext");
        if (action == null) {
          assertFalse(next.isVisible());
          assertEquals(browser.get().closeButton(), browser.get().defaultButton());
          assertNull(dispatched.get());
        } else {
          assertTrue(next.isVisible() && Buttons.acts(next) && next.isFocusable());
          next.doClick();
          assertEquals(action, dispatched.get());
        }
      });
      ArtifactBrowserRefreshTest.capture(browser.get(), theme, state);
    } finally {
      SwingUtilities.invokeAndWait(() -> browser.get().close());
    }
  }

  @Test
  void selectionShowsUnverifiedEvidenceAndIgnoresLateResult() throws Exception {
    var backend = new DelayedFirstInspection();
    var selection = new ObservedSelection();
    var browser = onEdt(() -> new PlanBrowser(backend, () -> {}, selection));
    try {
      var list = onEdt(() -> plans(browser));
      awaitListSize(onEdt(list::getModel), 2);
      assertEquals(0, selection.deliveries.get());
      SwingUtilities.invokeAndWait(() -> list.setSelectedIndex(0));
      assertTrue(backend.firstStarted.await(5, TimeUnit.SECONDS), "First inspection did not start");
      awaitText(
          onEdt(() -> details(browser)),
          text -> text.contains("Saved plan " + DelayedFirstInspection.SECOND),
          () -> list.setSelectedIndex(1),
          "unverified evidence for the second plan");
      assertEquals(DelayedFirstInspection.SECOND, selection.id.get());
      assertTrue(
          backend.firstInterrupted.await(5, TimeUnit.SECONDS),
          "Changing the selection did not cancel the first inspection");
      backend.releaseFirst.countDown();
      assertTrue(
          backend.firstFinished.await(5, TimeUnit.SECONDS), "First inspection did not return");
      SwingUtilities.invokeAndWait(() -> {
        String text = details(browser).getText();
        assertTrue(text.contains("Saved plan " + DelayedFirstInspection.SECOND), text);
        assertTrue(text.contains("may no longer match the design or world"), text);
        assertEquals(1, selection.deliveries.get());
      });
    } finally {
      backend.releaseFirst.countDown();
      SwingUtilities.invokeAndWait(browser::close);
    }
    assertNull(selection.id.get());
  }

  private static final class DelayedFirstInspection implements PlanBrowser.Backend {
    private static final String FIRST = "p-0000000000000001";
    private static final String SECOND = "p-0000000000000002";
    private final CountDownLatch firstStarted = new CountDownLatch(1);
    private final CountDownLatch firstInterrupted = new CountDownLatch(1);
    private final CountDownLatch releaseFirst = new CountDownLatch(1);
    private final CountDownLatch firstFinished = new CountDownLatch(1);

    public PlanInspection.Discovery discover() {
      return new PlanInspection.Discovery(
          PlanInspection.DiscoveryStatus.AVAILABLE, "Available", List.of(FIRST, SECOND));
    }

    public PlanInspection.Result inspect(String id) {
      if (!id.equals(FIRST)) return savedEvidence(id);
      firstStarted.countDown();
      // A read can return after interruption, so hold the first result until the second is shown.
      while (releaseFirst.getCount() != 0) {
        try {
          releaseFirst.await();
        } catch (InterruptedException ignored) {
          firstInterrupted.countDown();
        }
      }
      var result = savedEvidence(id);
      firstFinished.countDown();
      return result;
    }

    private static PlanInspection.Result savedEvidence(String id) {
      return new PlanInspection.Result(
          PlanInspection.Status.UNVERIFIED,
          "Saved plan read. It may no longer match the design or world.",
          new PlanInspection.Manifest(
              id,
              false,
              2,
              new PlanInspection.Provenance(
                  "sha256:" + "1".repeat(64),
                  "sha256:" + "2".repeat(64),
                  "sha256:" + "3".repeat(64)),
              List.of("iso", "top")));
    }
  }

  private static final class ObservedSelection implements PlanBrowser.Selection {
    private final AtomicReference<String> id = new AtomicReference<>();
    private final AtomicInteger deliveries = new AtomicInteger();

    public void clear() {
      id.set(null);
    }

    public void inspected(String planId, PlanInspection.Result result) {
      assertTrue(SwingUtilities.isEventDispatchThread());
      id.set(planId);
      deliveries.incrementAndGet();
    }
  }

  @Test
  void clearingSelectionCancelsInspectionAndClearsDisplayedEvidence() throws Exception {
    var discovered = new CountDownLatch(1);
    var started = new CountDownLatch(1);
    var interrupted = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var browser = new AtomicReference<PlanBrowser>();
    SwingUtilities.invokeAndWait(() -> {
      var panel =
          new PlanBrowser(
              new PlanBrowser.Backend() {
                public PlanInspection.Discovery discover() {
                  return new PlanInspection.Discovery(
                      PlanInspection.DiscoveryStatus.AVAILABLE,
                      "Available",
                      List.of("p-0000000000000001"));
                }

                public PlanInspection.Result inspect(String id) {
                  started.countDown();
                  try {
                    release.await();
                  } catch (InterruptedException e) {
                    interrupted.countDown();
                    Thread.currentThread().interrupt();
                  }
                  return new PlanInspection.Result(
                      PlanInspection.Status.ABSENT, "Obsolete result", null);
                }
              });
      browser.set(panel);
      details(panel)
          .getDocument()
          .addDocumentListener(
              listener(() -> {
                if (details(panel).getText().contains("Select a plan to see"))
                  discovered.countDown();
              }));
    });
    try {
      assertTrue(discovered.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> plans(browser.get()).setSelectedIndex(0));
      assertTrue(started.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(
            "Reading plan " + CommandDefaults.shortId(plans(browser.get()).getSelectedValue()),
            details(browser.get()).getText());
        var cancel = named(browser.get(), JButton.class, "planBrowserRead");
        assertEquals("Cancel", cancel.getText());
        cancel.doClick();
        assertEquals("Reading cancelled.", details(browser.get()).getText());
      });
      assertTrue(interrupted.await(5, TimeUnit.SECONDS));
      SwingUtilities.invokeAndWait(() -> {
        assertEquals("Reading cancelled.", details(browser.get()).getText());
        browser.get().close();
      });
    } finally {
      release.countDown();
      SwingUtilities.invokeAndWait(() -> browser.get().close());
    }
  }

  @Test
  void discoveryFailureIsVisible() throws Exception {
    var shown = new CountDownLatch(1);
    var browser = new AtomicReference<PlanBrowser>();
    SwingUtilities.invokeAndWait(() -> {
      var panel =
          new PlanBrowser(
              new PlanBrowser.Backend() {
                @Override
                public PlanInspection.Discovery discover() {
                  return new PlanInspection.Discovery(
                      PlanInspection.DiscoveryStatus.REFUSED,
                      "Symbolic link in plan path",
                      List.of());
                }

                @Override
                public PlanInspection.Result inspect(String id) {
                  throw new AssertionError();
                }
              });
      browser.set(panel);
      details(panel)
          .getDocument()
          .addDocumentListener(
              listener(() -> {
                if (details(panel).getText().startsWith("Studio couldn’t read the plan folder."))
                  shown.countDown();
              }));
    });
    assertTrue(shown.await(5, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(() -> {
      assertFalse(details(browser.get()).getText().contains("Symbolic link"));
      assertEquals(
          "Symbolic link in plan path",
          named(browser.get(), JTextArea.class, "planBrowserRawDetailsOutput").getText());
      browser.get().close();
    });
  }

  @Test
  void closedBrowserIgnoresDiscoveryResult() throws Exception {
    var started = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var finished = new CountDownLatch(1);
    var browser = new AtomicReference<PlanBrowser>();
    SwingUtilities.invokeAndWait(() -> {
      var panel =
          new PlanBrowser(
              new PlanBrowser.Backend() {
                @Override
                public PlanInspection.Discovery discover() {
                  started.countDown();
                  while (release.getCount() != 0) {
                    try {
                      release.await();
                    } catch (InterruptedException ignored) {
                    }
                  }
                  finished.countDown();
                  return new PlanInspection.Discovery(
                      PlanInspection.DiscoveryStatus.AVAILABLE,
                      "Available",
                      List.of("p-0000000000000001"));
                }

                @Override
                public PlanInspection.Result inspect(String id) {
                  throw new AssertionError();
                }
              });
      browser.set(panel);
    });
    assertTrue(started.await(5, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(() -> browser.get().close());
    release.countDown();
    assertTrue(finished.await(5, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(() -> assertEquals(0, plans(browser.get()).getModel().getSize()));
  }

  @Test
  void demoExplainsUnavailable() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var panel = new PlanBrowser(null);
      assertTrue(details(panel).getText().contains("Open a site"));
      panel.close();
    });
  }

  @SuppressWarnings("unchecked")
  private static JList<String> plans(PlanBrowser panel) {
    return (JList<String>) WorkspaceTestSupport.component(panel, JList.class);
  }

  private static JTextArea details(PlanBrowser panel) {
    return named(panel, JTextArea.class, "planBrowserDetails");
  }

  private static DocumentListener listener(Runnable changed) {
    return new DocumentListener() {
      @Override
      public void insertUpdate(DocumentEvent event) {
        changed.run();
      }

      @Override
      public void removeUpdate(DocumentEvent event) {
        changed.run();
      }

      @Override
      public void changedUpdate(DocumentEvent event) {
        changed.run();
      }
    };
  }
}
