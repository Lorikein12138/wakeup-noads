package com.suda.yzune.wakeupschedule.slim;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.Closeable;
import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.CountDownLatch;

/** Native-page, local-only log browser. Public methods are the Smali bridge ABI. */
public final class LogPage {
    static final int EXPORT_REQUEST_CODE = 0x6c67;
    static final int RESULT_OK = -1;
    static final String ENTRY_TAG = "wakeup_noads_logs_entry";
    static final String PREVIEW_TRUNCATED = "预览已截断，导出可保存完整日志";
    static final String EMPTY_HINT = "应用崩溃或异常退出时会自动记录";
    private static final Object LOCK = new Object();
    private static final String LOG_EXTRA = "wakeup_noads_log_page";
    private static final String SETTINGS_ACTIVITY = "com.suda.yzune.wakeupschedule.settings.pages.main.SettingsMainActivity";
    private static final int FLAG_ACTIVITY_SINGLE_TOP = 0x20000000;
    private static final Map<Object, Controller> CONTROLLERS = new WeakHashMap<Object, Controller>();
    private static final Map<Object, Boolean> FINISHED_ACTIVITIES = new WeakHashMap<Object, Boolean>();
    private static final List<String> ACTIVE_SNAPSHOTS = new ArrayList<String>();
    private static final Map<Object, Pending> ACTIVE_EXPORTS = new WeakHashMap<Object, Pending>();
    private static final AtomicLong EXPORT_TOKENS = new AtomicLong();
    private static final ExecutorService IO = Executors.newSingleThreadExecutor(new ThreadFactory() {
        @Override public Thread newThread(Runnable task) {
            Thread thread = new Thread(task, "wakeup-noads-log-io");
            thread.setDaemon(true);
            return thread;
        }
    });
    private static final ExecutorService CANCELLATION = Executors.newSingleThreadExecutor(new ThreadFactory() {
        @Override public Thread newThread(Runnable task) {
            Thread thread = new Thread(task, "wakeup-noads-log-cancel");
            thread.setDaemon(true);
            return thread;
        }
    });
    private static volatile PageLaunchCalls pageLaunchCalls = new ReflectivePageLaunchCalls();
    private static volatile AndroidUiCalls androidUiCalls = new ReflectiveAndroidUiCalls();
    private static volatile AndroidCalls androidCalls = new ReflectiveAndroidCalls();

    private LogPage() { }

    public static void bind(Object fragment, Object rootView) {
        if (fragment == null || rootView == null) return;
        Object row = findTaggedView(rootView);
        if (row == null) return;
        final WeakReference<Object> owner = new WeakReference<Object>(fragment);
        try {
            Class<?> listenerType = Class.forName("android.view.View$OnClickListener");
            Object listener = listenerProxy(listenerType, "onClick", () -> show(owner.get()), null, "LogPageEntryListener");
            row.getClass().getMethod("setOnClickListener", listenerType).invoke(row, listener);
        } catch (Throwable ignored) {
            // A missing Android view API must not break MineFragment creation.
        }
    }

    public static void show(Object fragment) {
        if (fragment == null) return;
        try {
            Object activity = fragment.getClass().getMethod("getActivity").invoke(fragment);
            if (activity == null) return;
            PageLaunchCalls calls = pageLaunchCalls;
            Object intent = calls.newExplicitIntent(activity, calls.settingsActivityClass());
            calls.putBooleanExtra(intent, LOG_EXTRA, true);
            calls.addFlags(intent, FLAG_ACTIVITY_SINGLE_TOP);
            calls.startActivity(fragment, intent);
        } catch (Throwable failure) {
            toastFromFragment(fragment, "日志页暂不可用");
        }
    }

    public static void onActivityResult(Object fragment, int requestCode, int resultCode, Object intent) {
        if (requestCode != EXPORT_REQUEST_CODE) return;
        if (!isLogActivity(fragment)) return;
        Controller controller;
        synchronized (LOCK) { controller = CONTROLLERS.get(fragment); }
        if (controller == null) {
            return;
        }
        Object uri = null;
        try { if (intent != null) uri = intent.getClass().getMethod("getData").invoke(intent); }
        catch (Throwable ignored) { }
        controller.onActivityResult(fragment, requestCode, resultCode, uri);
    }

    public static void close(Object fragment) {
        if (fragment == null) return;
        Controller controller;
        synchronized (LOCK) { controller = CONTROLLERS.remove(fragment); }
        if (controller != null) controller.close();
    }

    public static boolean isLogActivity(Object activity) {
        if (activity == null) return false;
        try {
            PageLaunchCalls calls = pageLaunchCalls;
            if (!calls.isSettingsActivity(activity)) return false;
            Object intent = calls.activityIntent(activity);
            return calls.booleanExtraIsTrue(intent, LOG_EXTRA);
        } catch (Throwable ignored) { return false; }
    }

    public static void prepareActivity(Object activity) {
        if (!isLogActivity(activity)) return;
        try { activity.getClass().getMethod("setTitle", CharSequence.class).invoke(activity, "本地日志"); }
        catch (Throwable ignored) { }
    }

    public static void attachActivity(Object activity) {
        if (!isLogActivity(activity)) return;
        Controller controller;
        synchronized (LOCK) {
            controller = CONTROLLERS.get(activity);
            if (controller == null || controller.closed) {
                try {
                    LogStore store = LogStore.forContext(activity);
                    FINISHED_ACTIVITIES.remove(activity);
                    AndroidHost host = new AndroidHost(activity, activity, androidCalls, androidUiCalls);
                    controller = new Controller(activity, store, host);
                    host.controller = controller;
                    CONTROLLERS.put(activity, controller);
                    cleanupOrphanSnapshots((File) activity.getClass().getMethod("getCacheDir").invoke(activity));
                } catch (Throwable failure) {
                    safeToastAndFinish(activity);
                    return;
                }
            }
        }
        controller.present();
    }

    public static boolean onBackPressed(Object activity) {
        if (!isLogActivity(activity)) return false;
        Controller controller;
        synchronized (LOCK) { controller = CONTROLLERS.get(activity); }
        if (controller != null) controller.back();
        else safeFinish(activity);
        return true;
    }

    public static void onDestroy(Object activity) {
        if (!isLogActivity(activity)) return;
        Controller controller;
        synchronized (LOCK) { controller = CONTROLLERS.remove(activity); }
        if (controller != null) controller.detach();
    }

    public static void applyPageInsets(Object activity, Object view, Object insets) {
        if (!isLogActivity(activity)) return;
        Controller controller;
        synchronized (LOCK) { controller = CONTROLLERS.get(activity); }
        if (controller != null && controller.host instanceof AndroidHost) {
            ((AndroidHost) controller.host).applyPageInsets(view, insets);
        }
    }

    static void setPageLaunchCallsForTest(PageLaunchCalls calls) {
        pageLaunchCalls = calls == null ? new ReflectivePageLaunchCalls() : calls;
    }

    static void setAndroidUiCallsForTest(AndroidUiCalls calls) {
        androidUiCalls = calls == null ? new ReflectiveAndroidUiCalls() : calls;
    }

    static void setAndroidCallsForTest(AndroidCalls calls) {
        androidCalls = calls == null ? new ReflectiveAndroidCalls() : calls;
    }

    private static void safeToastAndFinish(Object activity) {
        try { androidUiCalls.toast(activity, "日志页暂不可用"); } catch (Throwable ignored) { }
        safeFinish(activity);
    }

    private static void safeFinish(Object activity) {
        finishActivityOnce(activity, androidUiCalls);
    }

    private static void finishActivityOnce(Object activity, AndroidUiCalls ui) {
        if (activity == null) return;
        synchronized (LOCK) {
            if (FINISHED_ACTIVITIES.containsKey(activity)) return;
            FINISHED_ACTIVITIES.put(activity, Boolean.TRUE);
        }
        try { ui.finish(activity); }
        catch (Throwable ignored) {
            try { activity.getClass().getMethod("finish").invoke(activity); } catch (Throwable ignoredAgain) { }
        }
    }

    interface ControllerHost {
        void executeIo(Runnable task);
        default void executeCancellation(Runnable task) { CANCELLATION.execute(task); }
        void postMain(Runnable task);
        void open();
        void dismiss();
        default void detach() { dismiss(); }
        void render(PageState state);
        void toast(String message);
        void copy(String text) throws Exception;
        void launchDocument(String title, int requestCode) throws Exception;
        boolean isContentUri(Object uri);
        OutputStream openTarget(Object uri) throws Exception;
        void deleteTarget(Object uri) throws Exception;
        default boolean deleteTargetChecked(Object uri) throws Exception { deleteTarget(uri); return true; }
        default boolean deleteSnapshot(File cacheDirectory, File snapshot) { return LogPage.deleteSnapshot(cacheDirectory, snapshot); }
        default InputStream openSnapshot(File cacheDirectory, File snapshot) throws Exception {
            LogStore.assertSnapshot(cacheDirectory, snapshot);
            return new FileInputStream(snapshot);
        }
        /** Asks before an irreversible action; the default host has no UI and confirms immediately. */
        default void confirm(String title, String message, String action, Runnable onConfirm) { onConfirm.run(); }
    }

    static final class PageState {
        final LogStore.Result result;
        final LogStore.Entry selected;
        final String preview;
        final String previewNotice;
        final boolean scanning;
        final boolean detail;
        final boolean exportPending;
        final String message;
        final boolean selecting;
        final List<LogStore.Entry> chosen;

        PageState(LogStore.Result result, LogStore.Entry selected, String preview, boolean detail, boolean exportPending, String message) {
            this(result, selected, preview, detail, exportPending, message, "", false, false, Collections.<LogStore.Entry>emptyList());
        }

        PageState(LogStore.Result result, LogStore.Entry selected, String preview, boolean detail, boolean exportPending, String message,
                  String previewNotice, boolean scanning, boolean selecting, List<LogStore.Entry> chosen) {
            this.result = result;
            this.selected = selected;
            this.preview = preview;
            this.previewNotice = previewNotice;
            this.scanning = scanning;
            this.detail = detail;
            this.exportPending = exportPending;
            this.message = message;
            this.selecting = selecting;
            this.chosen = Collections.unmodifiableList(new ArrayList<LogStore.Entry>(chosen));
        }

        boolean isChosen(LogStore.Entry entry) { return chosen.contains(entry); }
        boolean actionsEnabled() { return !scanning && !exportPending; }
    }

    static final class Controller {
        private final WeakReference<Object> owner;
        private final LogStore store;
        private final ControllerHost host;
        private LogStore.Result result = new LogStore.Result(Collections.<LogStore.Entry>emptyList(), Collections.<String>emptyList(), 0, 0);
        private LogStore.Entry selected;
        private String preview = "";
        private String previewNotice = "";
        private String message = "";
        private boolean detail;
        private boolean presented;
        private boolean scanning;
        private volatile boolean closed;
        private long generation;
        private Pending session;
        private boolean selecting;
        private final List<LogStore.Entry> chosen = new ArrayList<LogStore.Entry>();
        private boolean deleting;

        Controller(Object owner, LogStore store, ControllerHost host) {
            this.owner = new WeakReference<Object>(owner);
            this.store = store;
            this.host = host;
            Pending retry = null;
            synchronized (LOCK) {
                Pending existing = ACTIVE_EXPORTS.get(owner);
                if (existing != null && !existing.finalized) {
                    session = existing;
                    existing.addController(this);
                    if (existing.snapshotCleanupFailed) retry = existing;
                }
            }
            if (retry != null) {
                final Pending pending = retry;
                host.executeCancellation(new Runnable() { @Override public void run() { finishSession(pending, null, null, false); } });
            }
        }

        void present() {
            if (closed) return;
            if (!presented) {
                presented = true;
                host.open();
            }
            refresh();
        }

        void refresh() {
            if (closed || scanning || deleting) return;
            final long ticket = ++generation;
            scanning = true;
            renderIfOpen();
            host.executeIo(new Runnable() {
                @Override public void run() {
                    final LogStore.Result loaded = store.list();
                    host.postMain(new Runnable() {
                        @Override public void run() {
                            if (closed || ticket != generation) return;
                            scanning = false;
                            result = loaded;
                            selected = null;
                            preview = "";
                            previewNotice = "";
                            detail = false;
                            selecting = false;
                            chosen.clear();
                            message = "";
                            render();
                        }
                    });
                }
            });
        }

        void select(final LogStore.Entry entry) {
            if (closed || scanning || deleting || entry == null || !result.entries.contains(entry)) return;
            if (selecting) { toggle(entry); return; }
            selected = entry;
            detail = true;
            preview = "";
            previewNotice = "正在读取日志…";
            message = "";
            final long ticket = ++generation;
            render();
            host.executeIo(new Runnable() {
                @Override public void run() {
                    final LogStore.Preview loaded;
                    try { loaded = store.preview(entry); }
                    catch (Throwable failure) {
                        host.postMain(new Runnable() {
                            @Override public void run() {
                                if (closed || ticket != generation || selected != entry) return;
                                preview = "";
                                previewNotice = "日志已消失或不可读取，请刷新重试";
                                render();
                            }
                        });
                        return;
                    }
                    host.postMain(new Runnable() {
                        @Override public void run() {
                            if (closed || ticket != generation || selected != entry) return;
                            preview = loaded.text;
                            previewNotice = loaded.truncated ? PREVIEW_TRUNCATED : preview.isEmpty() ? "日志文件为空" : "";
                            render();
                        }
                    });
                }
            });
        }

        void back() {
            if (closed) return;
            Pending pending = session;
            if ((detail || selecting) && pending != null && !pending.isCancelled() && !pending.snapshotCleanupFailed) {
                host.toast("导出进行中，请稍候");
                return;
            }
            if (detail) {
                detail = false;
                selected = null;
                preview = "";
                previewNotice = "";
                message = "";
                // A refresh has already invalidated this preview. Keep its list result valid on back.
                if (!scanning) generation++;
                render();
            } else if (selecting) {
                exitSelection();
            } else {
                Object activity = owner.get();
                if (activity != null) LogPage.close(activity);
                else close();
            }
        }

        void copySelected() { copy(selected); }

        void copy(final LogStore.Entry frozen) {
            if (closed || scanning || frozen == null || !result.entries.contains(frozen)) return;
            if (isBusy()) { host.toast("已有导出正在处理"); return; }
            if (deleting) { host.toast("正在删除日志"); return; }
            final long ticket = generation;
            host.executeIo(new Runnable() {
                @Override public void run() {
                    final LogStore.CopyText copied;
                    try { copied = store.copyText(frozen); }
                    catch (final Throwable failure) {
                        host.postMain(new Runnable() { @Override public void run() { if (isCurrent(ticket)) host.toast("复制失败：日志不可读取"); } });
                        return;
                    }
                    host.postMain(new Runnable() {
                        @Override public void run() {
                            if (!isCurrent(ticket)) return;
                            try {
                                host.copy(copied.text);
                                host.toast(copied.truncated ? "已复制部分内容，完整日志请导出" : "已复制");
                            } catch (Throwable failure) { host.toast("复制失败"); }
                        }
                    });
                }
            });
        }

        void exportSelected(File cacheDirectory) { export(selected, cacheDirectory); }

        void export(final LogStore.Entry frozen, final File cacheDirectory) {
            if (closed || scanning || frozen == null || !result.entries.contains(frozen)) return;
            startExport(frozen, "wakeup-noads-" + frozen.fileName, cacheDirectory, new SnapshotJob() {
                @Override public File run() throws Exception { return store.snapshot(frozen, cacheDirectory); }
            });
        }

        /** Exports every listed entry into one file. */
        void exportAll(File cacheDirectory) { exportEntries(result.entries, cacheDirectory); }

        void exportChosen(File cacheDirectory) { exportEntries(chosenInOrder(), cacheDirectory); }

        private void exportEntries(List<LogStore.Entry> entries, final File cacheDirectory) {
            if (closed || scanning) return;
            final List<LogStore.Entry> frozen = new ArrayList<LogStore.Entry>(entries);
            if (frozen.isEmpty()) { host.toast(selecting ? "请先选择日志" : "没有可导出的日志"); return; }
            if (frozen.size() == 1) { export(frozen.get(0), cacheDirectory); return; }
            String title = "wakeup-noads-logs-"
                + new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(new java.util.Date()) + ".txt";
            startExport(frozen.get(0), title, cacheDirectory, new SnapshotJob() {
                @Override public File run() throws Exception { return store.snapshotAll(frozen, cacheDirectory); }
            });
        }

        void startSelection(LogStore.Entry entry) {
            if (closed || scanning || detail || deleting || isBusy() || result.entries.isEmpty()) return;
            if (entry != null && !result.entries.contains(entry)) return;
            selecting = true;
            message = "";
            chosen.clear();
            if (entry != null) chosen.add(entry);
            render();
        }

        void toggle(LogStore.Entry entry) {
            if (closed || scanning || !selecting || deleting || isBusy() || entry == null || !result.entries.contains(entry)) return;
            message = "";
            if (!chosen.remove(entry)) chosen.add(entry);
            render();
        }

        /** Selects every entry, or clears the selection when everything is already selected. */
        void selectAll() {
            if (closed || scanning || !selecting || deleting || isBusy()) return;
            message = "";
            boolean all = chosen.size() == result.entries.size();
            chosen.clear();
            if (!all) chosen.addAll(result.entries);
            render();
        }

        void exitSelection() {
            if (closed || !selecting) return;
            selecting = false;
            message = "";
            chosen.clear();
            render();
        }

        void longPress(LogStore.Entry entry) {
            if (selecting) toggle(entry);
            else startSelection(entry);
        }

        void deleteSelected() {
            if (selected != null) requestDelete(Collections.singletonList(selected));
        }

        void deleteChosen() { requestDelete(chosenInOrder()); }

        void requestDelete(List<LogStore.Entry> entries) {
            if (closed || scanning) return;
            final List<LogStore.Entry> frozen = new ArrayList<LogStore.Entry>();
            for (LogStore.Entry entry : result.entries) if (entries.contains(entry)) frozen.add(entry);
            if (frozen.isEmpty()) { host.toast("请先选择日志"); return; }
            if (isBusy()) { host.toast("已有导出正在处理"); return; }
            if (deleting) return;
            final long ticket = generation;
            host.confirm("删除 " + frozen.size() + " 条日志", "删除后无法恢复。需要留底可以先导出。", "删除", new Runnable() {
                @Override public void run() {
                    if (closed) return;
                    if (ticket != generation) { host.toast("日志列表已刷新，请重新选择"); return; }
                    delete(frozen);
                }
            });
        }

        private void delete(final List<LogStore.Entry> requested) {
            if (closed || deleting || isBusy()) return;
            final List<LogStore.Entry> frozen = new ArrayList<LogStore.Entry>();
            for (LogStore.Entry entry : requested) if (result.entries.contains(entry)) frozen.add(entry);
            if (frozen.isEmpty()) { host.toast("日志列表已刷新，请重新选择"); return; }
            deleting = true;
            message = "";
            render();
            host.executeIo(new Runnable() {
                @Override public void run() {
                    final LogStore.DeleteResult outcome = store.delete(frozen);
                    host.postMain(new Runnable() {
                        @Override public void run() {
                            deleting = false;
                            if (closed) return;
                            if (outcome.deleted == 0 && outcome.failed > 0) {
                                host.toast("删除失败，日志未改动");
                                renderIfOpen();
                                return;
                            }
                            if (outcome.failed == 0) host.toast("已删除 " + outcome.deleted + " 条日志");
                            else host.toast("已删除 " + outcome.deleted + " 条，" + outcome.failed + " 条删除失败");
                            refresh();
                        }
                    });
                }
            });
        }

        private List<LogStore.Entry> chosenInOrder() {
            List<LogStore.Entry> ordered = new ArrayList<LogStore.Entry>();
            for (LogStore.Entry entry : result.entries) if (chosen.contains(entry)) ordered.add(entry);
            return ordered;
        }

        private void startExport(final LogStore.Entry frozen, final String title, final File cacheDirectory, final SnapshotJob job) {
            if (isBusy()) { host.toast("已有导出正在处理"); return; }
            if (deleting) { host.toast("正在删除日志"); return; }
            final long ticket = generation;
            final Pending current = new Pending(EXPORT_TOKENS.incrementAndGet(), frozen, null, owner, ticket, cacheDirectory);
            session = current;
            current.addController(this);
            synchronized (LOCK) { ACTIVE_EXPORTS.put(owner.get(), current); }
            message = "";
            render();
            host.executeIo(new Runnable() {
                @Override public void run() {
                    final File snapshot;
                    try { snapshot = job.run(); }
                    catch (Throwable failure) {
                        finishSession(current, "无法准备完整日志", "无法准备完整日志", true);
                        return;
                    }
                    current.setSnapshot(snapshot);
                    host.postMain(new Runnable() {
                        @Override public void run() {
                            if (current.isCancelled() || !isCurrentSessionResult(current)) {
                                finishSession(current, null, null, false);
                                return;
                            }
                            current.setState(SessionState.WAITING_RESULT);
                            try {
                                renderIfOpen();
                                host.launchDocument(title, EXPORT_REQUEST_CODE);
                            } catch (Throwable failure) {
                                finishSession(current, "系统文件选择器不可用", "系统文件选择器不可用", true);
                            }
                        }
                    });
                }
            });
        }

        boolean onActivityResult(Object fragment, int requestCode, int resultCode, Object uri) {
            if (requestCode != EXPORT_REQUEST_CODE || fragment == null || owner.get() != fragment) return false;
            final Pending current = session;
            if (current == null) {
                host.toast("导出已中断，请重新选择日志导出");
                return true;
            }
            if (current.owner.get() != fragment || current.state != SessionState.WAITING_RESULT || current.isCancelled()) return true;
            if (resultCode != RESULT_OK) {
                finishSession(current, "已取消导出", null, true);
                return true;
            }
            if (uri == null || !host.isContentUri(uri)) {
                finishSession(current, "未获得可写入的文件位置，未导出日志", "未获得可写入的文件位置，未导出日志", true);
                return true;
            }
            current.uri = uri;
            current.setState(SessionState.WRITING);
            renderIfOpen();
            host.executeIo(new Runnable() {
                @Override public void run() {
                    Throwable failure = null;
                    boolean cleanupFailed = false;
                    ManagedResource inputResource = null;
                    ManagedResource outputResource = null;
                    try {
                        ensureNotCancelled(current);
                        InputStream openedInput = host.openSnapshot(current.cacheDirectory, current.snapshot);
                        inputResource = registerResource(current, openedInput);
                        if (inputResource == null) throw new IOException("导出已取消");
                        ensureNotCancelled(current);
                        current.targetMayExist = true;
                        OutputStream openedOutput = host.openTarget(uri);
                        if (openedOutput == null) throw new IOException("目标文件不可写");
                        outputResource = registerResource(current, openedOutput);
                        if (outputResource == null) throw new IOException("导出已取消");
                        InputStream input = (InputStream) inputResource.stream;
                        OutputStream output = (OutputStream) outputResource.stream;
                        byte[] buffer = new byte[8192];
                        int count;
                        while (true) {
                            ensureNotCancelled(current);
                            count = input.read(buffer);
                            ensureNotCancelled(current);
                            if (count == -1) break;
                            output.write(buffer, 0, count);
                            ensureNotCancelled(current);
                        }
                    } catch (Throwable error) { failure = error; }
                    failure = closeResource(current, outputResource, failure);
                    failure = closeResource(current, inputResource, failure);
                    if (failure != null || current.isCancelled()) {
                        if (current.targetMayExist) {
                            try { cleanupFailed = !host.deleteTargetChecked(uri); }
                            catch (Throwable cleanupFailure) { cleanupFailed = true; }
                        }
                    }
                    current.targetCleanupFailed = cleanupFailed;
                    if (current.isCancelled()) finishSession(current, null, null, false);
                    else if (failure == null) {
                        current.saved = true;
                        finishSession(current, "导出成功", "导出成功", true);
                    }
                    else {
                        String safe = cleanupFailed ? "导出失败，可能留下不完整文件，请检查所选位置" : "导出失败，源日志未修改";
                        finishSession(current, safe, safe, true);
                    }
                }
            });
            return true;
        }

        void close() { close(true); }

        void detach() { close(false); }

        private void close(boolean finishPage) {
            if (closed) return;
            closed = true;
            generation++;
            Pending current = session;
            if (current != null && !current.finalized) {
                SessionState previous = current.state;
                cancelSession(current, host);
                if (previous == SessionState.WAITING_RESULT) {
                    host.executeCancellation(new Runnable() { @Override public void run() { finishSession(current, null, null, false); } });
                }
            }
            if (finishPage) host.dismiss();
            else host.detach();
            presented = false;
        }

        private boolean isCurrent(long ticket) {
            return !closed && generation == ticket;
        }
        private void renderIfOpen() { if (!closed && presented) render(); }
        private boolean isBusy() { return session != null && !session.finalized; }
        private boolean isCurrentSessionResult(Pending value) {
            return !closed && session == value && value.token > 0 && generation == value.generation;
        }
        private void render() {
            Pending pending = session;
            boolean busy = pending != null && !pending.finalized;
            String status = message;
            if (scanning) status = "正在读取日志列表…";
            else if (deleting) status = "正在删除日志…";
            else if (busy && !pending.snapshotCleanupFailed) {
                switch (pending.state) {
                    case PREPARING: status = "正在准备完整日志…"; break;
                    case WAITING_RESULT: status = "请选择本地保存位置"; break;
                    case WRITING: status = "正在写入日志…"; break;
                    default: status = "正在结束导出…"; break;
                }
            }
            host.render(new PageState(result, selected, preview, detail, busy || deleting, status, previewNotice, scanning, selecting, chosen));
        }

        private void finishSession(final Pending value, final String resultMessage, final String toastMessage, boolean showResult) {
            synchronized (value.lock) {
                if (value.finalized || value.finishing) return;
                value.finishing = true;
                value.state = SessionState.FINALIZING;
            }
            Throwable failure = null;
            for (ManagedResource resource : value.resourcesSnapshot()) failure = closeResource(value, resource, failure);
            boolean snapshotCleaned = value.snapshot == null || host.deleteSnapshot(value.cacheDirectory, value.snapshot);
            if (!snapshotCleaned) failure = failure == null ? new IOException("无法清理导出快照") : failure;
            if (!snapshotCleaned) {
                value.snapshotCleanupFailed = true;
                synchronized (value.lock) { value.finishing = false; value.state = SessionState.CANCELLED; }
                for (final Controller observer : value.controllersSnapshot()) observer.host.postMain(new Runnable() {
                    @Override public void run() {
                        if (!observer.closed && observer.session == value) {
                            observer.message = "临时日志文件清理失败，导出仍在处理中";
                            observer.renderIfOpen();
                        }
                    }
                });
                return;
            }
            final boolean presentResult = showResult;
            synchronized (LOCK) {
                String path = canonical(value.snapshot);
                if (path != null) ACTIVE_SNAPSHOTS.remove(path);
                Object ownerValue = value.owner.get();
                if (ownerValue != null && ACTIVE_EXPORTS.get(ownerValue) == value) ACTIVE_EXPORTS.remove(ownerValue);
            }
            synchronized (value.lock) { value.finalized = true; value.finishing = false; value.state = SessionState.IDLE; }
            for (final Controller observer : value.controllersSnapshot()) {
                if (observer.session == value) observer.session = null;
                if (observer != this) observer.host.postMain(new Runnable() {
                    @Override public void run() { observer.renderIfOpen(); }
                });
            }
            host.postMain(new Runnable() {
                @Override public void run() {
                    if (closed) return;
                    boolean current = generation == value.generation && session == null;
                    if (presentResult && current && resultMessage != null) {
                        if (value.saved) {
                            selecting = false;
                            chosen.clear();
                        }
                        message = resultMessage;
                        if (toastMessage != null) host.toast(toastMessage);
                    }
                    renderIfOpen();
                }
            });
        }
    }

    private interface SnapshotJob { File run() throws Exception; }

    private enum SessionState { PREPARING, WAITING_RESULT, WRITING, CANCELLED, FINALIZING, IDLE }

    private static final class Pending {
        boolean saved;
        final Object lock = new Object();
        final long token;
        final LogStore.Entry entry;
        volatile File snapshot;
        final WeakReference<Object> owner;
        final long generation;
        final File cacheDirectory;
        volatile SessionState state = SessionState.PREPARING;
        volatile boolean cancelled;
        volatile boolean finalized;
        volatile boolean finishing;
        volatile boolean snapshotCleanupFailed;
        volatile boolean targetCleanupFailed;
        volatile boolean targetMayExist;
        volatile Object uri;
        private final List<ManagedResource> resources = new ArrayList<ManagedResource>();
        private final List<WeakReference<Controller>> controllers = new ArrayList<WeakReference<Controller>>();
        Pending(long token, LogStore.Entry entry, File snapshot, WeakReference<Object> owner, long generation, File cacheDirectory) {
            this.token = token;
            this.entry = entry;
            this.snapshot = snapshot;
            this.owner = owner;
            this.generation = generation;
            this.cacheDirectory = cacheDirectory;
        }
        void setSnapshot(File value) {
            snapshot = value;
            synchronized (LOCK) { String path = canonical(value); if (path != null && !ACTIVE_SNAPSHOTS.contains(path)) ACTIVE_SNAPSHOTS.add(path); }
            synchronized (lock) { if (!cancelled) state = SessionState.WAITING_RESULT; }
        }
        void setState(SessionState value) { synchronized (lock) { if (!cancelled || value == SessionState.FINALIZING) state = value; } }
        boolean isCancelled() { synchronized (lock) { return cancelled || finalized; } }
        void addResource(ManagedResource value) { synchronized (lock) { resources.add(value); } }
        void removeResource(ManagedResource value) { synchronized (lock) { resources.remove(value); } }
        List<ManagedResource> resourcesSnapshot() { synchronized (lock) { return new ArrayList<ManagedResource>(resources); } }
        void addController(Controller value) { synchronized (lock) { controllers.add(new WeakReference<Controller>(value)); } }
        List<Controller> controllersSnapshot() {
            synchronized (lock) {
                List<Controller> values = new ArrayList<Controller>();
                for (WeakReference<Controller> reference : controllers) {
                    Controller value = reference.get();
                    if (value != null) values.add(value);
                }
                return values;
            }
        }
    }

    private static final class ManagedResource {
        final Closeable stream;
        final AtomicBoolean closing = new AtomicBoolean();
        final CountDownLatch closed = new CountDownLatch(1);
        volatile IOException closeFailure;
        ManagedResource(Closeable stream) { this.stream = stream; }
        void close() throws IOException {
            if (closing.compareAndSet(false, true)) {
                try { stream.close(); }
                catch (Throwable error) {
                    closeFailure = error instanceof IOException ? (IOException) error : new IOException("资源关闭失败", error);
                } finally { closed.countDown(); }
            } else {
                try { closed.await(); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new IOException("等待资源关闭失败", interrupted); }
            }
            if (closeFailure != null) throw closeFailure;
        }
    }

    private static ManagedResource registerResource(Pending session, Closeable stream) throws IOException {
        if (stream == null) throw new IOException("导出资源不可用");
        ManagedResource resource = new ManagedResource(stream);
        synchronized (session.lock) {
            if (!session.cancelled && !session.finalized) { session.resources.add(resource); return resource; }
        }
        try { resource.close(); } catch (IOException ignored) { }
        return null;
    }

    private static void ensureNotCancelled(Pending session) throws IOException {
        if (session.isCancelled()) throw new IOException("导出已取消");
    }

    private static Throwable closeResource(Pending session, ManagedResource resource, Throwable failure) {
        if (resource == null) return failure;
        try { resource.close(); }
        catch (Throwable error) { if (failure == null) failure = error; else if (failure != error) failure.addSuppressed(error); }
        finally { session.removeResource(resource); }
        return failure;
    }

    private static void cancelSession(Pending session, ControllerHost host) {
        List<ManagedResource> resources;
        synchronized (session.lock) {
            if (session.finalized) return;
            session.cancelled = true;
            session.state = SessionState.CANCELLED;
            resources = session.resourcesSnapshot();
        }
        for (final ManagedResource resource : resources) {
            host.executeCancellation(new Runnable() { @Override public void run() { try { resource.close(); } catch (Throwable ignored) { } } });
        }
    }

    /**
     * Builds a framework listener proxy. Android keeps adding default methods to listener interfaces
     * (API 36 added OnLongClickListener.onLongClickUseDefaultHapticFeedback), and a proxy receives those
     * calls too, so every method other than the callback must return a value its return type can unbox.
     */
    static Object listenerProxy(Class<?> type, final String callbackName, final Runnable callback,
            final Object callbackResult, final String label) {
        return Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type },
            (proxy, method, args) -> {
                String name = method.getName();
                int arity = method.getParameterTypes().length;
                if (callbackName.equals(name)) { callback.run(); return callbackResult; }
                if ("hashCode".equals(name) && arity == 0) return System.identityHashCode(proxy);
                if ("equals".equals(name) && arity == 1) return proxy == args[0];
                if ("toString".equals(name) && arity == 0) return label;
                return neutralResult(method);
            });
    }

    static Object neutralResult(Method method) {
        Class<?> type = method.getReturnType();
        if (!type.isPrimitive() || type == void.class) return null;
        if (type == boolean.class) {
            // Matches the framework default: keep the system haptic feedback for a handled long press.
            return "onLongClickUseDefaultHapticFeedback".equals(method.getName()) ? Boolean.TRUE : Boolean.FALSE;
        }
        if (type == char.class) return Character.valueOf('\0');
        if (type == byte.class) return Byte.valueOf((byte) 0);
        if (type == short.class) return Short.valueOf((short) 0);
        if (type == int.class) return Integer.valueOf(0);
        if (type == long.class) return Long.valueOf(0L);
        if (type == float.class) return Float.valueOf(0f);
        return Double.valueOf(0d);
    }

    private static String canonical(File file) {
        if (file == null) return null;
        try { return file.getCanonicalPath(); } catch (IOException ignored) { return file.getAbsolutePath(); }
    }

    private static Object findTaggedView(Object view) {
        if (view == null) return null;
        try {
            Object tag = view.getClass().getMethod("getTag").invoke(view);
            if (ENTRY_TAG.equals(tag)) return view;
        } catch (Throwable ignored) { }
        try {
            int count = ((Number) view.getClass().getMethod("getChildCount").invoke(view)).intValue();
            Method childAt = view.getClass().getMethod("getChildAt", int.class);
            for (int index = 0; index < count; index++) {
                Object found = findTaggedView(childAt.invoke(view, index));
                if (found != null) return found;
            }
        } catch (Throwable ignored) { }
        return null;
    }

    private static void toastFromFragment(Object fragment, String message) {
        try {
            Object activity = fragment.getClass().getMethod("getActivity").invoke(fragment);
            if (activity != null) AndroidHost.toast(activity, message);
        } catch (Throwable ignored) { }
    }

    private static boolean deleteSnapshot(File cacheDirectory, File file) {
        return deleteSnapshot(cacheDirectory, file, new LogStore.CanonicalPaths() {
            @Override public String canonicalPath(File value) throws IOException { return value.getCanonicalPath(); }
        });
    }

    private static boolean deleteSnapshot(File cacheDirectory, File file, LogStore.CanonicalPaths paths) {
        if (file == null) return true;
        try {
            LogStore.assertSnapshot(cacheDirectory, file, paths);
            if (file.exists() && !file.delete()) return false;
            return true;
        } catch (Throwable ignored) { return false; }
    }

    static void deleteSnapshotForTest(File file) {
        File root = file == null || file.getParentFile() == null ? null : file.getParentFile().getParentFile();
        deleteSnapshot(root, file);
        synchronized (LOCK) { String path = canonical(file); if (path != null) ACTIVE_SNAPSHOTS.remove(path); }
    }
    static boolean deleteSnapshotForTest(File cacheDirectory, File file, LogStore.CanonicalPaths paths) {
        return deleteSnapshot(cacheDirectory, file, paths);
    }

    static void cleanupOrphanSnapshots(File cacheDirectory) {
        cleanupOrphanSnapshots(cacheDirectory, new LogStore.CanonicalPaths() {
            @Override public String canonicalPath(File value) throws IOException { return value.getCanonicalPath(); }
        });
    }

    static void cleanupOrphanSnapshots(File cacheDirectory, LogStore.CanonicalPaths paths) {
        if (cacheDirectory == null) return;
        File root = new File(cacheDirectory, LogStore.EXPORT_FOLDER);
        if (!root.exists() || !root.isDirectory()) return;
        try {
            String rootPath = paths.canonicalPath(root);
            String cachePath = paths.canonicalPath(cacheDirectory);
            if (!rootPath.startsWith(cachePath + File.separator)) return;
            File[] files = root.listFiles();
            if (files == null) return;
            for (File file : files) {
                boolean active;
                synchronized (LOCK) {
                    active = ACTIVE_SNAPSHOTS.contains(canonical(file));
                    if (!active) for (Pending pending : ACTIVE_EXPORTS.values()) {
                        if (pending != null && !pending.finalized && pending.state == SessionState.PREPARING
                            && cachePath.equals(canonical(pending.cacheDirectory))) { active = true; break; }
                    }
                }
                if (active) continue;
                try { LogStore.assertSnapshot(cacheDirectory, file, paths); } catch (IOException invalid) { continue; }
                String target = paths.canonicalPath(file);
                if (target.startsWith(rootPath + File.separator) && file.isFile()) file.delete();
            }
        } catch (Throwable ignored) { }
    }

    interface PageLaunchCalls {
        Class<?> settingsActivityClass() throws Exception;
        Object newExplicitIntent(Object context, Class<?> targetClass) throws Exception;
        void putBooleanExtra(Object intent, String key, boolean value) throws Exception;
        void addFlags(Object intent, int flags) throws Exception;
        void startActivity(Object fragment, Object intent) throws Exception;
        boolean isSettingsActivity(Object activity) throws Exception;
        Object activityIntent(Object activity) throws Exception;
        boolean booleanExtraIsTrue(Object intent, String key) throws Exception;
    }

    private static final class ReflectivePageLaunchCalls implements PageLaunchCalls {
        @Override public Class<?> settingsActivityClass() throws Exception { return Class.forName(SETTINGS_ACTIVITY); }
        @Override public Object newExplicitIntent(Object context, Class<?> targetClass) throws Exception {
            return Class.forName("android.content.Intent")
                .getConstructor(Class.forName("android.content.Context"), Class.class).newInstance(context, targetClass);
        }
        @Override public void putBooleanExtra(Object intent, String key, boolean value) throws Exception {
            intent.getClass().getMethod("putExtra", String.class, boolean.class).invoke(intent, key, value);
        }
        @Override public void addFlags(Object intent, int flags) throws Exception {
            intent.getClass().getMethod("addFlags", int.class).invoke(intent, flags);
        }
        @Override public void startActivity(Object fragment, Object intent) throws Exception {
            fragment.getClass().getMethod("startActivity", Class.forName("android.content.Intent")).invoke(fragment, intent);
        }
        @Override public boolean isSettingsActivity(Object activity) throws Exception { return settingsActivityClass().isInstance(activity); }
        @Override public Object activityIntent(Object activity) throws Exception {
            return activity.getClass().getMethod("getIntent").invoke(activity);
        }
        @Override public boolean booleanExtraIsTrue(Object intent, String key) throws Exception {
            if (intent == null) return false;
            Object extras = intent.getClass().getMethod("getExtras").invoke(intent);
            if (extras == null) return false;
            Object value = extras.getClass().getMethod("get", String.class).invoke(extras, key);
            return value instanceof Boolean && ((Boolean) value).booleanValue();
        }
    }

    interface AndroidCalls {
        Object newIntent(String action) throws Exception;
        void addCategory(Object intent, String category) throws Exception;
        void setType(Object intent, String mimeType) throws Exception;
        void putStringExtra(Object intent, String key, String value) throws Exception;
        void putBooleanExtra(Object intent, String key, boolean value) throws Exception;
        void startActivityForResult(Object fragment, Object intent, int requestCode) throws Exception;
        OutputStream openTarget(Object context, Object uri) throws Exception;
        int deleteTarget(Object context, Object uri) throws Exception;
    }

    static final class ThemeColors {
        final Object background;
        final Object surface;
        final Object onSurface;
        final Object secondary;
        final Object divider;
        final Object primary;
        final Object onPrimary;
        final Object tonal;
        final Object onTonal;
        final int backgroundColor;
        final int surfaceColor;
        final int dividerColor;
        ThemeColors(Object background, Object surface, Object onSurface, Object secondary, Object divider,
                    Object primary, Object onPrimary, Object tonal, Object onTonal,
                    int backgroundColor, int surfaceColor, int dividerColor) {
            this.background = background; this.surface = surface; this.onSurface = onSurface;
            this.secondary = secondary; this.divider = divider; this.primary = primary; this.onPrimary = onPrimary;
            this.tonal = tonal; this.onTonal = onTonal; this.backgroundColor = backgroundColor;
            this.surfaceColor = surfaceColor; this.dividerColor = dividerColor;
        }
        /** Level colors stay recognisable (red / amber / green) and switch to lighter tones on dark backgrounds. */
        int levelColor(int level) {
            boolean dark = luminance(backgroundColor) < 0.5;
            if (level == LogStore.LEVEL_ERROR) return dark ? 0xfff28b82 : 0xffc5221f;
            if (level == LogStore.LEVEL_WARNING) return dark ? 0xfffdd663 : 0xffb06000;
            return dark ? 0xff81c995 : 0xff137333;
        }
        private static double luminance(int color) {
            return (0.299 * ((color >> 16) & 0xff) + 0.587 * ((color >> 8) & 0xff) + 0.114 * (color & 0xff)) / 255.0;
        }
    }

    static final class PageInsets {
        final int left;
        final int top;
        final int right;
        final int systemBottom;
        final int imeBottom;
        PageInsets(int left, int top, int right, int systemBottom, int imeBottom) {
            this.left = left; this.top = top; this.right = right;
            this.systemBottom = systemBottom; this.imeBottom = imeBottom;
        }
    }

    static final class NativePage {
        final Object activity;
        final Object coordinator;
        final Object toolbar;
        final Object root;
        final Object scroll;
        final Object status;
        final Object body;
        final Object refreshButton;
        final Object exportAllButton;
        final Object selectButton;
        final Object deleteButton;
        final List<Object> controls = new ArrayList<Object>();
        final List<Object> checkboxes = new ArrayList<Object>();
        Object selectionActions, selectAll, exportChosen, deleteChosen;
        PageState rendered;
        int listScrollY;

        NativePage(Object activity, Object coordinator, Object toolbar, Object root, Object scroll, Object status,
                   Object body, Object refreshButton, Object exportAllButton, Object selectButton, Object deleteButton) {
            this.activity = activity; this.coordinator = coordinator; this.toolbar = toolbar;
            this.root = root; this.scroll = scroll; this.status = status; this.body = body; this.selectButton = selectButton;
            this.refreshButton = refreshButton; this.exportAllButton = exportAllButton; this.deleteButton = deleteButton;
        }
    }

    interface AndroidUiCalls {
        Object invoke(Object receiver, String method, String[] parameterTypes, Object[] arguments) throws Exception;
        Object construct(String className, String[] parameterTypes, Object[] arguments) throws Exception;
        boolean isInstance(Object value, String className) throws Exception;
        Object staticField(String className, String name) throws Exception;
        Object clickListener(Runnable callback) throws Exception;
        Object longClickListener(Runnable callback) throws Exception;
        Object dialogClickListener(Runnable callback) throws Exception;
        float density(Object context) throws Exception;
        int sdkInt();
        Object registerBack(Object activity, Runnable callback) throws Exception;
        void unregisterBack(Object activity, Object registration) throws Exception;
        PageInsets readInsets(Object insets) throws Exception;
        int[] padding(Object view) throws Exception;
        void setPadding(Object view, int left, int top, int right, int bottom) throws Exception;
        boolean isAttached(Object view) throws Exception;
        void requestApplyInsets(Object view) throws Exception;
        void finish(Object activity) throws Exception;
        void toast(Object activity, String message) throws Exception;
    }

    static final class AndroidHost implements ControllerHost {
        private final WeakReference<Object> owner;
        private final WeakReference<Object> activity;
        private final AndroidCalls calls;
        private final AndroidUiCalls ui;
        private Controller controller;
        private NativePage page;
        private ThemeColors colors;
        private Object backRegistration;
        private int[] rootBasePadding;
        private boolean detached;
        private boolean failed;
        private boolean finished;
        private File cacheDirectory;

        AndroidHost(Object owner, Object activity) { this(owner, activity, new ReflectiveAndroidCalls(), androidUiCalls); }
        AndroidHost(Object owner, Object activity, AndroidCalls calls) { this(owner, activity, calls, androidUiCalls); }
        AndroidHost(Object owner, Object activity, AndroidCalls calls, AndroidUiCalls ui) {
            this.owner = new WeakReference<Object>(owner);
            this.activity = new WeakReference<Object>(activity);
            this.calls = calls;
            this.ui = ui;
            try { cacheDirectory = (File) activity.getClass().getMethod("getCacheDir").invoke(activity); }
            catch (Throwable ignored) { }
        }
        @Override public void executeIo(Runnable task) { IO.execute(task); }
        @Override public void executeCancellation(Runnable task) { CANCELLATION.execute(task); }
        @Override public void postMain(Runnable task) {
            try {
                Class<?> handler = Class.forName("android.os.Handler");
                Object main = handler.getConstructor(Class.forName("android.os.Looper"))
                    .newInstance(Class.forName("android.os.Looper").getMethod("getMainLooper").invoke(null));
                handler.getMethod("post", Runnable.class).invoke(main, task);
            } catch (Throwable failure) { task.run(); }
        }
        @Override public void open() {
            Object context = activity.get();
            if (context == null || page != null || detached || failed) return;
            try {
                colors = resolveThemeColors(context, ui);
                page = NativePageUi.openPage(context, colors, new Runnable() {
                    @Override public void run() { if (controller != null) controller.back(); }
                }, new Runnable() {
                    @Override public void run() { if (controller != null) controller.refresh(); }
                }, new Runnable() {
                    @Override public void run() { if (controller != null) controller.exportAll(cacheDirectory); }
                }, new Runnable() {
                    @Override public void run() { if (controller != null) controller.startSelection(null); }
                }, new Runnable() {
                    @Override public void run() { if (controller != null) controller.deleteSelected(); }
                }, ui);
                if (page == null || page.root == null || page.body == null) throw new IOException("日志页不可用");
                rootBasePadding = ui.padding(page.root);
                if (ui.sdkInt() >= 33) backRegistration = ui.registerBack(context, new Runnable() {
                    @Override public void run() { if (controller != null) controller.back(); }
                });
                ui.requestApplyInsets(page.root);
            } catch (Throwable failure) { failPage(); }
        }
        @Override public void dismiss() {
            releasePage();
            Object context = activity.get();
            if (!finished && context != null) {
                finished = true;
                finishActivityOnce(context, ui);
            }
        }
        static void toast(Object context, String message) { try { androidUiCalls.toast(context, message); } catch (Throwable ignored) { } }
        @Override public void detach() {
            detached = true;
            releasePage();
        }
        private void releasePage() {
            Object context = activity.get();
            if (context != null && backRegistration != null) {
                Object registration = backRegistration;
                backRegistration = null;
                try { ui.unregisterBack(context, registration); } catch (Throwable ignored) { }
            } else backRegistration = null;
            if (page != null) {
                NativePage previous = page;
                page = null;
                try { NativePageUi.detachPage(previous, ui); } catch (Throwable ignored) { }
            }
            rootBasePadding = null;
            colors = null;
        }
        private void failPage() {
            if (failed) return;
            failed = true;
            releasePage();
            Object context = activity.get();
            if (context == null) return;
            try { ui.toast(context, "日志页暂不可用"); } catch (Throwable ignored) { }
            if (!finished) {
                finished = true;
                finishActivityOnce(context, ui);
            }
        }
        @Override public void render(final PageState state) {
            if (page == null || colors == null || detached || failed) return;
            try {
                NativePageUi.renderPage(page, state, colors, controller, cacheDirectory, ui);
            } catch (Throwable failure) { failPage(); }
        }
        @Override public void toast(String message) {
            Object context = activity.get();
            if (context != null) try { ui.toast(context, message); } catch (Throwable ignored) { }
        }
        @Override public void confirm(String title, String message, String action, Runnable onConfirm) {
            Object context = activity.get();
            if (context == null || page == null || detached || failed) return;
            String text = "java.lang.CharSequence";
            String listener = "android.content.DialogInterface$OnClickListener";
            try {
                Object builder = ui.construct("androidx.appcompat.app.AlertDialog$Builder",
                    new String[] { "android.content.Context" }, new Object[] { context });
                ui.invoke(builder, "setTitle", new String[] { text }, new Object[] { title });
                ui.invoke(builder, "setMessage", new String[] { text }, new Object[] { message });
                ui.invoke(builder, "setNegativeButton", new String[] { text, listener }, new Object[] { "取消", null });
                ui.invoke(builder, "setPositiveButton", new String[] { text, listener },
                    new Object[] { action, ui.dialogClickListener(onConfirm) });
                ui.invoke(builder, "show", new String[0], new Object[0]);
            } catch (Throwable failure) { toast("无法打开删除确认"); }
        }
        void applyPageInsets(Object callbackView, Object insets) {
            if (page == null || detached || failed || insets == null) return;
            try {
                if (!ui.isAttached(page.root) || rootBasePadding == null) return;
                PageInsets value = ui.readInsets(insets);
                if (value == null) return;
                ui.setPadding(page.root, value.left, rootBasePadding[1], value.right, Math.max(value.imeBottom, value.systemBottom));
            } catch (Throwable ignored) { }
        }
        @Override public void copy(String text) throws Exception {
            Object context = activity.get();
            if (context == null) throw new IOException("宿主已关闭");
            Object manager = context.getClass().getMethod("getSystemService", String.class).invoke(context, "clipboard");
            Class<?> clipData = Class.forName("android.content.ClipData");
            Object clip = clipData.getMethod("newPlainText", CharSequence.class, CharSequence.class).invoke(null, "wakeup-noads-log", text);
            manager.getClass().getMethod("setPrimaryClip", clipData).invoke(manager, clip);
        }
        @Override public void launchDocument(String title, int requestCode) throws Exception {
            Object activityOwner = owner.get();
            Object context = activity.get();
            if (activityOwner == null || context == null || activityOwner != context) throw new IOException("宿主已关闭");
            launchDocumentRequest(calls, activityOwner, title, requestCode);
        }
        @Override public boolean isContentUri(Object uri) {
            if (uri == null) return false;
            try { return "content".equals(uri.getClass().getMethod("getScheme").invoke(uri)); }
            catch (Throwable ignored) { return false; }
        }
        @Override public OutputStream openTarget(Object uri) throws Exception {
            Object context = activity.get();
            if (context == null) throw new IOException("宿主已关闭");
            return calls.openTarget(context, uri);
        }
        @Override public void deleteTarget(Object uri) throws Exception {
            if (!deleteTargetChecked(uri)) throw new IOException("无法清理不完整导出文件");
        }
        @Override public boolean deleteTargetChecked(Object uri) throws Exception {
            Object context = activity.get();
            if (context == null) throw new IOException("宿主已关闭");
            return calls.deleteTarget(context, uri) > 0;
        }
        private static Object launchDocumentRequest(AndroidCalls calls, Object activity, String title, int requestCode) throws Exception {
            Object intent = calls.newIntent("android.intent.action.CREATE_DOCUMENT");
            calls.addCategory(intent, "android.intent.category.OPENABLE");
            calls.setType(intent, "text/plain");
            calls.putStringExtra(intent, "android.intent.extra.TITLE", title);
            calls.putBooleanExtra(intent, "android.intent.extra.LOCAL_ONLY", true);
            calls.startActivityForResult(activity, intent, requestCode);
            return intent;
        }
    }

    private static ThemeColors resolveThemeColors(Object context, AndroidUiCalls ui) throws Exception {
        String packageName = String.valueOf(ui.invoke(context, "getPackageName", new String[0], new Object[0]));
        Object background = resolveThemeColorStateList(context, "android", "colorBackground", ui);
        Object surface = resolveThemeColorStateList(context, packageName, "colorSurface", ui);
        Object onSurface = resolveThemeColorStateList(context, packageName, "colorOnSurface", ui);
        Object secondary = resolveThemeColorStateList(context, packageName, "colorOnSurfaceVariant", ui);
        Object divider = resolveThemeColorStateList(context, packageName, "colorOutlineVariant", ui);
        Object primary = resolveThemeColorStateList(context, packageName, "colorPrimary", ui);
        Object onPrimary = resolveThemeColorStateList(context, packageName, "colorOnPrimary", ui);
        Object tonal = resolveThemeColorStateList(context, packageName, "colorSecondaryContainer", ui);
        Object onTonal = resolveThemeColorStateList(context, packageName, "colorOnSecondaryContainer", ui);
        return new ThemeColors(background, surface, onSurface, secondary, divider, primary, onPrimary, tonal, onTonal,
            ((Number) ui.invoke(background, "getDefaultColor", new String[0], new Object[0])).intValue(),
            ((Number) ui.invoke(surface, "getDefaultColor", new String[0], new Object[0])).intValue(),
            ((Number) ui.invoke(divider, "getDefaultColor", new String[0], new Object[0])).intValue());
    }

    private static Object resolveThemeColorStateList(Object context, String resourcePackage, String attribute,
                                                      AndroidUiCalls ui) throws Exception {
        Object resources = ui.invoke(context, "getResources", new String[0], new Object[0]);
        int id = ((Number) ui.invoke(resources, "getIdentifier", new String[] {
            "java.lang.String", "java.lang.String", "java.lang.String"
        }, new Object[] { attribute, "attr", resourcePackage })).intValue();
        if (id == 0) throw new IOException("主题属性不可用");
        Object theme = ui.invoke(context, "getTheme", new String[0], new Object[0]);
        Object typed = ui.invoke(theme, "obtainStyledAttributes", new String[] { "[I" },
            new Object[] { new int[] { id } });
        try {
            Object value = ui.invoke(typed, "getColorStateList", new String[] { "int" }, new Object[] { 0 });
            if (value == null) throw new IOException("主题颜色不可用");
            return value;
        } finally { ui.invoke(typed, "recycle", new String[0], new Object[0]); }
    }

    private static final class NativePageUi {
        private static final String VIEW = "android.view.View";
        private static final String VIEW_GROUP = "android.view.ViewGroup";
        private static final String VIEW_PARAMS = "android.view.ViewGroup$LayoutParams";
        private static final String CONTEXT = "android.content.Context";
        private static final String COLOR_STATE_LIST = "android.content.res.ColorStateList";
        private static final String APP_BAR = "com.google.android.material.appbar.AppBarLayout";
        private static final String TOOLBAR = "com.google.android.material.appbar.MaterialToolbar";
        private static final String RECYCLER = "androidx.recyclerview.widget.RecyclerView";
        private static final String DRAWABLE = "android.graphics.drawable.Drawable";
        private static final int GRAVITY_CENTER = 17;
        private static final int GRAVITY_CENTER_VERTICAL = 16;
        private static final int GRAVITY_END_VERTICAL = 0x800015;

        static NativePage openPage(Object activity, ThemeColors colors, Runnable toolbarBack, Runnable refresh,
                                   Runnable exportAll, Runnable select, Runnable delete, AndroidUiCalls ui) throws Exception {
            Object coordinator = invoke(ui, activity, "o00000O0");
            Object recycler = invoke(ui, activity, "o000000o");
            if (coordinator == null || recycler == null || !ui.isInstance(recycler, RECYCLER)
                || invoke(ui, recycler, "getParent") != coordinator) throw new IOException("原生页面容器不可用");

            Object appBar = null;
            int childCount = ((Number) invoke(ui, coordinator, "getChildCount")).intValue();
            for (int index = 0; index < childCount; index++) {
                Object child = invoke(ui, coordinator, "getChildAt", new String[] { "int" }, new Object[] { index });
                if (ui.isInstance(child, APP_BAR)) {
                    if (appBar != null) throw new IOException("原生页面容器不可用");
                    appBar = child;
                }
            }
            Object toolbar = appBar == null ? null : findDescendant(appBar, TOOLBAR, ui);
            if (appBar == null || toolbar == null || invoke(ui, appBar, "getParent") != coordinator
                || invoke(ui, toolbar, "getParent") == null) throw new IOException("原生页面容器不可用");

            Object params = invoke(ui, recycler, "getLayoutParams");
            String coordinatorParams = "androidx.coordinatorlayout.widget.CoordinatorLayout$LayoutParams";
            if (params == null || !ui.isInstance(params, coordinatorParams)) throw new IOException("原生页面布局不可用");

            // ScrollingViewBehavior adds the collapsible height to its child's viewport.
            // Pin this Activity's toolbar so the batch actions fit even when the list is short.
            Object appBarParams = invoke(ui, toolbar, "getLayoutParams");
            if (!ui.isInstance(appBarParams, APP_BAR + "$LayoutParams")) throw new IOException("原生工具栏布局不可用");
            try {
                invoke(ui, appBarParams, "OooO0oO", new String[] { "int" }, new Object[] { 0 });
            } catch (NoSuchMethodException missing) {
                invoke(ui, appBarParams, "setScrollFlags", new String[] { "int" }, new Object[] { 0 });
            }
            invoke(ui, toolbar, "setLayoutParams", new String[] { VIEW_PARAMS }, new Object[] { appBarParams });

            Object root = linear(activity, 1, ui);
            invoke(ui, root, "setBackgroundColor", new String[] { "int" }, new Object[] { colors.backgroundColor });
            Object status = text(activity, "", 14, colors.secondary, ui);
            visible(ui, status, false);
            padding(ui, status, dp(activity, 24, ui), dp(activity, 8, ui), dp(activity, 24, ui), dp(activity, 8, ui));
            add(ui, root, status, newLayoutParams(ui, -1, -2));
            Object scroll = construct(ui, "androidx.core.widget.NestedScrollView", CONTEXT, activity);
            invoke(ui, scroll, "setFillViewport", new String[] { "boolean" }, new Object[] { Boolean.TRUE });
            invoke(ui, scroll, "setClipToPadding", new String[] { "boolean" }, new Object[] { Boolean.TRUE });
            invoke(ui, scroll, "setBackgroundColor", new String[] { "int" }, new Object[] { colors.backgroundColor });
            Object body = construct(ui, "android.widget.LinearLayout", CONTEXT, activity);
            invoke(ui, body, "setOrientation", new String[] { "int" }, new Object[] { 1 });
            invoke(ui, body, "setPadding", new String[] { "int", "int", "int", "int" },
                new Object[] { dp(activity, 16, ui), dp(activity, 8, ui), dp(activity, 16, ui), dp(activity, 12, ui) });
            invoke(ui, body, "setClipToPadding", new String[] { "boolean" }, new Object[] { Boolean.TRUE });
            add(ui, scroll, body, newLayoutParams(ui, -1, -2));
            add(ui, root, scroll, linearParams(ui, -1, 0, 1));

            Object recyclerParent = invoke(ui, recycler, "getParent");
            invoke(ui, recyclerParent, "removeView", new String[] { VIEW }, new Object[] { recycler });
            invoke(ui, coordinator, "addView", new String[] { VIEW, VIEW_PARAMS }, new Object[] { root, params });
            invoke(ui, toolbar, "setTitle", new String[] { "java.lang.CharSequence" }, new Object[] { "本地日志" });
            setNavigationClick(ui, toolbar, toolbarBack);
            Object refreshButton = iconButton(activity, "gu", "刷新", colors.onSurface,
                "selectableItemBackgroundBorderless", ui);
            setClick(ui, refreshButton, refresh);
            int iconSize = dp(activity, 48, ui);
            Object toolbarParams = ui.construct("androidx.appcompat.widget.Toolbar$LayoutParams",
                new String[] { "int", "int", "int" }, new Object[] { iconSize, iconSize, GRAVITY_END_VERTICAL });
            add(ui, toolbar, refreshButton, toolbarParams);
            // End-gravity Toolbar children stack leftwards in add order.
            Object exportAllButton = iconButton(activity, "g3", "全部导出", colors.onSurface,
                "selectableItemBackgroundBorderless", ui);
            setClick(ui, exportAllButton, exportAll);
            add(ui, toolbar, exportAllButton, ui.construct("androidx.appcompat.widget.Toolbar$LayoutParams",
                new String[] { "int", "int", "int" }, new Object[] { iconSize, iconSize, GRAVITY_END_VERTICAL }));
            Object selectButton = text(activity, "选择", 15, colors.primary, ui);
            invoke(ui, selectButton, "setGravity", new String[] { "int" }, new Object[] { GRAVITY_CENTER });
            padding(ui, selectButton, dp(activity, 10, ui), 0, dp(activity, 10, ui), 0);
            setRipple(activity, selectButton, "selectableItemBackground", ui);
            setClick(ui, selectButton, select);
            add(ui, toolbar, selectButton, ui.construct("androidx.appcompat.widget.Toolbar$LayoutParams",
                new String[] { "int", "int", "int" }, new Object[] { -2, iconSize, GRAVITY_END_VERTICAL }));
            Object deleteButton = iconButton(activity, "gn", "删除", colors.onSurface,
                "selectableItemBackgroundBorderless", ui);
            setClick(ui, deleteButton, delete);
            add(ui, toolbar, deleteButton, ui.construct("androidx.appcompat.widget.Toolbar$LayoutParams",
                new String[] { "int", "int", "int" }, new Object[] { iconSize, iconSize, GRAVITY_END_VERTICAL }));
            for (Object action : new Object[] { refreshButton, exportAllButton, selectButton, deleteButton }) visible(ui, action, false);
            return new NativePage(activity, coordinator, toolbar, root, scroll, status, body, refreshButton,
                exportAllButton, selectButton, deleteButton);
        }

        static void renderPage(NativePage page, PageState state, ThemeColors colors, Controller controller,
                               File cacheDirectory, AndroidUiCalls ui) throws Exception {
            setText(ui, page.status, state.message);
            visible(ui, page.status, !state.message.isEmpty());
            if (state.scanning && page.rendered == null) return;
            boolean detail = state.detail && state.selected != null;
            boolean selecting = !detail && state.selecting;
            boolean hasEntries = !state.result.entries.isEmpty();
            invoke(ui, page.toolbar, "setTitle", new String[] { "java.lang.CharSequence" },
                new Object[] { selecting ? "已选 " + state.chosen.size() + " 条" : detail ? "日志详情" : "本地日志" });
            visible(ui, page.refreshButton, !detail && !selecting);
            visible(ui, page.exportAllButton, !detail && !selecting && hasEntries);
            visible(ui, page.selectButton, !detail && !selecting && hasEntries);
            visible(ui, page.deleteButton, detail);

            PageState previous = page.rendered;
            boolean rebuild = previous == null || previous.result != state.result || previous.selected != state.selected
                || previous.selecting != selecting || !previous.preview.equals(state.preview)
                || !previous.previewNotice.equals(state.previewNotice);
            if (rebuild) {
                if (detail && previous != null && !previous.detail)
                    page.listScrollY = ((Number) invoke(ui, page.scroll, "getScrollY")).intValue();
                page.controls.clear();
                page.checkboxes.clear();
                if (page.selectionActions != null) {
                    invoke(ui, page.root, "removeView", new String[] { VIEW }, new Object[] { page.selectionActions });
                    page.selectionActions = page.selectAll = page.exportChosen = page.deleteChosen = null;
                }
                invoke(ui, page.body, "removeAllViews");
                if (detail) renderDetail(page, state, colors, controller, cacheDirectory, ui);
                else renderList(page, state, colors, controller, cacheDirectory, ui);
            }
            page.rendered = state;
            if (rebuild || previous.actionsEnabled() != state.actionsEnabled()) {
                for (Object action : new Object[] { page.refreshButton, page.exportAllButton, page.selectButton, page.deleteButton })
                    enabled(ui, action, state.actionsEnabled());
                for (Object control : page.controls) enabled(ui, control, state.actionsEnabled());
            }
            if (selecting) {
                for (int index = 0; index < page.checkboxes.size(); index++) {
                    LogStore.Entry entry = state.result.entries.get(index);
                    boolean checked = state.isChosen(entry);
                    if (rebuild || previous.isChosen(entry) != checked)
                        invoke(ui, page.checkboxes.get(index), "setChecked", new String[] { "boolean" }, new Object[] { checked });
                }
                setText(ui, page.selectAll, state.chosen.size() == state.result.entries.size() ? "取消全选" : "全选");
                enabled(ui, page.selectAll, state.actionsEnabled());
                boolean canAct = state.actionsEnabled() && !state.chosen.isEmpty();
                enabled(ui, page.exportChosen, canAct);
                enabled(ui, page.deleteChosen, canAct);
            }
            if (detail && (previous == null || previous.selected != state.selected)) scrollTo(ui, page.scroll, 0);
            if (!detail && previous != null && previous.detail) {
                // Wait until the list has measured its own height before restoring a deep position.
                invoke(ui, page.scroll, "post", new String[] { "java.lang.Runnable" }, new Object[] { (Runnable) () -> {
                    try {
                        if (page.rendered.result == state.result && !page.rendered.detail && ui.isAttached(page.root))
                            scrollTo(ui, page.scroll, page.listScrollY);
                    } catch (Exception ignored) { }
                } });
            }
        }

        private static void scrollTo(AndroidUiCalls ui, Object scroll, int y) throws Exception {
            invoke(ui, scroll, "scrollTo", new String[] { "int", "int" }, new Object[] { 0, y });
        }

        private static void visible(AndroidUiCalls ui, Object view, boolean visible) throws Exception {
            invoke(ui, view, "setVisibility", new String[] { "int" }, new Object[] { visible ? 0 : 8 });
        }

        private static void enabled(AndroidUiCalls ui, Object view, boolean enabled) throws Exception {
            invoke(ui, view, "setEnabled", new String[] { "boolean" }, new Object[] { enabled });
            invoke(ui, view, "setAlpha", new String[] { "float" }, new Object[] { enabled ? 1f : 0.45f });
        }

        private static void renderList(NativePage page, PageState state, ThemeColors colors, final Controller controller,
                                       final File cacheDirectory, AndroidUiCalls ui) throws Exception {
            Object context = page.activity;
            LogStore.Result result = state.result;
            if (result.hasErrors()) addWarning(page, result.stateText(), colors, ui);
            boolean selecting = state.selecting && !result.entries.isEmpty();
            if (!result.entries.isEmpty()) {
                Object group = card(context, colors, ui);
                Object rows = linear(context, 1, ui);
                add(ui, group, rows, newLayoutParams(ui, -1, -2));
                boolean first = true;
                for (final LogStore.Entry entry : result.entries) {
                    if (!first) addDivider(context, rows, colors.dividerColor, 16, ui);
                    first = false;
                    Object row = selecting ? selectableRow(page, entry, colors, controller, ui)
                        : entryRow(page, entry, colors, controller, cacheDirectory, ui);
                    page.controls.add(row);
                    add(ui, rows, row, newLayoutParams(ui, -1, -2));
                }
                add(ui, page.body, group, cardParams(context, ui));
            } else if (result.readableSources > 0 || !result.hasErrors()) {
                addEmptyState(page, colors, ui);
            }
            if (selecting) addSelectionActions(page, colors, controller, cacheDirectory, ui);
            String packageName = String.valueOf(invoke(ui, context, "getPackageName"));
            Object footer = text(context, "保存位置：Android/data/" + packageName + "/files/" + CrashLog.LOG_DIRECTORY + "/",
                12, colors.secondary, ui);
            padding(ui, footer, dp(context, 8, ui), dp(context, 12, ui), dp(context, 8, ui), dp(context, 8, ui));
            add(ui, page.body, footer, newLayoutParams(ui, -1, -2));
        }

        private static Object entryRow(NativePage page, final LogStore.Entry entry, ThemeColors colors, final Controller controller,
                                       final File cacheDirectory, AndroidUiCalls ui) throws Exception {
            Object context = page.activity;
            LogStore.Summary summary = entry.summary();
            Object row = linear(context, 0, ui);
            invoke(ui, row, "setGravity", new String[] { "int" }, new Object[] { GRAVITY_CENTER_VERTICAL });
            invoke(ui, row, "setMinimumHeight", new String[] { "int" }, new Object[] { dp(context, 64, ui) });
            padding(ui, row, dp(context, 16, ui), dp(context, 10, ui), dp(context, 4, ui), dp(context, 10, ui));
            setRipple(context, row, "selectableItemBackground", ui);
            setClick(ui, row, new Runnable() { @Override public void run() { if (controller != null) controller.select(entry); } });
            setLongClick(ui, row, new Runnable() { @Override public void run() { if (controller != null) controller.longPress(entry); } });
            add(ui, row, entryTexts(context, entry, summary, colors, ui), linearParams(ui, 0, -2, 1));

            int iconSize = dp(context, 48, ui);
            Object copyButton = iconButton(context, "av", "复制", colors.secondary,
                "selectableItemBackgroundBorderless", ui);
            setClick(ui, copyButton, new Runnable() { @Override public void run() { if (controller != null) controller.copy(entry); } });
            Object exportButton = iconButton(context, "g3", "导出", colors.secondary,
                "selectableItemBackgroundBorderless", ui);
            setClick(ui, exportButton, new Runnable() {
                @Override public void run() { if (controller != null) controller.export(entry, cacheDirectory); }
            });
            add(ui, row, copyButton, linearParams(ui, iconSize, iconSize, 0));
            add(ui, row, exportButton, linearParams(ui, iconSize, iconSize, 0));
            page.controls.add(copyButton);
            page.controls.add(exportButton);
            return row;
        }

        /** Multi-select row: a checkbox replaces the per-row actions and the whole row toggles the entry. */
        private static Object selectableRow(NativePage page, final LogStore.Entry entry, ThemeColors colors,
                                            final Controller controller, AndroidUiCalls ui) throws Exception {
            Object context = page.activity;
            Object row = linear(context, 0, ui);
            invoke(ui, row, "setGravity", new String[] { "int" }, new Object[] { GRAVITY_CENTER_VERTICAL });
            invoke(ui, row, "setMinimumHeight", new String[] { "int" }, new Object[] { dp(context, 64, ui) });
            padding(ui, row, dp(context, 4, ui), dp(context, 10, ui), dp(context, 16, ui), dp(context, 10, ui));
            setRipple(context, row, "selectableItemBackground", ui);
            Runnable toggle = new Runnable() { @Override public void run() { if (controller != null) controller.toggle(entry); } };
            setClick(ui, row, toggle);
            setLongClick(ui, row, toggle);
            Object box = construct(ui, "com.google.android.material.checkbox.MaterialCheckBox", CONTEXT, context);
            page.checkboxes.add(box);
            invoke(ui, box, "setClickable", new String[] { "boolean" }, new Object[] { Boolean.FALSE });
            invoke(ui, box, "setFocusable", new String[] { "boolean" }, new Object[] { Boolean.FALSE });
            add(ui, row, box, linearParams(ui, -2, -2, 0));
            add(ui, row, entryTexts(context, entry, entry.summary(), colors, ui), linearParams(ui, 0, -2, 1));
            return row;
        }

        private static void addSelectionActions(NativePage page, ThemeColors colors, final Controller controller,
                                                final File cacheDirectory, AndroidUiCalls ui) throws Exception {
            Object context = page.activity;
            Object actions = linear(context, 0, ui);
            padding(ui, actions, dp(context, 16, ui), dp(context, 4, ui), dp(context, 16, ui), dp(context, 8, ui));
            Object selectAll = selectionButton(context, "全选", colors.onTonal, colors.tonal, ui);
            Object exportChosen = selectionButton(context, "导出所选", colors.onPrimary, colors.primary, ui);
            Object deleteChosen = selectionButton(context, "删除所选", colors.onTonal, colors.tonal, ui);
            setClick(ui, selectAll, new Runnable() { @Override public void run() { if (controller != null) controller.selectAll(); } });
            setClick(ui, exportChosen, new Runnable() {
                @Override public void run() { if (controller != null) controller.exportChosen(cacheDirectory); }
            });
            setClick(ui, deleteChosen, new Runnable() { @Override public void run() { if (controller != null) controller.deleteChosen(); } });
            Object first = linearParams(ui, 0, -2, 1);
            margins(ui, first, 0, 0, dp(context, 4, ui), 0);
            Object middle = linearParams(ui, 0, -2, 1);
            margins(ui, middle, dp(context, 4, ui), 0, dp(context, 4, ui), 0);
            Object last = linearParams(ui, 0, -2, 1);
            margins(ui, last, dp(context, 4, ui), 0, 0, 0);
            add(ui, actions, selectAll, first);
            add(ui, actions, exportChosen, middle);
            add(ui, actions, deleteChosen, last);
            page.selectionActions = actions;
            page.selectAll = selectAll;
            page.exportChosen = exportChosen;
            page.deleteChosen = deleteChosen;
            add(ui, page.root, actions, newLayoutParams(ui, -1, -2));
        }

        private static Object selectionButton(Object context, String value, Object textColor, Object background,
                                              AndroidUiCalls ui) throws Exception {
            Object button = button(context, value, textColor, background, ui);
            invoke(ui, button, "setTextSize", new String[] { "int", "float" }, new Object[] { 2, 14.0f });
            padding(ui, button, dp(context, 8, ui), 0, dp(context, 8, ui), 0);
            return button;
        }

        private static Object entryTexts(Object context, LogStore.Entry entry, LogStore.Summary summary, ThemeColors colors,
                                         AndroidUiCalls ui) throws Exception {
            Object texts = linear(context, 1, ui);
            Object headline = linear(context, 0, ui);
            invoke(ui, headline, "setGravity", new String[] { "int" }, new Object[] { GRAVITY_CENTER_VERTICAL });
            add(ui, headline, levelTag(context, summary.level, colors, ui), linearParams(ui, -2, -2, 0));
            Object title = text(context, summary.title, 16, colors.onSurface, ui);
            add(ui, headline, title, marginParams(context, -2, 8, 0, ui));
            add(ui, texts, headline, newLayoutParams(ui, -1, -2));
            String subtitle = shortTime(entry.modifiedMillis) + " · " + entry.sourceLabel
                + (summary.recordCount() > 1 ? " · 共 " + summary.recordCount() + " 条记录" : "");
            Object subtitleView = text(context, subtitle, 13, colors.secondary, ui);
            add(ui, texts, subtitleView, marginParams(context, -1, 0, 4, ui));
            return texts;
        }

        private static void addWarning(NativePage page, String value, ThemeColors colors, AndroidUiCalls ui) throws Exception {
            Object context = page.activity;
            int color = colors.levelColor(LogStore.LEVEL_WARNING);
            Object line = linear(context, 0, ui);
            invoke(ui, line, "setGravity", new String[] { "int" }, new Object[] { GRAVITY_CENTER_VERTICAL });
            padding(ui, line, dp(context, 8, ui), dp(context, 8, ui), dp(context, 8, ui), dp(context, 8, ui));
            Object icon = image(context, "ir", ui);
            invoke(ui, icon, "setColorFilter", new String[] { "int" }, new Object[] { color });
            int iconSize = dp(context, 20, ui);
            add(ui, line, icon, linearParams(ui, iconSize, iconSize, 0));
            Object label = construct(ui, "android.widget.TextView", CONTEXT, context);
            setText(ui, label, value);
            invoke(ui, label, "setTextSize", new String[] { "int", "float" }, new Object[] { 2, 14.0f });
            invoke(ui, label, "setTextColor", new String[] { "int" }, new Object[] { color });
            Object labelParams = linearParams(ui, 0, -2, 1);
            margins(ui, labelParams, dp(context, 8, ui), 0, 0, 0);
            add(ui, line, label, labelParams);
            add(ui, page.body, line, newLayoutParams(ui, -1, -2));
        }

        private static void addEmptyState(NativePage page, ThemeColors colors, AndroidUiCalls ui) throws Exception {
            Object context = page.activity;
            Object box = linear(context, 1, ui);
            invoke(ui, box, "setGravity", new String[] { "int" }, new Object[] { GRAVITY_CENTER });
            padding(ui, box, 0, dp(context, 48, ui), 0, dp(context, 48, ui));
            Object icon = image(context, "fw", ui);
            invoke(ui, icon, "setImageTintList", new String[] { COLOR_STATE_LIST }, new Object[] { colors.secondary });
            int iconSize = dp(context, 48, ui);
            add(ui, box, icon, linearParams(ui, iconSize, iconSize, 0));
            Object title = text(context, "暂无日志", 16, colors.onSurface, ui);
            add(ui, box, title, marginParams(context, -2, 0, 12, ui));
            Object hint = text(context, EMPTY_HINT, 14, colors.secondary, ui);
            invoke(ui, hint, "setGravity", new String[] { "int" }, new Object[] { GRAVITY_CENTER });
            add(ui, box, hint, marginParams(context, -2, 0, 4, ui));
            add(ui, page.body, box, linearParams(ui, -1, 0, 1));
        }

        private static void renderDetail(NativePage page, PageState state, ThemeColors colors, final Controller controller,
                                         final File cacheDirectory, AndroidUiCalls ui) throws Exception {
            Object context = page.activity;
            final LogStore.Entry entry = state.selected;
            LogStore.Summary summary = entry.summary();

            Object info = card(context, colors, ui);
            Object rows = linear(context, 1, ui);
            padding(ui, rows, dp(context, 16, ui), dp(context, 6, ui), dp(context, 16, ui), dp(context, 6, ui));
            Object type = linear(context, 0, ui);
            invoke(ui, type, "setGravity", new String[] { "int" }, new Object[] { GRAVITY_CENTER_VERTICAL });
            add(ui, type, levelTag(context, summary.level, colors, ui), linearParams(ui, -2, -2, 0));
            add(ui, type, text(context, summary.title, 14, colors.onSurface, ui), marginParams(context, -2, 8, 0, ui));
            addInfoRow(context, rows, "类型", type, colors, ui);
            if (summary.recordCount() > 1) {
                StringBuilder records = new StringBuilder();
                for (int index = summary.records.size() - 1; index >= 0; index--) {
                    LogStore.Record record = summary.records.get(index);
                    if (records.length() > 0) records.append('\n');
                    records.append(record.time).append("  ").append(record.title);
                }
                addInfoRow(context, rows, "记录", text(context, records.toString(), 14, colors.onSurface, ui), colors, ui);
            }
            addInfoRow(context, rows, "时间", text(context, fullTime(entry.modifiedMillis), 14, colors.onSurface, ui), colors, ui);
            addInfoRow(context, rows, "来源", text(context, entry.sourceLabel, 14, colors.onSurface, ui), colors, ui);
            addInfoRow(context, rows, "文件", text(context, entry.fileName, 14, colors.onSurface, ui), colors, ui);
            add(ui, info, rows, newLayoutParams(ui, -1, -2));
            add(ui, page.body, info, cardParams(context, ui));

            Object actions = linear(context, 0, ui);
            padding(ui, actions, dp(context, 8, ui), dp(context, 8, ui), dp(context, 8, ui), dp(context, 4, ui));
            Object copyButton = button(context, "复制", colors.onTonal, colors.tonal, ui);
            Object exportButton = button(context, "导出", colors.onPrimary, colors.primary, ui);
            setClick(ui, copyButton, new Runnable() { @Override public void run() { if (controller != null) controller.copy(entry); } });
            setClick(ui, exportButton, new Runnable() {
                @Override public void run() { if (controller != null) controller.export(entry, cacheDirectory); }
            });
            Object copyParams = linearParams(ui, 0, -2, 1);
            margins(ui, copyParams, 0, 0, dp(context, 6, ui), 0);
            Object exportParams = linearParams(ui, 0, -2, 1);
            margins(ui, exportParams, dp(context, 6, ui), 0, 0, 0);
            add(ui, actions, copyButton, copyParams);
            add(ui, actions, exportButton, exportParams);
            page.controls.add(copyButton);
            page.controls.add(exportButton);
            add(ui, page.body, actions, newLayoutParams(ui, -1, -2));

            Object section = text(context, "内容预览", 14, colors.secondary, ui);
            padding(ui, section, dp(context, 8, ui), dp(context, 12, ui), dp(context, 8, ui), dp(context, 4, ui));
            add(ui, page.body, section, newLayoutParams(ui, -1, -2));
            boolean hasPreview = !state.preview.isEmpty();
            Object previewCard = card(context, colors, ui);
            Object preview = text(context, hasPreview ? state.preview : state.previewNotice, hasPreview ? 12 : 14,
                hasPreview ? colors.onSurface : colors.secondary, ui);
            if (hasPreview) {
                invoke(ui, preview, "setTextIsSelectable", new String[] { "boolean" }, new Object[] { Boolean.TRUE });
                Object typeface = ui.staticField("android.graphics.Typeface", "MONOSPACE");
                invoke(ui, preview, "setTypeface", new String[] { "android.graphics.Typeface" }, new Object[] { typeface });
            }
            padding(ui, preview, dp(context, 12, ui), dp(context, 12, ui), dp(context, 12, ui), dp(context, 12, ui));
            add(ui, previewCard, preview, newLayoutParams(ui, -1, -2));
            add(ui, page.body, previewCard, cardParams(context, ui));
            if (hasPreview && !state.previewNotice.isEmpty()) addLabel(page, state.previewNotice, 13, colors.secondary, ui);
        }

        private static void addInfoRow(Object context, Object rows, String name, Object value, ThemeColors colors,
                                       AndroidUiCalls ui) throws Exception {
            Object row = linear(context, 0, ui);
            padding(ui, row, 0, dp(context, 10, ui), 0, dp(context, 10, ui));
            Object key = text(context, name, 14, colors.secondary, ui);
            add(ui, row, key, linearParams(ui, dp(context, 56, ui), -2, 0));
            add(ui, row, value, linearParams(ui, 0, -2, 1));
            add(ui, rows, row, newLayoutParams(ui, -1, -2));
        }

        static void detachPage(NativePage page, AndroidUiCalls ui) throws Exception {
            setNavigationClick(ui, page.toolbar, null);
            for (Object button : new Object[] { page.refreshButton, page.exportAllButton, page.selectButton, page.deleteButton }) {
                if (button != null && invoke(ui, button, "getParent") == page.toolbar) {
                    invoke(ui, page.toolbar, "removeView", new String[] { VIEW }, new Object[] { button });
                }
            }
            Object parent = invoke(ui, page.root, "getParent");
            if (parent == page.coordinator) invoke(ui, parent, "removeView", new String[] { VIEW }, new Object[] { page.root });
        }

        private static Object findDescendant(Object root, String className, AndroidUiCalls ui) throws Exception {
            if (ui.isInstance(root, className)) return root;
            int count = ((Number) invoke(ui, root, "getChildCount")).intValue();
            Object found = null;
            for (int index = 0; index < count; index++) {
                Object child = invoke(ui, root, "getChildAt", new String[] { "int" }, new Object[] { index });
                Object candidate = findDescendant(child, className, ui);
                if (candidate != null) {
                    if (found != null) throw new IOException("原生页面容器不可用");
                    found = candidate;
                }
            }
            return found;
        }
        private static Object cardParams(Object context, AndroidUiCalls ui) throws Exception {
            Object params = linearParams(ui, -1, -2, 0);
            margins(ui, params, 0, dp(context, 4, ui), 0, dp(context, 8, ui));
            return params;
        }
        private static Object marginParams(Object context, int width, int startDp, int topDp, AndroidUiCalls ui) throws Exception {
            Object params = linearParams(ui, width, -2, 0);
            margins(ui, params, dp(context, startDp, ui), dp(context, topDp, ui), 0, 0);
            return params;
        }
        private static void margins(AndroidUiCalls ui, Object params, int left, int top, int right, int bottom) throws Exception {
            invoke(ui, params, "setMargins", new String[] { "int", "int", "int", "int" }, new Object[] { left, top, right, bottom });
        }
        private static void padding(AndroidUiCalls ui, Object view, int left, int top, int right, int bottom) throws Exception {
            invoke(ui, view, "setPadding", new String[] { "int", "int", "int", "int" }, new Object[] { left, top, right, bottom });
        }
        private static void addLabel(NativePage page, String value, int size, Object color, AndroidUiCalls ui) throws Exception {
            Object label = text(page.activity, value, size, color, ui);
            padding(ui, label, dp(page.activity, 8, ui), dp(page.activity, 8, ui), dp(page.activity, 8, ui), dp(page.activity, 8, ui));
            add(ui, page.body, label, newLayoutParams(ui, -1, -2));
        }
        private static void addDivider(Object context, Object parent, int color, int insetDp, AndroidUiCalls ui) throws Exception {
            Object divider = construct(ui, VIEW, CONTEXT, context);
            invoke(ui, divider, "setBackgroundColor", new String[] { "int" }, new Object[] { color });
            Object params = linearParams(ui, -1, Math.max(1, dp(context, 1, ui) / 2), 0);
            margins(ui, params, dp(context, insetDp, ui), 0, 0, 0);
            add(ui, parent, divider, params);
        }
        private static Object linear(Object context, int orientation, AndroidUiCalls ui) throws Exception {
            Object layout = construct(ui, "android.widget.LinearLayout", CONTEXT, context);
            invoke(ui, layout, "setOrientation", new String[] { "int" }, new Object[] { orientation });
            return layout;
        }
        private static Object card(Object context, ThemeColors colors, AndroidUiCalls ui) throws Exception {
            Object card = construct(ui, "com.google.android.material.card.MaterialCardView", CONTEXT, context);
            invoke(ui, card, "setCardBackgroundColor", new String[] { COLOR_STATE_LIST }, new Object[] { colors.surface });
            invoke(ui, card, "setRadius", new String[] { "float" }, new Object[] { (float) dp(context, 16, ui) });
            invoke(ui, card, "setCardElevation", new String[] { "float" }, new Object[] { 0.0f });
            invoke(ui, card, "setStrokeWidth", new String[] { "int" }, new Object[] { 0 });
            return card;
        }
        private static Object levelTag(Object context, int level, ThemeColors colors, AndroidUiCalls ui) throws Exception {
            int color = colors.levelColor(level);
            Object tag = construct(ui, "android.widget.TextView", CONTEXT, context);
            setText(ui, tag, LogStore.Summary.levelText(level));
            invoke(ui, tag, "setTextSize", new String[] { "int", "float" }, new Object[] { 2, 12.0f });
            invoke(ui, tag, "setTextColor", new String[] { "int" }, new Object[] { color });
            padding(ui, tag, dp(context, 6, ui), dp(context, 1, ui), dp(context, 6, ui), dp(context, 1, ui));
            Object shape = ui.construct("android.graphics.drawable.GradientDrawable", new String[0], new Object[0]);
            invoke(ui, shape, "setCornerRadius", new String[] { "float" }, new Object[] { (float) dp(context, 6, ui) });
            invoke(ui, shape, "setColor", new String[] { "int" }, new Object[] { (color & 0x00ffffff) | 0x29000000 });
            invoke(ui, tag, "setBackground", new String[] { DRAWABLE }, new Object[] { shape });
            return tag;
        }
        private static Object image(Object context, String drawable, AndroidUiCalls ui) throws Exception {
            Object view = construct(ui, "android.widget.ImageView", CONTEXT, context);
            invoke(ui, view, "setImageResource", new String[] { "int" }, new Object[] { resourceId(context, drawable, "drawable", ui) });
            return view;
        }
        private static Object iconButton(Object context, String drawable, String description, Object tint, String ripple,
                                         AndroidUiCalls ui) throws Exception {
            Object button = construct(ui, "android.widget.ImageButton", CONTEXT, context);
            invoke(ui, button, "setImageResource", new String[] { "int" }, new Object[] { resourceId(context, drawable, "drawable", ui) });
            invoke(ui, button, "setImageTintList", new String[] { COLOR_STATE_LIST }, new Object[] { tint });
            invoke(ui, button, "setContentDescription", new String[] { "java.lang.CharSequence" }, new Object[] { description });
            padding(ui, button, dp(context, 12, ui), dp(context, 12, ui), dp(context, 12, ui), dp(context, 12, ui));
            setRipple(context, button, ripple, ui);
            return button;
        }
        private static void setRipple(Object context, Object view, String attribute, AndroidUiCalls ui) throws Exception {
            Object drawable = null;
            String packageName = String.valueOf(invoke(ui, context, "getPackageName"));
            int id = resourceId(context, packageName, attribute, "attr", ui);
            if (id != 0) {
                Object theme = invoke(ui, context, "getTheme");
                Object typed = invoke(ui, theme, "obtainStyledAttributes", new String[] { "[I" }, new Object[] { new int[] { id } });
                try { drawable = invoke(ui, typed, "getDrawable", new String[] { "int" }, new Object[] { 0 }); }
                finally { invoke(ui, typed, "recycle"); }
            }
            if (drawable != null) invoke(ui, view, "setBackground", new String[] { DRAWABLE }, new Object[] { drawable });
            else invoke(ui, view, "setBackgroundColor", new String[] { "int" }, new Object[] { 0 });
        }
        private static int resourceId(Object context, String name, String type, AndroidUiCalls ui) throws Exception {
            int id = resourceId(context, String.valueOf(invoke(ui, context, "getPackageName")), name, type, ui);
            if (id == 0) throw new IOException("页面资源不可用");
            return id;
        }
        private static int resourceId(Object context, String resourcePackage, String name, String type, AndroidUiCalls ui) throws Exception {
            Object resources = invoke(ui, context, "getResources");
            return ((Number) invoke(ui, resources, "getIdentifier", new String[] {
                "java.lang.String", "java.lang.String", "java.lang.String"
            }, new Object[] { name, type, resourcePackage })).intValue();
        }
        private static Object button(Object context, String value, Object textColor, Object background, AndroidUiCalls ui) throws Exception {
            Object button = construct(ui, "com.google.android.material.button.MaterialButton", CONTEXT, context);
            setText(ui, button, value);
            invoke(ui, button, "setTextSize", new String[] { "int", "float" }, new Object[] { 2, 16.0f });
            invoke(ui, button, "setMinimumHeight", new String[] { "int" }, new Object[] { dp(context, 48, ui) });
            invoke(ui, button, "setTextColor", new String[] { COLOR_STATE_LIST }, new Object[] { textColor });
            invoke(ui, button, "setBackgroundTintList", new String[] { COLOR_STATE_LIST }, new Object[] { background });
            invoke(ui, button, "setAllCaps", new String[] { "boolean" }, new Object[] { Boolean.FALSE });
            return button;
        }
        private static Object text(Object context, String value, int size, Object color, AndroidUiCalls ui) throws Exception {
            Object view = construct(ui, "android.widget.TextView", CONTEXT, context);
            setText(ui, view, value);
            invoke(ui, view, "setTextSize", new String[] { "int", "float" }, new Object[] { 2, (float) size });
            invoke(ui, view, "setTextColor", new String[] { COLOR_STATE_LIST }, new Object[] { color });
            return view;
        }
        private static String shortTime(long millis) {
            return new java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.US).format(new java.util.Date(millis));
        }
        private static String fullTime(long millis) {
            return new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US).format(new java.util.Date(millis));
        }
        private static void setClick(AndroidUiCalls ui, Object view, Runnable action) throws Exception {
            invoke(ui, view, "setOnClickListener", new String[] { "android.view.View$OnClickListener" },
                new Object[] { ui.clickListener(action) });
        }
        private static void setLongClick(AndroidUiCalls ui, Object view, Runnable action) throws Exception {
            invoke(ui, view, "setOnLongClickListener", new String[] { "android.view.View$OnLongClickListener" },
                new Object[] { ui.longClickListener(action) });
        }
        private static void setNavigationClick(AndroidUiCalls ui, Object toolbar, Runnable action) throws Exception {
            invoke(ui, toolbar, "setNavigationOnClickListener", new String[] { "android.view.View$OnClickListener" },
                new Object[] { ui.clickListener(action) });
        }
        private static void setText(AndroidUiCalls ui, Object view, String value) throws Exception {
            invoke(ui, view, "setText", new String[] { "java.lang.CharSequence" }, new Object[] { value });
        }
        private static void add(AndroidUiCalls ui, Object parent, Object child, Object params) throws Exception {
            invoke(ui, parent, "addView", new String[] { VIEW, VIEW_PARAMS }, new Object[] { child, params });
        }
        private static Object construct(AndroidUiCalls ui, String className, String parameterType, Object argument) throws Exception {
            return ui.construct(className, new String[] { parameterType }, new Object[] { argument });
        }
        private static Object newLayoutParams(AndroidUiCalls ui, int width, int height) throws Exception {
            return ui.construct(VIEW_PARAMS, new String[] { "int", "int" }, new Object[] { width, height });
        }
        private static Object linearParams(AndroidUiCalls ui, int width, int height, float weight) throws Exception {
            return ui.construct("android.widget.LinearLayout$LayoutParams", new String[] { "int", "int", "float" },
                new Object[] { width, height, weight });
        }
        private static int dp(Object context, int value, AndroidUiCalls ui) throws Exception {
            return (int) (value * ui.density(context) + 0.5f);
        }
        private static Object invoke(AndroidUiCalls ui, Object receiver, String method) throws Exception {
            return ui.invoke(receiver, method, new String[0], new Object[0]);
        }
        private static Object invoke(AndroidUiCalls ui, Object receiver, String method, String[] types, Object[] args) throws Exception {
            return ui.invoke(receiver, method, types, args);
        }
    }

    private static final class ReflectiveAndroidUiCalls implements AndroidUiCalls {
        // 7.0.0 的 AndroidX 由宿主混淆。页面控制器和测试替身只使用公开 API 名称。
        private static String officialClass(String name) {
            switch (name) {
                case "androidx.coordinatorlayout.widget.CoordinatorLayout$LayoutParams":
                    return "androidx.coordinatorlayout.widget.CoordinatorLayout$OooO";
                case "androidx.appcompat.app.AlertDialog$Builder":
                    return "androidx.appcompat.app.AlertDialog$OooO00o";
                default:
                    return name;
            }
        }

        private static String officialMethod(Object receiver, String name) {
            if (!receiver.getClass().getName().equals("androidx.appcompat.app.AlertDialog$OooO00o")) return name;
            switch (name) {
                case "setTitle": return "OooOOOo";
                case "setMessage": return "OooO0oo";
                case "setNegativeButton": return "OooOO0";
                case "setPositiveButton": return "OooOOO0";
                case "show": return "OooOOoo";
                default: return name;
            }
        }

        @Override public Object invoke(Object receiver, String method, String[] parameterTypes, Object[] arguments) throws Exception {
            Class<?>[] types = new Class<?>[parameterTypes.length];
            for (int index = 0; index < parameterTypes.length; index++) types[index] = classForName(parameterTypes[index]);
            return receiver.getClass().getMethod(officialMethod(receiver, method), types).invoke(receiver, arguments);
        }
        @Override public Object construct(String className, String[] parameterTypes, Object[] arguments) throws Exception {
            Class<?>[] types = new Class<?>[parameterTypes.length];
            for (int index = 0; index < parameterTypes.length; index++) types[index] = classForName(parameterTypes[index]);
            return Class.forName(officialClass(className)).getConstructor(types).newInstance(arguments);
        }
        @Override public boolean isInstance(Object value, String className) throws Exception {
            return value != null && Class.forName(officialClass(className)).isInstance(value);
        }
        @Override public Object staticField(String className, String name) throws Exception {
            return Class.forName(className).getField(name).get(null);
        }
        @Override public Object clickListener(final Runnable callback) throws Exception {
            if (callback == null) return null;
            return listenerProxy(Class.forName("android.view.View$OnClickListener"),
                "onClick", callback, null, "LogPageClickListener");
        }
        @Override public Object longClickListener(final Runnable callback) throws Exception {
            if (callback == null) return null;
            return listenerProxy(Class.forName("android.view.View$OnLongClickListener"),
                "onLongClick", callback, Boolean.TRUE, "LogPageLongClickListener");
        }
        @Override public Object dialogClickListener(final Runnable callback) throws Exception {
            if (callback == null) return null;
            return listenerProxy(Class.forName("android.content.DialogInterface$OnClickListener"),
                "onClick", callback, null, "LogPageDialogListener");
        }
        @Override public float density(Object context) throws Exception {
            Object resources = invoke(context, "getResources", new String[0], new Object[0]);
            Object metrics = invoke(resources, "getDisplayMetrics", new String[0], new Object[0]);
            return metrics.getClass().getField("density").getFloat(metrics);
        }
        private static Class<?> classForName(String name) throws ClassNotFoundException {
            if ("int".equals(name)) return int.class;
            if ("boolean".equals(name)) return boolean.class;
            if ("float".equals(name)) return float.class;
            if ("[I".equals(name)) return int[].class;
            return Class.forName(name);
        }
        @Override public int sdkInt() {
            try { return Class.forName("android.os.Build$VERSION").getField("SDK_INT").getInt(null); }
            catch (Throwable ignored) { return 0; }
        }
        @Override public Object registerBack(Object activity, Runnable callback) throws Exception {
            if (sdkInt() < 33) return null;
            Object dispatcher = activity.getClass().getMethod("getOnBackInvokedDispatcher").invoke(activity);
            Class<?> callbackType = Class.forName("android.window.OnBackInvokedCallback");
            Object proxy = listenerProxy(callbackType, "onBackInvoked", callback, null, "LogPageBackCallback");
            dispatcher.getClass().getMethod("registerOnBackInvokedCallback", int.class, callbackType).invoke(dispatcher, 0, proxy);
            return new BackRegistration(dispatcher, proxy, callbackType);
        }
        @Override public void unregisterBack(Object activity, Object registration) throws Exception {
            if (!(registration instanceof BackRegistration)) return;
            BackRegistration value = (BackRegistration) registration;
            value.dispatcher.getClass().getMethod("unregisterOnBackInvokedCallback", value.callbackType)
                .invoke(value.dispatcher, value.callback);
        }
        @Override public PageInsets readInsets(Object insets) throws Exception {
            Class<?> type = Class.forName("androidx.core.view.o00OO00O$Oooo0");
            int barsType = ((Number) type.getMethod("OooO").invoke(null)).intValue();
            int imeType = ((Number) type.getMethod("OooO0Oo").invoke(null)).intValue();
            Object bars = insets.getClass().getMethod("OooO0o", int.class).invoke(insets, barsType);
            Object ime = insets.getClass().getMethod("OooO0o", int.class).invoke(insets, imeType);
            int left = ((Number) bars.getClass().getField("OooO00o").get(bars)).intValue();
            int top = ((Number) bars.getClass().getField("OooO0O0").get(bars)).intValue();
            int right = ((Number) bars.getClass().getField("OooO0OO").get(bars)).intValue();
            int systemBottom = ((Number) bars.getClass().getField("OooO0Oo").get(bars)).intValue();
            int imeBottom = ((Number) ime.getClass().getField("OooO0Oo").get(ime)).intValue();
            return new PageInsets(left, top, right, systemBottom, imeBottom);
        }
        @Override public int[] padding(Object view) throws Exception {
            return new int[] {
                ((Number) view.getClass().getMethod("getPaddingLeft").invoke(view)).intValue(),
                ((Number) view.getClass().getMethod("getPaddingTop").invoke(view)).intValue(),
                ((Number) view.getClass().getMethod("getPaddingRight").invoke(view)).intValue(),
                ((Number) view.getClass().getMethod("getPaddingBottom").invoke(view)).intValue()
            };
        }
        @Override public void setPadding(Object view, int left, int top, int right, int bottom) throws Exception {
            invoke(view, "setPadding", new String[] { "int", "int", "int", "int" },
                new Object[] { left, top, right, bottom });
        }
        @Override public boolean isAttached(Object view) throws Exception {
            return Boolean.TRUE.equals(view.getClass().getMethod("isAttachedToWindow").invoke(view));
        }
        @Override public void requestApplyInsets(Object view) throws Exception { invoke(view, "requestApplyInsets", new String[0], new Object[0]); }
        @Override public void finish(Object activity) throws Exception { activity.getClass().getMethod("finish").invoke(activity); }
        @Override public void toast(Object activity, String message) { toastNative(activity, message); }
        private static void toastNative(Object context, String message) {
            try {
                Class<?> toast = Class.forName("android.widget.Toast");
                Object value = toast.getMethod("makeText", Class.forName("android.content.Context"), CharSequence.class, int.class)
                    .invoke(null, context, message, 0);
                toast.getMethod("show").invoke(value);
            } catch (Throwable ignored) { }
        }
    }

    private static final class BackRegistration {
        final Object dispatcher;
        final Object callback;
        final Class<?> callbackType;
        BackRegistration(Object dispatcher, Object callback, Class<?> callbackType) {
            this.dispatcher = dispatcher; this.callback = callback; this.callbackType = callbackType;
        }
    }

    private static final class ReflectiveAndroidCalls implements AndroidCalls {
        @Override public Object newIntent(String action) throws Exception {
            return Class.forName("android.content.Intent").getConstructor(String.class).newInstance(action);
        }
        @Override public void addCategory(Object intent, String category) throws Exception {
            intent.getClass().getMethod("addCategory", String.class).invoke(intent, category);
        }
        @Override public void setType(Object intent, String mimeType) throws Exception {
            intent.getClass().getMethod("setType", String.class).invoke(intent, mimeType);
        }
        @Override public void putStringExtra(Object intent, String key, String value) throws Exception {
            intent.getClass().getMethod("putExtra", String.class, String.class).invoke(intent, key, value);
        }
        @Override public void putBooleanExtra(Object intent, String key, boolean value) throws Exception {
            intent.getClass().getMethod("putExtra", String.class, boolean.class).invoke(intent, key, value);
        }
        @Override public void startActivityForResult(Object fragment, Object intent, int requestCode) throws Exception {
            fragment.getClass().getMethod("startActivityForResult", Class.forName("android.content.Intent"), int.class)
                .invoke(fragment, intent, requestCode);
        }
        @Override public OutputStream openTarget(Object context, Object uri) throws Exception {
            Object resolver = context.getClass().getMethod("getContentResolver").invoke(context);
            return (OutputStream) resolver.getClass().getMethod("openOutputStream", Class.forName("android.net.Uri"), String.class)
                .invoke(resolver, uri, "wt");
        }
        @Override public int deleteTarget(Object context, Object uri) throws Exception {
            Object resolver = context.getClass().getMethod("getContentResolver").invoke(context);
            return ((Number) resolver.getClass().getMethod("delete", Class.forName("android.net.Uri"), String.class, String[].class)
                .invoke(resolver, uri, null, null)).intValue();
        }
    }
}
