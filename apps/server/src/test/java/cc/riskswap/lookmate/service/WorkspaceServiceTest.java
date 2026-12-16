package cc.riskswap.lookmate.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import cc.riskswap.lookmate.common.exception.ApiException;
import cc.riskswap.lookmate.dao.mapper.PersonMapper;
import cc.riskswap.lookmate.dao.mapper.WorkspaceMapper;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class WorkspaceServiceTest {
    @ParameterizedTest
    @org.junit.jupiter.params.provider.EmptySource
    @ValueSource(
            strings = {
                "0",
                "-1",
                "+1",
                "01",
                "1.0",
                "1e2",
                " 1",
                "9223372036854775808",
                "１２",
                "1 OR 1=1"
            })
    void rejectsInvalidIdsBeforeQuery(String id) {
        var people = mock(PersonMapper.class);
        var groups = mock(WorkspaceMapper.class);
        var workspace = new WorkspaceService(people, groups);
        assertInvalid(() -> workspace.workspace(1L, id));
        verifyNoInteractions(people, groups);
    }

    private void assertInvalid(Runnable action) {
        assertThatThrownBy(action::run)
                .isInstanceOfSatisfying(
                        ApiException.class,
                        error -> {
                            assertThat(error.getStatus()).isEqualTo(400);
                            assertThat(error.getCode()).isEqualTo("INVALID_REQUEST");
                        });
    }
}
