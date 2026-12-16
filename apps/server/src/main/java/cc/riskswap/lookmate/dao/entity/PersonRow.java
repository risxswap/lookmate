package cc.riskswap.lookmate.dao.entity;

import java.time.LocalDate;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class PersonRow {
    private Long id;
    private Long userId;
    private String clientRequestId;
    private byte[] createHash;
    private String name;
    private String relationship;
    private String gender;
    private LocalDate birthDate;
    private LocalDateTime photoConsentAt;
    private String status;
    private Long version;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
