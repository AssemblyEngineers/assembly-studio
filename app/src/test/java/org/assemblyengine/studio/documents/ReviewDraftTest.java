package org.assemblyengine.studio.documents;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicInteger;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ReviewDraftTest {
  @TempDir Path site;

  @Test
  void rollbackLeavesAnotherWritersBytesAndReversesTheOtherFiles() throws Exception {
    var first = Files.writeString(site.resolve("first.ae"), "before");
    var second = site.resolve("new/second.ae");
    var third = Files.writeString(site.resolve("third.ae"), "before");
    var edit =
        new WorkspaceEdit(
            List.of(
                replace(first, "before", "proposal"),
                replace(second, null, "created"),
                replace(third, "before", null)));
    var applier = new WorkspaceEditApplier(site, path -> Optional.empty());
    var step = new AtomicInteger();

    var result =
        applier.saveDraft(
            edit,
            () -> {
              if (step.incrementAndGet() == 3) {
                try {
                  assertEquals("proposal", Files.readString(first));
                  assertEquals("created", Files.readString(second));
                  Files.writeString(first, "other writer");
                  Files.writeString(third, "changed during the proposal");
                } catch (IOException failed) {
                  throw new UncheckedIOException(failed);
                }
              }
              return true;
            });

    assertTrue(result.refusal().orElseThrow().message().contains("first.ae"));
    assertEquals(java.util.Map.of(Path.of("first.ae"), "proposal"), result.written());
    assertEquals("other writer", Files.readString(first));
    assertFalse(Files.exists(second.getParent()));
    assertEquals("changed during the proposal", Files.readString(third));
  }

  @Test
  void theExtensionClosingPartwayReversesTheCompletedWrites() throws Exception {
    var first = Files.writeString(site.resolve("first.ae"), "before");
    var second = site.resolve("second.ae");
    var step = new AtomicInteger();
    var edit =
        new WorkspaceEdit(
            List.of(replace(first, "before", null), replace(second, null, "created")));

    var result =
        new WorkspaceEditApplier(site, path -> Optional.empty())
            .saveDraft(edit, () -> step.incrementAndGet() == 1);

    assertTrue(result.refusal().isPresent());
    assertFalse(result.changed());
    assertEquals("before", Files.readString(first));
    assertFalse(Files.exists(second));
  }

  @Test
  void aSavedDraftVerifiesOpenBuffersButPublishesOnlyThroughTheEditor() throws Exception {
    var first = Files.writeString(site.resolve("first.ae"), "before");
    var version = new AtomicInteger(1);
    var applier = new WorkspaceEditApplier(site, path -> Optional.of(new ReadOnlyBuffer(version)));
    var edit =
        new WorkspaceEdit(
            List.of(
                new WorkspaceEdit.LocalFile(
                    first.toUri().toString(), 1L, "before", "before", "after")));

    var refused =
        applier.saveDraft(
            edit,
            () -> {
              version.incrementAndGet();
              return true;
            });
    assertTrue(refused.refusal().isPresent());
    assertEquals("before", Files.readString(first));

    version.set(1);
    var saved = applier.saveDraft(edit, () -> true);
    assertTrue(saved.refusal().isEmpty());
    assertEquals(java.util.Map.of(Path.of("first.ae"), "after"), saved.written());
    assertEquals("after", Files.readString(first));
  }

  private static WorkspaceEdit.LocalFile replace(Path file, String before, String after) {
    return new WorkspaceEdit.LocalFile(file.toUri().toString(), null, before, before, after);
  }

  private record ReadOnlyBuffer(AtomicInteger revision) implements WorkspaceEditApplier.OpenBuffer {
    @Override
    public String text() {
      return "before";
    }

    @Override
    public OptionalLong version() {
      return OptionalLong.of(revision.get());
    }

    @Override
    public boolean editable() {
      return false;
    }

    @Override
    public boolean replace(String expected, String text) {
      throw new AssertionError("The worker cannot publish into an editor tab");
    }
  }
}
