package com.example.reminders;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.text.format.DateFormat;
import android.widget.RemoteViews;

/**
 * Next-mission widget (v0.8 §4): the soonest un-done, un-failed
 * timed mission — title + reminder time. One tap opens the app.
 * Refreshes on update + whenever MainActivity refreshes
 * (NextMissionWidgetProvider.refresh). A Doing session in progress
 * shows instead of the next mission ("DOING NOW").
 */
public class NextMissionWidgetProvider extends AppWidgetProvider {

    @Override
    public void onUpdate(Context context, AppWidgetManager manager,
                         int[] appWidgetIds) {
        for (int id : appWidgetIds) {
            updateOne(context, manager, id);
        }
    }

    /** Re-render every instance (call after mission changes). */
    public static void refresh(Context context) {
        AppWidgetManager manager = AppWidgetManager.getInstance(context);
        int[] ids = manager.getAppWidgetIds(
                new ComponentName(context, NextMissionWidgetProvider.class));
        for (int id : ids) updateOne(context, manager, id);
    }

    private static void updateOne(Context context, AppWidgetManager manager,
                                  int widgetId) {
        MissionStore store = new MissionStore(context);
        Mission doing = null;
        Mission next = null;
        long now = System.currentTimeMillis();
        for (Mission m : store.loadAll()) {
            if (m.done || m.failed) continue;
            if (doing == null && Doing.isInDoingMode(m.doingUntilMillis)) {
                doing = m;
            }
            long t = m.effectiveReminderMillis();
            if (t > 0 && (next == null
                    || t < next.effectiveReminderMillis())) {
                next = m;
            }
        }
        RemoteViews views = new RemoteViews(context.getPackageName(),
                R.layout.widget_next_mission);
        Mission show = doing != null ? doing : next;
        if (show == null) {
            views.setTextViewText(R.id.widget_kicker, "MISSIONS · UP NEXT");
            views.setTextViewText(R.id.widget_title, "No missions due");
            views.setTextViewText(R.id.widget_time, "");
        } else {
            views.setTextViewText(R.id.widget_kicker,
                    doing != null ? "MISSIONS · DOING NOW" : "MISSIONS · UP NEXT");
            views.setTextViewText(R.id.widget_title, show.title);
            long t = show.effectiveReminderMillis();
            views.setTextViewText(R.id.widget_time, t > 0
                    ? DateFormat.format("EEE h:mm a", t).toString()
                    : "No time set");
        }
        Intent open = new Intent(context, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(context, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        views.setOnClickPendingIntent(R.id.widget_title, pi);
        views.setOnClickPendingIntent(R.id.widget_kicker, pi);
        manager.updateAppWidget(widgetId, views);
    }
}
