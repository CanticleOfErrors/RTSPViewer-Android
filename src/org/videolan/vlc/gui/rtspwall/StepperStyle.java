package org.videolan.vlc.gui.rtspwall;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.view.View;

/** Small native drawables shared by the stepper and stream editor. */
final class StepperStyle {
    static final int ACCENT = 0xffffbd8a, PANEL = 0xff222622, CONTROL = 0xff303630;
    static final int BORDER = 0xff555e54, TEXT = 0xffeff1e9, MUTED = 0xffc1c8bc;
    private StepperStyle() {}

    static int dp(Context context, int size) {
        return Math.round(context.getResources().getDisplayMetrics().density * size);
    }

    private static GradientDrawable shape(Context context, int color, int radius, int stroke) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(context, radius));
        if (stroke != 0) shape.setStroke(dp(context, 1), stroke);
        return shape;
    }

    static void surface(View view, int color, int radius, int border) {
        Context context = view.getContext();
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_pressed},
                shape(context, color == ACCENT ? 0xffeaa373 : 0xff424b41, radius, ACCENT));
        states.addState(new int[]{android.R.attr.state_focused}, shape(context, color, radius, ACCENT));
        states.addState(new int[]{}, shape(context, color, radius, border));
        view.setBackground(states);
    }
}
