package org.assemblyengine.studio.workspace;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.LongConsumer;
import java.util.function.Supplier;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.demo.DemoSite;

/// Owns the watcher and the explicit Refresh site files command for one open site. Watcher batches
/// also invalidate reviews. A manual scan publishes the listing first so editor and engine
/// notifications see the same files.
final class SiteFileMonitor implements AutoCloseable {
  private final DemoSite site;
  private final LatestRead scan = new LatestRead();
  private Supplier<DemoSite.Listing> discovery;
  private Runnable finished = () -> {};
  private ArtifactWatcher watcher;
  private boolean stopped;
  private boolean closed;

  SiteFileMonitor(DemoSite site) {
    this.site = site;
    discovery = site::discoverEditorFiles;
  }

  void watch(
      LongConsumer designChanged,
      Consumer<List<Path>> inputsChanged,
      Consumer<List<Path>> pathsChanged,
      Consumer<Exception> failed) {
    if (stopped || site.isDemo()) return;
    Thread.ofVirtual()
        .name("open-artifact-watcher")
        .start(() -> {
          try {
            var opened = new ArtifactWatcher(site.root(), failure -> watchFailed(failure, failed));
            SwingUtilities.invokeLater(() -> {
              // Opening a native watcher can finish after the window has closed.
              if (stopped) {
                opened.close();
                return;
              }
              watcher = opened;
              watcher.onDesignChange(designChanged);
              watcher.onFilesObserved(inputsChanged);
              watcher.onChange(pathsChanged);
            });
          } catch (IOException failure) {
            SwingUtilities.invokeLater(() -> watchFailed(failure, failed));
          }
        });
  }

  private void watchFailed(Exception failure, Consumer<Exception> failed) {
    if (stopped) return;
    stopWatching();
    failed.accept(failure);
  }

  void stopWatching() {
    stopped = true;
    if (watcher != null) watcher.close();
    watcher = null;
  }

  void commandFinished(Runnable refreshWithoutWatcher) {
    if (closed) return;
    if (watcher == null) refreshWithoutWatcher.run();
    else watcher.refresh();
  }

  /// Capture the same discovery operation for automatic scans without sharing their lifetime.
  Supplier<DemoSite.Listing> discovery() {
    return discovery;
  }

  boolean refreshing() {
    return scan.pending();
  }

  void refresh(Runnable updated, Consumer<Throwable> failed, Runnable stopProgress) {
    if (closed) return;
    var onFinish = finished;
    scan.start(
        discovery::get,
        listing -> {
          stopProgress.run();
          try {
            site.publishDesignFiles(listing);
            updated.run();
          } finally {
            onFinish.run();
          }
        },
        failure -> {
          stopProgress.run();
          try {
            failed.accept(failure);
          } finally {
            onFinish.run();
          }
        });
  }

  void cancel(Runnable stopProgress) {
    if (!scan.pending()) return;
    scan.cancel();

    stopProgress.run();
    finished.run();
  }

  void discoverWith(Supplier<List<Path>> files, Runnable finished) {
    discovery = () -> site.discoverDesignFiles(files);
    this.finished = finished;
  }

  @Override
  public void close() {
    closed = true;
    stopWatching();
    scan.close();
  }
}
