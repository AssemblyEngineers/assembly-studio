package org.assemblyengine.studio.documents;

import static org.assemblyengine.studio.documents.LocalDocumentWrite.diskText;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.function.BooleanSupplier;
import org.assemblyengine.studio.documents.EditTransaction.DiskWrites;
import org.assemblyengine.studio.documents.WorkspaceEditApplier.OpenBuffers;
import org.assemblyengine.studio.documents.WorkspaceEditApplier.Refused;
import org.assemblyengine.studio.serve.WorkspaceEdit.LocalFile;
import org.jspecify.annotations.Nullable;

/// The files a local proposal left on disk. A refusal with outstanding changes requires Review: a
/// later writer may have prevented the transaction from safely rolling back one of its steps.
public record ReviewDraft(
    Map<Path, String> written, List<Path> deleted, Optional<Refused> refusal) {
  public ReviewDraft {
    written = Map.copyOf(written);
    deleted = List.copyOf(deleted);
    Objects.requireNonNull(refusal);
  }

  public static ReviewDraft refused(Refused refusal) {
    return new ReviewDraft(Map.of(), List.of(), Optional.of(refusal));
  }

  public boolean changed() {
    return !written.isEmpty() || !deleted.isEmpty();
  }

  static ReviewDraft save(
      Path root,
      @Nullable WorldDesigns designs,
      Map<Path, LocalFile> files,
      OpenBuffers open,
      BooleanSupplier active) {
    var steps = new ArrayList<DraftWrite>();
    try {
      for (var entry : files.entrySet()) {
        var step = new DraftWrite(root, designs, entry.getKey(), entry.getValue(), open, active);
        step.check();
        steps.add(step);
      }
    } catch (IOException | RuntimeException failure) {
      return refused(
          new Refused(
              "The files changed before Studio could prepare the proposal. Review them again.",
              failure.toString()));
    }
    if (steps.isEmpty()) return refused(new Refused("The proposal has no changes."));
    var result = EditTransaction.run(steps, true);
    var written = new java.util.LinkedHashMap<Path, String>();
    var deleted = new ArrayList<Path>();
    for (var step : steps) {
      if (!step.applied) continue;
      if (step.change.text() == null) deleted.add(step.path);
      else written.put(step.path, step.change.text());
    }
    return new ReviewDraft(written, deleted, result.refusal());
  }

  private static final class DraftWrite implements EditTransaction.Write {
    private final Path root;
    private final Path path;
    private final LocalFile change;
    private final OpenBuffers open;
    private final BooleanSupplier active;
    private final LocalDocumentWrite target;
    private boolean applied;

    DraftWrite(
        Path root,
        @Nullable WorldDesigns designs,
        Path path,
        LocalFile change,
        OpenBuffers open,
        BooleanSupplier active) {
      this.root = root;
      this.path = path;
      this.change = change;
      this.open = open;
      this.active = active;
      this.target = new LocalDocumentWrite(root, path, designs);
    }

    @Override
    public String name() {
      return path.toString();
    }

    @Override
    public @Nullable WorldDesigns dataScope() {
      return target.dataScope();
    }

    @Override
    public void collectLocal(Map<Path, LocalFile> files) {
      files.put(path, change);
    }

    void check() throws IOException {
      target.checkChange(change.diskText(), change.text());
      if (!Objects.equals(change.expectedText(), change.diskText())
          || !Objects.equals(diskText(root.resolve(path)), change.diskText()))
        throw new IOException("The saved file changed: " + path);
      checkBuffer();
    }

    private void checkBuffer() throws IOException {
      var live = open.find(path);
      if (live.isEmpty() && change.version() == null) return;
      if (live.isEmpty()
          || change.version() == null
          || !live.get().version().equals(OptionalLong.of(change.version()))
          || !Objects.equals(live.get().text(), change.expectedText()))
        throw new IOException("The open document changed: " + path);
    }

    @Override
    public void apply(DiskWrites diskWrites) throws IOException {
      if (!active.getAsBoolean())
        throw new IOException("The extension or its engine connection closed.");
      checkBuffer();
      target.write(change.diskText(), change.text(), diskWrites);
      applied = true;
    }

    @Override
    public void revert(DiskWrites diskWrites) throws IOException {
      target.write(change.text(), change.diskText(), diskWrites);
      applied = false;
      target.removeMade(diskWrites);
    }
  }
}
