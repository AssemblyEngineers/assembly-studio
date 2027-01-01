package org.assemblyengine.studio.ui;

import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Graphics;
import java.awt.GridLayout;
import java.awt.KeyboardFocusManager;
import java.awt.Rectangle;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.function.Consumer;
import javax.swing.DefaultComboBoxModel;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JToggleButton;
import javax.swing.ScrollPaneConstants;
import javax.swing.Scrollable;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import org.assemblyengine.studio.artifacts.PlanViewLook;
import org.assemblyengine.studio.artifacts.RenderCameraMoves;
import org.assemblyengine.studio.artifacts.RenderImage;
import org.assemblyengine.studio.artifacts.RenderInspection;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.theme.StudioTheme;
import org.jspecify.annotations.Nullable;

/// A selected plan's stored renders, shared by the Plan pane and preview Render mode.
public final class RenderPanel extends StudioPanel {
  public interface Backend {
    RenderInspection.Result inspect(String planId);

    RenderImage.Result image(@Nullable String planId, RenderInspection.Rendered entry);

    /// The look a view of the plan is drawn from, `top` or `iso`. A camera pan follows it.
    default String look(@Nullable String planId, String view) {
      return PlanViewLook.TOP.equals(view) ? PlanViewLook.TOP : PlanViewLook.ISO;
    }
  }

  private @Nullable Backend backend;
  private @Nullable Consumer<String> render;
  private final boolean readOnly;
  private final JComboBox<String> views = new JComboBox<>();
  private final JComboBox<String> images = new JComboBox<>();
  private final JLabel plan = Ui.label("", "text-primary");
  private static final String CHANGE_NOTE =
      "Change tint marks proposed changes, not the world now.";
  private final Prose caption = Prose.small(CHANGE_NOTE, "text-secondary");
  private final Prose details = Prose.of("", "text-secondary");
  private final ImageView image;
  private final JButton actualSize = Buttons.secondary("Actual size", Buttons.Height.COMPACT);
  private final JPanel controls;
  private JPanel choices;
  private final PreviewTop top;
  private final JButton createPlan;
  public static final String DESIGN_CHANGED = "The design changed since this plan was made.";
  private Banner changedPlan;
  private String changedPlanSays = DESIGN_CHANGED;
  private final JScrollPane detailsScroll;
  private final CardLayout imageCards = new CardLayout();
  private final JPanel imageContent = new StudioPanel(imageCards);
  private final JLabel emptyTitle = Ui.heading("No plan selected");
  private final JLabel emptyMessage = Ui.small("", "text-secondary");
  private final JButton emptyFix = Buttons.secondary("Create plan…", Buttons.Height.COMPACT);
  private static final String RETRY = "scene.retry-renders";
  private static final String DETAILS = "scene.render-details";
  private final JButton retry = Buttons.secondary("Retry", Buttons.Height.COMPACT);
  private final JButton failureDetails = Buttons.quiet("Details", Buttons.Height.COMPACT);
  private @Nullable Runnable showPlanRequested;
  private boolean savedPlanAvailable;
  private @Nullable String loadFailureDetails;
  private @Nullable Runnable retryLoad;
  private @Nullable Runnable planRequested;
  private @Nullable Runnable openSiteRequested;
  private @Nullable Runnable engineSettingsRequested;
  private @Nullable String engineSettingsLabel;
  private List<RenderInspection.Entry> entries = List.of();
  private @Nullable String planId;
  private @Nullable String requestedView, requestedImage;
  // A moved-camera entry shares its view and image with the default entry. These say which slot
  // the selection means, so opening a moved-camera tile shows that image.
  private boolean showMoved, requestedMoved;
  private @Nullable String renderUnavailableReason;
  private boolean updating;
  private boolean indexLoading;
  private @Nullable Runnable emptyStep;
  private boolean closed;
  private long generation;
  private @Nullable SwingWorker<?, ?> worker;
  private CompletableFuture<Void> completion = CompletableFuture.completedFuture(null);
  private static final int DRAG_PIXELS_PER_DEGREE = 4;
  private JScrollPane viewport;
  private final CameraControl camera = new CameraControl(new CameraHost());
  // The ui.kit package depends on this one, so its segmented choice cannot be used here. Two
  // toggle buttons in a group make the same choice between the default and the moved image.
  private final JToggleButton defaultSlot = Buttons.quietToggle("Default", Buttons.Height.COMPACT);
  private final JToggleButton movedSlot = Buttons.quietToggle("Moved", Buttons.Height.COMPACT);
  private final JLabel slotLabel = Ui.small("Camera", "text-secondary");
  private final JPanel cameraBar =
      new StudioPanel(
          new WrapLayout(FlowLayout.LEFT, StudioTheme.px("space-4"), StudioTheme.px("space-2")));
  private final Map<String, JButton> cameraButtons = new LinkedHashMap<>();
  private @Nullable String lastCameraCommand;
  // Says why the last move did nothing, until the next move or selection.
  private @Nullable String cameraNotice;
  // Whether the image had focus when it was replaced and should have it back.
  private boolean viewHadFocus;

  public RenderPanel() {
    this((Backend) null, id -> {});
  }

  public RenderPanel(@Nullable Backend backend, @Nullable Consumer<String> render) {
    this(backend, render, false);
  }

  /// Presents saved images without offering to create a plan or run a render.
  public static RenderPanel readOnly(@Nullable Backend backend) {
    return new RenderPanel(backend, null, true);
  }

  private RenderPanel(
      @Nullable Backend backend, @Nullable Consumer<String> render, boolean readOnly) {
    super(new BorderLayout());
    this.backend = backend;
    this.render = render;
    this.readOnly = readOnly;
    StudioTheme.bg(this, "surface-panel");
    image = new ImageView();
    var pickers = renderPickers();
    choices = pickers;
    actualSize.setName("renderImageSize");
    actualSize.addActionListener(e -> setFit(!image.fit));
    createPlan = Buttons.secondary("Create plan…", Buttons.Height.COMPACT);
    createPlan.putClientProperty("studio.actionId", "plan.again");
    changedPlan = outOfDate(DESIGN_CHANGED);
    detailsScroll = new JScrollPane(details);
    plan.setName("renderPlanId");
    plan.setFont(StudioTheme.font("code-small"));
    var header = new PreviewHeader(plan, pickers, actualSize);
    controls = header;
    top = new PreviewTop(header, changedPlan);
    add(top, BorderLayout.NORTH);
    changedPlan.setVisible(false);
    createPlan.setName("renderCreatePlan");
    // The button stays disabled until onNextStep has given it something to run.
    createPlan.addActionListener(e -> Objects.requireNonNull(planRequested).run());
    retry.setName("renderRetry");
    retry.putClientProperty("studio.actionId", RETRY);
    retry.addActionListener(event -> runRecovery(RETRY));
    failureDetails.setName("renderLoadDetails");
    failureDetails.putClientProperty("studio.actionId", DETAILS);
    failureDetails.addActionListener(event -> runRecovery(DETAILS));
    installImageCards();
    installCameraBar();
    add(renderFooter(), BorderLayout.SOUTH);
    clearPlan();
  }

  /// The camera controls under the image: the choice of default or moved image, and a button for
  /// each move that has one. Hidden until the panel can move a camera.
  private void installCameraBar() {
    var group = new javax.swing.ButtonGroup();
    group.add(defaultSlot);
    group.add(movedSlot);
    defaultSlot.setName("renderCameraDefault");
    movedSlot.setName("renderCameraMoved");
    defaultSlot.addActionListener(event -> chooseSlot(false));
    movedSlot.addActionListener(event -> chooseSlot(true));
    cameraBar.setOpaque(false);
    cameraBar.setName("renderCameraBar");
    cameraBar.add(slotLabel);
    cameraBar.add(defaultSlot);
    cameraBar.add(movedSlot);
    CameraActions.BUTTONS.forEach((id, label) -> {
      var button = Buttons.quiet(label, Buttons.Height.COMPACT);
      button.setName("renderCamera" + id.substring("render.".length()));
      button.putClientProperty("studio.actionId", id);
      button.addActionListener(event -> runCamera(id));
      cameraButtons.put(id, button);
      cameraBar.add(button);
    });
    cameraBar.setBorder(Ui.pad(0, PaneContent.inset(), 0, PaneContent.inset()));
    cameraBar.setVisible(false);
    // The rows wrap to the width the bar gets, so a new width asks the parent for a new height.
    cameraBar.addComponentListener(
        new java.awt.event.ComponentAdapter() {
          private int width;

          @Override
          public void componentResized(java.awt.event.ComponentEvent event) {
            if (cameraBar.getWidth() == width) return;
            width = cameraBar.getWidth();
            cameraBar.revalidate();
          }
        });
    installDrag();
  }

  /// The user chose another plan, view, image or slot: runs for the old one are dropped.
  private void cameraSelectionChanged() {
    lastCameraCommand = null;
    cameraNotice = null;
    camera.selectionChanged();
  }

  private void chooseSlot(boolean moved) {
    if (showMoved == moved) return;
    cameraSelectionChanged();
    showMoved = moved;
    selectImage();
  }

  /// A drag on the image orbits by a quarter degree per pixel across and tilts by the same down. It
  /// renders once, on release, so a long drag is one run. The directions are those of the 3D view,
  /// whose yaw and pitch are the engine's orbit and tilt: dragging right swings the camera toward
  /// the right, and dragging down raises it.
  private void installDrag() {
    var drag =
        new MouseAdapter() {
          private @Nullable MouseEvent press;

          @Override
          public void mousePressed(MouseEvent event) {
            press = event;
            focusView();
          }

          @Override
          public void mouseReleased(MouseEvent event) {
            var start = press;
            press = null;
            if (start == null || camera.unavailable() != null) return;
            int across = (event.getX() - start.getX()) / DRAG_PIXELS_PER_DEGREE;
            int down = (event.getY() - start.getY()) / DRAG_PIXELS_PER_DEGREE;
            if (across == 0 && down == 0) return;
            String look = selectedLook();
            camera.move(
                c -> RenderCameraMoves.tilt(RenderCameraMoves.orbit(c, across), down, look));
          }
        };
    image.addMouseListener(drag);
  }

  private JPanel renderPickers() {
    var pickers = new StudioPanel(new GridLayout(1, 2, StudioTheme.px("space-6"), 0));
    pickers.setOpaque(false);
    views.setName("renderViews");
    views.getAccessibleContext().setAccessibleName("Render view");
    images.setName("renderImages");
    images.getAccessibleContext().setAccessibleName("Render image");
    views.setMinimumSize(new Dimension(0, 0));
    images.setMinimumSize(new Dimension(0, 0));
    views.addActionListener(e -> {
      if (!updating) {
        cameraSelectionChanged();
        showMoved = false;
        selectView(null);
      }
    });
    images.addActionListener(e -> {
      if (!updating) {
        cameraSelectionChanged();
        showMoved = false;
        selectImage();
      }
    });
    pickers.add(picker("View", views));
    pickers.add(picker("Image", images));
    return pickers;
  }

  private void installImageCards() {
    image.setName("renderImage");
    image.setFit(true);
    viewport = new JScrollPane(image);
    viewport.setBorder(null);
    viewport.getAccessibleContext().setAccessibleName("Render image viewport");
    viewport.setFocusable(true);
    imageContent.setOpaque(false);
    imageContent.add(viewport, "image");
    var empty = new JScrollPane(new EmptyState("render", emptyTitle, emptyMessage, emptyFix));
    empty.setBorder(null);
    empty.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
    empty.getAccessibleContext().setAccessibleName("No render to show");
    empty.setFocusable(true);
    imageContent.add(empty, "empty");
    emptyFix.setName("renderEmptyAction");
    emptyFix.addActionListener(event -> {
      if (emptyStep != null) emptyStep.run();
    });
    add(imageContent, BorderLayout.CENTER);
  }

  private JPanel renderFooter() {
    details.setName("renderDetails");
    details.setRows(3);
    details.getAccessibleContext().setAccessibleName("Render details");
    StudioTheme.bg(details, "surface-panel");
    StudioTheme.fg(details, "text-secondary");
    int inset = PaneContent.inset();
    var foot =
        new StudioPanel(new BorderLayout()) {
          @Override
          public Dimension getPreferredSize() {
            caption.setWidthHint(RenderPanel.this.getWidth() - 2 * inset);
            return super.getPreferredSize();
          }
        };
    foot.setOpaque(false);
    caption.setName("renderCaption");
    caption.setFocusable(false);
    var paddedCaption = PaneContent.bar(caption);
    int gap = StudioTheme.px("space-6");
    paddedCaption.setBorder(Ui.pad(gap, inset, gap, inset));
    var north = new StudioPanel(new BorderLayout());
    north.setOpaque(false);
    north.add(cameraBar, BorderLayout.NORTH);
    north.add(paddedCaption, BorderLayout.CENTER);
    foot.add(north, BorderLayout.NORTH);
    detailsScroll.setVisible(false);
    foot.add(detailsScroll, BorderLayout.CENTER);
    return foot;
  }

  private static JPanel picker(String label, JComponent control) {
    var panel = new StudioPanel(new BorderLayout(StudioTheme.px("space-4"), 0));
    panel.setOpaque(false);
    var name = Ui.small(label, "text-secondary");
    name.setLabelFor(control);
    panel.add(name, BorderLayout.WEST);
    panel.add(control, BorderLayout.CENTER);
    return panel;
  }

  private Banner outOfDate(String headline) {
    var banner =
        Banner.inline(
            Banner.Kind.WARN, headline, "This render still shows the saved plan.", createPlan);
    banner.setName("renderPlanWarning");
    return banner;
  }

  private final class PreviewTop extends StudioPanel {
    private final PreviewHeader header;
    private Banner warning;
    private @Nullable Banner problem;

    /// Replaces the warning, which a problem keeps covered while there is one.
    void warning(Banner next) {
      if (problem == null) {
        remove(warning);
        add(next);
      }
      warning = next;
      revalidate();
      repaint();
    }

    PreviewTop(PreviewHeader header, Banner warning) {
      super(null);
      setOpaque(false);
      this.header = header;
      this.warning = warning;
      add(header);
      add(warning);
    }

    void problem(@Nullable Banner next) {
      if (problem == next) return;
      remove(problem == null ? warning : problem);
      problem = next;
      add(next == null ? warning : next);
      revalidate();
      repaint();
    }

    private @Nullable Banner notice() {
      return problem != null ? problem : warning.isVisible() ? warning : null;
    }

    @Override
    public Dimension getPreferredSize() {
      int width = RenderPanel.this.getWidth();
      var size = header.isVisible() ? header.preferredSizeForWidth(width) : new Dimension();
      var notice = notice();
      if (notice != null) {
        var preferred = notice.preferredSizeForWidth(width);
        size.width = Math.max(size.width, preferred.width);
        size.height += preferred.height;
      }
      return size;
    }

    @Override
    public void doLayout() {
      int height = header.isVisible() ? header.preferredSizeForWidth(getWidth()).height : 0;
      header.setBounds(0, 0, getWidth(), height);
      var notice = notice();
      if (notice != null) notice.setBounds(0, height, getWidth(), getHeight() - height);
    }
  }

  /// Wraps just the pickers in a narrow dock, keeping their labels and actual-size control visible.
  private static final class PreviewHeader extends StudioPanel {
    private final JLabel plan;
    private final JPanel pickers;
    private final JButton size;

    PreviewHeader(JLabel plan, JPanel pickers, JButton size) {
      super(null);
      setOpaque(false);
      int inset = PaneContent.inset();
      setBorder(Ui.pad(inset, inset, StudioTheme.px("space-6"), inset));
      this.plan = plan;
      this.pickers = pickers;
      this.size = size;
      add(plan);
      add(pickers);
      add(size);
    }

    Dimension preferredSizeForWidth(int available) {
      var id = plan.getPreferredSize();
      var options = pickers.getPreferredSize();
      var zoom = size.getPreferredSize();
      int gap = StudioTheme.px("space-6");
      int width = id.width + options.width + zoom.width + 2 * gap;
      int row = Math.max(options.height, zoom.height);
      var edge = getInsets();
      boolean wrap = available > 0 && available - edge.left - edge.right < width;
      int height =
          wrap ? Math.max(id.height, zoom.height) + gap + options.height : Math.max(row, id.height);
      return new Dimension(width + edge.left + edge.right, height + edge.top + edge.bottom);
    }

    @Override
    public void doLayout() {
      var id = plan.getPreferredSize();
      var options = pickers.getPreferredSize();
      var zoom = size.getPreferredSize();
      int gap = StudioTheme.px("space-6");
      var edge = getInsets();
      int width = getWidth() - edge.left - edge.right;
      boolean wrap = width < id.width + options.width + zoom.width + 2 * gap;
      if (wrap) {
        int row = Math.max(id.height, zoom.height);
        plan.setBounds(edge.left, edge.top + (row - id.height) / 2, id.width, id.height);
        size.setBounds(
            edge.left + width - zoom.width,
            edge.top + (row - zoom.height) / 2,
            zoom.width,
            zoom.height);
        pickers.setBounds(edge.left, edge.top + row + gap, width, options.height);
      } else {
        int row = getHeight() - edge.top - edge.bottom;
        plan.setBounds(edge.left, edge.top + (row - id.height) / 2, id.width, id.height);
        size.setBounds(
            edge.left + width - zoom.width,
            edge.top + (row - zoom.height) / 2,
            zoom.width,
            zoom.height);
        pickers.setBounds(
            edge.left + id.width + gap,
            edge.top + (row - options.height) / 2,
            width - id.width - zoom.width - 2 * gap,
            options.height);
      }
    }
  }

  static @Nullable Backend local(@Nullable Path site) {
    if (site == null) return null;
    return new Backend() {
      public RenderInspection.Result inspect(String id) {
        return RenderInspection.inspect(site, id);
      }

      public RenderImage.Result image(String id, RenderInspection.Rendered entry) {
        return RenderImage.read(site, id, entry);
      }

      public String look(String id, String view) {
        return PlanViewLook.of(site, id, view);
      }
    };
  }

  public void useWorld(WorldFormat world) {
    backend =
        new Backend() {
          public RenderInspection.Result inspect(String id) {
            return RenderInspection.inspect(world, id);
          }

          public RenderImage.Result image(String id, RenderInspection.Rendered entry) {
            return RenderImage.read(world, id, entry);
          }

          public String look(String id, String view) {
            return PlanViewLook.of(world, id, view);
          }
        };
    if (planId == null) clearPlan();
    else refresh();
  }

  public void useSite(Path site) {
    backend = local(site);
    if (planId == null) clearPlan();
    else refresh();
  }

  /// Opens confirmation through the workspace, never runs a command itself.
  public void onRender(Consumer<String> callback) {
    render = callback;
  }

  public void onNextStep(
      Runnable plan, Runnable openSite, String settingsLabel, Runnable engineSettings) {
    planRequested = Objects.requireNonNull(plan);
    openSiteRequested = Objects.requireNonNull(openSite);
    engineSettingsLabel = Objects.requireNonNull(settingsLabel);
    engineSettingsRequested = Objects.requireNonNull(engineSettings);
    updateRenderAction();
  }

  public void onShowPlan(Runnable callback) {
    showPlanRequested = callback;
    if (planId == null) updateRenderAction();
  }

  public void savedPlanAvailable(boolean available) {
    savedPlanAvailable = available;
    if (planId == null) {
      updateRenderAction();
      updateNoPlanMessage();
    }
  }

  public @Nullable String recoveryUnavailable(String id) {
    return switch (id) {
      case RETRY -> retryLoad == null ? "There is no failed render load to retry." : null;
      case DETAILS -> loadFailureDetails == null ? "There are no render load details." : null;
      default -> throw new IllegalArgumentException(id);
    };
  }

  public void runRecovery(String id) {
    if (recoveryUnavailable(id) != null) return;
    // Retry is unavailable, above, without a load to run again.
    if (RETRY.equals(id)) Objects.requireNonNull(retryLoad).run();
    else showLoadDetails();
  }

  public void setRenderUnavailableReason(@Nullable String reason) {
    renderUnavailableReason = reason;
    updateRenderAction();
    // The same facts, such as a missing engine, decide whether the camera can move.
    updateCameraControls();
  }

  private void updateRenderAction() {
    String label;
    String id;
    if (readOnly || closed || loadFailureDetails != null) {
      emptyStep = null;
      label = "";
      id = null;
    } else if (backend == null) {
      emptyStep = openSiteRequested;
      label = "Open site…";
      id = "file.open-site";
    } else if (planId == null && savedPlanAvailable) {
      emptyStep = showPlanRequested;
      label = "Show Plan";
      id = "view.plan";
    } else if (planId == null) {
      emptyStep = planRequested;
      label = "Create plan…";
      id = "plan.again";
    } else if (renderUnavailableReason == null) {
      // Only a read-only panel, ruled out above, is built without a way to render.
      emptyStep = () -> Objects.requireNonNull(render).accept(planId);
      label = "Render…";
      id = "plan.render";
    } else {
      emptyStep = engineSettingsRequested;
      id = "engine.settings";
      label = engineSettingsLabel;
    }
    emptyFix.setText(label);
    emptyFix.putClientProperty("studio.actionId", id);
    emptyFix.setVisible(emptyStep != null);
    emptyFix.setToolTipText(planId != null ? renderUnavailableReason : null);
  }

  /// Keeps the warning above the image while the selected render still belongs to an older design.
  public void designChanged(boolean changed, @Nullable String unavailableReason) {
    planOutOfDate(changed ? DESIGN_CHANGED : null, unavailableReason);
  }

  /// Says above the render that its plan is no longer the plan of what the site uses, in the words
  /// for what changed: the design, the world snapshot or the block list.
  ///
  /// @param headline what changed since the plan was made, or null when nothing did
  /// @param unavailableReason why Create plan cannot run now, or null when it can
  public void planOutOfDate(@Nullable String headline, @Nullable String unavailableReason) {
    boolean changed = headline != null;
    if (headline != null && !headline.equals(changedPlanSays)) {
      changedPlanSays = headline;
      changedPlan = outOfDate(headline);
      top.warning(changedPlan);
    }
    changedPlan.setVisible(planId != null && changed);
    createPlan.setEnabled(planRequested != null);
    Buttons.block(createPlan, unavailableReason);
  }

  public void showDetails(boolean show) {
    detailsScroll.setVisible(show);
  }

  public @Nullable String selectedPlanId() {
    return planId;
  }

  public CompletableFuture<Void> showPlan(String id) {
    if (id == null || !id.matches("p-[0-9a-f]{16}"))
      throw new IllegalArgumentException("A full plan ID is required");
    if (!id.equals(planId)) {
      cancel();
      cameraSelectionChanged();
      requestedView = null;
      requestedImage = null;
      // A moved-camera choice belongs to the plan it was made on.
      showMoved = false;
      requestedMoved = false;
      clearEntries();
      setFit(true);
      changedPlan.setVisible(false);
    }
    planId = id;
    plan.setText(id.substring(0, "p-00000000".length()));
    controls.setVisible(true);
    plan.setToolTipText(id);
    plan.getAccessibleContext().setAccessibleName("Render plan " + id);
    updateRenderAction();
    return refresh();
  }

  public void clearPlan() {
    cancel();
    cameraSelectionChanged();
    planId = null;
    requestedView = null;
    requestedImage = null;
    showMoved = false;
    requestedMoved = false;
    plan.setText("");
    controls.setVisible(false);
    changedPlan.setVisible(false);
    plan.setToolTipText(null);
    plan.getAccessibleContext().setAccessibleName("Render plan, none selected");
    clearEntries();
    clearLoadFailure();
    updateNoPlanMessage();
  }

  private void updateNoPlanMessage() {
    emptyTitle.setText(backend == null ? "No site open" : "No plan selected");
    text(
        backend == null
            ? "Open a local site to see saved renders."
            : savedPlanAvailable
                ? "Open a plan to see its renders."
                : "Renders are saved with a plan.");
  }

  /// Reinspects the index and retains the selected view and image when they still exist.
  public CompletableFuture<Void> refresh() {
    cancel();
    if (closed || planId == null) return completion;
    clearLoadFailure();
    if (backend == null) {
      emptyTitle.setText("No site open");
      clearEntries();
      text("Open a local site to see this plan’s renders.");
      return completion;
    }
    String id = planId;
    String view = (String) views.getSelectedItem();
    String selectedImage = (String) images.getSelectedItem();
    boolean previous = image.image != null;
    emptyTitle.setText("Loading renders");
    text(
        previous
            ? "Refreshing renders. The displayed image may be out of date."
            : "Loading renders for plan " + id + "…");
    completion = new CompletableFuture<>();
    indexLoading = true;
    run(
        // Checked above, and a backend is only ever replaced by another.
        () -> Objects.requireNonNull(backend).inspect(id),
        result -> {
          String issue =
              switch (result.status()) {
                case ABSENT, UNVERIFIED -> null;
                case PENDING -> "The saved renders are not ready to open.";
                case PARTIAL -> "Some saved render files are missing.";
                case MALFORMED -> "Studio couldn’t read the saved render list.";
                case UNSUPPORTED -> "Studio does not recognize this saved render format.";
                case REFUSED, UNREADABLE -> "Studio couldn’t load the saved renders.";
              };
          if (issue != null) {
            loadFailed(issue, result.reason(), this::refresh);
            completion.complete(null);
            return;
          }
          clearEntries();
          entries = result.entries();
          showChoices();
          updating = true;
          entries.stream().map(RenderInspection.Entry::view).distinct().forEach(views::addItem);
          String desired = requestedView != null ? requestedView : view;
          if (desired != null && entries.stream().anyMatch(e -> e.view().equals(desired)))
            views.setSelectedItem(desired);
          updating = false;
          if (entries.isEmpty()) {
            emptyTitle.setText(readOnly ? "No saved renders" : "No renders yet");
            if (readOnly) text("No saved images for this plan.\n" + result.reason());
            else {
              text("No renders for this plan. Render it to create an image.\n" + result.reason());
              emptyMessage.setText("Render this plan to create an image.");
            }
            completion.complete(null);
          } else {
            if (requestedView != null) showMoved = requestedMoved;
            selectView(requestedView != null ? requestedImage : selectedImage);
            requestedView = null;
            requestedImage = null;
          }
        },
        failure ->
            loadFailed(
                "Studio couldn’t load the saved renders.", failure.toString(), this::refresh));
    return completion;
  }

  public void selectRender(String view, String image) {
    selectRender(view, image, false);
  }

  /// Selects a saved render. With `moved`, the moved-camera image of that view and image.
  public void selectRender(String view, String image, boolean moved) {
    if (indexLoading) {
      requestedView = view;
      requestedImage = image;
      requestedMoved = moved;
      return;
    }
    if (((DefaultComboBoxModel<String>) views.getModel()).getIndexOf(view) < 0) return;
    cameraSelectionChanged();
    showMoved = moved;
    updating = true;
    views.setSelectedItem(view);
    updating = false;
    selectView(image);
  }

  private void selectView(@Nullable String retained) {
    updating = true;
    images.removeAllItems();
    String view = (String) views.getSelectedItem();
    entries.stream()
        .filter(e -> e.view().equals(view))
        .map(RenderInspection.Entry::image)
        // A moved-camera entry shares its view and image with the default entry.
        .distinct()
        .forEach(images::addItem);
    var model = (DefaultComboBoxModel<String>) images.getModel();
    if (retained != null && model.getIndexOf(retained) >= 0) images.setSelectedItem(retained);
    else if (model.getIndexOf("change") >= 0) images.setSelectedItem("change");
    updating = false;
    selectImage();
  }

  /// The entry in the wanted slot, else any entry of the view and image, so a view that only has a
  /// moved-camera image still opens it.
  private java.util.Optional<RenderInspection.Entry> selectedEntry() {
    var matching =
        entries.stream()
            .filter(e ->
                e.view().equals(views.getSelectedItem())
                    && e.image().equals(images.getSelectedItem()))
            .toList();
    return matching.stream()
        .filter(e -> (e.camera() != null) == showMoved)
        .findFirst()
        .or(() -> matching.stream().findFirst());
  }

  private static String cameraNote(RenderInspection.Camera camera) {
    var shift = camera.shift();
    return "Moved camera: orbit "
        + camera.orbit()
        + "°, tilt "
        + camera.tilt()
        + "°, distance "
        + camera.distance()
        + "%, shift "
        + shift.x()
        + ", "
        + shift.y()
        + ", "
        + shift.z()
        + ". Not part of the inspection record.\n";
  }

  private void selectImage() {
    indexLoading = false;
    requestedView = null;
    requestedImage = null;
    ++generation;
    if (worker != null) worker.cancel(true);
    if (completion.isDone()) completion = new CompletableFuture<>();
    clearLoadFailure();
    setImage(null);
    updateCameraControls();
    var selected = selectedEntry();
    if (selected.isEmpty()) {
      emptyTitle.setText("No render selected");
      text("Select a render view and image.");
      completion.complete(null);
      return;
    }
    var entry = selected.get();
    if (entry instanceof RenderInspection.Failed failed) {
      loadFailed(
          "This render failed when it was made.",
          failed.finding().code() + ": " + failed.finding().message(),
          null);
      completion.complete(null);
      return;
    }
    var rendered = (RenderInspection.Rendered) entry;
    String id = planId;
    emptyTitle.setText("Loading render");
    text("Loading render…");
    run(
        // The entry came from an inspection, so there is a backend to read it.
        () -> Objects.requireNonNull(backend).image(id, rendered),
        result -> {
          setImage(result.image());
          camera.checkArchive();
          updateCameraControls();
          var metadata =
              (rendered.camera() == null ? "" : cameraNote(rendered.camera()))
                  + (rendered.camera() == null || lastCameraCommand == null
                      ? ""
                      : "Command:\n" + lastCameraCommand + "\n")
                  + result.reason()
                  + "\nAsset archive: "
                  + rendered.provenance().assets()
                  + (rendered.provenance().imageHash().startsWith("sha256:")
                      ? "\nPNG SHA-256: "
                      : "\nDifference hash: ")
                  + rendered.provenance().imageHash()
                  + "\nImage bounds: "
                  + coordinates(rendered.frame().min())
                  + " to "
                  + coordinates(rendered.frame().max())
                  + "\nBlocks shown with a substitute: "
                  + rendered.counts().fallbacks()
                  + "\nPlan blocks shown with a substitute: "
                  + rendered.counts().planFallbacks()
                  + "\nUnknown cells: "
                  + rendered.counts().unknown()
                  + "\nUnknown cells near render bounds: "
                  + rendered.counts().unknownMargin();
          if (result.image() == null)
            loadFailed("Studio couldn’t open this render image.", metadata, this::selectImage);
          else text(metadata);
          completion.complete(null);
        },
        failure ->
            loadFailed(
                "Studio couldn’t open this render image.", failure.toString(), this::selectImage));
  }

  private static String coordinates(RenderInspection.Position p) {
    return "X " + p.x() + ", Y " + p.y() + ", Z " + p.z();
  }

  private <T> void run(Callable<T> task, Consumer<T> accept, Consumer<Throwable> failed) {
    long request = ++generation;
    worker =
        new SwingWorker<T, Void>() {
          protected T doInBackground() throws Exception {
            return task.call();
          }

          protected void done() {
            if (closed || request != generation) return;
            worker = null;
            indexLoading = false;
            try {
              accept.accept(get());
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
              completion.complete(null);
            } catch (ExecutionException e) {
              failed.accept(e.getCause());
              completion.complete(null);
            } catch (CancellationException e) {
              completion.complete(null);
            }
          }
        };
    worker.execute();
  }

  private void cancel() {
    indexLoading = false;
    ++generation;
    if (worker != null) {
      worker.cancel(true);
      worker = null;
    }
    completion.complete(null);
  }

  private void clearEntries() {
    entries = List.of();
    updating = true;
    views.removeAllItems();
    images.removeAllItems();
    updating = false;
    setImage(null);
    showChoices();
  }

  /// A plan with no renders has nothing to pick or resize, so empty pickers and a blocked size
  /// button would only read as broken controls.
  private void showChoices() {
    boolean any = !entries.isEmpty();
    choices.setVisible(any);
    actualSize.setVisible(any);
  }

  private void setImage(@Nullable BufferedImage value) {
    // Swapping the card hides the focused image, and the window hands focus to its first button.
    // The image gets it back when the next one is shown, so the next camera key still lands.
    if (value == null) viewHadFocus |= holdsFocus();
    image.image = value;
    imageCards.show(imageContent, value == null ? "empty" : "image");
    actualSize.setEnabled(value != null);
    image.revalidate();
    image.repaint();
    updateCaption();
    if (value != null && viewHadFocus) {
      viewHadFocus = false;
      focusView();
    }
  }

  private boolean holdsFocus() {
    var owner = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
    return owner != null && SwingUtilities.isDescendingFrom(owner, imageContent);
  }

  /// One line under the image: that a moved camera is rendering, what the moved image shows, or
  /// what the change tint means.
  private void updateCaption() {
    String text = null;
    var shown = selectedEntry().orElse(null);
    if (camera.busy()) text = "Rendering moved camera…";
    else if (cameraNotice != null) text = cameraNotice;
    else if (image.image != null && shown != null && shown.camera() != null)
      text = movedCaption(shown.camera());
    else if (image.image != null && "change".equals(images.getSelectedItem())) text = CHANGE_NOTE;
    caption.setText(text == null ? "" : text);
    caption.setVisible(text != null);
  }

  private static String movedCaption(RenderInspection.Camera camera) {
    return "Moved camera: orbit "
        + camera.orbit()
        + "°, tilt "
        + camera.tilt()
        + "°, distance "
        + camera.distance()
        + "%. Not part of the inspection record.";
  }

  /// Shows or hides the camera controls and blocks each one for the reason it cannot act.
  private void updateCameraControls() {
    var shown = selectedEntry().orElse(null);
    boolean offered =
        !readOnly && !closed && camera.available() && shown instanceof RenderInspection.Rendered;
    cameraBar.setVisible(offered);
    boolean choice = offered && recordedCamera() != null;
    slotLabel.setVisible(choice);
    defaultSlot.setVisible(choice);
    movedSlot.setVisible(choice);
    boolean moved = shown != null && shown.camera() != null;
    defaultSlot.setSelected(!moved);
    movedSlot.setSelected(moved);
    cameraButtons.forEach((id, button) -> Buttons.block(button, cameraUnavailable(id)));
    updateCaption();
    cameraBar.revalidate();
  }

  private RenderInspection.@Nullable Camera recordedCamera() {
    return entries.stream()
        .filter(e -> e.view().equals(views.getSelectedItem()))
        .filter(e -> e.image().equals(images.getSelectedItem()))
        .filter(e -> e instanceof RenderInspection.Rendered)
        .map(RenderInspection.Entry::camera)
        .filter(Objects::nonNull)
        .findFirst()
        .orElse(null);
  }

  /// Lets the panel draw a moved camera through the workspace's engine. Without it the camera
  /// controls stay hidden and the camera actions say why they cannot run.
  public void onCameraRun(@Nullable CameraRunner runner) {
    camera.runner(runner);
  }

  /// The runner's answer to whether the camera may move changed without the selection changing.
  public void cameraHeldChanged() {
    updateCameraControls();
  }

  /// The component the camera keys belong to: the image's viewport, so plain keys never reach the
  /// editor.
  public JComponent cameraKeyTarget() {
    return viewport;
  }

  /// Whether the camera of a saved render can be moved at all here. A demo and a read-only view
  /// cannot, and their image keeps the keys a viewport has for scrolling.
  public boolean cameraAvailable() {
    return camera.available();
  }

  /// Why a camera action cannot run now, or null when it can.
  public @Nullable String cameraUnavailable(String id) {
    if (CameraActions.RESET.equals(id)) return resetUnavailable();
    if (!CameraActions.isMove(id)) throw new IllegalArgumentException(id);
    return readOnly ? "This panel only shows saved renders." : camera.unavailable();
  }

  private @Nullable String resetUnavailable() {
    if (readOnly || !(selectedEntry().orElse(null) instanceof RenderInspection.Rendered))
      return "Select a rendered image first.";
    boolean moved = showMoved && recordedCamera() != null;
    return moved || camera.busy() ? null : "The camera is already at its default.";
  }

  /// Runs one camera action, or does nothing when it cannot run.
  public void runCamera(String id) {
    if (cameraUnavailable(id) != null) return;
    if (CameraActions.RESET.equals(id)) {
      camera.reset();
      return;
    }
    var entry = (RenderInspection.Rendered) selectedEntry().orElseThrow();
    String look = selectedLook();
    int step = RenderCameraMoves.step(entry.frame());
    var edit = CameraActions.edit(id);
    cameraNotice = null;
    camera.move(c -> edit.apply(c, look, step));
  }

  /// The look the selected view is drawn from. A pan and the zenith both depend on it.
  private String selectedLook() {
    var shown = selectedEntry().orElse(null);
    return shown == null || backend == null ? PlanViewLook.ISO : backend.look(planId, shown.view());
  }

  private final class CameraHost implements CameraControl.Host {
    @Override
    public void limitCleared() {
      cameraNotice = null;
    }

    @Override
    public void limitReached() {
      cameraNotice = "The camera is at its limit, so this move would draw the same image.";
      updateCaption();
    }

    @Override
    public @Nullable String plan() {
      return planId;
    }

    @Override
    public RenderInspection.@Nullable Rendered selected() {
      return selectedEntry().orElse(null) instanceof RenderInspection.Rendered rendered
          ? rendered
          : null;
    }

    @Override
    public RenderInspection.@Nullable Camera recorded() {
      return recordedCamera();
    }

    @Override
    public void changed() {
      updateCameraControls();
    }

    @Override
    public void drawn(RenderInspection.Camera drawn, CameraRunner.Result result) {
      lastCameraCommand = result.command();
      showMoved = true;
      refresh();
    }

    @Override
    public void failed(CameraRunner.Result result) {
      loadFailed(result.summary(), result.command() + "\n" + result.output(), null);
    }

    @Override
    public void showDefault() {
      showMoved = false;
      lastCameraCommand = null;
      selectImage();
    }
  }

  /// Hands off focus to the viewport, not to an action that the builder hasn't chosen.
  public void focusView() {
    for (var card : imageContent.getComponents()) {
      if (!card.isVisible()) continue;
      FocusReturn.request(card);
      return;
    }
  }

  private void setFit(boolean fit) {
    image.setFit(fit);
    actualSize.setText(fit ? "Actual size" : "Fit image");
  }

  private void loadFailed(String headline, String diagnostic, @Nullable Runnable recovery) {
    String detail = image.image == null ? null : "The displayed image may be out of date.";
    loadFailureDetails = diagnostic;
    retryLoad = recovery;
    retry.setVisible(recovery != null);
    var issue =
        Banner.inline(
            Banner.Kind.ERROR,
            headline,
            detail,
            Ui.row(StudioTheme.px("space-4"), retry, failureDetails));
    issue.setName("renderLoadFailure");
    top.problem(issue);
    emptyTitle.setText("Render unavailable");
    emptyMessage.setText("");
    setDetailsText(diagnostic);
    updateRenderAction();
  }

  private void clearLoadFailure() {
    loadFailureDetails = null;
    retryLoad = null;
    top.problem(null);
    updateRenderAction();
  }

  private void showLoadDetails() {
    var output = new JTextArea(loadFailureDetails, 8, 1);
    output.setEditable(false);
    output.setFont(StudioTheme.font("code"));
    output.getAccessibleContext().setAccessibleName("Exact output");
    var copy = Buttons.secondary("Copy");
    copy.putClientProperty("studio.actionId", "edit.copy");
    copy.addActionListener(event -> {
      output.selectAll();
      output.copy();
    });
    new DialogScaffold(DialogScaffold.Width.WIDE, DialogScaffold.Risk.ORDINARY)
        .heading("Studio couldn’t show the saved render.")
        .body(new JScrollPane(output))
        .secondary(copy)
        .showModal(this, "Render load details");
  }

  private void text(String value) {
    setDetailsText(value);
    if (image.image != null) return;
    int newline = value.indexOf('\n');
    emptyMessage.setText(newline < 0 ? value : value.substring(0, newline));
  }

  private void setDetailsText(String value) {
    details.setText(value);
    details.setCaretPosition(0);
  }

  public void close() {
    closed = true;
    viewHadFocus = false;
    camera.close();
    clearPlan();
  }

  private static final class ImageView extends StudioPanel implements Scrollable {
    private @Nullable BufferedImage image;
    private boolean fit = true;

    ImageView() {
      StudioTheme.bg(this, "surface-canvas");
    }

    void setFit(boolean value) {
      fit = value;
      getAccessibleContext()
          .setAccessibleName(
              value
                  ? "Selected render image, fitted to view"
                  : "Selected render image, actual size");
      revalidate();
      repaint();
    }

    public Dimension getPreferredSize() {
      return image == null
          ? new Dimension(0, 0)
          : new Dimension(image.getWidth(), image.getHeight());
    }

    public Dimension getMinimumSize() {
      return new Dimension(0, 0);
    }

    public Dimension getPreferredScrollableViewportSize() {
      return new Dimension(0, 0);
    }

    public int getScrollableUnitIncrement(Rectangle bounds, int orientation, int direction) {
      return StudioTheme.px("space-16");
    }

    public int getScrollableBlockIncrement(Rectangle bounds, int orientation, int direction) {
      return orientation == SwingConstants.HORIZONTAL ? bounds.width : bounds.height;
    }

    public boolean getScrollableTracksViewportWidth() {
      return fit;
    }

    public boolean getScrollableTracksViewportHeight() {
      return fit;
    }

    protected void paintComponent(Graphics graphics) {
      super.paintComponent(graphics);
      if (image == null || getWidth() <= 0 || getHeight() <= 0) return;
      double scale =
          fit
              ? Math.min(
                  (double) getWidth() / image.getWidth(), (double) getHeight() / image.getHeight())
              : 1;
      int width = Math.max(1, (int) (image.getWidth() * scale));
      int height = Math.max(1, (int) (image.getHeight() * scale));
      graphics.drawImage(
          image, (getWidth() - width) / 2, (getHeight() - height) / 2, width, height, null);
    }
  }
}
