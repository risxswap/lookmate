package cc.riskswap.lookmate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

import cc.riskswap.lookmate.common.model.dto.AccountDto;
import cc.riskswap.lookmate.common.model.param.CredentialsParam;
import cc.riskswap.lookmate.dao.mapper.UserMapper;
import cc.riskswap.lookmate.integration.wechat.WechatClient;
import cc.riskswap.lookmate.service.AuthService;
import cc.riskswap.lookmate.service.WechatAuthService;
import cc.riskswap.lookmate.service.WorkspaceService;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@EnabledIfEnvironmentVariable(named = "LOOKMATE_INTEGRATION", matches = "true")
@SpringBootTest
class RegistrationIntegrationTest {
    @Autowired AuthService auth;
    @Autowired WechatAuthService wx;
    @Autowired WorkspaceService workspace;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @MockitoBean WechatClient wechat;
    @MockitoSpyBean UserMapper users;

    private final CredentialsParam credentials = new CredentialsParam();

    @BeforeEach
    void prepare() {
        credentials.setUsername("a3_" + UUID.randomUUID().toString().substring(0, 8));
        credentials.setPassword("register test");
        when(wechat.appId()).thenReturn("a3-test");
        when(wechat.exchange("login-code")).thenReturn(UUID.randomUUID().toString());
    }

    @Test
    @Transactional
    void passwordLoginAndBindingKeepRenamedPersonAndAccountIdentity() {
        var account = auth.register(credentials);
        jdbc.update("UPDATE `user` SET display_name='账号昵称' WHERE id=?", account.getId());
        jdbc.update("UPDATE person SET name='新名字' WHERE id=?", account.getDefaultPersonId());
        var loggedIn = auth.login(credentials, "127.0.0.1").getAccount();
        assertThat(loggedIn.getUsername()).isEqualTo(credentials.getUsername());
        assertThat(loggedIn.getDisplayName()).isEqualTo("账号昵称");
        assertThat(loggedIn.getDefaultPersonId()).isEqualTo(account.getDefaultPersonId());
        var bound = (AccountDto) wx.bind(ticket(), credentials, "127.0.0.1").get("account");
        assertThat(bound.getId()).isEqualTo(account.getId());
        assertThat(bound.getDisplayName()).isEqualTo("账号昵称");
        assertThat(bound.getDefaultPersonId()).isEqualTo(account.getDefaultPersonId());
        assertSinglePerson(bound, "新名字");
    }

    @Test
    @Transactional
    void wechatRegistrationAndRepeatLoginReturnSameDefault() {
        var account = (AccountDto) wx.register(ticket()).get("account");
        var again = (AccountDto) wx.login("login-code").get("account");
        assertThat(again.getId()).isEqualTo(account.getId());
        assertThat(again.getDefaultPersonId()).isEqualTo(account.getDefaultPersonId());
        assertSinglePerson(again, "我");
    }

    @Test
    void passwordRegistrationRollsBackAccountAndPersonOnFailure() {
        doReturn(0).when(users).setDefaultPerson(anyLong(), anyLong());
        assertThatThrownBy(() -> auth.register(credentials))
                .isInstanceOf(IllegalStateException.class);
        assertRegistrationRolledBack();
    }

    @Test
    void wechatRegistrationRollsBackAccountAndPersonWithoutConsumingTicket() {
        var key = ticket();
        try {
            doReturn(0).when(users).setDefaultPerson(anyLong(), anyLong());
            assertThatThrownBy(() -> wx.register(key)).isInstanceOf(IllegalStateException.class);
            assertRegistrationRolledBack();
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT status FROM auth_ticket WHERE ticket_key=?",
                                    String.class,
                                    key))
                    .isEqualTo("PENDING");
        } finally {
            jdbc.update("DELETE FROM auth_ticket WHERE ticket_key=?", key);
        }
    }

    private String ticket() {
        return (String) wx.login("login-code").get("ticket");
    }

    private void assertSinglePerson(AccountDto account, String name) {
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM person WHERE user_id=?",
                                Integer.class,
                                account.getId()))
                .isOne();
        var home = workspace.workspace(Long.valueOf(account.getId()), null);
        assertThat(home.getDefaultPersonId()).isNotNull().isEqualTo(account.getDefaultPersonId());
        var current = json.valueToTree(home).get("currentPerson");
        assertThat(current.get("id").stringValue()).isEqualTo(account.getDefaultPersonId());
        assertThat(current.get("name").stringValue()).isEqualTo(name);
        assertThat(current.get("version").stringValue()).isEqualTo("0");
        assertThat(current.get("isDefault").booleanValue()).isTrue();
        assertThat(current.get("status").stringValue()).isEqualTo("ACTIVE");
        assertThat(current.get("photoConsentAt").isNull()).isTrue();
        assertThat(current.propertyNames())
                .doesNotContain("userId", "createHash", "clientRequestId");
    }

    private void assertRegistrationRolledBack() {
        var user = ArgumentCaptor.forClass(Long.class);
        verify(users).setDefaultPerson(user.capture(), anyLong());
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM `user` WHERE id=?",
                                Integer.class,
                                user.getValue()))
                .isZero();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM person WHERE user_id=?",
                                Integer.class,
                                user.getValue()))
                .isZero();
    }
}
