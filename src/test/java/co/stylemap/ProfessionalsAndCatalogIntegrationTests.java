package co.stylemap;

import co.stylemap.identity.application.LoginRateLimiter;
import co.stylemap.support.Api;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Fase 3: profesionales, vinculos con negocios y catalogo, con foco en privacidad entre negocios. */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class ProfessionalsAndCatalogIntegrationTests {

    @Autowired MockMvc mvc;
    @Autowired LoginRateLimiter limiter;
    Api api;

    @BeforeEach
    void setUp() {
        api = new Api(mvc);
        limiter.reset();
    }

    private String profile(String token, String name, boolean isPublic) throws Exception {
        api.put(token, "/api/v1/me/professional-profile", """
                {"displayName":"%s","headline":"Barbero","bio":"10 anios","publicProfileEnabled":%s,
                 "specialties":["BARBERIA","CORTE_CABELLO"]}""".formatted(name, isPublic)).andExpect(status().isOk());
        return Api.json(api.get(token, "/api/v1/me"), "$.id");
    }

    /** Invita y acepta; devuelve el id del vinculo. */
    private String engage(String ownerToken, String businessId, String proEmail, String proToken) throws Exception {
        api.post(ownerToken, "/api/v1/businesses/{id}/professionals", "{\"email\":\"%s\"}".formatted(proEmail), businessId)
                .andExpect(status().isAccepted());
        String engagementId = Api.json(api.get(proToken, "/api/v1/me/engagements"),
                "$[?(@.businessId == '%s')].engagementId".formatted(businessId)).replaceAll("[\\[\\]\"]", "");
        api.post(proToken, "/api/v1/me/engagements/{id}/accept", "", engagementId).andExpect(status().isNoContent());
        return engagementId;
    }

    private String service(String token, String businessId, String name, String price) throws Exception {
        return Api.id(api.post(token, "/api/v1/businesses/{id}/services",
                "{\"name\":\"%s\",\"durationMinutes\":30,\"basePrice\":%s}".formatted(name, price), businessId)
                .andExpect(status().isCreated()));
    }

    @Nested
    class ProfessionalProfile {

        @Test
        void profileIsPublicOnlyWhenTheProfessionalPublishesIt() throws Exception {
            String pro = api.userToken("pro");
            String id = profile(pro, "Pablo Barbero", false);
            mvc.perform(get("/api/v1/public/professionals/{id}", id)).andExpect(status().isNotFound());
            profile(pro, "Pablo Barbero", true);
            mvc.perform(get("/api/v1/public/professionals/{id}", id)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.displayName").value("Pablo Barbero"))
                    .andExpect(jsonPath("$.specialties", hasSize(2)))
                    // El perfil publico nunca expone vinculos, negocios ni agenda.
                    .andExpect(jsonPath("$.engagements").doesNotExist())
                    .andExpect(jsonPath("$.businesses").doesNotExist());
        }

        @Test
        void unknownSpecialtyAndNonHttpsImagesAreRejected() throws Exception {
            String pro = api.userToken("pro");
            api.put(pro, "/api/v1/me/professional-profile", "{\"displayName\":\"X\",\"specialties\":[\"BRUJERIA\"]}")
                    .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("UNKNOWN_SPECIALTY"));
            profile(pro, "X", false);
            api.post(pro, "/api/v1/me/professional-profile/portfolio", "{\"title\":\"Fade\",\"imageUrl\":\"http://x.co/a.jpg\"}")
                    .andExpect(status().isUnprocessableContent());
            api.post(pro, "/api/v1/me/professional-profile/portfolio", "{\"title\":\"Fade\",\"imageUrl\":\"https://x.co/a.jpg\"}")
                    .andExpect(status().isCreated());
        }

        @Test
        void specialtiesArePublic() throws Exception {
            // Catalogo curado de 15, en orden de demanda; los codigos anteriores se conservan (ADR-0023).
            mvc.perform(get("/api/v1/specialties")).andExpect(status().isOk())
                    .andExpect(jsonPath("$", hasSize(15)))
                    .andExpect(jsonPath("$[0].code").value("CORTE_CABELLO"))
                    .andExpect(jsonPath("$[*].code", hasItem("BARBERIA")))
                    .andExpect(jsonPath("$[*].code", hasItem("ALISADOS")))
                    .andExpect(jsonPath("$[0].description").isNotEmpty());
        }

        @Test
        void aProfessionalChoosesAtMostFiveSpecialties() throws Exception {
            String pro = api.userToken("pro");
            api.put(pro, "/api/v1/me/professional-profile", """
                    {"displayName":"X","specialties":["BARBERIA","CORTE_CABELLO","COLORIMETRIA","ALISADOS","PEINADOS","MANICURE"]}""")
                    .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("TOO_MANY_SPECIALTIES"));
            api.put(pro, "/api/v1/me/professional-profile", """
                    {"displayName":"X","specialties":["BARBERIA","CORTE_CABELLO","COLORIMETRIA","ALISADOS","PEINADOS"]}""")
                    .andExpect(status().isOk()).andExpect(jsonPath("$.specialties", hasSize(5)));
        }
    }

    /** ADR-0024: StyleMap solo cobra la suscripcion; negocios y profesionales no cobran servicios por la plataforma. */
    @Nested
    class OnlySubscriptionPayments {

        @Test
        void businessesAndProfessionalsCannotChargeServicesButKeepTheirPrices() throws Exception {
            String owner = api.userToken("owner");
            String biz = api.createBusiness(owner, "Sin anticipos");
            String branch = api.createBranch(owner, biz, "Centro");
            api.put(owner, "/api/v1/branches/{id}/deposit-policy", "{\"depositPercent\":30}", branch)
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("SERVICE_PAYMENTS_DISABLED"));
            api.put(owner, "/api/v1/branches/{id}/deposit-policy", "{\"depositPercent\":0}", branch).andExpect(status().isOk());
            api.get(owner, "/api/v1/branches/{id}/deposit-policy", branch)
                    .andExpect(jsonPath("$.depositPercent").value(0)).andExpect(jsonPath("$.includedInPlan").value(false));
            // El precio de los servicios lo sigue definiendo el negocio.
            service(owner, biz, "Corte", "35000");

            String customer = api.userToken("cliente");
            api.get(customer, "/api/v1/me/pending-deposits").andExpect(jsonPath("$", hasSize(0)));
            api.postIdem(customer, java.util.UUID.randomUUID().toString(), "/api/v1/appointments/{id}/deposit", "{}",
                    java.util.UUID.randomUUID()).andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("SERVICE_PAYMENTS_DISABLED"));

            // Los planes ya no ofrecen "cobro de anticipos".
            mvc.perform(get("/api/v1/public/plans")).andExpect(status().isOk())
                    .andExpect(jsonPath("$[*].features[*].feature", not(hasItem("APPOINTMENT_DEPOSITS"))))
                    .andExpect(jsonPath("$[*].features[*].feature", not(hasItem("INDEPENDENT_DEPOSITS"))));
        }
    }

        @Nested
    class EngagementsPrivacy {

        /** Un profesional en Negocio A y Negocio B: cada negocio solo ve su propio vinculo. */
        @Test
        void eachBusinessOnlySeesItsOwnRelationshipWithTheProfessional() throws Exception {
            String ownerA = api.userToken("ownerA");
            String ownerB = api.userToken("ownerB");
            String proEmail = api.newUser("pro");
            String pro = api.login(proEmail);
            profile(pro, "Pro Compartido", false);
            String bizA = api.createBusiness(ownerA, "Negocio A");
            String bizB = api.createBusiness(ownerB, "Negocio B");
            String branchA = api.createBranch(ownerA, bizA, "A1");
            String branchB = api.createBranch(ownerB, bizB, "B1");

            String engA = engage(ownerA, bizA, proEmail, pro);
            String engB = engage(ownerB, bizB, proEmail, pro);
            api.put(ownerA, "/api/v1/business-professionals/{id}/branches/{b}", "", engA, branchA).andExpect(status().isNoContent());
            api.put(ownerB, "/api/v1/business-professionals/{id}/branches/{b}", "", engB, branchB).andExpect(status().isNoContent());

            // A ve solo su vinculo, con solo sus sedes; nada de B aparece en la respuesta.
            String listA = api.get(ownerA, "/api/v1/businesses/{id}/professionals", bizA).andExpect(status().isOk())
                    .andExpect(jsonPath("$", hasSize(1)))
                    .andExpect(jsonPath("$[0].engagementId").value(engA))
                    .andExpect(jsonPath("$[0].branchIds", hasSize(1)))
                    .andExpect(jsonPath("$[0].branchIds[0]").value(branchA))
                    .andReturn().getResponse().getContentAsString();
            assertThat(listA).doesNotContain(engB, bizB, branchB, "Negocio B");

            // B no puede leer ni operar el vinculo de A, ni asignar al profesional a sedes de A.
            api.put(ownerB, "/api/v1/business-professionals/{id}/branches/{b}", "", engA, branchB).andExpect(status().isNotFound());
            api.put(ownerB, "/api/v1/business-professionals/{id}/branches/{b}", "", engB, branchA).andExpect(status().isNotFound());
            api.post(ownerB, "/api/v1/business-professionals/{id}/end", "{}", engA).andExpect(status().isNotFound());
            api.get(ownerB, "/api/v1/businesses/{id}/professionals", bizA).andExpect(status().isNotFound());

            // El profesional si ve ambos vinculos y opera ambos contextos con una sola identidad.
            api.get(pro, "/api/v1/me/engagements").andExpect(jsonPath("$", hasSize(2)));
            api.get(pro, "/api/v1/me/contexts").andExpect(jsonPath("$", hasSize(2)));
        }

        @Test
        void invitingUnknownEmailLooksTheSameAsInvitingARealAccount() throws Exception {
            String owner = api.userToken("owner");
            String biz = api.createBusiness(owner, "Invitador");
            String real = api.newUser("real");
            String a = api.post(owner, "/api/v1/businesses/{id}/professionals", "{\"email\":\"%s\"}".formatted(real), biz)
                    .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
            String b = api.post(owner, "/api/v1/businesses/{id}/professionals", "{\"email\":\"nadie-xyz@test.local\"}", biz)
                    .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
            assertThat(a).isEqualTo(b);
            api.get(owner, "/api/v1/businesses/{id}/professionals", biz).andExpect(jsonPath("$", hasSize(1)))
                    .andExpect(jsonPath("$[0].status").value("INVITED"));
        }

        @Test
        void onlyTheInvitedProfessionalCanAnswerAndOnlyOnce() throws Exception {
            String owner = api.userToken("owner");
            String biz = api.createBusiness(owner, "Respuestas");
            String proEmail = api.newUser("pro");
            String pro = api.login(proEmail);
            String intruder = api.userToken("intruder");
            api.post(owner, "/api/v1/businesses/{id}/professionals", "{\"email\":\"%s\"}".formatted(proEmail), biz);
            String eng = Api.json(api.get(pro, "/api/v1/me/engagements"), "$[0].engagementId");

            api.post(intruder, "/api/v1/me/engagements/{id}/accept", "", eng).andExpect(status().isNotFound());
            api.put(owner, "/api/v1/business-professionals/{id}/branches/{b}", "", eng, api.createBranch(owner, biz, "S"))
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ENGAGEMENT_NOT_ACTIVE"));
            api.post(pro, "/api/v1/me/engagements/{id}/decline", "", eng).andExpect(status().isNoContent());
            api.post(pro, "/api/v1/me/engagements/{id}/accept", "", eng).andExpect(status().isConflict());
        }

        @Test
        void endingTheEngagementRemovesTheProfessionalFromBranchContexts() throws Exception {
            String owner = api.userToken("owner");
            String biz = api.createBusiness(owner, "Fin");
            String branch = api.createBranch(owner, biz, "S");
            String proEmail = api.newUser("pro");
            String pro = api.login(proEmail);
            String eng = engage(owner, biz, proEmail, pro);
            api.put(owner, "/api/v1/business-professionals/{id}/branches/{b}", "", eng, branch).andExpect(status().isNoContent());
            String ctx = Api.json(api.get(owner, "/api/v1/branches/{id}", branch), "$.operatingContextId");
            api.get(pro, "/api/v1/contexts/{id}", ctx).andExpect(status().isOk());

            api.post(pro, "/api/v1/me/engagements/{id}/leave", "", eng).andExpect(status().isNoContent());
            api.get(pro, "/api/v1/contexts/{id}", ctx).andExpect(status().isNotFound());
            api.get(owner, "/api/v1/businesses/{id}/professionals", biz).andExpect(jsonPath("$", hasSize(0)));
        }
    }

    @Nested
    class Catalog {

        @Test
        void effectivePriceFollowsProfessionalThenBranchThenBase() throws Exception {
            String owner = api.userToken("owner");
            String biz = api.createBusiness(owner, "Precios");
            String branch = api.createBranch(owner, biz, "Centro");
            String cat = Api.id(api.post(owner, "/api/v1/businesses/{id}/service-categories", "{\"name\":\"Cabello\",\"sortOrder\":1}", biz)
                    .andExpect(status().isCreated()));
            String svc = Api.id(api.post(owner, "/api/v1/businesses/{id}/services",
                    "{\"categoryId\":\"%s\",\"name\":\"Corte clasico\",\"durationMinutes\":30,\"bufferAfterMin\":5,\"basePrice\":25000}"
                            .formatted(cat), biz).andExpect(status().isCreated()).andExpect(jsonPath("$.currency").value("COP")));

            // Sin oferta en la sede, no aparece en el catalogo publico.
            mvc.perform(get("/api/v1/public/branches/{id}/catalog", branch)).andExpect(jsonPath("$", hasSize(0)));

            api.put(owner, "/api/v1/branches/{b}/services/{s}", "{}", branch, svc).andExpect(status().isOk())
                    .andExpect(jsonPath("$.effectivePrice").value(25000.0));
            api.put(owner, "/api/v1/branches/{b}/services/{s}", "{\"priceOverride\":28000,\"durationOverride\":35}", branch, svc)
                    .andExpect(jsonPath("$.effectivePrice").value(28000.0))
                    .andExpect(jsonPath("$.effectiveDurationMinutes").value(35));

            String proEmail = api.newUser("pro");
            String pro = api.login(proEmail);
            String eng = engage(owner, biz, proEmail, pro);
            api.put(owner, "/api/v1/business-professionals/{id}/branches/{b}", "", eng, branch).andExpect(status().isNoContent());
            api.put(owner, "/api/v1/business-professionals/{id}/services/{s}", "{\"priceOverride\":35000}", eng, svc)
                    .andExpect(status().isNoContent());

            mvc.perform(get("/api/v1/public/branches/{id}/catalog", branch)).andExpect(status().isOk())
                    .andExpect(jsonPath("$", hasSize(1)))
                    .andExpect(jsonPath("$[0].category").value("Cabello"))
                    .andExpect(jsonPath("$[0].price").value(28000.0))
                    .andExpect(jsonPath("$[0].durationMinutes").value(35))
                    .andExpect(jsonPath("$[0].professionals", hasSize(1)))
                    .andExpect(jsonPath("$[0].professionals[0].price").value(35000.0))
                    .andExpect(jsonPath("$[0].professionals[0].durationMinutes").value(35));

            // Retirar el servicio de la sede lo oculta del catalogo publico.
            api.put(owner, "/api/v1/branches/{b}/services/{s}", "{\"active\":false}", branch, svc).andExpect(status().isOk());
            mvc.perform(get("/api/v1/public/branches/{id}/catalog", branch)).andExpect(jsonPath("$", hasSize(0)));
        }

        @Test
        void catalogsDoNotCrossBusinesses() throws Exception {
            String ownerA = api.userToken("ownerA");
            String ownerB = api.userToken("ownerB");
            String bizA = api.createBusiness(ownerA, "Cat A");
            String bizB = api.createBusiness(ownerB, "Cat B");
            String branchA = api.createBranch(ownerA, bizA, "A1");
            String branchB = api.createBranch(ownerB, bizB, "B1");
            String svcA = service(ownerA, bizA, "Servicio A", "10000");
            String catA = Api.id(api.post(ownerA, "/api/v1/businesses/{id}/service-categories", "{\"name\":\"CatA\",\"sortOrder\":0}", bizA));

            api.get(ownerB, "/api/v1/businesses/{id}/services", bizA).andExpect(status().isNotFound());
            api.get(ownerB, "/api/v1/branches/{id}/services", branchA).andExpect(status().isNotFound());
            api.patch(ownerB, "/api/v1/services/{id}", "0", "{\"basePrice\":1}", svcA).andExpect(status().isNotFound());
            // B no puede ofrecer en SU sede un servicio de A, ni usar una categoria de A.
            api.put(ownerB, "/api/v1/branches/{b}/services/{s}", "{}", branchB, svcA).andExpect(status().isNotFound());
            api.post(ownerB, "/api/v1/businesses/{id}/services",
                    "{\"categoryId\":\"%s\",\"name\":\"X\",\"durationMinutes\":30,\"basePrice\":1}".formatted(catA), bizB)
                    .andExpect(status().isNotFound());
            api.get(ownerB, "/api/v1/branches/{id}/services", branchB).andExpect(jsonPath("$[*].serviceId", not(hasItem(svcA))));
        }

        @Test
        void branchAdminSetsOfferingsOnlyInItsBranchAndCannotEditTheBusinessCatalog() throws Exception {
            String owner = api.userToken("owner");
            String adminEmail = api.newUser("admin");
            String biz = api.createBusiness(owner, "Dos sedes");
            String b1 = api.createBranch(owner, biz, "S1");
            String b2 = api.createBranch(owner, biz, "S2");
            String svc = service(owner, biz, "Manicure", "30000");
            api.post(owner, "/api/v1/branches/{id}/staff", "{\"email\":\"%s\",\"role\":\"BRANCH_ADMIN\"}".formatted(adminEmail), b1);
            String admin = api.login(adminEmail);

            api.put(admin, "/api/v1/branches/{b}/services/{s}", "{\"priceOverride\":32000}", b1, svc).andExpect(status().isOk());
            api.put(admin, "/api/v1/branches/{b}/services/{s}", "{}", b2, svc).andExpect(status().isNotFound());
            api.patch(admin, "/api/v1/services/{id}", "0", "{\"basePrice\":1}", svc).andExpect(status().isNotFound());
            api.post(admin, "/api/v1/businesses/{id}/services", "{\"name\":\"X\",\"durationMinutes\":30,\"basePrice\":1}", biz)
                    .andExpect(status().isNotFound());
        }

        @Test
        void validationAndOptimisticLocking() throws Exception {
            String owner = api.userToken("owner");
            String biz = api.createBusiness(owner, "Validaciones");
            api.post(owner, "/api/v1/businesses/{id}/services", "{\"name\":\"X\",\"durationMinutes\":2,\"basePrice\":1}", biz)
                    .andExpect(status().isBadRequest());
            api.post(owner, "/api/v1/businesses/{id}/services", "{\"name\":\"X\",\"durationMinutes\":30,\"basePrice\":-1}", biz)
                    .andExpect(status().isBadRequest());
            api.post(owner, "/api/v1/businesses/{id}/services", "{\"name\":\"X\",\"durationMinutes\":30,\"basePrice\":1,\"currency\":\"ZZZ\"}", biz)
                    .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("INVALID_CURRENCY"));
            String svc = service(owner, biz, "Tinte", "80000.50");
            api.patch(owner, "/api/v1/services/{id}", "0", "{\"basePrice\":90000}", svc).andExpect(status().isOk())
                    .andExpect(jsonPath("$.basePrice").value(90000.0));
            api.patch(owner, "/api/v1/services/{id}", "0", "{\"basePrice\":95000}", svc).andExpect(status().isPreconditionFailed());
        }

        @Test
        void independentCatalogIsPrivateToTheProfessionalUntilPublished() throws Exception {
            String pro = api.userToken("pro");
            String owner = api.userToken("owner");
            api.post(pro, "/api/v1/me/independent-workspace/services", "{\"name\":\"Corte a domicilio\",\"durationMinutes\":45,\"price\":40000}")
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INDEPENDENT_WORKSPACE_REQUIRED"));
            String proId = profile(pro, "Pro Indep", false);
            api.post(pro, "/api/v1/me/independent-workspace", "{\"displayName\":\"Pro a domicilio\"}").andExpect(status().isCreated());
            api.post(pro, "/api/v1/me/independent-workspace/services", "{\"name\":\"Corte a domicilio\",\"durationMinutes\":45,\"price\":40000}")
                    .andExpect(status().isCreated());

            api.get(pro, "/api/v1/me/independent-workspace/services").andExpect(jsonPath("$", hasSize(1)));
            // Otro usuario (un negocio) ve SU lista vacia; nunca la del profesional.
            api.get(owner, "/api/v1/me/independent-workspace/services").andExpect(status().isConflict());
            mvc.perform(get("/api/v1/public/professionals/{id}/independent-services", proId)).andExpect(status().isNotFound());
            profile(pro, "Pro Indep", true);
            mvc.perform(get("/api/v1/public/professionals/{id}/independent-services", proId)).andExpect(status().isOk())
                    .andExpect(jsonPath("$", hasSize(1)));
        }
    }
}
