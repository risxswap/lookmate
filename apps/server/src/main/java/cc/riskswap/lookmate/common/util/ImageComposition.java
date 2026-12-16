package cc.riskswap.lookmate.common.util;

import java.util.LinkedHashMap;
import java.util.Map;

/** Resolves framing for a studio image request. */
public final class ImageComposition {
    private ImageComposition() {}

    public static Map<String, Object> configure(
            Map<String, Object> base, Map<String, String> sizes, String type) {
        var result = new LinkedHashMap<>(base);
        var parameters = new LinkedHashMap<String, Object>();
        if (base.get("imageParameters") instanceof Map<?, ?> original)
            original.forEach((key, value) -> parameters.put((String) key, value));
        String protocol = String.valueOf(base.get("imageProtocol"));
        String key = "siliconflow-images".equals(protocol) ? "image_size" : "size";
        String size = sizes.get(type);
        if (!parameters.containsKey(key) && size != null && !size.isBlank())
            parameters.put(key, size);
        result.put("imageParameters", parameters);
        result.put("compositionType", type);
        return result;
    }

    public static String prompt(Map<String, Object> config) {
        if (!config.containsKey("compositionType")) return "";
        return "HAIRSTYLE".equals(config.get("compositionType"))
                ? "\nFrame a head-and-shoulders portrait showing the complete hairstyle and hair edges without cropping."
                : "\nFrame the complete person from head to shoes, with all outfit details visible; do not crop head or feet.";
    }
}
