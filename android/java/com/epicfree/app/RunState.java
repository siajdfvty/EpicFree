package com.epicfree.app;

import java.util.ArrayList;
import java.util.List;

/** 进程内跨组件共享的「后台领取运行状态」集中管理，替代散落在 Service / Activity 里的静态字段。 */
final class RunState {
    private static final Object LOCK = new Object();
    private static final int LOG_MAX = 40;

    private static boolean running = false;
    private static ClaimService service;
    private static String progress = "";
    private static List<Game> games = new ArrayList<>();
    private static final ArrayList<String> logs = new ArrayList<>();
    private static volatile boolean claimPageActive = false;
    private static volatile boolean foregroundClaimRunning = false;

    private RunState() {}

    static boolean isRunning() {
        synchronized (LOCK) { return running; }
    }

    static void setRunning(boolean v) {
        synchronized (LOCK) { running = v; }
    }

    static ClaimService service() {
        synchronized (LOCK) { return service; }
    }

    static void setService(ClaimService s) {
        synchronized (LOCK) { service = s; }
    }

    static String progress() {
        synchronized (LOCK) { return progress == null ? "" : progress; }
    }

    static void setProgress(String p) {
        synchronized (LOCK) { progress = p == null ? "" : p; }
    }

    static List<Game> games() {
        synchronized (LOCK) { return new ArrayList<>(games); }
    }

    static void setGames(List<Game> list) {
        synchronized (LOCK) { games = list == null ? new ArrayList<>() : new ArrayList<>(list); }
    }

    static List<String> logs() {
        synchronized (LOCK) { return new ArrayList<>(logs); }
    }

    static void reset(String initialProgress) {
        synchronized (LOCK) {
            progress = initialProgress == null ? "" : initialProgress;
            games = new ArrayList<>();
            logs.clear();
        }
    }

    static void appendLog(String line) {
        if (line == null) return;
        synchronized (LOCK) {
            logs.add(line);
            while (logs.size() > LOG_MAX) logs.remove(0);
        }
    }

    static boolean isClaimPageActive() {
        return claimPageActive;
    }

    static void setClaimPageActive(boolean v) {
        claimPageActive = v;
    }

    /** 可见领取页里的 ClaimEngine 是否仍在运行（按 Home 后页面 onPause，但引擎继续跑，必须继续算占用）。 */
    static boolean isForegroundClaimRunning() {
        return foregroundClaimRunning;
    }

    static void setForegroundClaimRunning(boolean v) {
        foregroundClaimRunning = v;
    }
}