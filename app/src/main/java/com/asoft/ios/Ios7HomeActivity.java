package com.asoft.ios;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.LinearGradient;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/** Lightweight iOS 7-inspired home screen. It is an optional Android launcher, not an iOS replacement. */
public final class Ios7HomeActivity extends Activity {
    private int dp(float n) { return Math.round(n * getResources().getDisplayMetrics().density); }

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

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(8), dp(30), dp(8), dp(18));
        root.setBackground(new SpaceWallpaper());
        setContentView(root);

        Intent query = new Intent(Intent.ACTION_MAIN);
        query.addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> apps = new ArrayList<>(getPackageManager().queryIntentActivities(query, 0));
        Collections.sort(apps, new Comparator<ResolveInfo>() {
            @Override public int compare(ResolveInfo a, ResolveInfo b) {
                return String.valueOf(a.loadLabel(getPackageManager())).compareToIgnoreCase(
                        String.valueOf(b.loadLabel(getPackageManager())));
            }
        });

        LinearLayout grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setGravity(Gravity.TOP);
        root.addView(grid, new LinearLayout.LayoutParams(-1, 0, 1));

        int limit = Math.min(apps.size(), 20);
        for (int start = 0; start < limit; start += 4) {
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            for (int j = start; j < Math.min(start + 4, limit); j++) {
                ResolveInfo info = apps.get(j);
                row.addView(makeAppCell(info), new LinearLayout.LayoutParams(0, dp(91), 1));
            }
            grid.addView(row, new LinearLayout.LayoutParams(-1, dp(91)));
        }

        LinearLayout dock = new LinearLayout(this);
        dock.setGravity(Gravity.CENTER);
        dock.setPadding(dp(4), dp(8), dp(4), dp(8));
        android.graphics.drawable.GradientDrawable glass = new android.graphics.drawable.GradientDrawable();
        glass.setColor(0x665ed7e9);
        glass.setCornerRadius(dp(25));
        dock.setBackground(glass);
        root.addView(dock, new LinearLayout.LayoutParams(-1, dp(102)));

        List<ResolveInfo> favorites = new ArrayList<>();
        addByName(favorites, apps, "phone", "dialer");
        addByName(favorites, apps, "gmail", "mail");
        addByName(favorites, apps, "chrome", "browser");
        addByName(favorites, apps, "asoftware", "a soft ware");
        for (ResolveInfo info : favorites) {
            dock.addView(makeDockCell(info), new LinearLayout.LayoutParams(0, -1, 1));
        }
    }

    private void addByName(List<ResolveInfo> out, List<ResolveInfo> apps, String first, String second) {
        for (ResolveInfo info : apps) {
            String label = String.valueOf(info.loadLabel(getPackageManager())).toLowerCase();
            if ((label.contains(first) || label.contains(second)) && !out.contains(info)) {
                out.add(info);
                return;
            }
        }
        if (out.size() < 4) {
            for (ResolveInfo info : apps) if (!out.contains(info)) { out.add(info); return; }
        }
    }

    private View makeAppCell(ResolveInfo info) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        cell.setPadding(dp(2), dp(3), dp(2), 0);
        ImageView icon = new ImageView(this);
        icon.setImageDrawable(info.loadIcon(getPackageManager()));
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        android.graphics.drawable.GradientDrawable tile = new android.graphics.drawable.GradientDrawable();
        tile.setColor(0x3327b9e9);
        tile.setCornerRadius(dp(18));
        icon.setBackground(tile);
        icon.setPadding(dp(8), dp(8), dp(8), dp(8));
        cell.addView(icon, new LinearLayout.LayoutParams(dp(62), dp(62)));
        TextView label = new TextView(this);
        label.setText(info.loadLabel(getPackageManager()));
        label.setTextColor(Color.WHITE);
        label.setTextSize(11);
        label.setGravity(Gravity.CENTER);
        label.setSingleLine(true);
        label.setShadowLayer(dp(2), 0, dp(1), 0x99000000);
        cell.addView(label, new LinearLayout.LayoutParams(-1, dp(22)));
        cell.setOnClickListener(v -> launch(info));
        return cell;
    }

    private View makeDockCell(ResolveInfo info) {
        LinearLayout cell = new LinearLayout(this);
        cell.setGravity(Gravity.CENTER);
        ImageView icon = new ImageView(this);
        icon.setImageDrawable(info.loadIcon(getPackageManager()));
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        cell.addView(icon, new LinearLayout.LayoutParams(dp(60), dp(60)));
        cell.setOnClickListener(v -> launch(info));
        return cell;
    }

    private void launch(ResolveInfo info) {
        Intent intent = getPackageManager().getLaunchIntentForPackage(info.activityInfo.packageName);
        if (intent != null) startActivity(intent);
    }

    /** Small, cached-by-View canvas wallpaper; avoids loading a large bitmap on the launcher. */
    private final class SpaceWallpaper extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        @Override public void draw(Canvas c) {
            float w = getBounds().width(), h = getBounds().height();
            paint.setShader(new LinearGradient(0, 0, w * .25f, h,
                    new int[] {0xff06172f, 0xff123b62, 0xff07162b}, null, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, paint);
            paint.setShader(new RadialGradient(w * .82f, h * .75f, w * .72f,
                    new int[] {0x9963b8d0, 0x443e7ea8, 0x00102038}, null, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, paint);
            paint.setShader(new RadialGradient(w * .15f, h * .55f, w * .55f,
                    new int[] {0x665c8bb0, 0x00203050}, null, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, paint);
            paint.setShader(null);
            for (int i = 0; i < 150; i++) {
                float x = ((i * 73) % 997) / 997f * w;
                float y = ((i * 151 + 29) % 991) / 991f * h;
                paint.setColor((i % 7 == 0) ? 0xddffffff : 0x88d9edff);
                paint.setAlpha(90 + (i * 17 % 150));
                c.drawCircle(x, y, dp((i % 9 == 0) ? 1.4f : .65f), paint);
            }
            paint.setAlpha(255);
            paint.setColor(0x3359c3df);
            c.drawOval(w * .55f, h * .50f, w * 1.12f, h * 1.08f, paint);
        }
        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); invalidateSelf(); }
        @Override public void setColorFilter(android.graphics.ColorFilter filter) { paint.setColorFilter(filter); invalidateSelf(); }
        @Override public int getOpacity() { return android.graphics.PixelFormat.OPAQUE; }
    }
}
