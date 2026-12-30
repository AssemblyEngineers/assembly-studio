package org.assemblyengine.studio.ui.kit;

import java.awt.CardLayout;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.StudioPanel;
import org.jspecify.annotations.Nullable;

/// The site, local or mixed origin shown beside a field. Reset requests removal of the local value.
public final class ValueSource extends StudioPanel {
  public enum Source {
    SITE,
    HERE,
    MIXED
  }

  private final CardLayout cards = new CardLayout();
  private final JLabel site;
  private final boolean assembly;
  private final String resetLabel;
  private final JLabel mixed = StudioTheme.fg(new JLabel("Mixed"), "text-secondary");
  private final JButton reset;
  private final JComponent field;
  private Source source;
  private @Nullable Source beforeEdit;
  private boolean resetEnabled = true;

  public ValueSource(JComponent field, Source source, Runnable resetAction) {
    this(field, source, resetAction, false);
  }

  public ValueSource(JComponent field, Source source, Runnable resetAction, boolean assembly) {
    this.field = field;
    this.assembly = assembly;
    site = StudioTheme.fg(new JLabel(assembly ? "Assembly" : "Site"), "text-secondary");
    resetLabel = assembly ? "Reset to assembly value" : "Reset to site value";
    reset = Buttons.quiet(Icons.get("reload"), resetLabel, Buttons.Height.COMPACT);
    setLayout(cards);
    setOpaque(false);
    site.setFont(StudioTheme.font("ui-small"));
    site.setIcon(Icons.get("link", StudioTheme.px("icon-sm"), "text-secondary"));
    site.setIconTextGap(StudioTheme.px("space-4"));
    mixed.setFont(StudioTheme.font("ui-small"));
    reset.getAccessibleContext().setAccessibleName(resetLabel);
    reset.setFocusable(true);
    reset.setActionCommand("inspector.resetToSite");
    reset.setToolTipText(resetLabel);
    reset.addActionListener(e -> {
      if (this.source == Source.HERE && reset.isEnabled()) resetAction.run();
    });
    add(site, Source.SITE.name());
    add(reset, Source.HERE.name());
    add(mixed, Source.MIXED.name());
    if (field instanceof NumberField number) {
      number.addPropertyChangeListener(
          "kit.edit",
          e -> {
            if (this.source != Source.HERE) {
              beforeEdit = this.source;
              showSource(Source.HERE);
            }
          });
      number.addPropertyChangeListener(
          "kit.restore",
          e -> {
            if (beforeEdit != null) showSource(beforeEdit);
            beforeEdit = null;
          });
      number.addPropertyChangeListener("kit.accepted", e -> beforeEdit = null);
    } else if (field instanceof DescribedMenu<?> || field instanceof SegmentedChoice<?>) {
      field.addPropertyChangeListener("kit.edit", e -> showSource(Source.HERE));
    }
    this.source = source;
    showSource(source);
  }

  public void setSiteValueDescription(@Nullable String value) {
    String text = value == null || value.isEmpty() ? resetLabel : resetLabel + " " + value;
    reset.setToolTipText(text);
    reset.getAccessibleContext().setAccessibleName(text);
  }

  public void setResetEnabled(boolean enabled) {
    resetEnabled = enabled;
    updateResetEnabled();
  }

  public Source source() {
    return source;
  }

  public void setSource(Source source) {
    beforeEdit = null;
    showSource(source);
  }

  private void showSource(Source source) {
    this.source = source;
    updateResetEnabled();
    cards.show(this, source.name());
    String description =
        switch (source) {
          case SITE ->
              assembly ? "Inherited from assembly settings." : "Inherited from site settings.";
          case HERE -> "Set here.";
          case MIXED -> "Mixed sources.";
        };
    if (field instanceof NumberField number) {
      number.setSourceDescription(description);
      number.setInherited(source == Source.SITE);
    } else if (field instanceof DescribedMenu<?> menu) {
      menu.setSourceDescription(description);
      menu.setInherited(source == Source.SITE);
    } else if (field instanceof SegmentedChoice<?> choice) {
      choice.getAccessibleContext().setAccessibleDescription(description);
      choice.setInherited(source == Source.SITE);
    } else {
      field.getAccessibleContext().setAccessibleDescription(description);
    }
  }

  private void updateResetEnabled() {
    reset.setEnabled(resetEnabled && source == Source.HERE);
  }
}
