package co.stylemap.organizations.application;

import java.util.UUID;

/** Vistas de lectura del modulo organizations. No exponen tenant_id ni datos de otros contextos. */
public final class OrganizationModels {
    private OrganizationModels() {
    }

    public record OrganizationView(UUID id, String name) {
    }

    public record BrandView(UUID id, UUID organizationId, String name) {
    }

    public record BusinessView(UUID id, UUID brandId, String name, String legalName, String taxId, String status,
            String logoUrl) {
    }

    public record BranchView(UUID id, UUID businessId, String name, String addressLine, String city, String cityId,
            String department, String countryCode,
            String timezone, boolean appointmentsEnabled, boolean queueEnabled, boolean onlineBookingEnabled,
            String status, UUID operatingContextId, long version, String slug, String phone,
            java.math.BigDecimal latitude, java.math.BigDecimal longitude, java.time.LocalDate reopensOn,
            String closureReason, java.time.OffsetDateTime closedAt) {
    }

    /** Fila interna con la ubicacion jerarquica para autorizar. */
    record BusinessRow(UUID id, UUID tenantId, BusinessView view) {
    }

    record BranchRow(UUID id, UUID tenantId, UUID businessId, BranchView view) {
    }
}
