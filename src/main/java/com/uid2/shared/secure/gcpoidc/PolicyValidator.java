package com.uid2.shared.secure.gcpoidc;

import com.google.common.base.Strings;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;
import com.uid2.shared.Utils;
import com.uid2.shared.secure.AttestationClientException;
import com.uid2.shared.secure.Environment;
import com.uid2.shared.secure.AttestationException;
import com.uid2.shared.secure.AttestationFailure;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.collections4.MapUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.MalformedURLException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class PolicyValidator implements IPolicyValidator {
    private static final Logger LOGGER = LoggerFactory.getLogger(PolicyValidator.class);

    public static final String ENV_ENVIRONMENT = "DEPLOYMENT_ENVIRONMENT";
    public static final String ENV_OPERATOR_API_KEY_SECRET_NAME = "API_TOKEN_SECRET_NAME";
    public static final String ENV_CORE_ENDPOINT = "CORE_BASE_URL";
    public static final String ENV_OPT_OUT_ENDPOINT = "OPTOUT_BASE_URL";
    public static final String ENV_DEBUG_MODE = "DEBUG_MODE";
    public static final String ENV_SKIP_VALIDATIONS = "SKIP_VALIDATIONS";

    // Env overrides that may be reported on the attestation result, e.g. for logging.
    public static final List<String> REPORTED_ENV_OVERRIDES = ImmutableList.of(
            ENV_ENVIRONMENT,
            ENV_CORE_ENDPOINT,
            ENV_OPT_OUT_ENDPOINT
    );

    private static final List<String> REQUIRED_ENV_OVERRIDES = ImmutableList.of(
            ENV_ENVIRONMENT,
            ENV_OPERATOR_API_KEY_SECRET_NAME
    );

    private static final Map<Environment, List<String>> OPTIONAL_ENV_OVERRIDES_MAP = ImmutableMap.of(
            Environment.Production, ImmutableList.of(
                    ENV_CORE_ENDPOINT,
                    ENV_OPT_OUT_ENDPOINT
            ),
            Environment.Integration, ImmutableList.of(
                    ENV_CORE_ENDPOINT,
                    ENV_OPT_OUT_ENDPOINT,
                    ENV_DEBUG_MODE,
                    ENV_SKIP_VALIDATIONS
            ),
            Environment.Local, ImmutableList.of(
                    ENV_CORE_ENDPOINT,
                    ENV_OPT_OUT_ENDPOINT
            )
    );

    private final String attestationUrl;
    private final String optOutUrl;
    private final Environment coreEnvironment;

    /**
     * @param attestationUrl  Core's URL. A given CORE_BASE_URL override must equal it exactly, ignoring one trailing
     *                        slash, in every environment.
     * @param optOutUrl       Core's opt-out URL. A given OPTOUT_BASE_URL override must equal it exactly, ignoring one
     *                        trailing slash, in every environment.
     * @param coreEnvironment Core's own environment. The declared environment check, the debug image rejection and
     *                        the https requirement on optOutUrl apply only when this is {@link Environment#Production};
     *                        null (not configured) skips them.
     */
    public PolicyValidator(String attestationUrl, String optOutUrl, Environment coreEnvironment) {
        if (coreEnvironment == Environment.Production && !isValidHttpsUrl(optOutUrl)) {
            throw new IllegalArgumentException("Core opt-out URL must be a valid https URL in prod. Given URL: " + optOutUrl);
        }
        this.attestationUrl = attestationUrl;
        this.optOutUrl = optOutUrl;
        this.coreEnvironment = coreEnvironment;
    }

    private static boolean isValidHttpsUrl(String url) {
        if (Strings.isNullOrEmpty(url)) {
            return false;
        }
        try {
            var parsed = new URL(url);
            return "https".equals(parsed.getProtocol()) && !Strings.isNullOrEmpty(parsed.getHost());
        } catch (MalformedURLException e) {
            return false;
        }
    }

    @Override
    public String getVersion() {
        return "V1";
    }

    @Override
    public String validate(TokenPayload payload) throws AttestationException {
        checkRegion(payload);
        checkConfidentialSpace(payload);
        var digest = checkWorkload(payload);
        checkCmdOverrides(payload);
        var env = checkEnvOverrides(payload);
        return generateEnclaveId(payload.isDebugMode(), digest, env);
    }

    private void checkConfidentialSpace(TokenPayload payload) throws AttestationException{
        if(!payload.isConfidentialSpaceSW()){
            throw new AttestationClientException("Unexpected SW_NAME: " + payload.getSwName(), AttestationFailure.BAD_FORMAT);
        }
        if(payload.isDebugMode()){
            if(this.coreEnvironment == Environment.Production){
                throw new AttestationClientException("Confidential space debug image is not allowed in production. dbgstat: " + payload.getDbgStat(), AttestationFailure.BAD_FORMAT);
            }
            // Debug images have no support attributes, so they are never STABLE
            return;
        }
        if(!payload.isStableVersion()){
            throw new AttestationClientException("Confidential space image version is not stable.", AttestationFailure.BAD_FORMAT);
        }
    }

    private static String checkWorkload(TokenPayload payload) throws AttestationException{
        if(!payload.isRestartPolicyNever()){
            throw new AttestationClientException("Restart policy is not set to Never. Value: " + payload.getRestartPolicy(), AttestationFailure.BAD_FORMAT);
        }
        return payload.getWorkloadImageDigest();
    }

    // Verify that region is specified.
    // Currently, there's no GCP serving options in China mainland, so we skip the check for CN.
    // More details about zone in https://cloud.google.com/compute/docs/regions-zones.
    private static String checkRegion(TokenPayload payload) throws AttestationException{
        var region = payload.getGceZone();
        if(Strings.isNullOrEmpty(region)){
            throw new AttestationClientException("Region is not specified.", AttestationFailure.BAD_FORMAT);
        }
        return region;
    }

    private static void checkCmdOverrides(TokenPayload payload) throws AttestationException{
        if(!CollectionUtils.isEmpty(payload.getCmdOverrides())){
            throw new AttestationClientException("Payload should not have cmd overrides", AttestationFailure.BAD_FORMAT);
        }
    }

    private Environment checkEnvOverrides(TokenPayload payload) throws AttestationException{
        var envOverrides = payload.getEnvOverrides();
        if(MapUtils.isEmpty(envOverrides)){
            throw new AttestationClientException("env overrides should not be empty", AttestationFailure.BAD_FORMAT);
        }
        HashMap<String, String> envOverridesCopy = new HashMap(envOverrides);

        // check all required env overrides
        for(var envKey: REQUIRED_ENV_OVERRIDES){
            if(Strings.isNullOrEmpty(envOverridesCopy.get(envKey))){
                throw new AttestationClientException("Required env override is missing. key: " + envKey, AttestationFailure.BAD_FORMAT);
            }
        }

        // env could be parsed
        var env = Environment.fromString(envOverridesCopy.get(ENV_ENVIRONMENT));
        if(env == null){
            throw new AttestationClientException("Environment can not be parsed. " + envOverridesCopy.get(ENV_ENVIRONMENT), AttestationFailure.BAD_FORMAT);
        }

        // make sure there's no unexpected overrides
        for(var envKey: REQUIRED_ENV_OVERRIDES){
            envOverridesCopy.remove(envKey);
        }
        var optionalEnvOverrides = OPTIONAL_ENV_OVERRIDES_MAP.get(env);
        if(!CollectionUtils.isEmpty(optionalEnvOverrides)){
            for(var envKey: optionalEnvOverrides){
                envOverridesCopy.remove(envKey);
            }
        }

        checkAttestationUrl(new HashMap<>(envOverrides));
        if (this.coreEnvironment == Environment.Production) {
            checkDeclaredEnvironment(env);
        }
        checkOptOutUrl(envOverrides);

        if(!envOverridesCopy.isEmpty()){
            throw new AttestationClientException("More env overrides than allowed. " + envOverridesCopy, AttestationFailure.BAD_FORMAT);
        }

        return env;
    }

    private void checkAttestationUrl(HashMap<String, String> optionalEnvOverrides) throws AttestationException {
        if (!Strings.isNullOrEmpty(optionalEnvOverrides.get(ENV_CORE_ENDPOINT))) {
            String givenAttestationUrl = optionalEnvOverrides.get(ENV_CORE_ENDPOINT);
            if (!matchesExactly(givenAttestationUrl, this.attestationUrl)) {
                throw new AttestationClientException("The given attestation URL is unknown. Given URL: " + givenAttestationUrl, AttestationFailure.UNKNOWN_ATTESTATION_URL);
            }
        }
    }

    private void checkDeclaredEnvironment(Environment declaredEnvironment) throws AttestationException {
        if (declaredEnvironment != this.coreEnvironment) {
            throw new AttestationClientException("Environment mismatch. Expected " + this.coreEnvironment.getName() + ", given: " + declaredEnvironment.getName(), AttestationFailure.BAD_FORMAT);
        }
    }

    private void checkOptOutUrl(Map<String, String> envOverrides) throws AttestationException {
        String givenOptOutUrl = envOverrides.get(ENV_OPT_OUT_ENDPOINT);
        if (Strings.isNullOrEmpty(givenOptOutUrl)) {
            return;
        }
        if (!matchesExactly(givenOptOutUrl, this.optOutUrl)) {
            throw new AttestationClientException("The given opt-out URL is unknown. Given URL: " + givenOptOutUrl, AttestationFailure.UNKNOWN_ATTESTATION_URL);
        }
    }

    // Overrides must equal Core's URL exactly (case-sensitive), ignoring one trailing slash.
    private static boolean matchesExactly(String given, String expected) {
        if (expected == null) {
            return false;
        }
        return stripTrailingSlash(given).equals(stripTrailingSlash(expected));
    }

    private static String stripTrailingSlash(String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    private String generateEnclaveId(boolean isDebugMode, String imageDigest, Environment env) throws AttestationException {
        var str = String.format("%s,%s,%s", getVersion(), isDebugMode, imageDigest);
        LOGGER.info("Meta used to generate GCP EnclaveId: " + str);
        try {
            return getSha256Base64Encoded(str);
        } catch (NoSuchAlgorithmException e) {
            throw new AttestationException(e);
        }
    }

    private static String getSha256Base64Encoded(String input) throws NoSuchAlgorithmException {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        // input should contain only US-ASCII chars
        md.update(input.getBytes(StandardCharsets.US_ASCII));
        return Utils.toBase64String(md.digest());
    }
}
