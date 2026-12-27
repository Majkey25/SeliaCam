package com.google.mediapipe.tasks.core.logging;

import android.content.Context;

/** Offline replacement for the factory excluded in vision.gradle. */
public final class TasksStatsLoggerFactory {
    private TasksStatsLoggerFactory() {}

    public static TasksStatsLogger create(Context context, String task, String mode) {
        return TasksStatsDummyLogger.create(context, task, mode);
    }
}
