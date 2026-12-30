package org.assemblyengine.studio.workspace.dock;

import com.formdev.flatlaf.util.UIScale;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.time.Duration;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.lifecycle.BackgroundRead;
import org.assemblyengine.studio.ui.StatusBar;
import org.jspecify.annotations.Nullable;

/// Owns the workspace's divider memory and Inspector pin choice on the event thread. The desktop
/// desk keeps its divider sizes in its own arrangement; other hosts use the shared sizes file.
public final class WorkspaceLayout {
  private static final String INSPECTOR = "inspector";
  private static final Duration READ_LIMIT = Duration.ofSeconds(10);

  private final LayoutStore store;
  private final PaneRegistry panes;
  private final DockHost dock;
  private final StatusBar status;
  private final Executor readers;
  private final ComponentAdapter windowSize =
      new ComponentAdapter() {
        @Override
        public void componentResized(ComponentEvent event) {
          fitInspector();
        }
      };

  private @Nullable BackgroundRead<PaneLayout.@Nullable Sizes> sizeRead;
  private @Nullable BackgroundRead<@Nullable Boolean> pinRead;
  private boolean sizesLoaded;
  private boolean closed;
  private @Nullable PaneResize resize;
  private Runnable afterResize = () -> {};
  // A null choice lets the width decide. A narrow window suspends the pin without changing it.
  private @Nullable Boolean inspectorPin;
  private Consumer<Boolean> pinChosen = choice -> {};

  public WorkspaceLayout(LayoutStore store, PaneRegistry panes, DockHost dock, StatusBar status) {
    this(store, panes, dock, status, BackgroundRead.readers());
  }

  WorkspaceLayout(
      LayoutStore store, PaneRegistry panes, DockHost dock, StatusBar status, Executor readers) {
    this.store = store;
    this.panes = panes;
    this.dock = dock;
    this.status = status;
    this.readers = readers;
  }

  public void restore() {
    dock.component().addComponentListener(windowSize);
    fitInspector();
    boolean hostRemembersLayout = dock.reopenLayout();
    if (store.file() == null) return;
    if (!hostRemembersLayout) restoreSizes();
    pinRead = new BackgroundRead<>(readers, READ_LIMIT, store::readInspectorPin);
    pinRead.result().whenCompleteAsync(this::restoreInspectorPin, SwingUtilities::invokeLater);
  }

  private void restoreSizes() {
    sizeRead = new BackgroundRead<>(readers, READ_LIMIT, store::readRememberedSizes);
    sizeRead
        .result()
        .whenCompleteAsync(
            (sizes, failure) -> {
              if (failure == null) takeRemembered(sizes);
            },
            SwingUtilities::invokeLater);
  }

  /// Takes the remembered sizes once no divider is being moved, by the pointer or the keyboard.
  private void takeRemembered(PaneLayout.@Nullable Sizes sizes) {
    dock.whenDividersFree(() -> {
      if (closed) return;
      if (resize != null) {
        afterResize = () -> takeRemembered(sizes);
        return;
      }
      // Fitting the first window is provisional. What the builder chose while the read was out
      // stands, and the rest is as remembered.
      if (sizes != null) dock.sizes(sizes.with(dock.chosenSizes(), dock.sizes()));
      sizesLoaded = true;
    });
  }

  private void resizeEnded() {
    resize = null;
    var next = afterResize;
    afterResize = () -> {};
    next.run();
  }

  public void reset() {
    if (resize != null) resize.finish(false);
    dock.resetLayout();
  }

  public void resizeWithKeyboard() {
    if (resize == null) {
      resize = PaneResize.start(dock, status::message, this::resizeEnded);
      if (resize != null) dock.paneResizeStarted();
    }
  }

  public void finishResize() {
    if (resize != null) resize.finish(true);
  }

  public boolean inspectorPinned() {
    var spec = panes.find(INSPECTOR);
    return spec != null && spec.region() == PaneRegion.RIGHT;
  }

  private void restoreInspectorPin(@Nullable Boolean pin, @Nullable Throwable failure) {
    if (closed || failure != null || inspectorPin != null) return;
    inspectorPin = pin;
    fitInspector();
    if (pin != null) pinChosen.accept(pin);
  }

  /// Whether the builder pinned the Inspector, unpinned it, or left the width to decide (null). A
  /// narrow window keeps the choice while the pane waits in the task slot.
  public @Nullable Boolean pinChoice() {
    return inspectorPin;
  }

  /// Whether the pin control reads as on: the builder's choice, or where the width put the pane
  /// when they made none. The control follows the choice so that a pin waiting for a wider window
  /// can still be taken back.
  public boolean pinOn() {
    return inspectorPin != null ? inspectorPin : inspectorPinned();
  }

  /// Hears each pin choice the builder makes, and one restored for this site.
  public void onPinChoice(Consumer<Boolean> listener) {
    pinChosen = listener;
  }

  public void pinInspector(boolean pinned) {
    if (closed) return;
    inspectorPin = pinned;
    store.saveInspectorPin(pinned);
    fitInspector();
    pinChosen.accept(pinned);
    if (pinned && !inspectorPinned())
      status.message("The Inspector goes on the right when the window is wider.");
    else if (pinned) dock.focusPane(INSPECTOR);
  }

  private void fitInspector() {
    if (closed) return;
    int width = dock.component().getWidth();
    if (width <= 0) return;
    int threshold =
        UIScale.scale(Boolean.TRUE.equals(inspectorPin) ? WorkspaceFit.ROOMY : WorkspaceFit.WIDE);
    boolean right = !Boolean.FALSE.equals(inspectorPin) && width >= threshold;
    var spec = panes.find(INSPECTOR);
    if (spec == null || (spec.region() == PaneRegion.RIGHT) == right) return;
    boolean retainFocus = INSPECTOR.equals(dock.focusedPane()) && (right || dock.isOpen(INSPECTOR));
    panes.remove(INSPECTOR);
    panes.register(
        new PaneSpec(
            spec.id(),
            spec.title(),
            spec.icon(),
            right ? PaneRegion.RIGHT : PaneRegion.LEFT,
            right ? 0 : 1,
            spec.closable(),
            spec.floatable(),
            spec.viewAction(),
            spec.component()));
    // A narrow fit leaves the existing task pane in front unless the Inspector had focus.
    if (retainFocus) dock.focusPane(INSPECTOR);
  }

  public void close() {
    if (closed) return;
    closed = true;
    dock.component().removeComponentListener(windowSize);
    if (pinRead != null) pinRead.cancel();
    if (sizeRead != null) {
      sizeRead.cancel();
      // Closing before the read arrives must not overwrite it with provisional sizes.
      if (sizesLoaded) store.saveSizes(dock.sizes());
      else if (!dock.chosenSizes().isEmpty())
        store.saveChosenSizes(dock.sizes(), dock.chosenSizes());
    }
  }
}
