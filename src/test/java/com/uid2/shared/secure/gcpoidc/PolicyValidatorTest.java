package com.uid2.shared.secure.gcpoidc;

import com.uid2.shared.secure.AttestationClientException;
import com.uid2.shared.secure.AttestationException;
import com.uid2.shared.secure.AttestationFailure;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

public class PolicyValidatorTest {
    private static final String ATTESTATION_URL = "https://core.uidapi.com";
    private static final String OPT_OUT_URL = "https://optout.uidapi.com";
    private static final String OTHER_OPT_OUT_URL = "https://optout.example.com";

    @Test
    public void testValidationSuccess_FullProd() throws AttestationException {
        var validator = new PolicyValidator(ATTESTATION_URL, OPT_OUT_URL, Environment.Production);
        var payload = generateBasicPayload();
        var enclaveId = validator.validate(payload);
        assertNotNull(enclaveId);
    }

    @Test
    public void testValidationFailure_MissRequiredEnvProd() {
        var validator = new PolicyValidator(ATTESTATION_URL, OPT_OUT_URL, Environment.Production);
        var payload = generateBasicPayload();
        var envOverrides = new HashMap<>(payload.getEnvOverrides());
        envOverrides.remove(PolicyValidator.ENV_ENVIRONMENT);
        var newPayload = payload.toBuilder()
                .envOverrides(envOverrides)
                .build();
        var e = assertThrows(AttestationException.class, () -> validator.validate(newPayload));
        assertInstanceOf(AttestationClientException.class, e);
        assertEquals(AttestationFailure.BAD_FORMAT, ((AttestationClientException) e).getAttestationFailure());
    }

    @Test
    public void testValidationFailure_UnknownEnv() {
        var validator = new PolicyValidator(ATTESTATION_URL, OPT_OUT_URL, Environment.Production);
        var payload = generateBasicPayload();
        var envOverrides = new HashMap<>(payload.getEnvOverrides());
        envOverrides.put(PolicyValidator.ENV_ENVIRONMENT, "env1");
        var newPayload = payload.toBuilder()
                .envOverrides(envOverrides)
                .build();
        var e = assertThrows(AttestationException.class, () -> validator.validate(newPayload));
        assertEquals(AttestationFailure.BAD_FORMAT, ((AttestationClientException) e).getAttestationFailure());
    }

    @Test
    public void testValidationSuccess_IntegNoOptionalEnv() throws AttestationException {
        var validator = new PolicyValidator(ATTESTATION_URL, OPT_OUT_URL, Environment.Integration);
        var payload = generateBasicPayload();
        var envOverrides = new HashMap<>(payload.getEnvOverrides());
        envOverrides.put(PolicyValidator.ENV_ENVIRONMENT, "integ");
        payload = payload.toBuilder()
                .envOverrides(envOverrides)
                .build();
        var enclaveId = validator.validate(payload);
        assertNotNull(enclaveId);
    }

    @Test
    public void testValidationFailure_ExtraEnvOverride() {
        var validator = new PolicyValidator(ATTESTATION_URL, OPT_OUT_URL, Environment.Integration);
        var payload = generateBasicPayload();
        var envOverrides = new HashMap<>(payload.getEnvOverrides());
        envOverrides.put(PolicyValidator.ENV_ENVIRONMENT, "integ");
        envOverrides.put("UNEXPECTED", "UNEXPECTED");
        var newPayload = payload.toBuilder()
                .envOverrides(envOverrides)
                .build();
        var e = assertThrows(AttestationException.class, () -> validator.validate(newPayload));
        assertEquals(AttestationFailure.BAD_FORMAT, ((AttestationClientException) e).getAttestationFailure());
    }

    @Test
    public void testValidationFailure_NotConfidentialSpace() {
        var validator = new PolicyValidator(ATTESTATION_URL, OPT_OUT_URL, Environment.Production);
        var payload = generateBasicPayload().toBuilder()
                .swName("dummy")
                .build();
        var e = assertThrows(AttestationException.class, () -> validator.validate(payload));
        assertEquals(AttestationFailure.BAD_FORMAT, ((AttestationClientException) e).getAttestationFailure());
    }

    @Test
    public void testValidationSuccess_EURegion() {
        var validator = new PolicyValidator(ATTESTATION_URL, OPT_OUT_URL, Environment.Production);
        var payload = generateBasicPayload().toBuilder()
                .gceZone("europe-north1-a")
                .build();
        assertDoesNotThrow(() -> validator.validate(payload));
    }

    @Test
    public void testValidationFailure_NotStableConfidentialSpace() {
        var validator = new PolicyValidator(ATTESTATION_URL, OPT_OUT_URL, Environment.Production);
        var payload = generateBasicPayload().toBuilder()
                .csSupportedAttributes(null)
                .build();
        var e = assertThrows(AttestationException.class, () -> validator.validate(payload));
        assertEquals(AttestationFailure.BAD_FORMAT, ((AttestationClientException) e).getAttestationFailure());
    }

    @Test
    public void testValidationFailure_NoRestartPolicy() {
        var validator = new PolicyValidator(ATTESTATION_URL, OPT_OUT_URL, Environment.Production);
        var payload = generateBasicPayload().toBuilder()
                .restartPolicy("")
                .build();
        var e = assertThrows(AttestationException.class, () -> validator.validate(payload));
        assertEquals(AttestationFailure.BAD_FORMAT, ((AttestationClientException) e).getAttestationFailure());
    }

    @Test
    public void verifySameEnclaveId_DifferentPartner() throws AttestationException {
        var validator = new PolicyValidator(ATTESTATION_URL, OPT_OUT_URL, Environment.Production);
        var payload1 = generateBasicPayload();
        var enclaveId1 = validator.validate(payload1);

        var envOverrides2 = new HashMap<>(payload1.getEnvOverrides());
        envOverrides2.put(PolicyValidator.ENV_OPERATOR_API_KEY_SECRET_NAME, "different_api_key");
        var payload2 = payload1.toBuilder()
                .envOverrides(envOverrides2)
                .build();
        var enclaveId2 = validator.validate(payload2);

        assertEquals(enclaveId1, enclaveId2);
    }

    @Test
    public void verifyDifferentEnclaveId_DifferentImageDigest() throws AttestationException {
        var validator = new PolicyValidator(ATTESTATION_URL, OPT_OUT_URL, Environment.Production);
        var payload1 = generateBasicPayload();
        var enclaveId1 = validator.validate(payload1);

        var payload2 = payload1.toBuilder()
                .workloadImageDigest("sha256:c5a2c96250612366ea272ffac6d9744aaf4b45aacd96aa7cfcb931ee3b558259")
                .build();
        var enclaveId2 = validator.validate(payload2);

        assertNotEquals(enclaveId1, enclaveId2);
    }

    @Test
    public void verifyDifferentEnclaveId_DebugMode() throws AttestationException {
        var validator = new PolicyValidator(ATTESTATION_URL, OPT_OUT_URL, Environment.Production);
        var payload1 = generateBasicPayload();
        var enclaveId1 = validator.validate(payload1);

        var payload2 = payload1.toBuilder()
                .dbgStat("")
                .build();
        var enclaveId2 = validator.validate(payload2);

        assertNotEquals(enclaveId1, enclaveId2);
    }

    @Test
    public void testValidationFailure_DifferentAttestationUrl() {
        var validator = new PolicyValidator("https://someother.uidapi.com", OPT_OUT_URL, Environment.Production);
        var payload = generateBasicPayload();
        Throwable t = assertThrows(AttestationException.class, () -> validator.validate(payload));
        assertEquals("The given attestation URL is unknown. Given URL: " + ATTESTATION_URL, t.getMessage());
        assertEquals(AttestationFailure.UNKNOWN_ATTESTATION_URL, ((AttestationClientException) t).getAttestationFailure());

    }

    @Test
    public void testValidationSuccess_CoreUrlNotProvided() throws AttestationException {
        var validator = new PolicyValidator(ATTESTATION_URL, OPT_OUT_URL, Environment.Production);
        var payload = generateBasicPayload();
        HashMap<String, String> envOverrides = new HashMap<>(payload.getEnvOverrides());
        envOverrides.remove(PolicyValidator.ENV_CORE_ENDPOINT);
        envOverrides.remove(PolicyValidator.ENV_OPT_OUT_ENDPOINT);
        var payload1 = payload.toBuilder()
                .envOverrides(envOverrides)
                .build();

        var enclaveId = validator.validate(payload1);
        assertEquals(2, payload1.getEnvOverrides().size());
        assertNotNull(enclaveId);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("envOverrideValidationCases")
    public void testEnvOverrideValidation(String caseName, Environment coreEnvironment, String coreOptOutUrl,
                                          String declaredEnvironment, String givenOptOutUrl,
                                          AttestationFailure expectedFailure, String expectedMessage) throws AttestationException {
        var validator = new PolicyValidator(ATTESTATION_URL, coreOptOutUrl, coreEnvironment);
        var payload = generateBasicPayload();
        var envOverrides = new HashMap<>(payload.getEnvOverrides());
        envOverrides.put(PolicyValidator.ENV_ENVIRONMENT, declaredEnvironment);
        if (givenOptOutUrl == null) {
            envOverrides.remove(PolicyValidator.ENV_OPT_OUT_ENDPOINT);
        } else {
            envOverrides.put(PolicyValidator.ENV_OPT_OUT_ENDPOINT, givenOptOutUrl);
        }
        var newPayload = payload.toBuilder()
                .envOverrides(envOverrides)
                .build();

        if (expectedFailure == null) {
            assertNotNull(validator.validate(newPayload));
        } else {
            var e = assertThrows(AttestationClientException.class, () -> validator.validate(newPayload));
            assertEquals(expectedFailure, e.getAttestationFailure());
            assertEquals(expectedMessage, e.getMessage());
        }
    }

    private static Stream<Arguments> envOverrideValidationCases() {
        var unknownOptOutUrl = AttestationFailure.UNKNOWN_ATTESTATION_URL;
        var badFormat = AttestationFailure.BAD_FORMAT;
        return Stream.of(
                Arguments.of("testValidationSuccess_MatchingOptOutUrl", Environment.Production, OPT_OUT_URL, "prod", OPT_OUT_URL, null, null),
                Arguments.of("testValidationSuccess_NoOptOutUrl", Environment.Production, OPT_OUT_URL, "prod", null, null, null),
                Arguments.of("testValidationSuccess_IntegCoreMatchingOptOutUrl", Environment.Integration, OPT_OUT_URL, "integ", OPT_OUT_URL, null, null),
                Arguments.of("testValidationSuccess_IntegCoreDeclaredProd", Environment.Integration, OPT_OUT_URL, "prod", OPT_OUT_URL, null, null),
                Arguments.of("testValidationSuccess_CoreEnvironmentUnsetMatchingOptOutUrl", null, OPT_OUT_URL, "integ", OPT_OUT_URL, null, null),
                Arguments.of("testValidationSuccess_IntegCoreHttpOptOutUrl", Environment.Integration, "http://optout:8081", "integ", "http://optout:8081", null, null),
                Arguments.of("testValidationSuccess_IntegCoreUnderscoreHostOptOutUrl", Environment.Integration, "http://uid2_optout:8081", "integ", "http://uid2_optout:8081", null, null),
                Arguments.of("testValidationFailure_IntegCoreUnknownOptOutUrl", Environment.Integration, OPT_OUT_URL, "integ", OTHER_OPT_OUT_URL,
                        unknownOptOutUrl, "The given opt-out URL is unknown. Given URL: " + OTHER_OPT_OUT_URL),
                Arguments.of("testValidationFailure_CoreEnvironmentUnsetUnknownOptOutUrl", null, OPT_OUT_URL, "integ", OTHER_OPT_OUT_URL,
                        unknownOptOutUrl, "The given opt-out URL is unknown. Given URL: " + OTHER_OPT_OUT_URL),
                Arguments.of("testValidationFailure_IntegCoreOptOutUrlUnset", Environment.Integration, null, "integ", OTHER_OPT_OUT_URL,
                        unknownOptOutUrl, "The given opt-out URL is unknown. Given URL: " + OTHER_OPT_OUT_URL),
                Arguments.of("testValidationFailure_UnknownOptOutUrl", Environment.Production, OPT_OUT_URL, "prod", OTHER_OPT_OUT_URL,
                        unknownOptOutUrl, "The given opt-out URL is unknown. Given URL: " + OTHER_OPT_OUT_URL),
                Arguments.of("testValidationFailure_UnknownOptOutUrl_NotAUrl", Environment.Production, OPT_OUT_URL, "prod", "optout_endpoint",
                        unknownOptOutUrl, "The given opt-out URL is unknown. Given URL: optout_endpoint"),
                Arguments.of("testValidationFailure_UnknownOptOutUrl_Http", Environment.Production, OPT_OUT_URL, "prod", "http://optout.uidapi.com",
                        unknownOptOutUrl, "The given opt-out URL is unknown. Given URL: http://optout.uidapi.com"),
                Arguments.of("testValidationFailure_EnvironmentMismatch", Environment.Production, OPT_OUT_URL, "integ", OPT_OUT_URL,
                        badFormat, "Environment mismatch. Expected prod, given: integ"),
                Arguments.of("testValidationFailure_EnvironmentMismatch_UnknownOptOutUrl", Environment.Production, OPT_OUT_URL, "integ", OTHER_OPT_OUT_URL,
                        badFormat, "Environment mismatch. Expected prod, given: integ"),
                Arguments.of("testValidationFailure_ProdCoreDeclaredLocal", Environment.Production, OPT_OUT_URL, "local", OPT_OUT_URL,
                        badFormat, "Environment mismatch. Expected prod, given: local"),
                Arguments.of("testValidationSuccess_IntegCoreDeclaredLocal", Environment.Integration, OPT_OUT_URL, "local", OPT_OUT_URL, null, null),
                Arguments.of("testValidationSuccess_CoreEnvironmentUnsetDeclaredLocal", null, OPT_OUT_URL, "local", OPT_OUT_URL, null, null),
                Arguments.of("testValidationFailure_IntegCoreDeclaredLocalUnknownOptOutUrl", Environment.Integration, OPT_OUT_URL, "local", OTHER_OPT_OUT_URL,
                        unknownOptOutUrl, "The given opt-out URL is unknown. Given URL: " + OTHER_OPT_OUT_URL),
                Arguments.of("testValidationFailure_CoreEnvironmentUnsetDeclaredLocalUnknownOptOutUrl", null, OPT_OUT_URL, "local", OTHER_OPT_OUT_URL,
                        unknownOptOutUrl, "The given opt-out URL is unknown. Given URL: " + OTHER_OPT_OUT_URL)
        );
    }

    @ParameterizedTest
    @NullSource
    @EnumSource(value = Environment.class, names = "Integration")
    public void testValidationFailure_DeclaredLocalUnknownCoreUrl(Environment coreEnvironment) {
        var givenCoreUrl = "https://core.example.com";
        var validator = new PolicyValidator(ATTESTATION_URL, OPT_OUT_URL, coreEnvironment);
        var payload = generateBasicPayload();
        var envOverrides = new HashMap<>(payload.getEnvOverrides());
        envOverrides.put(PolicyValidator.ENV_ENVIRONMENT, "local");
        envOverrides.put(PolicyValidator.ENV_CORE_ENDPOINT, givenCoreUrl);
        var newPayload = payload.toBuilder()
                .envOverrides(envOverrides)
                .build();

        var e = assertThrows(AttestationClientException.class, () -> validator.validate(newPayload));
        assertEquals(AttestationFailure.UNKNOWN_ATTESTATION_URL, e.getAttestationFailure());
        assertEquals("The given attestation URL is unknown. Given URL: " + givenCoreUrl, e.getMessage());
    }

    @Test
    public void testValidationFailure_DeclaredLocalSkipValidationsNotAllowed() {
        var validator = new PolicyValidator(ATTESTATION_URL, OPT_OUT_URL, Environment.Integration);
        var payload = generateBasicPayload();
        var envOverrides = new HashMap<>(payload.getEnvOverrides());
        envOverrides.put(PolicyValidator.ENV_ENVIRONMENT, "local");
        envOverrides.put(PolicyValidator.ENV_SKIP_VALIDATIONS, "true");
        var newPayload = payload.toBuilder()
                .envOverrides(envOverrides)
                .build();

        var e = assertThrows(AttestationClientException.class, () -> validator.validate(newPayload));
        assertEquals(AttestationFailure.BAD_FORMAT, e.getAttestationFailure());
        assertTrue(e.getMessage().startsWith("More env overrides than allowed."));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("urlOverrideExactMatchCases")
    public void testUrlOverrideExactMatch(String caseName, String envKey, String coreUrl, String givenUrl, boolean accepted) throws AttestationException {
        var isCoreUrl = PolicyValidator.ENV_CORE_ENDPOINT.equals(envKey);
        var validator = new PolicyValidator(isCoreUrl ? coreUrl : ATTESTATION_URL, isCoreUrl ? OPT_OUT_URL : coreUrl, Environment.Integration);
        var payload = generateBasicPayload();
        var envOverrides = new HashMap<>(payload.getEnvOverrides());
        envOverrides.put(PolicyValidator.ENV_ENVIRONMENT, "integ");
        envOverrides.put(envKey, givenUrl);
        var newPayload = payload.toBuilder()
                .envOverrides(envOverrides)
                .build();

        if (accepted) {
            assertNotNull(validator.validate(newPayload));
        } else {
            var e = assertThrows(AttestationClientException.class, () -> validator.validate(newPayload));
            assertEquals(AttestationFailure.UNKNOWN_ATTESTATION_URL, e.getAttestationFailure());
            var urlKind = isCoreUrl ? "attestation" : "opt-out";
            assertEquals("The given " + urlKind + " URL is unknown. Given URL: " + givenUrl, e.getMessage());
        }
    }

    private static Stream<Arguments> urlOverrideExactMatchCases() {
        return Stream.concat(
                urlOverrideExactMatchCases(PolicyValidator.ENV_CORE_ENDPOINT, ATTESTATION_URL, "https://CORE.uidapi.com"),
                urlOverrideExactMatchCases(PolicyValidator.ENV_OPT_OUT_ENDPOINT, OPT_OUT_URL, "https://OPTOUT.uidapi.com"));
    }

    private static Stream<Arguments> urlOverrideExactMatchCases(String envKey, String coreUrl, String differentCaseUrl) {
        return Stream.of(
                Arguments.of(envKey + ": exact match", envKey, coreUrl, coreUrl, true),
                Arguments.of(envKey + ": trailing slash on override", envKey, coreUrl, coreUrl + "/", true),
                Arguments.of(envKey + ": trailing slash on Core URL", envKey, coreUrl + "/", coreUrl, true),
                Arguments.of(envKey + ": different case", envKey, coreUrl, differentCaseUrl, false),
                Arguments.of(envKey + ": explicit default port", envKey, coreUrl, coreUrl + ":443", false),
                Arguments.of(envKey + ": path", envKey, coreUrl, coreUrl + "/some/path", false),
                Arguments.of(envKey + ": query", envKey, coreUrl, coreUrl + "?x=1", false),
                Arguments.of(envKey + ": two trailing slashes", envKey, coreUrl, coreUrl + "//", false),
                Arguments.of(envKey + ": trailing whitespace", envKey, coreUrl, coreUrl + " ", false),
                Arguments.of(envKey + ": different host", envKey, coreUrl, "https://other.example.com", false),
                Arguments.of(envKey + ": embedded quote", envKey, coreUrl, coreUrl + "\"", false),
                Arguments.of(envKey + ": Core URL unset", envKey, null, coreUrl, false)
        );
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "optout.uidapi.com", "https:optout.uidapi.com", "https://", "file:/etc", "http://optout.uidapi.com"})
    public void testConstructorFailure_ProdWithoutValidCoreOptOutUrl(String coreOptOutUrl) {
        assertThrows(IllegalArgumentException.class, () -> new PolicyValidator(ATTESTATION_URL, coreOptOutUrl, Environment.Production));
    }

    private TokenPayload generateBasicPayload() {
        var builder = TokenPayload.builder()
                .gceZone("us-west1-b")
                .swVersion("CONFIDENTIAL_SPACE")
                .dbgStat("disabled-since-boot")
                .swName("CONFIDENTIAL_SPACE")
                .csSupportedAttributes(List.of("LATEST", "STABLE", "USABLE"))
                .workloadImageReference("imageRef")
                .workloadImageDigest("sha256:b5a2c96250612366ea272ffac6d9744aaf4b45aacd96aa7cfcb931ee3b558259")
                .restartPolicy("NEVER")
                .envOverrides(Map.of(
                        PolicyValidator.ENV_ENVIRONMENT, "prod",
                        PolicyValidator.ENV_OPERATOR_API_KEY_SECRET_NAME, "dummy_api_key",
                        PolicyValidator.ENV_CORE_ENDPOINT, ATTESTATION_URL,
                        PolicyValidator.ENV_OPT_OUT_ENDPOINT, OPT_OUT_URL
                ));
        return builder.build();
    }
}
