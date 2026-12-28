package com.epicfree.app;

import org.json.JSONObject;

/** ClaimEngine 的纯文本 / 展示逻辑（不依赖 WebView，便于单独阅读与测试）。 */
final class ClaimTexts {
    private ClaimTexts() {}

    static String kindTag(Game g) {
        if ("mobile".equals(g.kind)) return "（安卓手游）";
        if ("extra".equals(g.kind)) return "（其他限免）";
        if ("deal".equals(g.kind)) return "（发行商限免）";
        return "";
    }

    static String describeIdleOrFallback(JSONObject r, String note) {
        String d = describeIdle(r, note);
        return d != null ? d : "等待页面响应";
    }

    static String describeIdle(JSONObject r, String note) {
        if (Protocol.N_NOBTN.equals(note)) return "等待购买按钮出现…";
        if (Protocol.N_LOADING.equals(note)) return "页面还在加载…";
        if (Protocol.N_GATE_LOADING.equals(note)) return "等待 Epic 的页面确认框…";
        if (Protocol.N_GATE_CLICKED.equals(note)) return "已点「继续」，等待页面刷新…";
        if (Protocol.N_ORDERED_WAIT.equals(note)) return "订单提交中，等待 Epic 确认…";
        if (Protocol.N_FREEBTN_GONE.equals(note)) return "结算按钮暂时不可用，等待…";
        if (Protocol.N_POST.equals(note)) {
            return "等待结算弹窗…（对话框 " + r.optInt("dialogs", 0) + " / iframe " + r.optInt("frames", 0) + "）";
        }
        if (note.startsWith(Protocol.N_PAID_LABEL_PREFIX)) {
            return "结算按钮显示为「" + note.substring(Protocol.N_PAID_LABEL_PREFIX.length()) + "」，等待免费价…";
        }
        if (note.startsWith(Protocol.N_BTN_PREFIX)) {
            return "购买按钮文案：" + note.substring(Protocol.N_BTN_PREFIX.length()) + "（等待变成可领取状态）";
        }
        return null;
    }

    static String whatText(String what) {
        if ("gateContinue".equals(what)) return "继续（年龄 / 内容确认）";
        if ("deviceNotSupported".equals(what)) return "设备不受支持提示 → 继续";
        if ("yesBuyNow".equals(what)) return "确认仍要购买（包含已有内容）";
        if ("eula".equals(what)) return "同意最终用户许可协议";
        return what;
    }

    static String summary(int nClaimed, int nExisted, int nSkipped, int nPending, int nFailed, String reason) {
        StringBuilder sb = new StringBuilder();
        if (nClaimed > 0) sb.append("成功领取 ").append(nClaimed).append(" 个");
        if (nExisted > 0) { if (sb.length() > 0) sb.append("，"); sb.append("已在库中 ").append(nExisted).append(" 个"); }
        if (nSkipped > 0) { if (sb.length() > 0) sb.append("，"); sb.append("跳过 ").append(nSkipped).append(" 个"); }
        if (nPending > 0) { if (sb.length() > 0) sb.append("，"); sb.append("提交待确认 ").append(nPending).append(" 个"); }
        if (nFailed > 0) { if (sb.length() > 0) sb.append("，"); sb.append("未完成 ").append(nFailed).append(" 个"); }
        if (sb.length() == 0) sb.append("没有处理任何游戏");
        if (reason != null && reason.length() > 0) sb.append("（").append(reason).append("）");
        return sb.toString();
    }
}