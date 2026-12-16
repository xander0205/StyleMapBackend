package co.stylemap.payments.application;

import co.stylemap.accesscontrol.application.AccessPolicy;
import co.stylemap.accesscontrol.domain.Permission;
import co.stylemap.accesscontrol.domain.ResourceScope;
import co.stylemap.audit.application.AuditService;
import co.stylemap.audit.application.AuditService.Entry;
import co.stylemap.audit.application.AuditService.Outcome;
import co.stylemap.billing.application.Entitlements;
import co.stylemap.billing.application.Feature;
import co.stylemap.notifications.application.Outbox;
import co.stylemap.payments.application.PaymentGateway.Charge;
import co.stylemap.payments.application.PaymentGateway.ChargeResult;
import co.stylemap.payments.application.PaymentGateway.PseBank;
import co.stylemap.payments.application.PaymentGateway.PseRequest;
import co.stylemap.payments.application.PaymentGateway.PseStart;
import co.stylemap.payments.application.PaymentGateway.RefundResult;
import co.stylemap.shared.web.ApiException;
import co.stylemap.shared.web.NotFound;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Pagos por adaptador (local: pasarela simulada). Cada cobro y reembolso es idempotente por clave: repetir la
 * misma solicitud devuelve el mismo resultado y nunca cobra dos veces. Anticipos de citas, cobro de planes y
 * reembolsos (manuales del negocio y automaticos al cancelarse una cita con anticipo).
 */
@Service
public class PaymentService {

    public record PaymentView(UUID id, String purpose, UUID referenceId, String description, BigDecimal amount,
            BigDecimal refundedAmount, String currency, String status, String provider, String providerRef,
            String failureReason, OffsetDateTime createdAt, String method, String pseBankName, String redirectUrl) {
    }

    /** Datos PSE del pagador. El documento va al proveedor y no se guarda. */
    /** phone: celular del pagador (lo exige el proveedor real). acceptProviderTerms: acepto los terminos del proveedor. */
    public record PseDetails(String bankCode, String personType, String documentType, String documentNumber, String phone,
            Boolean acceptProviderTerms) {
    }

    /** Medio de pago: CARD (simulada, inmediata) o PSE (redireccion al banco; se confirma despues). */
    public record PayWith(String method, PseDetails pse, String simulate) {
        public static PayWith card(String simulate) {
            return new PayWith("CARD", null, simulate);
        }
    }

    /** Se publica (en la misma transaccion) cuando un pago queda aprobado, sea inmediato o confirmado despues. */
    public record PaymentApproved(UUID paymentId, String purpose, UUID referenceId, String itemCode, UUID payer) {
    }

    public record RefundView(UUID id, UUID paymentId, BigDecimal amount, String reason, String status, String providerRef,
            OffsetDateTime createdAt) {
    }

    /** Anticipo pendiente de una cita futura del cliente. */
    public record PendingDeposit(UUID appointmentId, String contextName, OffsetDateTime startsAt, BigDecimal total,
            int percent, BigDecimal amount, String currency, UUID pendingPaymentId, String pendingRedirectUrl) {
    }

    /** branchId null = espacio independiente del profesional. */
    public record DepositPolicy(UUID branchId, int depositPercent, boolean includedInPlan) {
    }

    /** Lo que se cobra: a quien, a que negocio y por que. */
    public record ChargeOrder(UUID tenantId, UUID businessId, UUID contextId, UUID payer, String purpose, UUID referenceId,
            String itemCode, String description, BigDecimal amount, String currency, String idempotencyKey, PayWith with,
            String returnPath) {
    }

    private static final java.util.Set<String> DOCUMENT_TYPES = java.util.Set.of("CC", "CE", "NIT", "PP", "TI");

    private static final String SELECT = """
            select id, purpose, reference_id, description, amount, refunded_amount, currency, status, provider, provider_ref,
                   failure_reason, created_at, method, pse_bank_name, redirect_url from payment
            """;

    private final JdbcClient jdbc;
    private final PaymentGateway gateway;
    private final AccessPolicy access;
    private final AuditService audit;
    private final Entitlements entitlements;
    private final Outbox outbox;
    private final Clock clock;
    private final ApplicationEventPublisher events;
    /**
     * ADR-0024: StyleMap solo cobra la suscripcion a la plataforma. Los anticipos de servicios (cobrar al cliente en
     * nombre de un negocio o profesional) quedan apagados por defecto; los pagos y reembolsos ya hechos se conservan.
     */
    private final boolean serviceDepositsEnabled;

    public PaymentService(JdbcClient jdbc, PaymentGateway gateway, AccessPolicy access, AuditService audit,
            Entitlements entitlements, Outbox outbox, Clock clock, ApplicationEventPublisher events,
            @org.springframework.beans.factory.annotation.Value("${stylemap.payments.service-deposits-enabled:false}")
            boolean serviceDepositsEnabled) {
        this.serviceDepositsEnabled = serviceDepositsEnabled;
        this.events = events;
        this.jdbc = jdbc;
        this.gateway = gateway;
        this.access = access;
        this.audit = audit;
        this.entitlements = entitlements;
        this.outbox = outbox;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ cobro generico (idempotente)

    /**
     * Cobra y registra. Si la clave ya se uso, devuelve el pago existente sin volver a llamar a la pasarela.
     * Tarjeta (simulada): resultado inmediato. PSE: queda PENDING con la URL del banco; se confirma despues.
     */
    @Transactional
    public PaymentView charge(ChargeOrder o) {
        Optional<PaymentView> existing = byKey(o.payer(), o.idempotencyKey());
        if (existing.isPresent()) {
            PaymentView p = existing.get();
            if (!p.referenceId().equals(o.referenceId()) || !p.purpose().equals(o.purpose())) {
                throw new ApiException(HttpStatus.CONFLICT, "IDEMPOTENCY_KEY_REUSED",
                        "Esa clave de idempotencia ya se usó para otro pago.");
            }
            return p;
        }
        PayWith with = o.with() == null ? PayWith.card(null) : o.with();
        String method = with.method() == null || with.method().isBlank() ? "CARD" : with.method().trim().toUpperCase(java.util.Locale.ROOT);
        UUID id = UUID.randomUUID();
        if ("PSE".equals(method)) {
            PseDetails pse = validPse(with.pse());
            PseBank bank = gateway.pseBanks().stream().filter(b -> b.code().equals(pse.bankCode())).findFirst().orElseThrow();
            PseStart start = gateway.startPse(new PseRequest(id, o.amount(), o.currency(), o.description(), o.idempotencyKey(),
                    bank.code(), pse.personType(), pse.documentType(), pse.documentNumber(), o.returnPath(), payer(o.payer(), pse)));
            int inserted = insert(o, id, "PENDING", "PSE", start.providerRef(), null, bank, pse.personType(), start.redirectUrl());
            if (inserted == 0) {
                return byKey(o.payer(), o.idempotencyKey()).orElseThrow();
            }
            audit.record(new Entry(o.payer(), "PAYMENT_STARTED", "payment", id, o.tenantId(), o.contextId(), Outcome.SUCCESS, null,
                    Map.of("purpose", o.purpose(), "amount", o.amount().toPlainString(), "method", "PSE", "bank", bank.name(),
                            "provider", gateway.provider())));
            return byId(id);
        }
        if (!"CARD".equals(method)) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "INVALID_PAYMENT_METHOD", "Medio de pago no soportado.");
        }
        ChargeResult r = gateway.charge(new Charge(o.amount(), o.currency(), o.description(), o.idempotencyKey(), with.simulate()));
        int inserted = insert(o, id, r.approved() ? "APPROVED" : "DECLINED", "CARD", r.providerRef(), r.failureReason(), null, null, null);
        if (inserted == 0) {
            return byKey(o.payer(), o.idempotencyKey()).orElseThrow();
        }
        jdbc.sql("update payment set settled_at = :now where id = :id").param("now", now()).param("id", id).update();
        settled(id, o.tenantId(), o.contextId(), o.payer(), o.purpose(), o.referenceId(), o.itemCode(), o.amount(), r.approved(),
                r.failureReason(), "CARD");
        return byId(id);
    }

    private int insert(ChargeOrder o, UUID id, String status, String method, String providerRef, String failure, PseBank bank,
            String personType, String redirect) {
        return jdbc.sql("""
                insert into payment (id, tenant_id, business_id, operating_context_id, payer_user_id, purpose, reference_id,
                                     item_code, description, amount, currency, status, provider, provider_ref, failure_reason,
                                     idempotency_key, method, pse_bank_code, pse_bank_name, pse_person_type, redirect_url,
                                     created_at, updated_at)
                values (:id, :t, :b, :ctx, :payer, :purpose, :ref, :item, :d, :amount, :cur, :status, :provider, :pref, :fail,
                        :key, :method, :bank, :bankName, :person, :redirect, :now, :now)
                on conflict (payer_user_id, idempotency_key) do nothing
                """).param("id", id).param("t", o.tenantId()).param("b", o.businessId()).param("ctx", o.contextId())
                .param("payer", o.payer()).param("purpose", o.purpose()).param("ref", o.referenceId()).param("item", o.itemCode())
                .param("d", o.description()).param("amount", o.amount()).param("cur", o.currency()).param("status", status)
                .param("provider", gateway.provider()).param("pref", providerRef).param("fail", failure)
                .param("key", o.idempotencyKey()).param("method", method).param("bank", bank == null ? null : bank.code())
                .param("bankName", bank == null ? null : bank.name()).param("person", personType).param("redirect", redirect)
                .param("now", now()).update();
    }

    /** Efectos de un pago resuelto: auditoria, aviso al pagador y, si se aprobo, el evento para aplicar lo comprado. */
    private void settled(UUID id, UUID tenant, UUID context, UUID payer, String purpose, UUID reference, String item,
            BigDecimal amount, boolean approved, String failure, String method) {
        audit.record(new Entry(payer, approved ? "PAYMENT_APPROVED" : "PAYMENT_DECLINED", "payment", id, tenant, context,
                approved ? Outcome.SUCCESS : Outcome.FAILED, failure,
                Map.of("purpose", purpose, "amount", amount.toPlainString(), "provider", gateway.provider(), "method", method)));
        outbox.publish("payment", id, approved ? "PAYMENT_APPROVED" : "PAYMENT_DECLINED", tenant, "payment.result:" + id,
                Map.of("paymentId", id.toString()));
        if (approved) {
            events.publishEvent(new PaymentApproved(id, purpose, reference, item, payer));
        }
    }

    private PseDetails validPse(PseDetails pse) {
        if (pse == null) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "PSE_DETAILS_REQUIRED",
                    "Para pagar por PSE elige tu banco, el tipo de persona y tu documento.");
        }
        if (pse.bankCode() == null || gateway.pseBanks().stream().noneMatch(b -> b.code().equals(pse.bankCode()))) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "PSE_BANK_INVALID", "Elige un banco de la lista.");
        }
        if (!"NATURAL".equals(pse.personType()) && !"JURIDICA".equals(pse.personType())) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "PSE_PERSON_TYPE_INVALID", "Elige persona natural o jurídica.");
        }
        if (pse.documentType() == null || !DOCUMENT_TYPES.contains(pse.documentType())
                || pse.documentNumber() == null || !pse.documentNumber().matches("[0-9A-Za-z]{5,15}")) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "PSE_DOCUMENT_INVALID",
                    "Revisa el tipo y el número de documento (5 a 15 letras o números).");
        }
        if (pse.phone() != null && !pse.phone().isBlank() && !pse.phone().matches("\\+?[0-9 ]{7,16}")) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "PSE_PHONE_INVALID", "Revisa el número de celular.");
        }
        if (gateway.terms().required() && !Boolean.TRUE.equals(pse.acceptProviderTerms())) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "PROVIDER_TERMS_REQUIRED",
                    "Para pagar debes aceptar el reglamento y la autorización de datos de la pasarela de pagos.");
        }
        return pse;
    }

    /** Datos del pagador para el proveedor (correo, nombre y celular). El celular es obligatorio con un proveedor real. */
    private PaymentGateway.Payer payer(UUID userId, PseDetails pse) {
        record U(String email, String name, String phone) {
        }
        U u = jdbc.sql("""
                select a.email, p.full_name, p.phone from user_account a left join user_profile p on p.user_id = a.id
                where a.id = :u
                """).param("u", userId).query((rs, n) -> new U(rs.getString(1), rs.getString(2), rs.getString(3)))
                .optional().orElseThrow(NotFound::resource);
        String phone = pse.phone() != null && !pse.phone().isBlank() ? pse.phone().trim() : u.phone();
        if (!gateway.simulatedBank() && (phone == null || phone.isBlank())) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "PSE_PHONE_REQUIRED",
                    "Escribe tu número de celular: la pasarela de pagos lo exige para PSE.");
        }
        return new PaymentGateway.Payer(u.email(), u.name() == null || u.name().isBlank() ? u.email() : u.name(), phone,
                currentClientIp());
    }

    private static String currentClientIp() {
        if (org.springframework.web.context.request.RequestContextHolder.getRequestAttributes()
                instanceof org.springframework.web.context.request.ServletRequestAttributes a) {
            return a.getRequest().getRemoteAddr();
        }
        return null;
    }

    /** Lo que la pantalla de pago necesita saber de la pasarela configurada. */
    public record PaymentsInfo(String provider, boolean sandbox, boolean simulatedBank, boolean termsRequired, String termsUrl,
            String personalDataUrl, boolean phoneRequired) {
    }

    public PaymentsInfo info() {
        PaymentGateway.ProviderTerms t = gateway.terms();
        return new PaymentsInfo(gateway.provider(), gateway.sandbox(), gateway.simulatedBank(), t.required(), t.termsUrl(),
                t.personalDataUrl(), !gateway.simulatedBank());
    }

    @Transactional(readOnly = true)
    public List<PseBank> pseBanks() {
        return gateway.pseBanks();
    }

    /**
     * Confirma un pago PSE pendiente (idempotente: si ya se resolvio, no cambia nada). Lo usan el "banco simulado"
     * local y, con un proveedor real, su webhook firmado via {@link #settleFromProvider}.
     */
    @Transactional
    public PaymentView settle(UUID paymentId, boolean approved, String failureReason) {
        return settle(paymentId, approved, failureReason, false);
    }

    /**
     * lateApproval: el proveedor confirmo la aprobacion de un pago que aqui ya habia vencido (el banco tardo mas que
     * el plazo). Se aplica igual para no dejar cobrado algo que no se entrego.
     */
    private PaymentView settle(UUID paymentId, boolean approved, String failureReason, boolean lateApproval) {
        record P(String status, UUID tenant, UUID context, UUID payer, String purpose, UUID reference, String item,
                BigDecimal amount, String method) {
        }
        P p = jdbc.sql("""
                select status, tenant_id, operating_context_id, payer_user_id, purpose, reference_id, item_code, amount, method
                from payment where id = :id for update
                """).param("id", paymentId).query((rs, n) -> new P(rs.getString(1), rs.getObject(2, UUID.class),
                rs.getObject(3, UUID.class), rs.getObject(4, UUID.class), rs.getString(5), rs.getObject(6, UUID.class),
                rs.getString(7), rs.getBigDecimal(8), rs.getString(9))).optional().orElseThrow(NotFound::resource);
        boolean late = lateApproval && approved && "EXPIRED".equals(p.status());
        if (!"PENDING".equals(p.status()) && !late) {
            return byId(paymentId);
        }
        String reason = approved ? null : (failureReason == null || failureReason.isBlank() ? "Rechazado por el banco" : failureReason);
        jdbc.sql("update payment set status = :s, failure_reason = :f, settled_at = :now, updated_at = :now where id = :id")
                .param("s", approved ? "APPROVED" : "DECLINED").param("f", reason).param("now", now()).param("id", paymentId).update();
        settled(paymentId, p.tenant(), p.context(), p.payer(), p.purpose(), p.reference(), p.item(), p.amount(), approved, reason,
                p.method());
        return byId(paymentId);
    }

    /** Punto de entrada para el webhook de un proveedor real (tras validar su firma en el adaptador). */
    @Transactional
    public Optional<PaymentView> settleFromProvider(String providerRef, boolean approved, String failureReason) {
        return jdbc.sql("select id from payment where provider = :p and provider_ref = :r").param("p", gateway.provider())
                .param("r", providerRef).query(UUID.class).optional().map(id -> settle(id, approved, failureReason, true));
    }

    /**
     * Aplica un estado informado por el proveedor (webhook validado o consulta de respaldo). Idempotente: un evento
     * repetido no cambia nada. Si el valor no coincide con el pago registrado, no se aprueba y queda en la auditoria.
     */
    @Transactional
    public Optional<PaymentView> applyProviderStatus(PaymentGateway.ProviderStatus s) {
        if (s == null || s.providerRef() == null || !s.isFinal()) {
            return Optional.empty();
        }
        record P(UUID id, BigDecimal amount, UUID tenant, UUID payer) {
        }
        Optional<P> found = jdbc.sql("select id, amount, tenant_id, payer_user_id from payment where provider = :p and provider_ref = :r")
                .param("p", gateway.provider()).param("r", s.providerRef())
                .query((rs, n) -> new P(rs.getObject(1, UUID.class), rs.getBigDecimal(2), rs.getObject(3, UUID.class),
                        rs.getObject(4, UUID.class))).optional();
        if (found.isEmpty()) {
            return Optional.empty();
        }
        P p = found.get();
        if (s.amountInCents() != null && p.amount().movePointRight(2).longValue() != s.amountInCents()) {
            audit.record(new Entry(p.payer(), "PAYMENT_AMOUNT_MISMATCH", "payment", p.id(), p.tenant(), null, Outcome.DENIED,
                    "El valor informado por el proveedor no coincide", Map.of("providerAmountInCents", s.amountInCents().toString(),
                            "provider", gateway.provider())));
            return Optional.of(byId(p.id()));
        }
        return Optional.of(settle(p.id(), "APPROVED".equals(s.status()), s.reason(), true));
    }

    /**
     * Respaldo del webhook: consulta al proveedor el estado de un pago PSE pendiente (o vencido aqui) y lo aplica. Lo usa
     * la pagina de resultado al volver del banco. Con la pasarela simulada solo devuelve el estado actual.
     */
    @Transactional
    public PaymentView check(UUID actor, UUID paymentId) {
        PaymentView current = get(actor, paymentId);
        if (!gateway.simulatedBank() && "PSE".equals(current.method()) && current.providerRef() != null
                && ("PENDING".equals(current.status()) || "EXPIRED".equals(current.status()))
                && gateway.provider().equals(current.provider())) {
            gateway.status(current.providerRef()).ifPresent(this::applyProviderStatus);
        }
        return byId(paymentId);
    }

    /** Solo con la pasarela simulada: el pagador "responde" en el banco de prueba. */
    @Transactional
    public PaymentView simulatedBankDecision(UUID actor, UUID paymentId, boolean approve) {
        if (!gateway.simulatedBank()) {
            throw NotFound.resource();
        }
        PaymentView p = jdbc.sql(SELECT + " where id = :id and payer_user_id = :u and method = 'PSE'").param("id", paymentId)
                .param("u", actor).query(PaymentService::map).optional().orElseThrow(NotFound::resource);
        return settle(p.id(), approve, approve ? null : "Rechazado en el banco (simulación)");
    }

    /**
     * Respaldo del webhook para pagos PSE pendientes con un proveedor real: consulta su estado y aplica las respuestas
     * finales. Cubre el evento que llega antes de que el pago quede guardado (el banco de prueba aprueba en segundos) y
     * el pagador que no vuelve a la pagina de resultado. Solo mira pagos con al menos {@code minAge} de creados y aun
     * dentro de {@code maxAge}; los mas viejos los resuelve {@link #expirePending}. Idempotente.
     */
    @Transactional
    public int reconcilePending(Duration minAge, Duration maxAge) {
        if (gateway.simulatedBank()) {
            return 0;
        }
        List<String> refs = jdbc.sql("""
                select provider_ref from payment where status = 'PENDING' and provider = :p and provider_ref is not null
                  and created_at <= :newest and created_at > :oldest order by created_at limit 50
                """).param("p", gateway.provider()).param("newest", now().minus(minAge)).param("oldest", now().minus(maxAge))
                .query(String.class).list();
        int settled = 0;
        for (String ref : refs) {
            Optional<PaymentGateway.ProviderStatus> s;
            try {
                s = gateway.status(ref);
            } catch (RuntimeException e) {
                continue; // proveedor caido: se reintenta en la siguiente pasada
            }
            if (s.isPresent() && s.get().isFinal() && applyProviderStatus(s.get()).isPresent()) {
                settled++;
            }
        }
        return settled;
    }

    /**
     * Pagos PSE que nunca se confirmaron: pasan a EXPIRED y se avisa al pagador. Idempotente. Con un proveedor real
     * primero se consulta su estado: si ya tiene respuesta final se aplica esa en vez de vencerlo.
     */
    @Transactional
    public int expirePending(Duration ttl) {
        record P(UUID id, UUID tenant, UUID payer, String providerRef, String provider) {
        }
        List<P> stale = jdbc.sql("""
                select id, tenant_id, payer_user_id, provider_ref, provider from payment where status = 'PENDING' and created_at <= :limit
                for update skip locked
                """).param("limit", now().minus(ttl)).query((rs, n) -> new P(rs.getObject(1, UUID.class),
                rs.getObject(2, UUID.class), rs.getObject(3, UUID.class), rs.getString(4), rs.getString(5))).list();
        int expired = 0;
        for (P p : stale) {
            if (!gateway.simulatedBank() && p.providerRef() != null && gateway.provider().equals(p.provider())) {
                Optional<PaymentGateway.ProviderStatus> s = gateway.status(p.providerRef());
                if (s.isPresent() && s.get().isFinal()) {
                    applyProviderStatus(s.get());
                    continue;
                }
            }
            expired++;
            jdbc.sql("""
                    update payment set status = 'EXPIRED', failure_reason = 'El pago no se completó en el banco a tiempo',
                        settled_at = :now, updated_at = :now where id = :id
                    """).param("now", now()).param("id", p.id()).update();
            audit.record(new Entry(p.payer(), "PAYMENT_EXPIRED", "payment", p.id(), p.tenant(), null, Outcome.FAILED,
                    "Sin confirmación del banco", Map.of()));
            outbox.publish("payment", p.id(), "PAYMENT_EXPIRED", p.tenant(), "payment.expired:" + p.id(),
                    Map.of("paymentId", p.id().toString()));
        }
        return expired;
    }

    /** Estado de un pago: lo ve el pagador, quien administra el negocio que lo recibe o el profesional dueno del espacio. */
    @Transactional(readOnly = true)
    public PaymentView get(UUID actor, UUID paymentId) {
        Row p = jdbc.sql("""
                select id, tenant_id, business_id, payer_user_id, purpose, amount, refunded_amount, status, provider_ref,
                       operating_context_id from payment where id = :id
                """).param("id", paymentId).query(PaymentService::mapRow).optional().orElseThrow(NotFound::resource);
        requireCanSee(actor, p);
        return byId(paymentId);
    }

    // ------------------------------------------------------------------ anticipos

    /** false (por defecto): StyleMap no cobra servicios de negocios ni profesionales, solo la suscripcion. */
    public boolean serviceDepositsEnabled() {
        return serviceDepositsEnabled;
    }

    private void requireServiceDeposits() {
        if (!serviceDepositsEnabled) {
            throw new ApiException(HttpStatus.CONFLICT, "SERVICE_PAYMENTS_DISABLED",
                    "StyleMap no cobra los servicios: el negocio o el profesional te cobra directamente al atenderte.");
        }
    }

    @Transactional(readOnly = true)
    public DepositPolicy depositPolicy(UUID actor, UUID branchId) {
        Loc loc = branchLoc(branchId);
        access.require(actor, Permission.BRANCH_READ, ResourceScope.branch(loc.tenant(), loc.business(), branchId), "branch", branchId);
        if (!serviceDepositsEnabled) {
            return new DepositPolicy(branchId, 0, false);
        }
        return new DepositPolicy(branchId, depositPercent(loc.context()), entitlements.enabled(loc.business(), Feature.APPOINTMENT_DEPOSITS));
    }

    @Transactional
    public DepositPolicy updateDepositPolicy(UUID actor, UUID branchId, int percent) {
        Loc loc = branchLoc(branchId);
        access.require(actor, Permission.BRANCH_MANAGE, ResourceScope.branch(loc.tenant(), loc.business(), branchId), "branch", branchId);
        validPercent(percent);
        if (percent > 0) {
            requireServiceDeposits();
            entitlements.requireFeature(loc.business(), Feature.APPOINTMENT_DEPOSITS);
        }
        savePercent(actor, loc.context(), loc.tenant(), percent);
        return new DepositPolicy(branchId, percent, entitlements.enabled(loc.business(), Feature.APPOINTMENT_DEPOSITS));
    }

    /** Anticipo de la agenda independiente: lo decide el profesional con SU plan (no el de los negocios). */
    @Transactional(readOnly = true)
    public DepositPolicy independentDepositPolicy(UUID professional) {
        UUID ctx = independentContext(professional);
        if (!serviceDepositsEnabled) {
            return new DepositPolicy(null, 0, false);
        }
        return new DepositPolicy(null, depositPercent(ctx), entitlements.professionalEnabled(professional, Feature.INDEPENDENT_DEPOSITS));
    }

    @Transactional
    public DepositPolicy updateIndependentDepositPolicy(UUID professional, int percent) {
        UUID ctx = independentContext(professional);
        validPercent(percent);
        if (percent > 0) {
            requireServiceDeposits();
            entitlements.requireProfessionalFeature(professional, Feature.INDEPENDENT_DEPOSITS);
        }
        savePercent(professional, ctx, null, percent);
        return new DepositPolicy(null, percent, entitlements.professionalEnabled(professional, Feature.INDEPENDENT_DEPOSITS));
    }

    private static void validPercent(int percent) {
        if (percent < 0 || percent > 100) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "INVALID_PERCENT", "El anticipo va de 0 a 100 %.");
        }
    }

    private void savePercent(UUID actor, UUID ctx, UUID tenant, int percent) {
        jdbc.sql("""
                insert into booking_policy (operating_context_id, deposit_percent, updated_by) values (:ctx, :p, :by)
                on conflict (operating_context_id) do update set deposit_percent = excluded.deposit_percent,
                    updated_by = excluded.updated_by, updated_at = now()
                """).param("ctx", ctx).param("p", percent).param("by", actor).update();
        audit.record(new Entry(actor, "DEPOSIT_POLICY_UPDATED", "operating_context", ctx, tenant, ctx,
                Outcome.SUCCESS, null, Map.of("depositPercent", percent)));
    }

    /** El anticipo aplica si el plan de quien recibe el pago lo incluye (negocio o profesional independiente). */
    private boolean depositsEnabled(UUID business, UUID independentOwner) {
        return business != null ? entitlements.enabled(business, Feature.APPOINTMENT_DEPOSITS)
                : independentOwner != null && entitlements.professionalEnabled(independentOwner, Feature.INDEPENDENT_DEPOSITS);
    }

    /** Citas futuras del cliente que piden anticipo y aun no lo tienen pagado (con el pago PSE en curso, si lo hay). */
    @Transactional(readOnly = true)
    public List<PendingDeposit> pendingDeposits(UUID customer) {
        record R(PendingDeposit d, UUID business, UUID owner) {
        }
        if (!serviceDepositsEnabled) {
            return List.of();
        }
        return jdbc.sql("""
                select a.id, oc.display_name, a.starts_at, a.total_price, bp.deposit_percent, a.currency, b.business_id,
                       oc.owner_user_id,
                       (select p.id from payment p where p.reference_id = a.id and p.purpose = 'APPOINTMENT_DEPOSIT'
                          and p.status = 'PENDING' and p.payer_user_id = a.customer_user_id order by p.created_at desc limit 1),
                       (select p.redirect_url from payment p where p.reference_id = a.id and p.purpose = 'APPOINTMENT_DEPOSIT'
                          and p.status = 'PENDING' and p.payer_user_id = a.customer_user_id order by p.created_at desc limit 1)
                from appointment a
                join operating_context oc on oc.id = a.operating_context_id
                join booking_policy bp on bp.operating_context_id = a.operating_context_id and bp.deposit_percent > 0
                left join branch b on b.id = a.branch_id
                where a.customer_user_id = :c and a.status = 'CONFIRMED' and a.starts_at > :now and a.total_price > 0
                  and not exists (select 1 from payment p where p.reference_id = a.id and p.purpose = 'APPOINTMENT_DEPOSIT'
                                  and p.status in ('APPROVED', 'PARTIALLY_REFUNDED'))
                order by a.starts_at
                """).param("c", customer).param("now", now())
                .query((rs, n) -> new R(new PendingDeposit(rs.getObject(1, UUID.class), rs.getString(2),
                        rs.getObject(3, OffsetDateTime.class), rs.getBigDecimal(4), rs.getInt(5),
                        deposit(rs.getBigDecimal(4), rs.getInt(5)), rs.getString(6), rs.getObject(9, UUID.class),
                        rs.getString(10)), rs.getObject(7, UUID.class), rs.getObject(8, UUID.class)))
                .list().stream()
                .filter(r -> depositsEnabled(r.business(), r.owner()))
                .map(R::d).toList();
    }

    @Transactional
    public PaymentView payDeposit(UUID customer, UUID appointmentId, String idempotencyKey, String simulate) {
        return payDeposit(customer, appointmentId, idempotencyKey, PayWith.card(simulate));
    }

    @Transactional
    public PaymentView payDeposit(UUID customer, UUID appointmentId, String idempotencyKey, PayWith with) {
        requireServiceDeposits();
        requireKey(idempotencyKey);
        Optional<PaymentView> repeated = byKey(customer, idempotencyKey);
        if (repeated.isPresent()) {
            return repeated.get();
        }
        record Appt(UUID customer, String status, UUID context, UUID tenant, UUID business, BigDecimal total, String currency,
                String place, UUID owner) {
        }
        Appt a = jdbc.sql("""
                select a.customer_user_id, a.status, a.operating_context_id, a.tenant_id, b.business_id, a.total_price,
                       a.currency, oc.display_name, oc.owner_user_id
                from appointment a join operating_context oc on oc.id = a.operating_context_id
                left join branch b on b.id = a.branch_id where a.id = :id for update of a
                """).param("id", appointmentId)
                .query((rs, n) -> new Appt(rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, UUID.class),
                        rs.getObject(4, UUID.class), rs.getObject(5, UUID.class), rs.getBigDecimal(6), rs.getString(7),
                        rs.getString(8), rs.getObject(9, UUID.class))).optional()
                .filter(x -> x.customer().equals(customer)).orElseThrow(NotFound::resource);
        if (!"CONFIRMED".equals(a.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "APPOINTMENT_NOT_PAYABLE", "Solo se paga el anticipo de un turno confirmado.");
        }
        int percent = depositPercent(a.context());
        if (percent == 0 || a.total().signum() == 0) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "DEPOSIT_NOT_REQUIRED", "Este turno no pide anticipo.");
        }
        if (a.business() != null) {
            entitlements.requireFeature(a.business(), Feature.APPOINTMENT_DEPOSITS);
        } else if (!depositsEnabled(null, a.owner())) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "DEPOSIT_NOT_REQUIRED", "Este turno no pide anticipo.");
        }
        Boolean paid = jdbc.sql("""
                select exists(select 1 from payment where reference_id = :id and purpose = 'APPOINTMENT_DEPOSIT'
                              and status in ('APPROVED', 'PARTIALLY_REFUNDED'))
                """).param("id", appointmentId).query(Boolean.class).single();
        if (paid) {
            throw new ApiException(HttpStatus.CONFLICT, "DEPOSIT_ALREADY_PAID", "El anticipo de este turno ya está pagado.");
        }
        Boolean inProgress = jdbc.sql("""
                select exists(select 1 from payment where reference_id = :id and purpose = 'APPOINTMENT_DEPOSIT' and status = 'PENDING')
                """).param("id", appointmentId).query(Boolean.class).single();
        if (inProgress) {
            throw new ApiException(HttpStatus.CONFLICT, "PAYMENT_IN_PROGRESS",
                    "Ya hay un pago PSE en curso para este turno. Termínalo en tu banco o espera a que venza.");
        }
        return charge(new ChargeOrder(a.tenant(), a.business(), a.context(), customer, "APPOINTMENT_DEPOSIT", appointmentId, null,
                "Anticipo " + percent + " % turno en " + a.place(), deposit(a.total(), percent), a.currency(), idempotencyKey,
                with, "/cliente"));
    }

    @Transactional(readOnly = true)
    public List<PaymentView> mine(UUID payer) {
        return jdbc.sql(SELECT + " where payer_user_id = :u order by created_at desc limit 50").param("u", payer)
                .query(PaymentService::map).list();
    }

    @Transactional(readOnly = true)
    public List<PaymentView> forBusiness(UUID actor, UUID businessId) {
        UUID tenant = businessTenant(businessId);
        access.require(actor, Permission.BUSINESS_READ, ResourceScope.business(tenant, businessId), "business", businessId);
        return jdbc.sql(SELECT + " where business_id = :b order by created_at desc limit 100").param("b", businessId)
                .query(PaymentService::map).list();
    }

    /** Pagos que recibe la agenda independiente del profesional (anticipos de sus clientes). */
    @Transactional(readOnly = true)
    public List<PaymentView> forIndependent(UUID professional) {
        return jdbc.sql(SELECT + " where operating_context_id = :c and business_id is null order by created_at desc limit 100")
                .param("c", independentContext(professional)).query(PaymentService::map).list();
    }

    // ------------------------------------------------------------------ reembolsos

    /**
     * Reembolso manual. Anticipos: lo hace el negocio (BUSINESS_MANAGE). Pagos de plan: solo la plataforma.
     * amount null = todo lo que queda por reembolsar.
     */
    @Transactional
    public RefundView refund(UUID actor, UUID paymentId, BigDecimal amount, String reason, String idempotencyKey) {
        requireKey(idempotencyKey);
        Row p = row(paymentId).orElseThrow(NotFound::resource);
        if ("SUBSCRIPTION".equals(p.purpose())) {
            access.require(actor, Permission.PLATFORM_ADMIN, new ResourceScope(null, null, null, null), "payment", paymentId);
        } else if (p.business() != null) {
            access.require(actor, Permission.BUSINESS_MANAGE, ResourceScope.business(p.tenant(), p.business()), "payment", paymentId);
        } else if (!actor.equals(contextOwner(p.context()))) {
            throw NotFound.resource();     // anticipo de agenda independiente: solo su profesional lo reembolsa
        }
        return doRefund(actor, p, amount, reason, idempotencyKey);
    }

    /** Reembolso automatico del anticipo cuando la cita se cancela (lo llama el worker del outbox; idempotente). */
    @Transactional
    public Optional<RefundView> refundDepositOnCancellation(UUID appointmentId) {
        return jdbc.sql("select id from payment where reference_id = :a and purpose = 'APPOINTMENT_DEPOSIT' and status in ('APPROVED', 'PARTIALLY_REFUNDED')")
                .param("a", appointmentId).query(UUID.class).optional()
                .flatMap(this::row)
                .map(p -> doRefund(null, p, null, "Cancelación del turno", "auto-cancel:" + appointmentId));
    }

    private RefundView doRefund(UUID actor, Row p, BigDecimal requested, String reason, String key) {
        Optional<RefundView> existing = jdbc.sql("""
                select id, payment_id, amount, reason, status, provider_ref, created_at from refund
                where payment_id = :p and idempotency_key = :k
                """).param("p", p.id()).param("k", key).query(PaymentService::mapRefund).optional();
        if (existing.isPresent()) {
            return existing.get();
        }
        if (!List.of("APPROVED", "PARTIALLY_REFUNDED").contains(p.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "PAYMENT_NOT_REFUNDABLE", "Este pago no tiene saldo para reembolsar.");
        }
        BigDecimal available = p.amount().subtract(p.refunded());
        BigDecimal amount = requested == null ? available : requested.setScale(2, RoundingMode.HALF_UP);
        if (amount.signum() <= 0 || amount.compareTo(available) > 0) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "INVALID_REFUND_AMOUNT",
                    "El reembolso debe ser mayor que cero y como máximo " + available.toPlainString() + ".");
        }
        if (reason == null || reason.isBlank()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "REASON_REQUIRED", "Indica el motivo del reembolso.");
        }
        RefundResult r = gateway.refund(p.providerRef(), amount, key);
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                insert into refund (id, payment_id, amount, reason, status, provider_ref, idempotency_key, requested_by, created_at)
                values (:id, :p, :a, :r, :s, :ref, :k, :by, :now)
                """).param("id", id).param("p", p.id()).param("a", amount).param("r", reason.trim())
                .param("s", r.succeeded() ? "SUCCEEDED" : "FAILED").param("ref", r.providerRef()).param("k", key)
                .param("by", actor).param("now", now()).update();
        if (r.succeeded()) {
            BigDecimal refunded = p.refunded().add(amount);
            jdbc.sql("update payment set refunded_amount = :r, status = :s, updated_at = :now where id = :id")
                    .param("r", refunded).param("s", refunded.compareTo(p.amount()) == 0 ? "REFUNDED" : "PARTIALLY_REFUNDED")
                    .param("now", now()).param("id", p.id()).update();
            outbox.publish("payment", p.id(), "REFUND_ISSUED", p.tenant(), "refund:" + id,
                    Map.of("refundId", id.toString(), "amount", amount.toPlainString()));
        }
        audit.record(new Entry(actor, "REFUND_" + (r.succeeded() ? "ISSUED" : "FAILED"), "payment", p.id(), p.tenant(), null,
                r.succeeded() ? Outcome.SUCCESS : Outcome.FAILED, reason, Map.of("amount", amount.toPlainString(),
                "automatic", actor == null)));
        return new RefundView(id, p.id(), amount, reason.trim(), r.succeeded() ? "SUCCEEDED" : "FAILED", r.providerRef(),
                now());
    }

    @Transactional
    public List<RefundView> refunds(UUID actor, UUID paymentId) {
        Row p = row(paymentId).orElseThrow(NotFound::resource);
        requireCanSee(actor, p);
        return jdbc.sql("select id, payment_id, amount, reason, status, provider_ref, created_at from refund where payment_id = :p order by created_at")
                .param("p", paymentId).query(PaymentService::mapRefund).list();
    }

    // ------------------------------------------------------------------ helpers

    public static BigDecimal deposit(BigDecimal total, int percent) {
        return total.multiply(BigDecimal.valueOf(percent)).divide(BigDecimal.valueOf(100), 0, RoundingMode.HALF_UP)
                .setScale(2, RoundingMode.UNNECESSARY);
    }

    private record Row(UUID id, UUID tenant, UUID business, UUID payer, String purpose, BigDecimal amount, BigDecimal refunded,
            String status, String providerRef, UUID context) {
    }

    private void requireCanSee(UUID actor, Row p) {
        if (p.payer().equals(actor)) {
            return;
        }
        if (p.business() != null) {
            access.require(actor, Permission.BUSINESS_READ, ResourceScope.business(p.tenant(), p.business()), "payment", p.id());
        } else if (p.context() == null || !actor.equals(contextOwner(p.context()))) {
            throw NotFound.resource();
        }
    }

    private UUID contextOwner(UUID context) {
        return context == null ? null : jdbc.sql("select owner_user_id from operating_context where id = :c and type = 'INDEPENDENT'")
                .param("c", context).query(UUID.class).optional().orElse(null);
    }

    private UUID independentContext(UUID professional) {
        return jdbc.sql("select id from operating_context where owner_user_id = :u and type = 'INDEPENDENT'").param("u", professional)
                .query(UUID.class).optional().orElseThrow(() -> new ApiException(HttpStatus.CONFLICT,
                        "INDEPENDENT_WORKSPACE_REQUIRED", "Primero crea tu espacio independiente."));
    }

    private static Row mapRow(ResultSet rs, int n) throws SQLException {
        return new Row(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class),
                rs.getObject(4, UUID.class), rs.getString(5), rs.getBigDecimal(6), rs.getBigDecimal(7), rs.getString(8),
                rs.getString(9), rs.getObject(10, UUID.class));
    }

    private record Loc(UUID context, UUID tenant, UUID business) {
    }

    private Optional<Row> row(UUID id) {
        return jdbc.sql("""
                select id, tenant_id, business_id, payer_user_id, purpose, amount, refunded_amount, status, provider_ref,
                       operating_context_id
                from payment where id = :id for update
                """).param("id", id).query(PaymentService::mapRow).optional();
    }

    private Optional<PaymentView> byKey(UUID payer, String key) {
        return jdbc.sql(SELECT + " where payer_user_id = :u and idempotency_key = :k").param("u", payer).param("k", key)
                .query(PaymentService::map).optional();
    }

    public PaymentView byId(UUID id) {
        return jdbc.sql(SELECT + " where id = :id").param("id", id).query(PaymentService::map).single();
    }

    private Loc branchLoc(UUID branchId) {
        return jdbc.sql("""
                select c.id, c.tenant_id, b.business_id from operating_context c join branch b on b.id = c.branch_id
                where c.branch_id = :b and c.type = 'BUSINESS_BRANCH'
                """).param("b", branchId)
                .query((rs, i) -> new Loc(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class)))
                .optional().orElseThrow(NotFound::resource);
    }

    private int depositPercent(UUID context) {
        return jdbc.sql("select deposit_percent from booking_policy where operating_context_id = :c").param("c", context)
                .query(Integer.class).optional().orElse(0);
    }

    private UUID businessTenant(UUID businessId) {
        return jdbc.sql("select tenant_id from business where id = :b").param("b", businessId).query(UUID.class).optional()
                .orElseThrow(NotFound::resource);
    }

    private static void requireKey(String key) {
        if (key == null || key.isBlank() || key.length() > 100) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "IDEMPOTENCY_KEY_REQUIRED",
                    "Falta el encabezado Idempotency-Key (máximo 100 caracteres).");
        }
    }

    private OffsetDateTime now() {
        return OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    private static PaymentView map(ResultSet rs, int n) throws SQLException {
        return new PaymentView(rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, UUID.class), rs.getString(4),
                rs.getBigDecimal(5), rs.getBigDecimal(6), rs.getString(7), rs.getString(8), rs.getString(9), rs.getString(10),
                rs.getString(11), rs.getObject(12, OffsetDateTime.class), rs.getString(13), rs.getString(14), rs.getString(15));
    }

    private static RefundView mapRefund(ResultSet rs, int n) throws SQLException {
        return new RefundView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getBigDecimal(3), rs.getString(4),
                rs.getString(5), rs.getString(6), rs.getObject(7, OffsetDateTime.class));
    }
}
