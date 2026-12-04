package com.suda.yzune.wakeupschedule.scheduleimport.data.dto;
public class Import { public static class Input extends RequestInput { public String fileId, importType = "ziyanV2", fullData = "", pageUrl = "", request = ""; public Input(String fileId) { super("/wakeup/schedule/aiparse/import"); this.fileId = fileId; } } }
