package org.assemblyengine.studio.artifacts;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/// The state properties a block list records for one block.
///
/// @param values the values each property allows, in the order the list has them
/// @param defaults the value each property has in the block's default state
public record BlockProperties(Map<String, List<String>> values, Map<String, String> defaults) {
  public BlockProperties {
    values = Collections.unmodifiableMap(new LinkedHashMap<>(values));
    defaults = Map.copyOf(defaults);
  }
}
