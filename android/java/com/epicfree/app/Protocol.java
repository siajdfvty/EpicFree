package com.epicfree.app;

/**
 * Java 侧与 assets/epic_engine.js 之间的事件协议常量。
 * 修改任何事件名 / 状态名 / note 前缀时必须两边同步修改，并同步 README。
 */
public final class Protocol {
    private Protocol() {}

    // ---- 顶层事件 r.e ----
    public static final String E_IDLE = "idle";
    public static final String E_NOENGINE = "noengine";
    public static final String E_JSERROR = "jserror";
    public static final String E_CLICKED_GET = "clickedGet";
    public static final String E_CLICKED_ORDER = "clickedOrder";
    public static final String E_CLICKED_CONSENT = "clickedConsent";
    public static final String E_CLICKED = "clicked";
    public static final String E_RETRY_GET = "retryGet";
    public static final String E_DONE = "done";
    public static final String E_OWNED = "owned";
    public static final String E_SIGNEDOUT = "signedout";
    public static final String E_UNAVAILABLE = "unavailable";
    public static final String E_NEEDBASE = "needbase";
    public static final String E_PAGEERROR = "pageerror";
    public static final String E_NOTFOUND = "notfound";
    public static final String E_PRICED = "priced";
    public static final String E_NOTFREE = "notfree";
    public static final String E_REFUSED = "refused";
    public static final String E_USER = "user";
    public static final String E_CARTERROR = "carterror";

    // ---- 需要人工处理类型 r.k ----
    public static final String K_CAPTCHA = "captcha";
    public static final String K_GATE = "gate";

    // ---- 页面等待状态 note ----
    public static final String N_NOBTN = "nobtn";
    public static final String N_LOADING = "loading";
    public static final String N_GATE_LOADING = "gate-loading";
    public static final String N_GATE_CLICKED = "gate-clicked";
    public static final String N_ORDERED_WAIT = "ordered-wait";
    public static final String N_FREEBTN_GONE = "freebtn-gone";
    public static final String N_POST = "post";
    public static final String N_PAID_LABEL = "paidlabel";
    public static final String N_PAID_LABEL_PREFIX = "paidlabel:";
    public static final String N_BTN_PREFIX = "btn:";

    // ---- 单个条目结果状态 ----
    public static final String S_CLAIMED = "claimed";
    public static final String S_EXISTED = "existed";
    public static final String S_SUBMITTED = "submitted";
    public static final String S_PENDING = "pending";
    public static final String S_SKIPPED = "skipped";
    public static final String S_RUNNING = "running";
    public static final String S_NOTRUN = "notrun";
    public static final String S_FAILED = "failed";

    /** note 是否为 paidlabel 系列。 */
    public static boolean isPaidLabel(String note) {
        return note != null && note.startsWith(N_PAID_LABEL);
    }
}