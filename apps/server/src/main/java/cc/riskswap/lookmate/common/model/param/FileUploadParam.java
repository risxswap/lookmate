package cc.riskswap.lookmate.common.model.param;

import cc.riskswap.lookmate.common.exception.ApiException;
import lombok.*;

@Getter
@Setter
public class FileUploadParam {
    private String scope;
    private String personId;
    private String originalName;
    private String mimeType;
    private Long sizeBytes;

    public static FileUploadParam parse(String body) {
        var values =
                StrictRequestBody.parse(
                        body, "scope", "personId", "originalName", "mimeType", "sizeBytes");
        if (!(values.get("scope") instanceof String scope)
                || !(values.get("originalName") instanceof String name)
                || !(values.get("mimeType") instanceof String type)
                || !(values.get("sizeBytes") instanceof Integer size)
                || values.containsKey("personId") && !(values.get("personId") instanceof String))
            throw new ApiException(400, "INVALID_ARGUMENT", "上传参数不正确");
        var param = new FileUploadParam();
        param.setScope(scope);
        param.setPersonId((String) values.get("personId"));
        param.setOriginalName(name);
        param.setMimeType(type);
        param.setSizeBytes(size.longValue());
        return param;
    }
}
