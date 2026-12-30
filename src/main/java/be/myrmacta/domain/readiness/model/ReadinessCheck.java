package be.myrmacta.domain.readiness.model;

/** §183 — ce que le bilan de mise en service contrôle. La gravité est fixée par le contrôle. */
public enum ReadinessCheck {
    TYPE_INACTIVE(Severity.BLOCKER),
    NO_ACCESS(Severity.BLOCKER),
    WORKFLOW_CONFIG_MISSING(Severity.BLOCKER),
    PROCESS_MISSING(Severity.BLOCKER),
    PROCESS_DRAFT_PENDING(Severity.BLOCKER),
    PROCESS_DRAFT_NEWER(Severity.WARNING),
    REFERENCE_MISSING(Severity.BLOCKER),
    REFERENCE_INACTIVE(Severity.BLOCKER),
    DECISION_MISSING(Severity.BLOCKER),
    DECISION_DRAFT_PENDING(Severity.BLOCKER),
    QUESTION_SCHEMA_MISSING(Severity.BLOCKER),
    GROUP_MISSING(Severity.BLOCKER),
    GROUP_EMPTY(Severity.BLOCKER),
    GROUP_WITHOUT_ACCESS(Severity.BLOCKER),
    CONNECTOR_INCOMPLETE(Severity.BLOCKER),
    TEMPLATE_UNRESOLVABLE(Severity.BLOCKER),
    STEP_WITHOUT_ASSIGNEE(Severity.WARNING),
    GROUP_NO_KNOWN_MEMBER(Severity.WARNING),
    GROUP_PARTIAL_ACCESS(Severity.WARNING),
    LANGUAGE_MISSING(Severity.WARNING),
    TEMPLATE_UNKNOWN_FIELD(Severity.WARNING),
    ALLOWED_TEMPLATE_NOT_ACTIVE(Severity.WARNING),
    CALENDAR_WITHOUT_HOLIDAYS(Severity.WARNING),
    SLA_ALERTS_OFF(Severity.WARNING);

    public enum Severity {
        BLOCKER,
        WARNING
    }

    private final Severity severity;

    ReadinessCheck(Severity severity) {
        this.severity = severity;
    }

    public Severity severity() {
        return severity;
    }
}
