package com.github.xfalcon.vhosts;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.widget.RemoteViews;

import com.github.xfalcon.vhosts.vservice.VhostsService;

public class QuickStartWidget extends AppWidgetProvider {
    static void updateAppWidget(Context context, AppWidgetManager manager, int appWidgetId) {
        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.quick_start_widget);
        Intent intent = new Intent(context, VhostsActivity.class)
                .setAction("widget-toggle-" + appWidgetId)
                .putExtra(VhostsActivity.EXTRA_TOGGLE_VPN, true)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pendingIntent = PendingIntent.getActivity(
                context,
                appWidgetId,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );
        views.setImageViewResource(
                R.id.imageButton,
                VhostsService.isRunning() ? R.drawable.quick_start_on : R.drawable.quick_start_off
        );
        views.setOnClickPendingIntent(R.id.imageButton, pendingIntent);
        manager.updateAppWidget(appWidgetId, views);
    }

    public static void updateAll(Context context) {
        AppWidgetManager manager = AppWidgetManager.getInstance(context);
        int[] ids = manager.getAppWidgetIds(new ComponentName(context, QuickStartWidget.class));
        for (int id : ids) {
            updateAppWidget(context, manager, id);
        }
    }

    @Override
    public void onUpdate(Context context, AppWidgetManager manager, int[] appWidgetIds) {
        for (int id : appWidgetIds) {
            updateAppWidget(context, manager, id);
        }
    }
}
