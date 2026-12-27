package com.suda.yzune.wakeupschedule.slim;

import java.io.File;
import java.io.FilterInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Collections;
import java.util.concurrent.Executor;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

public final class CrashLogTest {
    public static void main(String[] args) throws Exception {
        testCrashReportCarriesHeaderThreadAndCauses();
        testHandlerWritesThenDelegates();
        testHandlerDelegatesWhenSinkOrHeaderFails();
        testHandlerWithoutPreviousDoesNotThrow();
        testFileNameIsSafe();
        testOnlyNewAbnormalExitsAreReported();
        testExitReportListsRecordsAndTraces();
        testNativeTraceKeepsReadableRuns();
        testWatermarkRoundTrip();
        testInstallNeverThrowsAndChainsOutsideAndroid();
        testAutomaticLogDirectoryAndUtf8Write();
        testReportsSafe();
        testDiagnosticHeaderRules();
        testSanitizerStreamingAndLineBoundaries();
        testLogStoreFiltersAndSanitizesEveryReadPath();
        testLegacyDownloadHeaderOwnership();
        testLogPageControllerCopiesAndExportsSanitizedSnapshot();
        testLogPageFailuresAndBridgeAbi();
        testLogPageExplicitActivityLaunchAndMode();
        testActivityOwnedPageThemeInsetsAndDetach();
        testProductionLogPageRendererStatesAndInitializationFailure();
        testActivityOwnedBackAndStaleCallbacks();
        testActivityOwnedSafResultAndFailure();
        testActivityOwnedExportStagesSurviveRecreation();
        testExportSessionCancellationAndStaleResults();
        testReadCloseFailuresAreNotSuccess();
        testMediaStoreProductionAdapterAndStates();
        testMediaStoreMultipleSourcesHaveStableOrdering();
        testExactLimitsAndUtf8Prefix();
        testSnapshotCleanupAndDocumentAdapter();
        testWritingAndFinalizingCallbacksAreIdempotent();
        testQueuedCompletionDoesNotOverwriteNextSelection();
        testStaleGenerationCallbacksReleaseResources();
        testAndroidHostOpenFailuresUseControllerPath();
        testDeleteExceptionUsesFixedResidualMessage();
        testOrphanCleanupDuringWritingAndCancellation();
        testLogSummaryLevelsAndRecords();
        testLogStoreDeleteAndMergedSnapshot();
        testLogPageControllerSelectionDeleteAndExportAll();
        testProductionLogPageSelectionAndDeleteRender();
        testLogPageListenerProxyAnswersFrameworkDefaultMethods();
        System.out.println("CrashLogTest passed (10 legacy + 6 round-1 + 7 round-2 + 7 round-3 + 5 round-4 + 1 round-5 + 1 local-log + 3 log-delete-export + 1 listener-proxy groups)");
    }

    private static void testCrashReportCarriesHeaderThreadAndCauses() {
        Map<String, String> header = new LinkedHashMap<String, String>();
        header.put("package", "io.github.wakeupnoads");
        header.put("android", "14 (API 34)");
        Throwable error = new IllegalStateException("outer-secret student=827361", new UnsupportedOperationException("inner-secret"));
        error.setStackTrace(new StackTraceElement[] { new StackTraceElement("com.example.CrashPath", "run", "CrashPath.java", 5) });
        String report = CrashLog.crashReport(header, "main", error);
        check(report.startsWith("wakeup-noads crash log\n"), "report has a title line");
        check(report.contains("package: io.github.wakeupnoads\n"), "header values are written");
        check(report.indexOf("package:") < report.indexOf("android:"), "header order is preserved");
        check(report.contains("thread: main\n"), "crashing thread is named");
        check(report.contains("java.lang.IllegalStateException: [redacted]"), "exception type is kept and message hidden");
        check(report.contains("Caused by: java.lang.UnsupportedOperationException: [redacted]"), "cause type and relation are kept");
        check(!report.contains("outer-secret") && !report.contains("827361") && !report.contains("inner-secret"), "exception messages and identity numbers are absent");
        check(report.contains("com.example.CrashPath.run(CrashPath.java:5)"), "safe stack frames are written");
        check(CrashLog.stackTrace(null).equals("null\n"), "a null throwable is still reported");
    }

    private static void testHandlerWritesThenDelegates() {
        final List<String> events = new ArrayList<String>();
        final AtomicReference<String> written = new AtomicReference<String>();
        final AtomicReference<Throwable> delegatedError = new AtomicReference<Throwable>();
        Thread.UncaughtExceptionHandler previous = new Thread.UncaughtExceptionHandler() {
            @Override public void uncaughtException(Thread thread, Throwable error) { delegatedError.set(error); events.add("previous:" + error.getMessage()); }
        };
        CrashLog.Handler handler = new CrashLog.Handler(previous, new CrashLog.Sink() {
            @Override public void write(String fileName, String content) {
                events.add("write:" + fileName.substring(0, 6));
                written.set(content);
            }
        }, header("model", "test-device"));
        RuntimeException original = new RuntimeException("boom");
        handler.uncaughtException(Thread.currentThread(), original);
        check(events.equals(Arrays.asList("write:crash-", "previous:boom")), "the log is written before the original handler runs");
        check(delegatedError.get() == original, "the original handler receives the unchanged Throwable exactly once");
        check(!written.get().contains("model") && !written.get().contains("test-device"), "unknown device header fields are omitted");
        check(written.get().contains("java.lang.RuntimeException: [redacted]"), "safe exception type is retained at the sink");
        check(!written.get().contains("boom"), "free exception message is absent at the sink");
    }

    private static void testHandlerDelegatesWhenSinkOrHeaderFails() {
        final AtomicInteger delegated = new AtomicInteger();
        Thread.UncaughtExceptionHandler previous = new Thread.UncaughtExceptionHandler() {
            @Override public void uncaughtException(Thread thread, Throwable error) { delegated.incrementAndGet(); }
        };
        new CrashLog.Handler(previous, new CrashLog.Sink() {
            @Override public void write(String fileName, String content) throws Exception { throw new java.io.IOException("disk full"); }
        }, header("a", "b")).uncaughtException(Thread.currentThread(), new RuntimeException("x"));
        check(delegated.get() == 1, "a failing sink still reaches the original handler");

        final AtomicReference<String> written = new AtomicReference<String>();
        new CrashLog.Handler(previous, new CrashLog.Sink() {
            @Override public void write(String fileName, String content) { written.set(content); }
        }, new CrashLog.Header() {
            @Override public Map<String, String> collect() { throw new IllegalStateException("no context"); }
        }).uncaughtException(Thread.currentThread(), new RuntimeException("y"));
        check(delegated.get() == 2, "a failing header still reaches the original handler");
        check(written.get() != null && written.get().contains("java.lang.RuntimeException: [redacted]"), "a failing header still writes a safe stack trace");
        check(!written.get().contains("no context") && !written.get().contains(": y"), "header and exception messages remain hidden");

        new CrashLog.Handler(previous, new CrashLog.Sink() {
            @Override public void write(String fileName, String content) { throw new OutOfMemoryError("simulated"); }
        }, header("a", "b")).uncaughtException(Thread.currentThread(), new RuntimeException("z"));
        check(delegated.get() == 3, "an Error inside the sink still reaches the original handler");
    }

    private static void testHandlerWithoutPreviousDoesNotThrow() {
        final AtomicInteger writes = new AtomicInteger();
        new CrashLog.Handler(null, new CrashLog.Sink() {
            @Override public void write(String fileName, String content) { writes.incrementAndGet(); }
        }, header("a", "b")).uncaughtException(null, new RuntimeException("no previous"));
        check(writes.get() == 1, "the report is written without an original handler or thread");
    }

    private static void testFileNameIsSafe() {
        String name = CrashLog.fileName("crash", 1_760_000_000_000L);
        check(name.matches("crash-\\d{8}-\\d{6}-\\d{3}-\\d+\\.txt"), "file name is timestamped, numeric, and .txt: " + name);
    }

    private static void testOnlyNewAbnormalExitsAreReported() {
        List<CrashLog.ExitRecord> records = new ArrayList<CrashLog.ExitRecord>();
        records.add(record(300, CrashLog.REASON_CRASH_NATIVE));
        records.add(record(100, CrashLog.REASON_CRASH));
        records.add(record(400, 10));
        records.add(record(250, CrashLog.REASON_ANR));
        records.add(record(50, CrashLog.REASON_INITIALIZATION_FAILURE));
        records.add(record(200, 3));
        List<CrashLog.ExitRecord> fresh = CrashLog.newRecords(records, 60);
        check(fresh.size() == 3, "only reportable records after the watermark are selected");
        check(fresh.get(0).timestamp == 100 && fresh.get(1).timestamp == 250 && fresh.get(2).timestamp == 300, "records are oldest first");
        check(CrashLog.latestTimestamp(records, 60) == 400, "the watermark advances past non-reportable records too");
        check(CrashLog.latestTimestamp(new ArrayList<CrashLog.ExitRecord>(), 60) == 60, "no records keep the watermark");
        for (int reason : new int[] { 1, 2, 4, 5, 6, 7, 9 }) check(CrashLog.isReportable(reason), "reason " + reason + " is reportable");
        for (int reason : new int[] { 0, 3, 8, 10, 11, 12, 13, 14, 15, 16 }) check(!CrashLog.isReportable(reason), "reason " + reason + " is ordinary");
    }

    private static void testExitReportListsRecordsAndTraces() {
        CrashLog.ExitRecord nativeCrash = record(1_760_000_000_000L, CrashLog.REASON_CRASH_NATIVE);
        nativeCrash.trace = "Abort message: 'signature mismatch'";
        CrashLog.ExitRecord javaCrash = record(1_760_000_100_000L, CrashLog.REASON_CRASH);
        String report = CrashLog.exitReport(header("android", "11 (API 30)").collect(),Arrays.asList(nativeCrash, javaCrash));
        check(report.startsWith("wakeup-noads exit log\nandroid: 11 (API 30)\n"), "exit report has title and header");
        check(report.contains(" CRASH_NATIVE ==\n[redacted]\n-- trace --\n[redacted]\n"), "native free summary and abort text are hidden");
        check(report.contains(" CRASH ==\n[redacted]\n"), "system summary is hidden");
        check(!report.contains("summary-176") && !report.contains("signature mismatch"), "exit descriptions do not leak");
        check(report.indexOf("CRASH_NATIVE") < report.indexOf(" CRASH ==\n"), "records keep their order");
        check(CrashLog.reasonName(42).equals("REASON_42"), "unknown reasons are still named");
    }

    private static void testNativeTraceKeepsReadableRuns() {
        byte[] data = new byte[] { 0x0a, 0x05, 'a', 'b', 0x12, 'l', 'i', 'b', 'c', '.', 's', 'o', 0x00, 'x', 0x1a,
            'A', 'b', 'o', 'r', 't', ' ', 'm', 's', 'g', (byte) 0xff };
        String text = CrashLog.traceText(data, false, true);
        check(text.equals("libc.so\nAbort msg\n"), "binary traces keep only printable runs: " + text);
        check(CrashLog.traceText("ANR trace".getBytes(Charset.forName("UTF-8")), true, false).equals("ANR trace\n[truncated]\n"), "text traces are kept and truncation is marked");
    }

    private static void testWatermarkRoundTrip() throws Exception {
        File directory = cacheTemp("crash-log-test");
        try {
            File file = new File(new File(directory, "nested"), "watermark");
            check(CrashLog.readWatermark(file) == 0L, "a missing watermark reads as zero");
            CrashLog.writeWatermark(file, 1_760_000_000_123L);
            check(CrashLog.readWatermark(file) == 1_760_000_000_123L, "the watermark round-trips");
            Files.write(file.toPath(), "garbage".getBytes(Charset.forName("UTF-8")));
            check(CrashLog.readWatermark(file) == 0L, "a corrupt watermark reads as zero");
        } finally {
            deleteTree(directory);
        }
    }

    private static void testInstallNeverThrowsAndChainsOutsideAndroid() {
        Thread.UncaughtExceptionHandler original = Thread.getDefaultUncaughtExceptionHandler();
        final AtomicInteger delegated = new AtomicInteger();
        Thread.UncaughtExceptionHandler previous = new Thread.UncaughtExceptionHandler() {
            @Override public void uncaughtException(Thread thread, Throwable error) { delegated.incrementAndGet(); }
        };
        try {
            Thread.setDefaultUncaughtExceptionHandler(previous);
            CrashLog.install(null);
            check(Thread.getDefaultUncaughtExceptionHandler() == previous, "a null context installs nothing");
            CrashLog.install(new Object());
            Thread.UncaughtExceptionHandler installed = Thread.getDefaultUncaughtExceptionHandler();
            check(installed instanceof CrashLog.Handler, "the crash handler is installed");
            CrashLog.install(new Object());
            check(Thread.getDefaultUncaughtExceptionHandler() == installed, "a second install is a no-op");
            installed.uncaughtException(Thread.currentThread(), new RuntimeException("no android"));
            check(delegated.get() == 1, "without Android storage the original handler still runs");
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(original);
        }
    }

    private static void testAutomaticLogDirectoryAndUtf8Write() throws Exception {
        File root = cacheTemp("calendar-tab-auto-log-");
        try {
            File publicDirectory = new File(root, "public-download");
            check(publicDirectory.mkdirs(), "test public sentinel directory is created under tools cache");
            File sentinel = new File(publicDirectory, "existing.txt");
            byte[] sentinelBytes = "legacy-public-sentinel".getBytes("UTF-8");
            Files.write(sentinel.toPath(), sentinelBytes);
            File written = CrashLog.writeAutomaticLog(root, "crash-20261012-010203-004-12.txt",
                "wakeup-noads crash log\npackage: io.github.wakeupnoads\nmessage: 密码=secret-value\n");
            check(written.getParentFile().equals(CrashLog.logDirectory(root)), "automatic writes use the shared crash-logs directory helper");
            check(written.isFile(), "automatic writing creates the private directory and file");
            String actual = new String(Files.readAllBytes(written.toPath()), "UTF-8");
            check(actual.contains("package: io.github.wakeupnoads") && actual.contains("[redacted]"), "automatic file is UTF-8 and sanitized before its first write");
            check(!actual.contains("secret-value"), "automatic file never contains the synthetic secret");
            check(Arrays.equals(sentinelBytes, Files.readAllBytes(sentinel.toPath())), "public directory sentinel remains byte-for-byte unchanged");
            check(!new File(publicDirectory, written.getName()).exists(), "automatic writing does not create a public fallback");
            boolean nullFailed = false;
            try { CrashLog.writeAutomaticLog(null, "crash-20261012-010203-005-12.txt", "raw"); }
            catch (IOException expected) { nullFailed = true; }
            check(nullFailed, "null external-files root fails explicitly");
            File regularFile = new File(root, "not-a-directory");
            Files.write(regularFile.toPath(), new byte[] { 1 });
            boolean unwritableFailed = false;
            try { CrashLog.writeAutomaticLog(regularFile, "crash-20261012-010203-006-12.txt", "raw"); }
            catch (IOException expected) { unwritableFailed = true; }
            check(unwritableFailed, "an unusable external-files root fails without fallback");

            File watermark = new File(root, "files/watermark");
            CrashLog.writeWatermark(watermark, 100L);
            boolean sinkFailed = false;
            try {
                CrashLog.persistExitReportThenWatermark(new CrashLog.Sink() {
                    @Override public void write(String name, String content) throws Exception { throw new IOException("write failure"); }
                }, "exit-20261012-010203-004-12.txt", "wakeup-noads exit log\n", watermark, 100L, 200L);
            } catch (IOException expected) { sinkFailed = true; }
            check(sinkFailed && CrashLog.readWatermark(watermark) == 100L, "failed exit report write cannot advance the watermark");
            final AtomicReference<String> exitWrite = new AtomicReference<String>();
            CrashLog.persistExitReportThenWatermark(new CrashLog.Sink() {
                @Override public void write(String name, String content) { exitWrite.set(content); }
            }, "exit-20261012-010203-004-12.txt", "wakeup-noads exit log\n[redacted]\n", watermark, 100L, 200L);
            check(exitWrite.get() != null && CrashLog.readWatermark(watermark) == 200L, "successful exit write precedes watermark advancement");
        } finally { deleteTree(root); }
    }

    private static void testReportsSafe() {
        Map<String, String> header = new LinkedHashMap<String, String>();
        header.put("time", CrashLog.formatTime(1_760_000_000_000L));
        header.put("package", "io.github.wakeupnoads");
        header.put("version", "1.2.3 (42)");
        header.put("android", "14 (API 34)");
        header.put("abi", "[arm64-v8a, armeabi-v7a]");
        header.put("webview", "com.android.webview 129.0.6668.81");
        header.put("device", "Pixel Model-Sensitive");
        header.put("fingerprint", "brand/device/id/827361");
        header.put("private-key", "token=never-output");
        Throwable failure = new IllegalStateException("Alice Example student 827361 phone 13800138000 email alice@example.invalid password=p@ss",
            new UnsupportedOperationException("Cookie: sid=abc; Authorization: Bearer token-value"));
        failure.addSuppressed(new IllegalArgumentException("JWT eyJhbGciOiJIUzI1NiJ9.fake.payload"));
        String report = CrashLog.crashReport(header, "Custom-Alice-Thread", failure);
        check(report.startsWith("wakeup-noads crash log\n"), "crash report title remains");
        check(report.contains("package: io.github.wakeupnoads") && report.contains("version: 1.2.3 (42)"), "validated package and version remain");
        check(report.contains("android: 14 (API 34)") && report.contains("abi: [arm64-v8a, armeabi-v7a]"), "validated platform diagnostics remain");
        check(report.contains("webview: com.android.webview 129.0.6668.81"), "validated WebView diagnostic remains");
        check(report.contains("thread: [redacted]"), "arbitrary thread name is hidden");
        check(report.contains("java.lang.IllegalStateException: [redacted]") && report.contains("Caused by: java.lang.UnsupportedOperationException: [redacted]"), "exception and cause classes remain while messages are fixed placeholders");
        check(report.contains("Suppressed: java.lang.IllegalArgumentException: [redacted]"), "suppressed exception structure remains");
        check(report.contains("CrashLogTest.testReportsSafe"), "safe Java stack frames remain");
        for (String secret : new String[] { "Alice Example", "827361", "13800138000", "alice@example.invalid", "p@ss", "sid=abc", "Bearer", "token-value", "eyJhbGci", "Pixel", "fingerprint", "private-key" }) {
            check(!report.contains(secret), "crash report omits synthetic secret: " + secret);
        }

        Map<String, String> unsafeHeader = new LinkedHashMap<String, String>();
        unsafeHeader.put("package", "io.github.wakeupnoads\nAuthorization: bearer encoded");
        unsafeHeader.put("android", "14 (API 34) https://private.invalid/?token=one");
        unsafeHeader.put("unknown-field", "value-should-not-appear");
        CrashLog.ExitRecord record = new CrashLog.ExitRecord(1_760_000_000_000L, CrashLog.REASON_ANR,
            "name=Alice student=827361 /data/user/0/io.github.wakeupnoads/private.json", null);
        record.trace = "Abort message: token=exit-secret\nCmd line: io.github.wakeupnoads user=Alice\n"
            + "    at com.suda.yzune.wakeupschedule.slim.LogPage.select(LogPage.java:88)\n"
            + "#00 pc 0000000000001a2b /data/app/private/libdiagnostic.so (safeSymbol+12)\n"
            + "    at com.suda.yzune.wakeupschedule.slim.LogPage.copySelected(LogPage.java:120)\n";
        String exit = CrashLog.exitReport(unsafeHeader, Collections.singletonList(record));
        check(exit.contains(CrashLog.formatTime(record.timestamp) + " ANR =="), "exit timestamp and reason are retained in the record boundary");
        check(exit.contains("package: [redacted]") && exit.contains("android: [redacted]"), "malformed allowed header values are replaced as whole values");
        check(!exit.contains("unknown-field") && !exit.contains("value-should-not-appear"), "unknown header keys and values are omitted");
        check(exit.contains("[redacted]\n-- trace --") && exit.contains("LogPage.select(LogPage.java:88)"), "summary is hidden while a safe ANR Java frame remains");
        check(exit.contains("#00 pc 0000000000001a2b libdiagnostic.so (safeSymbol+12)"), "native pc, library basename, and safe symbol remain without path");
        for (String secret : new String[] { "Alice", "827361", "exit-secret", "/data/", "private.json", "Cmd line", "Authorization", "encoded" }) {
            check(!exit.contains(secret), "exit report omits synthetic free text: " + secret);
        }
    }

    private static void testDiagnosticHeaderRules() throws Exception {
        File root = cacheTemp("calendar-tab-r2-header-");
        try {
            final Map<String, String> fields = new LinkedHashMap<String, String>();
            fields.put("abi", "Alice Example");
            fields.put("version", "Student827361 (42)");
            fields.put("android", "Pixel 14 (API 34)");
            fields.put("webview", "com.Student827361.webview 1.2");
            fields.put("pid", "123456");
            fields.put("package", LogStore.PACKAGE_NAME);
            final AtomicReference<String> sinkText = new AtomicReference<String>();
            CrashLog.Handler handler = new CrashLog.Handler(null, new CrashLog.Sink() {
                @Override public void write(String fileName, String content) { sinkText.set(content); }
            }, new CrashLog.Header() {
                @Override public Map<String, String> collect() { return fields; }
            });
            RuntimeException handlerFailure = new RuntimeException("private crash detail");
            handlerFailure.setStackTrace(new StackTraceElement[] { new StackTraceElement("com.example.Crash", "run", "Crash.java", 12) });
            handler.uncaughtException(Thread.currentThread(), handlerFailure);
            String captured = sinkText.get();
            String handlerExpected = "wakeup-noads crash log\n"
                + "abi: [redacted]\nversion: [redacted]\nandroid: [redacted]\nwebview: [redacted]\n"
                + "pid: 123456\npackage: io.github.wakeupnoads\nthread: main\n\n"
                + "java.lang.RuntimeException: [redacted]\n\tat com.example.Crash.run(Crash.java:12)\n";
            check(handlerExpected.equals(captured), "real Handler/Sink output exactly matches hand-written safe diagnostics and stack expectation");

            String raw = "wakeup-noads exit log\n"
                + "abi: [arm64-v8a, armeabi-v7a]\n"
                + "version: v6.5.2-r4 (546123)\n"
                + "version: wakeup-noads-v6.5.4-r1 (543)\n"
                + "version: wakeup-noads-v6.5.4-r2 (546)\n"
                + "version: v6.5.4 (543)\n"
                + "version: 1.2.3 (42)\n"
                + "version: fake-wakeup-noads-v6.5.4-r1 (543)\n"
                + "version: wakeup-noads-v6.5.4-rx (543)\n"
                + "version: v827361 (42)\n"
                + "android: 14.1 (API 999)\n"
                + "webview: com.android.webview 129.0.6668.81\n"
                + "webview: com.google.android.webview 130.1\n"
                + "webview: com.android.chrome 131.2.3.4\n"
                + "version: Student827361 (42)\n"
                + "version: 1.2.3 (2147483648)\n"
                + "version: 1.2.3 (42) token=private\n"
                + "version: 1.2.3\u0085 (42)\n"
                + "version: 1.2.3" + (char) 1 + " (42)\n"
                + "version: 1.2.3-r12345 (42)\n"
                + "version: 1.23456 (42)\n"
                + "abi: [arm64-v8a, Alice Example]\n"
                + "abi: [arm64-v8a,]\n"
                + "abi: [arm64-v8a, arm64-v8a]\n"
                + "abi: x86_64\n"
                + "webview: com.Student827361.webview 1.2\n"
                + "webview: com.example.webview 129.0\n"
                + "android: 14 (API 1000)\n"
                + "pid: 123456\n"
                + "#00 pc 0000000000001a2b /data/app/private/libdiagnostic.so (safeSymbol+12)\n"
                + "model: Alice Example\n";
            String expected = "wakeup-noads exit log\n"
                + "abi: [arm64-v8a, armeabi-v7a]\n"
                + "version: v6.5.2-r4 (546123)\n"
                + "version: wakeup-noads-v6.5.4-r1 (543)\n"
                + "version: wakeup-noads-v6.5.4-r2 (546)\n"
                + "version: v6.5.4 (543)\n"
                + "version: 1.2.3 (42)\n"
                + "version: [redacted]\n"
                + "version: [redacted]\n"
                + "version: [redacted]\n"
                + "android: 14.1 (API 999)\n"
                + "webview: com.android.webview 129.0.6668.81\n"
                + "webview: com.google.android.webview 130.1\n"
                + "webview: com.android.chrome 131.2.3.4\n"
                + "version: [redacted]\n"
                + "version: [redacted]\n"
                + "version: [redacted]\n"
                + "version: [redacted]\n"
                + "version: [redacted]\n"
                + "version: [redacted]\n"
                + "version: [redacted]\n"
                + "abi: [redacted]\n"
                + "abi: [redacted]\n"
                + "abi: [arm64-v8a, arm64-v8a]\n"
                + "abi: x86_64\n"
                + "webview: [redacted]\n"
                + "webview: [redacted]\n"
                + "android: [redacted]\n"
                + "pid: 123456\n"
                + "#00 pc 0000000000001a2b libdiagnostic.so (safeSymbol+12)\n"
                + "[redacted]\n";
            String streamOutput = CrashLog.sanitizeText(raw);
            check(expected.equals(streamOutput), "shared sanitizer enforces fixed field rules while preserving six-digit versionCode/PID and native pc; expected="
                + expected.replace("\n", "\\n") + "; actual=" + streamOutput.replace("\n", "\\n"));
            check(expected.equals(CrashLog.sanitizeText(streamOutput)), "diagnostic normalization is idempotent");

            Map<String, String> publishedVersionHeader = new LinkedHashMap<String, String>();
            publishedVersionHeader.put("package", "io.github.wakeupnoads");
            publishedVersionHeader.put("version", "wakeup-noads-v6.5.4-r1 (543)");
            publishedVersionHeader.put("pid", "123456");
            final AtomicReference<String> publishedSink = new AtomicReference<String>();
            CrashLog.Handler publishedHandler = new CrashLog.Handler(null, new CrashLog.Sink() {
                @Override public void write(String fileName, String content) { publishedSink.set(content); }
            }, new CrashLog.Header() { @Override public Map<String, String> collect() { return publishedVersionHeader; } });
            RuntimeException publishedFailure = new RuntimeException("hidden message");
            publishedFailure.setStackTrace(new StackTraceElement[0]);
            publishedHandler.uncaughtException(Thread.currentThread(), publishedFailure);
            String publishedHandlerExpected = "wakeup-noads crash log\npackage: io.github.wakeupnoads\n"
                + "version: wakeup-noads-v6.5.4-r1 (543)\npid: 123456\nthread: main\n\n"
                + "java.lang.RuntimeException: [redacted]\n";
            check(publishedHandlerExpected.equals(publishedSink.get()), "the fixed published version prefix survives the real Handler/Sink with exact output");

            CrashLog.ExitRecord record = new CrashLog.ExitRecord(1_760_000_000_000L, CrashLog.REASON_CRASH, "summary hidden", null);
            record.trace = "    at com.example.Crash.run(Crash.java:12)\n";
            List<CrashLog.ExitRecord> records = Collections.singletonList(record);
            String exit = CrashLog.exitReport(fields, records);
            String exitExpected = "wakeup-noads exit log\n"
                + "abi: [redacted]\nversion: [redacted]\nandroid: [redacted]\nwebview: [redacted]\n"
                + "pid: 123456\npackage: io.github.wakeupnoads\n"
                + "\n== " + CrashLog.formatTime(record.timestamp) + " CRASH ==\n[redacted]\n-- trace --\n"
                + "\tat com.example.Crash.run(Crash.java:12)\n";
            check(exitExpected.equals(exit), "exitReport output exactly matches independent type-specific fields, summary, and safe-stack expectation");

            CrashLog.ExitRecord publishedRecord = new CrashLog.ExitRecord(1_760_000_000_001L, CrashLog.REASON_CRASH_NATIVE, "hidden native summary", null);
            publishedRecord.trace = "    at com.example.Native.run(Native.java:21)\n";
            String publishedExitExpected = "wakeup-noads exit log\npackage: io.github.wakeupnoads\n"
                + "version: wakeup-noads-v6.5.4-r1 (543)\npid: 123456\n"
                + "\n== " + CrashLog.formatTime(publishedRecord.timestamp) + " CRASH_NATIVE ==\n[redacted]\n-- trace --\n"
                + "\tat com.example.Native.run(Native.java:21)\n";
            check(publishedExitExpected.equals(CrashLog.exitReport(publishedVersionHeader, Collections.singletonList(publishedRecord))),
                "the fixed published version prefix survives exitReport with exact independent header and safe-trace expectation");

            File productDirectory = new File(root, "published-product");
            check(productDirectory.mkdirs(), "published-version product-read fixture directory is created");
            FixtureSource productSource = new FixtureSource("app", "应用目录", productDirectory);
            String publishedRaw = "wakeup-noads crash log\n"
                + "package: io.github.wakeupnoads\n"
                + "version: wakeup-noads-v6.5.4-r1 (543)\n"
                + "version: fake-wakeup-noads-v6.5.4-r1 (543)\n"
                + "pid: 123456\nthread: main\n\n"
                + "java.lang.RuntimeException: private message\n"
                + "\tat com.example.Crash.run(Crash.java:12)\n";
            String publishedProductExpected = "wakeup-noads crash log\n"
                + "package: io.github.wakeupnoads\n"
                + "version: wakeup-noads-v6.5.4-r1 (543)\n"
                + "version: [redacted]\npid: 123456\nthread: main\n\n"
                + "java.lang.RuntimeException: [redacted]\n"
                + "\tat com.example.Crash.run(Crash.java:12)\n";
            LogStore.Entry productEntry = productSource.add("crash-20261012-010204-001-12.txt", 1L, publishedRaw);
            LogStore productStore = new LogStore(Collections.<LogStore.Source>singletonList(productSource));
            check(publishedProductExpected.equals(productStore.preview(productEntry).text)
                && publishedProductExpected.equals(productStore.copyText(productEntry).text),
                "real Store preview/copy preserve the fixed published version and reject a pseudo-prefix against an independent expected body");
            File productSnapshot = productStore.snapshot(productEntry, root);
            try {
                check(Arrays.equals(publishedProductExpected.getBytes("UTF-8"), Files.readAllBytes(productSnapshot.toPath())),
                    "real Store snapshot keeps the published version and safe stack without the pseudo-prefix or message");
            } finally { LogPage.deleteSnapshotForTest(productSnapshot); }
            Object productOwner = new Object();
            ManualHost productHost = new ManualHost();
            LogPage.Controller productController = new LogPage.Controller(productOwner, productStore, productHost);
            readyController(productController, productHost, productEntry);
            check(publishedProductExpected.equals(lastState(productHost.states).preview),
                "real Controller selection renders the same independently expected safe version header");
            productController.copySelected(); productHost.runAllIo();
            check(publishedProductExpected.equals(productHost.copied), "real Controller clipboard receives the complete expected safe product body");
            productController.exportSelected(root); productHost.runNextIo();
            check(productController.onActivityResult(productOwner, LogPage.EXPORT_REQUEST_CODE, LogPage.RESULT_OK, new FakeUri("content")),
                "real Controller accepts the matching product URI after preparing the complete snapshot");
            productHost.runAllIo();
            check(productHost.target != null && Arrays.equals(publishedProductExpected.getBytes("UTF-8"), productHost.target.toByteArray())
                && productHost.toasts.contains("导出成功"), "real Controller target write retains only the independent safe product expected bytes");
            productController.close();

            File automatic = CrashLog.writeAutomaticLog(new File(root, "external"),
                "crash-20261012-010203-004-12.txt", raw);
            String automaticText = new String(Files.readAllBytes(automatic.toPath()), "UTF-8");
            check(expected.equals(automaticText) && !automaticText.contains("Student827361")
                && !automaticText.contains("Alice Example"), "automatic on-disk writing applies the shared sanitizer at the sink boundary");

            ByteArrayOutputStream streamed = new ByteArrayOutputStream();
            CrashLog.writeSanitized(new ByteArrayInputStream(raw.getBytes("UTF-8")), streamed);
            check(Arrays.equals(expected.getBytes("UTF-8"), streamed.toByteArray()), "shared stream entry uses independent full output expectation");
        } finally { deleteTree(root); }
    }

    private static void testSanitizerStreamingAndLineBoundaries() throws Exception {
        String secret = "827361";
        String base64 = java.util.Base64.getEncoder().encodeToString("student=827361 password=secret".getBytes("UTF-8"));
        String raw = "wakeup-noads crash log\r\npackage: io.github.wakeupnoads\r\nthread: main\r\n"
            + "java.lang.RuntimeException: Alice student=" + secret + " Authorization: Bearer T0PSECRET\r\n"
            + "\tat com.example.Service.call(Service.java:17)\r\n"
            + "{" + "\"name\":\"Alice\",\"Authorization\":\"Bearer T0PSECRET\"}" + "\r\n"
            + "url=https%3A%2F%2Fprivate.invalid%2Fuser%2Falice%3Ftoken%3Dabc\r\n"
            + "Set-Cookie: sid=sensitive-session\r\nTOKEN=top-secret-token SESSION=session-private JWT=jwt-private API_KEY=key-private\r\n"
            + "Account=alice-account ID=987654321 Phone=13800138000 email=alice@example.invalid\r\n"
            + "form:name=Alice&student=827361&password=pass-private\r\nencoded=" + base64 + "\r\n"
            + "<html><body>student 827361</body></html>\n"
            + "file: /storage/emulated/0/Download/alice.txt\n"
            + "free text 含中文和🙂表情\n";
        String expected = CrashLog.sanitizeText(raw);
        ByteArrayOutputStream streamed = new ByteArrayOutputStream();
        CrashLog.writeSanitized(new FragmentedInputStream(raw.getBytes("UTF-8"), 3), streamed);
        String actual = new String(streamed.toByteArray(), "UTF-8");
        check(actual.equals(expected), "string and split-chunk UTF-8 stream entry points share one result");
        check(actual.equals(CrashLog.sanitizeText(actual)), "sanitized reports are idempotent");
        check(actual.contains("java.lang.RuntimeException: [redacted]") && actual.contains("Service.call(Service.java:17)"), "exception type and safe stack frame survive legacy parsing");
        for (String value : new String[] { "Alice", secret, "T0PSECRET", "private.invalid", "sensitive-session", base64,
            "Download", "Authorization", "<html>", "alice-account", "987654321", "13800138000", "alice@example.invalid",
            "top-secret-token", "session-private", "jwt-private", "key-private", "pass-private", "中文", "🙂" }) {
            check(!actual.contains(value), "streaming sanitizer removes source and encoded value: " + value);
        }
        String fakeMarker = "[redacted] student=827361 password=secret";
        check(CrashLog.sanitizeText(fakeMarker).equals("[redacted]"), "a forged redaction label cannot carry adjacent source text through");

        StringBuilder longLine = new StringBuilder("prefix-secret-");
        while (longLine.length() <= 16 * 1024 + 7) longLine.append('x');
        longLine.append("-suffix-secret\njava.lang.IllegalStateException: kept-frame\n");
        String longOutput = CrashLog.sanitizeText(longLine.toString());
        check(longOutput.startsWith("[redacted]\n"), "an overlong line is replaced from its start rather than leaking a prefix");
        check(!longOutput.contains("prefix-secret") && !longOutput.contains("suffix-secret"), "overlong-line source is absent");
        check(longOutput.contains("java.lang.IllegalStateException: [redacted]"), "streaming resumes after an overlong line");

        byte[] invalidUtf8 = new byte[] { 'u', 'n', 'k', 'n', 'o', 'w', 'n', ':', (byte) 0xc3, 0x28, '\n' };
        ByteArrayOutputStream invalidOutput = new ByteArrayOutputStream();
        CrashLog.writeSanitized(new FragmentedInputStream(invalidUtf8, 1), invalidOutput);
        check(new String(invalidOutput.toByteArray(), "UTF-8").equals("[redacted]\n"), "invalid UTF-8 is replacement-decoded then sanitized");
    }

    private static void testLogStoreFiltersAndSanitizesEveryReadPath() throws Exception {
        File root = cacheTemp("calendar-tab-store-");
        try {
            File appRoot = new File(root, "current");
            File legacyRoot = new File(root, "Download/wakeup-noads");
            check(appRoot.mkdirs() && legacyRoot.mkdirs(), "fixture app and legacy roots are created inside tools cache");
            FixtureSource app = new FixtureSource("app", "injected-private-label", appRoot);
            FixtureSource legacy = new FixtureSource("legacy-download", "untrusted legacy label", legacyRoot);
            String duplicateName = "crash-20261012-010203-004-12.txt";
            app.add(duplicateName, 1000L, "package: io.github.wakeupnoads\njava.lang.RuntimeException: student=827361 password=s3cret\n");
            legacy.add(duplicateName, 1000L, "package: io.github.wakeupnoads\njava.lang.RuntimeException: student=827361 password=s3cret\n");
            app.add("exit-20261012-010204-004-12.txt", 2000L, "wakeup-noads exit log\n");
            app.add("not-a-log.txt", 3000L, "must-not-list\n");
            app.addOutside("crash-20261012-010205-004-12.txt", 4000L, "outside-root\n", root);
            LogStore store = new LogStore(Arrays.<LogStore.Source>asList(app, legacy));
            LogStore.Result listed = store.list();
            check(listed.entries.size() == 3, "production list filtering excludes non-log names and canonical paths outside the source root");
            check(listed.entries.get(0).fileName.startsWith("exit-") && listed.entries.get(1).sourceKey.equals("app")
                && listed.entries.get(2).sourceKey.equals("legacy-download"), "list is reverse-time and stable by source key for same-named entries");
            check(!listed.entries.get(1).key.equals(listed.entries.get(2).key), "same-named files retain distinct source keys");
            String smallExpected = "package: io.github.wakeupnoads\njava.lang.RuntimeException: [redacted]\n";
            LogStore.Preview currentPreview = store.preview(listed.entries.get(1));
            LogStore.CopyText currentCopy = store.copyText(listed.entries.get(1));
            check(smallExpected.equals(currentPreview.text) && smallExpected.equals(currentCopy.text),
                "history preview and copy match a hand-written complete small-log expectation");
            File smallSnapshot = store.snapshot(listed.entries.get(1), root);
            try { check(Arrays.equals(smallExpected.getBytes("UTF-8"), Files.readAllBytes(smallSnapshot.toPath())),
                "small full snapshot matches the independent sanitized expectation"); }
            finally { LogPage.deleteSnapshotForTest(smallSnapshot); }
            LogStore.Preview legacyPreview = store.preview(listed.entries.get(2));
            check(legacyPreview.text.contains("java.lang.RuntimeException: [redacted]") && !legacyPreview.text.contains("827361"), "historical Download content uses the same production sanitizer as current logs");
            check(LogStore.validMediaMetadata(LogStore.PACKAGE_NAME, "Download/wakeup-noads/", duplicateName, "content"), "MediaStore metadata accepts the current package and bounded path");
            check(!LogStore.validMediaMetadata("other.package", "Download/wakeup-noads/", duplicateName, "content"), "MediaStore metadata rejects other owners");
            check(!LogStore.validMediaMetadata(LogStore.PACKAGE_NAME, "Download/other/", duplicateName, "content"), "MediaStore metadata rejects paths outside Download/wakeup-noads");
            check(LogStore.validLegacyMetadata(LogStore.PACKAGE_NAME, "Download/wakeup-noads", duplicateName), "legacy metadata accepts the historical package path");
            check(!LogStore.validLegacyMetadata(LogStore.PACKAGE_NAME, "Download/wakeup-noads/child", duplicateName), "legacy metadata rejects nested paths");

            FixtureSource empty = new FixtureSource("app", "ignored", new File(root, "empty"));
            LogStore.Result emptyResult = new LogStore(Collections.<LogStore.Source>singletonList(empty)).list();
            check(emptyResult.isEmpty() && "暂无日志".equals(emptyResult.stateText()), "a readable empty source is distinct from an error");
            FixtureSource unavailable = new FixtureSource("legacy-download", "untrusted", legacyRoot);
            unavailable.unavailableMessage = "/storage/alice permission token=private";
            LogStore.Result unavailableResult = new LogStore(Collections.<LogStore.Source>singletonList(unavailable)).list();
            check(unavailableResult.hasErrors() && "日志来源不可读取".equals(unavailableResult.stateText()), "unavailable and permission-failure states are fixed and do not expose adapter text");
            check(!unavailableResult.sourceErrors.get(0).contains("/storage") && !unavailableResult.sourceErrors.get(0).contains("private"), "source classification hides raw location details");
            FixtureSource failing = new FixtureSource("legacy-download", "untrusted", legacyRoot);
            failing.scanFailure = new IOException("/storage/user/alice?token=secret");
            LogStore.Result failed = new LogStore(Collections.<LogStore.Source>singletonList(failing)).list();
            check(failed.hasErrors() && !failed.sourceErrors.get(0).contains("/storage") && !failed.sourceErrors.get(0).contains("token=secret"), "source errors use a fixed category and never expose exception messages");
            check("读取失败（java.io.IOException）".equals(LogStore.shortError(failing.scanFailure)), "shortError returns a fixed category and validated exception type");

            StringBuilder longSafe = new StringBuilder("wakeup-noads crash log\nabi: Alice Example\nversion: Student827361 (42)\npackage: io.github.wakeupnoads\n");
            for (int index = 0; index < 9000; index++) longSafe.append("\tat com.example.Diagnostic.run(Diagnostic.java:12)\n");
            longSafe.append("student=827361 password=snapshot-secret\n");
            FixtureSource large = new FixtureSource("app", "应用目录", appRoot);
            LogStore.Entry largeEntry = large.add("crash-20261012-010206-004-12.txt", 5000L, longSafe.toString());
            byte[] sourceBefore = Files.readAllBytes(((File) largeEntry.handle).toPath());
            LogStore largeStore = new LogStore(Collections.<LogStore.Source>singletonList(large));
            LogStore.Preview preview = largeStore.preview(largeEntry);
            check(preview.truncated && preview.text.getBytes("UTF-8").length <= LogStore.PREVIEW_LIMIT + "\n[truncated]\n".getBytes("UTF-8").length,
                "preview truncates only after sanitized UTF-8 bytes reach 256 KiB");
            LogStore.CopyText copied = largeStore.copyText(largeEntry);
            check(copied.truncated && copied.text.getBytes("UTF-8").length <= LogStore.COPY_LIMIT, "clipboard text includes a marker within its 64 KiB total budget");
            StringBuilder expectedBuilder = new StringBuilder("wakeup-noads crash log\nabi: [redacted]\nversion: [redacted]\npackage: io.github.wakeupnoads\n");
            for (int index = 0; index < 9000; index++) expectedBuilder.append("\tat com.example.Diagnostic.run(Diagnostic.java:12)\n");
            expectedBuilder.append("[redacted]\n");
            String expected = expectedBuilder.toString();
            byte[] expectedBytes = expected.getBytes("UTF-8");
            String expectedPreview = new String(expectedBytes, 0, LogStore.PREVIEW_LIMIT, "UTF-8") + "\n[truncated]\n";
            int markerBytes = "\n[truncated]\n".getBytes("UTF-8").length;
            String expectedCopy = new String(expectedBytes, 0, LogStore.COPY_LIMIT - markerBytes, "UTF-8") + "\n[truncated]\n";
            check(expectedPreview.equals(preview.text) && expectedCopy.equals(copied.text),
                "large historical preview and copy exactly match independently constructed UTF-8 prefixes and marker budgets");
            RecordingOutput recordedSnapshot = new RecordingOutput();
            LogStore.writeSanitizedSnapshot(new ByteArrayInputStream(longSafe.toString().getBytes("UTF-8")), recordedSnapshot);
            check(recordedSnapshot.allWritesSafe("snapshot-secret", "827361", "Alice Example", "Student827361"), "every production snapshot transform write and cumulative content are already sanitized");
            check(Arrays.equals(expected.getBytes("UTF-8"), recordedSnapshot.toByteArray()), "snapshot stream output is the complete sanitized UTF-8 result");
            File largeAutomatic = CrashLog.writeAutomaticLog(new File(root, "external-large"),
                "exit-20261012-010206-004-12.txt", longSafe.toString());
            check(Arrays.equals(expectedBytes, Files.readAllBytes(largeAutomatic.toPath())),
                "large automatic sink output matches an independently constructed complete UTF-8 expectation");
            File snapshot = largeStore.snapshot(largeEntry, root);
            try {
                check(Arrays.equals(expected.getBytes("UTF-8"), Files.readAllBytes(snapshot.toPath())), "full snapshot bypasses preview and clipboard limits but stays sanitized");
                check(!new String(Files.readAllBytes(snapshot.toPath()), "UTF-8").contains("snapshot-secret"), "snapshot never persists source text");
            } finally { LogPage.deleteSnapshotForTest(snapshot); }
            check(Arrays.equals(sourceBefore, Files.readAllBytes(((File) largeEntry.handle).toPath())), "historical/source bytes remain unchanged after view, copy, and snapshot");

            LogStore.Entry emptyFile = large.add("crash-20261012-010206-005-12.txt", 6000L, "");
            Object owner = new Object();
            ManualHost previewHost = new ManualHost();
            LogPage.Controller previewController = new LogPage.Controller(owner, largeStore, previewHost);
            previewController.present(); previewHost.runAllIo();
            previewController.select(emptyFile); previewHost.runAllIo();
            check(lastState(previewHost.states).preview.isEmpty() && "日志文件为空".equals(lastState(previewHost.states).previewNotice),
                "an empty file has a distinct preview notice");
            previewController.select(largeEntry); previewHost.runAllIo();
            previewController.exportSelected(root); previewHost.runAllIo();
            check(LogPage.PREVIEW_TRUNCATED.equals(lastState(previewHost.states).previewNotice)
                && "请选择本地保存位置".equals(lastState(previewHost.states).message),
                "the file picker does not overwrite the truncation warning");
            previewController.onActivityResult(owner, LogPage.EXPORT_REQUEST_CODE, 0, null);
            check(LogPage.PREVIEW_TRUNCATED.equals(lastState(previewHost.states).previewNotice)
                && expectedPreview.equals(lastState(previewHost.states).preview) && !lastState(previewHost.states).exportPending,
                "cancelling export keeps the truncated preview and restores actions");
            previewController.close();

            LogStore.Entry missing = largeEntry;
            check(((File) missing.handle).delete(), "fixture entry is removed to model a disappeared source");
            boolean missingFailed = false;
            try { largeStore.preview(missing); } catch (IOException expectedFailure) { missingFailed = true; }
            check(missingFailed, "a disappeared file reports read failure rather than an empty preview");

            final LogStore.Source ioFail = new LogStore.Source() {
                @Override public String key() { return "app"; }
                @Override public String label() { return "app"; }
                @Override public LogStore.Scan scan() { return LogStore.Scan.readable(Collections.<LogStore.Entry>emptyList()); }
                @Override public InputStream open(LogStore.Entry entry) { return new InputStream() {
                    private int index;
                    private final byte[] prefix = "wakeup-noads crash log\npassword=must-not-leak\n".getBytes(Charset.forName("UTF-8"));
                    @Override public int read() throws IOException { if (index >= prefix.length) throw new IOException("secret-source-error"); return prefix[index++]; }
                }; }
            };
            File failedTargetRoot = new File(root, LogStore.EXPORT_FOLDER);
            boolean snapshotFailure = false;
            try { new LogStore(Collections.singletonList(ioFail)).snapshot(
                new LogStore.Entry("app:broken", "app", "应用目录", duplicateName, 1, ioFail,
                    new File(appRoot, duplicateName), appRoot, LogStore.PACKAGE_NAME, CrashLog.LOG_DIRECTORY, null), root); }
            catch (IOException expectedFailure) { snapshotFailure = true; }
            check(snapshotFailure, "stream transformation failure aborts snapshot creation");
            File[] remaining = failedTargetRoot.listFiles();
            check(remaining == null || remaining.length == 0, "failed snapshot is removed instead of falling back to source bytes");
            check(large.closedInputs >= 3, "preview, copy, and snapshot close their source streams on success");
        } finally { deleteTree(root); }
    }

    private static void testLegacyDownloadHeaderOwnership() throws Exception {
        File root = cacheTemp("calendar-tab-r2-legacy-");
        try {
            File directory = new File(root, "Download/wakeup-noads");
            check(directory.mkdirs(), "legacy Download root fixture is created in tools cache");
            LogStore.LegacyDownloadSource source = new LogStore.LegacyDownloadSource(directory);
            String[] names = new String[] {
                "crash-20261012-010301-001-12.txt", "exit-20261012-010302-002-12.txt",
                "crash-20261012-010303-003-12.txt", "crash-20261012-010304-004-12.txt",
                "crash-20261012-010305-005-12.txt", "crash-20261012-010306-006-12.txt",
                "crash-20261012-010307-007-12.txt", "crash-20261012-010308-008-12.txt",
                "crash-20261012-010309-009-12.txt", "crash-20261012-010310-010-12.txt",
                "crash-20261012-010311-011-12.txt", "crash-20261012-010312-012-12.txt",
                "crash-20261012-010313-013-12.txt"
            };
            String[] contents = new String[] {
                "package: io.github.wakeupnoads\nthread: main\n\nbody\n",
                "wakeup-noads exit log\r\npackage:\t io.github.wakeupnoads \t\r\nthread: main\r\n\r\nbody\r\n",
                "package: ioXgithubXwakeupnoads\n\nbody\n",
                "package: other.package\n\nbody\n",
                "package: prefix.io.github.wakeupnoads\n\nbody\n",
                "package: io.github.wakeupnoads.suffix\n\nbody\n",
                "package: io.github.wakeupnoads\npackage: other.package\n\nbody\n",
                "title\n\npackage: io.github.wakeupnoads\n",
                "title\nthread: main\n\nbody with package: io.github.wakeupnoads\n",
                "title\n",
                "package: io.github.wakeupnoads\u0001\n\nbody\n",
                "title\npackage: io.github.wakeupnoads",
                "package: io.github.wakeupnoads\npackage: io.github.wakeupnoads\n\nbody\n"
            };
            File truncated = new File(directory, names[11]);
            StringBuilder incomplete = new StringBuilder(contents[11]);
            while (incomplete.length() <= 16 * 1024 + 16) incomplete.append('x');
            for (int index = 0; index < names.length - 1; index++) writeUtf8(new File(directory, names[index]), contents[index]);
            writeUtf8(truncated, incomplete.toString());
            writeUtf8(new File(directory, names[12]), contents[12]);
            byte[] before = Files.readAllBytes(new File(directory, names[0]).toPath());

            LogStore.Scan scan = source.scan();
            check(scan.accessible && scan.entries.size() == 2, "real legacy scan accepts only complete, exact package rows");
            check(scan.entries.get(0).fileName.equals(names[0]) || scan.entries.get(0).fileName.equals(names[1]),
                "accepted entries come from the two exact owner headers");
            for (LogStore.Entry entry : scan.entries) {
                InputStream input = source.open(entry);
                input.close();
                boolean closed = false;
                try { input.read(); } catch (IOException expected) { closed = true; }
                check(closed, "real legacy open stream closes after use");
            }
            check(Arrays.equals(before, Files.readAllBytes(new File(directory, names[0]).toPath())),
                "legacy listing and reading do not rewrite source bytes");

            LogStore.Entry listed = scan.entries.get(0);
            File listedFile = (File) listed.handle;
            writeUtf8(listedFile, "package: ioXgithubXwakeupnoads\n\nchanged\n");
            boolean revalidated = false;
            try { source.open(listed); } catch (IOException expected) { revalidated = true; }
            check(revalidated, "legacy open rechecks package ownership after a listed file changes");
        } finally { deleteTree(root); }
    }

    private static void testLogPageControllerCopiesAndExportsSanitizedSnapshot() throws Exception {
        File root = cacheTemp("calendar-tab-page-");
        try {
            File directory = new File(root, "logs");
            check(directory.mkdirs(), "LogPage test source directory is created");
            FixtureSource source = new FixtureSource("app", "应用目录", directory);
            LogStore.Entry small = source.add("crash-20261012-010207-004-12.txt", 1000L,
                "wakeup-noads crash log\npackage: io.github.wakeupnoads\njava.lang.RuntimeException: student=827361 password=small-secret\n");
            StringBuilder bigText = new StringBuilder("wakeup-noads crash log\npackage: io.github.wakeupnoads\nabi: Alice Example\nversion: Student827361 (42)\nwebview: com.Student827361.webview 1.2\n");
            for (int index = 0; index < 1800; index++) bigText.append("\tat com.example.Export.run(Export.java:12)\n");
            bigText.append("Authorization: Bearer export-secret\n");
            LogStore.Entry big = source.add("exit-20261012-010208-004-12.txt", 2000L, bigText.toString());
            StringBuilder expectedBigBuilder = new StringBuilder("wakeup-noads crash log\npackage: io.github.wakeupnoads\nabi: [redacted]\nversion: [redacted]\nwebview: [redacted]\n");
            for (int index = 0; index < 1800; index++) expectedBigBuilder.append("\tat com.example.Export.run(Export.java:12)\n");
            expectedBigBuilder.append("[redacted]\n");
            String expectedBig = expectedBigBuilder.toString();
            LogStore store = new LogStore(Collections.<LogStore.Source>singletonList(source));
            Object owner = new Object();
            ManualHost host = new ManualHost();
            LogPage.Controller controller = new LogPage.Controller(owner, store, host);
            controller.present(); host.runAllIo();
            check(host.opened && host.states.get(host.states.size() - 1).result.entries.size() == 2, "controller loads a list through LogStore on its I/O executor");
            controller.select(small); host.runAllIo();
            String smallExpected = "wakeup-noads crash log\npackage: io.github.wakeupnoads\njava.lang.RuntimeException: [redacted]\n";
            check(smallExpected.equals(host.states.get(host.states.size() - 1).preview), "detail state matches the independent small-log sanitized expectation");
            controller.copySelected(); host.runAllIo();
            check(smallExpected.equals(host.copied), "small clipboard output matches the independent sanitized expectation");
            check(host.toasts.contains("已复制"), "copy success is reported only after clipboard write succeeds");

            host.failCopy = true;
            controller.copySelected(); host.runAllIo();
            check(!host.toasts.contains("复制失败：small-secret") && host.toasts.contains("复制失败"), "copy failure does not expose exception text or claim success");
            host.failCopy = false;
            controller.select(big); host.runAllIo();
            byte[] expectedBigBytes = expectedBig.getBytes("UTF-8");
            check(expectedBig.equals(host.states.get(host.states.size() - 1).preview),
                "large controller preview exactly matches the independently constructed complete output under the preview limit");
            controller.copySelected(); host.runAllIo();
            int copyMarkerBytes = "\n[truncated]\n".getBytes("UTF-8").length;
            String expectedBigCopy = new String(expectedBigBytes, 0, LogStore.COPY_LIMIT - copyMarkerBytes, "UTF-8") + "\n[truncated]\n";
            check(expectedBigCopy.equals(host.copied) && host.copied.getBytes("UTF-8").length == LogStore.COPY_LIMIT,
                "large controller copy matches independent sanitized bytes within the exact 64 KiB marker budget");

            controller.exportSelected(root);
            controller.exportSelected(root);
            check(host.io.size() == 1, "repeat export taps while preparing do not create a second snapshot request");
            host.runAllIo();
            check(host.launchCount == 1 && host.requestCode == LogPage.EXPORT_REQUEST_CODE, "complete snapshot launches one local document request with the fixed request code");
            check(host.title.equals("wakeup-noads-" + big.fileName), "export title is based on the frozen selected filename");
            controller.select(small); host.runAllIo();
            check(!controller.onActivityResult(new Object(), LogPage.EXPORT_REQUEST_CODE, LogPage.RESULT_OK, new FakeUri("content")), "a different host cannot consume another fragment's pending export");
            check(host.target == null && host.cacheFiles(root).length == 1, "rejected host leaves the frozen pending snapshot untouched");
            check(!controller.onActivityResult(owner, LogPage.EXPORT_REQUEST_CODE + 1, LogPage.RESULT_OK, new FakeUri("content")), "unrelated request codes are ignored");
            check(controller.onActivityResult(owner, LogPage.EXPORT_REQUEST_CODE, LogPage.RESULT_OK, new FakeUri("content")), "matching request accepts only its own content URI");
            host.runAllIo();
            check(Arrays.equals(expectedBigBytes, host.target.toByteArray()), "target output is the full sanitized snapshot even after selection changes");
            check(host.target.allWritesSafe("export-secret", "Authorization", "Alice Example", "Student827361", "com.Student827361.webview"), "every target stream write and cumulative output contains sanitized text only");
            check(host.target.closed && !host.toasts.contains("导出成功"), "stale A export closes successfully without a success toast after selection changes");
            check(host.deletedTargets == 0, "successful target is not deleted");
            controller.close();
            check(host.dismissed, "closing the controller dismisses its page host");
        } finally { deleteTree(root); }
    }

    private static void testLogPageFailuresAndBridgeAbi() throws Exception {
        java.lang.reflect.Method bind = LogPage.class.getMethod("bind", Object.class, Object.class);
        java.lang.reflect.Method show = LogPage.class.getMethod("show", Object.class);
        java.lang.reflect.Method result = LogPage.class.getMethod("onActivityResult", Object.class, int.class, int.class, Object.class);
        java.lang.reflect.Method close = LogPage.class.getMethod("close", Object.class);
        check(bind.getReturnType() == void.class && show.getReturnType() == void.class && close.getReturnType() == void.class
            && result.getReturnType() == void.class, "four public bridges retain the Smali ABI parameter and return signatures");
        check(bind.getParameterTypes().length == 2 && result.getParameterTypes().length == 4, "bridge arity is fixed");
        check(LogPage.class.getMethod("isLogActivity", Object.class).getReturnType() == boolean.class
            && LogPage.class.getMethod("prepareActivity", Object.class).getReturnType() == void.class
            && LogPage.class.getMethod("attachActivity", Object.class).getReturnType() == void.class
            && LogPage.class.getMethod("onBackPressed", Object.class).getReturnType() == boolean.class
            && LogPage.class.getMethod("onDestroy", Object.class).getReturnType() == void.class
            && LogPage.class.getMethod("applyPageInsets", Object.class, Object.class, Object.class).getReturnType() == void.class,
            "all six Activity-owned bridges keep their exact public Object-only signatures");
        boolean sanitizedNoticeRemoved;
        try { LogPage.class.getDeclaredField("SANITIZED_NOTICE"); sanitizedNoticeRemoved = false; }
        catch (NoSuchFieldException expected) { sanitizedNoticeRemoved = true; }
        check(sanitizedNoticeRemoved && "预览已截断，导出可保存完整日志".equals(LogPage.PREVIEW_TRUNCATED),
            "the page carries no sanitization banner and states preview truncation in plain words");

        File root = cacheTemp("calendar-tab-page-fail-");
        try {
            File directory = new File(root, "logs"); check(directory.mkdirs(), "failure fixture source directory is created");
            FixtureSource source = new FixtureSource("app", "应用目录", directory);
            LogStore.Entry entry = source.add("crash-20261012-010209-004-12.txt", 1000L,
                "wakeup-noads crash log\njava.lang.RuntimeException: secret-source\n");
            LogStore store = new LogStore(Collections.<LogStore.Source>singletonList(source));
            Object owner = new Object();
            ManualHost cancelledHost = new ManualHost();
            LogPage.Controller cancelled = new LogPage.Controller(owner, store, cancelledHost);
            cancelled.present(); cancelledHost.runAllIo(); cancelled.select(entry); cancelledHost.runAllIo();
            cancelled.exportSelected(root); cancelledHost.runAllIo();
            check(cancelledHost.launchCount == 1 && cancelledHost.cacheFiles(root).length == 1, "pending SAF choice retains exactly one sanitized module snapshot");
            check(cancelled.onActivityResult(owner, LogPage.EXPORT_REQUEST_CODE, 0, null), "matching cancelled SAF result is consumed");
            check(cancelledHost.cacheFiles(root).length == 0 && !cancelledHost.toasts.contains("导出成功"), "cancel deletes the sanitized snapshot without success");
            check("已取消导出".equals(cancelledHost.states.get(cancelledHost.states.size() - 1).message), "cancel returns to the page with a fixed cancellation state");

            ManualHost invalidHost = new ManualHost();
            LogPage.Controller invalid = new LogPage.Controller(owner, store, invalidHost);
            invalid.present(); invalidHost.runAllIo(); invalid.select(entry); invalidHost.runAllIo(); invalid.exportSelected(root); invalidHost.runAllIo();
            check(invalid.onActivityResult(owner, LogPage.EXPORT_REQUEST_CODE, LogPage.RESULT_OK, new FakeUri("file")), "non-content result is consumed and rejected");
            check(invalidHost.target == null && invalidHost.toasts.contains("未获得可写入的文件位置，未导出日志"), "invalid URI produces no write and a fixed safe error");

            ManualHost nullUriHost = new ManualHost();
            LogPage.Controller nullUri = new LogPage.Controller(owner, store, nullUriHost);
            readyController(nullUri, nullUriHost, entry); nullUri.exportSelected(root); nullUriHost.runNextIo();
            check(nullUri.onActivityResult(owner, LogPage.EXPORT_REQUEST_CODE, LogPage.RESULT_OK, null)
                && nullUriHost.openedTargets == 0 && nullUriHost.toasts.contains("未获得可写入的文件位置，未导出日志"),
                "RESULT_OK with a null URI is a fixed failure and never opens a target");
            nullUri.close();

            ManualHost noPickerHost = new ManualHost(); noPickerHost.failLaunch = true;
            LogPage.Controller noPicker = new LogPage.Controller(owner, store, noPickerHost);
            noPicker.present(); noPickerHost.runAllIo(); noPicker.select(entry); noPickerHost.runAllIo(); noPicker.exportSelected(root); noPickerHost.runAllIo();
            check(noPickerHost.cacheFiles(root).length == 0 && !noPickerHost.toasts.contains("导出成功"), "missing picker removes the snapshot and never reports success");
            check(noPickerHost.states.get(noPickerHost.states.size() - 1).message.equals("系统文件选择器不可用"), "picker error is a fixed message without URI or exception text");

            ManualHost closedPendingHost = new ManualHost();
            LogPage.Controller closedPending = new LogPage.Controller(owner, store, closedPendingHost);
            closedPending.present(); closedPendingHost.runAllIo(); closedPending.select(entry); closedPendingHost.runAllIo();
            closedPending.exportSelected(root); closedPendingHost.runAllIo();
            check(closedPendingHost.cacheFiles(root).length == 1, "pending request owns one sanitized snapshot until closure");
            closedPending.close();
            closedPendingHost.runAllCancellation();
            check(closedPendingHost.cacheFiles(root).length == 0, "closing while the SAF chooser is pending removes the module snapshot");

            ManualHost writeFailureHost = new ManualHost(); writeFailureHost.failTargetWrite = true;
            LogPage.Controller writeFailure = new LogPage.Controller(owner, store, writeFailureHost);
            writeFailure.present(); writeFailureHost.runAllIo(); writeFailure.select(entry); writeFailureHost.runAllIo(); writeFailure.exportSelected(root); writeFailureHost.runAllIo();
            writeFailure.onActivityResult(owner, LogPage.EXPORT_REQUEST_CODE, LogPage.RESULT_OK, new FakeUri("content")); writeFailureHost.runAllIo();
            check(writeFailureHost.deletedTargets == 1 && !writeFailureHost.toasts.contains("导出成功"), "failed target write attempts cleanup and does not report success");
            check(writeFailureHost.target.allWritesSafe("secret-source"), "even partial target writes contain no original source bytes");
            check(!last(writeFailureHost.toasts).contains("path") && !last(writeFailureHost.toasts).contains("uri"), "target failure text is fixed and carries no destination metadata");

            ManualHost closeFailureHost = new ManualHost(); closeFailureHost.failTargetClose = true;
            LogPage.Controller closeFailure = new LogPage.Controller(owner, store, closeFailureHost);
            closeFailure.present(); closeFailureHost.runAllIo(); closeFailure.select(entry); closeFailureHost.runAllIo(); closeFailure.exportSelected(root); closeFailureHost.runAllIo();
            closeFailure.onActivityResult(owner, LogPage.EXPORT_REQUEST_CODE, LogPage.RESULT_OK, new FakeUri("content")); closeFailureHost.runAllIo();
            check(closeFailureHost.deletedTargets == 1 && !closeFailureHost.toasts.contains("导出成功"), "target close failure is treated as export failure and cleaned");

            ManualHost targetOpenHost = new ManualHost(); targetOpenHost.failTargetOpen = true;
            LogPage.Controller targetOpen = new LogPage.Controller(owner, store, targetOpenHost);
            readyController(targetOpen, targetOpenHost, entry); targetOpen.exportSelected(root); targetOpenHost.runNextIo();
            targetOpen.onActivityResult(owner, LogPage.EXPORT_REQUEST_CODE, LogPage.RESULT_OK, new FakeUri("content")); targetOpenHost.runAllIo();
            check(targetOpenHost.deletedTargets == 1 && !targetOpenHost.toasts.contains("导出成功")
                && last(targetOpenHost.toasts).equals("导出失败，源日志未修改"),
                "target open exception triggers cleanup and a fixed non-residual failure result");

            ManualHost nullTargetHost = new ManualHost(); nullTargetHost.nullTarget = true;
            LogPage.Controller nullTarget = new LogPage.Controller(owner, store, nullTargetHost);
            readyController(nullTarget, nullTargetHost, entry); nullTarget.exportSelected(root); nullTargetHost.runNextIo();
            nullTarget.onActivityResult(owner, LogPage.EXPORT_REQUEST_CODE, LogPage.RESULT_OK, new FakeUri("content")); nullTargetHost.runAllIo();
            check(nullTargetHost.deletedTargets == 1 && !nullTargetHost.toasts.contains("导出成功"),
                "null target output is a failure and receives cleanup");

            ManualHost deleteFailureHost = new ManualHost(); deleteFailureHost.failTargetWrite = true; deleteFailureHost.deleteSucceeds = false;
            LogPage.Controller deleteFailure = new LogPage.Controller(owner, store, deleteFailureHost);
            readyController(deleteFailure, deleteFailureHost, entry); deleteFailure.exportSelected(root); deleteFailureHost.runNextIo();
            deleteFailure.onActivityResult(owner, LogPage.EXPORT_REQUEST_CODE, LogPage.RESULT_OK, new FakeUri("content")); deleteFailureHost.runAllIo();
            check(deleteFailureHost.deletedTargets == 1
                && last(deleteFailureHost.toasts).equals("导出失败，可能留下不完整文件，请检查所选位置"),
                "a false target delete result is classified separately as possible residual content");

            ManualHost lostHost = new ManualHost();
            LogPage.Controller lost = new LogPage.Controller(owner, store, lostHost);
            lost.onActivityResult(owner, LogPage.EXPORT_REQUEST_CODE, LogPage.RESULT_OK, new FakeUri("content"));
            check(lostHost.toasts.contains("导出已中断，请重新选择日志导出"), "result without its pending snapshot is reported as interrupted");

            ManualHost staleHost = new ManualHost();
            LogPage.Controller stale = new LogPage.Controller(owner, store, staleHost);
            stale.present(); staleHost.runAllIo(); stale.select(entry);
            int renders = staleHost.states.size(); stale.close(); staleHost.runAllIo();
            check(staleHost.states.size() == renders && staleHost.dismissed, "queued result after close is discarded and cannot redraw the old page");
        } finally { deleteTree(root); }
    }

    private static void testExportSessionCancellationAndStaleResults() throws Exception {
        File root = cacheTemp("calendar-tab-r2-session-");
        try {
            File directory = new File(root, "logs"); check(directory.mkdirs(), "session source root is created");
            FixtureSource source = new FixtureSource("app", "应用目录", directory);
            LogStore.Entry a = source.add("crash-20261012-010401-001-12.txt", 2000L,
                "wakeup-noads crash log\npackage: io.github.wakeupnoads\njava.lang.RuntimeException: a-secret\n");
            LogStore.Entry b = source.add("exit-20261012-010402-002-12.txt", 1000L,
                "wakeup-noads exit log\npackage: io.github.wakeupnoads\n");
            LogStore store = new LogStore(Collections.<LogStore.Source>singletonList(source));

            Object owner = new Object();
            ManualHost host = new ManualHost();
            LogPage.Controller controller = new LogPage.Controller(owner, store, host);
            readyController(controller, host, a);
            controller.exportSelected(root); host.runNextIo();
            check(host.launchCount == 1 && host.cacheFiles(root).length == 1, "preparation reaches one selector with one registered snapshot");
            check(controller.onActivityResult(owner, LogPage.EXPORT_REQUEST_CODE, LogPage.RESULT_OK, new FakeUri("content")), "the matching URI enters WRITING");
            check(host.io.size() == 1 && host.states.get(host.states.size() - 1).exportPending, "URI acceptance keeps the session busy while its write is queued");
            controller.exportSelected(root);
            int copies = host.copyCalls;
            controller.copySelected();
            check(controller.onActivityResult(owner, LogPage.EXPORT_REQUEST_CODE, LogPage.RESULT_OK, new FakeUri("content")), "a repeated result is consumed without a second write");
            check(host.io.size() == 1 && host.launchCount == 1 && host.copyCalls == copies,
                "reentry and duplicate results do not schedule another export or copy");
            host.runNextIo();
            check(host.target.closeCalls == 1 && host.toasts.contains("导出成功") && host.cacheFiles(root).length == 0,
                "the sole write closes once and releases the snapshot after completion");
            controller.close();

            ManualHost selectHost = new ManualHost(); Object selectOwner = new Object();
            LogPage.Controller selectController = new LogPage.Controller(selectOwner, store, selectHost);
            readyController(selectController, selectHost, a);
            selectController.exportSelected(root); selectHost.runNextIo();
            selectController.onActivityResult(selectOwner, LogPage.EXPORT_REQUEST_CODE, LogPage.RESULT_OK, new FakeUri("content"));
            selectController.select(b);
            selectHost.runNextIo(); selectHost.runAllIo();
            check(selectHost.target != null && !selectHost.toasts.contains("导出成功")
                && selectHost.states.get(selectHost.states.size() - 1).selected == b,
                "the frozen A write may finish after selecting B, while A cannot update B state or toast");
            selectController.close();

            ManualHost refreshHost = new ManualHost(); Object refreshOwner = new Object();
            LogPage.Controller refreshController = new LogPage.Controller(refreshOwner, store, refreshHost);
            readyController(refreshController, refreshHost, a);
            refreshController.exportSelected(root); refreshHost.runNextIo();
            refreshController.onActivityResult(refreshOwner, LogPage.EXPORT_REQUEST_CODE, LogPage.RESULT_OK, new FakeUri("content"));
            refreshController.refresh();
            refreshHost.runNextIo(); refreshHost.runAllIo();
            check(!refreshHost.toasts.contains("导出成功") && refreshHost.states.get(refreshHost.states.size() - 1).selected == null,
                "refresh invalidates the old result message without cancelling the frozen write");
            refreshController.close();

            ManualHost backHost = new ManualHost(); Object backOwner = new Object();
            LogPage.Controller backController = new LogPage.Controller(backOwner, store, backHost);
            readyController(backController, backHost, a);
            backController.exportSelected(root);
            backController.back();
            check(lastState(backHost.states).detail && last(backHost.toasts).equals("导出进行中，请稍候"),
                "back during preparation keeps the detail and its pending snapshot request");
            backHost.runNextIo();
            check(backHost.launchCount == 1, "back during preparation still allows a single picker launch");
            backController.onActivityResult(backOwner, LogPage.EXPORT_REQUEST_CODE, LogPage.RESULT_OK, new FakeUri("content"));
            backController.back(); backHost.runNextIo();
            check(backHost.toasts.contains("导出成功") && lastState(backHost.states).detail
                && countText(backHost.toasts, "导出进行中，请稍候") == 2,
                "back during writing preserves the result for the open detail");
            backController.back();
            check(!lastState(backHost.states).detail, "back returns to the list once export has completed");
            backController.close();

            ManualHost beforeOpenHost = new ManualHost(); Object reopenOwner = new Object();
            LogPage.Controller oldController = new LogPage.Controller(reopenOwner, store, beforeOpenHost);
            readyController(oldController, beforeOpenHost, a);
            oldController.exportSelected(root); beforeOpenHost.runNextIo();
            oldController.onActivityResult(reopenOwner, LogPage.EXPORT_REQUEST_CODE, LogPage.RESULT_OK, new FakeUri("content"));
            oldController.close();
            ManualHost reopenedHost = new ManualHost();
            LogPage.Controller reopened = new LogPage.Controller(reopenOwner, store, reopenedHost);
            readyController(reopened, reopenedHost, a);
            reopened.exportSelected(root);
            check(reopenedHost.launchCount == 0 && reopenedHost.io.isEmpty() && reopenedHost.toasts.contains("已有导出正在处理"),
                "same-fragment reopen remains busy until the cancelled queued worker confirms cleanup");
            beforeOpenHost.runAllIo();
            check(beforeOpenHost.openedTargets == 0 && beforeOpenHost.cacheFiles(root).length == 0,
                "close before the queued write prevents opening the target and releases the active snapshot");
            check(!lastState(reopenedHost.states).exportPending, "reopened host redraws when the prior cancelled session finalizes");
            int reopenedToastCount = reopenedHost.toasts.size();
            reopened.exportSelected(root);
            check(reopenedHost.io.size() == 1 && reopenedHost.toasts.size() == reopenedToastCount,
                "a new export can start after the shared session cleanup is confirmed");
            reopened.close(); reopenedHost.runAllIo();

            ManualHost preparingHost = new ManualHost(); Object preparingOwner = new Object();
            LogPage.Controller preparing = new LogPage.Controller(preparingOwner, store, preparingHost);
            readyController(preparing, preparingHost, a);
            preparingHost.queueMain = true;
            preparing.exportSelected(root); preparingHost.runNextIo();
            check(preparingHost.main.size() == 1 && preparingHost.launchCount == 0 && preparingHost.cacheFiles(root).length == 1,
                "completed preparation owns its unpresented snapshot until its main callback runs");
            preparing.close(); preparingHost.runAllCancellation(); preparingHost.runAllMain();
            check(preparingHost.launchCount == 0 && preparingHost.cacheFiles(root).length == 0,
                "close before presentation suppresses the selector and clears the completed snapshot");

            ManualHost completionQueuedHost = new ManualHost(); Object completionOwner = new Object();
            LogPage.Controller completionQueued = new LogPage.Controller(completionOwner, store, completionQueuedHost);
            readyController(completionQueued, completionQueuedHost, a);
            completionQueuedHost.queueMain = true;
            completionQueued.exportSelected(root); completionQueuedHost.runNextIo(); completionQueuedHost.runAllMain();
            completionQueued.onActivityResult(completionOwner, LogPage.EXPORT_REQUEST_CODE, LogPage.RESULT_OK, new FakeUri("content"));
            completionQueuedHost.runNextIo();
            check(completionQueuedHost.main.size() == 1 && completionQueuedHost.target.closed,
                "write completion is queued to main only after all streams close");
            completionQueued.close(); completionQueuedHost.runAllMain();
            check(!completionQueuedHost.toasts.contains("导出成功"), "close before queued completion rendering suppresses the old toast");

            ManualHost cleanupFailureHost = new ManualHost(); Object cleanupFailureOwner = new Object();
            LogPage.Controller cleanupFailure = new LogPage.Controller(cleanupFailureOwner, store, cleanupFailureHost);
            readyController(cleanupFailure, cleanupFailureHost, a);
            cleanupFailure.exportSelected(root); cleanupFailureHost.runNextIo();
            cleanupFailureHost.failSnapshotDelete = true;
            cleanupFailure.onActivityResult(cleanupFailureOwner, LogPage.EXPORT_REQUEST_CODE, 0, null);
            check(cleanupFailureHost.cacheFiles(root).length == 1 && lastState(cleanupFailureHost.states).exportPending
                && lastState(cleanupFailureHost.states).message.equals("临时日志文件清理失败，导出仍在处理中"),
                "failed snapshot cleanup keeps the session and snapshot registered as busy instead of releasing ownership");
            cleanupFailure.close();
            ManualHost cleanupRetryHost = new ManualHost();
            LogPage.Controller cleanupRetry = new LogPage.Controller(cleanupFailureOwner, store, cleanupRetryHost);
            readyController(cleanupRetry, cleanupRetryHost, a);
            cleanupRetry.exportSelected(root);
            check(cleanupRetryHost.io.isEmpty() && cleanupRetryHost.toasts.contains("已有导出正在处理"),
                "same-fragment reopen remains blocked while the retained cleanup is pending");
            cleanupRetryHost.runAllCancellation();
            check(cleanupRetryHost.cacheFiles(root).length == 0 && !lastState(cleanupRetryHost.states).exportPending,
                "the reopened controller retries cleanup and releases the session only after the snapshot is deleted");
            cleanupRetry.exportSelected(root); cleanupRetryHost.runNextIo();
            check(cleanupRetryHost.launchCount == 1, "a later export starts only after confirmed snapshot cleanup");
            cleanupRetry.onActivityResult(cleanupFailureOwner, LogPage.EXPORT_REQUEST_CODE, 0, null);
            cleanupRetry.close();

            ManualHost blockingHost = new ManualHost(); Object blockingOwner = new Object();
            LogPage.Controller blocking = new LogPage.Controller(blockingOwner, store, blockingHost);
            readyController(blocking, blockingHost, a);
            blocking.exportSelected(root); blockingHost.runNextIo();
            blocking.onActivityResult(blockingOwner, LogPage.EXPORT_REQUEST_CODE, LogPage.RESULT_OK, new FakeUri("content"));
            BlockingInput blockingInput = new BlockingInput(); blockingHost.snapshotInputOverride = blockingInput;
            Thread writer = new Thread(new Runnable() { @Override public void run() { blockingHost.runNextIo(); } });
            writer.start();
            check(blockingInput.entered.await(5, java.util.concurrent.TimeUnit.SECONDS), "write enters its controllable blocking snapshot read");
            blocking.close(); blockingHost.runAllCancellation(); writer.join(5000L);
            check(!writer.isAlive() && blockingInput.closeCalls == 1 && blockingHost.target.closeCalls == 1,
                "independent cancellation closes each active stream once and unblocks the writer");
            check(blockingHost.target.size() == 0 && blockingHost.deletedTargets == 1 && !blockingHost.toasts.contains("导出成功"),
                "cancelled writing stops before emitting bytes, attempts target cleanup, and never succeeds");
        } finally { deleteTree(root); }
    }

    private static void testReadCloseFailuresAreNotSuccess() throws Exception {
        File root = cacheTemp("calendar-tab-r2-close-");
        try {
            File directory = new File(root, "logs"); check(directory.mkdirs(), "close-failure source root is created");
            final String raw = "wakeup-noads crash log\npackage: io.github.wakeupnoads\njava.lang.RuntimeException: close-secret\n";
            final FixtureSource source = new FixtureSource("app", "应用目录", directory);
            final LogStore.Entry entry = source.add("crash-20261012-010501-001-12.txt", 10L, raw);
            final AtomicInteger closes = new AtomicInteger();
            File closeDirectory = new File(root, "close-logs"); check(closeDirectory.mkdirs(), "close-failure source has its own fixture directory");
            FixtureSource closeSource = new FixtureSource("app", "应用目录", closeDirectory) {
                @Override public InputStream open(LogStore.Entry ignored) {
                    return new FaultInput(raw.getBytes(Charset.forName("UTF-8")), false, true, closes);
                }
            };
            final LogStore.Entry closeEntry = closeSource.add("crash-20261012-010502-002-12.txt", 11L, raw);
            LogStore closeStore = new LogStore(Collections.<LogStore.Source>singletonList(closeSource));
            boolean previewFailed = false, copyFailed = false, snapshotFailed = false;
            try { closeStore.preview(closeEntry); } catch (IOException expected) { previewFailed = true; }
            try { closeStore.copyText(closeEntry); } catch (IOException expected) { copyFailed = true; }
            try { closeStore.snapshot(closeEntry, root); } catch (IOException expected) { snapshotFailed = true; }
            check(previewFailed && copyFailed && snapshotFailed && closes.get() == 3,
                "production preview/copy/snapshot fail on input close and attempt each close once");
            File exportRoot = new File(root, LogStore.EXPORT_FOLDER);
            File[] left = exportRoot.listFiles();
            check(left == null || left.length == 0, "input-close failure removes the incomplete snapshot");

            final AtomicInteger bothCloses = new AtomicInteger();
            LogStore.Source bothFails = new LogStore.Source() {
                @Override public String key() { return "app"; }
                @Override public String label() { return "app"; }
                @Override public LogStore.Scan scan() { return LogStore.Scan.readable(Collections.singletonList(closeEntry)); }
                @Override public InputStream open(LogStore.Entry ignored) { return new FaultInput(raw.getBytes(Charset.forName("UTF-8")), true, true, bothCloses); }
            };
            LogStore.Entry bothEntry = new LogStore.Entry(closeEntry.key, closeEntry.sourceKey, closeEntry.sourceLabel, closeEntry.fileName,
                closeEntry.modifiedMillis, bothFails, closeEntry.handle, closeEntry.boundaryRoot, closeEntry.ownerPackage, closeEntry.relativePath, closeEntry.uriScheme);
            IOException combined = null;
            try { new LogStore(Collections.<LogStore.Source>singletonList(bothFails)).preview(bothEntry); }
            catch (IOException expected) { combined = expected; }
            check(combined != null && "read-secret-failure".equals(combined.getMessage())
                && combined.getSuppressed().length == 1 && "close-secret-failure".equals(combined.getSuppressed()[0].getMessage())
                && bothCloses.get() == 1, "read remains primary, close is suppressed, and the stream is closed once");

            final AtomicInteger readOnlyCloses = new AtomicInteger();
            LogStore.Source readFails = new LogStore.Source() {
                @Override public String key() { return "app"; }
                @Override public String label() { return "app"; }
                @Override public LogStore.Scan scan() { return LogStore.Scan.readable(Collections.singletonList(closeEntry)); }
                @Override public InputStream open(LogStore.Entry ignored) { return new FaultInput(raw.getBytes(Charset.forName("UTF-8")), true, false, readOnlyCloses); }
            };
            LogStore.Entry readEntry = new LogStore.Entry(closeEntry.key, closeEntry.sourceKey, closeEntry.sourceLabel, closeEntry.fileName,
                closeEntry.modifiedMillis, readFails, closeEntry.handle, closeEntry.boundaryRoot, closeEntry.ownerPackage, closeEntry.relativePath, closeEntry.uriScheme);
            boolean readFailed = false;
            try { new LogStore(Collections.<LogStore.Source>singletonList(readFails)).copyText(readEntry); } catch (IOException expected) { readFailed = true; }
            check(readFailed && readOnlyCloses.get() == 1, "read failure with successful close remains a failure and closes once");

            LogStore outputCloseStore = new LogStore(Collections.<LogStore.Source>singletonList(source), new LogStore.OutputFactory() {
                @Override public OutputStream open(File file) throws Exception {
                    return new java.io.FilterOutputStream(new java.io.FileOutputStream(file)) {
                        int closeCount;
                        @Override public void close() throws IOException { closeCount++; super.close(); throw new IOException("output-close-secret"); }
                    };
                }
            });
            boolean outputCloseFailed = false;
            try { outputCloseStore.snapshot(entry, root); } catch (IOException expected) { outputCloseFailed = true; }
            left = exportRoot.listFiles();
            check(outputCloseFailed && (left == null || left.length == 0), "snapshot output close failure propagates and deletes partial output");

            ManualHost selectHost = new ManualHost(); Object owner = new Object();
            LogPage.Controller controller = new LogPage.Controller(owner, closeStore, selectHost);
            controller.present(); selectHost.runAllIo(); controller.select(closeEntry); selectHost.runAllIo();
            check(selectHost.copyCalls == 0 && lastState(selectHost.states).preview.isEmpty()
                && lastState(selectHost.states).previewNotice.equals("日志已消失或不可读取，请刷新重试"),
                "Controller.select turns input close failure into the fixed unreadable state (actual="
                    + lastState(selectHost.states).previewNotice + ", preview=" + lastState(selectHost.states).preview.length() + ")");
            controller.copySelected(); selectHost.runAllIo();
            check(selectHost.copyCalls == 0 && !selectHost.toasts.contains("已复制")
                && last(selectHost.toasts).equals("复制失败：日志不可读取"),
                "Controller.copySelected never calls host.copy or reports success when close fails");
            controller.close();

            ManualHost targetInputCloseHost = new ManualHost(); Object targetOwner = new Object();
            LogStore normalStore = new LogStore(Collections.<LogStore.Source>singletonList(source));
            LogPage.Controller targetInputClose = new LogPage.Controller(targetOwner, normalStore, targetInputCloseHost);
            readyController(targetInputClose, targetInputCloseHost, entry);
            targetInputClose.exportSelected(root); targetInputCloseHost.runNextIo();
            targetInputClose.onActivityResult(targetOwner, LogPage.EXPORT_REQUEST_CODE, LogPage.RESULT_OK, new FakeUri("content"));
            AtomicInteger targetInputCloseCount = new AtomicInteger();
            targetInputCloseHost.snapshotInputOverride = new FaultInput("wakeup-noads crash log\n".getBytes("UTF-8"), false, true, targetInputCloseCount);
            targetInputCloseHost.runAllIo();
            check(targetInputCloseCount.get() == 1 && targetInputCloseHost.target.closeCalls == 1
                && targetInputCloseHost.deletedTargets == 1 && !targetInputCloseHost.toasts.contains("导出成功"),
                "target snapshot-input close failure closes both resources once and cannot report export success");
            targetInputClose.close();
            check(Arrays.equals(raw.getBytes("UTF-8"), Files.readAllBytes(((File) entry.handle).toPath())),
                "all read/write/close failures leave the original source unchanged");
        } finally { deleteTree(root); }
    }

    private static void testMediaStoreProductionAdapterAndStates() throws Exception {
        File root = cacheTemp("calendar-tab-r2-media-");
        try {
            File external = new File(root, "external");
            File appLogs = CrashLog.logDirectory(external);
            check(appLogs.mkdirs(), "app log directory is created for source-dispatch tests");
            File legacy = new File(root, "Download/wakeup-noads");
            check(legacy.mkdirs(), "legacy Download directory is prepared for API 28 dispatch");
            FakeMediaPlatform platform = new FakeMediaPlatform();
            platform.cursor = new FakeMediaCursor(new String[] { "_id", "_display_name", "relative_path", "owner_package_name", "date_modified" },
                new Object[][] {
                    { 77L, "crash-20261012-010601-001-12.txt", "Download/wakeup-noads/", LogStore.PACKAGE_NAME, 1234L },
                    { 78L, "crash-20261012-010602-002-12.txt", "Download/wakeup-noads/", "other.package", 1235L },
                    { 79L, "not-a-log.txt", "Download/wakeup-noads/", LogStore.PACKAGE_NAME, 1236L },
                    { 80L, "exit-20261012-010603-003-12.txt", "Download/other/", LogStore.PACKAGE_NAME, 1237L },
                });

            LogStore api28 = LogStore.forContext(null, 28, external, legacy, platform);
            check("legacy-download".equals(api28.sourceAt(1).key()) && api28.sourceAt(1).scan().accessible
                && platform.collectionCalls == 0 && platform.queryCalls == 0,
                "production source dispatch uses LegacyDownloadSource on API 28 without touching Downloads");
            LogStore api29 = LogStore.forContext(new Object(), 29, external, legacy, platform);
            check(api29.sourceAt(1) instanceof LogStore.MediaStoreSource, "API 29 production dispatch constructs MediaStoreSource");
            LogStore.Result result = api29.list();
            check(result.entries.size() == 1 && result.entries.get(0).fileName.equals("crash-20261012-010601-001-12.txt"),
                "production scan rejects wrong-owner, wrong-name, and wrong-path rows");
            check(result.entries.get(0).modifiedMillis == 1_234_000L
                && "content://downloads/77".equals(result.entries.get(0).key.substring("media:".length())),
                "production scan maps appended content URI and seconds to milliseconds");
            check(platform.lastCollection == platform.collection && Arrays.equals(platform.projection,
                new String[] { "_id", "_display_name", "relative_path", "owner_package_name", "date_modified" })
                && "owner_package_name=? AND (relative_path=? OR relative_path=?)".equals(platform.selection)
                && Arrays.equals(platform.arguments, new String[] { LogStore.PACKAGE_NAME, "Download/wakeup-noads/", "Download/wakeup-noads" })
                && platform.sortOrder == null && platform.cursor.closeCalls == 1,
                "real scan constructs and passes the exact collection/projection/selection/arguments/sort contract and closes Cursor");
            LogStore.Preview mediaPreview = api29.preview(result.entries.get(0));
            check("wakeup-noads crash log\n".equals(mediaPreview.text) && platform.openCalls == 1,
                "MediaStore open uses the same injected platform boundary after production filtering");

            FakeMediaPlatform api36Platform = new FakeMediaPlatform();
            api36Platform.cursor = FakeMediaCursor.empty();
            LogStore api36 = LogStore.forContext(new Object(), 36, external, legacy, api36Platform);
            check(api36.sourceAt(1) instanceof LogStore.MediaStoreSource && api36.list().entries.isEmpty()
                && api36Platform.collectionCalls == 1 && api36Platform.queryCalls == 1,
                "API 36 dispatch accesses MediaStore and preserves the successful empty state");

            FakeMediaPlatform nullCursor = new FakeMediaPlatform();
            nullCursor.returnNullCursor = true;
            LogStore.MediaStoreSource nullSource = new LogStore.MediaStoreSource(new Object(), nullCursor);
            LogStore.Scan nullScan = nullSource.scan();
            check(!nullScan.accessible && nullCursor.queryCalls == 1, "null Cursor is an unavailable source, not a successful empty list");
            FixtureSource readableApp = new FixtureSource("app", "应用目录", appLogs);
            LogStore.Result nullCursorPartial = new LogStore(Arrays.<LogStore.Source>asList(readableApp, nullSource)).list();
            check(nullCursorPartial.readableSources == 1 && LogStore.LEGACY_UNREADABLE.equals(nullCursorPartial.stateText()),
                "null Cursor keeps a readable app source available while reporting the history source failure");

            FakeMediaPlatform permission = new FakeMediaPlatform(); permission.queryFailure = new IOException("permission secret");
            boolean permissionFailed = false;
            try { new LogStore.MediaStoreSource(new Object(), permission).scan(); } catch (IOException expected) { permissionFailed = true; }
            check(permissionFailed, "query permission failure propagates from the production scan path");

            FakeMediaPlatform missingColumn = new FakeMediaPlatform();
            missingColumn.cursor = new FakeMediaCursor(new String[] { "_id", "_display_name", "relative_path", "date_modified" }, new Object[0][]);
            boolean missingFailed = false;
            try { new LogStore.MediaStoreSource(new Object(), missingColumn).scan(); } catch (IOException expected) { missingFailed = true; }
            check(missingFailed && missingColumn.cursor.closeCalls == 1, "missing required column fails scan and closes Cursor once");

            FakeMediaPlatform iteration = new FakeMediaPlatform();
            iteration.cursor = FakeMediaCursor.empty(); iteration.cursor.failMove = true; iteration.cursor.failClose = true;
            Exception combined = null;
            try { new LogStore.MediaStoreSource(new Object(), iteration).scan(); } catch (Exception expected) { combined = expected; }
            check(combined != null && combined.getSuppressed().length == 1 && iteration.cursor.closeCalls == 1,
                "Cursor iteration remains primary while Cursor close failure is suppressed after one close attempt");

            FakeMediaPlatform closeOnly = new FakeMediaPlatform();
            closeOnly.cursor = FakeMediaCursor.empty(); closeOnly.cursor.failClose = true;
            boolean closeFailed = false;
            try { new LogStore.MediaStoreSource(new Object(), closeOnly).scan(); } catch (IOException expected) { closeFailed = true; }
            check(closeFailed && closeOnly.cursor.closeCalls == 1, "Cursor close failure cannot be swallowed as an empty successful scan");

            FixtureSource readable = new FixtureSource("app", "应用目录", appLogs);
            LogStore.Source nullScanSource = new LogStore.Source() {
                @Override public String key() { return "media-download"; }
                @Override public String label() { return "ignored"; }
                @Override public LogStore.Scan scan() { return null; }
                @Override public InputStream open(LogStore.Entry entry) { return null; }
            };
            LogStore.Result partial = new LogStore(Arrays.<LogStore.Source>asList(readable, nullScanSource)).list();
            check(partial.readableSources == 1 && LogStore.LEGACY_UNREADABLE.equals(partial.stateText()),
                "null Scan with one readable source produces a partial-failure state");
            FixtureSource emptyA = new FixtureSource("app", "应用目录", appLogs);
            FixtureSource emptyB = new FixtureSource("legacy-download", "历史 Download", legacy);
            LogStore.Result empty = new LogStore(Arrays.<LogStore.Source>asList(emptyA, emptyB)).list();
            check(empty.readableSources == 2 && !empty.hasErrors() && "暂无日志".equals(empty.stateText()),
                "all-readable empty sources remain distinguishable from partial and total failure");
            FixtureSource unavailable = new FixtureSource("app", "应用目录", appLogs); unavailable.unavailableMessage = "private permission";
            LogStore.Result allFailed = new LogStore(Arrays.<LogStore.Source>asList(unavailable, nullScanSource)).list();
            check(allFailed.readableSources == 0 && "日志来源不可读取".equals(allFailed.stateText()),
                "all-failed sources show an unavailable state");
            FixtureSource brokenApp = new FixtureSource("app", "应用目录", appLogs); brokenApp.unavailableMessage = "private permission";
            FixtureSource readableLegacy = new FixtureSource("legacy-download", "历史 Download", legacy);
            LogStore.Result appFailed = new LogStore(Arrays.<LogStore.Source>asList(brokenApp, readableLegacy)).list();
            check(appFailed.readableSources == 1 && LogStore.APP_UNREADABLE.equals(appFailed.stateText()),
                "a failed app source with a readable legacy source names the app log directory, not the legacy folder");
        } finally { deleteTree(root); }
    }

    private static void testMediaStoreMultipleSourcesHaveStableOrdering() {
        String[] columns = new String[] { "_id", "_display_name", "relative_path", "owner_package_name", "date_modified" };
        Object[][] rowsA = new Object[][] {
            { 301L, "crash-20261012-010801-001-12.txt", "Download/wakeup-noads/", LogStore.PACKAGE_NAME, 500L },
            { 302L, "exit-20261012-010802-002-12.txt", "Download/wakeup-noads/", LogStore.PACKAGE_NAME, 400L },
        };
        Object[][] rowsB = new Object[][] {
            { 401L, "crash-20261012-010803-003-12.txt", "Download/wakeup-noads/", LogStore.PACKAGE_NAME, 600L },
            { 402L, "exit-20261012-010804-004-12.txt", "Download/wakeup-noads/", LogStore.PACKAGE_NAME, 300L },
        };
        LogStore.Source first = mediaSource(columns, rowsA);
        LogStore.Source second = mediaSource(columns, rowsB);
        LogStore.Result firstOrder = new LogStore(Arrays.asList(first, second)).list();
        LogStore.Result swappedOrder = new LogStore(Arrays.asList(mediaSource(columns, rowsB), mediaSource(columns, rowsA))).list();
        List<String> firstNames = entryNames(firstOrder.entries);
        List<String> swappedNames = entryNames(swappedOrder.entries);
        check(firstOrder.readableSources == 2 && firstOrder.entries.size() == 4,
            "two readable production MediaStore adapters retain every nonempty successful entry");
        check(firstNames.equals(Arrays.asList(
                "crash-20261012-010803-003-12.txt", "crash-20261012-010801-001-12.txt",
                "exit-20261012-010802-002-12.txt", "exit-20261012-010804-004-12.txt"))
            && swappedNames.equals(firstNames),
            "production list sorting is independent of the order in which two nonempty MediaStore sources are scanned");

        List<String> survivingNames = Arrays.asList("crash-20261012-010801-001-12.txt", "exit-20261012-010802-002-12.txt");
        for (int failureKind = 0; failureKind < 2; failureKind++) {
            for (int order = 0; order < 2; order++) {
                FakeMediaPlatform failedPlatform = new FakeMediaPlatform();
                if (failureKind == 0) failedPlatform.queryFailure = new IOException("query failure");
                else failedPlatform.returnNullCursor = true;
                LogStore.Source success = mediaSource(columns, rowsA);
                LogStore.Source failed = new LogStore.MediaStoreSource(new Object(), failedPlatform);
                LogStore.Result partial = new LogStore(order == 0
                    ? Arrays.asList(success, failed) : Arrays.asList(failed, success)).list();
                check(partial.readableSources == 1 && partial.totalSources == 2 && partial.sourceErrors.size() == 1
                    && entryNames(partial.entries).equals(survivingNames)
                    && LogStore.LEGACY_UNREADABLE.equals(partial.stateText()),
                    "one nonempty successful MediaStore source and one failed source keep the successful entries "
                        + "and report partial failure in either scan order (failure " + failureKind + ", order " + order + ")");
            }
        }
    }

    private static LogStore.Source mediaSource(String[] columns, Object[][] rows) {
        FakeMediaPlatform platform = new FakeMediaPlatform();
        platform.cursor = new FakeMediaCursor(columns, rows);
        return new LogStore.MediaStoreSource(new Object(), platform);
    }

    private static List<String> entryNames(List<LogStore.Entry> entries) {
        List<String> names = new ArrayList<String>();
        for (LogStore.Entry entry : entries) names.add(entry.fileName);
        return names;
    }

    private static void testWritingAndFinalizingCallbacksAreIdempotent() throws Exception {
        File root = cacheTemp("calendar-tab-r3-callbacks-");
        try {
            File directory = new File(root, "logs"); check(directory.mkdirs(), "callback source root is created");
            FixtureSource source = new FixtureSource("app", "应用目录", directory);
            LogStore.Entry entry = source.add("crash-20261012-010805-005-12.txt", 1000L,
                "wakeup-noads crash log\npackage: io.github.wakeupnoads\n");
            LogStore store = new LogStore(Collections.<LogStore.Source>singletonList(source));

            Object writingOwner = new Object();
            ManualHost writingHost = new ManualHost();
            LogPage.Controller writing = new LogPage.Controller(writingOwner, store, writingHost);
            readyController(writing, writingHost, entry);
            String expectedPreview = lastState(writingHost.states).preview;
            writing.exportSelected(root); writingHost.runNextIo();
            writing.onActivityResult(writingOwner, LogPage.EXPORT_REQUEST_CODE, LogPage.RESULT_OK, new FakeUri("content"));
            GateInput gate = new GateInput("wakeup-noads crash log\n".getBytes("UTF-8"));
            writingHost.snapshotInputOverride = gate;
            Thread writer = new Thread(new Runnable() { @Override public void run() { writingHost.runNextIo(); } });
            writer.start();
            check(gate.entered.await(5, java.util.concurrent.TimeUnit.SECONDS), "writing callback fixture reaches its controllable read");
            check(writing.onActivityResult(writingOwner, LogPage.EXPORT_REQUEST_CODE, 0, null),
                "a cancellation callback received during WRITING is consumed as a stale result");
            check(writingHost.io.isEmpty() && writingHost.cancellations.isEmpty() && writingHost.launchCount == 1,
                "WRITING cancellation does not schedule another write or cancel the current worker");
            gate.release.countDown(); writer.join(5000L);
            check(!writer.isAlive() && writingHost.target.closeCalls == 1 && writingHost.deletedTargets == 0,
                "the original write completes and closes once after the stale WRITING callback");
            check(countText(writingHost.toasts, "导出成功") == 1 && !writingHost.toasts.contains("已取消导出")
                && "导出成功".equals(lastState(writingHost.states).message)
                && lastState(writingHost.states).selected == entry
                && expectedPreview.equals(lastState(writingHost.states).preview),
                "WRITING callback leaves one final success state and toast and retains the selected preview");
            writing.close();

            Object finalizingOwner = new Object();
            ManualHost finalizingHost = new ManualHost();
            LogPage.Controller finalizing = new LogPage.Controller(finalizingOwner, store, finalizingHost);
            readyController(finalizing, finalizingHost, entry);
            String finalizingPreview = lastState(finalizingHost.states).preview;
            finalizing.exportSelected(root); finalizingHost.runNextIo();
            finalizingHost.beforeSnapshotDelete = new Runnable() {
                @Override public void run() {
                    check(finalizing.onActivityResult(finalizingOwner, LogPage.EXPORT_REQUEST_CODE, LogPage.RESULT_OK,
                        new FakeUri("content")), "duplicate RESULT_OK is consumed while FINALIZING");
                    check(finalizing.onActivityResult(finalizingOwner, LogPage.EXPORT_REQUEST_CODE, 0, null),
                        "duplicate cancellation is consumed while FINALIZING");
                }
            };
            check(finalizing.onActivityResult(finalizingOwner, LogPage.EXPORT_REQUEST_CODE, 0, null),
                "the initial cancellation enters FINALIZING");
            check(finalizingHost.snapshotDeleteCalls == 1 && finalizingHost.io.isEmpty() && finalizingHost.cancellations.isEmpty()
                && finalizingHost.openedTargets == 0
                && finalizingHost.cacheFiles(root).length == 0,
                "duplicate callbacks during FINALIZING neither write/cancel again nor duplicate snapshot cleanup");
            check(countText(finalizingHost.toasts, "已取消导出") == 0
                && countStateMessage(finalizingHost.states, "已取消导出") == 1
                && "已取消导出".equals(lastState(finalizingHost.states).message)
                && lastState(finalizingHost.states).selected == entry
                && finalizingPreview.equals(lastState(finalizingHost.states).preview),
                "FINALIZING duplicates leave one cancellation state, no toast, and the original preview");
            finalizing.close();
        } finally { deleteTree(root); }
    }

    private static void testQueuedCompletionDoesNotOverwriteNextSelection() throws Exception {
        File root = cacheTemp("calendar-tab-r3-queued-result-");
        try {
            File directory = new File(root, "logs"); check(directory.mkdirs(), "queued-result source root is created");
            FixtureSource source = new FixtureSource("app", "应用目录", directory);
            LogStore.Entry a = source.add("crash-20261012-010806-006-12.txt", 2000L,
                "wakeup-noads crash log\npackage: io.github.wakeupnoads\nentry-a\n");
            LogStore.Entry b = source.add("exit-20261012-010807-007-12.txt", 1000L,
                "wakeup-noads exit log\npackage: io.github.wakeupnoads\nentry-b\n");
            LogStore store = new LogStore(Collections.<LogStore.Source>singletonList(source));
            Object owner = new Object(); ManualHost host = new ManualHost();
            LogPage.Controller controller = new LogPage.Controller(owner, store, host);
            readyController(controller, host, a);
            host.queueMain = true;
            controller.exportSelected(root); host.runNextIo(); host.runAllMain();
            controller.onActivityResult(owner, LogPage.EXPORT_REQUEST_CODE, LogPage.RESULT_OK, new FakeUri("content"));
            host.runNextIo();
            check(host.main.size() == 1 && host.target.closed,
                "A's stream is closed and completion is queued before the test switches selection");
            controller.select(b); host.runNextIo();
            host.runAllMain();
            LogPage.PageState current = lastState(host.states);
            check(current.selected == b && current.preview.equals(store.preview(b).text),
                "delivering A's queued completion after selecting B preserves B's production preview and state");
            check(!host.toasts.contains("导出成功") && !current.message.equals("导出成功")
                && host.target.toByteArray().length > 0,
                "A's queued result neither changes B's message nor emits a stale success toast");
            controller.close();
        } finally { deleteTree(root); }
    }

    private static void testStaleGenerationCallbacksReleaseResources() throws Exception {
        File root = cacheTemp("calendar-tab-r3-stale-generation-");
        try {
            File directory = new File(root, "logs"); check(directory.mkdirs(), "stale-generation source root is created");
            FixtureSource slow = new FixtureSource("app", "应用目录", directory);
            LogStore.Entry a = slow.add("crash-20261012-010808-008-12.txt", 3000L,
                "wakeup-noads crash log\npackage: io.github.wakeupnoads\nentry-a\n");
            LogStore.Entry b = slow.add("exit-20261012-010809-009-12.txt", 2000L,
                "wakeup-noads exit log\npackage: io.github.wakeupnoads\nentry-b\n");
            LogStore store = new LogStore(Collections.<LogStore.Source>singletonList(slow));
            Object owner = new Object(); ManualHost host = new ManualHost();
            LogPage.Controller controller = new LogPage.Controller(owner, store, host);
            readyController(controller, host, a);
            host.queueMain = true;
            controller.exportSelected(root); host.runNextIo();
            File[] prepared = host.cacheFiles(root);
            check(prepared.length == 1 && host.main.size() == 1, "old generation owns its prepared snapshot and queued presentation callback");
            controller.select(b); host.runNextIo(); host.runAllMain();
            check(host.launchCount == 0 && host.cacheFiles(root).length == 0,
                "stale preparation callback is discarded before launching SAF and releases its snapshot");
            check(lastState(host.states).selected == b && lastState(host.states).preview.equals(store.preview(b).text)
                && !host.toasts.contains("请选择本地保存位置"),
                "stale preparation cannot update the current B page");
            controller.close();

            File failureDirectory = new File(root, "failure-logs"); check(failureDirectory.mkdirs(), "stale-failure source directory is created");
            FixtureSource failing = new FixtureSource("app", "应用目录", failureDirectory) {
                @Override public InputStream open(LogStore.Entry ignored) throws Exception { throw new IOException("old prepare failure"); }
            };
            LogStore.Entry old = failing.add("crash-20261012-010810-010-12.txt", 4000L,
                "wakeup-noads crash log\npackage: io.github.wakeupnoads\n");
            FixtureSource currentSource = new FixtureSource("legacy-download", "历史 Download", failureDirectory);
            LogStore.Entry current = currentSource.add("exit-20261012-010811-011-12.txt", 1000L,
                "wakeup-noads exit log\npackage: io.github.wakeupnoads\ncurrent-entry\n");
            LogStore failureStore = new LogStore(Arrays.<LogStore.Source>asList(failing, currentSource));
            Object failureOwner = new Object(); ManualHost failureHost = new ManualHost();
            LogPage.Controller failureController = new LogPage.Controller(failureOwner, failureStore, failureHost);
            failureController.present(); failureHost.runAllIo();
            failureController.select(old); failureHost.runAllIo();
            failureHost.queueMain = true;
            failureController.exportSelected(root); failureHost.runNextIo();
            check(failureHost.main.size() == 1 && failureHost.cacheFiles(root).length == 0,
                "old preparation failure has a queued completion and no leaked snapshot");
            failureController.select(current); failureHost.runNextIo(); failureHost.runAllMain();
            check(lastState(failureHost.states).selected == current
                && lastState(failureHost.states).preview.equals(failureStore.preview(current).text)
                && !failureHost.toasts.contains("无法准备完整日志")
                && !lastState(failureHost.states).message.equals("无法准备完整日志"),
                "old failure callback is discarded after generation change and cannot replace B's page state");
            failureController.close();
        } finally { deleteTree(root); }
    }

    private static void testAndroidHostOpenFailuresUseControllerPath() throws Exception {
        File root = cacheTemp("calendar-tab-r3-android-open-");
        try {
            File directory = new File(root, "logs"); check(directory.mkdirs(), "AndroidHost failure source root is created");
            FixtureSource source = new FixtureSource("app", "应用目录", directory);
            LogStore.Entry entry = source.add("crash-20261012-010812-012-12.txt", 1000L,
                "wakeup-noads crash log\npackage: io.github.wakeupnoads\n");
            LogStore store = new LogStore(Collections.<LogStore.Source>singletonList(source));
            for (boolean throwsOpen : new boolean[] { true, false }) {
                Object owner = new Object(); FakeAndroidCalls calls = new FakeAndroidCalls();
                calls.openThrows = throwsOpen; calls.openReturnsNull = !throwsOpen; calls.deleteResult = 1;
                ManualHost host = new ManualHost();
                host.targetAdapter = new LogPage.AndroidHost(owner, owner, calls);
                LogPage.Controller controller = new LogPage.Controller(owner, store, host);
                readyController(controller, host, entry);
                controller.exportSelected(root); host.runNextIo();
                controller.onActivityResult(owner, LogPage.EXPORT_REQUEST_CODE, LogPage.RESULT_OK,
                    new AndroidFakeUri("content", "content://private/export/path-secret"));
                host.runAllIo();
                check(calls.openCalls == 1 && calls.deleteCalls == 1 && host.cacheFiles(root).length == 0,
                    "real AndroidHost open failure path cleans its snapshot and asks its platform adapter to delete the target");
                check(last(host.toasts).equals("导出失败，源日志未修改") && !last(host.toasts).contains("path-secret"),
                    "real AndroidHost open exception/null returns a fixed failed result without destination data");
                controller.close();
            }
        } finally { deleteTree(root); }
    }

    private static void testLogPageExplicitActivityLaunchAndMode() throws Exception {
        FakePageLaunchCalls launch = new FakePageLaunchCalls();
        FakeAndroidUiCalls ui = new FakeAndroidUiCalls(1, 32);
        LogPage.setPageLaunchCallsForTest(launch);
        LogPage.setAndroidUiCallsForTest(ui);
        try {
            FakeSettingsActivity activity = new FakeSettingsActivity(null, null, 1, true);
            FakePageFragment fragment = new FakePageFragment(activity);
            LogPage.show(fragment);
            check(launch.startedFragment == fragment && launch.lastIntent != null
                && launch.lastIntent.targetClass == FakeSettingsActivity.class
                && Boolean.TRUE.equals(launch.lastIntent.extras.get("wakeup_noads_log_page"))
                && launch.lastIntent.flags == 0x20000000,
                "production show starts the explicit SettingsActivity with the fixed boolean and only SINGLE_TOP");
            check(ui.openCount == 0 && ui.finishCount == 0, "the source Mine host is neither opened as a page nor finished");

            check(LogPage.isLogActivity(activity), "the typed true extra on the SettingsActivity is accepted");
            activity.intent.extras.remove("wakeup_noads_log_page");
            check(!LogPage.isLogActivity(activity), "a missing log extra is rejected");
            activity.intent.extras.put("wakeup_noads_log_page", Boolean.FALSE);
            check(!LogPage.isLogActivity(activity), "a false boolean log extra is rejected");
            activity.intent.extras.put("wakeup_noads_log_page", "true");
            check(!LogPage.isLogActivity(activity), "a string that looks like true is rejected as the wrong type");
            FakeOtherActivity other = new FakeOtherActivity(null, null, 1, true);
            check(!LogPage.isLogActivity(other) && !LogPage.isLogActivity(null), "another host and null are rejected even with a true extra");
            activity.intent.extras.put("wakeup_noads_log_page", Boolean.TRUE);
            LogPage.prepareActivity(activity);
            check("本地日志".contentEquals(activity.title), "the log Activity bridge sets the short native Toolbar title");

            launch.failStart = true;
            launch.failureText = "intent path-secret content://private";
            LogPage.show(fragment);
            check(ui.toasts.size() == 1 && "日志页暂不可用".equals(ui.toasts.get(0))
                && !ui.toasts.get(0).contains("path-secret") && !ui.toasts.get(0).contains("content://")
                && ui.openCount == 0 && ui.finishCount == 0,
                "launch failure displays only the fixed notice and leaves the source Activity open");
        } finally {
            LogPage.setPageLaunchCallsForTest(null);
            LogPage.setAndroidUiCallsForTest(null);
        }
    }

    private static void testActivityOwnedPageThemeInsetsAndDetach() throws Exception {
        File root = cacheTemp("calendar-tab-r4-theme-insets-");
        try {
            File external = new File(root, "external"); check(external.mkdirs(), "the Activity external-files fixture exists");
            File cache = new File(root, "cache"); check(cache.mkdirs(), "the Activity cache fixture exists");
            File logs = CrashLog.logDirectory(external); check(logs.mkdirs(), "the app-owned log directory fixture exists");
            String longName = "crash-20261014-010203-004-" + repeat('7', 180) + ".txt";
            writeUtf8(new File(logs, longName),
                "wakeup-noads crash log\npackage: io.github.wakeupnoads\nstudent=827361 password=page-secret\n");

            LogPage.setPageLaunchCallsForTest(new FakePageLaunchCalls());
            FakeAndroidUiCalls ui = new FakeAndroidUiCalls(1, 33);
            LogPage.setAndroidUiCallsForTest(ui);
            FakeSettingsActivity activity = new FakeSettingsActivity(external, cache, 1, true);
            Object originalToolbar = activity.toolbar;
            FakeLayoutParams toolbarLayout = (FakeLayoutParams) activity.toolbar.layoutParams;
            check(toolbarLayout.scrollFlags == 3, "the official toolbar initially scrolls and re-enters");
            Object originalRecycler = activity.recycler;
            Object originalParams = activity.recycler.getLayoutParams();
            Object originalBehavior = ((FakeLayoutParams) originalParams).behavior;
            LogPage.attachActivity(activity);
            LogPage.attachActivity(activity);
            ui.awaitRenderCount(1);
            ui.awaitBodyText(LOG_FOOTER);
            check(ui.openCount == 1 && ui.backRegistrations == 1 && ui.requestInsetsCount == 1,
                "repeated Activity attach reuses one native page, one API 33 callback and one inset request");
            int beforeRepeatedOpen = ui.lastScroll.addViewCalls;
            registeredHost(activity).open();
            check(toolbarLayout.scrollFlags == 0 && toolbarLayout.scrollFlagWrites == 1
                && activity.toolbar.layoutParams == toolbarLayout && activity.toolbar.layoutWrites == 1,
                "the log host pins its original toolbar and reapplies the AppBar layout once");
            check(activity.toolbar == originalToolbar && activity.toolbar.text.equals("本地日志")
                && activity.toolbar.parent == activity.appBar && activity.appBar.parent == activity.coordinator
                && activity.factoryCalls == 0 && activity.supportActionBarCalls == 0
                && countClass(activity.coordinator, "com.google.android.material.appbar.AppBarLayout") == 1
                && activity.recycler == originalRecycler && activity.recycler.parent == null
                && activity.coordinator.removeViewCalls == 1 && ui.lastScroll.addViewCalls == beforeRepeatedOpen
                && ((FakeView) ui.lastScroll.parent).layoutParams == originalParams && ((FakeLayoutParams) originalParams).behavior == originalBehavior,
                "production page reuses the attached base Toolbar and Recycler layout objects without factory, action-bar reset, duplicate removal, or duplicate body");
            check(ui.attributes.equals(Arrays.asList("android:colorBackground", "io.github.wakeupnoads:colorSurface",
                    "io.github.wakeupnoads:colorOnSurface", "io.github.wakeupnoads:colorOnSurfaceVariant",
                    "io.github.wakeupnoads:colorOutlineVariant", "io.github.wakeupnoads:colorPrimary",
                    "io.github.wakeupnoads:colorOnPrimary", "io.github.wakeupnoads:colorSecondaryContainer",
                    "io.github.wakeupnoads:colorOnSecondaryContainer")) && ui.resolved.size() == 9
                    && ui.recycledArrays == ui.obtainedArrays,
                "the production theme resolver requests the Activity background and all Material theme attributes, recycling every TypedArray");
            check(((FakeColorStateList) ui.resolved.get(0)).color == 0xff110101
                && ((FakeColorStateList) ui.resolved.get(1)).color == 0xff110202
                && ((FakeColorStateList) ui.resolved.get(2)).color == 0xff110303
                && ((FakeColorStateList) ui.resolved.get(3)).color == 0xff110404
                && ((FakeColorStateList) ui.resolved.get(4)).color == 0xff110505,
                "the injected TypedArray returns the five independent literal theme colors");
            check(ui.lastScroll.backgroundColor == 0xff110101, "production page background equals the literal Activity background attribute");
            check(containsText(ui.lastBody, "应用崩溃") && containsText(ui.lastBody, "错误") && !containsText(ui.lastBody, longName),
                "production list rows show the level tag and title instead of the raw filename");
            FakeView toolbarRefresh = toolbarRefreshButton(activity.toolbar);
            check(toolbarRefresh != null && toolbarRefresh.visibility == 0 && toolbarRefresh.clickListener instanceof FakeClickListener
                && "刷新".equals(toolbarRefresh.contentDescription) && countClass(ui.lastBody, "com.google.android.material.button.MaterialButton") == 0,
                "the refresh action is a single toolbar icon and the list body carries no refresh button");
            check(activity.toolbar.text.equals("本地日志"), "the visible base Toolbar receives the list title");
            check(verifyRenderedTheme(ui.lastBody, 1), "actual production list render binds surface, foreground, divider, and partial-source colors");
            FakeView rootView = (FakeView) ui.lastScroll.parent;
            FakeView bodyView = ui.lastBody;
            LogPage.applyPageInsets(activity, rootView, new LogPage.PageInsets(10, 24, 12, 30, 0));
            check(Arrays.equals(rootView.padding, new int[] { 10, 3, 12, 30 })
                && Arrays.equals(bodyView.padding, new int[] { 16, 8, 16, 12 }),
                "system insets protect the entire content host including the fixed action bar");
            LogPage.applyPageInsets(activity, rootView, new LogPage.PageInsets(10, 24, 12, 30, 0));
            check(Arrays.equals(rootView.padding, new int[] { 10, 3, 12, 30 })
                && Arrays.equals(bodyView.padding, new int[] { 16, 8, 16, 12 }),
                "repeating system-bar insets does not accumulate content padding or add a second top inset");
            LogPage.applyPageInsets(activity, rootView, new LogPage.PageInsets(14, 25, 16, 28, 280));
            check(Arrays.equals(rootView.padding, new int[] { 14, 3, 16, 280 })
                && Arrays.equals(bodyView.padding, new int[] { 16, 8, 16, 12 }),
                "IME bottom replaces the root bottom and suppresses the system bottom in the content");
            int paddingWrites = ui.paddingWrites;
            ui.attached = false;
            LogPage.applyPageInsets(activity, rootView, new LogPage.PageInsets(9, 9, 9, 9, 9));
            check(ui.paddingWrites == paddingWrites, "an unattached page is a no-op for inset padding");
            ui.attached = true;

            LogPage.Controller controller = registeredController(activity);
            LogStore.Entry entry = controllerResult(controller).entries.get(0);
            ui.lastScroll.scrollY = 516;
            controller.select(entry);
            ui.awaitRenderCount(3);
            awaitControllerIo(controller);
            ui.awaitBodyText(longName);
            check(activity.toolbar.text.equals("日志详情") && toolbarRefreshButton(activity.toolbar).visibility == 8,
                "the visible base Toolbar receives the detail title and hides the list refresh icon");
            check(containsText(ui.lastBody, longName) && ui.lastScroll.scrollY == 0, "detail opens at the top with the complete filename");
            check(verifyRenderedTheme(ui.lastBody, 1), "actual production detail controls keep the Activity theme colors");
            int beforeBack = ui.renderCount;
            ui.platformBack.run();
            ui.awaitRenderCount(beforeBack + 1);
            check(activity.toolbar.text.equals("本地日志") && ui.finishCount == 0 && ui.lastScroll.scrollY == 516,
                "the API 33 dispatcher callback uses Controller.back to return from detail to list");

            int beforeDestroyWrites = ui.paddingWrites;
            LogPage.onDestroy(activity);
            LogPage.applyPageInsets(activity, rootView, new LogPage.PageInsets(1, 1, 1, 1, 1));
            check(ui.backUnregistrations == 1 && ui.detachCount == 1 && ui.finishCount == 0
                && ui.paddingWrites == beforeDestroyWrites && rootView.parent == null
                && countClass(activity.toolbar, "android.widget.ImageButton") == 0,
                "Activity destruction unregisters once, detaches without finish, and prevents later inset writes");

            FakeAndroidUiCalls secondUi = new FakeAndroidUiCalls(2, 32);
            LogPage.setAndroidUiCallsForTest(secondUi);
            FakeSettingsActivity second = new FakeSettingsActivity(external, cache, 2, true);
            LogPage.attachActivity(second);
            secondUi.awaitRenderCount(1);
            secondUi.awaitBodyText(LOG_FOOTER);
            check(secondUi.bodyContainsText("应用崩溃"), "the recreated list shows the entry title");
            check(secondUi.lastScroll.backgroundColor == 0xff220101
                && ((FakeColorStateList) secondUi.resolved.get(1)).themeId == 2
                && second.toolbar.text.equals("本地日志") && verifyRenderedTheme(secondUi.lastBody, 2)
                && secondUi.backRegistrations == 0,
                "a recreated Activity resolves its own theme and API 24–32 installs no dispatcher callback");
            LogPage.onDestroy(second);
        } finally {
            LogPage.setPageLaunchCallsForTest(null);
            LogPage.setAndroidUiCallsForTest(null);
            deleteTree(root);
        }
    }

    private static void testProductionLogPageRendererStatesAndInitializationFailure() throws Exception {
        for (int themeId : new int[] { 1, 2 }) {
            File root = cacheTemp("calendar-tab-r5-render-" + themeId + "-");
            try {
                File cache = new File(root, "cache"); check(cache.mkdirs(), "the render cache directory exists");
                File listDirectory = new File(root, "list"); check(listDirectory.mkdirs(), "the partial-list source exists");
                String longName = "crash-20261014-010203-004-" + repeat('8', 180) + ".txt";
                FixtureSource listSource = new FixtureSource("app", "应用目录", listDirectory);
                LogStore.Entry listEntry = listSource.add(longName, 4L,
                    "wakeup-noads crash log\npackage: io.github.wakeupnoads\nstudent=827361 password=page-secret\n");
                FixtureSource failedSource = new FixtureSource("legacy-download", "历史 Download", new File(root, "failed-list"));
                failedSource.scanFailure = new IOException("source path private");
                FakeAndroidUiCalls listUi = new FakeAndroidUiCalls(themeId, 32);
                FakeSettingsActivity listActivity = new FakeSettingsActivity(root, cache, themeId, true);
                LogPage.Controller listController = startNativeController(listActivity,
                    new LogStore(Arrays.<LogStore.Source>asList(listSource, failedSource)), listUi);
                listUi.awaitRenderCount(1);
                listUi.awaitBodyText(LogStore.LEGACY_UNREADABLE);
                listUi.awaitBodyText(LOG_FOOTER);
                check(listActivity.toolbar.text.equals("本地日志") && listUi.bodyContainsText("应用崩溃")
                    && listUi.bodyContainsText("错误") && !listUi.bodyContainsText(longName)

                    && verifyRenderedTheme(listUi.lastBody, themeId) && verifyRenderedControlContracts(listUi.lastBody),
                    "both independent themes bind the grouped list, level tag, partial-source warning, footer, and SP sizing in production");
                FakeView warningText = findTextContaining(listUi.lastBody, LogStore.LEGACY_UNREADABLE);
                FakeView warningLine = warningText == null ? null : (FakeView) warningText.parent;
                check(warningText != null && Integer.valueOf(0xfffdd663).equals(warningText.textColor) && warningLine != null
                    && countClass(warningLine, "android.widget.ImageView") == 1
                    && warningLine.children.get(0).imageResource == 105
                    && warningLine.children.get(0).colorFilter == ((Integer) warningText.textColor).intValue(),
                    "the partial-source warning is one amber icon line sharing the warning color");
                FakeView rowTitle = findTextContaining(listUi.lastBody, "应用崩溃");
                FakeView row = rowTitle == null || rowTitle.parent == null ? null : (FakeView) ((FakeView) ((FakeView) rowTitle.parent).parent).parent;
                check(row != null && row.clickListener instanceof FakeClickListener && row.minimumHeight >= 64
                    && row.background instanceof FakeView && countClass(row, "android.widget.ImageButton") == 2
                    && "复制".equals(row.children.get(1).contentDescription) && row.children.get(1).imageResource == 102
                    && "导出".equals(row.children.get(2).contentDescription) && row.children.get(2).imageResource == 103
                    && row.children.get(1).clickListener instanceof FakeClickListener
                    && row.children.get(2).clickListener instanceof FakeClickListener,
                    "each list row opens detail on tap and carries direct copy and export icon buttons");
                check(countClass(listUi.lastBody, "com.google.android.material.card.MaterialCardView") == 1,
                    "all list entries share one rounded group card");
                FakeView originalScroll = listUi.lastScroll;
                int bodyAdds = listUi.lastBody.addViewCalls;
                int coordinatorAdds = listActivity.coordinator.addViewCalls;
                androidHost(listController).open();
                check(listActivity.factoryCalls == 0 && listActivity.supportActionBarCalls == 0
                    && countClass(listActivity.coordinator, "com.google.android.material.appbar.AppBarLayout") == 1
                    && listActivity.coordinator.removeViewCalls == 1 && listUi.lastBody.addViewCalls == bodyAdds
                    && originalScroll.addViewCalls == 1
                    && listActivity.coordinator.addViewCalls == coordinatorAdds && originalScroll == listUi.lastScroll,
                    "a repeated production open keeps one AppBar, one original Recycler removal, one page body, and no factory/action-bar mutation");
                listController.detach();

                final CountDownLatch previewEntered = new CountDownLatch(1);
                final CountDownLatch allowPreview = new CountDownLatch(1);
                File detailDirectory = new File(root, "detail"); check(detailDirectory.mkdirs(), "the detail source exists");
                FixtureSource detailSource = new FixtureSource("app", "应用目录", detailDirectory) {
                    @Override public InputStream open(LogStore.Entry entry) throws Exception {
                        previewEntered.countDown();
                        if (!allowPreview.await(5, java.util.concurrent.TimeUnit.SECONDS)) throw new IOException("preview test gate timeout");
                        return super.open(entry);
                    }
                };
                LogStore.Entry detailEntry = detailSource.add(longName, 5L,
                    "wakeup-noads crash log\npackage: io.github.wakeupnoads\nstudent=827361 password=detail-secret\n");
                FakeAndroidUiCalls detailUi = new FakeAndroidUiCalls(themeId, 32);
                FakeSettingsActivity detailActivity = new FakeSettingsActivity(root, cache, themeId, true);
                LogPage.Controller detailController = startNativeController(detailActivity,
                    new LogStore(Collections.<LogStore.Source>singletonList(detailSource)), detailUi);
                detailUi.awaitRenderCount(1);
                detailUi.awaitBodyText("应用崩溃");
                detailController.select(detailEntry);
                check(previewEntered.await(5, java.util.concurrent.TimeUnit.SECONDS), "the production detail read reaches the controlled source");
                detailUi.awaitBodyText("正在读取日志…");
                check(detailActivity.toolbar.text.equals("日志详情") && verifyRenderedTheme(detailUi.lastBody, themeId)
                    && detailUi.bodyContainsText("内容预览") && detailUi.bodyContainsText("类型")
                    && detailUi.bodyContainsText("时间") && detailUi.bodyContainsText("来源") && detailUi.bodyContainsText("文件")
                    && !detailUi.bodyContainsText("记录") && verifyRenderedControlContracts(detailUi.lastBody)
                    && countClass(detailUi.lastBody, "com.google.android.material.button.MaterialButton") == 2,
                    "loading detail keeps the Activity theme, info card, tonal/filled actions, and the original Toolbar title");
                FakeView longNameView = findTextContaining(detailUi.lastBody, longName);
                check(longNameView != null && longNameView.layoutParams instanceof FakeLayoutParams
                    && ((FakeLayoutParams) longNameView.layoutParams).width == 0
                    && ((FakeLayoutParams) longNameView.layoutParams).weight == 1.0f
                    && ((FakeLayoutParams) longNameView.layoutParams).height == -2
                    && longNameView.singleLineCalls == 0 && longNameView.maxLinesCalls == 0,
                    "the complete filename stays in a weighted wrapping TextView with WRAP_CONTENT height and no line cap");
                allowPreview.countDown();
                detailUi.awaitBodyText("[redacted]");
                check(verifyRenderedTheme(detailUi.lastBody, themeId)
                    && detailUi.bodyContainsText("package: io.github.wakeupnoads"),
                    "sanitized detail preview text and status controls receive the independent theme colors");
                Files.delete(((File) detailEntry.handle).toPath());
                detailController.select(detailEntry);
                detailUi.awaitBodyText("日志已消失或不可读取，请刷新重试");
                check(verifyRenderedTheme(detailUi.lastBody, themeId),
                    "failed detail message uses the same theme secondary color");
                detailController.detach();

                CountDownLatch scanEntered = new CountDownLatch(1);
                CountDownLatch allowScan = new CountDownLatch(1);
                FixtureSource emptySource = new FixtureSource("app", "应用目录", new File(root, "empty")) {
                    @Override public LogStore.Scan scan() throws Exception {
                        scanEntered.countDown();
                        if (!allowScan.await(5, java.util.concurrent.TimeUnit.SECONDS)) throw new IOException("scan gate timed out");
                        return super.scan();
                    }
                };
                FakeAndroidUiCalls emptyUi = new FakeAndroidUiCalls(themeId, 32);
                FakeSettingsActivity emptyActivity = new FakeSettingsActivity(root, cache, themeId, true);
                LogPage.Controller emptyController = startNativeController(emptyActivity,
                    new LogStore(Collections.<LogStore.Source>singletonList(emptySource)), emptyUi);
                FakeView loading;
                try {
                    check(scanEntered.await(5, java.util.concurrent.TimeUnit.SECONDS), "the initial log scan reaches the source");
                    loading = findView((FakeView) emptyUi.lastScroll.parent, "正在读取日志列表…");
                    check(loading != null && loading.visibility == 0 && !emptyUi.bodyContainsText("暂无日志")
                        && toolbarRefreshButton(emptyActivity.toolbar).visibility == 8,
                        "initial list I/O shows progress without empty content or premature actions");
                } finally { allowScan.countDown(); }
                emptyUi.awaitRenderCount(1);
                emptyUi.awaitBodyText(LOG_FOOTER);
                check(loading.visibility == 8 && toolbarRefreshButton(emptyActivity.toolbar).visibility == 0
                    && verifyRenderedTheme(emptyUi.lastBody, themeId) && emptyUi.bodyContainsText("暂无日志")
                    && emptyUi.bodyContainsText(LogPage.EMPTY_HINT)
                    && countClass(emptyUi.lastBody, "android.widget.ImageView") == 1
                    && countClass(emptyUi.lastBody, "com.google.android.material.card.MaterialCardView") == 0,
                    "the empty state shows its icon, title, and hint in the independent theme colors");
                emptyController.detach();

                FixtureSource unreadableSource = new FixtureSource("app", "应用目录", new File(root, "unreadable"));
                unreadableSource.unavailableMessage = "private path";
                FakeAndroidUiCalls unreadableUi = new FakeAndroidUiCalls(themeId, 32);
                FakeSettingsActivity unreadableActivity = new FakeSettingsActivity(root, cache, themeId, true);
                LogPage.Controller unreadableController = startNativeController(unreadableActivity,
                    new LogStore(Collections.<LogStore.Source>singletonList(unreadableSource)), unreadableUi);
                unreadableUi.awaitRenderCount(1);
                unreadableUi.awaitBodyText("日志来源不可读取");
                unreadableUi.awaitBodyText(LOG_FOOTER);
                check(verifyRenderedTheme(unreadableUi.lastBody, themeId) && !unreadableUi.bodyContainsText("暂无日志"),
                    "complete source failure shows only the warning line in the independent theme colors");
                unreadableController.detach();
            } finally { deleteTree(root); }
        }

        File failureRoot = cacheTemp("calendar-tab-r5-no-toolbar-");
        try {
            File cache = new File(failureRoot, "cache"); check(cache.mkdirs(), "the unavailable-toolbar cache exists");
            FakeAndroidUiCalls ui = new FakeAndroidUiCalls(1, 33);
            FakeSettingsActivity activity = new FakeSettingsActivity(failureRoot, cache, 1, true);
            activity.coordinator.removeView(activity.appBar);
            FixtureSource emptySource = new FixtureSource("app", "应用目录", new File(failureRoot, "logs"));
            LogPage.Controller controller = startNativeController(activity,
                new LogStore(Collections.<LogStore.Source>singletonList(emptySource)), ui);
            check(ui.toasts.equals(Collections.singletonList("日志页暂不可用")) && ui.finishCount == 1
                && ui.dialogConstructCount == 0 && activity.factoryCalls == 0 && activity.supportActionBarCalls == 0,
                "missing original Toolbar exits with the fixed notice and finish, without Dialog or factory fallback");
            controller.detach();
        } finally { deleteTree(failureRoot); }
    }

    private static void testLogStoreDeleteAndMergedSnapshot() throws Exception {
        File root = cacheTemp("log-delete-store-");
        try {
            File external = new File(root, "external");
            File appDirectory = CrashLog.logDirectory(external);
            check(appDirectory.isDirectory() || appDirectory.mkdirs(), "the app log directory fixture exists");
            File legacyDirectory = new File(root, "Download/wakeup-noads");
            check(legacyDirectory.mkdirs(), "the legacy Download fixture exists");
            File cache = new File(root, "cache"); check(cache.mkdirs(), "the export cache exists");
            String secretBody = "package: io.github.wakeupnoads\nstudent=827361 password=merge-secret\n";
            File appCrash = new File(appDirectory, "crash-20261031-010101-001-12.txt");
            File appExit = new File(appDirectory, "exit-20261031-010102-002-12.txt");
            File legacyCrash = new File(legacyDirectory, "crash-20261031-010103-003-12.txt");
            File foreign = new File(legacyDirectory, "crash-20261031-010104-004-12.txt");
            writeUtf8(appCrash, "wakeup-noads crash log\n" + secretBody);
            writeUtf8(appExit, "wakeup-noads exit log\n" + secretBody);
            writeUtf8(legacyCrash, "package: io.github.wakeupnoads\n\nlegacy body password=merge-secret\n");
            writeUtf8(foreign, "package: other.package\n\nforeign body\n");
            appCrash.setLastModified(3000L); appExit.setLastModified(2000L); legacyCrash.setLastModified(1000L);
            LogStore store = LogStore.forContext(new Object(), 28, external, legacyDirectory, new FakeMediaPlatform());
            List<LogStore.Entry> entries = store.list().entries;
            check(entries.size() == 3, "the app directory and the owned legacy Download log are listed, the foreign one is not");

            File merged = store.snapshotAll(entries, cache);
            String text = new String(Files.readAllBytes(merged.toPath()), "UTF-8");
            int previous = -1;
            for (LogStore.Entry entry : entries) {
                int heading = text.indexOf("===== " + entry.fileName + " · " + entry.sourceLabel + " =====\n");
                check(heading > previous, "the merged export keeps one heading per log in list order");
                previous = heading;
            }
            check(!text.contains("merge-secret") && !text.contains("827361") && text.contains("[redacted]")
                && !text.contains("foreign body"), "the merged export is sanitized and holds only listed logs");

            Files.delete(appExit.toPath());
            String missing = new String(Files.readAllBytes(store.snapshotAll(entries, cache).toPath()), "UTF-8");
            check(missing.contains("===== " + appExit.getName() + " · 应用目录 =====\n\n[该日志已消失或不可读取]\n")
                && missing.contains(appCrash.getName()) && missing.contains(legacyCrash.getName()),
                "a log that disappeared after listing becomes a placeholder instead of aborting the merged export");

            File exportRoot = new File(cache, LogStore.EXPORT_FOLDER);
            int snapshots = exportRoot.listFiles().length;
            boolean emptyFailed = false;
            try { store.snapshotAll(Collections.<LogStore.Entry>emptyList(), cache); } catch (IOException expected) { emptyFailed = true; }
            LogStore.Entry invalid = new LogStore.Entry("app:bad", "app", "应用目录", "notes.txt", 1L, entries.get(0).source,
                new File(appDirectory, "notes.txt"), appDirectory, LogStore.PACKAGE_NAME, CrashLog.LOG_DIRECTORY, null);
            boolean invalidFailed = false;
            try { store.snapshotAll(Collections.singletonList(invalid), cache); } catch (IOException expected) { invalidFailed = true; }
            check(emptyFailed && invalidFailed && exportRoot.listFiles().length == snapshots,
                "a merged export with nothing exportable fails without leaving a snapshot");

            LogStore.Entry appEntry = null, exitEntry = null, legacyEntry = null;
            for (LogStore.Entry entry : entries) {
                if (entry.fileName.equals(appCrash.getName())) appEntry = entry;
                if (entry.fileName.equals(appExit.getName())) exitEntry = entry;
                if (entry.fileName.equals(legacyCrash.getName())) legacyEntry = entry;
            }
            File outside = new File(root, "outside/crash-20261031-010105-005-12.txt");
            writeUtf8(outside, "wakeup-noads crash log\n");
            LogStore.Entry escaped = new LogStore.Entry("app:outside", "app", "应用目录", outside.getName(), 1L, appEntry.source,
                outside, appDirectory, LogStore.PACKAGE_NAME, CrashLog.LOG_DIRECTORY, null);
            LogStore.Entry crossed = new LogStore.Entry("legacy:cross", "legacy-download", "历史 Download", appCrash.getName(), 1L,
                legacyEntry.source, appCrash, appDirectory, LogStore.PACKAGE_NAME, "Download/wakeup-noads", null);
            LogStore.DeleteResult refused = store.delete(Arrays.asList(escaped, crossed, invalid, null));
            check(refused.deleted == 0 && refused.failed == 4 && outside.isFile() && appCrash.isFile(),
                "entries outside their source directory or owned by another source are counted as failed and left untouched");
            LogStore.DeleteResult partial = store.delete(Arrays.asList(appEntry, exitEntry, legacyEntry));
            check(partial.deleted == 2 && partial.failed == 1 && !appCrash.exists() && !legacyCrash.exists() && foreign.isFile(),
                "app and legacy logs are deleted while an already-missing log counts as failed");
            check(store.list().entries.isEmpty(), "deleted logs no longer list");

            FakeMediaPlatform platform = new FakeMediaPlatform();
            platform.cursor = new FakeMediaCursor(new String[] { "_id", "_display_name", "relative_path", "owner_package_name", "date_modified" },
                new Object[][] { { 401L, "crash-20261031-010106-006-12.txt", "Download/wakeup-noads/", LogStore.PACKAGE_NAME, 500L } });
            LogStore mediaStore = LogStore.forContext(new Object(), 29, external, null, platform);
            List<LogStore.Entry> media = mediaStore.list().entries;
            check(media.size() == 1 && "media-download".equals(media.get(0).sourceKey), "the MediaStore history log is listed on API 29+");
            platform.deleteRows = 0;
            LogStore.DeleteResult mediaRefused = mediaStore.delete(media);
            platform.deleteRows = 1;
            LogStore.DeleteResult mediaDeleted = mediaStore.delete(media);
            check(mediaRefused.deleted == 0 && mediaRefused.failed == 1 && mediaDeleted.deleted == 1 && mediaDeleted.failed == 0
                && platform.deletedUris.equals(Arrays.<Object>asList("content://downloads/401", "content://downloads/401")),
                "MediaStore deletion goes through the listed content URI and zero affected rows counts as failed");
            testMergedSnapshotInputFaults(root);
            testMergedSnapshotOutputFaults(root);
        } finally { deleteTree(root); }
    }

    private static void testMergedSnapshotInputFaults(File parent) throws Exception {
        File root = new File(parent, "round-3-merged-input-faults");
        check(root.mkdirs(), "the merged-input fault root exists");
        File sourceDirectory = new File(root, "logs");
        check(sourceDirectory.mkdirs(), "the merged-input source directory exists");
        MergeFaultSource source = new MergeFaultSource("app", "应用目录", sourceDirectory);
        LogStore.Entry openFailure = source.add("crash-20261031-070101-001-12.txt", 5000L,
            "wakeup-noads crash log\npackage: io.github.wakeupnoads\npid: 700101\n");
        LogStore.Entry nullInput = source.add("crash-20261031-070102-002-12.txt", 4000L,
            "wakeup-noads crash log\npackage: io.github.wakeupnoads\npid: 700102\n");
        LogStore.Entry readFailure = source.add("crash-20261031-070103-003-12.txt", 3000L,
            "wakeup-noads crash log\npackage: io.github.wakeupnoads\npid: 700103\n");
        LogStore.Entry closeFailure = source.add("crash-20261031-070104-004-12.txt", 2000L,
            "wakeup-noads crash log\npackage: io.github.wakeupnoads\npid: 700104\n");
        LogStore.Entry healthy = source.add("crash-20261031-070105-005-12.txt", 1000L,
            "wakeup-noads crash log\npackage: io.github.wakeupnoads\npid: 700105\n");
        AtomicInteger readCloses = new AtomicInteger();
        AtomicInteger closeCloses = new AtomicInteger();
        source.configureFault(openFailure, "open", null);
        source.configureFault(nullInput, "null", null);
        source.configureFault(readFailure, "read", readCloses);
        source.configureFault(closeFailure, "close", closeCloses);
        List<LogStore.Entry> entries = Arrays.asList(openFailure, nullInput, readFailure, closeFailure, healthy);
        List<byte[]> originalFiles = snapshotFixtureBytes(entries);
        File cache = new File(root, "cache");
        check(cache.mkdirs(), "the merged-input cache exists");

        File snapshot = new LogStore(Collections.<LogStore.Source>singletonList(source)).snapshotAll(entries, cache);
        String text = new String(Files.readAllBytes(snapshot.toPath()), "UTF-8");
        check(countOccurrences(text, "[该日志已消失或不可读取]") == 4
            && text.contains("===== " + healthy.fileName + " · 应用目录 =====")
            && text.contains("pid: 700105") && !text.contains("pid: 700101")
            && !text.contains("pid: 700102") && !text.contains("pid: 700103"),
            "merged export marks open, null, read, and input-close failures while continuing to the healthy member");
        check(source.openCalls == 5 && readCloses.get() == 1 && closeCloses.get() == 1
            && source.closedInputs == 1,
            "every opened merged input closes once, including read and close failures");
        check(snapshotFixtureBytesUnchanged(entries, originalFiles),
            "recoverable merged-input failures leave all source files unchanged");
    }

    private static void testMergedSnapshotOutputFaults(File parent) throws Exception {
        File root = new File(parent, "round-3-merged-output-faults");
        check(root.mkdirs(), "the merged-output fault root exists");
        String bodyA = "wakeup-noads crash log\npackage: io.github.wakeupnoads\npid: 111111";
        String bodyB = "wakeup-noads crash log\npackage: io.github.wakeupnoads\npid: 222222";

        File firstRoot = new File(root, "first-write");
        check(firstRoot.mkdirs(), "the first-write case root exists");
        CountingFixtureSource firstSource = new CountingFixtureSource("app", "应用目录", new File(firstRoot, "first"));
        CountingFixtureSource laterSource = new CountingFixtureSource("legacy-download", "历史 Download", new File(firstRoot, "later"));
        LogStore.Entry first = firstSource.add("crash-20261031-071101-001-12.txt", 2000L, bodyA);
        LogStore.Entry later = laterSource.add("crash-20261031-071102-002-12.txt", 1000L, bodyB);
        List<LogStore.Entry> entries = Arrays.asList(first, later);
        List<byte[]> originalFiles = snapshotFixtureBytes(entries);
        File firstCache = new File(firstRoot, "cache");
        check(firstCache.mkdirs(), "the first-write cache exists");
        FaultingSnapshotOutputFactory firstWrite = new FaultingSnapshotOutputFactory("body", true);
        IOException firstFailure = snapshotAllFailure(new LogStore(Arrays.<LogStore.Source>asList(firstSource, laterSource), firstWrite), entries, firstCache);
        check(firstFailure != null && firstWrite.failureMessage.equals(firstFailure.getMessage())
            && firstWrite.failureCount == 1 && firstWrite.placeholderWrites == 0
            && firstSource.openCalls == 1 && laterSource.openCalls == 0
            && firstSource.closedInputs == 1 && noSnapshotFiles(firstCache)
            && snapshotFixtureBytesUnchanged(entries, originalFiles),
            "one transient body-output failure aborts the merged snapshot, cleans it, preserves sources, and never opens the next source");

        for (String point : new String[] { "title", "separator", "body", "flush", "close" }) {
            File caseRoot = new File(root, point);
            check(caseRoot.mkdirs(), "the " + point + " output-failure case root exists");
            CountingFixtureSource sourceA = new CountingFixtureSource("app", "应用目录", new File(caseRoot, "first"));
            CountingFixtureSource sourceB = new CountingFixtureSource("legacy-download", "历史 Download", new File(caseRoot, "second"));
            LogStore.Entry entryA = sourceA.add("crash-20261031-072101-001-12.txt", 2000L, bodyA);
            LogStore.Entry entryB = sourceB.add("crash-20261031-072102-002-12.txt", 1000L, bodyB);
            List<LogStore.Entry> faultEntries = Arrays.asList(entryA, entryB);
            List<byte[]> before = snapshotFixtureBytes(faultEntries);
            File cache = new File(caseRoot, "cache");
            check(cache.mkdirs(), "the " + point + " output-failure cache exists");
            FaultingSnapshotOutputFactory output = new FaultingSnapshotOutputFactory(point, false);
            IOException failure = snapshotAllFailure(new LogStore(Arrays.<LogStore.Source>asList(sourceA, sourceB), output), faultEntries, cache);
            boolean laterSourceNotOpened = "close".equals(point)
                ? sourceB.openCalls == 1 : sourceB.openCalls == 0;
            check(failure != null && output.failureMessage.equals(failure.getMessage())
                && output.failureCount == 1 && output.placeholderWrites == 0
                && output.closeCalls == 1 && noSnapshotFiles(cache)
                && laterSourceNotOpened && snapshotFixtureBytesUnchanged(faultEntries, before),
                point + " output failure aborts the merged snapshot without an unreadable-source placeholder or source mutation");
        }

        File combinedRoot = new File(root, "body-and-input-close");
        check(combinedRoot.mkdirs(), "the combined output/input failure root exists");
        MergeFaultSource combinedSource = new MergeFaultSource("app", "应用目录", new File(combinedRoot, "logs"));
        LogStore.Entry combinedEntry = combinedSource.add("crash-20261031-073101-001-12.txt", 1000L, bodyA);
        AtomicInteger combinedCloses = new AtomicInteger();
        combinedSource.configureFault(combinedEntry, "close", combinedCloses);
        List<LogStore.Entry> combinedEntries = Collections.singletonList(combinedEntry);
        List<byte[]> combinedBefore = snapshotFixtureBytes(combinedEntries);
        File combinedCache = new File(combinedRoot, "cache");
        check(combinedCache.mkdirs(), "the combined failure cache exists");
        FaultingSnapshotOutputFactory combinedOutput = new FaultingSnapshotOutputFactory("body", false);
        IOException combinedFailure = snapshotAllFailure(
            new LogStore(Collections.<LogStore.Source>singletonList(combinedSource), combinedOutput), combinedEntries, combinedCache);
        Throwable[] suppressed = combinedFailure == null ? new Throwable[0] : combinedFailure.getSuppressed();
        check(combinedFailure != null && combinedOutput.failureMessage.equals(combinedFailure.getMessage())
            && suppressed.length == 1 && suppressed[0].getCause() != null
            && "close-secret-failure".equals(suppressed[0].getCause().getMessage())
            && combinedCloses.get() == 1 && combinedOutput.placeholderWrites == 0
            && noSnapshotFiles(combinedCache) && snapshotFixtureBytesUnchanged(combinedEntries, combinedBefore),
            "body output failure remains primary while the single input-close failure is preserved as suppressed");
    }

    private static IOException snapshotAllFailure(LogStore store, List<LogStore.Entry> entries, File cache) {
        try { store.snapshotAll(entries, cache); return null; }
        catch (IOException expected) { return expected; }
    }

    private static List<byte[]> snapshotFixtureBytes(List<LogStore.Entry> entries) throws IOException {
        List<byte[]> contents = new ArrayList<byte[]>();
        for (LogStore.Entry entry : entries) contents.add(Files.readAllBytes(((File) entry.handle).toPath()));
        return contents;
    }

    private static boolean snapshotFixtureBytesUnchanged(List<LogStore.Entry> entries, List<byte[]> original) throws IOException {
        if (entries.size() != original.size()) return false;
        for (int index = 0; index < entries.size(); index++) {
            File file = (File) entries.get(index).handle;
            if (!file.isFile() || !Arrays.equals(original.get(index), Files.readAllBytes(file.toPath()))) return false;
        }
        return true;
    }

    private static boolean noSnapshotFiles(File cache) {
        File exportRoot = new File(cache, LogStore.EXPORT_FOLDER);
        File[] files = exportRoot.listFiles();
        return files == null || files.length == 0;
    }

    private static int countOccurrences(String text, String value) {
        int count = 0;
        for (int index = 0; (index = text.indexOf(value, index)) >= 0; index += value.length()) count++;
        return count;
    }

    private static void testLogPageControllerSelectionDeleteAndExportAll() throws Exception {
        File root = cacheTemp("log-delete-controller-");
        try {
            File directory = new File(root, "logs");
            check(directory.mkdirs(), "the controller source directory exists");
            FixtureSource source = new FixtureSource("app", "应用目录", directory);
            source.deletable = true;
            String body = "wakeup-noads crash log\npackage: io.github.wakeupnoads\nstudent=827361 password=all-secret\n";
            source.add("crash-20261031-020101-001-12.txt", 1000L, body);
            source.add("crash-20261031-020102-002-12.txt", 2000L, body);
            source.add("exit-20261031-020103-003-12.txt", 3000L, "wakeup-noads exit log\n");
            LogStore store = new LogStore(Collections.<LogStore.Source>singletonList(source));
            Object owner = new Object();
            ManualHost host = new ManualHost();
            LogPage.Controller controller = new LogPage.Controller(owner, store, host);
            controller.present(); host.runAllIo();
            List<LogStore.Entry> entries = controllerResult(controller).entries;
            check(entries.size() == 3, "the controller lists the three fixtures");

            host.queueMain = true;
            controller.refresh();
            check("正在读取日志列表…".equals(lastState(host.states).message) && host.io.size() == 1,
                "refresh publishes a busy state before the queued scan starts");
            controller.longPress(entries.get(0));
            controller.select(entries.get(1));
            controller.copy(entries.get(0));
            controller.exportAll(root);
            controller.export(entries.get(1), root);
            controller.requestDelete(entries);
            controller.refresh();
            check(!lastState(host.states).selecting && !lastState(host.states).detail && host.pendingConfirm == null
                && host.io.size() == 1, "stale list actions cannot begin while a refresh is queued");
            host.runNextIo();
            controller.startSelection(null);
            controller.exportAll(root);
            check(host.io.isEmpty() && host.main.size() == 1 && !lastState(host.states).selecting,
                "old list callbacks stay blocked until the main thread applies the refreshed result");
            host.runAllMain();
            host.queueMain = false;
            check(lastState(host.states).message.isEmpty() && host.launchCount == 0 && host.copyCalls == 0,
                "the refreshed list becomes interactive without starting any stale operation");

            controller.exportAll(root);
            controller.exportAll(root);
            check(host.io.size() == 1 && host.toasts.contains("已有导出正在处理"), "a second export-all while preparing is refused");
            host.runAllIo();
            check(host.launchCount == 1 && host.requestCode == LogPage.EXPORT_REQUEST_CODE
                && host.title.matches("wakeup-noads-logs-[0-9]{8}-[0-9]{6}\\.txt"),
                "export-all launches one document request with a timestamped merged title");
            check(controller.onActivityResult(owner, LogPage.EXPORT_REQUEST_CODE, LogPage.RESULT_OK, new FakeUri("content")),
                "the merged export accepts its own content URI");
            host.runAllIo(); host.runAllCancellation(); host.runAllIo();
            String written = new String(host.target.toByteArray(), "UTF-8");
            int previous = -1;
            for (LogStore.Entry entry : entries) {
                int heading = written.indexOf("===== " + entry.fileName + " · 应用目录 =====");
                check(heading > previous, "the merged target holds every listed log in list order");
                previous = heading;
            }
            check(!written.contains("all-secret") && host.toasts.contains("导出成功"), "the merged target is sanitized and reported once");

            controller.longPress(entries.get(0));
            LogPage.PageState state = host.states.get(host.states.size() - 1);
            check(state.selecting && state.chosen.equals(Collections.singletonList(entries.get(0))) && !state.detail,
                "a long press starts multi-select with the pressed log chosen");
            controller.select(entries.get(1));
            controller.toggle(entries.get(0));
            state = host.states.get(host.states.size() - 1);
            check(state.selecting && !state.detail && state.chosen.equals(Collections.singletonList(entries.get(1))) && host.io.isEmpty(),
                "taps in multi-select toggle entries instead of opening detail");
            controller.selectAll();
            check(host.states.get(host.states.size() - 1).chosen.size() == 3, "select-all chooses every log");
            controller.selectAll();
            check(host.states.get(host.states.size() - 1).chosen.isEmpty(), "select-all with everything chosen clears the selection");
            controller.back();
            state = host.states.get(host.states.size() - 1);
            check(!state.selecting && state.chosen.isEmpty() && !host.dismissed, "back leaves multi-select before closing the page");

            controller.startSelection(null);
            state = host.states.get(host.states.size() - 1);
            check(state.selecting && state.chosen.isEmpty(), "the list toolbar selection action enters multi-select with nothing chosen");
            int toasts = host.toasts.size();
            controller.deleteChosen();
            controller.exportChosen(root);
            check(host.toasts.subList(toasts, host.toasts.size()).equals(Arrays.asList("请先选择日志", "请先选择日志"))
                && host.pendingConfirm == null && host.io.isEmpty(), "delete and export with nothing chosen only ask for a selection");

            controller.toggle(entries.get(1));
            controller.exportChosen(root);
            host.runAllIo();
            state = host.states.get(host.states.size() - 1);
            check(host.launchCount == 2 && host.title.equals("wakeup-noads-" + entries.get(1).fileName) && state.selecting,
                "exporting one chosen log uses its own file name and preserves the selection");
            controller.longPress(entries.get(0));
            controller.deleteChosen();
            check(host.pendingConfirm == null && host.toasts.get(host.toasts.size() - 1).equals("已有导出正在处理"),
                "deleting is refused while an export is waiting for its target");
            controller.onActivityResult(owner, LogPage.EXPORT_REQUEST_CODE, 0, null);
            host.runAllIo(); host.runAllCancellation(); host.runAllIo();
            check(!lastState(host.states).exportPending && lastState(host.states).chosen.equals(Collections.singletonList(entries.get(1))),
                "cancelling a save restores exactly the frozen selection");
            controller.exitSelection();

            controller.longPress(entries.get(2));
            controller.toggle(entries.get(0));
            controller.deleteChosen();
            check("删除 2 条日志".equals(host.confirmTitle) && "删除后无法恢复。需要留底可以先导出。".equals(host.confirmMessage)
                && "删除".equals(host.confirmAction) && host.io.isEmpty() && source.deleteCalls == 0,
                "deleting chosen logs asks for confirmation before touching any file");
            host.acceptConfirm();
            state = host.states.get(host.states.size() - 1);
            check(state.exportPending && "正在删除日志…".equals(state.message) && host.io.size() == 1, "a confirmed delete runs once on I/O");
            controller.copy(entries.get(1));
            check(host.toasts.get(host.toasts.size() - 1).equals("正在删除日志") && host.io.size() == 1, "copy waits while logs are being deleted");
            host.runAllIo();
            state = host.states.get(host.states.size() - 1);
            check(host.toasts.contains("已删除 2 条日志") && state.result.entries.size() == 1 && !state.selecting
                && state.result.entries.get(0).fileName.equals(entries.get(1).fileName)
                && !((File) entries.get(0).handle).exists() && !((File) entries.get(2).handle).exists(),
                "the confirmed logs are deleted, reported, and the list reloads without them");

            LogStore.Entry remaining = state.result.entries.get(0);
            controller.longPress(remaining);
            controller.refresh(); host.runAllIo();
            check(!host.states.get(host.states.size() - 1).selecting, "refresh leaves multi-select");

            controller.longPress(remaining);
            controller.deleteChosen();
            source.entries.clear();
            controller.refresh(); host.runAllIo();
            int beforeStale = source.deleteCalls;
            host.acceptConfirm();
            check(host.toasts.get(host.toasts.size() - 1).equals("日志列表已刷新，请重新选择") && source.deleteCalls == beforeStale
                && host.io.isEmpty(), "a confirmation that outlived a refresh deletes nothing");

            LogStore.Entry stuck = source.add("crash-20261031-020104-004-12.txt", 4000L, body);
            source.deletable = false;
            controller.refresh(); host.runAllIo();
            controller.longPress(stuck);
            controller.deleteChosen(); host.acceptConfirm(); host.runAllIo();
            check(host.toasts.contains("删除失败，日志未改动") && ((File) stuck.handle).isFile()
                && lastState(host.states).result.entries.size() == 1 && lastState(host.states).actionsEnabled()
                && lastState(host.states).chosen.equals(Collections.singletonList(stuck)),
                "a failed delete keeps the original selection available for retry");

            controller.back();
            controller.select(stuck); host.runAllIo();
            check(host.states.get(host.states.size() - 1).detail, "the remaining log opens in detail");
            controller.deleteSelected(); host.acceptConfirm(); host.runAllIo();
            check(lastState(host.states).detail && lastState(host.states).selected == stuck && lastState(host.states).actionsEnabled(),
                "a failed detail delete leaves the same preview available for retry");
            source.deletable = true;
            controller.longPress(stuck);
            check(!host.states.get(host.states.size() - 1).selecting, "a long press does not start multi-select from detail");
            controller.deleteSelected();
            check("删除 1 条日志".equals(host.confirmTitle), "the detail toolbar delete asks to delete the open log");
            host.acceptConfirm(); host.runAllIo();
            state = host.states.get(host.states.size() - 1);
            check(host.toasts.contains("已删除 1 条日志") && !state.detail && state.result.entries.isEmpty() && !((File) stuck.handle).exists(),
                "deleting from detail removes the log and returns to the empty list");
            controller.exportAll(root);
            check(host.toasts.get(host.toasts.size() - 1).equals("没有可导出的日志") && host.io.isEmpty(), "export-all on an empty list only reports it");
            controller.close();

            testLogDeleteCancellationCanBeRetried(root);
            testLogExportChosenUsesListOrder(root);
            testLogPartialDeleteKeepsFailedEntry(root);
            testControllerMergedSnapshotFailureRecovery(root);
        } finally { deleteTree(root); }
    }

    private static void testLogDeleteCancellationCanBeRetried(File root) throws Exception {
        File directory = new File(root, "delete-cancel-source");
        check(directory.mkdirs(), "the cancellation source directory exists");
        FixtureSource source = new FixtureSource("app", "应用目录", directory);
        source.deletable = true;
        LogStore.Entry listTarget = source.add("crash-20261031-040101-001-12.txt", 1000L,
            "wakeup-noads crash log\npackage: io.github.wakeupnoads\nlist-cancel-marker\n");
        LogStore.Entry detailTarget = source.add("crash-20261031-040102-002-12.txt", 2000L,
            "wakeup-noads crash log\npackage: io.github.wakeupnoads\ndetail-cancel-marker\n");
        ManualHost host = new ManualHost();
        LogPage.Controller controller = new LogPage.Controller(new Object(),
            new LogStore(Collections.<LogStore.Source>singletonList(source)), host);
        controller.present(); host.runAllIo();

        controller.startSelection(null);
        controller.toggle(listTarget);
        controller.deleteChosen();
        check("删除 1 条日志".equals(host.confirmTitle)
            && "删除后无法恢复。需要留底可以先导出。".equals(host.confirmMessage)
            && "删除".equals(host.confirmAction) && host.io.isEmpty() && source.deleteCalls == 0,
            "list deletion asks for confirmation without scheduling deletion I/O");
        host.cancelConfirm();
        check(host.io.isEmpty() && source.deleteCalls == 0 && ((File) listTarget.handle).isFile()
            && ((File) detailTarget.handle).isFile(), "cancelling list deletion leaves both source files untouched");
        controller.deleteChosen();
        check(host.pendingConfirm != null && host.io.isEmpty() && source.deleteCalls == 0,
            "list deletion can be requested again after cancellation");
        host.cancelConfirm();

        controller.exitSelection();
        controller.select(detailTarget); host.runAllIo();
        check(host.states.get(host.states.size() - 1).detail, "the cancellation fixture opens the detail page");
        controller.deleteSelected();
        check("删除 1 条日志".equals(host.confirmTitle) && host.io.isEmpty() && source.deleteCalls == 0,
            "detail deletion asks for confirmation without scheduling deletion I/O");
        host.cancelConfirm();
        check(host.io.isEmpty() && source.deleteCalls == 0 && ((File) listTarget.handle).isFile()
            && ((File) detailTarget.handle).isFile(), "cancelling detail deletion leaves both source files untouched");
        controller.deleteSelected();
        check(host.pendingConfirm != null && host.io.isEmpty() && source.deleteCalls == 0,
            "detail deletion can be requested again after cancellation");
        host.cancelConfirm();
        controller.close();
    }

    private static void testLogExportChosenUsesListOrder(File root) throws Exception {
        File directory = new File(root, "chosen-export-source");
        check(directory.mkdirs(), "the selected-export source directory exists");
        FixtureSource source = new FixtureSource("app", "应用目录", directory);
        source.add("crash-20261031-050101-001-12.txt", 1000L,
            "wakeup-noads crash log\npackage: io.github.wakeupnoads\npid: 111111\n");
        source.add("crash-20261031-050102-002-12.txt", 2000L,
            "wakeup-noads crash log\npackage: io.github.wakeupnoads\npid: 222222\n");
        source.add("exit-20261031-050103-003-12.txt", 3000L,
            "wakeup-noads exit log\npid: 333333\n");
        ManualHost host = new ManualHost();
        Object owner = new Object();
        LogPage.Controller controller = new LogPage.Controller(owner,
            new LogStore(Collections.<LogStore.Source>singletonList(source)), host);
        controller.present(); host.runAllIo();
        List<LogStore.Entry> entries = controllerResult(controller).entries;
        check(entries.size() == 3, "the selected-export fixture lists three logs");

        controller.longPress(entries.get(2));
        controller.select(entries.get(0));
        check(host.states.get(host.states.size() - 1).chosen.equals(Arrays.asList(entries.get(2), entries.get(0))),
            "the selected-export fixture selects logs in reverse list order");
        controller.exportChosen(root);
        check(host.io.size() == 1 && host.launchCount == 0 && "正在准备完整日志…".equals(lastState(host.states).message),
            "selected export shows preparation before opening the picker");
        controller.back();
        check(lastState(host.states).selecting && lastState(host.states).chosen.size() == 2
            && last(host.toasts).equals("导出进行中，请稍候"), "back during batch export preserves the chosen logs");
        host.runAllIo();
        check(host.launchCount == 1 && host.openedTargets == 0 && lastState(host.states).selecting
            && "请选择本地保存位置".equals(lastState(host.states).message)
            && host.title.matches("wakeup-noads-logs-[0-9]{8}-[0-9]{6}\\.txt"),
            "selected export waits for a save location with its selection intact");
        check(controller.onActivityResult(owner, LogPage.EXPORT_REQUEST_CODE,
            LogPage.RESULT_OK, new FakeUri("content")), "the selected export accepts its content URI");
        check("正在写入日志…".equals(lastState(host.states).message) && lastState(host.states).exportPending,
            "the pending write replaces the location prompt");
        host.runAllIo(); host.runAllCancellation(); host.runAllIo();

        String written = new String(host.target.toByteArray(), "UTF-8");
        String firstHeading = "===== " + entries.get(0).fileName + " · 应用目录 =====";
        String unselectedHeading = "===== " + entries.get(1).fileName + " · 应用目录 =====";
        String lastHeading = "===== " + entries.get(2).fileName + " · 应用目录 =====";
        int firstIndex = written.indexOf(firstHeading);
        int lastIndex = written.indexOf(lastHeading);
        check(firstIndex >= 0 && lastIndex > firstIndex && !written.contains(unselectedHeading),
            "the saved target contains only selected headings in list order");
        check(written.contains("pid: 111111"), "the actual saved target contains the first selected content");
        check(written.contains("pid: 333333"), "the actual saved target contains the second selected content");
        check(!written.contains("pid: 222222"), "the actual saved target excludes the unselected content");
        check(!lastState(host.states).selecting && host.launchCount == 1 && host.openedTargets == 1 && host.target.closeCalls == 1
            && host.toasts.contains("导出成功"),
            "the selected export opens, writes, closes, and completes exactly one save");
        check(((File) entries.get(0).handle).isFile() && ((File) entries.get(1).handle).isFile()
            && ((File) entries.get(2).handle).isFile(), "selected export preserves all source logs");
        controller.close();
    }

    private static void testLogPartialDeleteKeepsFailedEntry(File root) throws Exception {
        File deletableDirectory = new File(root, "partial-delete-app-source");
        File refusedDirectory = new File(root, "partial-delete-legacy-source");
        check(deletableDirectory.mkdirs() && refusedDirectory.mkdirs(), "both partial-delete source directories exist");
        FixtureSource deletable = new FixtureSource("app", "应用目录", deletableDirectory);
        deletable.deletable = true;
        FixtureSource refused = new FixtureSource("legacy-download", "历史 Download", refusedDirectory);
        LogStore.Entry deletedEntry = deletable.add("crash-20261031-060101-001-12.txt", 2000L,
            "wakeup-noads crash log\npackage: io.github.wakeupnoads\ndelete-success\n");
        LogStore.Entry failedEntry = refused.add("crash-20261031-060102-002-12.txt", 1000L,
            "wakeup-noads crash log\npackage: io.github.wakeupnoads\ndelete-refused\n");
        ManualHost host = new ManualHost();
        LogPage.Controller controller = new LogPage.Controller(new Object(), new LogStore(Arrays.<LogStore.Source>asList(deletable, refused)), host);
        controller.present(); host.runAllIo();
        check(controllerResult(controller).entries.size() == 2, "the partial-delete fixture lists both sources");

        controller.startSelection(null);
        controller.toggle(deletedEntry);
        controller.toggle(failedEntry);
        controller.deleteChosen();
        check("删除 2 条日志".equals(host.confirmTitle) && host.io.isEmpty()
            && ((File) deletedEntry.handle).isFile() && ((File) failedEntry.handle).isFile(),
            "partial deletion confirms both entries before any source changes");
        host.acceptConfirm();
        check(host.io.size() == 1 && deletable.deleteCalls == 0 && refused.deleteCalls == 0,
            "confirmed partial deletion schedules one I/O operation");
        host.runAllIo();
        LogPage.PageState state = host.states.get(host.states.size() - 1);
        check(host.toasts.contains("已删除 1 条，1 条删除失败") && !((File) deletedEntry.handle).exists()
            && ((File) failedEntry.handle).isFile() && deletable.deleteCalls == 1 && refused.deleteCalls == 1,
            "partial deletion reports exact counts and only removes the successful source file");
        check(state.result.entries.size() == 1 && state.result.entries.get(0) == failedEntry
            && refused.entries.contains(failedEntry) && deletable.entries.isEmpty(),
            "refresh retains the failed entry and removes the deleted entry");
        controller.close();
    }

    private static void testControllerMergedSnapshotFailureRecovery(File parent) throws Exception {
        assertControllerMergedSnapshotFailureRecovery(parent, false);
        assertControllerMergedSnapshotFailureRecovery(parent, true);
    }

    private static void assertControllerMergedSnapshotFailureRecovery(File parent, boolean chosen) throws Exception {
        String flow = chosen ? "chosen" : "all";
        File root = new File(parent, "round-3-controller-" + flow + "-snapshot-failure");
        check(root.mkdirs(), "the controller " + flow + " snapshot-failure root exists");
        CountingFixtureSource source = new CountingFixtureSource("app", "应用目录", new File(root, "logs"));
        LogStore.Entry first = source.add("crash-20261031-080101-001-12.txt", 3000L,
            "wakeup-noads crash log\npackage: io.github.wakeupnoads\npid: 810101\n");
        LogStore.Entry second = source.add("crash-20261031-080102-002-12.txt", 2000L,
            "wakeup-noads crash log\npackage: io.github.wakeupnoads\npid: 810102\n");
        LogStore.Entry third = source.add("exit-20261031-080103-003-12.txt", 1000L,
            "wakeup-noads exit log\npid: 810103\n");
        List<LogStore.Entry> entries = Arrays.asList(first, second, third);
        List<byte[]> originalFiles = snapshotFixtureBytes(entries);
        File cache = new File(root, "cache");
        check(cache.mkdirs(), "the controller " + flow + " snapshot-failure cache exists");
        FaultingSnapshotOutputFactory output = new FaultingSnapshotOutputFactory("body", true);
        LogStore store = new LogStore(Collections.<LogStore.Source>singletonList(source), output);
        Object owner = new Object();
        ManualHost host = new ManualHost();
        LogPage.Controller controller = new LogPage.Controller(owner, store, host);
        controller.present(); host.runAllIo();
        int opensAfterList = source.openCalls;

        if (chosen) {
            controller.longPress(entries.get(0));
            controller.toggle(entries.get(1));
            check(host.states.get(host.states.size() - 1).chosen.size() == 2,
                "the chosen-export failure fixture selects at least two logs");
            controller.exportChosen(cache);
        } else controller.exportAll(cache);
        host.runAllIo();
        check(output.failureCount == 1 && host.launchCount == 0
            && "无法准备完整日志".equals(last(host.toasts)) && !host.toasts.contains("导出成功")
            && host.cacheFiles(cache).length == 0 && source.openCalls == opensAfterList + 1
            && snapshotFixtureBytesUnchanged(entries, originalFiles),
            flow + " export reports fixed preparation failure, never launches or succeeds, and cleans the failed snapshot");

        if (chosen) {
            check(lastState(host.states).chosen.equals(entries.subList(0, 2)) && !lastState(host.states).exportPending,
                "a failed preparation restores the selection for immediate retry");
            controller.exportChosen(cache);
        } else controller.exportAll(cache);
        host.runAllIo();
        check(host.launchCount == 1 && host.requestCode == LogPage.EXPORT_REQUEST_CODE,
            flow + " export retries through one document request after the output fault is consumed");
        check(controller.onActivityResult(owner, LogPage.EXPORT_REQUEST_CODE, LogPage.RESULT_OK, new FakeUri("content")),
            flow + " export retry accepts its content destination");
        host.runAllIo(); host.runAllCancellation(); host.runAllIo();
        String written = new String(host.target.toByteArray(), "UTF-8");
        check(host.target.closeCalls == 1 && host.openedTargets == 1 && host.toasts.contains("导出成功")
            && host.cacheFiles(cache).length == 0 && written.contains("pid: 810101")
            && written.contains("pid: 810102") && (chosen ? !written.contains("pid: 810103") : written.contains("pid: 810103"))
            && snapshotFixtureBytesUnchanged(entries, originalFiles),
            flow + " export recovers with a complete real save and leaves the source logs unchanged");
        controller.close();
    }

    /** Mirrors android.view.View.OnLongClickListener on API 36, which added a boolean default method. */
    interface Api36LongClickListener {
        boolean onLongClick(Object view);
        default boolean onLongClickUseDefaultHapticFeedback(Object view) { return true; }
    }

    /** A listener shape with other primitive default methods a future framework could add. */
    interface FutureListener {
        void onEvent(Object view);
        default int priority() { return 7; }
        default long token() { return 7L; }
        default boolean consumes() { return true; }
        default String tag() { return "framework"; }
    }

    private static void testLogPageListenerProxyAnswersFrameworkDefaultMethods() {
        final int[] calls = new int[1];
        Runnable action = () -> calls[0]++;
        Api36LongClickListener longClick = (Api36LongClickListener) LogPage.listenerProxy(
            Api36LongClickListener.class, "onLongClick", action, Boolean.TRUE, "LogPageLongClickListener");
        boolean handled = longClick.onLongClick(null);
        boolean haptic;
        try {
            haptic = longClick.onLongClickUseDefaultHapticFeedback(null);
        } catch (NullPointerException crash) {
            throw new AssertionError("API 36 long-press haptic query must not unbox null", crash);
        }
        check(handled && haptic && calls[0] == 1,
            "long-press proxy consumes the press once and keeps the framework haptic default");
        check(longClick.equals(longClick) && !longClick.equals(new Object())
            && longClick.hashCode() == System.identityHashCode(longClick)
            && "LogPageLongClickListener".equals(longClick.toString()),
            "long-press proxy answers Object methods by identity and label");

        FutureListener future = (FutureListener) LogPage.listenerProxy(
            FutureListener.class, "onEvent", action, null, "LogPageClickListener");
        future.onEvent(null);
        check(calls[0] == 2 && future.priority() == 0 && future.token() == 0L && !future.consumes()
            && future.tag() == null,
            "unknown framework methods get a neutral value for their return type instead of null");
    }

    private static void testProductionLogPageSelectionAndDeleteRender() throws Exception {
        File root = cacheTemp("log-delete-render-");
        try {
            File cache = new File(root, "cache"); check(cache.mkdirs(), "the render cache exists");
            File directory = new File(root, "logs"); check(directory.mkdirs(), "the render source exists");
            FixtureSource source = new FixtureSource("app", "应用目录", directory);
            source.deletable = true;
            String body = "wakeup-noads crash log\npackage: io.github.wakeupnoads\n";
            source.add("crash-20261031-030101-001-12.txt", 1000L, body);
            source.add("crash-20261031-030102-002-12.txt", 2000L, body);
            source.add("crash-20261031-030103-003-12.txt", 3000L, body);
            FakeAndroidUiCalls ui = new FakeAndroidUiCalls(1, 32);
            FakeSettingsActivity activity = new FakeSettingsActivity(root, cache, 1, true);
            LogPage.Controller controller = startNativeController(activity,
                new LogStore(Collections.<LogStore.Source>singletonList(source)), ui);
            ui.awaitRenderCount(1);
            ui.awaitBodyText("应用崩溃");
            // The JVM host runs posted UI callbacks on its I/O thread. The footer is appended last.
            ui.awaitBodyText(LOG_FOOTER);
            awaitControllerIo(controller);
            assertLogGroupBeforeFooter(ui.lastBody, "ordinary list");
            assertNoSelectionActions(ui.lastBody, "ordinary list");
            List<FakeView> icons = toolbarIcons(activity.toolbar);
            FakeView selectButton = findView(activity.toolbar, "选择");
            FakeView host = (FakeView) ui.lastScroll.parent;
            check(icons.size() == 3 && icons.get(0).imageResource == 101 && icons.get(1).imageResource == 103 && icons.get(2).imageResource == 106
                && "刷新".equals(icons.get(0).contentDescription) && "全部导出".equals(icons.get(1).contentDescription)
                && "删除".equals(icons.get(2).contentDescription) && icons.get(2).visibility == 8
                && selectButton != null && selectButton.visibility == 0, "the list offers selection instead of the detail delete icon");
            for (FakeView icon : icons) {
                FakeLayoutParams params = (FakeLayoutParams) icon.layoutParams;
                check(icon.clickListener instanceof FakeClickListener && (icon == icons.get(2) || icon.visibility == 0)
                    && "androidx.appcompat.widget.Toolbar$LayoutParams".equals(params.className) && params.width == 48 && params.height == 48,
                    "each toolbar icon is clickable and sits in a 48dp Toolbar slot");
            }
            ((FakeClickListener) selectButton.clickListener).run();
            check("已选 0 条".equals(activity.toolbar.text) && selectButton.visibility == 8 && findView(host, "全选").enabled
                && !findView(host, "导出所选").enabled && !findView(host, "删除所选").enabled,
                "selection starts with only select-all enabled");
            controller.back();
            FakeView title = findTextContaining(ui.lastBody, "应用崩溃");
            FakeView row = (FakeView) ((FakeView) ((FakeView) title.parent).parent).parent;
            check(row.longClickListener instanceof FakeClickListener && countClass(row, "android.widget.ImageButton") == 2,
                "a list row keeps its copy and export icons and accepts a long press");
            int renders = ui.renderCount;
            ((FakeClickListener) row.longClickListener).run();
            ui.awaitRenderCount(renders + 1);
            check("已选 1 条".equals(activity.toolbar.text) && icons.get(0).visibility == 8 && icons.get(1).visibility == 8
                && icons.get(2).visibility == 8, "multi-select shows the chosen count and hides the toolbar icons");
            assertSelectionActionOrder(ui.lastBody, false, "one selected log");
            check(countClass(ui.lastBody, "com.google.android.material.checkbox.MaterialCheckBox") == 3
                && countClass(ui.lastBody, "android.widget.ImageButton") == 0
                && findView(host, "全选").enabled && findView(host, "导出所选").enabled && findView(host, "删除所选").enabled,
                "multi-select rows carry checkboxes and the fixed actions are enabled");
            FakeView exportChosen = findView(host, "导出所选");
            FakeView deleteChosen = findView(host, "删除所选");
            check(isThemeColor(exportChosen.textColor, 1, 7) && isThemeColor(exportChosen.backgroundTint, 1, 6)
                && isThemeColor(deleteChosen.textColor, 1, 9) && isThemeColor(deleteChosen.backgroundTint, 1, 8),
                "batch export is the primary action and deletion uses the secondary container");
            int checkedBoxes = 0;
            List<FakeView> views = new ArrayList<FakeView>();
            collectViews(ui.lastBody, views);
            for (FakeView view : views) {
                if (!"com.google.android.material.checkbox.MaterialCheckBox".equals(view.className)) continue;
                check(!view.clickable && !view.focusable, "the checkbox leaves taps to its row");
                if (view.checked) checkedBoxes++;
            }
            check(checkedBoxes == 1, "only the long-pressed log is checked");
            ((FakeClickListener) findView(host, "导出所选").clickListener).run();
            awaitControllerIo(controller);
            check(containsText(host, "请选择本地保存位置") && !findView(host, "全选").enabled
                && !findView(host, "导出所选").enabled && !findView(host, "删除所选").enabled,
                "pending export locks the selection bar");
            controller.onActivityResult(activity, LogPage.EXPORT_REQUEST_CODE, 0, null);
            check(containsText(host, "已取消导出") && findView(host, "全选").enabled
                && findView(host, "导出所选").enabled && findView(host, "删除所选").enabled,
                "cancel restores batch actions without losing the selection");

            renders = ui.renderCount;
            ui.lastScroll.scrollY = 234;
            controller.select(controllerResult(controller).entries.get(1));
            check("已选 2 条".equals(activity.toolbar.text) && findView(host, "全选") != null
                && renders == ui.renderCount && ui.lastScroll.scrollY == 234,
                "selecting another row preserves the list and its scroll position");
            assertSelectionActionOrder(ui.lastBody, false, "two selected logs");

            renders = ui.renderCount;
            ((FakeClickListener) findView(host, "全选").clickListener).run();
            check("已选 3 条".equals(activity.toolbar.text) && findView(host, "取消全选") != null && renders == ui.renderCount,
                "select-all chooses every log and offers to clear them");
            assertSelectionActionOrder(ui.lastBody, true, "all logs selected");
            ((FakeClickListener) findView(host, "删除所选").clickListener).run();
            FakeView dialog = ui.lastDialog;
            check(dialog != null && "删除 3 条日志".equals(dialog.text) && "删除后无法恢复。需要留底可以先导出。".equals(dialog.message)
                && "取消".equals(dialog.negativeText) && "删除".equals(dialog.positiveText) && dialog.showCalls == 1
                && source.deleteCalls == 0, "the delete action opens an AlertDialog confirmation before deleting");
            ((FakeClickListener) dialog.positiveListener).run();
            awaitCondition(ui, "已删除 3 条日志");
            ui.awaitBodyText("暂无日志");
            ui.awaitBodyText(LOG_FOOTER);
            assertNoSelectionActions(ui.lastBody, "empty list");
            check(source.entries.isEmpty() && "本地日志".equals(activity.toolbar.text) && icons.get(0).visibility == 0
                && icons.get(1).visibility == 8 && icons.get(2).visibility == 8 && selectButton.visibility == 8,
                "confirmed deletion empties the list and leaves only the refresh icon");

            LogStore.Entry last = source.add("crash-20261031-030103-003-12.txt", 3000L, body);
            renders = ui.renderCount;
            ((FakeClickListener) icons.get(0).clickListener).run();
            ui.awaitRenderCount(renders + 1);
            ui.awaitBodyText("应用崩溃");
            ui.awaitBodyText(LOG_FOOTER);
            awaitControllerIo(controller);
            FakeView onlyTitle = findTextContaining(ui.lastBody, "应用崩溃");
            FakeView onlyRow = (FakeView) ((FakeView) ((FakeView) onlyTitle.parent).parent).parent;
            renders = ui.renderCount;
            ((FakeClickListener) onlyRow.longClickListener).run();
            ui.awaitRenderCount(renders + 1);
            check("已选 1 条".equals(activity.toolbar.text)
                && countClass(ui.lastBody, "com.google.android.material.checkbox.MaterialCheckBox") == 1,
                "long-pressing the only log selects it with one checkbox");
            assertSelectionActionOrder(ui.lastBody, true, "the only log selected");
            renders = ui.renderCount;
            controller.exitSelection();
            ui.awaitRenderCount(renders + 1);
            assertNoSelectionActions(ui.lastBody, "single log after leaving multi-select");
            check("本地日志".equals(activity.toolbar.text), "leaving multi-select restores the list title");
            controller.select(controllerResult(controller).entries.get(0));
            ui.awaitBodyText("内容预览");
            ui.awaitBodyText("wakeup-noads crash log");
            awaitControllerIo(controller);
            assertNoSelectionActions(ui.lastBody, "detail page");
            check("日志详情".equals(activity.toolbar.text) && icons.get(0).visibility == 8 && icons.get(1).visibility == 8
                && icons.get(2).visibility == 0 && selectButton.visibility == 8, "detail keeps only the delete icon");
            ((FakeClickListener) icons.get(2).clickListener).run();
            check(ui.lastDialog != dialog && "删除 1 条日志".equals(ui.lastDialog.text), "the detail delete icon confirms the open log");
            ((FakeClickListener) ui.lastDialog.positiveListener).run();
            awaitCondition(ui, "已删除 1 条日志");
            ui.awaitBodyText("暂无日志");
            ui.awaitBodyText(LOG_FOOTER);
            assertNoSelectionActions(ui.lastBody, "empty list after detail delete");
            check(!((File) last.handle).exists() && "本地日志".equals(activity.toolbar.text), "deleting from detail returns to the empty list");
            controller.detach();
            check(countClass(activity.toolbar, "android.widget.ImageButton") == 0 && selectButton.parent == null,
                "destroying the page removes all toolbar actions");
        } finally { deleteTree(root); }
    }

    private static void assertLogGroupBeforeFooter(FakeView body, String state) {
        FakeView group = directChildContainingText(body, "应用崩溃");
        FakeView footer = directChildContainingText(body, "保存位置：");
        check(group != null && footer != null && group.parent == body && footer.parent == body
            && body.children.indexOf(group) < body.children.indexOf(footer)
            && countDirectChildrenContainingText(body, "应用崩溃") == 1
            && countDirectChildrenContainingText(body, "保存位置：") == 1,
            state + " keeps one log group before one save-location footer in the body tree");
    }

    private static void assertSelectionActionOrder(FakeView body, boolean allSelected, String state) {
        assertLogGroupBeforeFooter(body, state);
        FakeView scroll = (FakeView) body.parent;
        FakeView host = (FakeView) scroll.parent;
        FakeView actions = directSelectionActionBar(host);
        FakeLayoutParams params = (FakeLayoutParams) scroll.layoutParams;
        String selectAllText = allSelected ? "取消全选" : "全选";
        String otherSelectAllText = allSelected ? "全选" : "取消全选";
        check(host.orientation == 1 && actions != null && actions.parent == host && params.height == 0 && params.weight == 1
            && host.children.indexOf(scroll) < host.children.indexOf(actions)
            && countSelectionActionBars(host) == 1 && countSelectionActionBars(body) == 0,
            state + " puts exactly one fixed bar below a weighted scrolling area");
        check(actions.children.size() == 3 && selectAllText.equals(actions.children.get(0).text),
            state + " keeps the select-all control first");
        check(actions.children.size() == 3 && "导出所选".equals(actions.children.get(1).text)
            && "删除所选".equals(actions.children.get(2).text),
            state + " keeps export and delete after select-all");
        check(countText(host, selectAllText) == 1 && countText(host, otherSelectAllText) == 0
            && countText(host, "导出所选") == 1 && countText(host, "删除所选") == 1,
            state + " renders each selection action exactly once with the current select-all label");
    }

    private static void assertNoSelectionActions(FakeView body, String state) {
        check(countSelectionActionBars((FakeView) ((FakeView) body.parent).parent) == 0 && countText(body, "全选") == 0
            && countText(body, "取消全选") == 0 && countText(body, "导出所选") == 0
            && countText(body, "删除所选") == 0,
            state + " does not render a batch action bar");
    }

    private static FakeView directChildContainingText(FakeView parent, String expected) {
        if (parent == null) return null;
        for (FakeView child : parent.children) if (findTextContaining(child, expected) != null) return child;
        return null;
    }

    private static int countDirectChildrenContainingText(FakeView parent, String expected) {
        int count = 0;
        if (parent != null) for (FakeView child : parent.children) if (findTextContaining(child, expected) != null) count++;
        return count;
    }

    private static FakeView directSelectionActionBar(FakeView body) {
        if (body != null) for (FakeView child : body.children) if (isSelectionActionBar(child)) return child;
        return null;
    }

    private static int countSelectionActionBars(FakeView body) {
        int count = 0;
        if (body != null) for (FakeView child : body.children) if (isSelectionActionBar(child)) count++;
        return count;
    }

    private static boolean isSelectionActionBar(FakeView view) {
        return countText(view, "全选") > 0 || countText(view, "取消全选") > 0
            || countText(view, "导出所选") > 0 || countText(view, "删除所选") > 0;
    }

    private static int countText(FakeView view, String expected) {
        if (view == null) return 0;
        int count = expected.equals(view.text) ? 1 : 0;
        for (FakeView child : view.children) count += countText(child, expected);
        return count;
    }

    private static List<FakeView> toolbarIcons(FakeView toolbar) {
        List<FakeView> icons = new ArrayList<FakeView>();
        for (FakeView child : new ArrayList<FakeView>(toolbar.children)) if ("android.widget.ImageButton".equals(child.className)) icons.add(child);
        return icons;
    }

    private static FakeView findView(FakeView root, String text) {
        if (root == null) return null;
        if (text.equals(root.text)) return root;
        for (FakeView child : new ArrayList<FakeView>(root.children)) {
            FakeView found = findView(child, text);
            if (found != null) return found;
        }
        return null;
    }

    private static void awaitCondition(FakeAndroidUiCalls ui, String toast) throws Exception {
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
        while (!ui.toasts.contains(toast) && System.nanoTime() < deadline) Thread.sleep(10);
        check(ui.toasts.contains(toast), "production toast shown: " + toast);
    }

    private static void testLogSummaryLevelsAndRecords() throws Exception {
        File root = cacheTemp("local-log-summary-");
        try {
            FixtureSource source = new FixtureSource("app", "应用目录", root);
            LogStore.Entry crash = source.add("crash-20261014-010203-004-12.txt", 1L, "wakeup-noads crash log\nthread: main\n");
            LogStore.Entry mixed = source.add("exit-20261014-010204-004-12.txt", 2L, "wakeup-noads exit log\n"
                + "\n== 2026-10-14 08:00:01.000 +0800 EXIT_SELF ==\n[redacted]\n"
                + "\n== 2026-10-14 09:30:02.000 +0800 ANR ==\n[redacted]\n");
            LogStore.Entry nativeCrash = source.add("exit-20261014-010205-004-12.txt", 3L, "wakeup-noads exit log\n"
                + "\n== 2026-10-14 10:00:00.000 +0800 SIGNALED ==\n[redacted]\n"
                + "\n== 2026-10-14 10:05:00.000 +0800 CRASH_NATIVE ==\n[redacted]\n");
            LogStore.Entry systemCrash = source.add("exit-20261014-010206-004-12.txt", 4L, "wakeup-noads exit log\n"
                + "\n== 2026-10-14 11:00:00.000 +0800 CRASH ==\n[redacted]\n");
            LogStore.Entry selfExit = source.add("exit-20261014-010207-004-12.txt", 5L, "wakeup-noads exit log\n"
                + "\n== 2026-10-14 12:00:00.000 +0800 EXIT_SELF ==\n[redacted]\n");
            LogStore.Entry headerless = source.add("exit-20261014-010208-004-12.txt", 6L, "wakeup-noads exit log\n");

            LogStore.Summary crashSummary = LogStore.summarize(crash);
            check("应用崩溃".equals(crashSummary.title) && crashSummary.level == LogStore.LEVEL_ERROR
                && "错误".equals(crashSummary.levelText()) && crashSummary.recordCount() == 1,
                "a Java crash file is one 应用崩溃 error");
            LogStore.Summary mixedSummary = LogStore.summarize(mixed);
            check("应用无响应".equals(mixedSummary.title) && mixedSummary.level == LogStore.LEVEL_WARNING
                && "警告".equals(mixedSummary.levelText()) && mixedSummary.recordCount() == 2
                && "10-14 08:00:01".equals(mixedSummary.records.get(0).time) && "自行退出".equals(mixedSummary.records.get(0).title)
                && "10-14 09:30:02".equals(mixedSummary.records.get(1).time) && "应用无响应".equals(mixedSummary.records.get(1).title),
                "the worst record titles an exit file while every record keeps its own time and title");
            LogStore.Summary nativeSummary = LogStore.summarize(nativeCrash);
            check("底层崩溃".equals(nativeSummary.title) && nativeSummary.level == LogStore.LEVEL_ERROR,
                "a native crash record outranks a system kill");
            LogStore.Summary systemSummary = LogStore.summarize(systemCrash);
            check("应用崩溃（系统记录）".equals(systemSummary.title) && systemSummary.level == LogStore.LEVEL_ERROR
                && systemSummary.recordCount() == 1, "a system CRASH record inside an exit file is marked as a system record");
            LogStore.Summary selfSummary = LogStore.summarize(selfExit);
            check("自行退出".equals(selfSummary.title) && selfSummary.level == LogStore.LEVEL_NORMAL
                && "正常".equals(selfSummary.levelText()), "a self exit is a normal entry");
            LogStore.Summary headerlessSummary = LogStore.summarize(headerless);
            check(headerlessSummary.level == LogStore.LEVEL_WARNING && headerlessSummary.recordCount() == 1,
                "an exit file without readable records falls back to a single warning");
            check("启动失败".equals(LogStore.record("t", "INITIALIZATION_FAILURE").title)
                && LogStore.record("t", "INITIALIZATION_FAILURE").level == LogStore.LEVEL_ERROR
                && "资源占用过高".equals(LogStore.record("t", "EXCESSIVE_RESOURCE_USAGE").title)
                && LogStore.record("t", "EXCESSIVE_RESOURCE_USAGE").level == LogStore.LEVEL_WARNING
                && "被系统终止".equals(LogStore.record("t", "SIGNALED").title)
                && LogStore.record("t", "SIGNALED").level == LogStore.LEVEL_WARNING,
                "every exit reason maps to its fixed title and level");

            LogStore.Result listed = new LogStore(Collections.<LogStore.Source>singletonList(source)).list();
            boolean sawMixed = false;
            for (LogStore.Entry entry : listed.entries) {
                if (entry.fileName.equals(mixed.fileName)) {
                    sawMixed = "应用无响应".equals(entry.summary().title) && entry.summary().recordCount() == 2;
                }
            }
            check(sawMixed, "listing fills each entry summary from its record headers");
        } finally { deleteTree(root); }
    }

    private static void testActivityOwnedBackAndStaleCallbacks() throws Exception {
        File root = cacheTemp("calendar-tab-r4-back-stale-");
        try {
            File external = new File(root, "external"); check(external.mkdirs(), "the back fixture external-files root exists");
            File cache = new File(root, "cache"); check(cache.mkdirs(), "the back fixture cache exists");
            File logs = CrashLog.logDirectory(external); check(logs.mkdirs(), "the back fixture app log folder exists");
            writeUtf8(new File(logs, "crash-20261014-020304-005-13.txt"), "wakeup-noads crash log\nthread: main\n");
            FakePageLaunchCalls launcher = new FakePageLaunchCalls();
            FakeAndroidUiCalls ui = new FakeAndroidUiCalls(3, 32);
            LogPage.setPageLaunchCallsForTest(launcher);
            LogPage.setAndroidUiCallsForTest(ui);
            FakeSettingsActivity first = new FakeSettingsActivity(external, cache, 3, true);
            LogPage.attachActivity(first);
            ui.awaitRenderCount(1);
            FakeClickListener oldToolbarBack = (FakeClickListener) first.toolbar.navigationClickListener;
            LogPage.Controller controller = registeredController(first);
            awaitControllerIo(controller);
            LogStore.Entry entry = controllerResult(controller).entries.get(0);
            controller.select(entry);
            ui.awaitRenderCount(3);
            awaitControllerIo(controller);
            oldToolbarBack.run();
            ui.awaitRenderCount(4);
            check(!controllerState(controller).detail, "the original Toolbar callback returns from detail through Controller.back");

            controller.select(entry);
            ui.awaitRenderCount(6);
            awaitControllerIo(controller);
            check(LogPage.onBackPressed(first), "the API 24–32 Activity bridge consumes system return in log mode");
            ui.awaitRenderCount(7);
            check(!controllerState(controller).detail, "the Activity back bridge returns detail to the log list");
            check(LogPage.onBackPressed(first) && ui.finishCount == 1,
                "list back finishes the log Activity once and returns to the prior host");
            check(LogPage.onBackPressed(first) && ui.finishCount == 1,
                "repeated list back is consumed without finishing the Activity twice");
            LogPage.onDestroy(first);

            FakeSettingsActivity recreated = new FakeSettingsActivity(external, cache, 4, true);
            LogPage.attachActivity(recreated);
            ui.awaitRenderCount(8);
            ui.awaitBodyText(LOG_FOOTER);
            String beforeOldCallback = viewSnapshot(ui.lastBody);
            int beforeOldRenderCount = ui.renderCount;
            oldToolbarBack.run();
            check(ui.renderCount == beforeOldRenderCount && beforeOldCallback.equals(viewSnapshot(ui.lastBody))
                && !controllerState(registeredController(recreated)).detail,
                "a detached old Toolbar callback cannot update or close the new Activity's list instance");
            check(ui.openCount == 2 && !controllerState(registeredController(recreated)).detail,
                "Activity recreation opens one fresh page at the log list without restoring old detail state");
            LogPage.onDestroy(recreated);
        } finally {
            LogPage.setPageLaunchCallsForTest(null);
            LogPage.setAndroidUiCallsForTest(null);
            deleteTree(root);
        }
    }

    private static void testActivityOwnedSafResultAndFailure() throws Exception {
        File root = cacheTemp("calendar-tab-r4-saf-failure-");
        try {
            File external = new File(root, "external"); check(external.mkdirs(), "the SAF fixture external-files root exists");
            File cache = new File(root, "cache"); check(cache.mkdirs(), "the SAF fixture cache exists");
            File logs = CrashLog.logDirectory(external); check(logs.mkdirs(), "the SAF fixture app log folder exists");
            writeUtf8(new File(logs, "crash-20261014-030405-006-14.txt"),
                "wakeup-noads crash log\npackage: io.github.wakeupnoads\nstudent=827361 password=saf-secret\n");

            FakePageLaunchCalls launcher = new FakePageLaunchCalls();
            FakeAndroidUiCalls ui = new FakeAndroidUiCalls(5, 33);
            FakeAndroidCalls calls = new FakeAndroidCalls(); calls.deleteResult = 1;
            LogPage.setPageLaunchCallsForTest(launcher);
            LogPage.setAndroidUiCallsForTest(ui);
            LogPage.setAndroidCallsForTest(calls);
            FakeSettingsActivity activity = new FakeSettingsActivity(external, cache, 5, true);
            LogPage.attachActivity(activity);
            ui.awaitRenderCount(1);
            LogPage.Controller controller = registeredController(activity);
            awaitControllerIo(controller);
            LogStore.Entry entry = controllerResult(controller).entries.get(0);
            FakeOtherActivity otherHost = new FakeOtherActivity(external, cache, 5, true);
            LogPage.onActivityResult(otherHost, LogPage.EXPORT_REQUEST_CODE, LogPage.RESULT_OK,
                new FakeResultIntent(new AndroidFakeUri("content", "content://private/other-host")));
            LogPage.onActivityResult(activity, LogPage.EXPORT_REQUEST_CODE + 1, LogPage.RESULT_OK,
                new FakeResultIntent(new AndroidFakeUri("content", "content://private/other-request")));
            check(calls.openCalls == 0 && calls.activity == null,
                "a different Activity and request code cannot open or consume the current SAF target");

            controller.select(entry);
            ui.awaitRenderCount(3);
            awaitControllerIo(controller);
            controller.exportSelected(cache);
            check(calls.startedLatch.await(5, java.util.concurrent.TimeUnit.SECONDS),
                "the production Controller and AndroidHost reach the injected SAF platform call");
            check(calls.activity == activity && calls.requestCode == 0x6c67
                && "android.intent.action.CREATE_DOCUMENT".equals(calls.intent.action)
                && "android.intent.category.OPENABLE".equals(calls.intent.category)
                && "text/plain".equals(calls.intent.mime)
                && Boolean.TRUE.equals(calls.intent.extras.get("android.intent.extra.LOCAL_ONLY"))
                && calls.intent.extras.get("android.intent.extra.TITLE") instanceof String,
                "the current log Activity receives the existing CREATE_DOCUMENT action, request, MIME and typed extras");
            FakeSettingsActivity wrongSettingsOwner = new FakeSettingsActivity(external, cache, 6, true);
            LogPage.onActivityResult(wrongSettingsOwner, LogPage.EXPORT_REQUEST_CODE, LogPage.RESULT_OK,
                new FakeResultIntent(new AndroidFakeUri("content", "content://private/wrong-owner")));
            check(calls.openCalls == 0, "a second valid log Activity cannot consume the first Activity's session");

            AndroidFakeUri uri = new AndroidFakeUri("content", "content://private/target/path-secret");
            FakeResultIntent result = new FakeResultIntent(uri);
            LogPage.onActivityResult(activity, 0x6c67, LogPage.RESULT_OK, result);
            awaitCondition("the Activity-owned SAF output closes", new Condition() {
                @Override public boolean ready() { return calls.output.closed; }
            });
            check(calls.openCalls == 1 && calls.output.allWritesSafe("saf-secret", "student=827361", "content://private", "path-secret")
                && ui.toasts.contains("导出成功"),
                "the Activity-owned Controller writes only sanitized snapshot bytes and reports fixed success");
            LogPage.onActivityResult(activity, 0x6c67, LogPage.RESULT_OK, result);
            LogPage.onActivityResult(new FakePageFragment(activity), 0x6c67, LogPage.RESULT_OK, result);
            check(calls.openCalls == 1 && calls.output.closeCalls == 1,
                "duplicate and original Mine Fragment callbacks cannot write or close the completed target again");
            LogPage.onDestroy(activity);
            LogPage.onActivityResult(activity, 0x6c67, LogPage.RESULT_OK, result);
            check(calls.openCalls == 1 && ui.backUnregistrations == 1,
                "destroy removes the Activity registry and unregisters the API 33 callback once");

            FakeAndroidUiCalls brokenUi = new FakeAndroidUiCalls(7, 33); brokenUi.failOpen = true;
            LogPage.setAndroidUiCallsForTest(brokenUi);
            FakeSettingsActivity broken = new FakeSettingsActivity(external, cache, 7, true);
            LogPage.attachActivity(broken);
            check(brokenUi.toasts.equals(Collections.singletonList("日志页暂不可用"))
                && brokenUi.finishCount == 1 && brokenUi.openCount == 1
                && brokenUi.toasts.toString().indexOf("view-path-secret") < 0,
                "native page initialization failure exits through the one fixed notice without exposing exception text");
            LogPage.onDestroy(broken);
        } finally {
            LogPage.setPageLaunchCallsForTest(null);
            LogPage.setAndroidUiCallsForTest(null);
            LogPage.setAndroidCallsForTest(null);
            deleteTree(root);
        }
    }

    private static void testActivityOwnedExportStagesSurviveRecreation() throws Exception {
        File root = cacheTemp("calendar-tab-r4-export-recreation-");
        try {
            File external = new File(root, "external"); check(external.mkdirs(), "the export lifecycle external-files root exists");
            File cache = new File(root, "cache"); check(cache.mkdirs(), "the export lifecycle cache exists");
            File logs = CrashLog.logDirectory(external); check(logs.mkdirs(), "the export lifecycle log folder exists");
            writeUtf8(new File(logs, "crash-20261014-040506-007-15.txt"),
                "wakeup-noads crash log\npackage: io.github.wakeupnoads\nstudent=827361 password=lifecycle-secret\n");
            LogPage.setPageLaunchCallsForTest(new FakePageLaunchCalls());

            FakeAndroidCalls waitingCalls = new FakeAndroidCalls(); waitingCalls.deleteResult = 1;
            FakeAndroidUiCalls waitingUi = new FakeAndroidUiCalls(8, 33);
            LogPage.setAndroidCallsForTest(waitingCalls);
            LogPage.setAndroidUiCallsForTest(waitingUi);
            FakeSettingsActivity waitingActivity = new FakeSettingsActivity(external, cache, 8, true);
            LogPage.attachActivity(waitingActivity);
            waitingUi.awaitListRendered();
            LogPage.Controller waitingController = registeredController(waitingActivity);
            awaitControllerIo(waitingController);
            LogStore.Entry entry = controllerResult(waitingController).entries.get(0);
            waitingController.select(entry);
            waitingUi.awaitRenderCount(2);
            awaitControllerIo(waitingController);
            FakeView preview = findTextContaining(waitingUi.lastBody, "wakeup-noads crash log");
            waitingController.exportSelected(cache);
            check(waitingCalls.startedLatch.await(5, java.util.concurrent.TimeUnit.SECONDS),
                "the production Activity enters the SAF waiting phase after creating its snapshot");
            Object waitingSession = activeSession(waitingController);
            File waitingSnapshot = activeSnapshot(waitingSession);
            check("WAITING_RESULT".equals(activeSessionState(waitingSession)) && waitingSnapshot != null && waitingSnapshot.isFile(),
                "the Activity-owned production session is WAITING_RESULT with a retained frozen snapshot");
            check(containsText((FakeView) waitingUi.lastScroll.parent, "请选择本地保存位置")
                && !findView(waitingUi.lastBody, "复制").enabled && !findView(waitingUi.lastBody, "导出").enabled
                && !toolbarIcons(waitingActivity.toolbar).get(2).enabled
                && preview != null && preview == findTextContaining(waitingUi.lastBody, "wakeup-noads crash log"),
                "the picker prompt disables conflicting actions without rebuilding the preview");

            LogPage.onDestroy(waitingActivity);
            FakeAndroidUiCalls waitingRecreatedUi = new FakeAndroidUiCalls(9, 33);
            CountDownLatch bodyCleared = new CountDownLatch(1);
            CountDownLatch resumeRender = new CountDownLatch(1);
            waitingRecreatedUi.afterBodyCleared = () -> {
                bodyCleared.countDown();
                try {
                    check(resumeRender.await(5, java.util.concurrent.TimeUnit.SECONDS),
                        "the test releases the paused fresh list renderer");
                } catch (InterruptedException failure) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(failure);
                }
            };
            LogPage.setAndroidUiCallsForTest(waitingRecreatedUi);
            FakeSettingsActivity waitingRecreated = new FakeSettingsActivity(external, cache, 9, true);
            String clearedSnapshot;
            try {
                LogPage.attachActivity(waitingRecreated);
                check(bodyCleared.await(5, java.util.concurrent.TimeUnit.SECONDS),
                    "the recreated list pauses after clearing the body");
                check(waitingRecreatedUi.renderCount == 1
                    && controllerResult(registeredController(waitingRecreated)).entries.size() == 1
                    && waitingRecreatedUi.listRendered.getCount() == 1,
                    "the list result and render start are visible before the fresh list finishes rendering");
                clearedSnapshot = viewSnapshot(waitingRecreatedUi.lastBody);
            } finally {
                resumeRender.countDown();
            }
            waitingRecreatedUi.awaitListRendered();
            String waitingFreshSnapshot = viewSnapshot(waitingRecreatedUi.lastBody);
            check(!waitingFreshSnapshot.equals(clearedSnapshot),
                "the normal fresh list render changes the snapshot taken after clearing the body");
            int waitingFreshRenderCount = waitingRecreatedUi.renderCount;
            LogPage.onActivityResult(waitingActivity, LogPage.EXPORT_REQUEST_CODE, LogPage.RESULT_OK,
                new FakeResultIntent(new AndroidFakeUri("content", "content://private/waiting-stale")));
            awaitCondition("destroying WAITING_RESULT removes its production snapshot", new Condition() {
                @Override public boolean ready() { return !waitingSnapshot.exists(); }
            });
            check(waitingCalls.openCalls == 0 && viewSnapshot(waitingRecreatedUi.lastBody).equals(waitingFreshSnapshot)
                && waitingRecreatedUi.renderCount == waitingFreshRenderCount && waitingRecreatedUi.finishCount == 0,
                "the stale WAITING_RESULT callback cannot write or change the recreated Activity's fresh list");
            LogPage.onDestroy(waitingRecreated);

            FakeAndroidCalls writingCalls = new FakeAndroidCalls(); writingCalls.deleteResult = 1;
            BlockingOutput writingOutput = new BlockingOutput(); writingCalls.targetOutput = writingOutput;
            FakeAndroidUiCalls writingUi = new FakeAndroidUiCalls(10, 32);
            LogPage.setAndroidCallsForTest(writingCalls);
            LogPage.setAndroidUiCallsForTest(writingUi);
            FakeSettingsActivity writingActivity = new FakeSettingsActivity(external, cache, 10, true);
            LogPage.attachActivity(writingActivity);
            writingUi.awaitListRendered();
            LogPage.Controller writingController = registeredController(writingActivity);
            awaitControllerIo(writingController);
            LogStore.Entry writingEntry = controllerResult(writingController).entries.get(0);
            writingController.select(writingEntry);
            writingUi.awaitRenderCount(2);
            awaitControllerIo(writingController);
            writingController.exportSelected(cache);
            check(writingCalls.startedLatch.await(5, java.util.concurrent.TimeUnit.SECONDS),
                "the second production Activity reaches its SAF waiting phase");
            Object writingSession = activeSession(writingController);
            File writingSnapshot = activeSnapshot(writingSession);
            LogPage.onActivityResult(writingActivity, LogPage.EXPORT_REQUEST_CODE, LogPage.RESULT_OK,
                new FakeResultIntent(new AndroidFakeUri("content", "content://private/writing-target")));
            check(writingOutput.entered.await(5, java.util.concurrent.TimeUnit.SECONDS),
                "the actual Activity result advances the production AndroidHost into a blocked target write");
            check("WRITING".equals(activeSessionState(writingSession)),
                "the production session is observably WRITING while its target stream is active");
            check(containsText((FakeView) writingUi.lastScroll.parent, "正在写入日志…")
                && !containsText(writingUi.lastBody, "正在写入日志…"), "writing progress is outside the preview");
            LogPage.onDestroy(writingActivity);
            FakeAndroidUiCalls writingRecreatedUi = new FakeAndroidUiCalls(11, 33);
            LogPage.setAndroidUiCallsForTest(writingRecreatedUi);
            FakeSettingsActivity writingRecreated = new FakeSettingsActivity(external, cache, 11, true);
            LogPage.attachActivity(writingRecreated);
            writingRecreatedUi.awaitListRendered();
            check(controllerResult(registeredController(writingRecreated)).entries.size() == 1,
                "the WRITING recreation finishes its fresh list read");
            String writingFreshSnapshot = viewSnapshot(writingRecreatedUi.lastBody);
            int writingFreshRenderCount = writingRecreatedUi.renderCount;
            LogPage.onActivityResult(writingActivity, LogPage.EXPORT_REQUEST_CODE, LogPage.RESULT_OK,
                new FakeResultIntent(new AndroidFakeUri("content", "content://private/writing-stale")));
            check(writingOutput.closed.await(5, java.util.concurrent.TimeUnit.SECONDS)
                && writingCalls.deletedLatch.await(5, java.util.concurrent.TimeUnit.SECONDS),
                "destroying WRITING closes the active target stream and deletes the possibly partial target");
            awaitCondition("destroying WRITING removes its production snapshot", new Condition() {
                @Override public boolean ready() { return writingSnapshot != null && !writingSnapshot.exists(); }
            });
            check(writingOutput.closeCalls == 1 && writingCalls.openCalls == 1 && writingCalls.deleteCalls == 1
                && viewSnapshot(writingRecreatedUi.lastBody).equals(writingFreshSnapshot)
                && writingRecreatedUi.renderCount == writingFreshRenderCount
                && writingRecreatedUi.finishCount == 0,
                "the stale WRITING result cannot repeat resource cleanup or change the recreated list");
            LogPage.onDestroy(writingRecreated);

            FakeAndroidCalls finalizingCalls = new FakeAndroidCalls(); finalizingCalls.deleteResult = 1;
            FakeAndroidUiCalls finalizingUi = new FakeAndroidUiCalls(12, 32);
            LogPage.setAndroidCallsForTest(finalizingCalls);
            LogPage.setAndroidUiCallsForTest(finalizingUi);
            FakeSettingsActivity finalizingActivity = new FakeSettingsActivity(external, cache, 12, true);
            LogPage.attachActivity(finalizingActivity);
            finalizingUi.awaitListRendered();
            LogPage.Controller finalizingController = registeredController(finalizingActivity);
            awaitControllerIo(finalizingController);
            LogStore.Entry finalizingEntry = controllerResult(finalizingController).entries.get(0);
            finalizingController.select(finalizingEntry);
            finalizingUi.awaitRenderCount(2);
            awaitControllerIo(finalizingController);
            finalizingController.exportSelected(cache);
            check(finalizingCalls.startedLatch.await(5, java.util.concurrent.TimeUnit.SECONDS),
                "the third production Activity reaches its SAF waiting phase");
            final Object finalizingSession = activeSession(finalizingController);
            final Object finalizingLock = activeSessionLock(finalizingSession);
            final CountDownLatch finalizingLockHeld = new CountDownLatch(1);
            final CountDownLatch releaseFinalizingLock = new CountDownLatch(1);
            final AtomicReference<Throwable> phaseFailure = new AtomicReference<Throwable>();
            final AtomicReference<Throwable> callbackFailure = new AtomicReference<Throwable>();
            final CountDownLatch finalizingEntered = new CountDownLatch(1);
            final CountDownLatch finalizingObserverLocked = new CountDownLatch(1);
            final AtomicReference<String> finalizingObservedState = new AtomicReference<String>();
            // finishSession closes every registered resource right after it publishes FINALIZING, so this
            // resource parks the production thread inside that phase instead of racing to observe it.
            addSessionResource(finalizingSession, new java.io.Closeable() {
                @Override public void close() throws IOException {
                    try { finalizingObservedState.set(activeSessionState(finalizingSession)); }
                    catch (Exception failure) { throw new IOException("finalizing state read failed", failure); }
                    finalizingEntered.countDown();
                    try {
                        if (!finalizingObserverLocked.await(5, java.util.concurrent.TimeUnit.SECONDS)) {
                            throw new IOException("finalizing observer lock timeout");
                        }
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new IOException("finalizing observer wait interrupted", interrupted);
                    }
                }
            });
            final Thread finalizingObserver = new Thread(new Runnable() {
                @Override public void run() {
                    try {
                        if (!finalizingEntered.await(5, java.util.concurrent.TimeUnit.SECONDS)) {
                            throw new IOException("production FINALIZING state was not observed");
                        }
                        if (!"FINALIZING".equals(finalizingObservedState.get())) {
                            throw new IOException("production cleanup ran outside FINALIZING: " + finalizingObservedState.get());
                        }
                        synchronized (finalizingLock) {
                            finalizingLockHeld.countDown();
                            finalizingObserverLocked.countDown();
                            if (!releaseFinalizingLock.await(5, java.util.concurrent.TimeUnit.SECONDS)) {
                                throw new IOException("finalizing test latch timeout");
                            }
                        }
                    } catch (Throwable failure) {
                        phaseFailure.set(failure);
                        finalizingLockHeld.countDown();
                        finalizingObserverLocked.countDown();
                    }
                }
            }, "calendar-tab-r4-finalizing-observer");
            finalizingObserver.setDaemon(true);
            finalizingObserver.start();
            Thread finalizingCallback = new Thread(new Runnable() {
                @Override public void run() {
                    try {
                        LogPage.onActivityResult(finalizingActivity, LogPage.EXPORT_REQUEST_CODE, 0, null);
                    } catch (Throwable failure) { callbackFailure.set(failure); }
                }
            }, "calendar-tab-r4-finalizing-callback");
            finalizingCallback.setDaemon(true);
            finalizingCallback.start();
            Thread finalizingDestroy = null;
            try {
                check(finalizingLockHeld.await(5, java.util.concurrent.TimeUnit.SECONDS) && phaseFailure.get() == null,
                    "the real Activity result enters FINALIZING and the test holds that production phase for lifecycle overlap");

                finalizingDestroy = new Thread(new Runnable() {
                    @Override public void run() { LogPage.onDestroy(finalizingActivity); }
                }, "calendar-tab-r4-finalizing-destroy");
                finalizingDestroy.setDaemon(true);
                finalizingDestroy.start();
                awaitCondition("FINALIZING Activity is removed from the production registry before detach completes", new Condition() {
                    @Override public boolean ready() {
                        try { return !hasRegisteredController(finalizingActivity); }
                        catch (Exception failure) { throw new AssertionError(failure); }
                    }
                });
                FakeAndroidUiCalls finalizingRecreatedUi = new FakeAndroidUiCalls(13, 33);
                LogPage.setAndroidUiCallsForTest(finalizingRecreatedUi);
                FakeSettingsActivity finalizingRecreated = new FakeSettingsActivity(external, cache, 13, true);
                LogPage.attachActivity(finalizingRecreated);
                finalizingRecreatedUi.awaitListRendered();
                check(controllerResult(registeredController(finalizingRecreated)).entries.size() == 1,
                    "the FINALIZING recreation finishes its fresh list read");
                String finalizingFreshSnapshot = viewSnapshot(finalizingRecreatedUi.lastBody);
                int finalizingFreshRenderCount = finalizingRecreatedUi.renderCount;
                LogPage.onActivityResult(finalizingActivity, LogPage.EXPORT_REQUEST_CODE, 0, null);
                check(viewSnapshot(finalizingRecreatedUi.lastBody).equals(finalizingFreshSnapshot)
                    && finalizingRecreatedUi.renderCount == finalizingFreshRenderCount
                    && finalizingRecreatedUi.finishCount == 0,
                    "the production FINALIZING cancellation and old Activity callback do not alter the recreated list");
                LogPage.onDestroy(finalizingRecreated);
            } finally {
                releaseFinalizingLock.countDown();
                finalizingCallback.join(5000L);
                if (finalizingDestroy != null) finalizingDestroy.join(5000L);
                finalizingObserver.join(5000L);
            }
            check(!finalizingCallback.isAlive() && (finalizingDestroy == null || !finalizingDestroy.isAlive())
                && !finalizingObserver.isAlive() && callbackFailure.get() == null && phaseFailure.get() == null,
                "the production finalization and Activity detach both complete once the controlled phase is released");
        } finally {
            LogPage.setPageLaunchCallsForTest(null);
            LogPage.setAndroidUiCallsForTest(null);
            LogPage.setAndroidCallsForTest(null);
            deleteTree(root);
        }
    }

    private static void testDeleteExceptionUsesFixedResidualMessage() throws Exception {
        File root = cacheTemp("calendar-tab-r3-delete-exception-");
        try {
            File directory = new File(root, "logs"); check(directory.mkdirs(), "delete-exception source root is created");
            FixtureSource source = new FixtureSource("app", "应用目录", directory);
            LogStore.Entry entry = source.add("crash-20261012-010813-013-12.txt", 1000L,
                "wakeup-noads crash log\npackage: io.github.wakeupnoads\n");
            LogStore store = new LogStore(Collections.<LogStore.Source>singletonList(source));
            Object owner = new Object(); FakeAndroidCalls calls = new FakeAndroidCalls(); calls.openThrows = false; calls.deleteThrows = true;
            calls.output.failWrite = true;
            ManualHost host = new ManualHost(); host.targetAdapter = new LogPage.AndroidHost(owner, owner, calls);
            LogPage.Controller controller = new LogPage.Controller(owner, store, host);
            readyController(controller, host, entry);
            controller.exportSelected(root); host.runNextIo();
            String sensitiveUri = "content://private/export/path-secret";
            controller.onActivityResult(owner, LogPage.EXPORT_REQUEST_CODE, LogPage.RESULT_OK,
                new AndroidFakeUri("content", sensitiveUri));
            host.runAllIo();
            String residual = "导出失败，可能留下不完整文件，请检查所选位置";
            check(calls.deleteCalls == 1 && residual.equals(last(host.toasts)),
                "production Controller reaches the fixed residual-file message when production AndroidHost deletion throws");
            check(!last(host.toasts).contains(sensitiveUri) && !last(host.toasts).contains("path-secret")
                && !last(host.toasts).contains("content://"),
                "residual-file message does not echo the target URI or path");
            controller.close();

            AtomicInteger inputCloses = new AtomicInteger();
            Object closeOwner = new Object(); FakeAndroidCalls closeCalls = new FakeAndroidCalls();
            closeCalls.output.failClose = true; closeCalls.deleteResult = 1;
            ManualHost suppressedHost = new ManualHost(); suppressedHost.targetAdapter = new LogPage.AndroidHost(closeOwner, closeOwner, closeCalls);
            FaultInput suppressedInput = new FaultInput("sanitized snapshot\n".getBytes("UTF-8"), false, true, inputCloses);
            suppressedHost.snapshotInputOverride = suppressedInput;
            LogPage.Controller suppressed = new LogPage.Controller(closeOwner, store, suppressedHost);
            readyController(suppressed, suppressedHost, entry);
            suppressed.exportSelected(root); suppressedHost.runNextIo();
            suppressed.onActivityResult(closeOwner, LogPage.EXPORT_REQUEST_CODE, LogPage.RESULT_OK,
                new AndroidFakeUri("content", "content://private/export/other-path"));
            suppressedHost.runAllIo();
            check(closeCalls.output.closeCalls == 1 && inputCloses.get() == 1 && closeCalls.deleteCalls == 1
                && closeCalls.output.closeFailure != null && closeCalls.output.closeFailure.getSuppressed().length == 1
                && closeCalls.output.closeFailure.getSuppressed()[0] == suppressedInput.closeFailure
                && "导出失败，源日志未修改".equals(last(suppressedHost.toasts)),
                "the input close exception is actually suppressed under output close, while successful delete keeps the fixed non-residual classification");
            suppressed.close();
        } finally { deleteTree(root); }
    }

    private static void testOrphanCleanupDuringWritingAndCancellation() throws Exception {
        File root = cacheTemp("calendar-tab-r3-orphan-phases-");
        try {
            File cache = new File(root, "cache"); check(cache.mkdirs(), "orphan phase cache directory is created");
            File logs = new File(root, "logs"); check(logs.mkdirs(), "orphan phase log source is created");
            FixtureSource source = new FixtureSource("app", "应用目录", logs);
            LogStore.Entry entry = source.add("crash-20261012-010814-014-12.txt", 1000L,
                "wakeup-noads crash log\npackage: io.github.wakeupnoads\n");
            LogStore store = new LogStore(Collections.<LogStore.Source>singletonList(source));
            Object owner = new Object(); ManualHost host = new ManualHost();
            LogPage.Controller controller = new LogPage.Controller(owner, store, host);
            readyController(controller, host, entry);
            controller.exportSelected(cache); host.runNextIo();
            File[] active = host.cacheFiles(cache);
            check(active.length == 1, "prepared snapshot is registered before the writer starts");
            controller.onActivityResult(owner, LogPage.EXPORT_REQUEST_CODE, LogPage.RESULT_OK, new FakeUri("content"));
            File exportRoot = new File(cache, LogStore.EXPORT_FOLDER);
            File writingOrphan = new File(exportRoot, LogStore.EXPORT_PREFIX + "123e4567-e89b-12d3-a456-426614174010.tmp");
            writeUtf8(writingOrphan, "orphan-writing");
            LogPage.cleanupOrphanSnapshots(cache);
            check(active[0].isFile() && !writingOrphan.exists(),
                "production orphan cleanup during WRITING preserves the active snapshot and deletes an inactive valid orphan");

            controller.close();
            File cancelledOrphan = new File(exportRoot, LogStore.EXPORT_PREFIX + "123e4567-e89b-12d3-a456-426614174011.tmp");
            writeUtf8(cancelledOrphan, "orphan-cancelled");
            LogPage.cleanupOrphanSnapshots(cache);
            check(active[0].isFile() && !cancelledOrphan.exists(),
                "production orphan cleanup during cancelled-session cleanup still preserves the owned snapshot");
            host.runAllIo();
            check(!active[0].exists() && host.cacheFiles(cache).length == 0,
                "once the cancelled writer confirms cleanup, its snapshot is released");
        } finally { deleteTree(root); }
    }

    private static void testExactLimitsAndUtf8Prefix() throws Exception {
        File root = cacheTemp("calendar-tab-r2-limits-");
        try {
            File directory = new File(root, "Download/wakeup-noads"); check(directory.mkdirs(), "limit history source directory is created");
            LogStore.LegacyDownloadSource source = new LogStore.LegacyDownloadSource(directory);
            int[] copySizes = new int[] { 65535, 65536, 65537 };
            String[] copyNames = new String[copySizes.length];
            for (int index = 0; index < copySizes.length; index++) {
                copyNames[index] = "crash-20261012-01061" + index + "-001-12.txt";
                writeBoundarySource(directory, copyNames[index], index + 1L, copySizes[index]);
            }
            int[] previewSizes = new int[] { 262143, 262144, 262145 };
            String[] previewNames = new String[previewSizes.length];
            for (int index = 0; index < previewSizes.length; index++) {
                previewNames[index] = "exit-20261012-01062" + index + "-001-12.txt";
                writeBoundarySource(directory, previewNames[index], 10L - index, previewSizes[index]);
            }
            LogStore store = new LogStore(Collections.<LogStore.Source>singletonList(source));
            int copyMarkerBytes = "\n[truncated]\n".getBytes("UTF-8").length;
            for (int index = 0; index < copySizes.length; index++) {
                LogStore.Entry entry = legacyEntryByName(source, copyNames[index]);
                String expected = exactBoundaryExpected(copySizes[index]);
                LogStore.CopyText copy = store.copyText(entry);
                int actualBytes = copy.text.getBytes("UTF-8").length;
                check(copy.truncated == (copySizes[index] > LogStore.COPY_LIMIT)
                    && actualBytes == Math.min(copySizes[index], LogStore.COPY_LIMIT),
                    "copyText exact boundary " + copySizes[index] + " bytes reports and budgets truncation correctly");
                String expectedCopy = copySizes[index] > LogStore.COPY_LIMIT
                    ? expected.substring(0, LogStore.COPY_LIMIT - copyMarkerBytes) + "\n[truncated]\n" : expected;
                check(expectedCopy.equals(copy.text), "history copy at " + copySizes[index] + " bytes matches an independent B01-safe expected body");
            }
            int previewMarkerBytes = "\n[truncated]\n".getBytes("UTF-8").length;
            LogStore.Entry exportBoundary = null;
            for (int index = 0; index < previewSizes.length; index++) {
                LogStore.Entry entry = legacyEntryByName(source, previewNames[index]);
                String expected = exactBoundaryExpected(previewSizes[index]);
                LogStore.Preview preview = store.preview(entry);
                String expectedPreview = previewSizes[index] > LogStore.PREVIEW_LIMIT
                    ? expected.substring(0, LogStore.PREVIEW_LIMIT) + "\n[truncated]\n" : expected;
                int expectedBytes = previewSizes[index] <= LogStore.PREVIEW_LIMIT
                    ? previewSizes[index] : LogStore.PREVIEW_LIMIT + "\n[truncated]\n".getBytes("UTF-8").length;
                check(preview.truncated == (previewSizes[index] > LogStore.PREVIEW_LIMIT)
                    && preview.text.getBytes("UTF-8").length == expectedBytes && expectedPreview.equals(preview.text),
                    "history preview exact boundary " + previewSizes[index] + " bytes matches its independent B01-safe expected body");
                if (previewSizes[index] == 262145) exportBoundary = entry;
            }

            for (int index : new int[] { 0, 2 }) {
                int size = index == 0 ? copySizes[0] : previewSizes[2];
                String raw = exactBoundaryRaw(size);
                String expected = exactBoundaryExpected(size);
                File automatic = CrashLog.writeAutomaticLog(new File(root, "automatic-" + size),
                    "crash-20261012-010699-001-12.txt", raw);
                check(Arrays.equals(expected.getBytes("UTF-8"), Files.readAllBytes(automatic.toPath())),
                    "complete automatic sink at " + size + " bytes matches the independent B01-safe expected body");
            }
            String largeBoundaryRaw = exactBoundaryRaw(262145);
            RecordingOutput boundaryWrites = new RecordingOutput();
            LogStore.writeSanitizedSnapshot(new ByteArrayInputStream(largeBoundaryRaw.getBytes("UTF-8")), boundaryWrites);
            check(boundaryWrites.allWritesSafe("Alice Example", "Student827361", "827361", "boundary-secret")
                && Arrays.equals(exactBoundaryExpected(262145).getBytes("UTF-8"), boundaryWrites.toByteArray()),
                "each large sink write and its cumulative bytes exclude B01 values and match the independent safe-stack expected body");

            check(exportBoundary != null, "the largest preview-boundary sample exists for full export");
            byte[] sourceBefore = Files.readAllBytes(((File) exportBoundary.handle).toPath());
            String fullExpected = exactBoundaryExpected(262145);
            File snapshot = store.snapshot(exportBoundary, root);
            try {
                check(Arrays.equals(fullExpected.getBytes("UTF-8"), Files.readAllBytes(snapshot.toPath()))
                    && Files.readAllBytes(snapshot.toPath()).length == 262145,
                    "complete history snapshot matches the independent B01-safe 262145-byte output beyond preview/copy limits");
            } finally { LogPage.deleteSnapshotForTest(snapshot); }
            check(Arrays.equals(sourceBefore, Files.readAllBytes(((File) exportBoundary.handle).toPath())),
                "boundary export never changes the source file");

            Object targetOwner = new Object(); ManualHost targetHost = new ManualHost();
            LogPage.Controller targetController = new LogPage.Controller(targetOwner, store, targetHost);
            targetController.present(); targetHost.runAllIo();
            LogStore.Entry listedExportBoundary = null;
            for (LogStore.Entry candidate : lastState(targetHost.states).result.entries) {
                if (exportBoundary.fileName.equals(candidate.fileName)) listedExportBoundary = candidate;
            }
            check(listedExportBoundary != null, "production history listing returns the large export boundary entry");
            targetController.select(listedExportBoundary); targetHost.runAllIo();
            targetController.exportSelected(root); targetHost.runNextIo();
            check(targetController.onActivityResult(targetOwner, LogPage.EXPORT_REQUEST_CODE, LogPage.RESULT_OK, new FakeUri("content")),
                "large history boundary enters the production target-write flow");
            targetHost.runAllIo();
            check(targetHost.target != null && Arrays.equals(fullExpected.getBytes("UTF-8"), targetHost.target.toByteArray())
                && targetHost.target.closeCalls == 1 && targetHost.toasts.contains("导出成功"),
                "full target write above both UI limits equals the independent B01-safe expected bytes and closes once");
            targetController.close();
            check(Arrays.equals(sourceBefore, Files.readAllBytes(((File) exportBoundary.handle).toPath())),
                "large target write leaves the legacy source unchanged");

            java.lang.reflect.Method helper = LogStore.class.getDeclaredMethod("safeUtf8Prefix", byte[].class, int.class);
            helper.setAccessible(true);
            byte[] bytes = "Aé中🙂\r\nZ".getBytes("UTF-8");
            String[] expectedByBudget = new String[] {
                "", "A", "A", "Aé", "Aé", "Aé", "Aé中", "Aé中", "Aé中", "Aé中", "Aé中🙂",
                "Aé中🙂", "Aé中🙂\r\n", "Aé中🙂\r\nZ"
            };
            for (int budget = 0; budget < expectedByBudget.length; budget++) {
                int prefix = ((Integer) helper.invoke(null, bytes, budget)).intValue();
                String actual = new String(bytes, 0, prefix, "UTF-8");
                check(expectedByBudget[budget].equals(actual), "safeUtf8Prefix boundary " + budget + " preserves ASCII/2/3/4-byte and CRLF boundaries");
                check(!actual.contains("\uFFFD"), "safeUtf8Prefix boundary " + budget + " has no replacement character");
            }
            int copyBudget = LogStore.COPY_LIMIT - "\n[truncated]\n".getBytes("UTF-8").length;
            byte[] copyEdge = (repeat('x', copyBudget - 1) + "éQ").getBytes("UTF-8");
            int copyPrefix = ((Integer) helper.invoke(null, copyEdge, copyBudget)).intValue();
            int asciiPrefix = ((Integer) helper.invoke(null, repeat('x', copyBudget + 5).getBytes("UTF-8"), copyBudget)).intValue();
            check(copyPrefix == copyBudget - 1 && asciiPrefix + "\n[truncated]\n".getBytes("UTF-8").length == LogStore.COPY_LIMIT,
                "copy truncation subtracts marker bytes and stays within budget when a multibyte character crosses the boundary");
        } finally { deleteTree(root); }
    }

    private static void writeBoundarySource(File directory, String name, long modified, int outputBytes) throws IOException {
        File file = new File(directory, name);
        writeUtf8(file, exactBoundaryRaw(outputBytes));
        file.setLastModified(modified);
    }

    private static LogStore.Entry legacyEntryByName(LogStore.LegacyDownloadSource source, String fileName) throws Exception {
        LogStore.Scan scan = source.scan();
        for (LogStore.Entry entry : scan.entries) if (fileName.equals(entry.fileName)) return entry;
        throw new AssertionError("legacy source did not accept the expected boundary entry: " + fileName);
    }

    private static String exactBoundaryRaw(int outputBytes) throws IOException {
        String expectedPrefix = exactBoundaryExpectedPrefix();
        int remaining = outputBytes - expectedPrefix.getBytes("UTF-8").length;
        if (remaining < 0) throw new IOException("safe log fixture too small for requested byte count");
        String rawPrefix = "wakeup-noads crash log\nabi: Alice Example\nversion: Student827361 (42)\n"
            + "package: io.github.wakeupnoads\n\tat com.example.Safe.run(Safe.java:12)\n"
            + "student=827361 password=boundary-secret\n";
        StringBuilder builder = new StringBuilder(rawPrefix.length() + remaining);
        builder.append(rawPrefix);
        for (int index = 0; index < remaining; index++) builder.append('\n');
        return builder.toString();
    }

    private static String exactBoundaryExpected(int outputBytes) throws IOException {
        String expectedPrefix = exactBoundaryExpectedPrefix();
        int remaining = outputBytes - expectedPrefix.getBytes("UTF-8").length;
        if (remaining < 0) throw new IOException("safe expected log too small for requested byte count");
        StringBuilder builder = new StringBuilder(outputBytes);
        builder.append(expectedPrefix);
        for (int index = 0; index < remaining; index++) builder.append('\n');
        return builder.toString();
    }

    private static String exactBoundaryExpectedPrefix() {
        return "wakeup-noads crash log\nabi: [redacted]\nversion: [redacted]\n"
            + "package: io.github.wakeupnoads\n\tat com.example.Safe.run(Safe.java:12)\n[redacted]\n";
    }

    private static String repeat(char value, int count) {
        StringBuilder builder = new StringBuilder(count);
        for (int index = 0; index < count; index++) builder.append(value);
        return builder.toString();
    }

    private static void testSnapshotCleanupAndDocumentAdapter() throws Exception {
        File root = cacheTemp("calendar-tab-r2-cleanup-");
        try {
            File cache = new File(root, "cache"); check(cache.mkdirs(), "cacheDir fixture is created");
            File exportRoot = new File(cache, LogStore.EXPORT_FOLDER); check(exportRoot.mkdirs(), "dedicated export root is created");
            String uuid = "123e4567-e89b-12d3-a456-426614174000";
            File orphan = new File(exportRoot, LogStore.EXPORT_PREFIX + uuid + ".tmp"); writeUtf8(orphan, "orphan");
            File invalidName = new File(exportRoot, LogStore.EXPORT_PREFIX + "not-a-uuid.tmp"); writeUtf8(invalidName, "keep");
            File ordinary = new File(exportRoot, "notes.txt"); writeUtf8(ordinary, "keep");
            File nestedDirectory = new File(exportRoot, "nested"); check(nestedDirectory.mkdirs(), "nested invalid location is created");
            File nested = new File(nestedDirectory, LogStore.EXPORT_PREFIX + "123e4567-e89b-12d3-a456-426614174001.tmp"); writeUtf8(nested, "keep");
            File outside = new File(root, LogStore.EXPORT_PREFIX + "123e4567-e89b-12d3-a456-426614174002.tmp"); writeUtf8(outside, "keep");
            LogStore.assertSnapshot(cache, orphan);
            boolean invalidRejected = false, nestedRejected = false;
            try { LogStore.assertSnapshot(cache, invalidName); } catch (IOException expected) { invalidRejected = true; }
            try { LogStore.assertSnapshot(cache, nested); } catch (IOException expected) { nestedRejected = true; }
            check(invalidRejected && nestedRejected, "production snapshot assertions require complete UUID names and the canonical root itself");

            File logs = new File(root, "logs"); check(logs.mkdirs(), "active snapshot source directory is created");
            File sourceLog = new File(logs, "crash-20261012-010701-001-12.txt");
            writeUtf8(sourceLog, "wakeup-noads crash log\npackage: io.github.wakeupnoads\nsource-log-secret\n");
            FixtureSource source = new FixtureSource("app", "应用目录", logs);
            LogStore.Entry entry = source.add("crash-20261012-010701-001-12.txt", 1L,
                "wakeup-noads crash log\npackage: io.github.wakeupnoads\n");
            byte[] sourceLogBeforeCleanup = Files.readAllBytes(sourceLog.toPath());
            LogStore store = new LogStore(Collections.<LogStore.Source>singletonList(source));
            Object ownerA = new Object(), ownerB = new Object();
            ManualHost hostA = new ManualHost(), hostB = new ManualHost();
            LogPage.Controller controllerA = new LogPage.Controller(ownerA, store, hostA);
            LogPage.Controller controllerB = new LogPage.Controller(ownerB, store, hostB);
            readyController(controllerA, hostA, entry); readyController(controllerB, hostB, entry);
            controllerA.exportSelected(cache); hostA.runNextIo();
            controllerB.exportSelected(cache); hostB.runNextIo();
            check(countNamed(exportRoot, "wakeup-noads-log-export-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.tmp") == 3,
                "two different fragment sessions hold distinct active snapshots beside the orphan");
            LogPage.cleanupOrphanSnapshots(cache);
            check(!orphan.exists() && invalidName.exists() && ordinary.exists() && nested.exists() && outside.exists()
                && countNamed(exportRoot, "wakeup-noads-log-export-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.tmp") == 2,
                "orphan cleanup removes only a valid UUID file in its own root and preserves active/cross-host/ordinary/outside files");
            check(sourceLog.isFile() && Arrays.equals(sourceLogBeforeCleanup, Files.readAllBytes(sourceLog.toPath())),
                "snapshot cleanup leaves the source log file and its bytes untouched");
            controllerA.onActivityResult(ownerA, LogPage.EXPORT_REQUEST_CODE, 0, null);
            controllerB.onActivityResult(ownerB, LogPage.EXPORT_REQUEST_CODE, 0, null);
            check(countNamed(exportRoot, "wakeup-noads-log-export-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.tmp") == 0,
                "ending each active session removes its own snapshot after cleanup confirmation");
            controllerA.close(); controllerB.close();

            final File escapedTarget = new File(exportRoot, LogStore.EXPORT_PREFIX + "123e4567-e89b-12d3-a456-426614174003.tmp");
            writeUtf8(escapedTarget, "protected");
            LogStore.CanonicalPaths escaping = new LogStore.CanonicalPaths() {
                @Override public String canonicalPath(File file) throws IOException {
                    if (file.equals(cache)) return "D:\\trusted\\cache";
                    if (file.equals(exportRoot) || file.equals(escapedTarget.getParentFile())) return "D:\\outside\\export";
                    if (file.equals(escapedTarget)) return "D:\\outside\\export\\" + escapedTarget.getName();
                    return file.getCanonicalPath();
                }
            };
            boolean escapedRootRejected = false;
            try { LogStore.assertSnapshot(cache, escapedTarget, escaping); } catch (IOException expected) { escapedRootRejected = true; }
            check(escapedRootRejected && !LogPage.deleteSnapshotForTest(cache, escapedTarget, escaping) && escapedTarget.exists(),
                "canonical export-root escape is rejected by assertion and deletion without removing the file");
            LogPage.cleanupOrphanSnapshots(cache, escaping);
            check(escapedTarget.exists(), "cleanup with an escaped canonical export root leaves all files untouched");

            final Object activity = new Object(), uri = new Object();
            FakeAndroidCalls calls = new FakeAndroidCalls();
            LogPage.AndroidHost androidHost = new LogPage.AndroidHost(activity, activity, calls);
            androidHost.launchDocument("wakeup-noads-crash.txt", LogPage.EXPORT_REQUEST_CODE);
            check("android.intent.action.CREATE_DOCUMENT".equals(calls.intent.action)
                && "android.intent.category.OPENABLE".equals(calls.intent.category)
                && "text/plain".equals(calls.intent.mime)
                && "wakeup-noads-crash.txt".equals(calls.intent.extras.get("android.intent.extra.TITLE"))
                && Boolean.TRUE.equals(calls.intent.extras.get("android.intent.extra.LOCAL_ONLY"))
                && calls.activity == activity && calls.startedIntent == calls.intent
                && calls.requestCode == 0x6c67,
                "production AndroidHost.launchDocument builds and starts the same Intent with exact action/category/MIME/typed extras/request/current Activity owner");
            check(androidHost.openTarget(uri) == calls.output && calls.openedUri == uri,
                "production AndroidHost target adapter calls the injected platform with the selected URI");
            calls.deleteResult = 0;
            check(!androidHost.deleteTargetChecked(uri), "resolver delete count zero is classified as cleanup failure");
            calls.deleteResult = 1;
            check(androidHost.deleteTargetChecked(uri), "resolver delete count greater than zero is classified as cleanup success");
            calls.deleteThrows = true;
            boolean deleteThrew = false;
            try { androidHost.deleteTargetChecked(uri); } catch (IOException expected) { deleteThrew = true; }
            check(deleteThrew, "resolver delete exceptions propagate through the production adapter");
        } finally { deleteTree(root); }
    }

    private static void readyController(LogPage.Controller controller, ManualHost host, LogStore.Entry entry) {
        controller.present(); host.runAllIo(); controller.select(entry); host.runAllIo();
    }

    private static LogPage.Controller registeredController(Object activity) throws Exception {
        java.lang.reflect.Field field = LogPage.class.getDeclaredField("CONTROLLERS");
        field.setAccessible(true);
        @SuppressWarnings("unchecked") Map<Object, LogPage.Controller> controllers = (Map<Object, LogPage.Controller>) field.get(null);
        LogPage.Controller controller = controllers.get(activity);
        check(controller != null, "the production Activity registry owns the attached Controller");
        return controller;
    }

    private static LogPage.AndroidHost registeredHost(Object activity) throws Exception {
        LogPage.Controller controller = registeredController(activity);
        return androidHost(controller);
    }

    // Without an Android Looper the host completes postMain on its I/O thread. A body clear is only the start of a render.
    private static void awaitControllerIo(LogPage.Controller controller) throws Exception {
        CountDownLatch complete = new CountDownLatch(1);
        androidHost(controller).executeIo(complete::countDown);
        check(complete.await(5, java.util.concurrent.TimeUnit.SECONDS), "the queued controller render finished");
    }

    private static LogPage.AndroidHost androidHost(LogPage.Controller controller) throws Exception {
        java.lang.reflect.Field field = LogPage.Controller.class.getDeclaredField("host");
        field.setAccessible(true);
        return (LogPage.AndroidHost) field.get(controller);
    }

    private static LogPage.Controller startNativeController(FakeSettingsActivity activity, LogStore store,
                                                             FakeAndroidUiCalls ui) throws Exception {
        LogPage.AndroidHost host = new LogPage.AndroidHost(activity, activity, new FakeAndroidCalls(), ui);
        LogPage.Controller controller = new LogPage.Controller(activity, store, host);
        java.lang.reflect.Field field = LogPage.AndroidHost.class.getDeclaredField("controller");
        field.setAccessible(true);
        field.set(host, controller);
        controller.present();
        return controller;
    }

    private static LogStore.Result controllerResult(LogPage.Controller controller) throws Exception {
        java.lang.reflect.Field field = LogPage.Controller.class.getDeclaredField("result");
        field.setAccessible(true);
        return (LogStore.Result) field.get(controller);
    }

    private static LogPage.PageState controllerState(LogPage.Controller controller) throws Exception {
        java.lang.reflect.Field[] fields = LogPage.Controller.class.getDeclaredFields();
        java.lang.reflect.Field resultField = LogPage.Controller.class.getDeclaredField("result");
        resultField.setAccessible(true);
        java.lang.reflect.Field selectedField = LogPage.Controller.class.getDeclaredField("selected");
        selectedField.setAccessible(true);
        java.lang.reflect.Field previewField = LogPage.Controller.class.getDeclaredField("preview");
        previewField.setAccessible(true);
        java.lang.reflect.Field detailField = LogPage.Controller.class.getDeclaredField("detail");
        detailField.setAccessible(true);
        java.lang.reflect.Field exportPendingField = LogPage.Controller.class.getDeclaredField("session");
        exportPendingField.setAccessible(true);
        java.lang.reflect.Field messageField = LogPage.Controller.class.getDeclaredField("message");
        messageField.setAccessible(true);
        Object session = exportPendingField.get(controller);
        boolean busy = session != null && !activeSessionFinalized(session);
        return new LogPage.PageState((LogStore.Result) resultField.get(controller),
            (LogStore.Entry) selectedField.get(controller), (String) previewField.get(controller),
            detailField.getBoolean(controller), busy, (String) messageField.get(controller));
    }

    private static boolean activeSessionFinalized(Object session) throws Exception {
        java.lang.reflect.Field field = session.getClass().getDeclaredField("finalized");
        field.setAccessible(true);
        return field.getBoolean(session);
    }

    private static final String LOG_FOOTER = "保存位置：Android/data/io.github.wakeupnoads/files/" + CrashLog.LOG_DIRECTORY + "/";

    private static boolean containsText(FakeView root, String expected) {
        if (root == null) return false;
        if (root.text != null && root.text.contains(expected)) return true;
        for (FakeView child : new ArrayList<FakeView>(root.children)) if (containsText(child, expected)) return true;
        return false;
    }

    private static FakeView findTextContaining(FakeView root, String expected) {
        if (root == null) return null;
        if ("android.widget.TextView".equals(root.className) && root.text != null && root.text.contains(expected)) return root;
        for (FakeView child : new ArrayList<FakeView>(root.children)) {
            FakeView found = findTextContaining(child, expected);
            if (found != null) return found;
        }
        return null;
    }

    private static int countClass(FakeView root, String className) {
        if (root == null) return 0;
        int count = className.equals(root.className) ? 1 : 0;
        for (FakeView child : new ArrayList<FakeView>(root.children)) count += countClass(child, className);
        return count;
    }

    private static FakeView toolbarRefreshButton(FakeView toolbar) {
        FakeView found = null;
        for (FakeView child : new ArrayList<FakeView>(toolbar.children)) {
            if (!"android.widget.ImageButton".equals(child.className) || child.imageResource != 101) continue;
            check(found == null, "the toolbar carries at most one refresh icon");
            check(child.imageResource == 101 && child.layoutParams instanceof FakeLayoutParams
                && "androidx.appcompat.widget.Toolbar$LayoutParams".equals(((FakeLayoutParams) child.layoutParams).className)
                && ((FakeLayoutParams) child.layoutParams).width == 48 && ((FakeLayoutParams) child.layoutParams).height == 48,
                "the toolbar refresh icon uses the baseline refresh drawable and a 48dp Toolbar slot");
            found = child;
        }
        return found;
    }

    private static void collectViews(FakeView root, List<FakeView> output) {
        if (root == null) return;
        output.add(root);
        for (FakeView child : new ArrayList<FakeView>(root.children)) collectViews(child, output);
    }

    private static boolean isSecondaryLogText(String value) {
        return value.startsWith("正在") || value.startsWith("日志已消失") || value.startsWith("保存位置：")
            || value.startsWith("预览已截断") || value.equals("内容预览") || value.equals(LogPage.EMPTY_HINT)
            || value.contains(" · ") || value.equals("类型") || value.equals("记录") || value.equals("时间")
            || value.equals("来源") || value.equals("文件");
    }

    private static boolean isThemeColor(Object value, int themeId, int attribute) {
        return value instanceof FakeColorStateList && ((FakeColorStateList) value).attributeId == attribute
            && ((FakeColorStateList) value).color == expectedThemeColor(themeId, attribute);
    }

    private static boolean isLevelColor(Object value) {
        // Both fixture themes use dark backgrounds, so tags and warnings take the dark-theme palette.
        return Integer.valueOf(0xfff28b82).equals(value) || Integer.valueOf(0xfffdd663).equals(value)
            || Integer.valueOf(0xff81c995).equals(value);
    }

    private static boolean verifyRenderedTheme(FakeView body, int themeId) {
        if (body == null || body.parent == null) return false;
        FakeView scroll = (FakeView) body.parent;
        if (scroll.backgroundColor != expectedThemeColor(themeId, 1)) return false;
        List<FakeView> views = new ArrayList<FakeView>();
        collectViews(body, views);
        boolean sawText = false;
        for (FakeView view : views) {
            if ("android.widget.TextView".equals(view.className)) {
                sawText = true;
                if (view.textColor instanceof Integer) {
                    if (!isLevelColor(view.textColor)) return false;
                    if (view.background instanceof FakeView) {
                        FakeView shape = (FakeView) view.background;
                        int color = ((Integer) view.textColor).intValue();
                        if (!"android.graphics.drawable.GradientDrawable".equals(shape.className)
                            || shape.color != ((color & 0x00ffffff) | 0x29000000) || shape.cornerRadius <= 0) return false;
                    }
                    continue;
                }
                int attribute = isSecondaryLogText(view.text == null ? "" : view.text) ? 4 : 3;
                if (!isThemeColor(view.textColor, themeId, attribute)) return false;
            } else if ("com.google.android.material.button.MaterialButton".equals(view.className)) {
                boolean tonal = isThemeColor(view.textColor, themeId, 9) && isThemeColor(view.backgroundTint, themeId, 8);
                boolean filled = isThemeColor(view.textColor, themeId, 7) && isThemeColor(view.backgroundTint, themeId, 6);
                if (!("复制".equals(view.text) ? tonal : "导出".equals(view.text) && filled)) return false;
            } else if ("com.google.android.material.card.MaterialCardView".equals(view.className)) {
                if (!isThemeColor(view.cardBackgroundColor, themeId, 2) || view.radius != 16.0f
                    || view.cardElevation != 0.0f || view.strokeWidth != 0) return false;
            } else if ("android.widget.ImageButton".equals(view.className)) {
                if (!(isThemeColor(view.imageTint, themeId, 3) || isThemeColor(view.imageTint, themeId, 4))
                    || !(view.background instanceof FakeView) || view.imageResource == 0) return false;
            } else if ("android.widget.ImageView".equals(view.className)) {
                if (view.imageResource == 0 || !(isThemeColor(view.imageTint, themeId, 4)
                    || Integer.valueOf(0xfffdd663).equals(Integer.valueOf(view.colorFilter)))) return false;
            } else if ("android.view.View".equals(view.className)
                && view.backgroundColor != expectedThemeColor(themeId, 5)) return false;
        }
        return sawText;
    }

    private static boolean verifyRenderedControlContracts(FakeView body) {
        List<FakeView> views = new ArrayList<FakeView>();
        collectViews(body, views);
        boolean sawText = false;
        for (FakeView view : views) {
            if (!(view.layoutParams instanceof FakeLayoutParams)) continue;
            FakeLayoutParams params = (FakeLayoutParams) view.layoutParams;
            if ("android.widget.TextView".equals(view.className)) {
                sawText = true;
                if (view.textSizeUnit != 2 || params.height != -2 || view.singleLineCalls != 0 || view.maxLinesCalls != 0) return false;
            }
            if ("com.google.android.material.button.MaterialButton".equals(view.className)) {
                if (view.textSizeUnit != 2 || params.height != -2 || view.minimumHeight < 48
                    || view.singleLineCalls != 0 || view.maxLinesCalls != 0) return false;
            }
            if ("android.widget.ImageButton".equals(view.className) && (params.width < 48 || params.height < 48)) return false;
        }
        return sawText;
    }

    private static String viewSnapshot(FakeView root) {
        StringBuilder result = new StringBuilder();
        appendSnapshot(root, result);
        return result.toString();
    }

    private static void appendSnapshot(FakeView view, StringBuilder result) {
        if (view == null) return;
        result.append(view.className).append('|').append(view.text).append('|').append(view.backgroundColor).append(';');
        for (FakeView child : new ArrayList<FakeView>(view.children)) appendSnapshot(child, result);
    }

    private static Object activeSession(LogPage.Controller controller) throws Exception {
        java.lang.reflect.Field field = LogPage.Controller.class.getDeclaredField("session");
        field.setAccessible(true);
        Object value = field.get(controller);
        check(value != null, "the production Controller owns the active export session");
        return value;
    }

    private static String activeSessionState(Object session) throws Exception {
        java.lang.reflect.Field field = session.getClass().getDeclaredField("state");
        field.setAccessible(true);
        Object value = field.get(session);
        return value == null ? "" : value.toString();
    }

    private static File activeSnapshot(Object session) throws Exception {
        java.lang.reflect.Field field = session.getClass().getDeclaredField("snapshot");
        field.setAccessible(true);
        return (File) field.get(session);
    }

    private static Object activeSessionLock(Object session) throws Exception {
        java.lang.reflect.Field field = session.getClass().getDeclaredField("lock");
        field.setAccessible(true);
        return field.get(session);
    }

    private static void addSessionResource(Object session, java.io.Closeable stream) throws Exception {
        Class<?> resourceType = Class.forName(LogPage.class.getName() + "$ManagedResource");
        java.lang.reflect.Constructor<?> constructor = resourceType.getDeclaredConstructor(java.io.Closeable.class);
        constructor.setAccessible(true);
        java.lang.reflect.Method add = session.getClass().getDeclaredMethod("addResource", resourceType);
        add.setAccessible(true);
        add.invoke(session, constructor.newInstance(stream));
    }

    private static boolean hasRegisteredController(Object activity) throws Exception {
        java.lang.reflect.Field lockField = LogPage.class.getDeclaredField("LOCK");
        java.lang.reflect.Field controllersField = LogPage.class.getDeclaredField("CONTROLLERS");
        lockField.setAccessible(true);
        controllersField.setAccessible(true);
        @SuppressWarnings("unchecked") Map<Object, LogPage.Controller> controllers =
            (Map<Object, LogPage.Controller>) controllersField.get(null);
        synchronized (lockField.get(null)) { return controllers.containsKey(activity); }
    }

    private interface Condition { boolean ready(); }

    private static void awaitCondition(String label, Condition condition) throws Exception {
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
        while (!condition.ready() && System.nanoTime() < deadline) Thread.sleep(10L);
        check(condition.ready(), label);
    }

    private static String last(List<String> values) { return values.isEmpty() ? "" : values.get(values.size() - 1); }
    private static LogPage.PageState lastState(List<LogPage.PageState> values) { return values.isEmpty() ? null : values.get(values.size() - 1); }
    private static int countText(List<String> values, String expected) {
        int count = 0;
        for (String value : values) if (expected.equals(value)) count++;
        return count;
    }
    private static int countStateMessage(List<LogPage.PageState> values, String expected) {
        int count = 0;
        for (LogPage.PageState value : values) if (expected.equals(value.message)) count++;
        return count;
    }

    private static File cacheTemp(String prefix) throws IOException {
        File cache = new File("tools/_cache").getCanonicalFile();
        if (!cache.isDirectory() && !cache.mkdirs() && !cache.isDirectory()) throw new IOException("project test cache unavailable");
        return Files.createTempDirectory(cache.toPath(), prefix).toFile().getCanonicalFile();
    }

    private static void writeUtf8(File file, String text) throws IOException {
        File parent = file.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory()) throw new IOException("fixture parent unavailable");
        Files.write(file.toPath(), text.getBytes("UTF-8"));
    }

    private static int countNamed(File directory, String pattern) {
        File[] files = directory.listFiles();
        if (files == null) return 0;
        int count = 0;
        for (File file : files) if (file.getName().matches(pattern)) count++;
        return count;
    }

    private static void deleteTree(File file) throws IOException {
        if (file == null || !file.exists()) return;
        File cache = new File("tools/_cache").getCanonicalFile();
        String root = cache.getCanonicalPath();
        String target = file.getCanonicalPath();
        if (!target.startsWith(root + File.separator)) throw new AssertionError("refusing to delete outside tools/_cache: " + target);
        File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteTree(child);
        if (!file.delete() && file.exists()) throw new AssertionError("could not delete test cache path");
    }

    private static class FixtureSource implements LogStore.Source {
        final String key;
        final String label;
        final File root;
        final List<LogStore.Entry> entries = new ArrayList<LogStore.Entry>();
        int closedInputs, deleteCalls;
        boolean deletable;
        Throwable scanFailure;
        String unavailableMessage;
        FixtureSource(String key, String label, File root) { this.key = key; this.label = label; this.root = root; }
        @Override public String key() { return key; }
        @Override public String label() { return label; }
        @Override public LogStore.Scan scan() throws Exception {
            if (scanFailure != null) throw new IOException("wrapped /private/alice?token=source-secret", scanFailure);
            if (unavailableMessage != null) return LogStore.Scan.unavailable(unavailableMessage);
            return LogStore.Scan.readable(new ArrayList<LogStore.Entry>(entries));
        }
        @Override public InputStream open(LogStore.Entry entry) throws Exception {
            final InputStream file = new java.io.FileInputStream((File) entry.handle);
            return new FilterInputStream(file) {
                @Override public void close() throws IOException { try { super.close(); } finally { closedInputs++; } }
            };
        }
        @Override public boolean delete(LogStore.Entry entry) throws Exception {
            deleteCalls++;
            if (!deletable || !entries.contains(entry)) return false;
            if (!((File) entry.handle).delete()) return false;
            entries.remove(entry); return true;
        }
        LogStore.Entry add(String name, long modified, String content) throws IOException { return addAt(root, name, modified, content); }
        LogStore.Entry addOutside(String name, long modified, String content, File outside) throws IOException { return addAt(outside, name, modified, content); }
        private LogStore.Entry addAt(File parent, String name, long modified, String content) throws IOException {
            if (!parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory()) throw new IOException("fixture directory unavailable");
            File file = new File(parent, name); Files.write(file.toPath(), content.getBytes("UTF-8")); file.setLastModified(modified);
            File boundary = "legacy-download".equals(key) ? root : root;
            String owner = "legacy-download".equals(key) ? LogStore.PACKAGE_NAME : LogStore.PACKAGE_NAME;
            String relative = "legacy-download".equals(key) ? "Download/wakeup-noads" : CrashLog.LOG_DIRECTORY;
            LogStore.Entry entry = new LogStore.Entry(key + ":" + file.getCanonicalPath(), key,
                "legacy-download".equals(key) ? "历史 Download" : "应用目录", name, modified, this, file,
                boundary, owner, relative, null);
            entries.add(entry); return entry;
        }
    }

    private static final class CountingFixtureSource extends FixtureSource {
        int openCalls;
        CountingFixtureSource(String key, String label, File root) { super(key, label, root); }
        @Override public InputStream open(LogStore.Entry entry) throws Exception {
            openCalls++;
            return super.open(entry);
        }
    }

    private static final class MergeFaultSource extends FixtureSource {
        final Map<String, String> faultModes = new LinkedHashMap<String, String>();
        final Map<String, AtomicInteger> closeCounts = new LinkedHashMap<String, AtomicInteger>();
        int openCalls;
        MergeFaultSource(String key, String label, File root) { super(key, label, root); }
        void configureFault(LogStore.Entry entry, String mode, AtomicInteger closeCount) {
            faultModes.put(entry.fileName, mode);
            if (closeCount != null) closeCounts.put(entry.fileName, closeCount);
        }
        @Override public InputStream open(LogStore.Entry entry) throws Exception {
            openCalls++;
            String mode = faultModes.get(entry.fileName);
            if ("open".equals(mode)) throw new IOException("source-open-secret");
            if ("null".equals(mode)) return null;
            if ("read".equals(mode) || "close".equals(mode)) {
                byte[] bytes = Files.readAllBytes(((File) entry.handle).toPath());
                return new FaultInput(bytes, "read".equals(mode), "close".equals(mode), closeCounts.get(entry.fileName));
            }
            return super.open(entry);
        }
    }

    private static final class FaultingSnapshotOutputFactory implements LogStore.OutputFactory {
        private final String point;
        private final boolean failOnceAcrossFactory;
        final String failureMessage;
        int openCalls, closeCalls, failureCount, placeholderWrites;

        FaultingSnapshotOutputFactory(String point, boolean failOnceAcrossFactory) {
            this.point = point;
            this.failOnceAcrossFactory = failOnceAcrossFactory;
            this.failureMessage = "snapshot-output-" + point + "-failure";
        }

        @Override public OutputStream open(File file) throws Exception {
            openCalls++;
            return new java.io.FilterOutputStream(new java.io.FileOutputStream(file)) {
                boolean failed;
                boolean bodyFlushed;

                private boolean shouldFail() {
                    if (failed || (failOnceAcrossFactory && failureCount > 0)) return false;
                    failed = true;
                    failureCount++;
                    return true;
                }

                private boolean matches(String text) {
                    if ("title".equals(point)) return text.startsWith("===== ");
                    if ("separator".equals(point)) return bodyFlushed && "\n".equals(text);
                    return "body".equals(point) && text.contains("pid:");
                }

                private void writeChecked(byte[] bytes, int offset, int length) throws IOException {
                    String text = new String(bytes, offset, length, Charset.forName("UTF-8"));
                    if (text.contains("[该日志已消失或不可读取]")) placeholderWrites++;
                    if (matches(text) && shouldFail()) throw new IOException(failureMessage);
                    out.write(bytes, offset, length);
                }

                @Override public void write(int value) throws IOException {
                    byte[] one = new byte[] { (byte) value };
                    writeChecked(one, 0, one.length);
                }

                @Override public void write(byte[] bytes, int offset, int length) throws IOException {
                    writeChecked(bytes, offset, length);
                }

                @Override public void flush() throws IOException {
                    if ("flush".equals(point) && shouldFail()) throw new IOException(failureMessage);
                    out.flush();
                    bodyFlushed = true;
                }

                @Override public void close() throws IOException {
                    closeCalls++;
                    IOException closeFailure = null;
                    try { out.close(); }
                    catch (IOException failure) { closeFailure = failure; }
                    if ("close".equals(point) && shouldFail()) {
                        IOException injected = new IOException(failureMessage);
                        if (closeFailure != null) injected.addSuppressed(closeFailure);
                        throw injected;
                    }
                    if (closeFailure != null) throw closeFailure;
                }
            };
        }
    }

    private static final class FakeMediaPlatform implements LogStore.MediaPlatform {
        final Object collection = new Object();
        FakeMediaCursor cursor;
        String[] projection;
        String selection;
        String[] arguments;
        String sortOrder;
        Object lastCollection;
        IOException queryFailure;
        boolean returnNullCursor;
        int collectionCalls, queryCalls, openCalls, deleteRows = 1;
        Object openedUri;
        final List<Object> deletedUris = new ArrayList<Object>();
        @Override public int delete(Object context, Object uri) { deletedUris.add(uri); return deleteRows; }
        @Override public Object downloadsCollection() { collectionCalls++; return collection; }
        @Override public LogStore.MediaCursor query(Object context, Object collection, String[] projection, String selection,
                                                     String[] arguments, String sortOrder) throws Exception {
            queryCalls++; this.lastCollection = collection; this.projection = projection.clone(); this.selection = selection;
            this.arguments = arguments.clone(); this.sortOrder = sortOrder;
            if (queryFailure != null) throw queryFailure;
            return returnNullCursor ? null : cursor;
        }
        @Override public Object withAppendedId(Object collection, long id) {
            if (collection != this.collection) throw new AssertionError("scan changed collection identity");
            return "content://downloads/" + id;
        }
        @Override public InputStream open(Object context, Object uri) {
            openCalls++; openedUri = uri;
            return new ByteArrayInputStream("wakeup-noads crash log\n".getBytes(Charset.forName("UTF-8")));
        }
    }

    private static final class FakeMediaCursor implements LogStore.MediaCursor {
        final String[] columns;
        final Object[][] rows;
        int row = -1;
        int closeCalls;
        boolean failMove, failClose;
        String missingColumn;
        FakeMediaCursor(String[] columns, Object[][] rows) { this.columns = columns; this.rows = rows; }
        static FakeMediaCursor empty() {
            return new FakeMediaCursor(new String[] { "_id", "_display_name", "relative_path", "owner_package_name", "date_modified" }, new Object[0][]);
        }
        @Override public int getColumnIndex(String name) {
            if (name.equals(missingColumn)) return -1;
            for (int index = 0; index < columns.length; index++) if (name.equals(columns[index])) return index;
            return -1;
        }
        @Override public boolean moveToNext() throws Exception {
            if (failMove) throw new IOException("cursor-iteration-secret");
            row++; return row < rows.length;
        }
        @Override public String getString(int index) { return (String) rows[row][index]; }
        @Override public long getLong(int index) { return ((Number) rows[row][index]).longValue(); }
        @Override public void close() throws Exception { closeCalls++; if (failClose) throw new IOException("cursor-close-secret"); }
    }

    public static class FakeActivityBase {
        final File externalFiles;
        final File cache;
        final int themeId;
        public FakeExplicitIntent intent;
        CharSequence title;
        int finishCalls;
        int factoryCalls, supportActionBarCalls;
        final FakeView coordinator = new FakeView("androidx.coordinatorlayout.widget.CoordinatorLayout");
        final FakeView appBar = new FakeView("com.google.android.material.appbar.AppBarLayout");
        final FakeView toolbar = new FakeView("com.google.android.material.appbar.MaterialToolbar");
        final FakeView recycler = new FakeView("androidx.recyclerview.widget.RecyclerView");
        FakeActivityBase(File externalFiles, File cache, int themeId, boolean logMode) {
            this.externalFiles = externalFiles; this.cache = cache; this.themeId = themeId;
            intent = new FakeExplicitIntent(null, FakeSettingsActivity.class);
            if (logMode) intent.extras.put("wakeup_noads_log_page", Boolean.TRUE);
            FakeLayoutParams toolbarLayout = new FakeLayoutParams("com.google.android.material.appbar.AppBarLayout$LayoutParams", -1, -2, 0);
            toolbarLayout.scrollFlags = 3;
            appBar.addView(toolbar, toolbarLayout);
            coordinator.addView(appBar, new FakeLayoutParams("androidx.coordinatorlayout.widget.CoordinatorLayout$LayoutParams", -1, -2, 0));
            FakeLayoutParams original = new FakeLayoutParams("androidx.coordinatorlayout.widget.CoordinatorLayout$LayoutParams", -1, -1, 0);
            original.behavior = new Object();
            recycler.setLayoutParams(original);
            coordinator.addView(recycler, original);
        }
        public FakeExplicitIntent getIntent() { return intent; }
        public File getExternalFilesDir(String type) { return externalFiles; }
        public File getCacheDir() { return cache; }
        public String getPackageName() { return "io.github.wakeupnoads"; }
        public FakeView o0ooOO0() { return coordinator; }
        public FakeView o00oO0o() { return recycler; }
        public FakeView Oooooo0() {
            factoryCalls++;
            FakeView made = new FakeView("com.google.android.material.appbar.AppBarLayout");
            made.addView(new FakeView("com.google.android.material.appbar.MaterialToolbar"),
                new FakeLayoutParams("android.view.ViewGroup$LayoutParams", -1, -2, 0));
            coordinator.addView(made, new FakeLayoutParams("androidx.coordinatorlayout.widget.CoordinatorLayout$LayoutParams", -1, -2, 0));
            return made;
        }
        public void setSupportActionBar(Object value) { supportActionBarCalls++; }
        public void setTitle(CharSequence value) { title = value; }
        public void finish() { finishCalls++; }
    }

    public static final class FakeSettingsActivity extends FakeActivityBase {
        public FakeSettingsActivity(File externalFiles, File cache, int themeId, boolean logMode) {
            super(externalFiles, cache, themeId, logMode);
        }
    }

    public static final class FakeOtherActivity extends FakeActivityBase {
        public FakeOtherActivity(File externalFiles, File cache, int themeId, boolean logMode) {
            super(externalFiles, cache, themeId, logMode);
        }
    }

    public static final class FakePageFragment {
        private final Object activity;
        public FakePageFragment(Object activity) { this.activity = activity; }
        public Object getActivity() { return activity; }
    }

    public static final class FakeExplicitIntent {
        final Object context;
        final Class<?> targetClass;
        final Map<String, Object> extras = new LinkedHashMap<String, Object>();
        int flags;
        FakeExplicitIntent(Object context, Class<?> targetClass) { this.context = context; this.targetClass = targetClass; }
    }

    public static final class FakeResultIntent {
        private final Object data;
        public FakeResultIntent(Object data) { this.data = data; }
        public Object getData() { return data; }
    }

    private static final class FakePageLaunchCalls implements LogPage.PageLaunchCalls {
        FakeExplicitIntent lastIntent;
        Object startedFragment;
        boolean failStart;
        String failureText = "launch failed";
        @Override public Class<?> settingsActivityClass() { return FakeSettingsActivity.class; }
        @Override public Object newExplicitIntent(Object context, Class<?> targetClass) {
            lastIntent = new FakeExplicitIntent(context, targetClass); return lastIntent;
        }
        @Override public void putBooleanExtra(Object intent, String key, boolean value) {
            ((FakeExplicitIntent) intent).extras.put(key, Boolean.valueOf(value));
        }
        @Override public void addFlags(Object intent, int flags) { ((FakeExplicitIntent) intent).flags |= flags; }
        @Override public void startActivity(Object fragment, Object intent) throws Exception {
            startedFragment = fragment;
            if (failStart) throw new IOException(failureText);
        }
        @Override public boolean isSettingsActivity(Object activity) { return activity instanceof FakeSettingsActivity; }
        @Override public Object activityIntent(Object activity) {
            return activity instanceof FakeActivityBase ? ((FakeActivityBase) activity).getIntent() : null;
        }
        @Override public boolean booleanExtraIsTrue(Object intent, String key) {
            if (!(intent instanceof FakeExplicitIntent)) return false;
            Object value = ((FakeExplicitIntent) intent).extras.get(key);
            return value instanceof Boolean && ((Boolean) value).booleanValue();
        }
    }

    private static final class FakeColorStateList {
        final int themeId, attributeId, color;
        FakeColorStateList(int themeId, int attributeId, int color) {
            this.themeId = themeId; this.attributeId = attributeId; this.color = color;
        }
        public int getDefaultColor() { return color; }
    }

    private static final class FakeLayoutParams {
        final String className;
        final int width, height;
        final float weight;
        Object behavior;
        int scrollFlags, scrollFlagWrites;
        int[] margins = new int[4];
        FakeLayoutParams(String className, int width, int height, float weight) {
            this.className = className; this.width = width; this.height = height; this.weight = weight;
        }
        public Object getBehavior() { return behavior; }
        public void setBehavior(Object value) { behavior = value; }
        public void setMargins(int left, int top, int right, int bottom) { margins = new int[] { left, top, right, bottom }; }
    }

    private static final class FakeClickListener {
        final Runnable callback;
        FakeClickListener(Runnable callback) { this.callback = callback; }
        void run() { if (callback != null) callback.run(); }
    }

    private static final class FakeView {
        final String className;
        final List<FakeView> children = new ArrayList<FakeView>();
        Object parent, layoutParams, textColor, cardBackgroundColor, backgroundTint, clickListener, navigationClickListener, typeface;
        Object imageTint, background, longClickListener, positiveListener;
        String text, contentDescription, message, positiveText, negativeText;
        int backgroundColor, textSizeUnit = -1, minimumHeight, orientation, singleLineCalls, maxLinesCalls;
        int gravity, visibility, imageResource, colorFilter, strokeWidth = -1, color;
        float textSize, radius, cardElevation = -1, cornerRadius;
        int[] padding = new int[] { 1, 3, 2, 5 };
        boolean fillViewport, clipToPadding, selectable, allCaps, checked, clickable = true, focusable = true;
        boolean enabled = true;
        int scrollY;
        int addViewCalls, removeViewCalls, removeAllViewsCalls, showCalls;
        FakeView(String className) { this.className = className; }
        public Object getParent() { return parent; }
        public Object getLayoutParams() { return layoutParams; }
        int layoutWrites;
        public void setLayoutParams(Object value) { layoutParams = value; layoutWrites++; }
        public int getChildCount() { return children.size(); }
        public Object getChildAt(int index) { return index < 0 || index >= children.size() ? null : children.get(index); }
        public void addView(Object child, Object params) {
            FakeView view = (FakeView) child;
            if (view.parent != null) throw new AssertionError("a view cannot have two parents");
            view.parent = this; view.layoutParams = params; children.add(view); addViewCalls++;
        }
        public void removeView(Object child) {
            FakeView view = (FakeView) child;
            if (children.remove(view)) { view.parent = null; removeViewCalls++; }
        }
        public void removeAllViews() {
            removeAllViewsCalls++;
            for (FakeView child : children) child.parent = null;
            children.clear();
        }
        public void setText(CharSequence value) { text = value == null ? null : value.toString(); }
        public void setTextSize(int unit, float size) { textSizeUnit = unit; textSize = size; }
        public void setTextColor(Object value) { textColor = value; }
        public void setMinimumHeight(int value) { minimumHeight = value; }
        public void setBackgroundColor(int value) { backgroundColor = value; }
        public void setCardBackgroundColor(Object value) { cardBackgroundColor = value; }
        public void setBackgroundTintList(Object value) { backgroundTint = value; }
        public void setPadding(int left, int top, int right, int bottom) { padding = new int[] { left, top, right, bottom }; }
        public int getPaddingLeft() { return padding[0]; }
        public int getPaddingTop() { return padding[1]; }
        public int getPaddingRight() { return padding[2]; }
        public int getPaddingBottom() { return padding[3]; }
        public void setOrientation(int value) { orientation = value; }
        public void setFillViewport(boolean value) { fillViewport = value; }
        public void setClipToPadding(boolean value) { clipToPadding = value; }
        public void setTextIsSelectable(boolean value) { selectable = value; }
        public void setTypeface(Object value) { typeface = value; }
        public void setAllCaps(boolean value) { allCaps = value; }
        public void setOnClickListener(Object value) { clickListener = value; }
        public void setNavigationOnClickListener(Object value) { navigationClickListener = value; }
        public void setTitle(CharSequence value) { text = value == null ? null : value.toString(); }
        public boolean isAttachedToWindow() { return parent != null; }
        public void requestApplyInsets() { }
        public void setSingleLine(boolean value) { singleLineCalls++; }
        public void setMaxLines(int value) { maxLinesCalls++; }
    }

    private static final class FakeResources {
        final FakeAndroidUiCalls calls;
        FakeResources(FakeAndroidUiCalls calls) { this.calls = calls; }
        public int getIdentifier(String name, String type, String resourcePackage) {
            if ("drawable".equals(type)) {
                calls.drawables.add(resourcePackage + ":" + name);
                if (!"io.github.wakeupnoads".equals(resourcePackage)) return 0;
                if ("gt".equals(name)) return 101;
                if ("av".equals(name)) return 102;
                if ("g2".equals(name)) return 103;
                if ("fs".equals(name)) return 104;
                if ("iq".equals(name)) return 105;
                if ("gm".equals(name)) return 106;
                return 0;
            }
            if (!"attr".equals(type)) return 0;
            if ("selectableItemBackground".equals(name)) return 10;
            if ("selectableItemBackgroundBorderless".equals(name)) return 11;
            calls.attributes.add(resourcePackage + ":" + name);
            if ("colorBackground".equals(name)) return 1;
            if ("colorSurface".equals(name)) return 2;
            if ("colorOnSurface".equals(name)) return 3;
            if ("colorOnSurfaceVariant".equals(name)) return 4;
            if ("colorOutlineVariant".equals(name)) return 5;
            if ("colorPrimary".equals(name)) return 6;
            if ("colorOnPrimary".equals(name)) return 7;
            if ("colorSecondaryContainer".equals(name)) return 8;
            if ("colorOnSecondaryContainer".equals(name)) return 9;
            return 0;
        }
        public FakeMetrics getDisplayMetrics() { return new FakeMetrics(); }
    }

    private static final class FakeMetrics { public float density = 1.0f; }

    private static final class FakeTheme {
        final FakeAndroidUiCalls calls;
        final int themeId;
        FakeTheme(FakeAndroidUiCalls calls, int themeId) { this.calls = calls; this.themeId = themeId; }
        public FakeTypedArray obtainStyledAttributes(int[] ids) { calls.obtainedArrays++; return new FakeTypedArray(calls, themeId, ids[0]); }
    }

    private static final class FakeTypedArray {
        final FakeAndroidUiCalls calls;
        final int themeId, attributeId;
        boolean recycled;
        FakeTypedArray(FakeAndroidUiCalls calls, int themeId, int attributeId) {
            this.calls = calls; this.themeId = themeId; this.attributeId = attributeId;
        }
        public Object getDrawable(int index) {
            check(index == 0 && (attributeId == 10 || attributeId == 11), "production reads only ripple drawables from the theme");
            return new FakeView("android.graphics.drawable.RippleDrawable");
        }
        public Object getColorStateList(int index) {
            check(index == 0 && attributeId >= 1 && attributeId <= 9, "production reads the requested theme item");
            FakeColorStateList value = new FakeColorStateList(themeId, attributeId, expectedThemeColor(themeId, attributeId));
            calls.resolved.add(value);
            return value;
        }
        public void recycle() { recycled = true; calls.recycledArrays++; }
    }

    private static int expectedThemeColor(int themeId, int attributeId) {
        if (themeId == 1) {
            switch (attributeId) {
                case 1: return 0xff110101;
                case 2: return 0xff110202;
                case 3: return 0xff110303;
                case 4: return 0xff110404;
                case 5: return 0xff110505;
                case 6: return 0xff110606;
                case 7: return 0xff110707;
                case 8: return 0xff110808;
                case 9: return 0xff110909;
                default: throw new AssertionError("unknown theme attribute id " + attributeId);
            }
        }
        if (themeId == 2) {
            switch (attributeId) {
                case 1: return 0xff220101;
                case 2: return 0xff220202;
                case 3: return 0xff220303;
                case 4: return 0xff220404;
                case 5: return 0xff220505;
                case 6: return 0xff220606;
                case 7: return 0xff220707;
                case 8: return 0xff220808;
                case 9: return 0xff220909;
                default: throw new AssertionError("unknown theme attribute id " + attributeId);
            }
        }
        return 0xff330000 | (attributeId << 8);
    }

    private static final class FakeAndroidUiCalls implements LogPage.AndroidUiCalls {
        final List<String> attributes = Collections.synchronizedList(new ArrayList<String>());
        final List<String> drawables = Collections.synchronizedList(new ArrayList<String>());
        final List<Object> resolved = Collections.synchronizedList(new ArrayList<Object>());
        final List<String> toasts = Collections.synchronizedList(new ArrayList<String>());
        final Object backToken = new Object();
        final Object renderMonitor = new Object();
        final CountDownLatch listRendered = new CountDownLatch(1);
        final int themeId, sdk;
        int openCount, backRegistrations, backUnregistrations, requestInsetsCount, detachCount, finishCount, paddingWrites;
        int recycledArrays, obtainedArrays, renderCount, dialogConstructCount;
        boolean attached = true, failOpen;
        FakeView lastScroll, lastBody, lastDialog;
        Runnable platformBack, afterBodyCleared;

        FakeAndroidUiCalls(int themeId, int sdk) { this.themeId = themeId; this.sdk = sdk; }
        @Override public Object invoke(Object receiver, String method, String[] types, Object[] args) throws Exception {
            if (receiver instanceof FakeActivityBase) {
                FakeActivityBase activity = (FakeActivityBase) receiver;
                if ("getPackageName".equals(method)) return activity.getPackageName();
                if ("getResources".equals(method)) return new FakeResources(this);
                if ("getTheme".equals(method)) return new FakeTheme(this, activity.themeId);
                if ("o0ooOO0".equals(method)) {
                    openCount++;
                    if (failOpen) throw new IOException("open /private/view-path-secret");
                    return activity.o0ooOO0();
                }
                if ("o00oO0o".equals(method)) return activity.o00oO0o();
                if ("Oooooo0".equals(method)) return activity.Oooooo0();
                if ("setSupportActionBar".equals(method)) { activity.setSupportActionBar(args[0]); return null; }
                if ("finish".equals(method)) { activity.finish(); return null; }
                throw new AssertionError("unexpected production Activity call " + method);
            }
            if (receiver instanceof FakeResources) {
                FakeResources resources = (FakeResources) receiver;
                if ("getIdentifier".equals(method)) return resources.getIdentifier((String) args[0], (String) args[1], (String) args[2]);
                if ("getDisplayMetrics".equals(method)) return resources.getDisplayMetrics();
            }
            if (receiver instanceof FakeMetrics && "density".equals(method)) return ((FakeMetrics) receiver).density;
            if (receiver instanceof FakeTheme && "obtainStyledAttributes".equals(method)) {
                FakeTheme value = (FakeTheme) receiver; return value.obtainStyledAttributes((int[]) args[0]);
            }
            if (receiver instanceof FakeTypedArray) {
                FakeTypedArray value = (FakeTypedArray) receiver;
                if ("getColorStateList".equals(method)) return value.getColorStateList(((Integer) args[0]).intValue());
                if ("getDrawable".equals(method)) return value.getDrawable(((Integer) args[0]).intValue());
                if ("recycle".equals(method)) { value.recycle(); return null; }
            }
            if (receiver instanceof FakeColorStateList && "getDefaultColor".equals(method)) return ((FakeColorStateList) receiver).getDefaultColor();
            if (receiver instanceof FakeLayoutParams) {
                FakeLayoutParams params = (FakeLayoutParams) receiver;
                if ("OooO0oO".equals(method)) { params.scrollFlags = intAt(args, 0); params.scrollFlagWrites++; return null; }
                if ("getBehavior".equals(method)) return params.getBehavior();
                if ("setBehavior".equals(method)) { params.setBehavior(args[0]); return null; }
                if ("setMargins".equals(method)) { params.setMargins(intAt(args, 0), intAt(args, 1), intAt(args, 2), intAt(args, 3)); return null; }
            }
            if (receiver instanceof FakeView) return invokeView((FakeView) receiver, method, args);
            throw new AssertionError("unexpected platform receiver for " + method + ": " + receiver);
        }
        private Object invokeView(FakeView view, String method, Object[] args) {
            if ("getScrollY".equals(method)) return view.scrollY;
            if ("scrollTo".equals(method)) { view.scrollY = intAt(args, 1); return null; }
            if ("post".equals(method)) { ((Runnable) args[0]).run(); return true; }
            if ("setEnabled".equals(method)) { view.enabled = (Boolean) args[0]; return null; }
            if ("setAlpha".equals(method)) return null;
            if ("getParent".equals(method)) return view.getParent();
            if ("getLayoutParams".equals(method)) return view.getLayoutParams();
            if ("getChildCount".equals(method)) return view.getChildCount();
            if ("getChildAt".equals(method)) return view.getChildAt(intAt(args, 0));
            if ("addView".equals(method)) {
                FakeView child = (FakeView) args[0]; view.addView(child, args[1]);
                if ("androidx.core.widget.NestedScrollView".equals(child.className)) {
                    lastScroll = child;
                    if (!child.children.isEmpty()) lastBody = child.children.get(0);
                }
                if (view == lastScroll && child.className.equals("android.widget.LinearLayout")) lastBody = child;
                // The footer is the final child attached by the production list renderer.
                if (view == lastBody && LOG_FOOTER.equals(child.text)) listRendered.countDown();
                signalRenderChange();
                return null;
            }
            if ("removeView".equals(method)) {
                FakeView child = (FakeView) args[0];
                boolean wasPageRoot = lastScroll != null && child == lastScroll.parent;
                view.removeView(child);
                if (wasPageRoot) detachCount++;
                return null;
            }
            if ("removeAllViews".equals(method)) {
                view.removeAllViews();
                if (view == lastBody) {
                    synchronized (renderMonitor) { renderCount++; renderMonitor.notifyAll(); }
                    if (afterBodyCleared != null) afterBodyCleared.run();
                }
                return null;
            }
            if ("getPaddingLeft".equals(method)) return view.padding[0];
            if ("getPaddingTop".equals(method)) return view.padding[1];
            if ("getPaddingRight".equals(method)) return view.padding[2];
            if ("getPaddingBottom".equals(method)) return view.padding[3];
            if ("setPadding".equals(method)) { view.setPadding(intAt(args, 0), intAt(args, 1), intAt(args, 2), intAt(args, 3)); paddingWrites++; return null; }
            if ("setLayoutParams".equals(method)) { view.setLayoutParams(args[0]); return null; }
            if ("setText".equals(method)) { view.setText((CharSequence) args[0]); signalRenderChange(); return null; }
            if ("setTitle".equals(method)) { view.setTitle((CharSequence) args[0]); signalRenderChange(); return null; }
            if ("setTextSize".equals(method)) { view.setTextSize(intAt(args, 0), ((Number) args[1]).floatValue()); return null; }
            if ("setTextColor".equals(method)) { view.setTextColor(args[0]); return null; }
            if ("setMinimumHeight".equals(method)) { view.setMinimumHeight(intAt(args, 0)); return null; }
            if ("setBackgroundColor".equals(method)) { view.setBackgroundColor(intAt(args, 0)); return null; }
            if ("setCardBackgroundColor".equals(method)) { view.cardBackgroundColor = args[0]; return null; }
            if ("setBackgroundTintList".equals(method)) { view.backgroundTint = args[0]; return null; }
            if ("setOrientation".equals(method)) { view.orientation = intAt(args, 0); return null; }
            if ("setFillViewport".equals(method)) { view.fillViewport = ((Boolean) args[0]).booleanValue(); return null; }
            if ("setClipToPadding".equals(method)) { view.clipToPadding = ((Boolean) args[0]).booleanValue(); return null; }
            if ("setTextIsSelectable".equals(method)) { view.selectable = ((Boolean) args[0]).booleanValue(); return null; }
            if ("setTypeface".equals(method)) { view.typeface = args[0]; return null; }
            if ("setAllCaps".equals(method)) { view.allCaps = ((Boolean) args[0]).booleanValue(); return null; }
            if ("setOnClickListener".equals(method)) { view.clickListener = args[0]; return null; }
            if ("setOnLongClickListener".equals(method)) { view.longClickListener = args[0]; return null; }
            if ("setChecked".equals(method)) { view.checked = ((Boolean) args[0]).booleanValue(); return null; }
            if ("setClickable".equals(method)) { view.clickable = ((Boolean) args[0]).booleanValue(); return null; }
            if ("setFocusable".equals(method)) { view.focusable = ((Boolean) args[0]).booleanValue(); return null; }
            if ("setMessage".equals(method)) { view.message = args[0] == null ? null : args[0].toString(); return null; }
            if ("setNegativeButton".equals(method)) { view.negativeText = String.valueOf(args[0]); return null; }
            if ("setPositiveButton".equals(method)) { view.positiveText = String.valueOf(args[0]); view.positiveListener = args[1]; return null; }
            if ("show".equals(method)) { view.showCalls++; return null; }
            if ("setNavigationOnClickListener".equals(method)) { view.navigationClickListener = args[0]; return null; }
            if ("setGravity".equals(method)) { view.gravity = intAt(args, 0); return null; }
            if ("setVisibility".equals(method)) { view.visibility = intAt(args, 0); return null; }
            if ("setImageResource".equals(method)) { view.imageResource = intAt(args, 0); return null; }
            if ("setImageTintList".equals(method)) { view.imageTint = args[0]; return null; }
            if ("setContentDescription".equals(method)) { view.contentDescription = args[0] == null ? null : args[0].toString(); return null; }
            if ("setColorFilter".equals(method)) { view.colorFilter = intAt(args, 0); return null; }
            if ("setRadius".equals(method)) { view.radius = ((Number) args[0]).floatValue(); return null; }
            if ("setCardElevation".equals(method)) { view.cardElevation = ((Number) args[0]).floatValue(); return null; }
            if ("setStrokeWidth".equals(method)) { view.strokeWidth = intAt(args, 0); return null; }
            if ("setCornerRadius".equals(method)) { view.cornerRadius = ((Number) args[0]).floatValue(); return null; }
            if ("setColor".equals(method)) { view.color = intAt(args, 0); return null; }
            if ("setBackground".equals(method)) { view.background = args[0]; return null; }
            if ("setSingleLine".equals(method)) { view.singleLineCalls++; return null; }
            if ("setMaxLines".equals(method)) { view.maxLinesCalls++; return null; }
            if ("isAttachedToWindow".equals(method)) return Boolean.valueOf(attached);
            if ("requestApplyInsets".equals(method)) { requestInsetsCount++; return null; }
            throw new AssertionError("unexpected production View call " + view.className + "." + method);
        }
        @Override public Object construct(String className, String[] parameterTypes, Object[] args) {
            if (className.contains("Dialog")) dialogConstructCount++;
            if (className.equals("androidx.appcompat.app.AlertDialog$Builder")) { lastDialog = new FakeView(className); return lastDialog; }
            if (className.equals("android.view.ViewGroup$LayoutParams"))
                return new FakeLayoutParams(className, intAt(args, 0), intAt(args, 1), 0);
            if (className.equals("androidx.appcompat.widget.Toolbar$LayoutParams"))
                return new FakeLayoutParams(className, intAt(args, 0), intAt(args, 1), 0);
            if (className.equals("android.widget.LinearLayout$LayoutParams"))
                return new FakeLayoutParams(className, intAt(args, 0), intAt(args, 1), ((Number) args[2]).floatValue());
            return new FakeView(className);
        }
        @Override public boolean isInstance(Object value, String className) {
            if (value instanceof FakeLayoutParams) return className.equals(((FakeLayoutParams) value).className)
                || "android.view.ViewGroup$LayoutParams".equals(className);
            return value instanceof FakeView && (className.equals(((FakeView) value).className)
                || "android.view.View".equals(className) || "android.view.ViewGroup".equals(className));
        }
        @Override public Object staticField(String className, String name) { return className + "." + name; }
        @Override public Object clickListener(Runnable callback) { return callback == null ? null : new FakeClickListener(callback); }
        @Override public Object longClickListener(Runnable callback) { return callback == null ? null : new FakeClickListener(callback); }
        @Override public Object dialogClickListener(Runnable callback) { return callback == null ? null : new FakeClickListener(callback); }
        @Override public float density(Object context) { return 1.0f; }
        @Override public int sdkInt() { return sdk; }
        @Override public Object registerBack(Object activity, Runnable callback) { backRegistrations++; platformBack = callback; return backToken; }
        @Override public void unregisterBack(Object activity, Object registration) { if (registration == backToken) backUnregistrations++; }
        @Override public LogPage.PageInsets readInsets(Object insets) { return (LogPage.PageInsets) insets; }
        @Override public int[] padding(Object view) { return ((FakeView) view).padding.clone(); }
        @Override public void setPadding(Object view, int left, int top, int right, int bottom) {
            ((FakeView) view).setPadding(left, top, right, bottom); paddingWrites++;
        }
        @Override public boolean isAttached(Object view) { return attached; }
        @Override public void requestApplyInsets(Object view) { requestInsetsCount++; }
        @Override public void finish(Object activity) { finishCount++; ((FakeActivityBase) activity).finish(); }
        @Override public void toast(Object activity, String message) { toasts.add(message); }
        void awaitListRendered() throws InterruptedException {
            check(listRendered.await(5, java.util.concurrent.TimeUnit.SECONDS),
                "the production list renderer attached its footer to the body");
        }
        void awaitRenderCount(final int minimum) throws Exception {
            long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
            synchronized (renderMonitor) {
                while (renderCount < minimum && System.nanoTime() < deadline) {
                    long remaining = deadline - System.nanoTime();
                    if (remaining <= 0) break;
                    long millis = Math.max(1L, Math.min(100L, java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(remaining)));
                    renderMonitor.wait(millis);
                }
            }
            check(renderCount >= minimum, "production renderer cleared and rebuilt the body at least " + minimum + " times");
        }
        void awaitBodyText(final String expected) throws Exception {
            long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
            synchronized (renderMonitor) {
                while (!bodyContainsText(expected) && System.nanoTime() < deadline) {
                    long remaining = deadline - System.nanoTime();
                    if (remaining <= 0) break;
                    long millis = Math.max(1L, Math.min(100L, java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(remaining)));
                    renderMonitor.wait(millis);
                }
            }
            check(bodyContainsText(expected), "production rendered body contains expected text: " + expected);
        }
        private void signalRenderChange() { synchronized (renderMonitor) { renderMonitor.notifyAll(); } }
        boolean bodyContainsText(String expected) { return containsText(lastBody, expected); }
        private static boolean containsText(FakeView root, String expected) {
            if (root == null) return false;
            if (root.text != null && root.text.contains(expected)) return true;
            for (FakeView child : new ArrayList<FakeView>(root.children)) if (containsText(child, expected)) return true;
            return false;
        }
        private static int intAt(Object[] values, int index) { return ((Number) values[index]).intValue(); }
    }

    private static final class FakeIntent {
        final String action;
        String category, mime;
        final Map<String, Object> extras = new LinkedHashMap<String, Object>();
        FakeIntent(String action) { this.action = action; }
    }

    private static final class FakeAndroidCalls implements LogPage.AndroidCalls {
        FakeIntent intent;
        Object activity, startedIntent, openedUri;
        final java.util.concurrent.CountDownLatch startedLatch = new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.CountDownLatch deletedLatch = new java.util.concurrent.CountDownLatch(1);
        int requestCode, deleteResult;
        boolean deleteThrows, openThrows, openReturnsNull;
        volatile int openCalls, deleteCalls;
        final RecordingOutput output = new RecordingOutput();
        volatile OutputStream targetOutput = output;
        @Override public Object newIntent(String action) { intent = new FakeIntent(action); return intent; }
        @Override public void addCategory(Object intent, String category) { ((FakeIntent) intent).category = category; }
        @Override public void setType(Object intent, String mimeType) { ((FakeIntent) intent).mime = mimeType; }
        @Override public void putStringExtra(Object intent, String key, String value) { ((FakeIntent) intent).extras.put(key, value); }
        @Override public void putBooleanExtra(Object intent, String key, boolean value) { ((FakeIntent) intent).extras.put(key, Boolean.valueOf(value)); }
        @Override public void startActivityForResult(Object activity, Object intent, int requestCode) {
            this.activity = activity; this.startedIntent = intent; this.requestCode = requestCode;
            startedLatch.countDown();
        }
        @Override public OutputStream openTarget(Object context, Object uri) throws Exception {
            openCalls++; openedUri = uri;
            if (openThrows) throw new IOException("resolver open secret");
            return openReturnsNull ? null : targetOutput;
        }
        @Override public int deleteTarget(Object context, Object uri) throws Exception {
            deleteCalls++;
            openedUri = uri;
            deletedLatch.countDown();
            if (deleteThrows) throw new IOException("resolver delete secret");
            return deleteResult;
        }
    }

    static final class AndroidFakeUri {
        private final String scheme;
        private final String text;
        AndroidFakeUri(String scheme, String text) { this.scheme = scheme; this.text = text; }
        public String getScheme() { return scheme; }
        @Override public String toString() { return text; }
    }

    private static final class FragmentedInputStream extends ByteArrayInputStream {
        private final int chunk;
        FragmentedInputStream(byte[] bytes, int chunk) { super(bytes); this.chunk = chunk; }
        @Override public synchronized int read(byte[] bytes, int offset, int length) {
            return super.read(bytes, offset, Math.min(length, chunk));
        }
    }

    private static final class FaultInput extends InputStream {
        private final ByteArrayInputStream input;
        final boolean failRead;
        final boolean failClose;
        final AtomicInteger closeCounter;
        final IOException closeFailure = new IOException("close-secret-failure");
        FaultInput(byte[] bytes, boolean failRead, boolean failClose, AtomicInteger closeCounter) {
            this.input = new ByteArrayInputStream(bytes); this.failRead = failRead; this.failClose = failClose; this.closeCounter = closeCounter;
        }
        @Override public synchronized int read() throws IOException {
            if (failRead) throw new IOException("read-secret-failure");
            return input.read();
        }
        @Override public synchronized int read(byte[] bytes, int offset, int length) throws IOException {
            if (failRead) throw new IOException("read-secret-failure");
            return input.read(bytes, offset, length);
        }
        @Override public void close() throws IOException {
            closeCounter.incrementAndGet(); input.close();
            if (failClose) throw closeFailure;
        }
    }

    private static final class BlockingInput extends InputStream {
        final java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.CountDownLatch released = new java.util.concurrent.CountDownLatch(1);
        volatile int closeCalls;
        @Override public int read() throws IOException {
            entered.countDown();
            try {
                if (!released.await(5, java.util.concurrent.TimeUnit.SECONDS)) throw new IOException("blocking read timeout");
            } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new IOException("blocking read interrupted"); }
            throw new IOException("blocking stream cancelled");
        }
        @Override public int read(byte[] bytes, int offset, int length) throws IOException {
            int value = read();
            if (value < 0) return -1;
            bytes[offset] = (byte) value;
            return 1;
        }
        @Override public void close() { closeCalls++; released.countDown(); }
    }

    private static final class BlockingOutput extends OutputStream {
        final java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.CountDownLatch released = new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.CountDownLatch closed = new java.util.concurrent.CountDownLatch(1);
        volatile int closeCalls;
        volatile boolean isClosed;
        @Override public void write(int value) throws IOException { write(new byte[] { (byte) value }, 0, 1); }
        @Override public void write(byte[] bytes, int offset, int length) throws IOException {
            entered.countDown();
            try {
                if (!released.await(5, java.util.concurrent.TimeUnit.SECONDS)) throw new IOException("blocking target write timeout");
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException("blocking target write interrupted");
            }
            if (isClosed) throw new IOException("target stream closed");
        }
        @Override public void close() {
            closeCalls++;
            isClosed = true;
            released.countDown();
            closed.countDown();
        }
    }

    private static final class GateInput extends InputStream {
        final java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        final ByteArrayInputStream input;
        boolean waited;
        int closeCalls;
        GateInput(byte[] bytes) { input = new ByteArrayInputStream(bytes); }
        @Override public synchronized int read() throws IOException {
            awaitRelease();
            return input.read();
        }
        @Override public synchronized int read(byte[] bytes, int offset, int length) throws IOException {
            awaitRelease();
            return input.read(bytes, offset, length);
        }
        private void awaitRelease() throws IOException {
            if (waited) return;
            waited = true;
            entered.countDown();
            try {
                if (!release.await(5, java.util.concurrent.TimeUnit.SECONDS)) throw new IOException("gate read timeout");
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException("gate read interrupted", interrupted);
            }
        }
        @Override public void close() throws IOException { closeCalls++; input.close(); }
    }

    private static final class RecordingOutput extends ByteArrayOutputStream {
        final List<String> writes = new ArrayList<String>();
        boolean closed;
        boolean failClose;
        boolean failWrite;
        int closeCalls;
        IOException closeFailure;
        @Override public synchronized void write(byte[] bytes, int offset, int length) {
            String value = new String(bytes, offset, length, Charset.forName("UTF-8"));
            writes.add(value);
            if (failWrite) throw new RuntimeException("private target write failure");
            super.write(bytes, offset, length);
        }
        @Override public synchronized void write(int value) {
            writes.add(new String(new byte[] { (byte) value }, Charset.forName("UTF-8")));
            if (failWrite) throw new RuntimeException("private target write failure");
            super.write(value);
        }
        @Override public void close() throws IOException {
            closeCalls++; closed = true;
            if (failClose) { closeFailure = new IOException("private close failure"); throw closeFailure; }
            super.close();
        }
        boolean allWritesSafe(String... forbidden) {
            StringBuilder aggregate = new StringBuilder();
            for (String write : writes) {
                for (String value : forbidden) if (write.contains(value)) return false;
                aggregate.append(write);
            }
            for (String value : forbidden) if (aggregate.indexOf(value) >= 0) return false;
            return true;
        }
    }

    private static final class FakeUri {
        final String scheme;
        FakeUri(String scheme) { this.scheme = scheme; }
        public String getScheme() { return scheme; }
    }

    private static final class ManualHost implements LogPage.ControllerHost {
        final List<Runnable> io = Collections.synchronizedList(new ArrayList<Runnable>());
        final List<Runnable> main = Collections.synchronizedList(new ArrayList<Runnable>());
        final List<Runnable> cancellations = Collections.synchronizedList(new ArrayList<Runnable>());
        final List<String> toasts = Collections.synchronizedList(new ArrayList<String>());
        final List<LogPage.PageState> states = Collections.synchronizedList(new ArrayList<LogPage.PageState>());
        boolean opened, dismissed, failCopy, failLaunch, failTargetWrite, failTargetClose, failTargetOpen, nullTarget, deleteSucceeds = true, failSnapshotDelete;
        boolean queueMain;
        int requestCode, launchCount, deletedTargets, openedTargets, copyCalls;
        int snapshotDeleteCalls;
        String copied, title;
        RecordingOutput target;
        File cacheRoot;
        InputStream snapshotInputOverride;
        LogPage.AndroidHost targetAdapter;
        Runnable beforeSnapshotDelete;
        String confirmTitle, confirmMessage, confirmAction;
        Runnable pendingConfirm;
        @Override public void confirm(String title, String message, String action, Runnable onConfirm) {
            confirmTitle = title; confirmMessage = message; confirmAction = action; pendingConfirm = onConfirm;
        }
        void acceptConfirm() { Runnable confirm = pendingConfirm; pendingConfirm = null; check(confirm != null, "a delete confirmation is pending"); confirm.run(); }
        void cancelConfirm() { check(pendingConfirm != null, "a delete confirmation is pending"); pendingConfirm = null; }
        @Override public void executeIo(Runnable task) { io.add(task); }
        @Override public void executeCancellation(Runnable task) { cancellations.add(task); }
        @Override public void postMain(Runnable task) { if (queueMain) main.add(task); else task.run(); }
        @Override public void open() { opened = true; }
        @Override public void dismiss() { dismissed = true; }
        @Override public void render(LogPage.PageState state) { states.add(state); }
        @Override public void toast(String message) { toasts.add(message); }
        @Override public void copy(String text) throws Exception { copyCalls++; if (failCopy) throw new IOException("clipboard /users/alice failure"); copied = text; }
        @Override public void launchDocument(String title, int requestCode) throws Exception {
            if (failLaunch) throw new IOException("picker path /users/alice unavailable");
            this.title = title; this.requestCode = requestCode; launchCount++;
        }
        @Override public boolean isContentUri(Object uri) {
            return uri instanceof FakeUri && "content".equals(((FakeUri) uri).scheme)
                || uri instanceof AndroidFakeUri && "content".equals(((AndroidFakeUri) uri).getScheme());
        }
        @Override public OutputStream openTarget(Object uri) throws Exception {
            openedTargets++;
            if (targetAdapter != null) return targetAdapter.openTarget(uri);
            if (failTargetOpen) throw new IOException("target open secret");
            if (nullTarget) return null;
            target = new RecordingOutput(); target.failWrite = failTargetWrite; target.failClose = failTargetClose; return target;
        }
        @Override public void deleteTarget(Object uri) { deletedTargets++; }
        @Override public boolean deleteTargetChecked(Object uri) throws Exception {
            deletedTargets++;
            if (targetAdapter != null) return targetAdapter.deleteTargetChecked(uri);
            if (!deleteSucceeds) return false;
            return true;
        }
        @Override public boolean deleteSnapshot(File cache, File snapshot) {
            snapshotDeleteCalls++;
            if (beforeSnapshotDelete != null) {
                Runnable hook = beforeSnapshotDelete;
                beforeSnapshotDelete = null;
                hook.run();
            }
            if (failSnapshotDelete) return false;
            return LogPage.deleteSnapshotForTest(cache, snapshot, new LogStore.CanonicalPaths() {
                @Override public String canonicalPath(File file) throws IOException { return file.getCanonicalPath(); }
            });
        }
        @Override public InputStream openSnapshot(File cache, File snapshot) throws Exception {
            LogStore.assertSnapshot(cache, snapshot);
            if (snapshotInputOverride != null) return snapshotInputOverride;
            return new java.io.FileInputStream(snapshot);
        }
        void runAllIo() { while (true) { Runnable task; synchronized (io) { if (io.isEmpty()) break; task = io.remove(0); } task.run(); } }
        void runNextIo() { Runnable task; synchronized (io) { task = io.remove(0); } task.run(); }
        void runAllMain() { while (true) { Runnable task; synchronized (main) { if (main.isEmpty()) break; task = main.remove(0); } task.run(); } }
        void runAllCancellation() { while (true) { Runnable task; synchronized (cancellations) { if (cancellations.isEmpty()) break; task = cancellations.remove(0); } task.run(); } }
        File[] cacheFiles(File cache) { cacheRoot = new File(cache, LogStore.EXPORT_FOLDER); File[] files = cacheRoot.listFiles(); return files == null ? new File[0] : files; }
    }

    private static CrashLog.ExitRecord record(long timestamp, int reason) {
        return new CrashLog.ExitRecord(timestamp, reason, "summary-" + timestamp, null);
    }

    private static CrashLog.Header header(final String key, final String value) {
        return new CrashLog.Header() {
            @Override public Map<String, String> collect() {
                Map<String, String> values = new LinkedHashMap<String, String>();
                values.put(key, value);
                return values;
            }
        };
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
