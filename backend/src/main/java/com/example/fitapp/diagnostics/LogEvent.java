package com.example.fitapp.diagnostics;

import org.springframework.dao.DataAccessException;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.SQLException;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.TimeoutException;

/** 只在系统失败时创建。接口表显式登记 MVC 模板，不接收请求地址。 */
record LogEvent(String key, String route, String type, String reason, long started, long terminal,
                String server, String client, int http, Integer biz, long duration, String frames,
                String errorId, String traceId, String operationId, Client report) {
    record Client(String site, String actions, String previousKey) {}
    LogEvent(String key, String route, String type, String reason, long started, long terminal,
             String server, String client, int http, Integer biz, long duration, String frames,
             String errorId, String traceId, String operationId) {
        this(key, route, type, reason, started, terminal, server, client, http, biz, duration,
                frames, errorId, traceId, operationId, null);
    }
    static final Map<String, String> ROUTES = Map.ofEntries(
            Map.entry("GET /api/account", "get.account"),
            Map.entry("PUT /api/account/nickname", "put.account.nickname"),
            Map.entry("PUT /api/account/username", "put.account.username"),
            Map.entry("PUT /api/account/password", "put.account.password"),
            Map.entry("POST /api/account/delete", "post.account.delete"),
            Map.entry("GET /api/account/avatars", "get.account.avatars"),
            Map.entry("POST /api/account/avatars", "post.account.avatars"),
            Map.entry("PUT /api/account/avatars/{id}/crop", "put.account.avatars.id.crop"),
            Map.entry("GET /api/account/avatars/{id}/image", "get.account.avatars.id.image"),
            Map.entry("DELETE /api/account/avatars/{id}", "delete.account.avatars.id"),
            Map.entry("DELETE /api/account/avatars/current", "delete.account.avatars.current"),
            Map.entry("GET /api/admin/exercises", "get.admin.exercises"),
            Map.entry("POST /api/admin/exercises", "post.admin.exercises"),
            Map.entry("PUT /api/admin/exercises/{id}", "put.admin.exercises.id"),
            Map.entry("POST /api/admin/exercises/archive", "post.admin.exercises.archive"),
            Map.entry("POST /api/admin/exercises/unarchive", "post.admin.exercises.unarchive"),
            Map.entry("GET /api/admin/exercises/export", "get.admin.exercises.export"),
            Map.entry("POST /api/admin/exercises/import/preview", "post.admin.exercises.import.preview"),
            Map.entry("POST /api/admin/exercises/import", "post.admin.exercises.import"),
            Map.entry("GET /api/admin/foods", "get.admin.foods"),
            Map.entry("GET /api/admin/foods/categories", "get.admin.foods.categories"),
            Map.entry("GET /api/admin/foods/name-taken", "get.admin.foods.name-taken"),
            Map.entry("GET /api/admin/foods/export", "get.admin.foods.export"),
            Map.entry("GET /api/admin/foods/{id}", "get.admin.foods.id"),
            Map.entry("POST /api/admin/foods", "post.admin.foods"),
            Map.entry("PUT /api/admin/foods/{id}", "put.admin.foods.id"),
            Map.entry("POST /api/admin/foods/{id}/image", "post.admin.foods.id.image"),
            Map.entry("DELETE /api/admin/foods/{id}/image", "delete.admin.foods.id.image"),
            Map.entry("GET /api/admin/foods/{id}/image", "get.admin.foods.id.image"),
            Map.entry("POST /api/admin/foods/archive", "post.admin.foods.archive"),
            Map.entry("POST /api/admin/foods/unarchive", "post.admin.foods.unarchive"),
            Map.entry("POST /api/admin/foods/import/preview", "post.admin.foods.import.preview"),
            Map.entry("POST /api/admin/foods/import", "post.admin.foods.import"),
            Map.entry("GET /api/admin/me", "get.admin.me"),
            Map.entry("GET /api/admin/users", "get.admin.users"),
            Map.entry("GET /api/agent/token", "get.agent.token"),
            Map.entry("POST /api/agent/token", "post.agent.token"),
            Map.entry("DELETE /api/agent/token", "delete.agent.token"),
            Map.entry("POST /api/auth/register", "post.auth.register"),
            Map.entry("POST /api/auth/login", "post.auth.login"),
            Map.entry("GET /api/exercises", "get.exercises"),
            Map.entry("GET /api/exercises/count", "get.exercises.count"),
            Map.entry("GET /api/exercises/{id}", "get.exercises.id"),
            Map.entry("GET /api/exercises/{id}/media", "get.exercises.id.media"),
            Map.entry("POST /api/exercises", "post.exercises"),
            Map.entry("PUT /api/exercises/{id}", "put.exercises.id"),
            Map.entry("DELETE /api/exercises/{id}", "delete.exercises.id"),
            Map.entry("POST /api/exercises/batch-delete", "post.exercises.batch-delete"),
            Map.entry("GET /api/combos", "get.combos"),
            Map.entry("GET /api/combos/{id}", "get.combos.id"),
            Map.entry("POST /api/combos", "post.combos"),
            Map.entry("PUT /api/combos/{id}", "put.combos.id"),
            Map.entry("DELETE /api/combos/{id}", "delete.combos.id"),
            Map.entry("GET /api/diet", "get.diet"),
            Map.entry("GET /api/diet/picks", "get.diet.picks"),
            Map.entry("GET /api/diet/snack-suggestion", "get.diet.snack-suggestion"),
            Map.entry("POST /api/diet/meals", "post.diet.meals"),
            Map.entry("POST /api/diet/picks/hide", "post.diet.picks.hide"),
            Map.entry("POST /api/diet/meals/counted", "post.diet.meals.counted"),
            Map.entry("POST /api/diet/meals/custom", "post.diet.meals.custom"),
            Map.entry("POST /api/diet/meals/batch", "post.diet.meals.batch"),
            Map.entry("PUT /api/diet/meals/{id}", "put.diet.meals.id"),
            Map.entry("PUT /api/diet/meals/time", "put.diet.meals.time"),
            Map.entry("DELETE /api/diet/meals/{id}", "delete.diet.meals.id"),
            Map.entry("POST /api/diet/photos", "post.diet.photos"),
            Map.entry("GET /api/diet/photos", "get.diet.photos"),
            Map.entry("GET /api/diet/photos/of-meal", "get.diet.photos.of-meal"),
            Map.entry("GET /api/diet/photos/{id}/details", "get.diet.photos.id.details"),
            Map.entry("GET /api/diet/photos/{id}", "get.diet.photos.id"),
            Map.entry("GET /api/diet/photos/{id}/thumb", "get.diet.photos.id.thumb"),
            Map.entry("DELETE /api/diet/photos/{id}", "delete.diet.photos.id"),
            Map.entry("GET /api/diet/storage", "get.diet.storage"),
            Map.entry("POST /api/diet/water/drinks", "post.diet.water.drinks"),
            Map.entry("PUT /api/diet/water/drinks/{id}", "put.diet.water.drinks.id"),
            Map.entry("DELETE /api/diet/water/drinks/{id}", "delete.diet.water.drinks.id"),
            Map.entry("POST /api/diet/water", "post.diet.water"),
            Map.entry("GET /api/diet/trend", "get.diet.trend"),
            Map.entry("GET /api/foods", "get.foods"),
            Map.entry("GET /api/foods/count", "get.foods.count"),
            Map.entry("GET /api/foods/{id}", "get.foods.id"),
            Map.entry("POST /api/foods/{id}/view", "post.foods.id.view"),
            Map.entry("PUT /api/foods/{id}/favorite", "put.foods.id.favorite"),
            Map.entry("POST /api/foods", "post.foods"),
            Map.entry("PUT /api/foods/{id}", "put.foods.id"),
            Map.entry("DELETE /api/foods/{id}", "delete.foods.id"),
            Map.entry("POST /api/foods/{id}/image", "post.foods.id.image"),
            Map.entry("DELETE /api/foods/{id}/image", "delete.foods.id.image"),
            Map.entry("GET /api/foods/{id}/image", "get.foods.id.image"),
            Map.entry("POST /api/foods/import", "post.foods.import"),
            Map.entry("GET /api/foods/export", "get.foods.export"),
            Map.entry("POST /api/food-recognition", "post.food-recognition"),
            Map.entry("POST /api/food-recognition/meal", "post.food-recognition.meal"),
            Map.entry("GET /api/food-recognition/usage", "get.food-recognition.usage"),
            Map.entry("GET /api/food-recognition/stats", "get.food-recognition.stats"),
            Map.entry("GET /api/food-recognition/logs/{id}", "get.food-recognition.logs.id"),
            Map.entry("GET /api/food-recognition/logs", "get.food-recognition.logs"),
            Map.entry("GET /api/settings", "get.settings"),
            Map.entry("PUT /api/settings", "put.settings"),
            Map.entry("GET /api/plans", "get.plans"),
            Map.entry("GET /api/plans/{id}", "get.plans.id"),
            Map.entry("POST /api/plans", "post.plans"),
            Map.entry("PUT /api/plans/{id}", "put.plans.id"),
            Map.entry("DELETE /api/plans/{id}", "delete.plans.id"),
            Map.entry("GET /api/schedule", "get.schedule"),
            Map.entry("PUT /api/schedule/{day}", "put.schedule.day"),
            Map.entry("GET /api/stats", "get.stats"),
            Map.entry("GET /api/trash", "get.trash"),
            Map.entry("POST /api/trash/restore", "post.trash.restore"),
            Map.entry("POST /api/trash/purge", "post.trash.purge"),
            Map.entry("POST /api/trash/clear", "post.trash.clear"),
            Map.entry("POST /api/trash/sessions", "post.trash.sessions"),
            Map.entry("GET /api/trash/{id}/thumb", "get.trash.id.thumb"),
            Map.entry("POST /api/workouts", "post.workouts"),
            Map.entry("POST /api/workouts/batch-delete", "post.workouts.batch-delete"),
            Map.entry("GET /api/workouts", "get.workouts"),
            Map.entry("GET /api/workouts/month-summary", "get.workouts.month-summary"),
            Map.entry("GET /api/workouts/last-record", "get.workouts.last-record"),
            Map.entry("GET /api/workouts/totals", "get.workouts.totals"),
            Map.entry("GET /api/workouts/{id}", "get.workouts.id"),
            Map.entry("PUT /api/workouts/{id}/note", "put.workouts.id.note"),
            Map.entry("PUT /api/workouts/{id}", "put.workouts.id"),
            Map.entry("DELETE /api/workouts/{id}", "delete.workouts.id")
    );

    static String classify(Throwable error) {
        String type = "UNKNOWN";
        for (int i = 0; error != null && i < 24; i++, error = error.getCause()) {
            if (error instanceof SQLException || error instanceof DataAccessException) return "DATABASE";
            if (error instanceof TimeoutException || error instanceof SocketTimeoutException
                    || error instanceof java.net.http.HttpTimeoutException) type = "TIMEOUT";
            else if (error instanceof IOException && !type.equals("TIMEOUT")) type = "IO";
            else if (type.equals("UNKNOWN")) type = "APPLICATION";
        }
        return type;
    }

    static LogEvent capture(Trace t, long terminal, String server, int status, long duration) {
        boolean sensitive = t.route.equals("private");
        String route = sensitive ? "private" : ROUTES.get(t.method + " " + t.template);
        if (route == null) return null;
        return new LogEvent(Trace.random(), route, t.errorType, t.reason, t.start.toEpochMilli(), terminal,
                server, t.clientVersion, status, t.code, duration, sensitive ? null : t.frames,
                t.errorId, t.traceId, t.operationId);
    }

    String fingerprint() {
        String input = report == null ? String.join("|", "SERVER", route, type, "", reason)
                : String.join("|", "CLIENT", route, type, report.site, reason);
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(input.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
