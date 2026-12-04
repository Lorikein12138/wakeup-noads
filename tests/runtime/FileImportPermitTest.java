package com.suda.yzune.wakeupschedule.slim;

import java.io.File;

public final class FileImportPermitTest {
    public static void main(String[] args) {
        Object uri = new Object();
        File file = new File("selected.csv");
        Object raw = new Object();
        Object wrapper = new Object();
        FileImportPermit current = new FileImportPermit(uri);
        check(current.beginUpload(new Object(), file, raw) == null, "unselected URI");
        check(current.beginImport(uri, "file-id", raw) == null, "confirm before upload");
        check(current.beginPoll("task-id", raw) == null, "poll before parse");
        FileImportPermit.Permit uploaded = current.beginUpload(uri, file, raw);
        check(uploaded != null, "prepared file");
        check(current.beginUpload(uri, file, new Object()) == null, "duplicate upload");
        check(!current.uploaded(uploaded, "file-id"), "unconsumed response");
        check(current.transfer(raw, wrapper), "encrypt");
        check(!current.transfer(wrapper, raw), "duplicate transfer");
        check(current.matchesMultipart(wrapper, "file", file), "multipart file");
        check(!current.matchesMultipart(wrapper, "file", new File("selected.csv")), "replaced file identity");
        String uploadUrl = FileImportPermit.HOST + FileImportPermit.UPLOAD;
        check(!current.consume(raw, uploadUrl, 1, "file", file), "raw permit moved");
        check(current.consume(wrapper, uploadUrl, 1, "file", file), "authorized single upload");
        check(!current.consume(wrapper, uploadUrl, 1, "file", file), "duplicate queue");
        check(current.uploaded(uploaded, "file-id"), "accepted upload response");
        check(current.beginImport(uri, "alien-file", raw) == null, "different server file ID");
        FileImportPermit.Permit imported = current.beginImport(uri, "file-id", raw);
        check(imported != null, "user confirmation");
        check(current.consume(raw, FileImportPermit.HOST + FileImportPermit.IMPORT, 1, null, null), "authorized parse");
        check(!current.imported(uploaded, "task-id"), "stale response");
        check(current.imported(imported, "task-id"), "task returned by parse");
        check(current.beginPoll("alien-task", raw) == null, "different task");
        check(current.beginPoll("task-id", raw) != null, "first poll");
        check(current.beginPoll("task-id", wrapper) == null, "concurrent pending poll");
        check(current.consume(raw, FileImportPermit.HOST + FileImportPermit.POLL, 1, null, null), "authorized poll");
        check(current.beginPoll("task-id", wrapper) != null, "next poll");
        current.close();
        check(!current.consume(wrapper, FileImportPermit.HOST + FileImportPermit.POLL, 1, null, null), "closed activity");
        check(current.beginPoll("task-id", raw) == null, "closed operation");

        outsideSelection(uri, file, raw, "https://other.example" + FileImportPermit.UPLOAD, 1, "file", file);
        outsideSelection(uri, file, raw, "http://api.wakeup.fun" + FileImportPermit.UPLOAD, 1, "file", file);
        outsideSelection(uri, file, raw, uploadUrl + "?other=true", 1, "file", file);
        outsideSelection(uri, file, raw, FileImportPermit.HOST + "/wakeup/log/collect", 1, "file", file);
        outsideSelection(uri, file, raw, uploadUrl, 0, "file", file);
        outsideSelection(uri, file, raw, uploadUrl, 1, "other", file);
        outsideSelection(uri, file, raw, uploadUrl, 1, "file", new File("selected.csv"));
        System.out.println("File import permits accepted the selected operation and rejected all mismatches.");
    }

    private static void outsideSelection(Object uri, File file, Object request,
            String url, int method, String field, File body) {
        FileImportPermit current = new FileImportPermit(uri);
        FileImportPermit.Permit permit = current.beginUpload(uri, file, request);
        check(!current.consume(request, url, method, field, body), "reject mismatched request");
        check(!current.uploaded(permit, "file-id"), "reject mismatched response");
        check(!current.consume(request, FileImportPermit.HOST + FileImportPermit.UPLOAD, 1, "file", file), "revoke failed permit");
    }

    private static void check(boolean value, String operation) {
        if (!value) throw new AssertionError(operation);
    }
}
