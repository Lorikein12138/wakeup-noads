package com.suda.yzune.wakeupschedule.slim;

import java.io.File;
import java.util.Collections;
import com.suda.yzune.wakeupschedule.scheduleimport.pages.file.ScheduleImportFileActivity;
import com.suda.yzune.wakeupschedule.scheduleimport.pages.file.ScheduleImportFileViewModel;
import com.suda.yzune.wakeupschedule.scheduleimport.data.OooO0OO;
import com.suda.yzune.wakeupschedule.scheduleimport.data.dto.Import;
import com.suda.yzune.wakeupschedule.scheduleimport.data.dto.CheckResult;
import com.suda.yzune.wakeupschedule.networking.data.dto.HttpCurrencyRequest;

public final class FileImportFlowFixture {
    private static final String HOST = "https://api.wakeup.fun";
    public static final class Request {
        public int OooOoo0() { return 1; }
    }
    public static final class SelectedRow {
        Object uri;
        SelectedRow(Object uri) { this.uri = uri; }
        public Object OooO0oo() { return uri; }
    }
    public static void main(String[] args) {
        ScheduleImportFileActivity screen = new ScheduleImportFileActivity();
        ScheduleImportFileViewModel vm = new ScheduleImportFileViewModel();
        Object uri = new Object();
        FileImportFlow.select(screen, vm, uri);
        Object selection = new Object();
        Object uploader = new Object();
        FileImportFlow.linkSelectionJob(vm, uri, selection);
        FileImportFlow.inheritJob(selection, uploader);
        File prepared = new File("schedule.csv");
        com.suda.yzune.wakeupschedule.scheduleimport.data.dto.File.Input raw = new com.suda.yzune.wakeupschedule.scheduleimport.data.dto.File.Input(prepared);
        FileImportFlow.beginUpload(new Object(), raw, prepared);
        check(!FileImportFlow.hasPermit(raw));
        FileImportFlow.beginUpload(uploader, raw, prepared);
        check(SlimNetworkPolicy.fileImportParentFor(raw) != null);
        check(SlimNetworkPolicy.ownerFor(SlimNetworkPolicy.fileImportParentFor(raw)) == screen);
        check(SlimNetworkPolicy.hasRequestLicense(raw));
        Object wrapper = new HttpCurrencyRequest.OooO00o();
        check(SlimNetworkPolicy.transfer(raw, wrapper));
        check(!SlimNetworkPolicy.hasRequestLicense(raw));
        check(SlimNetworkPolicy.hasRequestLicense(wrapper));
        FileImportFlow.multipart(wrapper, Collections.singletonList("file"), Collections.singletonList(prepared), null);
        Request upload = new Request();
        String uploadUrl = HOST + "/wakeup/upload/file";
        check(FileImportFlow.consume(wrapper, upload, uploadUrl));
        check(FileImportFlow.hasTransport(upload));
        check(FileImportFlow.verifyTransport(upload, uploadUrl));
        check(!FileImportFlow.verifyTransport(upload, "https://elsewhere.example/wakeup/upload/file"));
        FileImportFlow.uploaded(uploader, new OooO0OO("file-id"));
        check(!FileImportFlow.verifyTransport(upload, uploadUrl));

        Object parser = new Object();
        Import.Input parse = new Import.Input("file-id");
        FileImportFlow.linkImportJob(vm, new SelectedRow(uri), parser);
        FileImportFlow.beginParse(parser, parse);
        check(!FileImportFlow.hasPermit(parse));
        FileImportFlow.confirm(new ScheduleImportFileActivity(), vm);
        FileImportFlow.linkImportJob(vm, new SelectedRow(uri), parser);
        FileImportFlow.beginParse(parser, parse);
        check(!FileImportFlow.hasPermit(parse));
        FileImportFlow.confirm(screen, vm);
        FileImportFlow.linkImportJob(vm, new SelectedRow(uri), parser);
        FileImportFlow.beginParse(parser, new Import.Input("another-file"));
        check(!FileImportFlow.hasPermit(parse));
        Import.Input badFields = new Import.Input("file-id");
        badFields.fullData = "unexpected";
        FileImportFlow.beginParse(parser, badFields);
        check(!FileImportFlow.hasPermit(badFields));
        FileImportFlow.beginParse(parser, parse);
        FileImportFlow.multipart(parse, null, null, null);
        Request parseRequest = new Request();
        check(FileImportFlow.consume(parse, parseRequest, HOST + "/wakeup/schedule/aiparse/import"));
        FileImportFlow.task(parser, "task-id");
        CheckResult.Input otherTask = new CheckResult.Input("other-task");
        FileImportFlow.beginPoll(parser, otherTask);
        check(!FileImportFlow.hasPermit(otherTask));
        CheckResult.Input poll = new CheckResult.Input("task-id");
        Object pollJob = new Object();
        FileImportFlow.inheritJob(parser, pollJob);
        FileImportFlow.beginPoll(pollJob, poll);
        check(FileImportFlow.hasPermit(poll));
        FileImportFlow.multipart(poll, null, null, null);
        Request pollRequest = new Request();
        String pollUrl = HOST + "/wakeup/schedule/aiparse/checkResult";
        check(FileImportFlow.consume(poll, pollRequest, pollUrl));
        check(FileImportFlow.verifyTransport(pollRequest, pollUrl));
        FileImportFlow.select(screen, vm, uri);
        check(FileImportFlow.hasTransport(pollRequest));
        check(!FileImportFlow.verifyTransport(pollRequest, pollUrl));
        FileImportFlow.beginPoll(pollJob, new CheckResult.Input("task-id"));
        check(!FileImportFlow.hasPermit(poll));

        Object newSelection = new Object();
        FileImportFlow.linkSelectionJob(vm, uri, newSelection);
        com.suda.yzune.wakeupschedule.scheduleimport.data.dto.File.Input second = new com.suda.yzune.wakeupschedule.scheduleimport.data.dto.File.Input(prepared);
        FileImportFlow.beginUpload(newSelection, second, prepared);
        SlimNetworkPolicy.ParentToken liveBootstrap = SlimNetworkPolicy.fileImportParentFor(second);
        check(SlimNetworkPolicy.isParentLive(liveBootstrap));
        FileImportFlow.close(screen);
        check(!SlimNetworkPolicy.isParentLive(liveBootstrap));
        check(!SlimNetworkPolicy.hasRequestLicense(second));
        for (String endpoint : new String[] { "/wakeup/upload/file", "/wakeup/schedule/aiparse/import", "/wakeup/schedule/aiparse/checkResult" }) {
            Object rawTeaching = new Object(), owner = new Object(), view = new Object();
            check(!SlimNetworkPolicy.registerDynamic(rawTeaching, owner, view, view, HOST + endpoint, SlimNetworkPolicy.SOURCE_V2, true, true, false));
        }
        System.out.println("FILE adapter, teaching isolation, scoped bootstrap, stale jobs, transport and revocation checks passed.");
    }
    private static void check(boolean value) {
        if (!value) throw new AssertionError("Unexpected FILE policy result");
    }
}
