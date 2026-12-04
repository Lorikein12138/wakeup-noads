package com.suda.yzune.wakeupschedule.scheduleimport.data.dto;
public class CheckResult { public static class Input extends RequestInput { public String taskId; public Input(String id) { super("/wakeup/schedule/aiparse/checkResult"); taskId = id; } } }
