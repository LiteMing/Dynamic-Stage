package vibe.liteming.dynamicstage.client.director;

import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * Isolated reflection adapter for the soft-dependency ApricityUI DOM & Event API.
 * Uses the verified ApricityUI 1.3.x method/field signatures and provides focus-safe hydration,
 * wheel/mouse-button inspection, and auto-apply form bindings.
 */
final class AuiDomAdapter {

    private static final Logger LOGGER = LoggerFactory.getLogger(AuiDomAdapter.class);

    private static boolean initialized;
    private static boolean available;

    static Method docGetElementById;
    static Method docCreateElement;
    static Method docAddEventListener;
    static Method docGetFocusedElement;
    static Method docSetFocusedElement;
    static Method docClearAllTextSelections;
    static Method elSetTextContent;
    static Method elSetAttribute;
    static Method elGetAttribute;
    static Method elGetValue;
    static Method elSetValue;
    static Method elAppendChild;
    static Method elRemoveChild;
    static Method elGetChildren;
    static Method elSetInlineStyleProperty;
    static Method elAddEventListener;
    static Method elGetBoundingClientRect;
    static Field elTagNameField;
    static Field domRectLeftField;
    static Field domRectWidthField;
    static Field eventTargetField;
    static Method eventPreventDefault;
    static Field mouseEventClientXField;
    static Field mouseEventDeltaYField;
    static Field mouseEventScrollDeltaField;
    static Field mouseEventButtonField;
    static Field mouseEventCtrlField;
    static Field mouseEventShiftField;
    static Field keyEventKeyCodeField;

    private AuiDomAdapter() {
    }

    static boolean ensureAvailable() {
        if (initialized) {
            return available;
        }
        initialized = true;
        try {
            Class<?> docCls = Class.forName("com.sighs.apricityui.init.Document");
            Class<?> elCls = Class.forName("com.sighs.apricityui.init.Element");

            docGetElementById = docCls.getMethod("getElementById", String.class);
            docCreateElement = docCls.getMethod("createElement", String.class);
            try { docAddEventListener = docCls.getMethod("addEventListener", String.class, Consumer.class); } catch (Throwable ignored) {}
            try { docGetFocusedElement = docCls.getMethod("getFocusedElement"); } catch (Throwable ignored) {}
            try { docSetFocusedElement = docCls.getMethod("setFocusedElement", elCls); } catch (Throwable ignored) {}
            try { docClearAllTextSelections = docCls.getMethod("clearAllTextSelections"); } catch (Throwable ignored) {}

            elSetTextContent = elCls.getMethod("setTextContent", String.class);
            elSetAttribute = elCls.getMethod("setAttribute", String.class, String.class);
            try { elGetAttribute = elCls.getMethod("getAttribute", String.class); } catch (Throwable ignored) {}
            elGetValue = elCls.getMethod("getValue");
            elSetValue = elCls.getMethod("setValue", String.class);
            elAppendChild = elCls.getMethod("appendChild", elCls);
            elRemoveChild = elCls.getMethod("removeChild", elCls);
            elGetChildren = elCls.getMethod("getChildren");
            elSetInlineStyleProperty = elCls.getMethod("setInlineStyleProperty", String.class, String.class);
            elAddEventListener = elCls.getMethod("addEventListener", String.class, Consumer.class);
            try { elTagNameField = elCls.getField("tagName"); } catch (Throwable ignored) {}

            try {
                elGetBoundingClientRect = elCls.getMethod("getBoundingClientRect");
                Class<?> rectCls = Class.forName("com.sighs.apricityui.init.Element$DOMRect");
                domRectLeftField = rectCls.getField("left");
                domRectWidthField = rectCls.getField("width");
            } catch (Throwable ignored) {}

            try {
                Class<?> evCls = Class.forName("com.sighs.apricityui.event.Event");
                eventPreventDefault = evCls.getMethod("preventDefault");
                eventTargetField = evCls.getField("target");
            } catch (Throwable ignored) {}

            try {
                Class<?> meCls = Class.forName("com.sighs.apricityui.event.MouseEvent");
                mouseEventClientXField = meCls.getField("clientX");
                mouseEventDeltaYField = meCls.getField("deltaY");
                mouseEventScrollDeltaField = meCls.getField("scrollDelta");
                mouseEventButtonField = meCls.getField("button");
                mouseEventCtrlField = meCls.getField("controlKey");
                mouseEventShiftField = meCls.getField("shiftKey");
            } catch (Throwable ignored) {}

            try {
                Class<?> keCls = Class.forName("com.sighs.apricityui.event.KeyEvent");
                keyEventKeyCodeField = keCls.getField("keyCode");
            } catch (Throwable ignored) {}

            available = true;
        } catch (Throwable t) {
            available = false;
            LOGGER.debug("AuiDomAdapter unavailable: {}", t.getMessage());
        }
        return available;
    }

    @Nullable
    static Object byId(Object doc, String id) {
        if (!ensureAvailable() || doc == null) return null;
        try {
            return docGetElementById.invoke(doc, id);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static boolean isFocused(Object doc, @Nullable Object el) {
        if (!ensureAvailable() || doc == null || el == null || docGetFocusedElement == null) return false;
        try {
            return docGetFocusedElement.invoke(doc) == el;
        } catch (Throwable ignored) {
            return false;
        }
    }

    static void clearFocused(Object doc) {
        if (!ensureAvailable() || doc == null || docSetFocusedElement == null) return;
        try {
            docSetFocusedElement.invoke(doc, new Object[]{null});
        } catch (Throwable ignored) {}
    }

    static void clearTextSelections(@Nullable Object doc) {
        if (!ensureAvailable() || doc == null || docClearAllTextSelections == null) return;
        try {
            docClearAllTextSelections.invoke(doc);
        } catch (Throwable ignored) {}
    }

    static void setValFocusSafe(Object doc, String id, String val) {
        Object el = byId(doc, id);
        if (el == null || isFocused(doc, el)) return;
        try {
            elSetValue.invoke(el, val == null ? "" : val);
        } catch (Throwable ignored) {}
    }

    /** Binds auto-apply on both {@code change} and Enter keydown for an input or select control. */
    static void bindAutoApply(Object doc, String id, Runnable onApply) {
        Object el = byId(doc, id);
        if (el == null || elAddEventListener == null) return;
        try {
            Consumer<Object> changeListener = ev -> safeRun("change:" + id, onApply);
            elAddEventListener.invoke(el, "change", changeListener);
            Consumer<Object> enterListener = ev -> {
                if (keyEventKeyCodeField != null) {
                    try {
                        int code = keyEventKeyCodeField.getInt(ev);
                        if (code == GLFW.GLFW_KEY_ENTER || code == GLFW.GLFW_KEY_KP_ENTER) {
                            clearFocused(doc);
                            safeRun("enter:" + id, onApply);
                        }
                    } catch (Throwable ignored) {}
                }
            };
            elAddEventListener.invoke(el, "keydown", enterListener);
        } catch (Throwable t) {
            LOGGER.warn("Failed to bind auto-apply on '{}': {}", id, t.getMessage());
        }
    }

    static void bindAutoApplyAll(Object doc, Runnable onApply, String... ids) {
        for (String id : ids) {
            bindAutoApply(doc, id, onApply);
        }
    }

    @Nullable
    static Object eventTarget(@Nullable Object event) {
        if (!ensureAvailable() || event == null || eventTargetField == null) return null;
        try {
            return eventTargetField.get(event);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static double clientX(@Nullable Object mouseEvent) {
        if (!ensureAvailable() || mouseEvent == null || mouseEventClientXField == null) return Double.NaN;
        try {
            return mouseEventClientXField.getDouble(mouseEvent);
        } catch (Throwable ignored) {
            return Double.NaN;
        }
    }

    static double wheelDeltaY(@Nullable Object mouseEvent) {
        if (!ensureAvailable() || mouseEvent == null) return 0.0D;
        try {
            double d = mouseEventDeltaYField != null ? mouseEventDeltaYField.getDouble(mouseEvent) : 0.0D;
            if (Math.abs(d) > 1e-6D) return d;
            return mouseEventScrollDeltaField != null ? mouseEventScrollDeltaField.getDouble(mouseEvent) : 0.0D;
        } catch (Throwable ignored) {
            return 0.0D;
        }
    }

    static int mouseButton(@Nullable Object mouseEvent) {
        if (!ensureAvailable() || mouseEvent == null || mouseEventButtonField == null) return -1;
        try {
            return mouseEventButtonField.getInt(mouseEvent);
        } catch (Throwable ignored) {
            return -1;
        }
    }

    static boolean mouseCtrl(@Nullable Object mouseEvent) {
        if (!ensureAvailable() || mouseEvent == null || mouseEventCtrlField == null) return false;
        try {
            return mouseEventCtrlField.getBoolean(mouseEvent);
        } catch (Throwable ignored) {
            return false;
        }
    }

    static boolean mouseShift(@Nullable Object mouseEvent) {
        if (!ensureAvailable() || mouseEvent == null || mouseEventShiftField == null) return false;
        try {
            return mouseEventShiftField.getBoolean(mouseEvent);
        } catch (Throwable ignored) {
            return false;
        }
    }

    static void preventDefault(@Nullable Object event) {
        if (!ensureAvailable() || event == null || eventPreventDefault == null) return;
        try {
            eventPreventDefault.invoke(event);
        } catch (Throwable ignored) {}
    }

    @Nullable
    static Rect boundingRect(@Nullable Object el) {
        if (!ensureAvailable() || el == null || elGetBoundingClientRect == null
                || domRectLeftField == null || domRectWidthField == null) {
            return null;
        }
        try {
            Object r = elGetBoundingClientRect.invoke(el);
            if (r == null) return null;
            return new Rect(domRectLeftField.getDouble(r), domRectWidthField.getDouble(r));
        } catch (Throwable ignored) {
            return null;
        }
    }

    record Rect(double left, double width) {
        double fractionX(double clientX) {
            if (!Double.isFinite(width) || width < 8.0D) return 0.0D;
            return Math.max(0.0D, Math.min(1.0D, (clientX - left) / width));
        }
    }

    @SuppressWarnings("unchecked")
    static void clearChildren(Object el) throws Exception {
        if (!ensureAvailable() || el == null) return;
        Object raw = elGetChildren.invoke(el);
        if (raw instanceof List<?> list) {
            for (Object child : List.copyOf(list)) {
                elRemoveChild.invoke(el, child);
            }
        }
    }

    private static void safeRun(String label, Runnable r) {
        try {
            r.run();
        } catch (Throwable t) {
            LOGGER.error("Director Studio auto-apply '{}' failed", label, t);
        }
    }
}
