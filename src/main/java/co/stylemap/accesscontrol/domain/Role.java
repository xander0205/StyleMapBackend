package co.stylemap.accesscontrol.domain;

/** Debe coincidir con la tabla role (V2). */
public enum Role {
    PLATFORM_ADMIN(ScopeType.PLATFORM),
    ORGANIZATION_ADMIN(ScopeType.ORGANIZATION),
    BUSINESS_OWNER(ScopeType.BUSINESS),
    BUSINESS_ADMIN(ScopeType.BUSINESS),
    BRANCH_ADMIN(ScopeType.BRANCH),
    BRANCH_RECEPTION(ScopeType.BRANCH);

    private final ScopeType scope;

    Role(ScopeType scope) {
        this.scope = scope;
    }

    public ScopeType scope() {
        return scope;
    }
}
