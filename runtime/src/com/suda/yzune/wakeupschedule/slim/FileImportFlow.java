package com.suda.yzune.wakeupschedule.slim;

import java.io.File;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 6.8.0 draft Smali bridge for requests initiated on the selected-file screen. */
public final class FileImportFlow {
    private static final String ACTIVITY = "com.suda.yzune.wakeupschedule.scheduleimport.pages.file.ScheduleImportFileActivity";
    private static final String VIEW_MODEL = "com.suda.yzune.wakeupschedule.scheduleimport.pages.file.ScheduleImportFileViewModel";
    private static final String DTOS = "com.suda.yzune.wakeupschedule.scheduleimport.data.dto.";
    private static final String WRAPPER = "com.suda.yzune.wakeupschedule.networking.data.dto.HttpCurrencyRequest$OooO00o";

    private static final IdentityKeys<Session> SCREENS = new IdentityKeys<>();
    private static final IdentityKeys<Session> JOBS = new IdentityKeys<>();
    private static final IdentityKeys<Input> INPUTS = new IdentityKeys<>();
    private static final IdentityKeys<Transport> TRANSPORTS = new IdentityKeys<>();

    private FileImportFlow() { }

    public static synchronized void select(Object activity, Object viewModel, Object uri) {
        if (!concrete(viewModel, VIEW_MODEL) || uri == null || !active(activity)) return;
        Session old = SCREENS.get(viewModel);
        if (old != null) old.close();
        SCREENS.put(viewModel, new Session(activity, uri));
    }

    public static synchronized void linkSelectionJob(Object viewModel, Object uri, Object job) {
        Session session = SCREENS.get(viewModel);
        if (live(session) && session.uri == uri && job != null) JOBS.put(job, session);
    }

    public static synchronized void inheritJob(Object original, Object next) {
        Session session = JOBS.get(original);
        if (live(session) && next != null && original != next) JOBS.put(next, session);
    }

    public static synchronized void confirm(Object activity, Object viewModel) {
        Session session = SCREENS.get(viewModel);
        if (live(session) && session.owner.get() == activity) session.confirmed = true;
    }

    public static synchronized void linkImportJob(Object viewModel, Object row, Object job) {
        Session session = SCREENS.get(viewModel);
        if (!live(session) || !session.confirmed || row == null || job == null) return;
        try {
            if (row.getClass().getMethod("OooO0oo").invoke(row) != session.uri) return;
        } catch (ReflectiveOperationException | RuntimeException exception) {
            return;
        }
        session.confirmed = false;
        JOBS.put(job, session);
    }

    public static synchronized void beginUpload(Object job, Object input, File file) {
        Session session = JOBS.get(job);
        if (!live(session) || !matches(input, "File$Input", FileImportPermit.UPLOAD)) return;
        try {
            if (input.getClass().getField("file").get(input) != file) return;
        } catch (ReflectiveOperationException | RuntimeException exception) {
            return;
        }
        FileImportPermit.Permit permit = session.permits.beginUpload(session.uri, file, input);
        if (permit != null) {
            session.upload = permit;
            INPUTS.put(input, new Input(session, file, permit));
        }
    }

    public static synchronized void uploaded(Object job, Object result) {
        Session session = JOBS.get(job);
        if (!live(session) || !concrete(result, "com.suda.yzune.wakeupschedule.scheduleimport.data.OooO0OO")) return;
        try {
            Object id = result.getClass().getField("OooO00o").get(result);
            if (id instanceof String) session.permits.uploaded(session.upload, (String) id);
        } catch (ReflectiveOperationException | RuntimeException exception) {
            session.close();
        }
    }

    public static synchronized void beginParse(Object job, Object input) {
        Session session = JOBS.get(job);
        if (!live(session) || !matches(input, "Import$Input", FileImportPermit.IMPORT)) return;
        try {
            Class<?> type = input.getClass();
            if (!"ziyanV2".equals(type.getField("importType").get(input))
                || !"".equals(type.getField("fullData").get(input))
                || !"".equals(type.getField("pageUrl").get(input))
                || !"".equals(type.getField("request").get(input))) return;
            Object id = type.getField("fileId").get(input);
            if (!(id instanceof String)) return;
            FileImportPermit.Permit permit = session.permits.beginImport(session.uri, (String) id, input);
            if (permit != null) {
                session.parse = permit;
                INPUTS.put(input, new Input(session, null, permit));
            }
        } catch (ReflectiveOperationException | RuntimeException exception) {
            session.close();
        }
    }

    public static synchronized void task(Object job, String taskId) {
        Session session = JOBS.get(job);
        if (live(session)) session.permits.imported(session.parse, taskId);
    }

    public static synchronized void beginPoll(Object job, Object input) {
        Session session = JOBS.get(job);
        if (!live(session) || !matches(input, "CheckResult$Input", FileImportPermit.POLL)) return;
        try {
            Object id = input.getClass().getField("taskId").get(input);
            if (!(id instanceof String)) return;
            FileImportPermit.Permit permit = session.permits.beginPoll((String) id, input);
            if (permit != null) INPUTS.put(input, new Input(session, null, permit));
        } catch (ReflectiveOperationException | RuntimeException exception) {
            session.close();
        }
    }

    public static synchronized boolean hasPermit(Object input) {
        Input proof = INPUTS.get(input);
        return proof != null && live(proof.session) && proof.session.permits.isPending(input);
    }

    static synchronized Object ownerForBootstrap(Object input) {
        Input proof = INPUTS.get(input);
        return hasPermit(input) ? proof.session.owner.get() : null;
    }

    static boolean isFileActivity(Object activity) {
        return concrete(activity, ACTIVITY);
    }

    public static synchronized boolean transfer(Object from, Object to) {
        Input proof = INPUTS.get(from);
        if (proof == null || !live(proof.session) || !concrete(to, WRAPPER) || INPUTS.get(to) != null
            || !proof.session.permits.transfer(from, to)) return false;
        INPUTS.remove(from);
        INPUTS.put(to, proof);
        return true;
    }

    public static synchronized void multipart(Object input, List<?> names, List<?> files, List<?> otherParts) {
        Input proof = INPUTS.get(input);
        if (proof == null || !live(proof.session)) return;
        boolean valid = empty(otherParts);
        if (proof.file == null) {
            valid = valid && empty(names) && empty(files);
        } else {
            valid = valid && names != null && names.size() == 1 && files != null && files.size() == 1
                && "file".equals(names.get(0)) && files.get(0) == proof.file
                && proof.session.permits.matchesMultipart(input, "file", proof.file);
        }
        if (valid) {
            proof.bodyChecked = true;
        } else {
            proof.session.close();
        }
    }

    public static synchronized boolean consume(Object input, Object request, String url) {
        Input proof = INPUTS.remove(input);
        if (proof == null || !live(proof.session) || !proof.bodyChecked || request == null) return false;
        try {
            if (input.getClass().getField("__needCache").getBoolean(input)) return false;
            int method = (Integer) request.getClass().getMethod("OooOoo0").invoke(request);
            if (!proof.session.permits.consume(input, url, method, proof.file == null ? null : "file", proof.file)) return false;
            TRANSPORTS.put(request, new Transport(proof.session, url, proof.permit));
            return true;
        } catch (ReflectiveOperationException | RuntimeException exception) {
            proof.session.close();
            return false;
        }
    }

    public static synchronized boolean hasTransport(Object request) {
        return TRANSPORTS.get(request) != null;
    }

    public static synchronized boolean verifyTransport(Object request, String url) {
        Transport proof = TRANSPORTS.get(request);
        return proof != null && proof.url.equals(url) && live(proof.session) && proof.session.permits.allowsTransport(proof.permit);
    }

    public static synchronized void finished(Object job) {
        Session session = JOBS.get(job);
        if (session != null) session.close();
    }

    public static synchronized void close(Object activity) {
        for (Session session : SCREENS.values()) if (session.owner.get() == activity) session.close();
    }

    private static boolean matches(Object input, String type, String url) {
        if (!concrete(input, DTOS + type)) return false;
        try {
            Class<?> inputType = input.getClass();
            return url.equals(inputType.getField("__url").get(input))
                && inputType.getField("__method").getInt(input) == 1
                && inputType.getField("__forceMethod").getBoolean(input);
        } catch (ReflectiveOperationException | RuntimeException exception) {
            return false;
        }
    }

    private static boolean concrete(Object value, String type) {
        return value != null && value.getClass().getName().equals(type);
    }

    private static boolean empty(List<?> values) {
        return values == null || values.isEmpty();
    }

    private static boolean active(Object activity) {
        if (!concrete(activity, ACTIVITY)) return false;
        try {
            Class<?> type = activity.getClass();
            return Boolean.FALSE.equals(type.getMethod("isFinishing").invoke(activity))
                && Boolean.FALSE.equals(type.getMethod("isDestroyed").invoke(activity));
        } catch (ReflectiveOperationException | RuntimeException exception) {
            return false;
        }
    }

    private static boolean live(Session session) {
        return session != null && !session.closed && active(session.owner.get());
    }

    private static final class Session {
        final WeakReference<Object> owner;
        final Object uri;
        final FileImportPermit permits;
        boolean confirmed;
        boolean closed;
        FileImportPermit.Permit upload;
        FileImportPermit.Permit parse;

        Session(Object activity, Object uri) {
            owner = new WeakReference<>(activity);
            this.uri = uri;
            permits = new FileImportPermit(uri);
        }

        void close() {
            closed = true;
            confirmed = false;
            permits.close();
        }
    }

    private static final class Input {
        final Session session;
        final File file;
        final FileImportPermit.Permit permit;
        boolean bodyChecked;

        Input(Session session, File file, FileImportPermit.Permit permit) {
            this.session = session;
            this.file = file;
            this.permit = permit;
        }
    }

    private static final class Transport {
        final Session session;
        final String url;
        final FileImportPermit.Permit permit;

        Transport(Session session, String url, FileImportPermit.Permit permit) {
            this.session = session;
            this.url = url;
            this.permit = permit;
        }
    }

    private static final class IdentityKeys<V> {
        private final ReferenceQueue<Object> collected = new ReferenceQueue<>();
        private final Map<Reference, V> map = new HashMap<>();

        V get(Object key) {
            purge();
            return key == null ? null : map.get(new Reference(key, null));
        }

        void put(Object key, V value) {
            purge();
            map.put(new Reference(key, collected), value);
        }

        V remove(Object key) {
            purge();
            return key == null ? null : map.remove(new Reference(key, null));
        }

        Iterable<V> values() {
            purge();
            return map.values();
        }

        private void purge() {
            Reference collectedKey;
            while ((collectedKey = (Reference) collected.poll()) != null) map.remove(collectedKey);
        }

        private static final class Reference extends WeakReference<Object> {
            private final int identityHash;

            Reference(Object target, ReferenceQueue<Object> collected) {
                super(target, collected);
                identityHash = System.identityHashCode(target);
            }

            @Override public int hashCode() {
                return identityHash;
            }

            @Override public boolean equals(Object other) {
                if (this == other) return true;
                return other instanceof Reference && get() != null && get() == ((Reference) other).get();
            }
        }
    }
}
