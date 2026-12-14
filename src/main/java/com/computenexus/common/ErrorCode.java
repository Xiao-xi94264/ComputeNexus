package com.computenexus.common;

/**
 * 统一错误码。code 用于接口返回，httpStatus 用于映射 HTTP 状态码。
 * 错误码口径见 .scratch/spec-review.md：400 / 401 / 403 / 404 / 409 / 422 等。
 * 通用码沿用 HTTP 状态数字；各功能规格第 4 节点名的业务错误码使用符号名，
 * 便于客户端在同状态码下精确区分失败原因（如 INVALID_INPUT 与 OFFER_NOT_FOUND）。
 */
public enum ErrorCode {

    SUCCESS("0", 200),
    BAD_REQUEST("400", 400),
    UNAUTHORIZED("401", 401),
    FORBIDDEN("403", 403),
    NOT_FOUND("404", 404),
    CONFLICT("409", 409),
    UNPROCESSABLE_ENTITY("422", 422),
    INTERNAL_ERROR("500", 500),

    /** 算力租赁方案：入参不合法（分页越界、编号非数字等）。 */
    INVALID_INPUT("INVALID_INPUT", 400),
    /** 算力租赁方案：指定编号的方案不存在。 */
    OFFER_NOT_FOUND("OFFER_NOT_FOUND", 404),
    /** 算力租赁方案：登记的第三方平台来源链接与既有记录重复（规格第 4 节）。 */
    PLATFORM_EXISTS("PLATFORM_EXISTS", 409),
    /** 第三方平台：指定编号的平台不存在（规格第 4 节）。 */
    PLATFORM_NOT_FOUND("PLATFORM_NOT_FOUND", 404),
    /**
     * 算力租赁方案：来源链接不合规，或缺失（规格第 4 节）。
     *
     * <p>来源链接指用于核对数据的原始公开页面地址，因此只接受带主机的 http/https 绝对地址；
     * 判定口径统一由 {@link SourceLinkValidator} 提供，不在各入口分别定义。
     * 同一功能规格第 4 节在平台、GPU 型号、方案、报价与入口维护各入口使用同一符号码，
     * 本常量按其口径声明，不跨功能复用。
     */
    INVALID_SOURCE("INVALID_SOURCE", 422),
    /**
     * 算力租赁方案：登记的参考报价不成立（规格第 4 节）。
     *
     * <p>口径分两段：缺少真实核验时间、币种、计费方式与计费单价，依据规格第 3 节对参考报价字段的
     * 「判断这份报价能否成立的最低要求」；金额为负或超出计费明细列宽，依据 V6 迁移的
     * {@code DECIMAL} 列宽，属实现阶段自定口径（规格第 5 节把该口径标为「自定，待复核」）。
     * 两种情形都按规格第 2.4 节拒绝写入，已有报价及其核验时间保持原值。
     * 来源链接不合规仍用 {@link #INVALID_SOURCE}，两者不互相替代。
     */
    INVALID_QUOTE("INVALID_QUOTE", 422),
    /** 管理员接口：未登录或会话无效（规格第 4 节）。 */
    ADMIN_AUTH_REQUIRED("AUTH_REQUIRED", 401),
    /**
     * 管理员接口：已登录但没有管理员权限（规格第 4 节）。
     *
     * <p>code 为 {@code FORBIDDEN}，与通用码 {@link #FORBIDDEN}（code 为 {@code 403}）同状态码、
     * 不同 code：管理员接口按规格第 4 节返回符号码，{@code /auth/me} 与 {@code /owner-check}
     * 等地基入口继续返回数字码，两者并存以免改变既有行为。
     */
    ADMIN_FORBIDDEN("FORBIDDEN", 403),

    /**
     * 官方租赁入口：请求的入口状态不在规格 2.3 允许的流转内（规格第 4 节列出本码）。
     *
     * <p>允许的流转共四条：尚未确认可用、已确认失效 → 已确认可用；尚未确认可用、已确认可用 →
     * 已确认失效。其余一律按 2.4 节「未列为允许的状态流转一律拒绝，并保留原状态」处理；同状态
     * 重复提交没有新状态可写入，同样按未列出的流转拒绝。已确认可用的入口更换地址时由
     * {@code OfferConfiguration#entryStatusAfterEntryUrlChange(String)} 直接回落到尚未确认可用，
     * 不经过本码。
     */
    INVALID_TRANSITION("INVALID_TRANSITION", 409),

    /**
     * 官方租赁入口：请求打开尚未确认可用或已确认失效的入口（规格第 4 节列出本码）。
     *
     * <p>只有已确认可用的入口能发出 302 跳转；入口状态与报价状态分别判断，
     * 报价成为历史报价不影响本判定。拒绝时保留入口状态与报价记录原值。
     */
    ENTRY_UNAVAILABLE("ENTRY_UNAVAILABLE", 409),

    /**
     * 算力租赁方案：与既有记录的唯一约束冲突（规格第 4 节）。
     *
     * <p>判重口径按各入口所属规格第 3 节：GPU 型号按来源链接；
     * 专业评测按「来源链接 + GPU 型号 + 测试任务 + 测试条件」的组合。
     */
    DUPLICATE_RECORD("DUPLICATE_RECORD", 409),
    /**
     * 算力租赁方案：本次登记的核验时间与内容冲突（规格第 4 节）。
     *
     * <p>两种情形共用此码：同一核验时间但内容不同，以及用较早的核验时间覆盖该方案的最新报价。
     * 原样重复登记不是冲突，按规格第 4 节返回 200 与已有记录。
     */
    QUOTE_CONFLICT("QUOTE_CONFLICT", 409),
    /** GPU 型号：指定编号的型号不存在（规格第 4 节）。 */
    GPU_MODEL_NOT_FOUND("GPU_MODEL_NOT_FOUND", 404),
    /** 专业评测：指定编号的评测不存在（规格第 4 节）。 */
    BENCHMARK_NOT_FOUND("BENCHMARK_NOT_FOUND", 404),

    /**
     * CSV 导入：CSV 本身无法按既定格式解析（规格第 4 节列出本码）。
     *
     * <p>覆盖格式问题：请求体缺失或为空、首行表头缺失或列名不符、数据行列数与表头不一致、
     * 字段引号不闭合。列内容（编号、金额、核验时间、来源链接等）的问题不属于格式错误，
     * 由对应行的拒绝回执给出原因，不使用本码。
     */
    INVALID_CSV("INVALID_CSV", 400),

    /**
     * CSV 导入：数据行超过单批 100 条上限（规格第 4、5 节）。
     *
     * <p>行数核对发生在任何一行写入之前，因此超出上限的批次整批拒绝且零写入；
     * 恰好 100 条不触发本码。
     */
    BATCH_TOO_LARGE("BATCH_TOO_LARGE", 400),

    /** AI 推荐：选型需求不存在或不属于当前账号（规格第 4 节，按不可见处理）。 */
    DEMAND_NOT_FOUND("DEMAND_NOT_FOUND", 404),

    /**
     * AI 推荐：未登录或会话无效（规格第 4 节）。
     *
     * <p>与管理员接口共用 wire 码 {@code AUTH_REQUIRED}，但各自独立声明：
     * 一个功能的错误码调整不应改变另一个功能的接口契约。
     */
    DEMAND_AUTH_REQUIRED("AUTH_REQUIRED", 401),

    /**
     * AI 推荐：当前状态不接受本次回答（规格第 4 节对回答接口声明 409 INVALID_TRANSITION）。
     *
     * <p>只有待补充状态的选型需求接受回答；已回答的追问也不再接受第二次回答，
     * 因此一个追问编号至多保存一次有效回答。失败不改变状态、条件、追问与已有结果。
     */
    DEMAND_INVALID_TRANSITION("INVALID_TRANSITION", 409),

    /**
     * AI 推荐：回答内容或追问编号不成立（规格第 4 节对回答接口声明 422 INVALID_ANSWER）。
     *
     * <p>口径：追问编号缺失或非正整数、追问不属于该选型需求、回答内容与追问类型不匹配
     * （租用时长要求数值，预算要求金额与币种的对象）、数值或币种不合保存要求。
     * 失败不保存回答，也不改变条件与结果。
     */
    DEMAND_INVALID_ANSWER("INVALID_ANSWER", 422),

    /** 已确认的选型需求条件变更缺失或值不合法。 */
    DEMAND_INVALID_CONDITION("INVALID_CONDITION", 422),

    /** 团队不存在；预算接口对超出查看范围的团队也返回此码。 */
    TEAM_NOT_FOUND("TEAM_NOT_FOUND", 404),
    /** 团队预算：团队在查看范围内，但尚未配置团队预算。 */
    BUDGET_NOT_FOUND("BUDGET_NOT_FOUND", 404),
    /** 团队预算：未登录或会话无效（规格第 4 节）。 */
    BUDGET_AUTH_REQUIRED("AUTH_REQUIRED", 401),
    /** 团队预算：已登录，但不具备修改额度或读取完整流水的权限（规格第 4 节）。 */
    BUDGET_FORBIDDEN("FORBIDDEN", 403),
    /** 团队预算：金额为空、为负数或小数位超过两位（规格第 4 节）。 */
    INVALID_AMOUNT("INVALID_AMOUNT", 422),
    /** 团队预算：新额度低于已确认支出与已占用预算之和（规格第 4 节）。 */
    BUDGET_LIMIT_TOO_LOW("BUDGET_LIMIT_TOO_LOW", 409),
    /** 团队预算：已固定币种被改写（规格第 4 节）。 */
    CURRENCY_MISMATCH("CURRENCY_MISMATCH", 409),
    /** 项目预算：项目不存在，或该项目不属于路径上的团队（规格第 4 节；不区分两者，避免探测他人项目）。 */
    PROJECT_NOT_FOUND("PROJECT_NOT_FOUND", 404),

    /** 团队成员：按唯一用户名定位添加对象时，该用户名没有对应的已注册账号。 */
    USER_NOT_FOUND("USER_NOT_FOUND", 404),

    /**
     * 团队成员：移除时指定的成员关系不存在，或不属于路径上的团队（规格第 4 节）。
     *
     * <p>两种情形返回同一结果，调用方无法据响应区分「关系不存在」与「关系属于其他团队」，
     * 避免用编号探测其他团队的成员。
     */
    MEMBERSHIP_NOT_FOUND("MEMBERSHIP_NOT_FOUND", 404),

    /**
     * 团队成员：成员关系当前状态不允许移除（规格第 4 节）。
     *
     * <p>覆盖三类情形：关系已是失效状态（已退出、已移除、账号已禁用，重复移除也归入此类）、
     * 目标关系属于团队负责人本人（负责人不是普通成员，规格第 1 节限定管理范围为普通成员），
     * 以及读取与写入之间被并发改变。失败不改变关系、申请、预算与审批记录。
     */
    MEMBERSHIP_INVALID_TRANSITION("INVALID_TRANSITION", 409),

    /**
     * 算力申请：未登录或会话无效（规格第 4 节）。
     *
     * <p>与其他功能各自独立的同码常量一致：一个功能的错误码调整不应改变另一个功能的接口契约。
     */
    APPLICATION_AUTH_REQUIRED("AUTH_REQUIRED", 401),

    /**
     * 算力申请：已登录但没有该团队的操作权限（规格第 4 节）。
     *
     * <p>code 为 {@code FORBIDDEN}，与通用码 {@link #FORBIDDEN}（code 为 {@code 403}）同状态码、
     * 不同 code：算力申请按规格第 4 节返回符号码，地基入口继续返回数字码。
     */
    APPLICATION_FORBIDDEN("FORBIDDEN", 403),

    /** 算力申请：申请不存在或超出查看范围，两者返回同一结果（规格第 4 节，按不可见处理）。 */
    APPLICATION_NOT_FOUND("APPLICATION_NOT_FOUND", 404),

    /** 团队租借记录读取要求有效登录会话。 */
    RENTAL_HISTORY_AUTH_REQUIRED("AUTH_REQUIRED", 401),

    /** 团队租借记录不存在或超出查看范围。 */
    RENTAL_RECORD_NOT_FOUND("RENTAL_RECORD_NOT_FOUND", 404),

    /**
     * 算力申请：提交或重提所引用的报价待核验或已过期，不能作为提交依据（规格第 2.1 节）。
     *
     * <p>初次提交使用可核验的有效报价；申请与快照都不写入，调用方需更新报价后重新提交。
     */
    QUOTE_UPDATE_REQUIRED("QUOTE_UPDATE_REQUIRED", 409),

    /**
     * 算力申请：提交入参不合法（规格第 4 节对提交接口声明 422 INVALID_INPUT）。
     *
     * <p>口径：编号缺失或非正整数、申请金额缺失、非数字、为负或超过两位小数、
     * 租用时长缺失或非正数。code 与通用码 {@link #INVALID_INPUT}（400）相同但状态码不同，
     * 按算力申请规格第 4 节单独声明，不改变其他入口的既有行为。
     */
    APPLICATION_INVALID_INPUT("INVALID_INPUT", 422),

    /**
     * 算力申请：状态流转不被允许（规格第 4 节对 decisions 接口声明 409 INVALID_TRANSITION）。
     *
     * <p>批准、退回、拒绝共用同一状态校验：只有待审批的申请能被流转；已拒绝、已取消、
     * 已结算为终态，对终态的任何审批动作（含重复拒绝）都返回本码，失败不改变状态或预算。
     */
    APPLICATION_INVALID_TRANSITION("INVALID_TRANSITION", 409),

    /**
     * 算力申请：批准时团队可用预算或项目剩余额度不足（规格第 4 节 decisions 接口）。
     *
     * <p>按审批时的最新余额校验，团队可用预算先于项目剩余额度；任一不足返回本码，
     * 申请仍为待审批，两级占用与预算流水保持原值（ADR 0016–0017）。团队或项目尚未
     * 配置预算时可用额为 0，同样返回本码。
     */
    INSUFFICIENT_BUDGET("INSUFFICIENT_BUDGET", 409),

    /**
     * 申请变更：同一算力申请已有待审批的变更（规格第 4 节 changes 接口列出本码）。
     *
     * <p>一次申请至多一项待审批变更（规格第 5 节），避免共用批准额度的两项变更各自获批。
     * 判定先查后写，并由 {@code application_change.pending_application_id} 的唯一约束兜底
     * 并发提交：先写入的一项成功，第二项（含同时到达）返回本码且不落库。
     */
    CHANGE_PENDING("CHANGE_PENDING", 409),

    /** 申请变更：指定编号的变更不存在，或不属于路径上的算力申请（规格第 4 节）。 */
    CHANGE_NOT_FOUND("CHANGE_NOT_FOUND", 404),

    /**
     * 算力申请：已批准申请的取消请求遇到已发生租借的业务记录（规格第 2.1、4 节）。
     *
     * <p>判定以库内业务记录为准：该申请已有费用登记，或申请状态已过已批准（待费用确认、
     * 已结算）。即使请求声明未租借也不能覆盖已有记录；失败不改变申请状态、两级占用、
     * 预算流水与审批记录。
     */
    RENTAL_ALREADY_OCCURRED("RENTAL_ALREADY_OCCURRED", 409),

    /**
     * 费用登记：未登录或会话无效（规格第 4 节）。
     *
     * <p>与其他功能各自独立的同码常量一致：一个功能的错误码调整不应改变另一个功能的接口契约。
     */
    EXPENSE_AUTH_REQUIRED("AUTH_REQUIRED", 401),

    /**
     * 费用登记：已登录，但没有本次操作所需的身份（规格第 1、4 节「无操作权限返回 403」）。
     *
     * <p>确认、退回与更正费用需要所属团队负责人；提交登记还需要是该申请的登记人——
     * 申请人本人（仍是有效成员），或接手该申请的所属团队负责人。可见但不是登记人的
     * 团队负责人，与可见但没有确认权的普通成员一样得到本码，而不是按不可见处理。
     *
     * <p>code 为 {@code FORBIDDEN}，与通用码 {@link #FORBIDDEN}（code 为 {@code 403}）同状态码、
     * 不同 code：费用登记按规格第 4 节返回符号码，地基入口继续返回数字码。
     */
    EXPENSE_FORBIDDEN("FORBIDDEN", 403),

    /**
     * 费用登记：该算力申请没有费用登记，或费用登记超出查看范围，两者返回同一结果
     * （规格第 4 节，按不可见处理）。
     */
    EXPENSE_NOT_FOUND("EXPENSE_NOT_FOUND", 404),

    /**
     * 费用登记：该算力申请已有费用登记（规格第 4 节对提交接口声明 409 EXPENSE_EXISTS）。
     *
     * <p>一笔申请至多一份登记：重复提交先于状态校验返回本码，读取与判定都按费用登记表的
     * 「算力申请唯一」约束，写入时同一条唯一约束兜底并发重复。
     */
    EXPENSE_EXISTS("EXPENSE_EXISTS", 409),

    /**
     * 费用登记：算力申请当前状态不允许登记费用（规格第 4 节对提交接口声明 409 INVALID_TRANSITION）。
     *
     * <p>只有已批准的申请能进入待费用确认；待审批、待修改、已拒绝、已取消与已结算
     * 都不接受新的登记。失败不改变申请状态、两级占用与预算流水。
     */
    EXPENSE_INVALID_TRANSITION("INVALID_TRANSITION", 409),

    EXPENSE_CORRECTION_INVALID_INPUT("INVALID_INPUT", 422),

    OPERATION_CONFLICT("OPERATION_CONFLICT", 409),

    /**
     * 费用登记：退回原因缺失、空白或过长（规格第 4 节对退回接口声明 422 INVALID_INPUT）。
     *
     * <p>code 与通用码 {@link #INVALID_INPUT}（400）相同但状态码不同：退回接口按规格第 4 节
     * 声明 422，与提交、重提入口的结构性输入问题（400）分开，不改变其他入口的既有行为。
     */
    EXPENSE_INVALID_INPUT("INVALID_INPUT", 422),

    /**
     * 费用登记：确认时的凭证不满足最低要求（规格第 4 节对确认接口声明 422 INVALID_EVIDENCE）。
     *
     * <p>依据规格第 5 节与规格复核清单「确认时至少有一份有效凭证」：一份登记下至少要有
     * 一条凭证记录，且凭证链接去空白后非空。有效不额外要求链接形态——登记入口只校验链接
     * 非空与列宽，确认环节再引入第二套校验会让已接受的登记无法确认。
     * 失败不改变登记与申请状态、两级预算与流水。
     */
    INVALID_EVIDENCE("INVALID_EVIDENCE", 422),

    /**
     * 费用登记：登记的实际费用超出当前批准额度，需要先完成追加预算审批
     * （规格第 2、4 节对确认接口声明 409 SUPPLEMENT_REQUIRED）。
     *
     * <p>批准额度指申请当前已批准的额度（本票阶段为唯一一次批准的金额）。超出时登记保持
     * 待费用确认、申请保持待费用确认，占用不撤销、不写流水；追加预算审批由算力申请规格的
     * 申请变更入口处理，通过后再次确认按新增额度结算。
     */
    SUPPLEMENT_REQUIRED("SUPPLEMENT_REQUIRED", 409);

    private final String code;
    private final int httpStatus;

    ErrorCode(String code, int httpStatus) {
        this.code = code;
        this.httpStatus = httpStatus;
    }

    public String getCode() {
        return code;
    }

    public int getHttpStatus() {
        return httpStatus;
    }
}
