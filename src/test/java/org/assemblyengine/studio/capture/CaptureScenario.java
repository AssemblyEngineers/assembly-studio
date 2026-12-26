package org.assemblyengine.studio.capture;

import java.awt.Dimension;
import java.util.List;

/// One state of the app worth looking at.
///
/// @param name the image's name and what selects this scenario on the command line
/// @param shows what a reader should see in the image
/// @param site what the window opens
/// @param sizes the content sizes it is captured at when the run names none
/// @param steps what takes the opened window to this state
record CaptureScenario(
    String name, String shows, SiteKind site, List<Dimension> sizes, Steps steps) {
  /// What a scenario's window opens on. Every kind is read from the checkout or written to the
  /// run's own temporary folder, never from a builder's sites.
  enum SiteKind {
    /// The recorded railway site, which has findings, plans, a receipt, notes and an agent replay.
    RAILWAY,
    /// The recorded pavilion that Welcome offers as the sample.
    PAVILION,
    /// A local site with a site file, no design and no engine.
    EMPTY,
    /// A local site with long names and deep folders, and no engine.
    DEEP,
    /// A local copy of the pavilion whose agent stays at work.
    AGENT_WORKING,
    /// A local copy of the pavilion whose agent waits for permission to run a command.
    AGENT_ASKING,
    /// A local copy of the test extension's site, allowed and trusted, open on the pinned Engine
    /// runtime that `AE_TEST_RUNTIME` names.
    EXTENSION,
    /// The extension site on a stand-in for `ae` that never says a job ended, so that a running job
    /// stays on screen.
    EXTENSION_HELD,
    /// The extension site on a stand-in for `ae` that says every job stopped, at two places.
    EXTENSION_STOPPED,
    /// The extension site with a `test_span` element, for the tool that points at two stations.
    SPAN,
    /// The extension site with `test_deck` elements that take its library's kit, a kit of the site,
    /// a kit with findings and a kit that isn't there.
    KIT_SETTINGS,
    /// The extension site with a `test_link` element whose solve asks for a protection.
    LINK,
    /// A local site on flat ground with a run of cells 200 blocks long buried under it, open on the
    /// pinned Engine runtime that `AE_TEST_RUNTIME` names.
    TUNNEL,
    /// A local site with no extension, holding kits of its own and one of a locked library, trusted
    /// and open on the pinned Engine runtime that `AE_TEST_RUNTIME` names.
    KITS,
    /// A local site with no extension, holding kits with many paints and with paints the legend has
    /// no letter for, trusted and open on the pinned Engine runtime that `AE_TEST_RUNTIME` names.
    KIT_PAINTS,
    /// No site: the Welcome window.
    WELCOME
  }

  @FunctionalInterface
  interface Steps {
    void arrange(CaptureStage stage) throws Exception;
  }
}
