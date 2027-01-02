package org.assemblyengine.studio.serve;

import java.util.regex.Pattern;

/// The form of a `RESOURCE_ID`, as the engine reads one.
public final class ResourceIds {
  /// The rest of a sentence that starts with the setting's label.
  public static final String RULE = "must be a resource id, such as minecraft:stone";

  private static final Pattern FORM = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");
  private static final int LONGEST = 256;

  private ResourceIds() {}

  public static boolean valid(String text) {
    return text.length() <= LONGEST && FORM.matcher(text).matches();
  }
}
