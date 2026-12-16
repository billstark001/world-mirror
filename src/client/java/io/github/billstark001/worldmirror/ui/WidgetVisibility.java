package io.github.billstark001.worldmirror.ui;

import net.minecraft.client.gui.components.AbstractWidget;

/** Native widget visibility access across the public-field and encapsulated APIs. */
public final class WidgetVisibility {
    private WidgetVisibility() {}

    public static boolean get(AbstractWidget widget) {
#if MC_VERSION >= 260400
        return widget.isVisible();
#else
        return widget.visible;
#endif
    }

    public static void set(AbstractWidget widget, boolean visible) {
#if MC_VERSION >= 260400
        widget.setVisible(visible);
#else
        widget.visible = visible;
#endif
    }
}
