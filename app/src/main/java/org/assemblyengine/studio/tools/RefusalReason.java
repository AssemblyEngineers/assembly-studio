package org.assemblyengine.studio.tools;

import javax.swing.plaf.basic.BasicHTML;
import org.assemblyengine.studio.serve.ServeError;

/// The words a tool gives when it refuses a pick, range or gesture, which the Engine sends in
/// `data.text` of its `Input refused` error.
final class RefusalReason {
  /// The most code points the contract lets a reason hold.
  private static final int MAX_LENGTH = 200;

  private RefusalReason() {}

  /// The tool's reason for the failure, or `general` when it gave none that keeps the contract.
  static String or(Throwable failure, String general) {
    if (failure instanceof ServeError.Rejected refusal
        && refusal.getMessage().equals("Input refused")) {
      return refusal
          .detail("text")
          .filter(RefusalReason::keepsContract)
          .map(RefusalReason::unmarked)
          .orElse(general);
    }
    return general;
  }

  private static boolean keepsContract(String text) {
    return !text.isBlank()
        && text.codePointCount(0, text.length()) <= MAX_LENGTH
        && text.codePoints().noneMatch(RefusalReason::notPlainText);
  }

  // Line and paragraph separators break a line without being control characters. A code point
  // stream joins each surrogate pair, so a surrogate left in it has no partner.
  private static boolean notPlainText(int point) {
    int type = Character.getType(point);
    return Character.isISOControl(point)
        || type == Character.LINE_SEPARATOR
        || type == Character.PARAGRAPH_SEPARATOR
        || type == Character.SURROGATE;
  }

  // Swing renders a label, tooltip or button that opens with <html> as markup. An invisible
  // character in front keeps the words as the tool wrote them, wherever the notice is shown.
  private static String unmarked(String text) {
    return BasicHTML.isHTMLString(text) ? "\u2060" + text : text;
  }
}
