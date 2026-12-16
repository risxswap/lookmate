package cc.riskswap.lookmate.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import cc.riskswap.lookmate.config.*;
import cc.riskswap.lookmate.integration.storage.ObjectStorage;
import java.util.*;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class ModelConfigurationTest {
    private GenerationService service(GenerationProperties p) {
        return new GenerationService(
                p, new AssetProperties(), mock(ObjectStorage.class), JsonMapper.builder().build());
    }

    @Test
    void textEvaluationDoesNotRequireImageProviderConfiguration() {
        var p = new GenerationProperties();
        p.setPlanApiKey("plan");
        p.setPlanningMaxImages(10);
        p.setMaxInputBytes(100000);
        p.setMaxTextChars(10000);
        p.setImageProvider("");
        p.setImageProtocol("unsupported");
        p.setImageEndpoint("");
        var storage = mock(ObjectStorage.class);
        when(storage.available()).thenReturn(true);
        var service =
                new GenerationService(
                        p, new AssetProperties(), storage, JsonMapper.builder().build());
        assertThatCode(() -> service.requireAvailable(true)).doesNotThrowAnyException();
        assertThat(service.credentials(service.configuration("OVERALL"), true))
                .containsEntry("planApiKey", "plan")
                .doesNotContainKey("imageApiKey");
        assertThatThrownBy(() -> service.requireAvailable(false)).hasMessage("设计生成尚未配置或暂不可用");
        p.setPlanProtocol("unsupported");
        assertThatThrownBy(() -> service.requireAvailable(true)).hasMessage("设计生成尚未配置或暂不可用");
    }

    @Test
    void snapshotsNeverReceiveDifferentEndpointCredentials() {
        var p = new GenerationProperties();
        p.setPlanApiKey("new-plan-key");
        p.setImageApiKey("new-image-key");
        var service = service(p);
        var saved = new HashMap<String, Object>();
        saved.put("planProtocol", "openai-chat");
        saved.put("imageProtocol", "openai-edits");
        saved.put("planEndpoint", "https://old.example/chat");
        saved.put("planModel", p.getPlanModel());
        saved.put("imageEndpoint", "https://old.example/edits");
        saved.put("imageModel", p.getImageModel());
        assertThatThrownBy(() -> service.credentials(saved, false)).hasMessage("原模型配置凭据不可用");
        p.getPlanCredentials()
                .put(saved.get("planEndpoint") + "|" + p.getPlanModel(), "old-plan-key");
        p.getImageCredentials()
                .put(saved.get("imageEndpoint") + "|" + p.getImageModel(), "old-image-key");
        var resolved = service.credentials(saved, false);
        assertThat(resolved)
                .containsEntry("imageProtocol", "openai-edits")
                .containsEntry("planProtocol", "openai-chat")
                .containsEntry("planApiKey", "old-plan-key")
                .containsEntry("imageApiKey", "old-image-key");
        assertThat(saved).doesNotContainKeys("planApiKey", "imageApiKey");
    }

    @Test
    void newSnapshotUsesGptImage2MultipartAndConfiguredBudgetWithoutSecrets() {
        var p = new GenerationProperties();
        p.setImageMaxImages(10);
        p.setImageApiKey("secret");
        var service = service(p);
        assertThat(service.configuration("OVERALL"))
                .containsEntry("imageProtocol", "openai-edits")
                .containsEntry("imageProvider", "openai")
                .containsEntry("imageModel", "gpt-image-2")
                .containsEntry("imageMaxImages", 10)
                .doesNotContainKeys("planApiKey", "imageApiKey");
        p.setImageProtocol("openai-edits");
        assertThat(service.budgets()).containsEntry("imageMaxImages", 10);
    }

    @Test
    void recognitionSnapshotChangesWithEndpointAndProtocolAndExcludesKey() {
        var p = new RecognitionProperties();
        p.setApiKey("private-value");
        var storage = mock(ObjectStorage.class);
        when(storage.available()).thenReturn(true);
        var availability = new RecognitionAvailability(p, storage, JsonMapper.builder().build());
        assertThat(availability.available()).isTrue();
        String before = availability.configSnapshot();
        assertThat(before).contains("siliconflow", "openai-chat").doesNotContain("private-value");
        p.setEndpoint("https://alternate.example/chat");
        assertThat(availability.configSnapshot()).isNotEqualTo(before);
        p.setProtocol("unsupported");
        assertThat(availability.available()).isFalse();
    }

    @Test
    void singleReferenceProtocolCapsTheEffectiveImageBudget() {
        var p = new GenerationProperties();
        p.setImageMaxImages(9);
        p.setImageProtocol("siliconflow-images");
        assertThat(service(p).configuration("OVERALL")).containsEntry("imageMaxImages", 1);
    }
}
