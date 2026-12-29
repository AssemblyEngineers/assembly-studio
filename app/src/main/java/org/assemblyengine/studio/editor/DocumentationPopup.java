package org.assemblyengine.studio.editor;

import com.formdev.flatlaf.FlatClientProperties;
import com.formdev.flatlaf.util.UIScale;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.GraphicsConfiguration;
import java.awt.GraphicsEnvironment;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.event.ActionEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.Map;
import java.util.function.BooleanSupplier;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.JComponent;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JViewport;
import javax.swing.KeyStroke;
import javax.swing.LayoutFocusTraversalPolicy;
import javax.swing.PopupFactory;
import javax.swing.ScrollPaneConstants;
import javax.swing.SwingUtilities;
import javax.swing.WindowConstants;
import javax.swing.border.Border;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.editor.DocumentationHover.Mode;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogFocus;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.MarkdownPane;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.Ui;
import org.jspecify.annotations.Nullable;

/// The focusable reader and the transient preview share placement, but only the reader can take
/// focus or scroll. The reader owns its viewport, while the editor owns its lifetime.
final class DocumentationPopup {
  private static final String TITLE = "Language help";
  private static final String BACKGROUND = "surface-raised";
  private final MarkdownPane body = new MarkdownPane();
  private final StudioPanel header = new StudioPanel(new BorderLayout());
  private final StudioPanel content = new StudioPanel(new BorderLayout(0, px("space-6")));
  private final Runnable close;

  DocumentationPopup(LanguageDocumentation documentation, Runnable close) {
    this.close = close;
    if (documentation.markdown()) body.setMarkdown(documentation.text(), true);
    else body.setPlain(documentation.text());
    body.setFocusable(true);
    body.putClientProperty("caretWidth", px("stroke-hairline"));
    body.setCaretColor(StudioTheme.color("text-primary"));
    body.getAccessibleContext().setAccessibleName(TITLE);
    body.getAccessibleContext()
        .setAccessibleDescription("Use Page Up and Page Down to scroll. Press Escape to close.");
    var closeButton = Buttons.quiet("Close", Buttons.Height.COMPACT);
    closeButton.addActionListener(event -> close.run());
    header.setFocusable(false);
    header.setOpaque(false);
    header.add(Ui.title(TITLE), BorderLayout.CENTER);
    header.add(closeButton, BorderLayout.LINE_END);
    StudioTheme.bg(content, BACKGROUND);
    content.setFocusable(false);
    content.setBorder(
        BorderFactory.createCompoundBorder(
            Ui.outline("border-strong", px("stroke-hairline"), false), padding()));
    content.add(header, BorderLayout.NORTH);
    content.add(readerScroll(), BorderLayout.CENTER);
    content
        .getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
        .put(KeyStroke.getKeyStroke("ESCAPE"), DialogScaffold.DISMISS);
    content
        .getActionMap()
        .put(
            DialogScaffold.DISMISS,
            new AbstractAction() {
              @Override
              public void actionPerformed(ActionEvent event) {
                close.run();
              }
            });
  }

  private JScrollPane readerScroll() {
    var scroll =
        new JScrollPane(
            StudioTheme.bg(body, BACKGROUND),
            ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
            ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
    scroll.setBorder(BorderFactory.createEmptyBorder());
    scroll.setFocusable(false);
    StudioTheme.bg(scroll, BACKGROUND);
    var viewport = StudioTheme.bg(scroll.getViewport(), BACKGROUND);
    // Repaint from the document on each scroll so the reader never copies a damaged frame.
    viewport.setScrollMode(JViewport.SIMPLE_SCROLL_MODE);
    var bar = scroll.getVerticalScrollBar();
    bar.setFocusable(false);
    bar.putClientProperty(
        FlatClientProperties.STYLE,
        Map.of(
            "thumb", StudioTheme.color("border-control"),
            "hoverThumbColor", StudioTheme.color("text-secondary")));
    return scroll;
  }

  JComponent component() {
    return content;
  }

  Rectangle fit(Rectangle screen, Rectangle anchor) {
    var insets = content.getInsets();
    int sides = insets.left + insets.right;
    int natural = Math.max(header.getPreferredSize().width, body.getPreferredSize().width) + sides;
    int width = Math.min(screen.width, Math.min(px("dialog-width-wide"), natural));
    // Measure the wrapped text at the chosen width before asking which side of the caret fits.
    // If a scrollbar is needed, its width reflows the document inside the capped viewport.
    body.setSize(Math.max(1, width - sides), 0);
    int height =
        body.getPreferredSize().height
            + header.getPreferredSize().height
            + px("space-6")
            + insets.top
            + insets.bottom;
    return place(screen, anchor, new Dimension(width, height));
  }

  static @Nullable Runnable show(
      InlineSourceArea area,
      LanguageDocumentation content,
      Rectangle anchor,
      Mode mode,
      BooleanSupplier dismiss) {
    if (!area.isShowing() || !area.getVisibleRect().intersects(anchor)) return null;
    Point onScreen = anchor.getLocation();
    SwingUtilities.convertPointToScreen(onScreen, area);
    var absolute = new Rectangle(onScreen, anchor.getSize());
    var configuration = configurationAt(area.getGraphicsConfiguration(), onScreen);
    var screen = workArea(configuration);
    if (mode == Mode.PREVIEW) return showPreview(area, content, screen, absolute);

    var owner = SwingUtilities.getWindowAncestor(area);
    var reader =
        new DocumentationPopup(
            content,
            () -> {
              if (dismiss.getAsBoolean()) DialogFocus.restoreExplicitly(owner, area);
            });
    var bounds = reader.fit(screen, absolute);
    return bounds.isEmpty() ? null : reader.open(area, owner, configuration, bounds, dismiss);
  }

  private Runnable open(
      InlineSourceArea area,
      Window owner,
      GraphicsConfiguration configuration,
      Rectangle bounds,
      BooleanSupplier dismiss) {
    var window = DialogScaffold.popupWindow(owner, TITLE, configuration, content);
    // An opaque window keeps the text surface out of the per-pixel compositing path.
    window.setBackground(content.getBackground());
    window.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
    window.setFocusTraversalPolicy(
        new LayoutFocusTraversalPolicy() {
          @Override
          public Component getDefaultComponent(Container root) {
            return body;
          }
        });
    var sourceCaret = area.isFocusOwner() ? area.getCaret() : null;
    var focus =
        new WindowAdapter() {
          @Override
          public void windowGainedFocus(WindowEvent event) {
            // Keep the origin apparent while the reader has typing focus.
            if (sourceCaret != null) sourceCaret.setVisible(true);
          }

          @Override
          public void windowLostFocus(WindowEvent event) {
            dismiss.getAsBoolean();
          }

          @Override
          public void windowClosing(WindowEvent event) {
            close.run();
          }
        };
    window.addWindowListener(focus);
    window.addWindowFocusListener(focus);
    window.setBounds(bounds);
    window.setVisible(true);
    return () -> {
      window.removeWindowListener(focus);
      window.removeWindowFocusListener(focus);
      if (sourceCaret != null && !area.isFocusOwner()) sourceCaret.setVisible(false);
      window.dispose();
    };
  }

  private static @Nullable Runnable showPreview(
      JComponent owner, LanguageDocumentation documentation, Rectangle screen, Rectangle anchor) {
    var preview = preview(documentation, screen.width);
    var bounds = place(screen, anchor, preview.getPreferredSize());
    if (bounds.height < preview.getPreferredSize().height) return null;
    var popup = PopupFactory.getSharedInstance().getPopup(owner, preview, bounds.x, bounds.y);
    popup.show();
    return popup::hide;
  }

  static JComponent preview(LanguageDocumentation documentation, int maximumWidth) {
    var preview =
        StudioTheme.bg(new StudioPanel(new BorderLayout(0, px("space-6"))), "surface-raised");
    preview.setFocusable(false);
    preview.setBorder(
        BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(
                StudioTheme.color("border-control"), px("stroke-hairline")),
            padding()));
    var summary = previewText(documentation.preview(), "text-primary");
    var action = Actions.get("go.hover");
    String key = action.keyText();
    String words =
        key.isEmpty()
            ? "Place the caret here, then choose " + action.name() + "."
            : "Place the caret here, then press " + key + ".";
    var hint = previewText(words, "text-secondary");
    var insets = preview.getInsets();
    int sides = insets.left + insets.right;
    int natural = Math.max(textWidth(summary), textWidth(hint)) + sides;
    int width = Math.min(maximumWidth, Math.min(px("editor-soft-wrap-width"), natural));
    // Swing measures wrapping only after the area has both a width and a height.
    int line = hint.getFontMetrics(hint.getFont()).getHeight();
    summary.setSize(Math.max(1, width - sides), line);
    hint.setSize(Math.max(1, width - sides), line);
    preview.add(summary, BorderLayout.CENTER);
    preview.add(hint, BorderLayout.SOUTH);
    preview.setPreferredSize(new Dimension(width, preview.getPreferredSize().height));
    return preview;
  }

  private static JTextArea previewText(String text, String color) {
    var label = StudioTheme.fg(new JTextArea(text), color);
    label.setFont(StudioTheme.font("ui-small"));
    label.setOpaque(false);
    label.setEditable(false);
    label.setFocusable(false);
    label.setBorder(BorderFactory.createEmptyBorder());
    label.putClientProperty("caretWidth", 0);
    label.setLineWrap(true);
    label.setWrapStyleWord(true);
    return label;
  }

  private static int textWidth(JTextArea label) {
    return label.getFontMetrics(label.getFont()).stringWidth(label.getText());
  }

  static Rectangle place(Rectangle screen, Rectangle anchor, Dimension desired) {
    int bottom = screen.y + screen.height;
    int gap = px("space-6");
    int topOfBelow = Math.clamp(anchor.y + anchor.height + gap, screen.y, bottom);
    int bottomOfAbove = Math.clamp(anchor.y - gap, screen.y, bottom);
    int below = bottom - topOfBelow;
    int above = bottomOfAbove - screen.y;
    boolean useBelow = desired.height <= below || below >= above;
    int height = Math.min(desired.height, useBelow ? below : above);
    int width = Math.min(desired.width, screen.width);
    int x = Math.clamp(anchor.x, screen.x, screen.x + screen.width - width);
    return new Rectangle(x, useBelow ? topOfBelow : bottomOfAbove - height, width, height);
  }

  private static Rectangle workArea(GraphicsConfiguration screen) {
    var bounds = screen.getBounds();
    var insets = Toolkit.getDefaultToolkit().getScreenInsets(screen);
    return new Rectangle(
        bounds.x + insets.left,
        bounds.y + insets.top,
        bounds.width - insets.left - insets.right,
        bounds.height - insets.top - insets.bottom);
  }

  private static GraphicsConfiguration configurationAt(GraphicsConfiguration source, Point at) {
    if (source.getBounds().contains(at)) return source;
    for (var device : GraphicsEnvironment.getLocalGraphicsEnvironment().getScreenDevices()) {
      var screen = device.getDefaultConfiguration();
      if (screen.getBounds().contains(at)) return screen;
    }
    return source;
  }

  private static Border padding() {
    int vertical = px("space-8");
    int horizontal = px("space-12");
    return Ui.pad(vertical, horizontal, vertical, horizontal);
  }

  private static int px(String token) {
    return UIScale.scale(StudioTheme.px(token));
  }
}
