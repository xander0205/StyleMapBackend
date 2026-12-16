package co.stylemap.identity.interfaces;

import co.stylemap.identity.application.PrivacyConsentService;
import co.stylemap.identity.application.PrivacyConsentService.Consent;
import co.stylemap.identity.application.PrivacyConsentService.ConsentStatus;
import co.stylemap.identity.application.PrivacyConsentService.LegalInfo;
import co.stylemap.identity.application.PrivacyConsentService.LegalStatus;
import co.stylemap.shared.security.ClientIp;
import co.stylemap.shared.security.CurrentUser;
import co.stylemap.shared.web.ApiException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Politica de tratamiento de datos (Habeas Data): version vigente y autorizacion de la persona. */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Privacidad")
public class LegalController {

    public record AcceptRequest(Boolean accept) {
    }

    private final PrivacyConsentService privacy;

    public LegalController(PrivacyConsentService privacy) {
        this.privacy = privacy;
    }

    @GetMapping("/public/legal")
    @Operation(summary = "Version vigente de la politica de datos y canal de contacto del responsable", operationId = "legalInfo")
    public LegalInfo info() {
        return privacy.info();
    }

    @GetMapping("/me/privacy-consent")
    @Operation(summary = "Mi autorizacion de tratamiento de datos", operationId = "myPrivacyConsent")
    public ConsentStatus mine() {
        return privacy.status(CurrentUser.id());
    }

    @PostMapping("/me/privacy-consent")
    @Operation(summary = "Aceptar la politica de datos vigente (cuentas anteriores o nueva version)", operationId = "acceptPrivacy")
    public ConsentStatus accept(@RequestBody AcceptRequest req, HttpServletRequest http,
            @RequestHeader(value = "X-Client-Type", required = false) String clientType) {
        if (req == null || !Boolean.TRUE.equals(req.accept())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "PRIVACY_CONSENT_REQUIRED",
                    "Debes aceptar la política de tratamiento de datos.");
        }
        privacy.record(CurrentUser.id(), Consent.of(clientType, ClientIp.of(http)));
        return privacy.status(CurrentUser.id());
    }

    public record AcceptAllRequest(Boolean acceptPrivacyPolicy, Boolean acceptPilotTerms) {
    }

    @GetMapping("/me/legal-consents")
    @Operation(summary = "Mis aceptaciones: politica de datos y terminos de la prueba piloto", operationId = "myLegalConsents")
    public LegalStatus legalStatus() {
        return privacy.legalStatus(CurrentUser.id());
    }

    @PostMapping("/me/legal-consents")
    @Operation(summary = "Aceptar los documentos pendientes (cuentas anteriores o nueva version)", operationId = "acceptLegal")
    public LegalStatus acceptLegal(@RequestBody AcceptAllRequest req, HttpServletRequest http,
            @RequestHeader(value = "X-Client-Type", required = false) String clientType) {
        LegalStatus current = privacy.legalStatus(CurrentUser.id());
        boolean privacyOk = current.privacy().upToDate() || (req != null && Boolean.TRUE.equals(req.acceptPrivacyPolicy()));
        boolean pilotOk = current.pilotTerms() == null || current.pilotTerms().upToDate()
                || (req != null && Boolean.TRUE.equals(req.acceptPilotTerms()));
        if (!privacyOk) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "PRIVACY_CONSENT_REQUIRED",
                    "Debes aceptar la política de tratamiento de datos.");
        }
        if (!pilotOk) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "PILOT_TERMS_REQUIRED",
                    "Debes aceptar los términos de la prueba piloto.");
        }
        Consent consent = Consent.of(clientType, ClientIp.of(http));
        if (!current.privacy().upToDate()) {
            privacy.record(CurrentUser.id(), consent, PrivacyConsentService.PRIVACY);
        }
        if (current.pilotTerms() != null && !current.pilotTerms().upToDate()) {
            privacy.record(CurrentUser.id(), consent, PrivacyConsentService.PILOT_TERMS);
        }
        return privacy.legalStatus(CurrentUser.id());
    }
}
