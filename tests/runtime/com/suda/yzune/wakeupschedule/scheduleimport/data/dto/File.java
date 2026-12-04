package com.suda.yzune.wakeupschedule.scheduleimport.data.dto;
public class File { public static class Input extends RequestInput { public java.io.File file; public Input(java.io.File file) { super("/wakeup/upload/file"); this.file = file; } } }
