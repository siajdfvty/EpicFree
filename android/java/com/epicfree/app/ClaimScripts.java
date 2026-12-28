package com.epicfree.app;

import android.content.Context;
import org.json.JSONObject;

/** ClaimEngine 用到的页面脚本（资产读取 + 每次 tick 的包装脚本）。 */
final class ClaimScripts {
    private ClaimScripts() {}

    private static String sEngineJs;

    static synchronized String engineJs(Context c) {
        if (sEngineJs == null) sEngineJs = Util.readAsset(c.getApplicationContext(), "epic_engine.js");
        return sEngineJs;
    }

    static String tickScript(JSONObject state) {
        return "(function(){try{if(!window.__epicTick)return {e:'noengine'};return window.__epicTick("
                + state.toString() + ");}catch(e){return {e:'jserror',msg:String(e&&e.message||e)};}})()";
    }
}