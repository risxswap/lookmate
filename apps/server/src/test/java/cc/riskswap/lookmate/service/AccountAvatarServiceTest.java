package cc.riskswap.lookmate.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import cc.riskswap.lookmate.common.exception.ApiException;
import cc.riskswap.lookmate.dao.entity.*;
import cc.riskswap.lookmate.dao.mapper.*;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

class AccountAvatarServiceTest {
    final UserMapper users = mock(UserMapper.class);
    final FileMapper files = mock(FileMapper.class);
    final DressMapper dresses = mock(DressMapper.class);
    final PlatformTransactionManager tm = mock(PlatformTransactionManager.class);
    final FileReferenceService references = mock(FileReferenceService.class);
    final AccountAvatarService service =
            new AccountAvatarService(users, files, dresses, tm, references);

    AccountAvatarServiceTest() {
        when(tm.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
    }

    UserEntity user() {
        var u = new UserEntity();
        u.setId(1L);
        u.setStatus("ACTIVE");
        u.setAvatarFileId(10L);
        when(users.lock(1L)).thenReturn(u);
        return u;
    }

    @Test
    void foreignOrDeletingFileCannotBecomeAvatar() {
        user();
        assertThatThrownBy(() -> service.save(1L, 20L)).isInstanceOf(ApiException.class);
        verify(users, never()).avatar(any(), any());
        var f = new FileAssetRow();
        f.setScope("AVATAR");
        f.setStatus("DELETING");
        when(files.lock(1L, 20L)).thenReturn(f);
        assertThatThrownBy(() -> service.save(1L, 20L)).isInstanceOf(ApiException.class);
        verify(dresses, never()).bindFile(any(), any());
    }

    @ParameterizedTest
    @CsvSource({"ACCOUNT,", "REFERENCE,", "DRESS,7", "PERSON_PHOTO,7", "AVATAR,7"})
    void onlyAccountLevelAvatarFilesCanReplaceAnAvatar(String scope, Long personId) {
        var account = user();
        var file = new FileAssetRow();
        file.setScope(scope);
        file.setPersonId(personId);
        file.setStatus("READY");
        file.setSizeBytes(100L);
        file.setMimeType("image/jpeg");
        when(files.lock(1L, 20L)).thenReturn(file);

        assertThatThrownBy(() -> service.save(1L, 20L))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        e -> assertThat(e.getCode()).isEqualTo("FILE_NOT_READY"));
        assertThat(account.getAvatarFileId()).isEqualTo(10L);
        verify(users, never()).avatar(any(), any());
        verify(files, never()).addReference(any(), any(), any(), any(), any(), anyInt());
        verifyNoInteractions(dresses, references);
    }

    @Test
    void replacingAvatarLocksFilesInOrderAndSchedulesOldReference() {
        user();
        var f = new FileAssetRow();
        f.setScope("AVATAR");
        f.setSizeBytes(100L);
        f.setMimeType("image/jpeg");
        f.setStatus("TEMP");
        f.setDbNow(Instant.parse("2026-10-30T00:00:00Z"));
        f.setExpiresAt(f.getDbNow().plusSeconds(30));
        when(files.lock(1L, 5L)).thenReturn(f);
        assertThat(service.save(1L, 5L).getAvatarFileId()).isEqualTo("5");
        var order = inOrder(users, files, dresses, references);
        order.verify(users).lock(1L);
        order.verify(files).lock(1L, 5L);
        order.verify(files).lock(1L, 10L);
        order.verify(dresses).bindFile(1L, 5L);
        order.verify(users).avatar(1L, 5L);
        order.verify(references).unlink(1L, 10L, "USER", 1L, "AVATAR", 1);
        order.verify(files).addReference(1L, 5L, "USER", 1L, "AVATAR", 1);
    }

    @Test
    void clearingAvatarDoesNotReplacePersonalPhotos() {
        user();
        assertThat(service.save(1L, null).getAvatarFileId()).isNull();
        verify(users).avatar(1L, null);
        verify(references).unlink(1L, 10L, "USER", 1L, "AVATAR", 1);
        verify(dresses, never()).bindFile(any(), any());
    }
}
