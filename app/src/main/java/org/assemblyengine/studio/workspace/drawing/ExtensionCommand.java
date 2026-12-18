package org.assemblyengine.studio.workspace.drawing;

import java.util.function.BooleanSupplier;

/// A command an extension or the drawing tools put on the toolbar.
public record ExtensionCommand(
    String id,
    String title,
    String description,
    String icon,
    String shortcut,
    BooleanSupplier active) {}
