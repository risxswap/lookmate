package cc.riskswap.lookmate.service;

import cc.riskswap.lookmate.common.util.PersonCreationHash;
import cc.riskswap.lookmate.dao.entity.PersonRow;
import cc.riskswap.lookmate.dao.entity.UserEntity;
import cc.riskswap.lookmate.dao.mapper.PersonMapper;
import cc.riskswap.lookmate.dao.mapper.UserMapper;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class RegistrationService {
    private final UserMapper users;
    private final PersonMapper people;

    /** 密码注册和微信注册共用。微信注册时加入消费身份票据的事务。 */
    @Transactional
    public void create(UserEntity user) {
        if (users.insert(user) != 1) throw new IllegalStateException("账号创建失败");
        var person = new PersonRow();
        person.setUserId(user.getId());
        person.setClientRequestId(UUID.randomUUID().toString());
        person.setName("我");
        person.setCreateHash(PersonCreationHash.of(person.getName(), null));
        if (people.insert(person) != 1 || users.setDefaultPerson(user.getId(), person.getId()) != 1)
            throw new IllegalStateException("默认人物创建失败");
        user.setDefaultPersonId(person.getId());
    }
}
