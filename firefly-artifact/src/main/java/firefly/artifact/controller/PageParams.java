package firefly.artifact.controller;

/** 分页参数的取值范围。页码从 1 开始。 */
final class PageParams {

    static final String DEFAULT_PAGE = "1";
    static final String DEFAULT_SIZE = "20";
    static final long MAX_SIZE = 100;

    private PageParams() {
    }
}
