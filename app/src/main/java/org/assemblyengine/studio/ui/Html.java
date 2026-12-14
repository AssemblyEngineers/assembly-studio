package org.assemblyengine.studio.ui;

import javax.swing.plaf.basic.BasicHTML;

/// Text made safe to place inside the HTML that Swing labels and tooltips render.
///
/// Swing treats any label text starting with `<html>` as markup, so a server message, file name or
/// completion detail placed into such text unescaped can break the layout, or render a `<` in a
/// type name as the start of a tag.
public final class Html {
  private Html() {}

  /// Replaces the characters HTML gives meaning to (`&`, `<` and `>`) with their entities.
  ///
  /// Quotes are left alone: Studio never places outside text inside an attribute value.
  public static String escape(String text) {
    return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
  }

  /// Presents outside text literally, even when it happens to begin with Swing's HTML marker.
  public static String literal(String text) {
    return BasicHTML.isHTMLString(text) ? "<html>" + escape(text) + "</html>" : text;
  }
}
