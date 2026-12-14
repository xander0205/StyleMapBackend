package co.stylemap.accesscontrol.domain;

/** Debe coincidir con la tabla permission (V2). */
public enum Permission {
    ORGANIZATION_READ, ORGANIZATION_MANAGE, BUSINESS_READ, BUSINESS_MANAGE, BRANCH_READ, BRANCH_MANAGE,
    STAFF_MANAGE, SCHEDULE_READ, SCHEDULE_MANAGE, AUDIT_READ, PLATFORM_ADMIN
}
