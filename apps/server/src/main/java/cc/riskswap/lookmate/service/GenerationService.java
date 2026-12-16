package cc.riskswap.lookmate.service;

import cc.riskswap.lookmate.common.exception.ApiException;
import cc.riskswap.lookmate.common.util.ImageComposition;
import cc.riskswap.lookmate.config.*;
import cc.riskswap.lookmate.integration.ai.ModelProtocols;
import cc.riskswap.lookmate.integration.storage.ObjectStorage;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/** Shared provider settings and snapshot serialization for the studio. */
@lombok.RequiredArgsConstructor
@Service
public class GenerationService {
    private final GenerationProperties properties;
    private final AssetProperties assets;
    private final ObjectStorage storage;
    private final ObjectMapper json;

    public void requireAvailable(boolean evaluation) {
        if (assets.isMaintenance()
                || !storage.available()
                || (!evaluation && properties.getPreviewSecret().length() < 32)
                || properties.getPlanProvider().isBlank()
                || !ModelProtocols.CHAT.equals(properties.getPlanProtocol())
                || !ModelProtocols.validEndpoint(properties.getPlanEndpoint())
                || properties.getPlanModel().isBlank()
                || properties.getPlanApiKey().isBlank()
                || (!evaluation
                        && (properties.getImageProvider().isBlank()
                                || !ModelProtocols.imageSupported(properties.getImageProtocol())
                                || !ModelProtocols.validEndpoint(properties.getImageEndpoint())
                                || properties.getImageModel().isBlank()
                                || properties.getImageApiKey().isBlank()))
                || properties.getPlanningMaxImages() < 1
                || (!evaluation && properties.getImageMaxImages() < 1)
                || properties.getMaxInputBytes() < 1
                || properties.getMaxTextChars() < 1)
            throw error(503, "GENERATION_UNAVAILABLE", "设计生成尚未配置或暂不可用");
    }

    private int effectiveImageMaxImages() {
        return ModelProtocols.SILICONFLOW_IMAGES.equals(properties.getImageProtocol())
                ? Math.min(1, properties.getImageMaxImages())
                : properties.getImageMaxImages();
    }

    public Map<String, Object> budgets() {
        return Map.of(
                "candidateTarget",
                properties.getCandidateTarget(),
                "planningMaxImages",
                properties.getPlanningMaxImages(),
                "imageMaxImages",
                effectiveImageMaxImages(),
                "maxInputBytes",
                properties.getMaxInputBytes(),
                "maxTextChars",
                properties.getMaxTextChars());
    }

    public Map<String, Object> configuration(String designType) {
        var c = new LinkedHashMap<String, Object>();
        c.put("planProvider", properties.getPlanProvider());
        c.put("planProtocol", properties.getPlanProtocol());
        c.put("imageProvider", properties.getImageProvider());
        c.put("imageProtocol", properties.getImageProtocol());
        c.put("planEndpoint", properties.getPlanEndpoint());
        c.put("planModel", properties.getPlanModel());
        c.put("imageEndpoint", properties.getImageEndpoint());
        c.put("imageModel", properties.getImageModel());
        c.put("imageParameters", properties.getImageParameters());
        c.put("timeoutSeconds", properties.getTimeoutSeconds());
        c.put("maxResponseBytes", properties.getMaxResponseBytes());
        c.putAll(budgets());
        return ImageComposition.configure(c, properties.getImageSizesByType(), designType);
    }

    public Map<String, Object> credentials(Map<String, Object> saved, boolean evaluation) {
        var c = new LinkedHashMap<>(saved);
        if (!ModelProtocols.CHAT.equals(c.get("planProtocol"))
                || (!evaluation
                        && !ModelProtocols.imageSupported(String.valueOf(c.get("imageProtocol")))))
            throw error(503, "GENERATION_UNAVAILABLE", "原模型协议不可用");
        String pm = String.valueOf(c.get("planModel")), im = String.valueOf(c.get("imageModel"));
        String pk =
                pm.equals(properties.getPlanModel())
                                && Objects.equals(
                                        c.get("planEndpoint"), properties.getPlanEndpoint())
                        ? properties.getPlanApiKey()
                        : properties.getPlanCredentials().get(c.get("planEndpoint") + "|" + pm);
        String ik =
                im.equals(properties.getImageModel())
                                && Objects.equals(
                                        c.get("imageEndpoint"), properties.getImageEndpoint())
                        ? properties.getImageApiKey()
                        : properties.getImageCredentials().get(c.get("imageEndpoint") + "|" + im);
        if (pk == null || pk.isBlank() || (!evaluation && (ik == null || ik.isBlank())))
            throw error(503, "GENERATION_UNAVAILABLE", "原模型配置凭据不可用");
        c.put("planApiKey", pk);
        if (!evaluation) c.put("imageApiKey", ik);
        return c;
    }

    public String digest(Object value) {
        return sha(json.writeValueAsString(canonical(value)));
    }

    private Object canonical(Object value) {
        if (value instanceof Map<?, ?> m) {
            var sorted = new TreeMap<String, Object>();
            m.forEach((k, v) -> sorted.put(k.toString(), canonical(v)));
            return sorted;
        }
        if (value instanceof List<?> l) return l.stream().map(this::canonical).toList();
        return value;
    }

    private static String sha(String s) {
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public Map<String, Object> read(String value) {
        return value == null ? Map.of() : json.readValue(value, Map.class);
    }

    public static Map<String, Object> map(Object value) {
        return value instanceof Map<?, ?> ? (Map<String, Object>) value : Map.of();
    }

    public static List<Map<String, Object>> list(Object value) {
        return value instanceof List<?> ? (List<Map<String, Object>>) value : List.of();
    }

    private static ApiException error(int status, String code, String message) {
        return new ApiException(status, code, message);
    }
}
