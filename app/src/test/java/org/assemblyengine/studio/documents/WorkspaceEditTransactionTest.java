package org.assemblyengine.studio.documents;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicInteger;
import org.assemblyengine.studio.contracts.DiskOrder;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WorkspaceEditTransactionTest {
  @TempDir Path root;

  @Test
  void interleavedChangesKeepTheFirstPositionAndActualPathOfEachFile() throws IOException {
    var nested = Path.of("rows", "grade.ae");
    var literal = Path.of("rows\\grade.ae");
    assumeTrue(literal.getNameCount() == 1, "Backslash must be a filename character");
    Files.createDirectory(root.resolve(nested.getParent()));
    Files.writeString(root.resolve(nested), "flat\n");
    var applier = new WorkspaceEditApplier(root, file -> Optional.empty());
    var edit =
        new WorkspaceEdit(
            List.of(
                textEdit(nested, null, 4, "floor"),
                new WorkspaceEdit.LocalFile(uri(literal), null, null, null, "literal\n"),
                textEdit(nested, null, 5, "level")));

    var applied = assertInstanceOf(WorkspaceEditApplier.Applied.class, applier.apply(edit));
    assertEquals(List.of(nested, literal), applied.files());
    assertEquals("level\n", Files.readString(root.resolve(nested)));
    assertEquals("literal\n", Files.readString(root.resolve(literal)));

    assertEquals(Optional.empty(), applied.undo());
    assertEquals("flat\n", Files.readString(root.resolve(nested)));
    assertTrue(Files.notExists(root.resolve(literal)));

    Files.writeString(root.resolve(literal), "created elsewhere\n");
    assertTrue(applied.redoBlocker().isPresent());
    assertTrue(applied.redo().isPresent());
    assertEquals("flat\n", Files.readString(root.resolve(nested)));
    assertEquals("created elsewhere\n", Files.readString(root.resolve(literal)));

    Files.delete(root.resolve(literal));
    assertEquals(Optional.empty(), applied.redo());
    assertEquals("level\n", Files.readString(root.resolve(nested)));
    assertEquals("literal\n", Files.readString(root.resolve(literal)));
  }

  @Test
  void aNewFileIsForcedBeforeItIsNamedAndItsFolderAfter() throws Exception {
    var created = Path.of("rows", "new.ae");
    Files.createDirectory(root.resolve("rows"));
    var applier = new WorkspaceEditApplier(root, file -> Optional.empty());
    var edit =
        new WorkspaceEdit(
            List.of(new WorkspaceEdit.LocalFile(uri(created), null, null, null, "made\n")));

    var order = DiskOrder.record(() -> applier.apply(edit));

    assertEquals(List.of("forced made\n", "moved", "synced"), order.of(root.resolve(created)));
  }

  @Test
  void aVersionThatChangesAfterPlanningRefusesTheWriteAndRestoresEarlierFiles() throws IOException {
    var first = Path.of("closed.ae");
    var second = Path.of("open.ae");
    Files.writeString(root.resolve(first), "first\n");
    Files.writeString(root.resolve(second), "second\n");
    var buffer = new OpenDocument();
    var lookups = new AtomicInteger();
    var applier =
        new WorkspaceEditApplier(
            root,
            file -> {
              if (!file.equals(second)) return Optional.empty();
              // The language service advanced the version before the write, with identical text.
              if (lookups.incrementAndGet() == 2) buffer.version++;
              return Optional.of(buffer);
            });
    var edit =
        new WorkspaceEdit(
            List.of(textEdit(first, null, 5, "FIRST"), textEdit(second, 1L, 6, "SECOND")));

    var refusal = assertInstanceOf(WorkspaceEditApplier.Refused.class, applier.apply(edit));
    assertTrue(refusal.message().contains("Studio restored the files it had changed."));
    assertTrue(refusal.details().contains("the open document version changed"));
    assertEquals("first\n", Files.readString(root.resolve(first)));
    assertEquals("second\n", buffer.text());
  }

  private WorkspaceEdit.FileEdit textEdit(Path file, Long version, int end, String replacement) {
    var range =
        new WorkspaceEdit.Range(
            new WorkspaceEdit.Position(0, 0), new WorkspaceEdit.Position(0, end));
    return new WorkspaceEdit.FileEdit(
        uri(file), version, List.of(new WorkspaceEdit.TextEdit(range, replacement)));
  }

  private String uri(Path file) {
    return root.resolve(file).toUri().toString();
  }

  private static final class OpenDocument implements WorkspaceEditApplier.OpenBuffer {
    private String text = "second\n";
    private long version = 1;

    @Override
    public String text() {
      return text;
    }

    @Override
    public OptionalLong version() {
      return OptionalLong.of(version);
    }

    @Override
    public boolean editable() {
      return true;
    }

    @Override
    public boolean replace(String expected, String replacement) {
      if (!text.equals(expected)) return false;
      text = replacement;
      return true;
    }
  }
}
