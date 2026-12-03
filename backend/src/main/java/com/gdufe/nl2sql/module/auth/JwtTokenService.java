package com.gdufe.nl2sql.module.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gdufe.nl2sql.common.ApiException;
import com.gdufe.nl2sql.config.Nl2SqlProperties;
import com.gdufe.nl2sql.module.auth.AuthModels.UserProfile;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;

/**
 * Pure JDK 21 HS256 JWT token issuer & verifier.
 */
@Component
public class JwtTokenService {

    private static final String HEADER_JSON = "{\"alg\":\"HS256\",\"typ\":\"JWT\"}";
    private final Nl2SqlProperties properties;
    private final ObjectMapper objectMapper;

    public JwtTokenService(Nl2SqlProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    public String issueToken(UserProfile user) {
        try {
            long now = Instant.now().getEpochSecond();
            long exp = now + properties.getAuth().getTtlSeconds();
            Map<String, Object> payload = Map.of(
                    "sub", user.username(),
                    "uid", user.id(),
                    "name", user.displayName(),
                    "role", user.role(),
                    "iat", now,
                    "exp", exp
            );
            String headerB64 = b64Url(HEADER_JSON.getBytes(StandardCharsets.UTF_8));
            String payloadB64 = b64Url(objectMapper.writeValueAsBytes(payload));
            String signingInput = headerB64 + "." + payloadB64;
            String sigB64 = b64Url(hmacSha256(signingInput));
            return signingInput + "." + sigB64;
        } catch (Exception e) {
            throw new IllegalStateException("Failed to sign JWT", e);
        }
    }

    public UserProfile verify(String token) {
        if (token == null || token.isBlank()) {
            throw ApiException.unauthorized("缺少认证令牌");
        }
        String[] parts = token.split("\\.");
        if (parts.length != 3) {
            throw ApiException.unauthorized("无效的认证令牌格式");
        }
        try {
            String signingInput = parts[0] + "." + parts[1];
            byte[] expectedSig = hmacSha256(signingInput);
            byte[] actualSig = Base64.getUrlDecoder().decode(parts[2]);
            if (!MessageDigest.isEqual(expectedSig, actualSig)) {
                throw ApiException.unauthorized("令牌签名验证失败");
            }
            byte[] payloadBytes = Base64.getUrlDecoder().decode(parts[1]);
            @SuppressWarnings("unchecked")
            Map<String, Object> claims = objectMapper.readValue(payloadBytes, Map.class);
            long exp = ((Number) claims.get("exp")).longValue();
            if (Instant.now().getEpochSecond() > exp) {
                throw ApiException.unauthorized("登录已过期，请重新登录");
            }
            long uid = ((Number) claims.get("uid")).longValue();
            String username = String.valueOf(claims.get("sub"));
            String displayName = String.valueOf(claims.get("name"));
            String role = String.valueOf(claims.get("role"));
            return new UserProfile(uid, username, displayName, role);
        } catch (ApiException ex) {
            throw ex;
        } catch (Exception e) {
            throw ApiException.unauthorized("认证令牌解析失败");
        }
    }

    private byte[] hmacSha256(String input) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        byte[] secretBytes = properties.getAuth().getJwtSecret().getBytes(StandardCharsets.UTF_8);
        mac.init(new SecretKeySpec(secretBytes, "HmacSHA256"));
        return mac.doFinal(input.getBytes(StandardCharsets.UTF_8));
    }

    private static String b64Url(byte[] data) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(data);
    }
}
