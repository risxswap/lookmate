package cc.riskswap.lookmate;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import cc.riskswap.lookmate.common.exception.ApiException;
import cc.riskswap.lookmate.common.model.dto.OutfitDto;
import cc.riskswap.lookmate.dao.mapper.*;
import cc.riskswap.lookmate.integration.storage.ObjectStorage;
import cc.riskswap.lookmate.service.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.*;

@EnabledIfEnvironmentVariable(named = "LOOKMATE_INTEGRATION", matches = "true")
@SpringBootTest(
        properties = {
            "lookmate.generation.preview-secret=local-test-preview-secret-32-characters",
            "lookmate.generation.plan-api-key=test"
        })
@org.springframework.test.context.bean.override.mockito.MockitoBean(
        types = {
            cc.riskswap.lookmate.scheduler.AssetScheduler.class,
            cc.riskswap.lookmate.scheduler.RecognitionScheduler.class,
            cc.riskswap.lookmate.scheduler.GenerationScheduler.class
        })
class OutfitIntegrationTest {
    private static final long USER = -1401, OTHER = -1402, FILE = 9007199254801000L;
    @Autowired OutfitService service;
    @Autowired StudioPreviewService preview;
    @MockitoBean ObjectStorage storage;
    @Autowired DesignLifecycleService lifecycle;
    @Autowired FileMapper files;
    @Autowired WardrobeService wardrobe;
    @Autowired JdbcTemplate jdbc;
    @MockitoSpyBean OutfitMapper mapper;
    @MockitoBean RecognitionAvailability availability;
    private String dress;
    private Long person, other, sibling;

    @BeforeEach
    void setup() {
        clean();
        when(availability.available()).thenReturn(false);
        when(availability.configSnapshot()).thenReturn("{}");
        for (long user : new long[] {USER, OTHER})
            jdbc.update(
                    "INSERT INTO `user`(id,username,password_hash,created_at,updated_at) VALUES(?,?,'TEST',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",
                    user,
                    "outfit_test_" + -user);
        DefaultPersonFixture.create(jdbc, USER);
        DefaultPersonFixture.create(jdbc, OTHER);
        person =
                jdbc.queryForObject(
                        "SELECT default_person_id FROM `user` WHERE id=?", Long.class, USER);
        other =
                jdbc.queryForObject(
                        "SELECT default_person_id FROM `user` WHERE id=?", Long.class, OTHER);
        jdbc.update(
                "INSERT INTO person(user_id,client_request_id,create_hash,name,created_at,updated_at) VALUES (?,UUID(),UNHEX(SHA2('我',256)),'我',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",
                USER);
        sibling =
                jdbc.queryForObject(
                        "SELECT id FROM person WHERE user_id=? AND id<>?",
                        Long.class,
                        USER,
                        person);
        jdbc.update(
                "INSERT INTO file_asset(id,user_id,person_id,scope,bucket,storage_key,status,mime_type,size_bytes,width,height,created_at,updated_at) VALUES(?,?,?,'DRESS','test','outfit-test','READY','image/jpeg',100,10,10,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",
                FILE,
                USER,
                person);
        dress =
                wardrobe.create(
                                USER,
                                person,
                                Map.of(
                                        "name",
                                        "白衬衫",
                                        "categoryId",
                                        wardrobe.categories().getFirst().getId(),
                                        "images",
                                        List.of(Map.of("fileId", "" + FILE))))
                        .getId();
    }

    @AfterEach
    void clean() {
        reset(mapper);
        for (String table :
                List.of(
                        "person",
                        "file_reference",
                        "outfit_scene",
                        "outfit_scene_option",
                        "outfit_group_member",
                        "outfit_group",
                        "outfit_item_asset",
                        "outfit_item",
                        "outfit",
                        "design_participant",
                        "design_shot",
                        "design_group",
                        "design_series",
                        "model_call",
                        "dress_recognition",
                        "dress_image",
                        "dress",
                        "file_asset"))
            jdbc.update("DELETE FROM " + table + " WHERE user_id IN (?,?)", USER, OTHER);
        jdbc.update("DELETE FROM `user` WHERE id IN (?,?)", USER, OTHER);
    }

    private OutfitDto create(String name) {
        return service.create(USER, person, Map.of("name", name, "dressIds", List.of(dress)));
    }

    private void error(Runnable operation, String code) {
        assertThatThrownBy(operation::run)
                .isInstanceOfSatisfying(
                        ApiException.class, e -> assertThat(e.getCode()).isEqualTo(code));
    }

    @Test
    void projectsAnEntirePageInFiveReadsAndKeepsRelationsWhenOnlyRenamed() {
        var first = create("first");
        var group = service.createGroup(USER, person, Map.of("name", "工作"));
        var second = service.createGroup(USER, person, Map.of("name", "休息"));
        service.patch(
                USER,
                person,
                first.getId(),
                Map.of("version", "0", "groupIds", List.of(group.getId(), second.getId())));
        clearInvocations(mapper);
        var renamed =
                service.patch(
                        USER,
                        person,
                        first.getId(),
                        Map.of(
                                "version",
                                "1",
                                "name",
                                "新名称",
                                "dressIds",
                                List.of(dress),
                                "groupIds",
                                List.of(second.getId(), group.getId())));
        assertThat(renamed.getRevision()).isEqualTo("0");
        verify(mapper, never()).deleteAssets(anyLong(), anyLong());
        verify(mapper, never()).deleteItems(anyLong(), anyLong(), anyLong());
        verify(mapper, never()).deleteMembers(anyLong(), anyLong(), anyLong());
        verify(mapper, never()).insertItem(any());
        verify(mapper, never()).member(anyLong(), anyLong(), anyLong(), anyLong());
        verify(mapper, never()).asset(anyLong(), anyLong(), anyLong());
        for (int n = 1; n < 20; n++) create("搭配" + n);
        clearInvocations(mapper);
        var page = service.list(USER, person, "1", "20", null);
        assertThat(page.getTotal()).isEqualTo(20);
        assertThat(page.getItems())
                .hasSize(20)
                .allSatisfy(outfit -> assertThat(outfit.getItems()).hasSize(1));
        verify(mapper).list(USER, person, null, null, 20, 0);
        verify(mapper).items(eq(USER), eq(person), anyList());
        verify(mapper).memberships(eq(USER), eq(person), anyList());
        verify(mapper).scenes(eq(USER), eq(person), anyList());
        verify(mapper).count(USER, person, null, null);
        verifyNoMoreInteractions(mapper);
        assertThat(
                        service.patch(
                                        USER,
                                        person,
                                        first.getId(),
                                        Map.of("version", "2", "groupIds", List.of()))
                                .getGroups())
                .isEmpty();
    }

    @Test
    void incompleteCombinationSnapshotsRemainAfterSourceChangesAndDeletion() {
        var outfit = create("通勤");
        assertThat(outfit.getRevision()).isEqualTo("0");
        wardrobe.patch(USER, person, dress, Map.of("version", "0", "name", "后来改名"));
        var edited =
                service.patch(
                        USER,
                        person,
                        outfit.getId(),
                        Map.of("version", "0", "dressIds", List.of(dress), "name", "通勤新名"));
        assertThat(edited.getRevision()).isEqualTo("0");
        assertThat(edited.getItems().getFirst()).containsEntry("dressName", "白衬衫");
        wardrobe.delete(USER, person, dress, "1");
        assertThat(service.detail(USER, person, outfit.getId()).getItems().getFirst())
                .containsEntry("missing", true);
        assertThat(FileReferenceCounts.forAsset(jdbc, FILE)).isEqualTo(1);
        service.patch(USER, person, outfit.getId(), Map.of("version", "1", "note", "塞前摆"));
        error(
                () -> service.snapshotForGeneration(USER, person, outfit.getId(), "0"),
                "OUTFIT_CHANGED");
        assertThat(service.snapshotForGeneration(USER, person, outfit.getId(), "1"))
                .containsEntry("note", "塞前摆");
        service.delete(USER, person, outfit.getId(), "2");
        assertThat(FileReferenceCounts.forAsset(jdbc, FILE)).isZero();
    }

    @Test
    void groupingPinningPaginationOwnershipAndVersion() {
        var group = service.createGroup(USER, person, Map.of("name", "工作日"));
        var otherGroup = service.createGroup(USER, person, Map.of("name", "周末"));
        var first = create("first");
        create("second");
        create("third");
        service.patch(
                USER,
                person,
                first.getId(),
                Map.of(
                        "version",
                        "0",
                        "pinned",
                        true,
                        "groupIds",
                        List.of(group.getId(), otherGroup.getId())));
        var page = service.list(USER, person, "1", "2", null);
        assertThat(page.getTotal()).isEqualTo(3);
        assertThat(page.getItems()).hasSize(2);
        assertThat(page.getItems().getFirst().getId()).isEqualTo(first.getId());
        assertThat(service.list(USER, person, "2", "2", null).getItems()).hasSize(1);
        service.deleteGroup(USER, person, group.getId(), "0");
        var after = service.detail(USER, person, first.getId());
        assertThat(after.getVersion()).isEqualTo("2");
        assertThat(after.getRevision()).isEqualTo("0");
        assertThat(after.getGroups())
                .extracting(g -> g.getId())
                .containsExactly(otherGroup.getId());
        assertThat(service.list(USER, person, null, null, otherGroup.getId()).getTotal())
                .isEqualTo(1);
        error(
                () ->
                        service.patch(
                                USER,
                                person,
                                first.getId(),
                                Map.of("version", "1", "name", "stale")),
                "VERSION_CONFLICT");
        error(() -> service.detail(OTHER, other, first.getId()), "OUTFIT_NOT_FOUND");
        error(() -> service.delete(OTHER, other, first.getId(), "2"), "OUTFIT_NOT_FOUND");
        error(
                () -> service.createGroup(USER, person, Map.of("name", "周末")),
                "OUTFIT_GROUP_NAME_EXISTS");
        error(
                () ->
                        service.patchGroup(
                                OTHER,
                                other,
                                otherGroup.getId(),
                                Map.of("version", "0", "name", "foreign")),
                "OUTFIT_GROUP_NOT_FOUND");
    }

    @Test
    void scenesAreIndependentPaginatedAndVersionedWithoutRevisionChange() {
        var outfit = create("通勤组合");
        var tagged =
                service.setScenes(
                        USER,
                        person,
                        outfit.getId(),
                        Map.of("version", "0", "scenes", List.of("通勤", "参加婚礼", "通勤")));
        assertThat(tagged.getScenes()).containsExactly("通勤", "参加婚礼");
        assertThat(tagged.getRevision()).isEqualTo("0");
        assertThat(tagged.getVersion()).isEqualTo("1");
        assertThat(service.list(USER, person, "1", "1", null, "参加婚礼").getTotal()).isEqualTo(1);
        assertThat(service.list(USER, person, "1", "1", null, "运动").getTotal()).isZero();
        assertThat(service.sceneOptions(USER, person, "2", "6").getItems())
                .containsExactly(Map.of("name", "参加婚礼"));
        assertThat(service.sceneOptions(OTHER, other, "1", "20").getTotal()).isEqualTo(6);
        error(
                () ->
                        service.setScenes(
                                USER,
                                person,
                                outfit.getId(),
                                Map.of("version", "0", "scenes", List.of())),
                "VERSION_CONFLICT");
        error(
                () ->
                        service.setScenes(
                                OTHER,
                                other,
                                outfit.getId(),
                                Map.of("version", "1", "scenes", List.of())),
                "OUTFIT_NOT_FOUND");
        assertThat(service.list(OTHER, other, "1", "1", null, "参加婚礼").getTotal()).isZero();
        service.delete(USER, person, outfit.getId(), "1");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM outfit_scene WHERE user_id=?",
                                Long.class,
                                USER))
                .isZero();
    }

    @Test
    void removingOutfitKeepsWardrobeFileUsableUntilItsLastReferenceIsGone() {
        var outfit = create("通勤组合");
        assertThat(FileReferenceCounts.forAsset(jdbc, FILE)).isEqualTo(2);
        service.delete(USER, person, outfit.getId(), "0");
        assertThat(files.find(USER, FILE).getCleanupAfter()).isNull();
        assertThat(files.find(USER, FILE).getStatus()).isEqualTo("READY");
        wardrobe.delete(USER, person, dress, "0");
        assertThat(files.find(USER, FILE).getCleanupAfter()).isNotNull();
        assertThat(FileReferenceCounts.forAsset(jdbc, FILE)).isZero();
    }

    @Test
    void strictInputAndFailedWritesRollback() {
        error(
                () ->
                        service.create(
                                USER,
                                person,
                                Map.of(
                                        "name",
                                        "test",
                                        "dressIds",
                                        List.of(dress),
                                        "unexpected",
                                        true)),
                "VALIDATION_ERROR");
        error(
                () ->
                        service.create(
                                USER,
                                person,
                                Map.of("name", "test", "dressIds", List.of(dress, dress))),
                "VALIDATION_ERROR");
        error(
                () ->
                        service.create(
                                USER,
                                person,
                                Map.of("name", "test", "dressIds", List.of("9223372036854775806"))),
                "DRESS_NOT_FOUND");
        error(() -> service.list(USER, person, "0", "20", null), "VALIDATION_ERROR");
        doThrow(new IllegalStateException("injected write failure"))
                .when(mapper)
                .asset(eq(USER), anyLong(), eq(FILE));
        assertThatThrownBy(() -> create("rollback")).isInstanceOf(IllegalStateException.class);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM outfit WHERE user_id=?", Long.class, USER))
                .isZero();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM outfit_item WHERE user_id=?",
                                Long.class,
                                USER))
                .isZero();
    }

    private static final long GROUP = FILE + 100, SHOT = GROUP + 1;

    private void designFixture() {
        jdbc.update(
                """
            INSERT INTO design_group(id,user_id,kind,origin,status,shot_count,client_request_id,request_hash,input_snapshot,config_snapshot,created_at,updated_at)
            VALUES(?,?,'STUDIO','FREE','SUCCEEDED',1,UUID(),UNHEX(SHA2(UUID(),256)),'{}','{}',NOW(3),NOW(3))
            """,
                GROUP,
                USER);
        var styling =
                """
            {"items":[{"dressId":"9","name":"未选单品"},
                       {"dressId":"%s","ownerPersonId":"%s","fileId":"%s","name":"原方案衬衫","categoryCode":"%s"}]}
            """
                        .formatted(dress, person, FILE, wardrobe.categories().getFirst().getCode());
        jdbc.update(
                """
            INSERT INTO design_participant(user_id,group_id,person_id,role_key,position,person_snapshot,styling_snapshot,created_at,updated_at)
            VALUES(?,?,?,'wearer',1,'{}',?,NOW(3),NOW(3))
            """,
                USER,
                GROUP,
                sibling,
                styling);
        jdbc.update(
                """
            INSERT INTO file_asset(id,user_id,scope,bucket,storage_key,status,mime_type,size_bytes,width,height,created_at,updated_at)
            VALUES(?,?,'OUTPUT','test','outfit-output','READY','image/jpeg',100,10,10,NOW(3),NOW(3))
            """,
                FILE + 1,
                USER);
        var plan =
                """
            {"participants":[{"roleKey":"guest","dressIds":["9"]},{"roleKey":"wearer","dressIds":["%s"],"virtualClothing":["围巾"]}],"summary":"%s"}
            """
                        .formatted(dress, "长".repeat(2100));
        jdbc.update(
                """
            INSERT INTO design_shot(id,user_id,group_id,position,status,shot_plan,output_file_id,created_at,updated_at)
            VALUES(?,?,?,1,'SUCCEEDED',?,?,NOW(3),NOW(3))
            """,
                SHOT,
                USER,
                GROUP,
                plan,
                FILE + 1);
        jdbc.update(
                """
            INSERT INTO file_reference(user_id,file_id,owner_type,owner_id,role,position,created_at,updated_at)
            VALUES(?,?,'DESIGN_GROUP',?,'DRESS',1,NOW(3),NOW(3)),(?,?,'DESIGN_SHOT',?,'OUTPUT',1,NOW(3),NOW(3))
            """,
                USER,
                FILE,
                GROUP,
                USER,
                FILE + 1,
                SHOT);
    }

    @Test
    void copiesOnlyTheWearersRealItemsAndKeepsAssetsAfterSourceDeletion() {
        designFixture();
        var group = service.createGroup(USER, sibling, Map.of("name", "外出"));
        var copied =
                service.fromDesign(
                        USER,
                        sibling,
                        "" + GROUP,
                        Map.of(
                                "shotId",
                                "" + SHOT,
                                "pinned",
                                true,
                                "groupIds",
                                List.of(group.getId())));
        assertThat(copied.getName()).hasSize(100);
        assertThat(copied.getNote()).hasSize(2000);
        assertThat(copied.getGroups()).extracting(g -> g.getId()).containsExactly(group.getId());
        assertThat(copied.isPinned()).isTrue();
        assertThat(copied.getSourceDesignId()).isEqualTo("" + GROUP);
        assertThat(copied.getSourceShotId()).isEqualTo("" + SHOT);
        assertThat(copied.getItems()).hasSize(1);
        assertThat(copied.getItems().getFirst())
                .containsEntry("ownerPersonId", "" + person)
                .containsEntry("dressId", dress)
                .containsEntry("dressName", "原方案衬衫")
                .containsEntry("imageFileIds", List.of("" + FILE))
                .containsEntry("missing", false);
        error(
                () -> service.snapshotForGeneration(USER, person, copied.getId(), "0"),
                "OUTFIT_NOT_FOUND");
        wardrobe.delete(USER, person, dress, "0");
        lifecycle.remove(USER, "" + GROUP);
        var retained = service.detail(USER, sibling, copied.getId());
        assertThat(retained.getSourceDesignId()).isNull();
        assertThat(retained.getSourceShotId()).isNull();
        assertThat(retained.getSourceOutputFileId()).isEqualTo("" + (FILE + 1));
        assertThat(retained.getItems().getFirst()).containsEntry("missing", true);
        assertThat(FileReferenceCounts.forAsset(jdbc, FILE)).isOne();
        assertThat(FileReferenceCounts.forAsset(jdbc, FILE + 1)).isEqualTo(2);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM file_asset WHERE user_id=? AND cleanup_after IS NOT NULL",
                                Long.class,
                                USER))
                .isZero();
        service.delete(USER, sibling, copied.getId(), "0");
        assertThat(FileReferenceCounts.forAsset(jdbc, FILE)).isZero();
        assertThat(FileReferenceCounts.forAsset(jdbc, FILE + 1)).isZero();
    }

    @Test
    void savedBorrowedItemsCanBeEvaluatedEvenAfterBothSourcesAreDeleted() {
        designFixture();
        wardrobe.delete(USER, person, dress, "0");
        var copied =
                service.fromDesign(
                        USER, sibling, "" + GROUP, Map.of("shotId", "" + SHOT, "name", "回忆"));
        lifecycle.remove(USER, "" + GROUP);
        when(storage.available()).thenReturn(true);
        var clothing =
                Map.of(
                        "mode",
                        "FIXED",
                        "outfitId",
                        copied.getId(),
                        "revision",
                        copied.getRevision());
        var actor =
                Map.of(
                        "personId",
                        sibling.toString(),
                        "version",
                        "0",
                        "roleKey",
                        "p1",
                        "clothing",
                        clothing);
        var result =
                preview.preview(
                        USER,
                        Map.of(
                                "kind",
                                "OUTFIT_EVALUATION",
                                "origin",
                                "FREE",
                                "participants",
                                List.of(actor)));
        var member = GenerationService.list(result.get("participants")).getFirst();
        assertThat(GenerationService.list(member.get("items")).getFirst())
                .containsEntry("missing", true)
                .containsEntry("ownerPersonId", person.toString())
                .containsEntry("fileId", "" + FILE);
    }

    @Test
    void onlyCopiesVisibleSuccessfulShotsOfTheRequestedPersonAndAccount() {
        designFixture();
        var request = Map.<String, Object>of("shotId", "" + SHOT);
        error(() -> service.fromDesign(USER, sibling, "" + GROUP, Map.of()), "VALIDATION_ERROR");
        error(
                () ->
                        service.fromDesign(
                                USER,
                                sibling,
                                "" + GROUP,
                                Map.of("shotId", "" + SHOT, "name", "名".repeat(101))),
                "VALIDATION_ERROR");
        error(
                () ->
                        service.fromDesign(
                                USER,
                                sibling,
                                "" + GROUP,
                                Map.of("shotId", "" + SHOT, "ownerPersonId", "" + person)),
                "VALIDATION_ERROR");
        error(() -> service.fromDesign(USER, person, "" + GROUP, request), "DESIGN_NOT_FOUND");
        error(() -> service.fromDesign(OTHER, other, "" + GROUP, request), "DESIGN_NOT_FOUND");
        error(
                () -> service.fromDesign(USER, sibling, "" + GROUP, Map.of("shotId", "" + GROUP)),
                "DESIGN_NOT_FOUND");
        jdbc.update("UPDATE design_group SET hidden_at=NOW(3) WHERE id=?", GROUP);
        error(() -> service.fromDesign(USER, sibling, "" + GROUP, request), "DESIGN_NOT_FOUND");
        jdbc.update("UPDATE design_group SET hidden_at=NULL WHERE id=?", GROUP);
        jdbc.update("UPDATE design_shot SET status='FAILED' WHERE id=?", SHOT);
        error(() -> service.fromDesign(USER, sibling, "" + GROUP, request), "DESIGN_NOT_FOUND");
        jdbc.update("UPDATE design_shot SET status='SUCCEEDED',deleted_at=NOW(3) WHERE id=?", SHOT);
        error(() -> service.fromDesign(USER, sibling, "" + GROUP, request), "DESIGN_NOT_FOUND");
        jdbc.update(
                "UPDATE design_shot SET deleted_at=NULL,shot_plan=JSON_SET(shot_plan,'$.participants[1].dressIds',JSON_ARRAY()) WHERE id=?",
                SHOT);
        error(() -> service.fromDesign(USER, sibling, "" + GROUP, request), "DESIGN_NOT_USABLE");
    }

    @Test
    void refusesForgedAssetOwnershipOrScopeAndRollsBackTheCopy() {
        designFixture();
        var request = Map.<String, Object>of("shotId", "" + SHOT);
        jdbc.update("UPDATE file_asset SET person_id=? WHERE id=?", sibling, FILE);
        error(() -> service.fromDesign(USER, sibling, "" + GROUP, request), "FILE_NOT_FOUND");
        jdbc.update("UPDATE file_asset SET person_id=?,user_id=? WHERE id=?", person, OTHER, FILE);
        error(() -> service.fromDesign(USER, sibling, "" + GROUP, request), "FILE_NOT_FOUND");
        jdbc.update("UPDATE file_asset SET user_id=? WHERE id=?", USER, FILE);
        jdbc.update("UPDATE file_asset SET scope='DRESS' WHERE id=?", FILE + 1);
        error(() -> service.fromDesign(USER, sibling, "" + GROUP, request), "FILE_NOT_FOUND");
        jdbc.update("UPDATE file_asset SET scope='OUTPUT' WHERE id=?", FILE + 1);
        jdbc.update(
                "UPDATE design_participant SET styling_snapshot=JSON_SET(styling_snapshot,'$.items[1].fileId',?) WHERE group_id=?",
                "" + (FILE + 1),
                GROUP);
        error(() -> service.fromDesign(USER, sibling, "" + GROUP, request), "FILE_NOT_USABLE");
        assertThat(service.list(USER, sibling, "1", "10", null).getTotal()).isZero();
    }

    @Test
    void isolatesTwoSameNamePeopleInOneAccount() {
        var group = service.createGroup(USER, person, Map.of("name", "工作"));
        var peer = service.createGroup(USER, sibling, Map.of("name", "工作"));
        assertThat(group.getId()).isNotEqualTo(peer.getId());
        assertThat(service.groups(USER, sibling, "1", "1").getItems())
                .extracting(g -> g.getId())
                .containsExactly(peer.getId());
        var outfit =
                service.create(
                        USER,
                        person,
                        Map.of(
                                "name",
                                "正装",
                                "dressIds",
                                List.of(dress),
                                "groupIds",
                                List.of(group.getId())));
        var key = outfit.getId();
        assertThat(outfit.getPersonId()).isEqualTo(person.toString());
        service.setScenes(USER, person, key, Map.of("version", "0", "scenes", List.of("典礼")));
        assertThat(service.list(USER, sibling, "1", "1", null, "典礼").getTotal()).isZero();
        assertThat(service.sceneOptions(USER, sibling, "1", "20").getTotal()).isEqualTo(6);
        assertThat(service.list(USER, person, "1", "1", group.getId(), "典礼").getTotal())
                .isEqualTo(1);
        error(
                () ->
                        service.create(
                                USER, sibling, Map.of("name", "越界", "dressIds", List.of(dress))),
                "DRESS_NOT_FOUND");
        error(
                () ->
                        service.patch(
                                USER,
                                person,
                                key,
                                Map.of("version", "1", "groupIds", List.of(peer.getId()))),
                "OUTFIT_GROUP_NOT_FOUND");
        error(
                () -> service.list(USER, sibling, null, null, group.getId()),
                "OUTFIT_GROUP_NOT_FOUND");
        error(() -> service.detail(USER, sibling, key), "OUTFIT_NOT_FOUND");
        error(() -> service.delete(USER, sibling, key, "1"), "OUTFIT_NOT_FOUND");
        error(() -> service.snapshotForGeneration(USER, sibling, key, "0"), "OUTFIT_NOT_FOUND");
        error(() -> service.snapshotForGeneration(USER, 0L, key, "0"), "PERSON_NOT_FOUND");
        error(() -> service.list(OTHER, person, null, null, null), "PERSON_NOT_FOUND");
        service.deleteGroup(USER, sibling, peer.getId(), "0");
        var saved = service.detail(USER, person, key);
        assertThat(saved.getGroups()).extracting(g -> g.getId()).containsExactly(group.getId());
        assertThat(saved.getVersion()).isEqualTo("1");
        jdbc.update("UPDATE person SET status='ARCHIVED' WHERE id=?", person);
        error(() -> service.createGroup(USER, person, Map.of("name", "新分组")), "ACTION_NOT_ALLOWED");
        error(() -> service.delete(USER, person, key, "1"), "ACTION_NOT_ALLOWED");
        error(() -> service.snapshotForGeneration(USER, person, key, "0"), "ACTION_NOT_ALLOWED");
        error(() -> service.list(USER, person, null, null, null), "ACTION_NOT_ALLOWED");
    }

    @Test
    void concurrentEditorsCannotOverwriteOneAnother() throws Exception {
        var outfit = create("before");
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var futures = new ArrayList<Future<String>>();
            for (int i = 0; i < 2; i++) {
                int index = i;
                futures.add(
                        pool.submit(
                                () -> {
                                    start.await();
                                    try {
                                        service.patch(
                                                USER,
                                                person,
                                                outfit.getId(),
                                                Map.of("version", "0", "name", "editor" + index));
                                        return "OK";
                                    } catch (ApiException e) {
                                        return e.getCode();
                                    }
                                }));
            }
            start.countDown();
            assertThat(List.of(futures.get(0).get(), futures.get(1).get()))
                    .containsExactlyInAnyOrder("OK", "VERSION_CONFLICT");
        }
        assertThat(service.detail(USER, person, outfit.getId()).getVersion()).isEqualTo("1");
    }
}
