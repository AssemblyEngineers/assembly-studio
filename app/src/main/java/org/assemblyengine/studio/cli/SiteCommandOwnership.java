package org.assemblyengine.studio.cli;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/** Coordinates command ownership for one Studio session. */
public final class SiteCommandOwnership {
  @FunctionalInterface
  public interface Resolver {
    Path resolve(Path path) throws IOException;
  }

  private final Resolver resolver;
  private final Map<Path, Lease> leases = new HashMap<>();
  private final java.util.List<Runnable> listeners = new java.util.ArrayList<>();
  private int pending;
  private boolean quitting;

  public SiteCommandOwnership() {
    this(Path::toRealPath);
  }

  public SiteCommandOwnership(Resolver resolver) {
    this.resolver = Objects.requireNonNull(resolver);
  }

  public synchronized void begin() {
    if (quitting) throw new IllegalStateException("Studio is preparing to quit.");
    pending++;
  }

  public synchronized void end() {
    if (pending <= 0) throw new IllegalStateException("No pending command.");
    pending--;
  }

  public Path resolve(Path path) throws IOException {
    Path resolved = Objects.requireNonNull(resolver.resolve(path));
    if (!resolved.isAbsolute() || !resolved.equals(resolved.normalize()))
      throw new IOException("Invalid resolved site location.");
    return resolved;
  }

  public Lease acquire(Path path) {
    Lease lease;
    synchronized (this) {
      if (quitting || leases.containsKey(path)) return null;
      lease = new Lease(path);
      leases.put(path, lease);
    }
    notifyListeners();
    return lease;
  }

  /** Checks that a retained reservation still owns this canonical site. */
  public synchronized boolean owns(Lease lease, Path canonical) {
    return lease != null && leases.get(canonical) == lease;
  }

  /** Transfers one live lease to a command exactly once. */
  public synchronized Claim claim(Lease lease, Path canonical) {
    if (!owns(lease, canonical) || lease.claimed)
      throw new IllegalArgumentException("The reservation is unavailable or already transferred.");
    lease.claimed = true;
    return new Claim(lease);
  }

  public final class Claim {
    private final Lease lease;
    private boolean finished;

    private Claim(Lease lease) {
      this.lease = lease;
    }

    /** Releases only after both process observation and editor reconciliation are complete. */
    public void release() {
      boolean removed;
      synchronized (SiteCommandOwnership.this) {
        if (finished) return;
        finished = true;
        removed = leases.remove(lease.path, lease);
      }
      if (removed) notifyListeners();
    }

    /** Returns an unlaunched transfer to its reservation when submission fails. */
    public void restore() {
      boolean removed = false;
      synchronized (SiteCommandOwnership.this) {
        if (finished) return;
        finished = true;
        lease.claimed = false;
        if (lease.releaseRequested) removed = leases.remove(lease.path, lease);
      }
      if (removed) notifyListeners();
    }
  }

  public synchronized void subscribe(Runnable listener) {
    listeners.add(Objects.requireNonNull(listener));
  }

  public synchronized void unsubscribe(Runnable listener) {
    listeners.remove(listener);
  }

  private void notifyListeners() {
    java.util.List<Runnable> callbacks;
    synchronized (this) {
      callbacks = java.util.List.copyOf(listeners);
    }
    for (var callback : callbacks) {
      try {
        callback.run();
      } catch (RuntimeException ignored) {
        // An observer cannot prevent ownership changes.
      }
    }
  }

  public synchronized boolean blocked(Path path) {
    return leases.containsKey(path.toAbsolutePath().normalize());
  }

  public synchronized boolean prepareQuit() {
    if (quitting || pending != 0 || !leases.isEmpty()) return false;
    quitting = true;
    return true;
  }

  public synchronized void resumeAfterQuit() {
    quitting = false;
  }

  public final class Lease {
    private final Path path;
    private boolean claimed;
    private boolean releaseRequested;

    private Lease(Path path) {
      this.path = path;
    }

    public void release() {
      boolean removed;
      synchronized (SiteCommandOwnership.this) {
        releaseRequested = true;
        removed = !claimed && leases.remove(path, this);
      }
      if (removed) notifyListeners();
    }
  }
}
