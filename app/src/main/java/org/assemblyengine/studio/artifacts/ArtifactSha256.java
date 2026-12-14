package org.assemblyengine.studio.artifacts;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.regex.Pattern;

/// SHA-256 fingerprints cover the original artifact bytes.
final class ArtifactSha256 {
  private static final Pattern FINGERPRINT = Pattern.compile("sha256:[0-9a-f]{64}");

  static boolean isFingerprint(String value) {
    return FINGERPRINT.matcher(value).matches();
  }

  static MessageDigest newDigest() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException e) {
      throw new AssertionError(e);
    }
  }

  static String hexDigest(byte[] bytes) {
    return HexFormat.of().formatHex(newDigest().digest(bytes));
  }

  static String fingerprint(byte[] bytes) {
    return "sha256:" + hexDigest(bytes);
  }

  /// Finalizes a streaming digest created by this class.
  static String finishFingerprint(MessageDigest digest) {
    return "sha256:" + HexFormat.of().formatHex(digest.digest());
  }

  private ArtifactSha256() {}
}
