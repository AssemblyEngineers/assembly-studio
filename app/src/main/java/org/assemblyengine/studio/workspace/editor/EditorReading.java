package org.assemblyengine.studio.workspace.editor;

import java.nio.file.Path;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/// Follows the builder through a read they have to wait for, so that what they chose meanwhile can
/// run when the file arrives. Used on the event thread.
public final class EditorReading {
  /// `FAILED` is a read that left them where they were. `LEFT` is that they went to another file.
  public enum Arrival {
    READING,
    ARRIVED,
    FAILED,
    LEFT
  }

  private final EditorNavigation navigation;
  private final Supplier<@Nullable Path> arriving;
  private final Supplier<@Nullable Path> front;
  private final @Nullable Path loading;
  private final @Nullable Path file;
  private EditorNavigation.Intent intent;

  EditorReading(
      EditorNavigation navigation,
      Supplier<@Nullable Path> arriving,
      Supplier<@Nullable Path> front) {
    this.navigation = navigation;
    this.arriving = arriving;
    this.front = front;
    loading = arriving.get();
    // With only reads they have left, the builder stays with the file in front.
    file = loading != null ? loading : front.get();
    intent = navigation.intent();
  }

  /// The file being read for the builder when this began, or null when it was none.
  public @Nullable Path loading() {
    return loading;
  }

  /// The file the builder was on or going to, or null when there was none.
  public @Nullable Path file() {
    return file;
  }

  public Arrival arrival() {
    var next = arriving.get();
    if (next != null) {
      if (!next.equals(file)) return Arrival.LEFT;
      // Another place in the same file is the builder staying with it.
      intent = navigation.intent();
      return Arrival.READING;
    }
    if (file != null && !file.equals(front.get()))
      return navigation.current(intent) ? Arrival.FAILED : Arrival.LEFT;
    // No file gives its text while any other is still being read.
    return navigation.opening() ? Arrival.READING : Arrival.ARRIVED;
  }
}
