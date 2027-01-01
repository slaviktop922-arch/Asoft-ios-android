package com.asoft.ios;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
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

/** A lightweight, optional iOS 7-inspired Android home screen. Android remains the underlying operating system. */
public final class Ios7HomeActivity extends Activity {
    private int dp(float n) { return Math.round(n * getResources().getDisplayMetrics().density); }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        getWindow().setStatusBarColor(0x33000000);
        getWindow().setNavigationBarColor(0x44000000);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[] {0xff36b8df, 0xff6d8fe7, 0xffb36bd6, 0xffe88aa7});
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(14), dp(42), dp(14), dp(18));
        root.setBackground(bg);
        setContentView(root);

        TextView date = new TextView(this);
        date.setText(android.text.format.DateFormat.format("EEEE, d MMMM", System.currentTimeMillis()));
        date.setTextColor(Color.WHITE);
        date.setTextSize(18);
        date.setGravity(Gravity.CENTER);
        root.addView(date, new LinearLayout.LayoutParams(-1, dp(48)));

        LinearLayout grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(-1, 0, 1);
        gp.topMargin = dp(22);
        root.addView(grid, gp);

        Intent query = new Intent(Intent.ACTION_MAIN);
        query.addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> apps = new ArrayList<>(getPackageManager().queryIntentActivities(query, 0));
        Collections.sort(apps, new Comparator<ResolveInfo>() {
            @Override public int compare(ResolveInfo a, ResolveInfo b) {
                return String.valueOf(a.loadLabel(getPackageManager())).compareToIgnoreCase(
                        String.valueOf(b.loadLabel(getPackageManager())));
            }
        });
        int limit = Math.min(apps.size(), 20);
        for (int start = 0; start < limit; start += 4) {
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER);
            for (int j = start; j < Math.min(start + 4, limit); j++) {
                final ResolveInfo info = apps.get(j);
                LinearLayout cell = new LinearLayout(this);
                cell.setOrientation(LinearLayout.VERTICAL);
                cell.setGravity(Gravity.CENTER);
                cell.setPadding(dp(3), dp(5), dp(3), dp(12));
                ImageView icon = new ImageView(this);
                icon.setImageDrawable(info.loadIcon(getPackageManager()));
                icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
                GradientDrawable tile = new GradientDrawable();
                tile.setColor(0x44ffffff);
                tile.setCornerRadius(dp(13));
                icon.setBackground(tile);
                icon.setPadding(dp(7), dp(7), dp(7), dp(7));
                cell.addView(icon, new LinearLayout.LayoutParams(dp(54), dp(54)));
                TextView label = new TextView(this);
                label.setText(info.loadLabel(getPackageManager()));
                label.setTextColor(Color.WHITE);
                label.setTextSize(11);
                label.setGravity(Gravity.CENTER);
                label.setMaxLines(1);
                cell.addView(label, new LinearLayout.LayoutParams(-1, -2));
                cell.setOnClickListener(v -> {
                    Intent launch = getPackageManager().getLaunchIntentForPackage(info.activityInfo.packageName);
                    if (launch != null) startActivity(launch);
                });
                row.addView(cell, new LinearLayout.LayoutParams(0, -2, 1));
            }
            grid.addView(row, new LinearLayout.LayoutParams(-1, -2));
        }

        TextView dock = new TextView(this);
        dock.setText("Phone     Messages     Browser     A Soft Ware");
        dock.setTextColor(Color.WHITE);
        dock.setTextSize(13);
        dock.setGravity(Gravity.CENTER);
        dock.setPadding(dp(8), dp(17), dp(8), dp(17));
        GradientDrawable glass = new GradientDrawable();
        glass.setColor(0x55ffffff);
        glass.setCornerRadius(dp(22));
        dock.setBackground(glass);
        root.addView(dock, new LinearLayout.LayoutParams(-1, dp(62)));
        dock.setOnClickListener(v -> {
            Intent launch = getPackageManager().getLaunchIntentForPackage(getPackageName());
            if (launch != null) startActivity(launch);
        });
    }
}
