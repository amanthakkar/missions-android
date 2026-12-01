package com.example.reminders;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;
import android.content.Intent;
import android.widget.RemoteViews;

/**
 * Mic-shortcut widget (v0.8 §4): one tap opens the app straight
 * into long-form voice recording (no dictation step, no pause
 * cutoff). The recording creates its own mission.
 */
public class MicWidgetProvider extends AppWidgetProvider {

    @Override
    public void onUpdate(Context context, AppWidgetManager manager,
                         int[] appWidgetIds) {
        for (int id : appWidgetIds) {
            RemoteViews views = new RemoteViews(context.getPackageName(),
                    R.layout.widget_mic);
            Intent open = new Intent(context, MainActivity.class);
            open.putExtra(MainActivity.EXTRA_START_VOICE, true);
            open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent pi = PendingIntent.getActivity(context, 0, open,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            views.setOnClickPendingIntent(R.id.widget_mic_label, pi);
            manager.updateAppWidget(id, views);
        }
    }
}
