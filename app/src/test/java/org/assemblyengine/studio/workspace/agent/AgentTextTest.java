package org.assemblyengine.studio.workspace.agent;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.text.Document;
import javax.swing.text.PlainDocument;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(10)
class AgentTextTest {
  @Test
  void preservesInitialTextAndDefersCoalescedChangesToTheEdt() throws Exception {
    var fixture =
        onEdt(() -> {
          var value = new Fixture(new JTextArea("Existing"));
          value.presenter.append(" first");
          value.presenter.append(" second");
          assertEquals("Existing", value.area.getText());
          assertEquals(0, value.events.insertions);
          assertEquals(0, value.changes);
          return value;
        });
    runEdt(() -> {
      assertEquals("Existing first second", fixture.area.getText());
      assertEquals(fixture.area.getDocument().getLength(), fixture.area.getCaretPosition());
      assertEquals(1, fixture.events.insertions);
      assertEquals(0, fixture.events.removals);
      assertEquals(" first second".length(), fixture.events.insertedCharacters);
      assertEquals(1, fixture.changes);
      assertTrue(fixture.failures.isEmpty());
      fixture.presenter.close();
    });
  }

  @Test
  void replacementDiscardsEarlierPendingTextWithoutSynchronousDocumentChanges() throws Exception {
    var fixture =
        onEdt(() -> {
          var value = new Fixture(new JTextArea("Existing"));
          value.presenter.append(" discarded");
          value.presenter.setText("also discarded");
          value.presenter.setText("Replacement");
          value.presenter.append(" and delta");
          assertEquals("Existing", value.area.getText());
          assertEquals(0, value.changes);
          return value;
        });
    runEdt(() -> {
      assertEquals("Replacement and delta", fixture.area.getText());
      assertEquals(1, fixture.events.insertions);
      assertEquals(1, fixture.events.removals);
      assertEquals(1, fixture.changes);
      fixture.presenter.close();
    });
  }

  @Test
  void largeStreamInsertsOnlyEachNewDeltaAndPreservesEveryChunk() throws Exception {
    String chunk = "A streamed line with unicode \u03bb and a newline.\n";
    int batches = 12;
    int chunksPerBatch = 1_000;
    var fixture = onEdt(() -> new Fixture(new JTextArea()));
    for (int batch = 0; batch < batches; batch++) {
      runEdt(() -> {
        int previousLength = fixture.area.getDocument().getLength();
        for (int i = 0; i < chunksPerBatch; i++) fixture.presenter.append(chunk);
        assertEquals(previousLength, fixture.area.getDocument().getLength());
      });
      int completed = batch + 1;
      runEdt(() -> {
        assertEquals(completed * chunksPerBatch * chunk.length(), fixture.area.getText().length());
        assertEquals(completed, fixture.events.insertions);
        assertEquals(0, fixture.events.removals);
        assertEquals(fixture.area.getText().length(), fixture.events.insertedCharacters);
      });
    }
    runEdt(() -> {
      assertEquals(chunk.repeat(batches * chunksPerBatch), fixture.area.getText());
      assertEquals(batches, fixture.changes);
      assertTrue(fixture.failures.isEmpty());
      fixture.presenter.close();
    });
  }

  @Test
  void changesRequestedDuringDocumentNotificationStayDeferred() throws Exception {
    var fixture =
        onEdt(() -> {
          var value = new Fixture(new JTextArea());
          value
              .area
              .getDocument()
              .addDocumentListener(
                  new DocumentListener() {
                    private boolean first = true;

                    @Override
                    public void insertUpdate(DocumentEvent event) {
                      if (!first) return;
                      first = false;
                      value.presenter.setText("Replacement");
                      value.presenter.append(" from listener");
                      assertEquals("First", value.area.getText());
                      assertEquals(0, value.changes);
                    }

                    @Override
                    public void removeUpdate(DocumentEvent event) {}

                    @Override
                    public void changedUpdate(DocumentEvent event) {}
                  });
          value.presenter.setText("First");
          value.presenter.flush();
          assertEquals("First", value.area.getText());
          assertEquals(1, value.changes);
          return value;
        });
    runEdt(() -> {
      assertEquals("Replacement from listener", fixture.area.getText());
      assertEquals(2, fixture.changes);
      assertTrue(fixture.failures.isEmpty());
      fixture.presenter.close();
    });
  }

  @Test
  void explicitFlushInvalidatesItsQueuedDrain() throws Exception {
    var fixture =
        onEdt(() -> {
          var value = new Fixture(new JTextArea());
          value.presenter.setText("Demo");
          value.presenter.flush();
          assertEquals("Demo", value.area.getText());
          assertEquals(1, value.changes);
          value.presenter.append(" after flush");
          assertEquals("Demo", value.area.getText());
          return value;
        });
    runEdt(() -> {
      assertEquals("Demo after flush", fixture.area.getText());
      assertEquals(2, fixture.changes);
      assertEquals(2, fixture.events.insertions);
      fixture.presenter.close();
    });
  }

  @Test
  void documentListenerFailureRecoversOnAFreshDocumentAndRetainsBufferedChanges() throws Exception {
    var original = new AtomicReference<Document>();
    var problem = new NullPointerException("child view");
    var fixture =
        onEdt(() -> {
          var value = new Fixture(new JTextArea("Initial"));
          original.set(value.area.getDocument());
          value
              .area
              .getDocument()
              .addDocumentListener(
                  new DocumentListener() {
                    private boolean first = true;

                    @Override
                    public void insertUpdate(DocumentEvent event) {
                      if (first) {
                        first = false;
                        throw problem;
                      }
                    }

                    @Override
                    public void removeUpdate(DocumentEvent event) {}

                    @Override
                    public void changedUpdate(DocumentEvent event) {}
                  });
          value.presenter.append(" first");
          assertDoesNotThrow(value.presenter::flush);
          assertSame(original.get(), value.area.getDocument());
          assertEquals(List.of(problem), value.failures);
          assertEquals(0, value.changes);
          value.presenter.append(" while recovering");
          value.presenter.flush();
          assertSame(original.get(), value.area.getDocument());
          return value;
        });
    runEdt(() -> {
      assertNotSame(original.get(), fixture.area.getDocument());
      assertInstanceOf(PlainDocument.class, fixture.area.getDocument());
      assertEquals("Initial first while recovering", fixture.area.getText());
      assertEquals(fixture.area.getText().length(), fixture.area.getCaretPosition());
      assertEquals(1, fixture.changes);
      fixture.presenter.append(" later");
    });
    runEdt(() -> {
      assertEquals("Initial first while recovering later", fixture.area.getText());
      assertEquals(List.of(problem), fixture.failures);
      assertEquals(2, fixture.changes);
      fixture.presenter.close();
    });
  }

  @Test
  void oneShotCaretFailureDoesNotEscapeAndLaterUpdatesStillFollowTheEnd() throws Exception {
    var original = new AtomicReference<Document>();
    var fixture =
        onEdt(() -> {
          var area = new FailingCaretArea();
          var value = new Fixture(area);
          original.set(area.getDocument());
          area.remainingFailures = 1;
          value.presenter.setText("Canonical text");
          assertDoesNotThrow(value.presenter::flush);
          assertEquals(1, value.failures.size());
          assertSame(original.get(), area.getDocument());
          return value;
        });
    runEdt(() -> {
      assertNotSame(original.get(), fixture.area.getDocument());
      assertEquals("Canonical text", fixture.area.getText());
      assertEquals("Canonical text".length(), fixture.area.getCaretPosition());
      fixture.presenter.append(" plus later text");
    });
    runEdt(() -> {
      assertEquals("Canonical text plus later text", fixture.area.getText());
      assertEquals(fixture.area.getText().length(), fixture.area.getCaretPosition());
      assertEquals(1, fixture.failures.size());
      assertEquals(2, fixture.changes);
      fixture.presenter.close();
    });
  }

  @Test
  void persistentFailureHasOnlyOneAutomaticRecoveryEvenWhenFailureObserverThrows()
      throws Exception {
    var reports = new ArrayList<RuntimeException>();
    var area = onEdt(FailingCaretArea::new);
    var presenter =
        onEdt(() -> {
          var value =
              new AgentText(
                  area,
                  exception -> {
                    assertTrue(SwingUtilities.isEventDispatchThread());
                    reports.add(exception);
                    throw new IllegalStateException("Failure observer");
                  },
                  () -> fail("No render has succeeded"));
          area.persistentFailure = true;
          value.setText("Retain this");
          assertDoesNotThrow(value::flush);
          assertEquals(1, reports.size());
          return value;
        });
    runEdt(() -> assertEquals(2, reports.size()));
    runEdt(() -> assertEquals(2, reports.size()));
    runEdt(() -> {
      assertEquals(2, reports.size());
      presenter.append(" and a future change");
      presenter.flush();
      assertEquals(3, reports.size());
    });
    runEdt(() -> assertEquals(4, reports.size()));
    runEdt(() -> {
      assertEquals(4, reports.size());
      assertEquals("Retain this and a future change", area.getText());
      presenter.close();
    });
  }

  @Test
  void changedObserverFailureIsReportedWithoutRebuildingOrRetryingTheDocument() throws Exception {
    var failures = new ArrayList<RuntimeException>();
    var problem = new IllegalStateException("Changed observer");
    var area = onEdt(JTextArea::new);
    var document = onEdt(area::getDocument);
    var presenter =
        onEdt(() -> {
          var value =
              new AgentText(
                  area,
                  failures::add,
                  () -> {
                    throw problem;
                  });
          value.setText("Still presented");
          return value;
        });
    runEdt(() -> {
      assertEquals("Still presented", area.getText());
      assertEquals(List.of(problem), failures);
      assertSame(document, area.getDocument());
      presenter.append(" later");
    });
    runEdt(() -> {
      assertEquals("Still presented later", area.getText());
      assertEquals(List.of(problem, problem), failures);
      assertSame(document, area.getDocument());
      presenter.close();
    });
  }

  @Test
  void closeInvalidatesPendingUpdatesAndRejectsLateChanges() throws Exception {
    var fixture =
        onEdt(() -> {
          var value = new Fixture(new JTextArea("Keep visible"));
          value.presenter.setText("Never render");
          value.presenter.append(" or this");
          value.presenter.close();
          value.presenter.setText("Late replacement");
          value.presenter.append("Late delta");
          value.presenter.flush();
          value.presenter.close();
          return value;
        });
    runEdt(() -> {
      assertEquals("Keep visible", fixture.area.getText());
      assertEquals(0, fixture.events.insertions);
      assertEquals(0, fixture.events.removals);
      assertEquals(0, fixture.changes);
      assertTrue(fixture.failures.isEmpty());
    });
  }

  @Test
  void closeAlsoInvalidatesDeferredRecovery() throws Exception {
    var original = new AtomicReference<Document>();
    var fixture =
        onEdt(() -> {
          var area = new FailingCaretArea();
          var value = new Fixture(area);
          original.set(area.getDocument());
          area.remainingFailures = 1;
          value.presenter.setText("Rendered before caret failure");
          value.presenter.flush();
          assertEquals(1, value.failures.size());
          value.presenter.close();
          return value;
        });
    runEdt(() -> {
      assertSame(original.get(), fixture.area.getDocument());
      assertEquals(1, fixture.failures.size());
      assertEquals(0, fixture.changes);
    });
  }

  @Test
  void constructionAndEveryPublicMutationRequireTheEdtEvenAfterClose() throws Exception {
    var fixture = onEdt(() -> new Fixture(new JTextArea("Initial")));
    assertFalse(SwingUtilities.isEventDispatchThread());
    assertThrows(
        IllegalStateException.class, () -> new AgentText(fixture.area, exception -> {}, () -> {}));
    assertThrows(IllegalStateException.class, () -> fixture.presenter.setText("Off EDT"));
    assertThrows(IllegalStateException.class, () -> fixture.presenter.append("Off EDT"));
    assertThrows(IllegalStateException.class, fixture.presenter::flush);
    assertThrows(IllegalStateException.class, fixture.presenter::close);
    runEdt(() -> {
      assertEquals("Initial", fixture.area.getText());
      fixture.presenter.close();
    });
    assertThrows(IllegalStateException.class, () -> fixture.presenter.setText("Closed off EDT"));
    assertThrows(IllegalStateException.class, () -> fixture.presenter.append("Closed off EDT"));
    assertThrows(IllegalStateException.class, fixture.presenter::flush);
    assertThrows(IllegalStateException.class, fixture.presenter::close);
  }

  private static final class Fixture {
    private final JTextArea area;
    private final Events events = new Events();
    private final List<RuntimeException> failures = new ArrayList<>();
    private final AgentText presenter;
    private int changes;

    private Fixture(JTextArea area) {
      this.area = area;
      area.setEditable(false);
      area.getDocument().addDocumentListener(events);
      presenter =
          new AgentText(
              area,
              exception -> {
                assertTrue(SwingUtilities.isEventDispatchThread());
                failures.add(exception);
              },
              () -> {
                assertTrue(SwingUtilities.isEventDispatchThread());
                changes++;
              });
    }
  }

  private static final class Events implements DocumentListener {
    private int insertions;
    private int removals;
    private int insertedCharacters;

    @Override
    public void insertUpdate(DocumentEvent event) {
      assertTrue(SwingUtilities.isEventDispatchThread());
      insertions++;
      insertedCharacters += event.getLength();
    }

    @Override
    public void removeUpdate(DocumentEvent event) {
      assertTrue(SwingUtilities.isEventDispatchThread());
      removals++;
    }

    @Override
    public void changedUpdate(DocumentEvent event) {
      assertTrue(SwingUtilities.isEventDispatchThread());
    }
  }

  private static final class FailingCaretArea extends JTextArea {
    private static final long serialVersionUID = 1L;
    private int remainingFailures;
    private boolean persistentFailure;

    @Override
    public void setCaretPosition(int position) {
      if (persistentFailure || remainingFailures > 0) {
        if (remainingFailures > 0) remainingFailures--;
        throw new NullPointerException("child view");
      }
      super.setCaretPosition(position);
    }
  }

  private static void runEdt(Runnable action) throws Exception {
    SwingUtilities.invokeAndWait(action);
  }

  private static <T> T onEdt(Supplier<T> action) throws Exception {
    var result = new AtomicReference<T>();
    runEdt(() -> result.set(action.get()));
    return result.get();
  }
}
