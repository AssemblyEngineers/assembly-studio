package org.assemblyengine.studio.ui;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.Insets;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextArea;
import javax.swing.SwingConstants;
import org.assemblyengine.studio.theme.StudioTheme;
import org.jspecify.annotations.Nullable;

/// A banner across the top of an editor: a severity icon, a lead word in the severity color, a line
/// that says what it means, and an optional detail, body and actions.
public final class Banner extends StudioPanel {
  private final JPanel lines;
  private final @Nullable WrapRow actions;
  private boolean measuring;

  /// How serious the banner's news is, which picks its ground, text color and icon.
  public enum Kind {
    WARN("warning-bg", "warning-text", "warning"),
    ERROR("danger-bg", "danger-text", "error"),
    INFO("info-bg", "accent-text", "info");

    private final String background;
    private final String foreground;
    private final String icon;

    Kind(String background, String foreground, String icon) {
      this.background = background;
      this.foreground = foreground;
      this.icon = icon;
    }
  }

  /// Builds a banner.
  ///
  /// The lead and the text are embedded in an HTML label as they are, so they must not hold markup
  /// the caller did not intend.
  ///
  /// @param lead the first words, shown in the severity color
  /// @param text the rest of the headline
  /// @param detail a quieter second line, or null for none
  /// @param body a component under the detail, such as a log or a progress bar, or null for none
  /// @param actions buttons and other controls laid out in a row at the bottom
  public Banner(
      Kind kind,
      String lead,
      String text,
      @Nullable String detail,
      @Nullable JComponent body,
      JComponent... actions) {
    this(kind, lead, text, detail, body, null, actions);
  }

  /// Keeps the action beside a durable notice, leaving the viewport underneath unobstructed.
  public static Banner inline(
      Kind kind, String headline, @Nullable String detail, JComponent action) {
    return new Banner(kind, headline, "", detail, null, action, new JComponent[0]);
  }

  private Banner(
      Kind kind,
      String lead,
      String text,
      @Nullable String detail,
      @Nullable JComponent body,
      @Nullable JComponent trailing,
      JComponent[] actions) {
    super(new BorderLayout(StudioTheme.px("space-12"), 0));
    var edge = StudioTheme.px("space-12");
    var gap = StudioTheme.px("space-8");

    StudioTheme.bg(this, kind.background);
    setBorder(
        BorderFactory.createCompoundBorder(Ui.line(0, 0, 1, 0), Ui.pad(gap, edge, gap, edge)));

    add(severityIcon(kind), BorderLayout.WEST);
    this.actions = actions.length == 0 ? null : new WrapRow(gap, actions);
    lines = lines(kind, lead, text, detail, body, this.actions);
    add(lines, BorderLayout.CENTER);
    if (trailing != null) {
      var action = new StudioPanel(new java.awt.GridBagLayout());
      action.setOpaque(false);
      action.add(trailing);
      add(action, BorderLayout.EAST);
    }
    FocusReturn.install(this);
  }

  @Override
  public Dimension getPreferredSize() {
    return getWidth() <= 0 ? super.getPreferredSize() : preferredSizeForWidth(getWidth());
  }

  /// The banner's preferred size when its parent assigns it `width` pixels.
  public Dimension preferredSizeForWidth(int width) {
    if (width <= 0) return super.getPreferredSize();
    var borderInsets = getInsets();
    var layout = (BorderLayout) getLayout();
    var icon = layout.getLayoutComponent(BorderLayout.WEST);
    var action = layout.getLayoutComponent(BorderLayout.EAST);
    int contentWidth =
        Math.max(
            1,
            width
                - borderInsets.left
                - borderInsets.right
                - icon.getPreferredSize().width
                - layout.getHgap()
                - (action == null ? 0 : action.getPreferredSize().width + layout.getHgap()));
    Dimension lineSize;
    Dimension preferred;
    // Size the wrapping children without invalidating an enclosing layout that is measuring us.
    measuring = true;
    try {
      lines.setSize(contentWidth, Short.MAX_VALUE);
      if (actions != null) actions.setSize(contentWidth, actions.getHeight());
      lines.invalidate();
      lineSize = lines.getPreferredSize();
      preferred = super.getPreferredSize();
    } finally {
      measuring = false;
    }
    int height =
        Math.max(
                Math.max(lineSize.height, icon.getPreferredSize().height),
                action == null ? 0 : action.getPreferredSize().height)
            + borderInsets.top
            + borderInsets.bottom;
    return new Dimension(Math.max(preferred.width, width), height);
  }

  @Override
  public void invalidate() {
    if (!measuring) super.invalidate();
  }

  @Override
  public void setBounds(int x, int y, int width, int height) {
    boolean changedWidth = width != getWidth();
    super.setBounds(x, y, width, height);
    if (changedWidth && width > 0 && getParent() != null) getParent().revalidate();
  }

  static JLabel severityIcon(Kind kind) {
    var icon = new JLabel(Icons.get(kind.icon, StudioTheme.px("icon-md"), kind.foreground));
    icon.setVerticalAlignment(SwingConstants.TOP);
    // Lowers the icon so it sits on the first line of text, not above it.
    icon.setBorder(Ui.pad(1, 0, 0, 0));
    return icon;
  }

  private static JPanel lines(
      Kind kind,
      String lead,
      String text,
      @Nullable String detail,
      @Nullable JComponent body,
      @Nullable WrapRow actions) {
    var gap = StudioTheme.px("space-8");
    var lines = Ui.column(0, headline(kind, lead, text));

    // A column's gap applies only between the children it was built with, so each part added
    // below brings its own spacing.
    if (detail != null) {
      lines.add(Box.createVerticalStrut(StudioTheme.px("space-4")));
      var detailLabel = wrappedDetail(detail);
      detailLabel.setAlignmentX(LEFT_ALIGNMENT);
      lines.add(detailLabel);
    }

    if (body != null) {
      lines.add(Box.createVerticalStrut(gap));
      body.setAlignmentX(LEFT_ALIGNMENT);
      lines.add(body);
    }

    if (actions != null) {
      lines.add(Box.createVerticalStrut(gap));
      actions.setAlignmentX(LEFT_ALIGNMENT);
      lines.add(actions);
    }

    return lines;
  }

  private static JLabel headline(Kind kind, String lead, String text) {
    var headline = new ResponsiveHeadline(lead, text, kind.foreground);
    headline.setName("bannerHeadline");
    headline.getAccessibleContext().setAccessibleName(lead + " " + text);
    StudioTheme.fg(headline, "text-primary");
    headline.setFont(StudioTheme.font("ui-body"));
    return headline;
  }

  private static JTextArea wrappedDetail(String text) {
    var detail = new ResponsiveText(text);
    detail.setName("bannerDetail");
    detail.setEditable(false);
    detail.setFocusable(false);
    detail.setLineWrap(true);
    detail.setWrapStyleWord(true);
    detail.setOpaque(false);
    detail.setBorder(null);
    detail.setMargin(new Insets(0, 0, 0, 0));
    detail.setRows(1);
    detail.setColumns(1);
    detail.setFont(StudioTheme.font("ui-small"));
    detail.getAccessibleContext().setAccessibleName(text);
    StudioTheme.fg(detail, "text-secondary");
    return detail;
  }

  /// Uses the width assigned by the banner's parent so Swing's HTML view can measure wrapped lines.
  private static final class ResponsiveHeadline extends JLabel {
    private final String lead;
    private final String text;
    private final String colorToken;
    private int measuredWidth = -1;

    ResponsiveHeadline(String lead, String text, String colorToken) {
      this.lead = lead;
      this.text = text;
      this.colorToken = colorToken;
      setWrappedWidth(0);
    }

    @Override
    public void updateUI() {
      super.updateUI();
      if (colorToken != null) {
        int width = measuredWidth;
        measuredWidth = -1;
        setWrappedWidth(width);
      }
    }

    @Override
    public Dimension getPreferredSize() {
      int width = availableWidth();
      if (width > 0) setWrappedWidth(width);
      return super.getPreferredSize();
    }

    private int availableWidth() {
      var parent = getParent();
      if (parent == null) return 0;
      var insets = parent.getInsets();
      return parent.getWidth() - insets.left - insets.right;
    }

    private void setWrappedWidth(int width) {
      if (width == measuredWidth) return;
      measuredWidth = width;
      var content =
          "<span style='color: " + StudioTheme.hex(colorToken) + "'>" + lead + "</span> " + text;
      setText(
          width > 0
              ? "<html><table cellpadding='0' cellspacing='0' border='0' width='"
                  + width
                  + "'><tr><td>"
                  + breakLongWords(content, width, getFontMetrics(getFont()))
                  + "</td></tr></table></html>"
              : "<html>" + content + "</html>");
    }

    private static String breakLongWords(String html, int width, java.awt.FontMetrics metrics) {
      int maxCharacters = Math.max(12, width / Math.max(1, metrics.charWidth('0')));
      var result = new StringBuilder(html.length());
      int wordLength = 0;
      for (int index = 0; index < html.length(); ) {
        char current = html.charAt(index);
        if (current == '<') {
          int end = html.indexOf('>', index);
          if (end < 0) end = html.length() - 1;
          result.append(html, index, end + 1);
          index = end + 1;
          continue;
        }
        if (current == '&') {
          int end = html.indexOf(';', index);
          if (end > index) {
            result.append(html, index, end + 1);
            index = end + 1;
            wordLength++;
            continue;
          }
        }
        int codePoint = html.codePointAt(index);
        result.appendCodePoint(codePoint);
        index += Character.charCount(codePoint);
        if (Character.isWhitespace(codePoint)) {
          wordLength = 0;
        } else if (++wordLength >= maxCharacters && index < html.length()) {
          result.append("<br>");
          wordLength = 0;
        }
      }
      return result.toString();
    }
  }

  /// A read-only text area measures its wrapped height after its parent assigns a width.
  private static final class ResponsiveText extends JTextArea {
    ResponsiveText(String text) {
      super(text);
    }

    @Override
    public Dimension getPreferredSize() {
      var parent = getParent();
      if (parent == null || parent.getWidth() <= 0) return super.getPreferredSize();
      var insets = parent.getInsets();
      int width = Math.max(1, parent.getWidth() - insets.left - insets.right);
      var size = getSize();
      setSize(width, Short.MAX_VALUE);
      var preferred = super.getPreferredSize();
      setSize(size);
      return new Dimension(width, preferred.height);
    }
  }
}
