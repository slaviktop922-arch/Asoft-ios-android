package com.asoft.ios;

import android.app.Activity;
import android.app.role.RoleManager;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.LinearGradient;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Build;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Lightweight iOS 7-inspired Android home screen. It is an optional launcher;
 * Android remains the operating system and continues to manage apps, calls and notifications.
 */
public final class Ios7HomeActivity extends Activity {
    private static final int PAGE_SIZE = 20;
    private static final int COLUMNS = 4;
    private final List<ResolveInfo> apps = new ArrayList<>();
    private FrameLayout pageHost;
    private TextView pageDots;
    private int page;
    private float downX, downY;
    private boolean consumeSwipe;
    private boolean resumed;

    private int dp(float n) { return Math.round(n * getResources().getDisplayMetrics().density); }

    /**
     * True only when Android has actually selected this activity as its default Home app.
     * Merely installing A Soft Ware must never change the phone's navigation behavior.
     */
    static boolean isDefaultHome(android.content.Context context) {
        if (Build.VERSION.SDK_INT >= 29) {
            RoleManager roles = context.getSystemService(RoleManager.class);
            return roles != null && roles.isRoleHeld(RoleManager.ROLE_HOME);
        }
        Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
        ResolveInfo selected = context.getPackageManager().resolveActivity(home,
                android.content.pm.PackageManager.MATCH_DEFAULT_ONLY);
        return selected != null && selected.activityInfo != null
                && context.getPackageName().equals(selected.activityInfo.packageName)
                && Ios7HomeActivity.class.getName().equals(selected.activityInfo.name);
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        forwardToRunningIos7();
    }

    @Override protected void onPause() {
        resumed = false;
        super.onPause();
    }

    /**
     * While A Soft Ware is the chosen Android Home app, the running iOS 7 guest owns the visible screen.
     * When Android sends Home, this launcher brings the still-running guest viewer back instead of leaving
     * the user on MIUI or on the launcher grid. Stopping the guest returns to this launcher normally.
     */
    private void forwardToRunningIos7() {
        if (!isDefaultHome(this) || !HostedService.running(HostedSystem.IOS7)
                || HostedService.STOPPING.equals(HostedService.state(HostedSystem.IOS7))) {
            return;
        }
        pageHost.postDelayed(() -> {
            if (!resumed || isFinishing() || !isDefaultHome(this)
                    || !HostedService.running(HostedSystem.IOS7)
                    || HostedService.STOPPING.equals(HostedService.state(HostedSystem.IOS7))) {
                return;
            }
            startActivity(new Intent(this, HostedScreenActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP));
        }, 70);
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        getWindow().setStatusBarColor(0x44000000);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);

        Intent query = new Intent(Intent.ACTION_MAIN);
        query.addCategory(Intent.CATEGORY_LAUNCHER);
        apps.addAll(getPackageManager().queryIntentActivities(query, 0));
        Collections.sort(apps, new Comparator<ResolveInfo>() {
            @Override public int compare(ResolveInfo a, ResolveInfo b) {
                return String.valueOf(a.loadLabel(getPackageManager())).compareToIgnoreCase(
                        String.valueOf(b.loadLabel(getPackageManager())));
            }
        });

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(8), dp(30), dp(8), dp(18));
        root.setBackground(new SpaceWallpaper());
        setContentView(root);

        // Android's real status bar remains visible at the top, with the phone's actual time and indicators.
        pageHost = new FrameLayout(this);
        root.addView(pageHost, new LinearLayout.LayoutParams(-1, 0, 1));

        pageDots = new TextView(this);
        pageDots.setGravity(Gravity.CENTER);
        pageDots.setTextSize(14);
        pageDots.setTextColor(Color.WHITE);
        pageDots.setShadowLayer(dp(2), 0, dp(1), 0xaa000000);
        root.addView(pageDots, new LinearLayout.LayoutParams(-1, dp(28)));
        showPage(0, false);

        LinearLayout dock = new LinearLayout(this);
        dock.setGravity(Gravity.CENTER);
        dock.setPadding(dp(4), dp(7), dp(4), dp(5));
        GradientDrawable glass = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[] {0x7767d9e9, 0x6652b9da});
        glass.setCornerRadius(dp(24));
        dock.setBackground(glass);
        root.addView(dock, new LinearLayout.LayoutParams(-1, dp(91)));

        List<ResolveInfo> favorites = new ArrayList<>();
        addByName(favorites, "phone", "dialer");
        addByName(favorites, "gmail", "mail");
        addByName(favorites, "chrome", "browser");
        addByName(favorites, "asoftware", "a soft ware");
        for (ResolveInfo info : favorites) {
            dock.addView(makeDockCell(info), new LinearLayout.LayoutParams(0, -1, 1));
        }
    }

    private void addByName(List<ResolveInfo> out, String first, String second) {
        for (ResolveInfo info : apps) {
            String label = String.valueOf(info.loadLabel(getPackageManager())).toLowerCase();
            if ((label.contains(first) || label.contains(second)) && !out.contains(info)) {
                out.add(info);
                return;
            }
        }
        for (ResolveInfo info : apps) {
            if (!out.contains(info)) {
                out.add(info);
                return;
            }
        }
    }

    private LinearLayout makePage(int index) {
        LinearLayout grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setGravity(Gravity.TOP);
        int first = index * PAGE_SIZE;
        int last = Math.min(first + PAGE_SIZE, apps.size());
        for (int start = first; start < last; start += COLUMNS) {
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            for (int j = start; j < Math.min(start + COLUMNS, last); j++) {
                row.addView(makeAppCell(apps.get(j)), new LinearLayout.LayoutParams(0, dp(92), 1));
            }
            grid.addView(row, new LinearLayout.LayoutParams(-1, dp(92)));
        }
        return grid;
    }

    private void showPage(int next, boolean animate) {
        int count = Math.max(1, (apps.size() + PAGE_SIZE - 1) / PAGE_SIZE);
        page = Math.max(0, Math.min(next, count - 1));
        pageHost.removeAllViews();
        pageHost.addView(makePage(page), new FrameLayout.LayoutParams(-1, -1));
        StringBuilder dots = new StringBuilder();
        for (int i = 0; i < count; i++) {
            if (i > 0) dots.append("   ");
            dots.append(i == page ? "●" : "○");
        }
        pageDots.setText(dots.toString());
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            downX = event.getX();
            downY = event.getY();
            consumeSwipe = false;
        } else if (action == MotionEvent.ACTION_MOVE && !consumeSwipe) {
            float dx = event.getX() - downX;
            float dy = event.getY() - downY;
            if (Math.abs(dx) > dp(52) && Math.abs(dx) > Math.abs(dy) * 1.25f) {
                consumeSwipe = true;
                return true;
            }
        } else if (action == MotionEvent.ACTION_UP && consumeSwipe) {
            float dx = event.getX() - downX;
            showPage(page + (dx < 0 ? 1 : -1), true);
            consumeSwipe = false;
            return true;
        } else if (action == MotionEvent.ACTION_CANCEL) {
            boolean wasSwipe = consumeSwipe;
            consumeSwipe = false;
            if (wasSwipe) return true;
        }
        if (consumeSwipe) return true;
        return super.dispatchTouchEvent(event);
    }

    private View makeAppCell(ResolveInfo info) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        cell.setPadding(dp(2), dp(3), dp(2), 0);

        ImageView icon = new ImageView(this);
        icon.setImageDrawable(info.loadIcon(getPackageManager()));
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        icon.setBackground(null);
        cell.addView(icon, new LinearLayout.LayoutParams(dp(64), dp(64)));

        TextView label = new TextView(this);
        label.setText(info.loadLabel(getPackageManager()));
        label.setTextColor(Color.WHITE);
        label.setTextSize(11);
        label.setGravity(Gravity.CENTER);
        label.setSingleLine(true);
        label.setShadowLayer(dp(2), 0, dp(1), 0xaa000000);
        cell.addView(label, new LinearLayout.LayoutParams(-1, dp(22)));
        cell.setOnClickListener(v -> launch(info));
        return cell;
    }

    private View makeDockCell(ResolveInfo info) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.CENTER);
        ImageView icon = new ImageView(this);
        icon.setImageDrawable(info.loadIcon(getPackageManager()));
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        cell.addView(icon, new LinearLayout.LayoutParams(dp(54), dp(54)));
        TextView label = new TextView(this);
        label.setText(info.loadLabel(getPackageManager()));
        label.setTextColor(Color.WHITE);
        label.setTextSize(9);
        label.setGravity(Gravity.CENTER);
        label.setSingleLine(true);
        cell.addView(label, new LinearLayout.LayoutParams(-1, dp(18)));
        cell.setOnClickListener(v -> launch(info));
        return cell;
    }

    private void launch(ResolveInfo info) {
        Intent intent = getPackageManager().getLaunchIntentForPackage(info.activityInfo.packageName);
        if (intent != null) {
            try { startActivity(intent); }
            catch (Exception e) { Toast.makeText(this, "App could not be opened", Toast.LENGTH_SHORT).show(); }
        }
    }

    /** Static deep-space wallpaper: gradient, soft nebula glow and stars, with no animation loop. */
    private final class SpaceWallpaper extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        @Override public void draw(Canvas c) {
            float w = getBounds().width(), h = getBounds().height();
            paint.setShader(new LinearGradient(0, 0, w * .2f, h,
                    new int[] {0xff04152e, 0xff0b355a, 0xff08213e, 0xff041329},
                    new float[] {0f, .38f, .72f, 1f}, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, paint);
            paint.setShader(new RadialGradient(w * .78f, h * .68f, w * .82f,
                    new int[] {0x9950a3c5, 0x553e6f9d, 0x00304068}, null, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, paint);
            paint.setShader(new RadialGradient(w * .18f, h * .45f, w * .65f,
                    new int[] {0x775b71b7, 0x333b4d87, 0x00203050}, null, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, paint);
            paint.setShader(null);
            for (int i = 0; i < 170; i++) {
                float x = ((i * 73 + 19) % 997) / 997f * w;
                float y = ((i * 151 + 29) % 991) / 991f * h;
                paint.setColor(i % 7 == 0 ? 0xeaffffff : 0xb0dcecff);
                paint.setAlpha(95 + (i * 17 % 145));
                c.drawCircle(x, y, dp(i % 11 == 0 ? 1.25f : .6f), paint);
            }
            paint.setAlpha(255);
            paint.setColor(0x2259c3df);
            c.drawOval(w * .53f, h * .48f, w * 1.10f, h * 1.06f, paint);
            paint.setShader(null);
        }
        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); invalidateSelf(); }
        @Override public void setColorFilter(android.graphics.ColorFilter filter) { paint.setColorFilter(filter); invalidateSelf(); }
        @Override public int getOpacity() { return android.graphics.PixelFormat.OPAQUE; }
    }
}
