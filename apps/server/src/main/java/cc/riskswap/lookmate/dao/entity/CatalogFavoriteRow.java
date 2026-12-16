package cc.riskswap.lookmate.dao.entity;

import java.time.LocalDateTime;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class CatalogFavoriteRow {
    private String catalogKey;
    private String displaySnapshot;
    private LocalDateTime createdAt;
}
