package com.fitapp.nativeapp

import androidx.compose.runtime.Composable

@Composable
fun TrainingScreen(app: FitApp, route: String, id: Long, arg: String) {
    when (route) {
        "start" -> TrainingEntry(app, id)
        "session" -> SessionScreen(app, confirmEnd = arg == "confirmEnd")
        "summary", "detail" -> WorkoutDetail(app, id, summary = route == "summary")
        "stats" -> TrainingStats(app)
        "log" -> TrainingLog(app)
        "plans" -> PlanBrowser(app, id, starting = false)
        "plan-edit" -> PlanEditor(app, id, live = arg == "live")
        "week" -> TrainingWeek(app)
        "library" -> ExerciseLibrary(app)
        "exercise-detail" -> ExerciseInfo(app, id)
    }
}

@Composable
fun TrainingEntry(app: FitApp, id: Long = 0L) = PlanBrowser(app, id, starting = true)
