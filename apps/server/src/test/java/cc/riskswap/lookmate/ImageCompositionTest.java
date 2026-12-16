package cc.riskswap.lookmate;

import static org.junit.jupiter.api.Assertions.*;

import cc.riskswap.lookmate.common.util.ImageComposition;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ImageCompositionTest {
    private Map<String, Object> base(Map<String, Object> p) {
        return Map.of(
                "imageEndpoint",
                "https://provider.example/images",
                "imageProtocol",
                "openai-edits",
                "imageModel",
                "gpt-image-2",
                "imageParameters",
                p);
    }

    @Test
    void configuredSizesAndIsolation() {
        var b = base(Map.of());
        var h = ImageComposition.configure(b, Map.of("HAIRSTYLE", "1024x1024"), "HAIRSTYLE");
        var o = ImageComposition.configure(b, Map.of("OVERALL", "768x1024"), "OVERALL");
        assertEquals("1024x1024", ((Map<?, ?>) h.get("imageParameters")).get("size"));
        assertEquals("768x1024", ((Map<?, ?>) o.get("imageParameters")).get("size"));
        assertTrue(ImageComposition.prompt(h).contains("head-and-shoulders"));
        assertTrue(ImageComposition.prompt(o).contains("head to shoes"));
        assertFalse(b.containsKey("compositionType"));
        assertTrue(((Map<?, ?>) b.get("imageParameters")).isEmpty());
    }

    @Test
    void explicitAndCustomModels() {
        var h =
                ImageComposition.configure(
                        base(Map.of("size", "960x1280")),
                        Map.of("HAIRSTYLE", "512x512"),
                        "HAIRSTYLE");
        assertEquals("960x1280", ((Map<?, ?>) h.get("imageParameters")).get("size"));
        var other =
                Map.<String, Object>of(
                        "imageProtocol",
                        "openai-edits",
                        "imageModel",
                        "custom",
                        "imageParameters",
                        Map.of());
        assertTrue(
                ((Map<?, ?>)
                                ImageComposition.configure(other, Map.of(), "OVERALL")
                                        .get("imageParameters"))
                        .isEmpty());
        assertEquals(
                "1024x1536",
                ((Map<?, ?>)
                                ImageComposition.configure(
                                                other, Map.of("OVERALL", "1024x1536"), "OVERALL")
                                        .get("imageParameters"))
                        .get("size"));
    }
}
