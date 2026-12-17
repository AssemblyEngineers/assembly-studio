package org.assemblyengine.studio.contracts;

import java.io.IOException;
import java.nio.file.CopyOption;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/// Records the durable steps a replacement takes while doing them on the real filesystem.
public final class DiskOrder implements DurableFiles.Steps {
  /// One step: `forced` the contents of a file, `moved` a temporary to `to`, or `synced` a folder.
  public record Step(String kind, Path path, Path to, String contents) {}

  private final List<Step> steps = new ArrayList<>();
  private final IOException fileFailure;
  private final IOException folderFailure;

  private DiskOrder(IOException fileFailure, IOException folderFailure) {
    this.fileFailure = fileFailure;
    this.folderFailure = folderFailure;
  }

  /// Runs `action` with every durable step recorded.
  public static DiskOrder record(Action action) throws Exception {
    return record(null, null, action);
  }

  /// Runs `action` on a filesystem where forcing any file's contents fails with `failure`.
  public static DiskOrder failingFiles(IOException failure, Action action) throws Exception {
    return record(failure, null, action);
  }

  /// Runs `action` on a filesystem where forcing any folder fails with `failure`.
  public static DiskOrder failingFolders(IOException failure, Action action) throws Exception {
    return record(null, failure, action);
  }

  private static DiskOrder record(IOException fileFailure, IOException folderFailure, Action action)
      throws Exception {
    var order = new DiskOrder(fileFailure, folderFailure);
    ScopedValue.where(DurableFiles.STEPS, order)
        .call(() -> {
          action.run();
          return null;
        });
    return order;
  }

  @FunctionalInterface
  public interface Action {
    void run() throws Exception;
  }

  public synchronized List<Step> steps() {
    return List.copyOf(steps);
  }

  /// The steps of the last replacement of `target`, in order: `forced <contents>` for its
  /// temporary, `moved` for the rename and `synced` for the target's folder after it.
  public synchronized List<String> of(Path target) throws IOException {
    var file = real(target);
    int rename = -1;
    for (int i = 0; i < steps.size(); i++) {
      var step = steps.get(i);
      if (step.kind.equals("moved") && step.to.equals(file)) rename = i;
    }
    if (rename < 0) return List.of();
    var temporary = steps.get(rename).path;
    var out = new ArrayList<String>();
    for (int i = 0; i < steps.size(); i++) {
      var step = steps.get(i);
      if (i == rename) out.add("moved");
      else if (step.kind.equals("forced") && step.path.equals(temporary))
        out.add("forced " + step.contents);
    }
    for (int i = rename + 1; i < steps.size(); i++) {
      var step = steps.get(i);
      if (step.kind.equals("synced") && step.path.equals(file.getParent())) {
        out.add("synced");
        break;
      }
    }
    return out;
  }

  /// The same file however it is named, since a site may be opened through a link such as the one
  /// macOS puts in front of its temporary folder.
  private static Path real(Path file) throws IOException {
    return file.toAbsolutePath().getParent().toRealPath().resolve(file.getFileName());
  }

  @Override
  public synchronized void forceFile(Path file) throws IOException {
    if (fileFailure != null) throw fileFailure;
    steps.add(new Step("forced", real(file), null, Files.readString(file)));
    DurableFiles.SYSTEM.forceFile(file);
  }

  @Override
  public synchronized void move(Path temporary, Path target, CopyOption... options)
      throws IOException {
    var step = new Step("moved", real(temporary), real(target), null);
    DurableFiles.SYSTEM.move(temporary, target, options);
    steps.add(step);
  }

  @Override
  public synchronized void forceFolder(Path folder) throws IOException {
    if (folderFailure != null) throw folderFailure;
    steps.add(new Step("synced", folder.toRealPath(), null, null));
    DurableFiles.SYSTEM.forceFolder(folder);
  }
}
