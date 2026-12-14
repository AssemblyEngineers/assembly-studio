/// Versioned, JDK-only contracts for the Studio part of an extension. Swing panes are allowed.
///
/// Apply, rollback, fetch, server keys and raw `ae serve` access are deliberately absent. This is a
/// design limit, not a sandbox: extension code runs in-process with the user's permissions. Studio
/// never loads an extension's Engine or authoring implementation through this API.
///
/// Unless stated otherwise, calls and callbacks belong on the Swing event dispatch thread (EDT). A
/// context is scoped to one module in one site. Closing it releases every registration, listener,
/// owned job and background task, and suppresses late callbacks. Studio closes it even if module
/// startup or shutdown fails. Modules must also stop resources they create outside the context.
///
/// Version 1.2.0 adds bounded binary and effective design reads ([SiteFiles]), element-scoped
/// compile diagnostics ([Workspace.Findings]), name-bound job requests ([Jobs.Request#forElement])
/// and structured terminal reports ([Jobs.Update#report]). Profile runs share a series within a
/// [ProfileSource] when their labels match. A [Viewport.Overlay] can carry a color-token key, and
/// [StudioContext#refreshActionAvailability] updates action availability separately from drawing.
///
/// Version 1.3.0 adds persistent, named extension toolbar commands and the [Viewport.Finished]
/// event. A finish listener can extend the drawing in a single editor undo step.
///
/// Version 1.4.0 adds engine-reported states for selected elements' solved members
/// ([Workspace.Element#solved] and [Workspace.SolveState]).
///
/// Version 1.5.0 adds before and proposed job previews ([Jobs.Preview]), viewport legend captions
/// ([Viewport.Overlay]), optional profile series color tokens ([ProfileSource.Line]) and read-only
/// receipt lookup and navigation ([SiteFiles]). [StudioContext#levelRanges] lets a module give the
/// levels a level setting can reach, so a pick outside them is refused where it is made.

/// Version 1.6.0 adds the shared Inspector controls ([Controls]) and host-drawn member tools
/// ([StudioContext#shapeTool]).
///
/// Version 1.7.0 adds pictures for the element settings a module chooses
/// ([Contributions.ElementPictures]), the kit file format behind Studio's grid editor
/// ([Contributions.KitFormat]) and side on profiles ([ProfileSource#sideOn]). Each addition has a
/// default, so a module built against 1.6.0 still loads.
///
/// Version 1.8.0 gives [Contributions.LevelRanges] the selected element's effective settings and a
/// cancellation callback. Both methods have defaults for existing providers.
package org.assemblyengine.studio.api;
