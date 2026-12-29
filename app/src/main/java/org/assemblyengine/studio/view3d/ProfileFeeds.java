package org.assemblyengine.studio.view3d;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.ProfileSource;
import org.assemblyengine.studio.api.Registration;
import org.jspecify.annotations.Nullable;

/// The sources of the sections the profile chart draws: the demo's, then each extension's in the
/// order it registered.
///
/// The chart follows the selection: it shows the sources of the last selected element that a source
/// names, and every source that names none.
///
/// A feed reads its source when it starts and again, on the event thread, each time the source says
/// it changed; many changes before that read make one. A change that arrives after its feed or the
/// whole set closed is dropped, and a closed feed takes its drawing with it. Registering, closing
/// and reading happen on the event thread; a source may say it changed from any thread.
final class ProfileFeeds {
  private final Runnable linesChanged;
  private final LinkedHashMap<String, Feed> extensions = new LinkedHashMap<>();
  private @Nullable Feed demo;
  // The element selected now, which a source may name only later.
  private @Nullable String selected;
  // The element whose sources the chart shows.
  private @Nullable String followed;
  private volatile boolean closed;

  /// @param linesChanged runs on the event thread after any feed is read or closed, until [#close]
  ProfileFeeds(Runnable linesChanged) {
    this.linesChanged = linesChanged;
  }

  /// Replaces the demo's source, or removes only what the demo drew for null.
  void useDemo(ProfileSource source) {
    requireOpenOnEdt();
    if (demo != null) demo.close();
    if (source != null) {
      demo = new Feed(null, source);
      start(demo);
    }
  }

  /// Adds an extension's source after the demo and earlier ones. Closing the registration on the
  /// event thread removes its drawing and listener.
  Registration add(String id, ProfileSource source) {
    requireOpenOnEdt();
    Objects.requireNonNull(id, "id");
    Objects.requireNonNull(source, "source");
    if (id.isBlank()) throw new IllegalArgumentException("A profile source needs an id.");
    if (extensions.containsKey(id)) {
      throw new IllegalArgumentException("Duplicate profile source id: " + id);
    }
    var feed = new Feed(id, source);
    extensions.put(id, feed);
    start(feed);
    return feed;
  }

  /// Whether anything supplies a profile, even if its current snapshot is empty.
  boolean hasSources() {
    return demo != null || !extensions.isEmpty();
  }

  /// Whether any extension supplies a profile, even if its current snapshot is empty.
  boolean hasExtensions() {
    return !extensions.isEmpty();
  }

  /// Whether an extension's source has changed since it started and now has something to draw. A
  /// snapshot an extension had at registration does not count, so startup adds no profile tab.
  boolean hasPublishedExtensionContent() {
    for (var feed : extensions.values()) if (feed.published && feed.data.draws()) return true;
    return false;
  }

  /// Follows the selection to its element's sources. A selection that no source names, or none at
  /// all, leaves the chart as it was.
  void select(@Nullable String element) {
    requireEdt();
    selected = element;
    if (!closed && follow()) linesChanged.run();
  }

  private boolean follow() {
    if (selected == null || selected.equals(followed)) return false;
    if (all().noneMatch(data -> data.element().filter(selected::equals).isPresent())) return false;
    followed = selected;
    return true;
  }

  private void changed() {
    follow();
    linesChanged.run();
  }

  private Stream<ProfileData> all() {
    return Stream.concat(Stream.ofNullable(demo), extensions.values().stream())
        .map(feed -> feed.data);
  }

  /// What the chart shows of what each feed last read, the demo's first.
  List<ProfileData> data() {
    return all()
        .filter(data -> data.element().map(element -> element.equals(followed)).orElse(true))
        .toList();
  }

  /// Whether sources have something to draw and none of it shows until one of their elements is
  /// selected.
  boolean awaitsSelection() {
    return data().stream().noneMatch(ProfileData::draws) && all().anyMatch(ProfileData::draws);
  }

  /// Closes every feed without announcing what they take away.
  void close() {
    closed = true;
    if (demo != null) demo.close();
    for (var feed : List.copyOf(extensions.values())) feed.close();
  }

  private void requireOpenOnEdt() {
    requireEdt();
    if (closed) throw new IllegalStateException("The 3D view is closed.");
  }

  private static void requireEdt() {
    if (!SwingUtilities.isEventDispatchThread()) {
      throw new IllegalStateException("Profile sources belong to the event thread.");
    }
  }

  private static void start(Feed feed) {
    try {
      feed.start();
    } catch (RuntimeException | Error failure) {
      try {
        feed.close();
      } catch (RuntimeException | Error cleanup) {
        if (cleanup != failure) failure.addSuppressed(cleanup);
      }
      throw failure;
    }
  }

  private final class Feed implements Registration {
    // Null for the demo's feed.
    private final @Nullable String id;
    private final ProfileSource source;
    private final AtomicBoolean pending = new AtomicBoolean();
    private ProfileData data = ProfileData.NONE;
    private boolean published;
    private @Nullable Registration listener;
    private volatile boolean active = true;

    Feed(@Nullable String id, ProfileSource source) {
      this.id = id;
      this.source = source;
    }

    void start() {
      var subscribed = Objects.requireNonNull(source.listen(this::changed), "profile listener");
      if (!active) {
        subscribed.close();
        return;
      }
      listener = subscribed;
      read();
    }

    private void changed() {
      if (!active || closed || !pending.compareAndSet(false, true)) return;
      SwingUtilities.invokeLater(() -> {
        pending.set(false);
        if (active && !closed) {
          published = true;
          read();
        }
      });
    }

    private void read() {
      var sideOn = source.sideOn();
      var next =
          new ProfileData(
              ProfileView.Series.group(List.copyOf(source.lines()), sideOn),
              List.copyOf(source.bands()),
              List.copyOf(source.markers()),
              sideOn,
              source.element(),
              source.selectedAt(),
              this::live,
              this::picked);
      if (!active) return;
      data = next;
      ProfileFeeds.this.changed();
    }

    private boolean live() {
      return active && !closed;
    }

    /// A pick can arrive after the source went, from a list opened while it was there.
    private void picked(ProfileSource.Pick pick) {
      if (live()) source.picked(pick);
    }

    @Override
    public void close() {
      requireEdt();
      if (!active) return;
      active = false;
      if (id == null) demo = null;
      else extensions.remove(id);
      data = ProfileData.NONE;
      try {
        if (listener != null) listener.close();
      } finally {
        listener = null;
        if (!closed) ProfileFeeds.this.changed();
      }
    }
  }
}
