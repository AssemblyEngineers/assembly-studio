package org.assemblyengine.studio.workspace.editor;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.LayoutManager;
import org.assemblyengine.studio.ui.Banner;

/// Lays out an editor tab: its breadcrumb, its banner slot and its editor, top to bottom. Sizes the
/// banner from the tab's current width before allocating the editor's remaining space.
final class TabLayout implements LayoutManager {
  @SuppressWarnings("NullAway.Init") // The tab's constructor calls setComponents before any layout.
  private Component crumb;

  @SuppressWarnings("NullAway.Init") // The tab's constructor calls setComponents before any layout.
  private Container bannerSlot;

  @SuppressWarnings("NullAway.Init") // The tab's constructor calls setComponents before any layout.
  private Component editor;

  void setComponents(Component crumb, Container bannerSlot, Component editor) {
    this.crumb = crumb;
    this.bannerSlot = bannerSlot;
    this.editor = editor;
  }

  @Override
  public void addLayoutComponent(String name, Component component) {}

  @Override
  public void removeLayoutComponent(Component component) {}

  @Override
  public Dimension preferredLayoutSize(Container parent) {
    synchronized (parent.getTreeLock()) {
      var crumbSize = crumb.getPreferredSize();
      var editorSize = editor.getPreferredSize();
      int width = Math.max(Math.max(crumbSize.width, editorSize.width), naturalBannerWidth());
      var bannerSize = preferredBannerSize(width);
      var insets = parent.getInsets();
      return new Dimension(
          width + insets.left + insets.right,
          crumbSize.height + bannerSize.height + editorSize.height + insets.top + insets.bottom);
    }
  }

  @Override
  public Dimension minimumLayoutSize(Container parent) {
    synchronized (parent.getTreeLock()) {
      var crumbSize = crumb.getMinimumSize();
      var editorSize = editor.getMinimumSize();
      int minimumWidth = Math.max(crumbSize.width, editorSize.width);
      int availableWidth = parent.getWidth() - parent.getInsets().left - parent.getInsets().right;
      int measureWidth = Math.max(minimumWidth, availableWidth);
      if (measureWidth <= 0) measureWidth = naturalBannerWidth();
      var bannerSize = preferredBannerSize(measureWidth);
      var insets = parent.getInsets();
      return new Dimension(
          minimumWidth + insets.left + insets.right,
          crumbSize.height + bannerSize.height + editorSize.height + insets.top + insets.bottom);
    }
  }

  @Override
  public void layoutContainer(Container parent) {
    synchronized (parent.getTreeLock()) {
      var insets = parent.getInsets();
      int x = insets.left;
      int y = insets.top;
      int width = Math.max(0, parent.getWidth() - insets.left - insets.right);
      int availableHeight = Math.max(0, parent.getHeight() - insets.top - insets.bottom);
      int crumbHeight = Math.min(crumb.getPreferredSize().height, availableHeight);
      crumb.setBounds(x, y, width, crumbHeight);
      y += crumbHeight;
      availableHeight -= crumbHeight;

      int bannerHeight = Math.min(preferredBannerSize(width).height, availableHeight);
      bannerSlot.setBounds(x, y, width, bannerHeight);
      y += bannerHeight;
      availableHeight -= bannerHeight;
      editor.setBounds(x, y, width, availableHeight);
    }
  }

  private int naturalBannerWidth() {
    if (bannerSlot.getComponentCount() == 0) {
      return 0;
    }
    var banner = bannerSlot.getComponent(0);
    return banner instanceof Banner responsive ? responsive.getPreferredSize().width : 0;
  }

  private Dimension preferredBannerSize(int width) {
    if (bannerSlot instanceof TabBanners slot) return slot.preferredSizeForWidth(width);
    if (bannerSlot.getComponentCount() == 0) {
      return new Dimension(width, 0);
    }
    var banner = bannerSlot.getComponent(0);
    if (banner instanceof Banner responsive) return responsive.preferredSizeForWidth(width);
    return banner.getPreferredSize();
  }
}
