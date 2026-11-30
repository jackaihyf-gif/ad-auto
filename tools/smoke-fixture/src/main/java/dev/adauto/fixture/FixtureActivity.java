package dev.adauto.fixture;

import android.app.Activity;
import android.os.Bundle;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

public class FixtureActivity extends Activity {
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        TextView notice = new TextView(this);
        notice.setText("广告 · 5秒后可继续观看");
        content.addView(notice);
        Button skip = new Button(this);
        skip.setText("跳过广告");
        content.addView(skip, -2, -2);
        skip.setOnClickListener(view -> {
            getSharedPreferences("results", MODE_PRIVATE).edit().putBoolean("clicked", true).commit();
            content.removeAllViews();
            notice.setText("正片播放中");
            content.addView(notice);
        });
        setContentView(content);
    }
}
