package com.suda.yzune.wakeupschedule.slim;

import java.io.File;
import java.util.Objects;

/** Draft authorization state for the official 6.8.0 selected-file import. */
final class FileImportPermit {
    static final String HOST = "https://api.wakeup.fun";
    static final String UPLOAD = "/wakeup/upload/file";
    static final String IMPORT = "/wakeup/schedule/aiparse/import";
    static final String POLL = "/wakeup/schedule/aiparse/checkResult";

    enum Stage { SELECTED, UPLOADING, UPLOADED, IMPORTING, POLLING, CLOSED }

    private final Object selectedUri;
    private Stage stage = Stage.SELECTED;
    private File prepared;
    private String fileId;
    private String taskId;
    private Permit pending;

    FileImportPermit(Object selectedUri) {
        this.selectedUri = Objects.requireNonNull(selectedUri, "selectedUri");
    }

    synchronized Permit beginUpload(Object uri, File file, Object request) {
        if (stage != Stage.SELECTED || uri != selectedUri || file == null || request == null) return null;
        prepared = file;
        stage = Stage.UPLOADING;
        return issue(request, UPLOAD);
    }

    synchronized boolean uploaded(Permit permit, String serverFileId) {
        if (!finished(permit, UPLOAD, Stage.UPLOADING) || !validId(serverFileId)) return false;
        fileId = serverFileId;
        prepared = null;
        pending = null;
        stage = Stage.UPLOADED;
        return true;
    }

    synchronized Permit beginImport(Object uri, String selectedFileId, Object request) {
        if (stage != Stage.UPLOADED || uri != selectedUri || !fileId.equals(selectedFileId) || request == null) return null;
        stage = Stage.IMPORTING;
        return issue(request, IMPORT);
    }

    synchronized boolean imported(Permit permit, String serverTaskId) {
        if (!finished(permit, IMPORT, Stage.IMPORTING) || !validId(serverTaskId)) return false;
        taskId = serverTaskId;
        pending = null;
        stage = Stage.POLLING;
        return true;
    }

    synchronized Permit beginPoll(String requestedTaskId, Object request) {
        if (stage != Stage.POLLING || !taskId.equals(requestedTaskId) || request == null) return null;
        if (pending != null && !pending.consumed) return null;
        return issue(request, POLL);
    }

    synchronized boolean isPending(Object request) {
        return stage != Stage.CLOSED && pending != null && !pending.consumed && request != null && pending.input == request;
    }

    synchronized boolean transfer(Object original, Object wrapper) {
        if (!isPending(original) || wrapper == null || wrapper == original || pending.transferred) return false;
        pending.input = wrapper;
        pending.transferred = true;
        return true;
    }

    synchronized boolean matchesMultipart(Object request, String name, File file) {
        return isPending(request) && UPLOAD.equals(pending.path) && "file".equals(name) && prepared == file;
    }

    synchronized boolean consume(Object input, String finalUrl, int method, String multipartName, File multipartFile) {
        if (!isPending(input)) return false;
        Permit permit = pending;
        permit.consumed = true;
        permit.input = null;
        boolean expectedBody = UPLOAD.equals(permit.path)
            ? "file".equals(multipartName) && multipartFile == prepared
            : multipartName == null && multipartFile == null;
        permit.accepted = method == 1 && (HOST + permit.path).equals(finalUrl) && expectedBody;
        if (!permit.accepted) close();
        return permit.accepted;
    }

    synchronized boolean allowsTransport(Permit permit) {
        return stage != Stage.CLOSED && permit != null && pending == permit && permit.accepted;
    }

    synchronized void close() {
        stage = Stage.CLOSED;
        if (pending != null) pending.input = null;
        pending = null;
        prepared = null;
        fileId = null;
        taskId = null;
    }

    private Permit issue(Object request, String path) {
        pending = new Permit(request, path);
        return pending;
    }

    private boolean finished(Permit permit, String path, Stage expectedStage) {
        return stage == expectedStage && permit != null && permit == pending
            && permit.accepted && path.equals(permit.path);
    }

    private static boolean validId(String value) {
        return value != null && !value.trim().isEmpty();
    }

    static final class Permit {
        private Object input;
        private final String path;
        private boolean transferred;
        private boolean consumed;
        private boolean accepted;

        private Permit(Object input, String path) {
            this.input = input;
            this.path = path;
        }
    }
}
