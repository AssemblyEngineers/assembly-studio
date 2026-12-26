/// JDK-only contracts for extensions that contribute tools and Swing interfaces to Studio.
///
/// Implement [StudioModule] and register contributions through the [StudioContext] supplied at
/// startup. Use [Workspace] to observe the selection, findings and camera, and [Controls] and
/// [Tokens] for the shared interface. Use [Viewport] for drawings and overlays, or [ProfileSource]
/// for a section chart.
///
/// Calls and callbacks use the Swing event dispatch thread (EDT) unless specified otherwise. Use
/// [Background] for blocking [SiteFiles] reads, and publish fresh snapshots when results arrive.
/// Studio closes the context at unload. Release independently owned resources in
/// [StudioModule#close()].
///
/// [StudioContext#ask] asks the builder a question in Studio's own dialog.
///
/// [Jobs] runs published solvers and surveys, and can ask Studio to solve everything out of date.
/// [ProposedEdits] submits local changes through Studio's review and undo workflows.
/// [StudioContext#runHostAction(String)] runs Studio's kit commands from a module's toolbar, and
/// [StudioContext#runHostAction(String, String)] opens a kit the module names, such as the one
/// [Workspace.Selection#dataFile] gives for the selected element. The API exposes neither server
/// credentials nor world-changing commands. Extension code itself runs inside Studio with the
/// user's permissions.
package org.assemblyengine.studio.api;
