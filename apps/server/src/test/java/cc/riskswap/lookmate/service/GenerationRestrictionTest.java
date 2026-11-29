package cc.riskswap.lookmate.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import cc.riskswap.lookmate.common.exception.ApiException;
import cc.riskswap.lookmate.config.AssetProperties;
import cc.riskswap.lookmate.config.GenerationProperties;
import cc.riskswap.lookmate.dao.entity.FileAssetRow;
import cc.riskswap.lookmate.dao.entity.PreferenceRow;
import cc.riskswap.lookmate.dao.entity.ProfileRow;
import cc.riskswap.lookmate.dao.mapper.FileMapper;
import cc.riskswap.lookmate.dao.mapper.PreferenceMapper;
import cc.riskswap.lookmate.dao.mapper.ProfileMapper;
import cc.riskswap.lookmate.integration.storage.ObjectStorage;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import tools.jackson.databind.json.JsonMapper;

class GenerationRestrictionTest {
    private static final long USER = 1L;
    private static final long FILE = 10L;
    private static final String RESTRICTION_NOTE = "保留工作场合的着装要求";
    private GenerationService service;

    @BeforeEach
    void setUp() {
        var properties = new GenerationProperties();
        properties.setPreviewSecret("test-secret-is-at-least-thirty-two-characters");
        properties.setPlanApiKey("unused");
        properties.setImageApiKey("unused");
        var storage = mock(ObjectStorage.class);
        when(storage.available()).thenReturn(true);
        var manager = mock(PlatformTransactionManager.class);
        when(manager.getTransaction(any())).thenAnswer(call -> new SimpleTransactionStatus());

        var profile = new ProfileRow();
        profile.setVersion(1L);
        profile.setGender("MALE");
        var profiles = mock(ProfileMapper.class);
        when(profiles.profile(USER)).thenReturn(profile);
        var person = new FileAssetRow();
        person.setStatus("READY");
        person.setSizeBytes(100L);
        var files = mock(FileMapper.class);
        when(files.find(USER, FILE)).thenReturn(person);
        var preference = new PreferenceRow();
        preference.setRestrictions(
                """
                ["NO_SHORTENING","NO_SHORTS","NO_MIDRIFF","NO_SHAVED_SIDES","NO_HIGH_HEELS","NO_BANGS"]
                """);
        preference.setDyeAcceptance("REJECT");
        preference.setPermAcceptance("REJECT");
        preference.setRestrictionNote(RESTRICTION_NOTE);
        var preferences = mock(PreferenceMapper.class);
        when(preferences.get(USER)).thenReturn(preference);

        service =
                new GenerationService(
                        null,
                        profiles,
                        preferences,
                        null,
                        files,
                        properties,
                        new AssetProperties(),
                        storage,
                        null,
                        JsonMapper.builder().build(),
                        manager,
                        null,
                        new OutfitInspirationCatalogService());
    }

    private Map<String, Object> preview(String designType, List<String> overrides) {
        return service.preview(
                USER,
                Map.of(
                        "designType",
                        designType,
                        "personFileId",
                        Long.toString(FILE),
                        "profileVersion",
                        "1",
                        "constraintOverrides",
                        overrides));
    }

    @Test
    void preflightIncludesRestrictionsForTheDesignTypeAndKeepsTheirSavedOrder() {
        var outfit = GenerationService.list(preview("OUTFIT", List.of()).get("restrictions"));
        assertThat(outfit)
                .extracting(row -> row.get("text"))
                .containsExactly("不穿短裤", "不露腰腹", "不穿高跟鞋", RESTRICTION_NOTE);
        var hairstyle = GenerationService.list(preview("HAIRSTYLE", List.of()).get("restrictions"));
        assertThat(hairstyle)
                .extracting(row -> row.get("text"))
                .containsExactly("不剪短头发", "两侧不剃光", "不剪刘海", "不染发", "不烫发", RESTRICTION_NOTE);
        var overall = GenerationService.list(preview("OVERALL", List.of()).get("restrictions"));
        assertThat(overall)
                .extracting(row -> row.get("text"))
                .containsExactly(
                        "不剪短头发",
                        "不穿短裤",
                        "不露腰腹",
                        "两侧不剃光",
                        "不穿高跟鞋",
                        "不剪刘海",
                        "不染发",
                        "不烫发",
                        RESTRICTION_NOTE);
    }

    @Test
    void onlyApplicableRestrictionsCanBeOverriddenForThisDesign() {
        var result = preview("HAIRSTYLE", List.of("NO_SHAVED_SIDES"));
        assertThat(result).containsEntry("canSubmit", true);
        assertThat(GenerationService.list(result.get("restrictions")))
                .contains(Map.of("id", "NO_SHAVED_SIDES", "text", "两侧不剃光", "overridden", true))
                .contains(Map.of("id", "NO_BANGS", "text", "不剪刘海", "overridden", false));
        assertThat(GenerationService.list(result.get("constraintOverrides")))
                .containsExactly(Map.of("id", "NO_SHAVED_SIDES", "originalText", "两侧不剃光"));
        assertThatThrownBy(() -> preview("HAIRSTYLE", List.of("NO_SHORTS")))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        failure -> assertThat(failure.getCode()).isEqualTo("VALIDATION_ERROR"));
    }
}
