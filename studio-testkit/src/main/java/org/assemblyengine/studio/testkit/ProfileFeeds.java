package org.assemblyengine.studio.testkit;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.assemblyengine.studio.api.ProfileSource;
import org.assemblyengine.studio.api.Workspace;
import org.jspecify.annotations.Nullable;

/// A context's profile sources, read when Studio would read them and followed to the selection as
/// Studio's chart follows it.
///
/// A source is read once when Studio mounts it and again only after it signals a change, so that a
/// module that changes what it draws without saying so shows the old drawing here too. A failed
/// read is kept and thrown to whoever asks for the source, never to the call that happened to
/// trigger the read.
final class ProfileFeeds {
  private final Map<String, Feed> feeds = new LinkedHashMap<>();
  private final Consumer<String> colorToken;
  // The element whose sources the chart shows.
  private @Nullable String followed;

  /// @param colorToken refuses a name that is no color token
  ProfileFeeds(Consumer<String> colorToken) {
    this.colorToken = colorToken;
  }

  /// A source that [#add] has yet to take, so that it can be told to signal while subscribing.
  Feed feed(ProfileSource source) {
    return new Feed(source);
  }

  void add(String id, Feed feed) {
    feeds.put(id, feed);
  }

  void remove(String id) {
    feeds.remove(id);
  }

  boolean has(String id) {
    return feeds.containsKey(id);
  }

  List<String> ids() {
    return List.copyOf(feeds.keySet());
  }

  Feed get(String id) {
    var feed = feeds.get(id);
    if (feed == null) throw new IllegalArgumentException("No contributed profile: " + id);
    return feed;
  }

  /// Reads the sources that have signalled and follows the selection. Call on the EDT.
  void read(Workspace.Selected selected) {
    for (var feed : List.copyOf(feeds.values())) feed.refresh();
    follow(selected);
  }

  // Follows the last selected element that a source names. Selecting nothing, or elements no
  // source names, leaves the chart as it was.
  private void follow(Workspace.Selected selected) {
    if (selected == null) return;
    var elements = selected.elements();
    for (int i = elements.size() - 1; i >= 0; i--) {
      var element = elements.get(i).id();
      if (feeds.values().stream().anyMatch(feed -> feed.names(element))) {
        followed = element;
        return;
      }
    }
  }

  /// The ids and snapshots on the chart, in registration order. Call after [#read].
  Map<String, ProfileSnapshot> shown() {
    var shown = new LinkedHashMap<String, ProfileSnapshot>();
    for (var id : new ArrayList<>(feeds.keySet())) {
      var snapshot = get(id).snapshot();
      boolean followedHere = snapshot.element().map(name -> name.equals(followed)).orElse(true);
      if (followedHere && snapshot.draws()) shown.put(id, snapshot);
    }
    return shown;
  }

  final class Feed {
    private final ProfileSource source;
    // Set until the first read, and by the source from any thread after that.
    private final AtomicBoolean signalled = new AtomicBoolean(true);
    private @Nullable ProfileSnapshot snapshot;
    private @Nullable Throwable failure;

    private Feed(ProfileSource source) {
      this.source = source;
    }

    void signal() {
      signalled.set(true);
    }

    void pick(ProfileSource.Pick pick) {
      source.picked(pick);
    }

    private void refresh() {
      if (!signalled.getAndSet(false)) return;
      try {
        snapshot = take();
        failure = null;
      } catch (RuntimeException | Error thrown) {
        snapshot = null;
        failure = thrown;
      }
    }

    // In the order Studio reads them.
    private ProfileSnapshot take() {
      boolean sideOn = source.sideOn();
      var taken =
          new ProfileSnapshot(
              source.lines(),
              source.bands(),
              source.markers(),
              source.element(),
              source.selectedAt(),
              sideOn);
      DrawingRules.profile(taken, colorToken);
      return taken;
    }

    ProfileSnapshot snapshot() {
      if (failure instanceof RuntimeException thrown) throw thrown;
      if (failure instanceof Error thrown) throw thrown;
      // A read sets the snapshot or the failure, and every caller reads first.
      return Objects.requireNonNull(snapshot);
    }

    private boolean names(String element) {
      return snapshot != null && snapshot.element().filter(element::equals).isPresent();
    }
  }
}
