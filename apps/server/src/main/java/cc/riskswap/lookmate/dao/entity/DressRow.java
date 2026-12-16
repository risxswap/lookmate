package cc.riskswap.lookmate.dao.entity;

import java.time.LocalDateTime;
import java.util.*;
import lombok.*;

@Getter
@Setter
@NoArgsConstructor
public class DressRow {
    private Long id;
    private Long userId;
    private Long personId;
    private Long version;
    private Long categoryId;
    private Long imageRevision;
    private String name;
    private String color;
    private String notes;
    private Integer seasonMask;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
