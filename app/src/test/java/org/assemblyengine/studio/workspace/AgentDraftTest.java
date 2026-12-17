package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.proposal.Annotation;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// What the draft holds and when it says that what it holds is out of date.
class AgentDraftTest {
  @TempDir Path site;
  private final List<Annotation> notes = new ArrayList<>();
  private AgentDraft draft;
  private int changes;

  @BeforeEach
  void draft() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.LIGHT);
      draft =
          new AgentDraft(site, () -> List.copyOf(notes), () -> "Site details\n{}", () -> changes++);
    });
  }

  private static Annotation note(String id, String words, String file) {
    return new Annotation(
        id,
        Optional.empty(),
        Optional.empty(),
        Optional.of(new Annotation.Position(4, 5, 5)),
        Optional.empty(),
        Annotation.Status.OPEN,
        Optional.empty(),
        Optional.ofNullable(file),
        Optional.empty(),
        Optional.empty(),
        words);
  }

  @Test
  void anotherSelectionNeverReplacesWhatIsAttached() throws Exception {
    var first = note("a", "Headroom", null);
    var second = note("b", "Pillar base", null);
    notes.addAll(List.of(first, second));
    SwingUtilities.invokeAndWait(() -> {
      draft.attach(first);
      draft.attach(second);
      assertEquals(
          List.of("4 5 5: Headroom", "4 5 5: Pillar base"),
          draft.outgoing().stream().map(AgentTurnLifecycle.Attachment::text).toList());
      draft.attach(first);
      assertEquals(2, draft.outgoing().size(), "a note already attached is not attached twice");
    });
  }

  @Test
  void aChangedNoteIsSaidAndBlocksSendUntilRefreshedOrRemoved() throws Exception {
    var original = note("a", "Headroom", null);
    notes.add(original);
    SwingUtilities.invokeAndWait(() -> {
      draft.attach(original);
      assertNull(draft.stale());
      notes.set(0, note("a", "Headroom is fine now", null));
      assertEquals(AgentDraft.Freshness.NOTE_CHANGED, draft.freshness("a"));
      assertEquals(AgentDraft.STALE_REASON, draft.stale());
      draft.refresh();
      assertEquals(
          "This note changed after you attached it.",
          ((javax.swing.text.JTextComponent) find(draft.view(), "agentAttachmentProblem"))
              .getText());
      assertEquals(
          "4 5 5: Headroom",
          draft.outgoing().getFirst().text(),
          "what is sent stays what was attached until it is refreshed");
      draft.refresh("a");
      assertNull(draft.stale());
      assertEquals("4 5 5: Headroom is fine now", draft.outgoing().getFirst().text());
    });
  }

  @Test
  void aChangedFileIsSaidAndADeletedNoteCanOnlyBeRemoved() throws Exception {
    var file = site.resolve("pavilion.ae");
    Files.writeString(file, "cells platform {}\n");
    var held = note("a", "Headroom", "pavilion.ae");
    notes.add(held);
    SwingUtilities.invokeAndWait(() -> draft.attach(held));
    Files.writeString(file, "cells platform { block = \"x\" }\n");
    Files.setLastModifiedTime(file, FileTime.fromMillis(System.currentTimeMillis() + 5_000));
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(AgentDraft.Freshness.FILE_CHANGED, draft.freshness("a"));
      draft.refresh("a");
      assertNull(draft.stale());
      notes.clear();
      assertEquals(AgentDraft.Freshness.NOTE_REMOVED, draft.freshness("a"));
      assertEquals(AgentDraft.STALE_REASON, draft.stale());
      draft.refresh("a");
      assertEquals(
          AgentDraft.Freshness.NOTE_REMOVED, draft.freshness("a"), "nothing to refresh to");
      draft.remove("a");
      assertFalse(draft.hasAttachments());
      assertNull(draft.stale());
    });
  }

  @Test
  void whatIsSentWithAMessageLeavesTheDraftButTextTypedAfterStays() throws Exception {
    var held = note("a", "Headroom", null);
    notes.add(held);
    SwingUtilities.invokeAndWait(() -> {
      draft.attach(held);
      draft.setText("First message");
      var sent = draft.outgoing();
      draft.setText("First message, and more typed after");
      draft.sent(sent);
      assertFalse(draft.hasAttachments());
      assertEquals("First message, and more typed after", draft.text());
    });
  }

  private static java.awt.Component find(java.awt.Container root, String name) {
    for (var child : root.getComponents()) {
      if (name.equals(child.getName())) return child;
      if (child instanceof java.awt.Container nested) {
        var found = find(nested, name);
        if (found != null) return found;
      }
    }
    return null;
  }

  @Test
  void aNoteChangeIsSaidAsSoonAsTheNotesReportIt() throws Exception {
    var original = note("a", "Headroom", null);
    notes.add(original);
    var listeners = new ArrayList<Runnable>();
    SwingUtilities.invokeAndWait(() -> {
      draft.watchNotes(listener -> {
        listeners.add(listener);
        return () -> listeners.remove(listener);
      });
      draft.attach(original);
      int before = changes;
      notes.set(0, note("a", "Headroom is fine now", null));
      listeners.forEach(Runnable::run);
      assertEquals(before + 1, changes);
      assertEquals(AgentDraft.STALE_REASON, draft.stale());
      draft.close();
      assertEquals(List.of(), listeners);
    });
  }
}
