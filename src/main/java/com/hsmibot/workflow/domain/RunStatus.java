package com.hsmibot.workflow.domain;

public final class RunStatus {
    private RunStatus() {}
    public enum Workflow { CREATED, QUEUED, RUNNING, SUCCEEDED, FAILED, CANCELED, RECONCILING }
    public enum Task { QUEUED, RUNNING, SUCCEEDED, FAILED, CANCELED, SKIPPED }
    public enum Step { CREATED, QUEUED, DISPATCHED, RUNNING, SUCCEEDED, FAILED, CANCELED, SKIPPED, UNKNOWN, RECONCILING }
}
