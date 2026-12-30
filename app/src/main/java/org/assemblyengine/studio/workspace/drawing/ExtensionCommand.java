package org.assemblyengine.studio.workspace.drawing;

import java.util.function.BooleanSupplier;
import org.jspecify.annotations.Nullable;

/// A command an extension or the drawing tools put on the toolbar.
public record ExtensionCommand(
    String id,
    String title,
    String description,
    String icon,
    @Nullable String shortcut,
    @Nullable BooleanSupplier active) {}
