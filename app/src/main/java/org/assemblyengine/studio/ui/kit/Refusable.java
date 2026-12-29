package org.assemblyengine.studio.ui.kit;

import org.jspecify.annotations.Nullable;

/// A field that can show why its value is refused. It fires `kit.invalidMessage` when that changes.
public interface Refusable {
  /// The message the field shows, or null while it shows none.
  @Nullable String invalidMessage();
}
