package org.assemblyengine.studio.contracts;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Objects;
import java.util.regex.Pattern;

/// A server's key, the bearer secret in its `servers.json` entry.
///
/// Nothing that prints, logs or displays a value of this type shows the text: [#toString] says only
/// that a key is there. The text comes out through [#reveal], which the code that writes the file
/// and the field a person types the key into are the only callers of.
public final class ServerKey {
  private static final Pattern SHAPE = Pattern.compile("[A-Za-z0-9._~+/-]+=*");

  private final String text;

  /// Wraps the key's text, which is not checked here; see [#valid].
  public ServerKey(String text) {
    this.text = Objects.requireNonNull(text);
  }

  /// Whether a text has the shape `servers.schema.json` gives a key.
  public static boolean valid(String text) {
    return text != null && SHAPE.matcher(text).matches();
  }

  /// The key's text.
  public String reveal() {
    return text;
  }

  @Override
  public boolean equals(Object other) {
    return other instanceof ServerKey key
        && MessageDigest.isEqual(
            text.getBytes(StandardCharsets.UTF_8), key.text.getBytes(StandardCharsets.UTF_8));
  }

  @Override
  public int hashCode() {
    return text.hashCode();
  }

  @Override
  public String toString() {
    return "ServerKey[hidden]";
  }
}
