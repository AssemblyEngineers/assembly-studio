package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import org.assemblyengine.studio.cli.CommandReport;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.cli.SiteCommandOwnership;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.command.CommandTestHooks;
import org.assemblyengine.studio.workspace.command.LocalCommandPanel;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.editor.FormatSession;
import org.assemblyengine.studio.workspace.editor.SessionOperations;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FormatSessionTest {
  @TempDir Path root;

  @Test
  void aliasesReconcileOnlyMatchingTabsAndRetainLeaseUntilReadback() throws Exception {
    var site = Files.createDirectory(root.resolve("site"));
    var other = Files.createDirectory(root.resolve("other"));
    Files.writeString(site.resolve("site.ae"), "original");
    Files.writeString(other.resolve("site.ae"), "other original");
    var alias = Files.createSymbolicLink(root.resolve("alias"), site);
    var ownership = new SiteCommandOwnership();
    var operations = new SessionOperations();
    var session = new FormatSession(ownership, operations);
    var one = open(session, operations, site);
    var two = open(session, operations, alias);
    var unrelated = open(session, operations, other);
    var admission = reserve(session, alias);
    assertNotNull(admission.reservation());
    var reservation = admission.reservation();
    assertEquals(site.toRealPath(), reservation.canonicalRoot());
    assertTrue(ownership.blocked(site.toRealPath()));
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(operations.formatLocked());
      assertFalse(area(one).isEditable());
      assertThrows(IllegalStateException.class, operations::begin);
    });
    Files.writeString(site.resolve("site.ae"), "formatted");
    Files.writeString(other.resolve("site.ae"), "other external");
    var done = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(
        () -> reservation.reconcileAfterTermination(result -> done.countDown()));
    assertTrue(done.await(5, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(() -> {
      assertEquals("formatted", area(one).getText());
      assertEquals("formatted", area(two).getText());
      assertEquals("other original", area(unrelated).getText());
      assertFalse(operations.formatLocked());
      assertTrue(area(one).isEditable());
      one.dispose();
      two.dispose();
      unrelated.dispose();
    });
    assertFalse(ownership.blocked(site.toRealPath()));
  }

  @Test
  void anOpenKitTabIsReadAgainAfterFormatting() throws Exception {
    var site = Files.createDirectory(root.resolve("site"));
    Files.writeString(site.resolve("site.ae"), "original");
    var file = Path.of("data/kits/wall.aekit");
    Files.createDirectories(site.resolve(file).getParent());
    Files.writeString(site.resolve(file), "kit wall {}\n");
    var operations = new SessionOperations();
    var session = new FormatSession(new SiteCommandOwnership(), operations);
    var editor = open(session, operations, site);
    SwingUtilities.invokeAndWait(() -> editor.open(file));
    SwingTestSignals.awaitState(() -> file.equals(editor.currentFile()), "the kit's text");
    var reservation = reserve(session, site).reservation();
    assertNotNull(reservation);
    Files.writeString(site.resolve(file), "kit wall {\n}\n");
    var done = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(
        () -> reservation.reconcileAfterTermination(result -> done.countDown()));
    assertTrue(done.await(5, TimeUnit.SECONDS));

    SwingUtilities.invokeAndWait(() -> {
      assertEquals("kit wall {\n}\n", editor.selectedEditor().area().getText());
      editor.dispose();
    });
  }

  @Test
  void staleAndUnreadableTabsPreserveBuffersAndBaselines() throws Exception {
    var site = Files.createDirectory(root.resolve("site"));
    Files.writeString(site.resolve("site.ae"), "original");
    var ownership = new SiteCommandOwnership();
    var operations = new SessionOperations();
    var session = new FormatSession(ownership, operations);
    var editor = open(session, operations, site);
    var reservation = reserve(session, site).reservation();
    assertNotNull(reservation);
    SwingUtilities.invokeAndWait(() -> {
      area(editor).setText("temporary");
      area(editor).setText("original");
    });
    Files.writeString(site.resolve("site.ae"), "formatted");
    var result = new AtomicReference<FormatSession.Reconciliation>();
    var done = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(() ->
        reservation.reconcileAfterTermination(value -> {
          result.set(value);
          done.countDown();
        }));
    assertTrue(done.await(5, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(() -> {
      assertEquals("original", area(editor).getText());
    });
    var second = reserve(session, site).reservation();
    assertNotNull(second);
    Files.write(site.resolve("site.ae"), new byte[] {(byte) 0xff});
    var error = new AtomicReference<FormatSession.Reconciliation>();
    var doneAgain = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(() ->
        second.reconcileAfterTermination(value -> {
          error.set(value);
          doneAgain.countDown();
        }));
    assertTrue(doneAgain.await(5, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(() -> {
      assertEquals("original", area(editor).getText());
      assertTrue(error.get().documents().getFirst().contains("Studio couldn’t reload"));
      editor.dispose();
    });
  }

  @Test
  void anAgentPreparingItsCheckpointKeepsFormattingOutWithoutPreventingQuit() throws Exception {
    var site = Files.createDirectory(root.resolve("site"));
    Files.writeString(site.resolve("site.ae"), "original");
    var ownership = new SiteCommandOwnership();
    var operations = new SessionOperations();
    var session = new FormatSession(ownership, operations);
    var editor = open(session, operations, site);
    try {
      SwingUtilities.invokeAndWait(() -> editor.diskOwnedElsewhere(() -> true));
      var refused = reserve(session, site);
      assertNull(refused.reservation());
      assertTrue(refused.refusal().contains("agent"));
      SwingUtilities.invokeAndWait(() -> {
        assertFalse(operations.pending());
        assertFalse(operations.formatLocked());
        assertTrue(area(editor).isEditable());
      });
      assertTrue(ownership.prepareQuit());
    } finally {
      SwingUtilities.invokeAndWait(editor::dispose);
    }
  }

  @Test
  void pendingAndDirtyWorkRefuseAndResolverFailureUnlocks() throws Exception {
    var site = Files.createDirectory(root.resolve("site"));
    Files.writeString(site.resolve("site.ae"), "original");
    var ownership =
        new SiteCommandOwnership(path -> {
          throw new IOException("offline");
        });
    var operations = new SessionOperations();
    var session = new FormatSession(ownership, operations);
    var editor = open(session, operations, site);
    var token = new SessionOperations.Token[1];
    SwingUtilities.invokeAndWait(() -> token[0] = operations.begin());
    assertNull(reserve(session, site).reservation());
    SwingUtilities.invokeAndWait(() -> {
      token[0].workerExited();
      token[0].published();
      area(editor).setText("dirty");
    });
    assertTrue(reserve(session, site).refusal().contains("Save or discard"));
    SwingUtilities.invokeAndWait(() -> area(editor).setText("original"));
    var unavailable = reserve(session, site);
    assertFalse(unavailable.refusal().contains("offline"));
    assertTrue(unavailable.details().contains("offline"));
    SwingUtilities.invokeAndWait(() -> {
      assertFalse(operations.formatLocked());
      assertTrue(area(editor).isEditable());
      editor.dispose();
    });
    assertTrue(ownership.prepareQuit());
  }

  @Test
  void reservationSurvivesDisposalAndReentrantUnlockUntilReadsSettle() throws Exception {
    var site = Files.createDirectory(root.resolve("site"));
    Files.writeString(site.resolve("site.ae"), "original");
    var ownership = new SiteCommandOwnership();
    var operations = new SessionOperations();
    var reading = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var session =
        new FormatSession(
            ownership,
            operations,
            tab -> {
              reading.countDown();
              try {
                release.await();
              } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
              }
              return FormatSession.read(tab);
            });
    var editor = open(session, operations, site);
    var admission = reserve(session, site);
    var reservation = admission.reservation();
    assertNotNull(reservation);
    var done = new CountDownLatch(1);
    var result = new AtomicReference<FormatSession.Reconciliation>();
    SwingUtilities.invokeAndWait(() -> {
      editor.dispose();
      reservation.reconcileAfterTermination(value -> {
        result.set(value);
        done.countDown();
      });
    });
    assertTrue(reading.await(5, TimeUnit.SECONDS));
    assertTrue(ownership.blocked(site.toRealPath()));
    SwingUtilities.invokeAndWait(() -> assertTrue(operations.formatLocked()));
    release.countDown();
    assertTrue(done.await(5, TimeUnit.SECONDS));
    assertFalse(ownership.blocked(site.toRealPath()));
  }

  @Test
  void aCloseRequestedWhileFormattingWaitsAndFinishesWhenFormattingReleases() throws Exception {
    var site = Files.createDirectory(root.resolve("site"));
    Files.writeString(site.resolve("site.ae"), "original");
    var ownership = new SiteCommandOwnership();
    var operations = new SessionOperations();
    var session = new FormatSession(ownership, operations);
    var editor = open(session, operations, site);
    var first = reserve(session, site).reservation();
    assertNotNull(first);
    SwingUtilities.invokeAndWait(() -> {
      editor.dispose();
      // The format holds the tabs it captured, so the editor stays open and busy until it ends.
      assertEquals(Path.of("site.ae"), editor.currentFile());
      assertEquals(EditorPanel.SolveAdmission.BUSY, editor.solveAdmission());
    });
    Files.writeString(site.resolve("site.ae"), "formatted");
    var firstResult = new AtomicReference<FormatSession.Reconciliation>();
    var firstDone = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(() ->
        first.reconcileAfterTermination(value -> {
          firstResult.set(value);
          firstDone.countDown();
        }));
    assertTrue(firstDone.await(5, TimeUnit.SECONDS));
    assertTrue(firstResult.get().complete());
    SwingUtilities.invokeAndWait(() -> {
      assertNull(editor.currentFile());
      assertEquals(EditorPanel.SolveAdmission.CLOSED, editor.solveAdmission());
      assertFalse(operations.formatLocked());
    });
    // The closed editor no longer takes part in a later format.
    var second = reserve(session, site).reservation();
    assertNotNull(second);
    var secondResult = new AtomicReference<FormatSession.Reconciliation>();
    var secondDone = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(() ->
        second.reconcileAfterTermination(value -> {
          secondResult.set(value);
          secondDone.countDown();
        }));
    assertTrue(secondDone.await(5, TimeUnit.SECONDS));
    assertEquals(List.of(), secondResult.get().documents());
  }

  @Test
  void unlockDoesNotPermitReentrantReservation() throws Exception {
    var site = Files.createDirectory(root.resolve("site"));
    Files.writeString(site.resolve("site.ae"), "original");
    var ownership = new SiteCommandOwnership();
    var operations = new SessionOperations();
    var session = new FormatSession(ownership, operations);
    var editor = open(session, operations, site);
    var reservation = reserve(session, site).reservation();
    var reentrant = new AtomicReference<FormatSession.Admission>();
    var done = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(() -> {
      area(editor)
          .addPropertyChangeListener(
              "editable",
              e -> {
                if (Boolean.TRUE.equals(e.getNewValue())) session.reserve(site, reentrant::set);
              });
      reservation.reconcileAfterTermination(ignored -> done.countDown());
    });
    assertTrue(done.await(5, TimeUnit.SECONDS));
    assertNotNull(reentrant.get());
    assertNull(reentrant.get().reservation());
    SwingUtilities.invokeAndWait(editor::dispose);
  }

  @Test
  void reconciliationPreservesSelectionAndSkipsUnchangedBufferUpdates() throws Exception {
    var site = Files.createDirectory(root.resolve("site"));
    Files.writeString(site.resolve("site.ae"), "original text");
    var ownership = new SiteCommandOwnership();
    var operations = new SessionOperations();
    var session = new FormatSession(ownership, operations);
    var editor = open(session, operations, site);
    var events = new AtomicInteger();
    SwingUtilities.invokeAndWait(() -> {
      area(editor).select(2, 6);
      area(editor)
          .getDocument()
          .addDocumentListener(
              new DocumentListener() {
                public void insertUpdate(DocumentEvent e) {
                  events.incrementAndGet();
                }

                public void removeUpdate(DocumentEvent e) {
                  events.incrementAndGet();
                }

                public void changedUpdate(DocumentEvent e) {
                  events.incrementAndGet();
                }
              });
    });
    var first = reserve(session, site).reservation();
    var unchanged = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(
        () -> first.reconcileAfterTermination(result -> unchanged.countDown()));
    assertTrue(unchanged.await(5, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(0, events.get());
      assertEquals(2, area(editor).getSelectionStart());
      assertEquals(6, area(editor).getSelectionEnd());
    });
    var second = reserve(session, site).reservation();
    Files.writeString(site.resolve("site.ae"), "rewritten text");
    var rewritten = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(
        () -> second.reconcileAfterTermination(result -> rewritten.countDown()));
    assertTrue(rewritten.await(5, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(() -> {
      assertEquals("rewritten text", area(editor).getText());
      assertEquals(2, area(editor).getSelectionStart());
      assertEquals(6, area(editor).getSelectionEnd());
      editor.dispose();
    });
  }

  @Test
  void observerFailureDuringUnlockDoesNotStrandOwnership() throws Exception {
    var site = Files.createDirectory(root.resolve("site"));
    Files.writeString(site.resolve("site.ae"), "original");
    var ownership = new SiteCommandOwnership();
    var operations = new SessionOperations();
    var session = new FormatSession(ownership, operations);
    var editor = open(session, operations, site);
    var first = reserve(session, site).reservation();
    var done = new CountDownLatch(1);
    var result = new AtomicReference<FormatSession.Reconciliation>();
    SwingUtilities.invokeAndWait(() -> {
      editor.onStateChanged(() -> {
        throw new IllegalStateException("observer failure");
      });
      first.reconcileAfterTermination(value -> {
        result.set(value);
        done.countDown();
      });
    });
    assertTrue(done.await(5, TimeUnit.SECONDS));
    assertTrue(result.get().complete());
    assertFalse(ownership.blocked(site.toRealPath()));
    SwingUtilities.invokeAndWait(() -> {
      assertFalse(operations.formatLocked());
      assertTrue(area(editor).isEditable());
      editor.onStateChanged(() -> {});
    });
    var second = reserve(session, site).reservation();
    assertNotNull(second);
    var finished = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(
        () -> second.reconcileAfterTermination(value -> finished.countDown()));
    assertTrue(finished.await(5, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(editor::dispose);
  }

  @Test
  void unexpectedReconciliationFailureReportsAndRetainsOwnership() throws Exception {
    var site = Files.createDirectory(root.resolve("site"));
    Files.writeString(site.resolve("site.ae"), "original");
    var ownership = new SiteCommandOwnership();
    var operations = new SessionOperations();
    var session =
        new FormatSession(
            ownership,
            operations,
            tab -> {
              throw new IllegalStateException("broken reader");
            });
    var editor = open(session, operations, site);
    var reservation = reserve(session, site).reservation();
    var result = new AtomicReference<FormatSession.Reconciliation>();
    var done = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(() ->
        reservation.reconcileAfterTermination(value -> {
          result.set(value);
          done.countDown();
        }));
    assertTrue(done.await(5, TimeUnit.SECONDS));
    assertFalse(result.get().complete());
    assertTrue(result.get().documents().getFirst().contains("broken reader"));
    assertTrue(ownership.blocked(site.toRealPath()));
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(operations.formatLocked());
      editor.dispose();
    });
  }

  @Test
  void commandHandoffKeepsClaimThroughActualEditorReadback() throws Exception {
    var site = Files.createDirectory(root.resolve("site"));
    Files.writeString(site.resolve("site.ae"), "original");
    var ownership = new SiteCommandOwnership();
    var operations = new SessionOperations();
    var reading = new CountDownLatch(1);
    var releaseRead = new CountDownLatch(1);
    var session =
        new FormatSession(
            ownership,
            operations,
            tab -> {
              reading.countDown();
              try {
                if (!releaseRead.await(5, TimeUnit.SECONDS))
                  throw new AssertionError("readback not released");
              } catch (InterruptedException e) {
                throw new AssertionError(e);
              }
              return FormatSession.read(tab);
            });
    var editor = open(session, operations, site);
    var reservation = reserve(session, site).reservation();
    var owner = new LocalCommandRuns(ownership);
    var invocation = new Invocation(Path.of("/unused-fixture"), site, List.of("--json", "fmt"));
    var run =
        CommandTestHooks.submitReserved(
            owner,
            "rewrite",
            invocation,
            new LocalCommandPanel.Run() {
              public CommandReport run(Invocation checked) {
                assertEquals(invocation, checked);
                try {
                  Files.writeString(site.resolve("site.ae"), "formatted");
                } catch (IOException e) {
                  throw new AssertionError(e);
                }
                return new CommandReport("fixture finished", "raw", "");
              }

              public void cancel() {}
            },
            10000,
            reservation.canonicalRoot(),
            reservation.lease(),
            reservation::reconcile);
    assertTrue(reading.await(5, TimeUnit.SECONDS));
    assertTrue(run.running());
    assertNull(ownership.acquire(site.toRealPath()));
    assertFalse(owner.prepareQuit());
    SwingUtilities.invokeAndWait(() -> assertTrue(operations.formatLocked()));
    releaseRead.countDown();
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (run.running() && System.nanoTime() < deadline) Thread.sleep(5);
    assertFalse(run.running());
    assertFalse(run.releaseBlocked());
    assertEquals("raw", run.report().stdout());
    assertFalse(ownership.blocked(site.toRealPath()));
    SwingUtilities.invokeAndWait(() -> {
      assertEquals("formatted", area(editor).getText());
      assertFalse(operations.formatLocked());
      editor.dispose();
    });
  }

  private EditorPanel open(FormatSession session, SessionOperations operations, Path root)
      throws Exception {
    var site = DemoSite.openLocal(root);
    var panel = new EditorPanel[1];
    var opened = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      panel[0] = new EditorPanel(site, ignored -> {}, ignored -> null, operations);
      session.register(panel[0].formatParticipant());
      panel[0].onStateChanged(() -> {
        if (!panel[0].isBusy() && panel[0].currentFile() != null) opened.countDown();
      });
      panel[0].open(Path.of("site.ae"));
    });
    assertTrue(opened.await(5, TimeUnit.SECONDS));
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    var pending = new boolean[1];
    do {
      SwingUtilities.invokeAndWait(() -> pending[0] = operations.pending());
      if (pending[0]) Thread.yield();
    } while (pending[0] && System.nanoTime() < deadline);
    assertFalse(pending[0]);
    return panel[0];
  }

  private static FormatSession.Admission reserve(FormatSession session, Path root)
      throws Exception {
    var result = new AtomicReference<FormatSession.Admission>();
    var done = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(() ->
        session.reserve(
            root,
            value -> {
              result.set(value);
              done.countDown();
            }));
    assertTrue(done.await(5, TimeUnit.SECONDS));
    return result.get();
  }

  private static RSyntaxTextArea area(EditorPanel editor) {
    return find(editor, RSyntaxTextArea.class);
  }

  private static <T extends Component> T find(Component component, Class<T> type) {
    if (type.isInstance(component)) return type.cast(component);
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var found = find(child, type);
        if (found != null) return found;
      }
    return null;
  }
}
