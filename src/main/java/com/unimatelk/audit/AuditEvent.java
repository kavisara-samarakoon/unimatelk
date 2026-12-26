package com.unimatelk.audit;

public final class AuditEvent {
    private AuditEvent() {}

    public enum Action {
        ACCOUNT_ROLE_CHANGE(Target.ACCOUNT), ACCOUNT_STATUS_CHANGE(Target.ACCOUNT),
        AUTOMATED_RESTRICTION(Target.ACCOUNT), REPORT_RESOLVE(Target.REPORT),
        MODERATION_DECISION(Target.CASE), HOLD_PLACE(Target.CASE), HOLD_RELEASE(Target.CASE),
        USER_LIST_READ(Target.USER_LIST), USER_DETAIL_READ(Target.ACCOUNT),
        REPORT_LIST_READ(Target.REPORT_LIST), CASE_LIST_READ(Target.CASE_LIST),
        PROFILE_EXCEPTION_READ(Target.ACCOUNT), USER_SUMMARY_EXCEPTION_READ(Target.ACCOUNT),
        PROFILE_MEDIA_EXCEPTION_READ(Target.ACCOUNT),
        STAFF_MFA_ASSERT(Target.ACCOUNT), STAFF_MFA_STEP_UP(Target.ACCOUNT),
        STAFF_AUTHENTICATOR_REGISTER(Target.ACCOUNT), STAFF_AUTHENTICATOR_REMOVE(Target.ACCOUNT),
        STAFF_RECOVERY(Target.ACCOUNT), STAFF_SESSION_REVOKE(Target.ACCOUNT),
        STAFF_APPROVAL_GRANT(Target.ACCOUNT), STAFF_APPROVAL_REVOKE(Target.ACCOUNT);

        final Target target;
        Action(Target target) { this.target = target; }
    }

    enum Target { ACCOUNT, REPORT, CASE, USER_LIST, REPORT_LIST, CASE_LIST }
    enum ActorKind { STAFF, SYSTEM }
    enum Outcome { SUCCESS, NO_CHANGE, DISCLOSURE_INITIATED, DENIED, FAILED }

    public enum State {
        STUDENT, ADMIN, ACTIVE, TEMP_BLOCKED, BANNED, OPEN, RESOLVED;

        // Historic values outside the catalog are never copied into the audit trail.
        public static State known(String value) {
            for (State state : values()) {
                if (state.name().equals(value)) return state;
            }
            return null;
        }
    }

    public enum Reason {
        NO_ACTION, TEMP_BLOCK, BAN, UNBLOCK, REPORT_THRESHOLD, AUTHENTICATION_REQUIRED,
        ACCESS_DENIED, INVALID_INPUT, NOT_FOUND, CONFLICT, OPERATION_FAILED
    }
}
