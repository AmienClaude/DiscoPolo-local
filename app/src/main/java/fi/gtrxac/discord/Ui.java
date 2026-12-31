package fi.gtrxac.discord;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.bumptech.glide.Glide;

/** Small building blocks of the screens which are laid out in code. */
public class Ui {
    public static final int BLURPLE = 0xff5865f2;
    public static final int GREEN = 0xff23a55a;
    public static final int RED = 0xffda373c;

    public static int text() {
        return Settings.lightTheme ? 0xff060607 : 0xfff2f3f5;
    }

    public static int muted() {
        return Settings.lightTheme ? 0xff5c5e66 : 0xff949ba4;
    }

    public static int card() {
        return Settings.lightTheme ? 0xffebedef : 0x33ffffff & 0x26ffffff;
    }

    public static int rail() {
        return Settings.lightTheme ? 0xffe3e5e8 : 0xcc000000;
    }

    public static int bar() {
        return Settings.lightTheme ? 0xffebedef : 0xff4a0606;
    }

    public static int dp(Context c, int value) {
        return (int) (value * c.getResources().getDisplayMetrics().density + 0.5f);
    }

    public static GradientDrawable round(int color, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(radius);
        return shape;
    }

    public static LinearLayout column(Context c) {
        LinearLayout view = new LinearLayout(c);
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }

    public static LinearLayout row(Context c) {
        LinearLayout view = new LinearLayout(c);
        view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }

    public static TextView label(Context c, CharSequence value, int size, int color) {
        TextView view = new TextView(c);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setSingleLine(true);
        view.setEllipsize(TextUtils.TruncateAt.END);
        return view;
    }

    public static TextView button(Context c, CharSequence value, int color,
        View.OnClickListener listener) {
        TextView view = label(c, value, 14, 0xffffffff);
        view.setGravity(Gravity.CENTER);
        view.setBackgroundDrawable(round(color, dp(c, 8)));
        view.setPadding(dp(c, 12), dp(c, 9), dp(c, 12), dp(c, 9));
        view.setOnClickListener(listener);
        return view;
    }

    public static TextView section(Context c, CharSequence value) {
        TextView view = label(c, value.toString().toUpperCase(), 12, muted());
        view.setTypeface(null, android.graphics.Typeface.BOLD);
        view.setPadding(dp(c, 16), dp(c, 14), dp(c, 16), dp(c, 6));
        return view;
    }

    public static void avatar(Context c, ImageView view, String url) {
        if (url == null) {
            Glide.clear(view);
            view.setImageResource(R.mipmap.ic_launcher);
        }
        else if (Settings.squareAvatars) {
            view.setImageDrawable(null);
            Glide.with(c).load(url).into(view);
        }
        else {
            view.setImageDrawable(null);
            Glide.with(c).load(url).transform(new CircleTransform(c)).into(view);
        }
    }

    public static int statusColor(String status) {
        if ("online".equals(status)) return GREEN;
        if ("idle".equals(status)) return 0xfff0b232;
        if ("dnd".equals(status)) return RED;
        return 0xff80848e;
    }

    /** Avatar, name and an optional second line. */
    public static LinearLayout person(Context c, String url, String name, String detail,
        String status) {
        LinearLayout row = row(c);
        row.setPadding(dp(c, 14), dp(c, 8), dp(c, 8), dp(c, 8));

        android.widget.FrameLayout frame = new android.widget.FrameLayout(c);
        ImageView image = new ImageView(c);
        avatar(c, image, url);
        frame.addView(image, dp(c, 40), dp(c, 40));
        if (status != null) {
            View dot = new View(c);
            GradientDrawable shape = round(statusColor(status), dp(c, 7));
            shape.setStroke(dp(c, 2), 0xff000000);
            dot.setBackgroundDrawable(shape);
            frame.addView(dot, new android.widget.FrameLayout.LayoutParams(dp(c, 14), dp(c, 14),
                Gravity.RIGHT | Gravity.BOTTOM));
        }
        row.addView(frame);

        LinearLayout texts = column(c);
        texts.setPadding(dp(c, 12), 0, dp(c, 8), 0);
        texts.addView(label(c, name, 16, text()));
        if (detail != null) texts.addView(label(c, detail, 13, muted()));
        row.addView(texts, new LinearLayout.LayoutParams(0, -2, 1));
        return row;
    }
}
