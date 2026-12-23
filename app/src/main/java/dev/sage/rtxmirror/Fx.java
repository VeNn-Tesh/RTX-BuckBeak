package dev.sage.rtxmirror;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PathMeasure;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Small, calm motion for the phone app (v0.36, picked by VeNn from two "high craft transitions" reels).
 * All original code. Every effect can be switched off with Settings > Animations (pref "fx").
 */
public final class Fx {
    private Fx() {}

    static final int RED = Color.rgb(228, 38, 43);
    /** The muted red VeNn asked for: subtle, not bright. */
    static final int SOFT_RED = Color.argb(84, 228, 38, 43);

    static boolean on(Context c) { return c.getSharedPreferences("p", Context.MODE_PRIVATE).getBoolean("fx", true); }

    static float dp(Context c, float v) { return v * c.getResources().getDisplayMetrics().density; }

    static void buzz(View v) {
        try { v.performHapticFeedback(android.os.Build.VERSION.SDK_INT >= 30 ? HapticFeedbackConstants.CONFIRM : HapticFeedbackConstants.LONG_PRESS); } catch (Exception ignored) {}
    }

    // ------------------------------------------------------------------ hold to confirm
    /** A button that only acts when held: a soft red fill runs left to right, letting go early cancels. */
    public static final class HoldButton extends Button {
        public interface Hint { void tapOnly(); }
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path clip = new Path();
        private final RectF rr = new RectF();
        private float prog = 0;
        private ValueAnimator anim;
        private Runnable onConfirm;
        private Hint hint;
        private long holdMs = 1200;
        private boolean fired;

        public HoldButton(Context c) { super(c); fill.setColor(SOFT_RED); }
        public void setOnConfirm(Runnable r) { onConfirm = r; }
        public void setHint(Hint h) { hint = h; }
        public void setHoldMs(long ms) { holdMs = ms; }

        private void run(float to, long ms) {
            if (anim != null) anim.cancel();
            anim = ValueAnimator.ofFloat(prog, to);
            anim.setDuration(Math.max(1, ms));
            anim.addUpdateListener(a -> { prog = (float) a.getAnimatedValue(); invalidate(); if (prog >= 1f && !fired) confirm(); });
            anim.start();
        }

        private void confirm() {
            fired = true;
            buzz(this);
            if (onConfirm != null) onConfirm.run();
            postDelayed(() -> run(0, 350), 250);
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (!isEnabled()) return false;
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    fired = false;
                    getParent().requestDisallowInterceptTouchEvent(true);
                    setPressed(true);
                    run(1f, (long) (holdMs * (1 - prog)));
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    setPressed(false);
                    if (!fired) {
                        boolean quick = prog < 0.25f;
                        run(0, 220);
                        if (quick && hint != null && e.getActionMasked() == MotionEvent.ACTION_UP) hint.tapOnly();
                    }
                    return true;
                default: return true;
            }
        }

        @Override protected void onDraw(Canvas c) {
            if (prog > 0) {
                float r = getHeight() / 2f;
                rr.set(0, 0, getWidth(), getHeight());
                clip.reset(); clip.addRoundRect(rr, r, r, Path.Direction.CW);
                c.save(); c.clipPath(clip);
                c.drawRect(0, 0, getWidth() * prog, getHeight(), fill);
                c.restore();
            }
            super.onDraw(c);
        }
    }

    // ------------------------------------------------------------------ number odometer
    /** A value that rolls like an odometer: only the characters that change slide up, the rest stay put. */
    public static final class Odo extends TextView {
        private String prev = "", cur = "";
        private float k = 1;
        private ValueAnimator anim;
        public Odo(Context c) { super(c); }

        @Override protected void onTextChanged(CharSequence text, int start, int before, int after) {
            super.onTextChanged(text, start, before, after);
            String n = text == null ? "" : text.toString();
            if (n.equals(cur)) return;
            if (cur == null) cur = "";
            prev = cur; cur = n;
            if (prev == null || prev.isEmpty() || !on(getContext()) || !isShown()) { k = 1; return; }
            if (anim != null) anim.cancel();
            anim = ValueAnimator.ofFloat(0, 1);
            anim.setDuration(420);
            anim.setInterpolator(new DecelerateInterpolator());
            anim.addUpdateListener(a -> { k = (float) a.getAnimatedValue(); invalidate(); });
            anim.start();
        }

        @Override protected void onDraw(Canvas c) {
            if (k >= 1 || getLayout() == null || getLineCount() > 1) { super.onDraw(c); return; }
            Paint p = getPaint();
            p.setColor(getCurrentTextColor());
            int base = getBaseline();
            float lh = getLineHeight();
            float x0 = getPaddingLeft();
            c.save();
            c.clipRect(0, getPaddingTop(), getWidth(), getHeight() - getPaddingBottom());
            boolean perChar = prev.length() == cur.length();
            if (!perChar) {
                int a = p.getAlpha();
                p.setAlpha((int) (a * (1 - k))); c.drawText(prev, x0, base - k * lh, p);
                p.setAlpha((int) (a * k)); c.drawText(cur, x0, base + (1 - k) * lh, p);
                p.setAlpha(a);
            } else {
                int a = p.getAlpha();
                for (int i = 0; i < cur.length(); i++) {
                    float x = x0 + p.measureText(cur, 0, i);
                    char o = prev.charAt(i), n = cur.charAt(i);
                    if (o == n) { p.setAlpha(a); c.drawText(String.valueOf(n), x, base, p); continue; }
                    // characters further right roll a touch later, like a real drum
                    float d = Math.min(1, Math.max(0, k * 1.25f - 0.25f * i / Math.max(1, cur.length())));
                    p.setAlpha((int) (a * (1 - d))); c.drawText(String.valueOf(o), x, base - d * lh, p);
                    p.setAlpha((int) (a * d)); c.drawText(String.valueOf(n), x, base + (1 - d) * lh, p);
                }
                p.setAlpha(a);
            }
            c.restore();
        }
    }

    // ------------------------------------------------------------------ tap pill glide
    /** A row of tabs with one rounded pill that glides to the tab you tap. */
    public static final class Pills extends FrameLayout {
        public interface Pick { void picked(int i); }
        public final Button[] tabs;
        private final View pill;
        private int sel = 0;
        private int on;
        private final int off;

        public Pills(Context c, String[] names, int pillColor, int textOn, int textOff, Pick cb) {
            super(c);
            on = textOn; off = textOff;
            pill = new View(c);
            GradientDrawable g = new GradientDrawable(); g.setColor(pillColor); g.setCornerRadius(dp(c, 18));
            pill.setBackground(g);
            addView(pill, new LayoutParams(0, 0));
            LinearLayout row = new LinearLayout(c);
            addView(row, new LayoutParams(-1, -2));
            tabs = new Button[names.length];
            for (int i = 0; i < names.length; i++) {
                final int k = i;
                Button b = new Button(c);
                b.setText(names[i]); b.setAllCaps(false); b.setTextSize(13);
                b.setBackgroundColor(Color.TRANSPARENT);
                b.setStateListAnimator(null);
                b.setOnClickListener(v -> { select(k, true); cb.picked(k); });
                row.addView(b, new LinearLayout.LayoutParams(0, -2, 1f));
                tabs[i] = b;
            }
            addOnLayoutChangeListener((v, l, t, r, bt, ol, ot, or, ob) -> place(false));
            colour();
        }

        public void setColors(int pillColor, int textOn) {
            on = textOn;
            if (pill.getBackground() instanceof GradientDrawable) {
                ((GradientDrawable) pill.getBackground()).setColor(pillColor);
            }
            colour();
        }

        public void select(int i, boolean animate) { sel = i; place(animate && on(getContext())); colour(); }

        private void colour() {
            for (int i = 0; i < tabs.length; i++) {
                tabs[i].setTextColor(i == sel ? on : off);
                tabs[i].setTypeface(null, i == sel ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
            }
        }

        private void place(boolean animate) {
            Button b = tabs[sel];
            if (b.getWidth() == 0) return;
            int w = b.getWidth(), hh = b.getHeight();
            ViewGroup.LayoutParams lp = pill.getLayoutParams();
            if (lp.width != w || lp.height != hh) { lp.width = w; lp.height = hh; pill.setLayoutParams(lp); }
            pill.setTranslationY(b.getTop());
            float x = b.getLeft();
            if (animate) pill.animate().translationX(x).setDuration(260).setInterpolator(new OvershootInterpolator(0.8f)).start();
            else pill.setTranslationX(x);
        }
    }

    // ------------------------------------------------------------------ toggle squash
    /** Gives every on/off toggle under root a soft squash when pressed and a little pop when it changes. */
    static void squashAll(View root) {
        if (root instanceof CompoundButton) { squash((CompoundButton) root); return; }
        if (root instanceof ViewGroup) { ViewGroup g = (ViewGroup) root; for (int i = 0; i < g.getChildCount(); i++) squashAll(g.getChildAt(i)); }
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    static void squash(CompoundButton b) {
        if (b.getTag(R_SQUASH) != null) return;
        b.setTag(R_SQUASH, Boolean.TRUE);
        b.setPivotX(0);
        b.setOnTouchListener((v, e) -> {
            if (!on(v.getContext())) return false;
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) v.animate().scaleX(0.95f).scaleY(0.9f).setDuration(90).start();
            else if (e.getActionMasked() == MotionEvent.ACTION_UP || e.getActionMasked() == MotionEvent.ACTION_CANCEL)
                v.animate().scaleX(1f).scaleY(1f).setDuration(320).setInterpolator(new OvershootInterpolator(3f)).start();
            return false;
        });
    }
    private static final int R_SQUASH = 0x7f0f1001, R_TEXT = 0x7f0f1002;

    // ------------------------------------------------------------------ button to progress + checkmark draw
    /** Turns a button into a progress bar while work runs. Call done() when it finishes. */
    static void busy(Button b, String working) {
        if (b.getTag(R_TEXT) == null) b.setTag(R_TEXT, b.getText().toString());
        b.setText(working);
        b.setEnabled(false);
        Sweep s = new Sweep(b);
        b.setForeground(s);
        s.start();
    }

    /** Ends busy(): draws a checkmark (or a cross if it failed), then puts the button back. */
    static void done(Button b, boolean ok, String label) {
        Drawable f = b.getForeground();
        if (f instanceof Sweep) ((Sweep) f).stop();
        Check ck = new Check(b, ok);
        b.setForeground(ck);
        b.setText(label);
        ck.start();
        buzz(b);
        b.postDelayed(() -> {
            Object t = b.getTag(R_TEXT);
            if (t != null) b.setText((String) t);
            b.setTag(R_TEXT, null);
            b.setForeground(null);
            b.setEnabled(true);
        }, 1800);
    }

    /** A soft light band that sweeps across the button again and again. */
    static final class Sweep extends Drawable {
        private final View host; private float k; private ValueAnimator a;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG); private final Path clip = new Path(); private final RectF r = new RectF();
        Sweep(View v) { host = v; p.setColor(Color.argb(60, 255, 255, 255)); }
        void start() {
            a = ValueAnimator.ofFloat(0, 1); a.setDuration(1100); a.setRepeatCount(ValueAnimator.INFINITE);
            a.addUpdateListener(x -> { k = (float) x.getAnimatedValue(); invalidateSelf(); host.invalidate(); });
            a.start();
        }
        void stop() { if (a != null) a.cancel(); }
        @Override public void draw(Canvas c) {
            android.graphics.Rect b = getBounds();
            float rad = b.height() / 2f;
            r.set(b); clip.reset(); clip.addRoundRect(r, rad, rad, Path.Direction.CW);
            c.save(); c.clipPath(clip);
            float w = b.width() * 0.35f, x = b.left - w + (b.width() + w) * k;
            c.drawRect(x, b.top, x + w, b.bottom, p);
            c.restore();
        }
        @Override public void setAlpha(int i) {}
        @Override public void setColorFilter(ColorFilter cf) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    /** A checkmark (or a cross) that draws itself stroke by stroke near the left edge of the button. */
    static final class Check extends Drawable {
        private final View host; private final boolean ok; private float k;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG); private final Path path = new Path(), part = new Path();
        Check(View v, boolean ok) {
            host = v; this.ok = ok;
            p.setStyle(Paint.Style.STROKE); p.setStrokeCap(Paint.Cap.ROUND); p.setStrokeJoin(Paint.Join.ROUND);
            p.setStrokeWidth(dp(v.getContext(), 3)); p.setColor(ok ? Color.rgb(90, 220, 120) : Color.rgb(255, 120, 120));
        }
        void start() {
            ValueAnimator a = ValueAnimator.ofFloat(0, 1); a.setDuration(420); a.setInterpolator(new DecelerateInterpolator());
            a.addUpdateListener(x -> { k = (float) x.getAnimatedValue(); invalidateSelf(); host.invalidate(); });
            a.start();
        }
        @Override public void draw(Canvas c) {
            android.graphics.Rect b = getBounds();
            float s = b.height() * 0.34f, cx = b.left + b.height() * 0.55f, cy = b.centerY();
            path.reset();
            if (ok) { path.moveTo(cx - s * 0.6f, cy); path.lineTo(cx - s * 0.15f, cy + s * 0.45f); path.lineTo(cx + s * 0.7f, cy - s * 0.5f); }
            else { path.moveTo(cx - s * 0.5f, cy - s * 0.5f); path.lineTo(cx + s * 0.5f, cy + s * 0.5f); path.moveTo(cx + s * 0.5f, cy - s * 0.5f); path.lineTo(cx - s * 0.5f, cy + s * 0.5f); }
            PathMeasure pm = new PathMeasure(path, false);
            part.reset();
            float total = 0; do { total += pm.getLength(); } while (pm.nextContour());
            pm = new PathMeasure(path, false);
            float left = total * k;
            do { float L = pm.getLength(); pm.getSegment(0, Math.min(L, left), part, true); left -= L; } while (left > 0 && pm.nextContour());
            c.drawPath(part, p);
        }
        @Override public void setAlpha(int i) {}
        @Override public void setColorFilter(ColorFilter cf) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    // ------------------------------------------------------------------ skeleton handoff
    /** Grey placeholder rows that gently pulse while results load; fade them out when the real rows arrive. */
    static LinearLayout skeleton(Context c, int rows, int colour) {
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        for (int i = 0; i < rows; i++) {
            LinearLayout r = new LinearLayout(c); r.setOrientation(LinearLayout.VERTICAL);
            r.setPadding(0, (int) dp(c, 8), 0, (int) dp(c, 8));
            for (int j = 0; j < 2; j++) {
                View bar = new View(c);
                GradientDrawable g = new GradientDrawable(); g.setColor(colour); g.setCornerRadius(dp(c, 6));
                bar.setBackground(g);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(j == 0 ? -1 : (int) dp(c, 140 + 30 * (i % 2)), (int) dp(c, j == 0 ? 16 : 11));
                if (j == 0) lp.rightMargin = (int) dp(c, 40 + 25 * i);
                lp.topMargin = (int) dp(c, j == 0 ? 0 : 6);
                r.addView(bar, lp);
            }
            box.addView(r);
        }
        ValueAnimator a = ValueAnimator.ofFloat(0.45f, 1f);
        a.setDuration(700); a.setRepeatMode(ValueAnimator.REVERSE); a.setRepeatCount(ValueAnimator.INFINITE);
        a.addUpdateListener(x -> box.setAlpha((float) x.getAnimatedValue()));
        box.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) { a.start(); }
            @Override public void onViewDetachedFromWindow(View v) { a.cancel(); }
        });
        return box;
    }

    /** Fades rows in one after another (used after a skeleton, and for new alerts). */
    static void stagger(ViewGroup g, int from) {
        for (int i = from; i < g.getChildCount(); i++) appear(g.getChildAt(i), (i - from) * 60L);
    }

    static void appear(View v, long delay) {
        if (!on(v.getContext())) return;
        v.setAlpha(0); v.setTranslationY(dp(v.getContext(), 10));
        v.animate().alpha(1).translationY(0).setStartDelay(delay).setDuration(260).setInterpolator(new DecelerateInterpolator()).start();
    }

    // ------------------------------------------------------------------ delete collapse
    /** Slides a row away, then closes the gap smoothly, then runs after. */
    static void collapse(View v, boolean left, Runnable after) {
        if (!on(v.getContext())) { if (after != null) after.run(); return; }
        v.animate().translationX(left ? -v.getWidth() : v.getWidth()).alpha(0).setDuration(200).setListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator an) {
                v.animate().setListener(null);
                int h = v.getHeight();
                ValueAnimator a = ValueAnimator.ofInt(h, 0);
                a.setDuration(220);
                a.addUpdateListener(x -> { ViewGroup.LayoutParams lp = v.getLayoutParams(); lp.height = (int) x.getAnimatedValue(); v.setLayoutParams(lp); });
                a.addListener(new AnimatorListenerAdapter() { @Override public void onAnimationEnd(Animator q) { if (after != null) after.run(); } });
                a.start();
            }
        }).start();
    }

    // ------------------------------------------------------------------ swipe actions
    public interface Swiped { void swiped(boolean left); }

    private static java.lang.ref.WeakReference<View> openRow = new java.lang.ref.WeakReference<>(null);

    static void closeRow(View v, View under) {
        v.animate().translationX(0).setDuration(200).withEndAction(() -> { if (under != null) under.setAlpha(0); }).start();
        v.setTag(R_OPEN, null);
        if (openRow.get() == v) openRow = new java.lang.ref.WeakReference<>(null);
    }
    private static final int R_OPEN = 0x7f0b0037;

    /**
     * Swipe a row sideways. Left only OPENS it to show a red Delete button, which must be tapped to delete.
     * Right swipe is the harmless action (rename). The swipe must be clearly sideways, so scrolling never triggers it.
     */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    static View.OnTouchListener swipe(View row, View under, Runnable tap, Swiped cb) {
        final int slop = ViewConfiguration.get(row.getContext()).getScaledTouchSlop() * 2;
        final float reveal = dp(row.getContext(), 104);
        final float[] st = new float[4]; // downX, downY, dragging(0 none,1 drag,2 vertical), startTx
        if (under instanceof SwipeUnder) ((SwipeUnder) under).onDelete(v -> { buzz(v); closeRow(row, under); cb.swiped(true); });
        View.OnTouchListener l = (v, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: st[0] = e.getRawX(); st[1] = e.getRawY(); st[2] = 0; st[3] = v.getTranslationX(); v.setPressed(true); return true;
                case MotionEvent.ACTION_MOVE: {
                    float dx = e.getRawX() - st[0], dy = e.getRawY() - st[1];
                    if (st[2] == 0 && Math.abs(dy) > slop / 2f && Math.abs(dy) * 1.2f > Math.abs(dx)) { st[2] = 2; v.setPressed(false); return false; }
                    if (st[2] == 0 && Math.abs(dx) > slop && Math.abs(dx) > Math.abs(dy) * 2.2f) {
                        st[2] = 1; v.getParent().requestDisallowInterceptTouchEvent(true); v.setPressed(false);
                        View o = openRow.get(); if (o != null && o != v) o.animate().translationX(0).setDuration(180).start();
                    }
                    if (st[2] == 1) {
                        float tx = Math.max(-reveal * 1.3f, st[3] + dx);
                        v.setTranslationX(tx);
                        if (under != null) { under.setAlpha(Math.min(1, Math.abs(tx) / (reveal * 0.6f))); if (under instanceof SwipeUnder) ((SwipeUnder) under).side(tx < 0); }
                    }
                    return st[2] != 2;
                }
                case MotionEvent.ACTION_UP: {
                    v.setPressed(false);
                    if (st[2] == 0) {
                        if (v.getTag(R_OPEN) != null) { closeRow(v, under); return true; }
                        if (tap != null) tap.run(); return true;
                    }
                    if (st[2] == 2) return false;
                    float tx = v.getTranslationX();
                    if (tx < -reveal * 0.5f) {
                        v.animate().translationX(-reveal).setDuration(200).setInterpolator(new DecelerateInterpolator()).start();
                        if (under != null) under.setAlpha(1);
                        v.setTag(R_OPEN, Boolean.TRUE); openRow = new java.lang.ref.WeakReference<>(v);
                        buzz(v);
                    } else if (tx > v.getWidth() * 0.35f) { buzz(v); v.animate().translationX(0).setDuration(220).start(); if (under != null) under.animate().alpha(0).setDuration(220).start(); cb.swiped(false); }
                    else closeRow(v, under);
                    return true;
                }
                case MotionEvent.ACTION_CANCEL:
                    v.setPressed(false);
                    if (v.getTag(R_OPEN) == null) closeRow(v, under);
                    return true;
            }
            return false;
        };
        row.setOnTouchListener(l);
        return l;
    }

    /** The layer behind a swipeable row: a red Delete button on the right (tap it), blue rename hint on the left. */
    public static final class SwipeUnder extends FrameLayout {
        private final TextView l, r;
        public SwipeUnder(Context c, String leftLabel, String rightLabel) {
            super(c);
            l = new TextView(c); r = new TextView(c);
            for (TextView t : new TextView[]{l, r}) { t.setTextColor(Color.WHITE); t.setTextSize(15); t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD); t.setPadding((int) dp(c, 22), 0, (int) dp(c, 22), 0); }
            r.setText(leftLabel); l.setText(rightLabel);
            addView(l, new LayoutParams(-2, -1, Gravity.START | Gravity.CENTER_VERTICAL));
            addView(r, new LayoutParams((int) dp(c, 104), -1, Gravity.END | Gravity.CENTER_VERTICAL));
            l.setGravity(Gravity.CENTER_VERTICAL); r.setGravity(Gravity.CENTER);
            GradientDrawable rb = new GradientDrawable(); rb.setCornerRadius(dp(c, 20)); rb.setColor(Color.rgb(200, 36, 44));
            r.setBackground(rb);
            setAlpha(0);
            side(true);
        }
        void onDelete(View.OnClickListener cl) { r.setOnClickListener(cl); }
        void side(boolean left) {
            GradientDrawable g = new GradientDrawable(); g.setCornerRadius(dp(getContext(), 20));
            g.setColor(left ? Color.rgb(60, 20, 24) : Color.rgb(24, 92, 214));
            setBackground(g);
            r.setVisibility(left ? VISIBLE : INVISIBLE); l.setVisibility(left ? INVISIBLE : VISIBLE);
        }
    }

    // ------------------------------------------------------------------ toast stack
    /** In-app notes that stack at the top of the screen, newest at the bottom of the stack, each with an optional action. */
    public static final class ToastStack extends LinearLayout {
        private final int bg, fg;
        public ToastStack(Context c, int bg, int fg) {
            super(c); this.bg = bg; this.fg = fg;
            setOrientation(VERTICAL);
            setPadding((int) dp(c, 12), (int) dp(c, 8), (int) dp(c, 12), 0);
            setClipChildren(false);
            android.animation.LayoutTransition lt = new android.animation.LayoutTransition();
            lt.setDuration(220);
            setLayoutTransition(lt);
        }

        public void show(String text) { show(text, null, null); }

        public void show(String text, String action, Runnable act) {
            Context c = getContext();
            while (getChildCount() >= 3) removeViewAt(0);
            LinearLayout card = new LinearLayout(c);
            card.setGravity(Gravity.CENTER_VERTICAL);
            int pad = (int) dp(c, 14);
            card.setPadding(pad, (int) dp(c, 11), pad, (int) dp(c, 11));
            GradientDrawable g = new GradientDrawable(); g.setColor(bg); g.setCornerRadius(dp(c, 16)); g.setStroke((int) dp(c, 1), Color.argb(50, 255, 255, 255));
            card.setBackground(g);
            card.setElevation(dp(c, 6));
            TextView t = new TextView(c); t.setText(text); t.setTextColor(fg); t.setTextSize(14);
            card.addView(t, new LayoutParams(0, -2, 1f));
            if (action != null) {
                card.setOrientation(VERTICAL);
                card.setGravity(Gravity.CENTER_HORIZONTAL);
                t.setTextSize(15);
                card.updateViewLayout(t, new LayoutParams(-1, -2));
                TextView a = new TextView(c); a.setText(action.toUpperCase(java.util.Locale.ROOT)); a.setTextColor(Color.WHITE); a.setTextSize(17);
                a.setTypeface(android.graphics.Typeface.DEFAULT_BOLD); a.setGravity(Gravity.CENTER);
                GradientDrawable ab = new GradientDrawable(); ab.setColor(Color.rgb(24, 92, 214)); ab.setCornerRadius(dp(c, 12)); a.setBackground(ab);
                a.setOnClickListener(v -> { if (act != null) act.run(); dismiss(card); });
                LayoutParams alp = new LayoutParams(-1, (int) dp(c, 52)); alp.topMargin = (int) dp(c, 10);
                card.addView(a, alp);
            }
            card.setOnClickListener(v -> dismiss(card));
            LayoutParams lp = new LayoutParams(-1, -2); lp.topMargin = (int) dp(c, 6);
            addView(card, lp);
            if (on(c)) { card.setTranslationY(-dp(c, 24)); card.setAlpha(0); card.animate().translationY(0).alpha(1).setDuration(240).setInterpolator(new DecelerateInterpolator()).start(); }
            long life = action != null ? 8000 : Math.min(6000, 2600 + text.length() * 35L);
            card.postDelayed(() -> dismiss(card), life);
        }

        private void dismiss(View card) {
            if (card.getParent() != this) return;
            card.animate().alpha(0).translationY(-dp(getContext(), 16)).setDuration(180).withEndAction(() -> removeView(card)).start();
        }
    }
}
