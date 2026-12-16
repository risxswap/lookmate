package cc.riskswap.lookmate;

import static cc.riskswap.lookmate.service.GenerationService.list;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import cc.riskswap.lookmate.common.exception.ApiException;
import cc.riskswap.lookmate.common.model.param.StudioParameters;
import cc.riskswap.lookmate.config.GenerationProperties;
import cc.riskswap.lookmate.dao.entity.FileAssetRow;
import cc.riskswap.lookmate.dao.mapper.StudioPreviewMapper;
import cc.riskswap.lookmate.integration.ai.GenerationGateway;
import cc.riskswap.lookmate.integration.storage.ObjectStorage;
import cc.riskswap.lookmate.service.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class StudioRoleServiceTest {
    private static final String ROLES =
            """
    {"roles":[{"referenceRole":"r1","label":"窗边坐着的人"},{"referenceRole":"r2","label":"右边站着的人"}]}
    """;
    private final StudioPreviewMapper files = mock(StudioPreviewMapper.class);
    private final ObjectStorage storage = mock(ObjectStorage.class);
    private final GenerationGateway gateway = mock(GenerationGateway.class);
    private final GenerationService generation = mock(GenerationService.class);
    private final PlanningSlots slots = mock(PlanningSlots.class);
    private final Clock clock = mock(Clock.class);
    private final GenerationProperties props = new GenerationProperties();
    private final StudioRoleService service =
            new StudioRoleService(files, storage, generation, gateway, props, slots, clock);
    private final FileAssetRow file = new FileAssetRow();

    @BeforeEach
    void setup() throws Exception {
        when(clock.instant()).thenReturn(Instant.ofEpochSecond(600));
        props.setPreviewSecret("0123456789abcdef0123456789abcdef");
        props.setPreviewSeconds(30);
        file.setId(34L);
        file.setUserId(1L);
        file.setBucket("test");
        file.setStorageKey("reference");
        file.setScope("REFERENCE");
        file.setStatus("READY");
        file.setSizeBytes(3L);
        file.setMimeType("image/jpeg");
        when(files.files(anyLong(), anyCollection())).thenAnswer(i -> List.of(file));
        when(slots.acquire(eq(true), anyLong())).thenReturn(true);
        when(storage.read("test", "reference", 3)).thenReturn(new byte[] {1, 2, 3});
        when(generation.credentials(anyMap(), eq(true)))
                .thenReturn(Map.of("planApiKey", "credential"));
        when(gateway.plan(anyMap(), anyString(), anyString(), anyList())).thenReturn(ROLES);
    }

    private Map<String, Object> reference() {
        return new HashMap<>(
                Map.of(
                        "fileId",
                        "34",
                        "uses",
                        List.of("POSE", "SCENE", "CLOTHING"),
                        "sceneMode",
                        "PRESERVE"));
    }

    private Map<String, Object> input(int count, Map<String, Object> ref) {
        var actors = new ArrayList<Map<String, Object>>();
        for (int i = 1; i <= count; i++)
            actors.add(
                    Map.of(
                            "roleKey",
                            "p" + i,
                            "personId",
                            "" + i,
                            "version",
                            "0",
                            "clothing",
                            Map.of("mode", "REFERENCE")));
        var frame =
                Map.of("scene", Map.of("mode", "REFERENCE"), "pose", Map.of("mode", "REFERENCE"));
        return StudioParameters.normalize(
                Map.of(
                        "kind",
                        "STUDIO",
                        "origin",
                        "REFERENCE",
                        "participants",
                        actors,
                        "references",
                        List.of(ref),
                        "frame",
                        frame));
    }

    private Map<String, Object> recognized(int count) {
        var summary = service.resolve(1L, input(count, reference()), Map.of(), true);
        var ref = summary.getFirst();
        assertThat(ref.remove("roles")).isNotNull();
        clearInvocations(storage, slots, gateway);
        return ref;
    }

    private void error(String code, Runnable op) {
        assertThatThrownBy(op::run)
                .isInstanceOfSatisfying(
                        ApiException.class, e -> assertThat(e.getCode()).isEqualTo(code));
    }

    @Test
    void recognizesOnlyReferenceAndReusesSignedRolesForSubmission() throws Exception {
        var normalized = input(2, reference());
        var summary = service.resolve(1L, normalized, Map.of(), true);
        verify(slots).release();
        verify(gateway)
                .plan(
                        eq(Map.of("planApiKey", "credential")),
                        contains("Studio reference role analysis"),
                        anyString(),
                        argThat(
                                images ->
                                        images.size() == 1
                                                && Arrays.equals(
                                                        images.getFirst().getBytes(),
                                                        new byte[] {1, 2, 3})));
        assertThat(summary.getFirst()).containsKeys("roles", "bindings", "roleToken");
        var frozen = StudioRoleService.withoutTokens(summary);
        assertThat(frozen.getFirst()).containsKey("roles").doesNotContainKey("roleToken");
        assertThat(list(normalized.get("references")).getFirst())
                .containsKey("bindings")
                .doesNotContainKeys("roleToken", "roles");
        var confirmed = new HashMap<>(summary.getFirst());
        confirmed.remove("roles");
        var submitted = input(2, confirmed);
        assertThat(StudioParameters.forDigest(submitted)).isEqualTo(normalized);
        clearInvocations(storage, gateway, slots);
        var verified = service.resolve(1L, submitted, Map.of(), false);
        assertThat(verified).isEqualTo(summary);
        assertThat(submitted).isEqualTo(normalized);
        verifyNoInteractions(storage, gateway, slots);
    }

    private Map<String, Object> binding(int actor, int source, String... uses) {
        return Map.of("roleKey", "p" + actor, "referenceRole", "r" + source, "uses", List.of(uses));
    }

    @Test
    void swapsPoseOnlyAndPermitsSceneChanges() {
        var ref = recognized(2);
        ref.put("sceneMode", "RECREATE");
        ref.put(
                "bindings",
                List.of(
                        binding(2, 1, "POSE"),
                        binding(2, 2, "CLOTHING"),
                        binding(1, 1, "CLOTHING"),
                        binding(1, 2, "POSE")));
        var summary = service.resolve(1L, input(2, ref), Map.of(), true);
        assertThat(list(summary.getFirst().get("bindings")))
                .containsExactly(
                        binding(1, 1, "CLOTHING"),
                        binding(1, 2, "POSE"),
                        binding(2, 1, "POSE"),
                        binding(2, 2, "CLOTHING"));
        assertThat(service.resolve(1L, input(2, ref), Map.of(), false)).isEqualTo(summary);
        verifyNoInteractions(storage, gateway, slots);
    }

    @Test
    void acceptsRemainingRolesAfterParticipantRemoval() {
        when(gateway.plan(anyMap(), anyString(), anyString(), anyList()))
                .thenReturn(
                        ROLES.replace("]}", ",{\"referenceRole\":\"r3\",\"label\":\"门边的人\"}]}"));
        var ref = recognized(3);
        ref.put(
                "bindings",
                List.of(binding(1, 1, "POSE", "CLOTHING"), binding(2, 3, "POSE", "CLOTHING")));
        assertThat(service.resolve(1L, input(2, ref), Map.of(), true)).hasSize(1);
        verifyNoInteractions(storage, gateway, slots);
    }

    @Test
    void rejectsForgedIncompleteAndRepeatedAssignmentsBeforeAnyCall() {
        var ref = recognized(2);
        ref.put("bindings", List.of(binding(1, 1, "POSE", "CLOTHING"), binding(2, 2, "POSE")));
        error("INVALID_ARGUMENT", () -> input(2, ref));
        ref.put(
                "bindings",
                List.of(binding(1, 1, "POSE", "CLOTHING"), binding(2, 1, "POSE", "CLOTHING")));
        error("INVALID_ARGUMENT", () -> input(2, ref));
        ref.put(
                "bindings",
                List.of(binding(1, 1, "POSE", "CLOTHING"), binding(2, 999, "POSE", "CLOTHING")));
        error("INVALID_ARGUMENT", () -> service.resolve(1L, input(2, ref), Map.of(), true));
        error("PREVIEW_STALE", () -> service.resolve(1L, input(2, reference()), Map.of(), false));
        verifyNoInteractions(storage, gateway, slots);
    }

    @Test
    void rejectsDifferentUserFileScopeSizeTamperedTokenAndExpiry() {
        var ref = recognized(2);
        error("FILE_NOT_FOUND", () -> service.resolve(2L, input(2, ref), Map.of(), true));
        file.setUserId(2L);
        error("PREVIEW_STALE", () -> service.resolve(2L, input(2, ref), Map.of(), false));
        file.setUserId(1L);
        file.setScope("AVATAR");
        error("FILE_NOT_FOUND", () -> service.resolve(1L, input(2, ref), Map.of(), true));
        file.setScope("REFERENCE");
        file.setSizeBytes(4L);
        error("PREVIEW_STALE", () -> service.resolve(1L, input(2, ref), Map.of(), true));
        file.setSizeBytes(3L);
        file.setId(35L);
        ref.put("fileId", "35");
        error("PREVIEW_STALE", () -> service.resolve(1L, input(2, ref), Map.of(), true));
        ref.put("fileId", "34");
        file.setId(34L);
        var token = ref.get("roleToken");
        ref.put("roleToken", token + "a");
        error("PREVIEW_STALE", () -> service.resolve(1L, input(2, ref), Map.of(), true));
        ref.put("roleToken", token);
        when(clock.instant()).thenReturn(Instant.ofEpochSecond(630));
        error("PREVIEW_STALE", () -> service.resolve(1L, input(2, ref), Map.of(), false));
        verifyNoInteractions(storage, gateway, slots);
    }

    @Test
    void doesNotInferAmbiguousRolesOrGuessHeadcount() {
        when(gateway.plan(anyMap(), anyString(), anyString(), anyList()))
                .thenReturn(
                        "{}", ROLES.replace("r2", "r1"), ROLES.replace("右边站着的人", "窗边坐着的人"), ROLES);
        for (int i = 0; i < 3; i++)
            error(
                    "REFERENCE_ROLES_UNCLEAR",
                    () -> service.resolve(1L, input(2, reference()), Map.of(), true));
        error(
                "REFERENCE_ROLES_UNCLEAR",
                () -> service.resolve(1L, input(3, reference()), Map.of(), true));
        verify(slots, times(4)).release();
    }

    @Test
    void noIdentityDisclosureOrCallsOnSingleSharedOnlyOrInsideTransaction() {
        var raw =
                Map.<String, Object>of(
                        "kind",
                        "STUDIO",
                        "origin",
                        "REFERENCE",
                        "participants",
                        List.of(
                                Map.of("roleKey", "p1", "personId", "1", "version", "0"),
                                Map.of("roleKey", "p2", "personId", "2", "version", "0")),
                        "references",
                        List.of(
                                Map.of(
                                        "fileId",
                                        "34",
                                        "uses",
                                        List.of("LIGHT", "SCENE"),
                                        "sceneMode",
                                        "RECREATE")),
                        "frame",
                        Map.of("scene", Map.of("mode", "REFERENCE")));
        service.resolve(1L, StudioParameters.normalize(raw), Map.of(), true);
        service.resolve(1L, input(1, reference()), Map.of(), true);
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertThatThrownBy(() -> service.resolve(1L, input(2, reference()), Map.of(), true))
                    .isInstanceOf(IllegalStateException.class);
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
        verifyNoInteractions(storage, gateway, slots);
    }
}
