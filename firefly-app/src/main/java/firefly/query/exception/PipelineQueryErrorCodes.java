package firefly.query.exception;

/** 流水线和执行的查询接口返回的错误码。参数格式和取值范围不对时是 Spring 默认的 400，没有错误码。 */
public final class PipelineQueryErrorCodes {

    /** 流水线不存在（404）。 */
    public static final String PIPELINE_NOT_FOUND = "PIPELINE_NOT_FOUND";

    /** 执行不存在（404）。 */
    public static final String PIPELINE_BUILD_NOT_FOUND = "PIPELINE_BUILD_NOT_FOUND";

    /** 查询条件不成立（400）：按制品筛选执行时，repositoryId 和 artifactName 只给了一个。 */
    public static final String PIPELINE_QUERY_INVALID = "PIPELINE_QUERY_INVALID";

    private PipelineQueryErrorCodes() {
    }
}
