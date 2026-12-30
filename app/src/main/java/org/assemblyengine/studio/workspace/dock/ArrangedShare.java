package org.assemblyengine.studio.workspace.dock;

import io.github.andrewauclair.moderndocking.api.DockingAPI;
import io.github.andrewauclair.moderndocking.layouts.ApplicationLayout;
import io.github.andrewauclair.moderndocking.layouts.DockingLayoutNode;
import io.github.andrewauclair.moderndocking.layouts.DockingSplitPanelNode;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.OptionalDouble;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamException;
import org.jspecify.annotations.Nullable;

/// The editor's share as a saved arrangement holds it: the proportion of the split with the editor
/// on one side and the preview on the other. An arrangement with no such split holds no share.
///
/// The library has to have a proportion for every split, so the file says beside it, on its root
/// element, when nobody had chosen the one the pair has. A reader that does not know the attribute
/// passes over it and takes the proportion for a choice.
final class ArrangedShare {
  private static final String CHOICE = "studio-editor-share";
  private static final String UNCHOSEN = "unchosen";
  private static final String ROOT = "<app-layout";

  private ArrangedShare() {}

  /// The share the arrangement holds, or NaN when it holds none.
  static double read(ApplicationLayout arrangement, PaneLayout panes) {
    var pair = pair(arrangement.getMainFrameLayout().getRootNode(), panes);
    if (pair == null) return Double.NaN;
    double share = pair.getDividerProportion();
    return share > 0 && share < 1 ? share : Double.NaN;
  }

  /// What applying a saved file does to the share: a chosen one to take, NaN when it was saved with
  /// none chosen, or nothing when it holds no share.
  ///
  /// @param arrangement the library's reading of `saved`
  static OptionalDouble toApply(
      LayoutStore.Layout saved, ApplicationLayout arrangement, PaneLayout panes)
      throws XMLStreamException, IOException {
    if (pair(arrangement.getMainFrameLayout().getRootNode(), panes) == null)
      return OptionalDouble.empty();
    if (unchosen(saved)) return OptionalDouble.of(Double.NaN);
    double share = read(arrangement, panes);
    return Double.isNaN(share) ? OptionalDouble.empty() : OptionalDouble.of(share);
  }

  private static boolean unchosen(LayoutStore.Layout saved) throws XMLStreamException, IOException {
    var factory = XMLInputFactory.newFactory();
    factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
    factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
    try (var input = saved.input()) {
      var xml = factory.createXMLStreamReader(input);
      try {
        xml.nextTag();
        return UNCHOSEN.equals(xml.getAttributeValue(null, CHOICE));
      } finally {
        xml.close();
      }
    }
  }

  /// Gives the arrangement the chosen share, unless it is NaN. The library hands out a maximized
  /// window's own saved tree, which then holds the chosen share too until the fit that follows a
  /// restore.
  static void write(
      DockingAPI docking, ApplicationLayout arrangement, PaneLayout panes, double share) {
    var window = arrangement.getMainFrameLayout();
    var pair = pair(window.getRootNode(), panes);
    if (pair == null || Double.isNaN(share)) return;
    var parent = pair.getParent();
    var chosen =
        new DockingSplitPanelNode(
            docking, pair.getLeft(), pair.getRight(), pair.getOrientation(), share, "");
    if (parent == null) {
      arrangement.setMainFrame(DockingKitPlacements.withRoot(window, chosen));
    } else {
      parent.replaceChild(pair, chosen);
    }
  }

  /// The arrangement as its file, holding the chosen share, or that there is none when `share` is
  /// NaN.
  static LayoutStore.Layout save(
      DockingAPI docking, ApplicationLayout arrangement, PaneLayout panes, double share)
      throws XMLStreamException {
    write(docking, arrangement, panes, share);
    var bytes = new ByteArrayOutputStream();
    docking.getLayoutPersistence().saveLayoutToOutputStream(bytes, arrangement);
    var xml = bytes.toByteArray();
    boolean unchosen =
        Double.isNaN(share) && pair(arrangement.getMainFrameLayout().getRootNode(), panes) != null;
    return new LayoutStore.Layout(unchosen ? markUnchosen(xml) : xml);
  }

  /// Adds the attribute to the root element. ISO 8859-1 keeps every other byte as it was.
  private static byte[] markUnchosen(byte[] xml) {
    var text = new String(xml, StandardCharsets.ISO_8859_1);
    return text.replaceFirst(ROOT, ROOT + " " + CHOICE + "=\"" + UNCHOSEN + "\"")
        .getBytes(StandardCharsets.ISO_8859_1);
  }

  private static @Nullable DockingSplitPanelNode pair(DockingLayoutNode node, PaneLayout panes) {
    if (panes.preview() == null || !(node instanceof DockingSplitPanelNode split)) return null;
    if (holds(split.getLeft(), panes.center().getFirst())
        && holds(split.getRight(), panes.preview())) return split;
    var first = pair(split.getLeft(), panes);
    return first != null ? first : pair(split.getRight(), panes);
  }

  /// Whether `node` is the tab group of `pane`, and not a split with the pane somewhere inside.
  private static boolean holds(DockingLayoutNode node, PaneSpec pane) {
    return !(node instanceof DockingSplitPanelNode) && node.findNode(pane.id()) != null;
  }
}
