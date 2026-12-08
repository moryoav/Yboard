import { draftSync, DRAFT_SYNC_ROOT } from "./draft-sync.mjs";
import { personalModel } from "./personal-model.mjs";
import { androidAssociation, returnToAndroid } from "./personal-sign-in.mjs";

const RELEASES_URL = "https://github.com/moryoav/Yboard/releases";

async function latestApkUrl() {
    const response = await fetch(`${RELEASES_URL}/latest/download/update.json`, {
        signal: AbortSignal.timeout(10_000),
    });
    if (!response.ok) return null;

    const manifest = await response.json();
    const tag = manifest?.tag;
    if (
        manifest?.schemaVersion !== 1 ||
        manifest.applicationId !== "com.yboard.keyboard" ||
        typeof tag !== "string" ||
        !/^v\d+\.\d+\.\d+$/.test(tag) ||
        manifest.apkName !== `Yboard-${tag}.apk`
    ) {
        return null;
    }
    return `${RELEASES_URL}/download/${tag}/${manifest.apkName}`;
}

export default {
    async fetch(request, env, context) {
        const url = new URL(request.url);
        const { hostname, pathname } = url;
        if (hostname === "yboard-model.yoavmor.com") {
            if (pathname.startsWith(DRAFT_SYNC_ROOT)) return draftSync(request, url, env, context?.access, true);
            return pathname.startsWith("/personal-model/v1/")
                ? personalModel(request, env, pathname, { emailOnly: true, access: context?.access })
                : new Response(null, { status: 404 });
        }
        if (hostname !== "yboard.yoavmor.com") return new Response(null, { status: 404 });
        if (pathname.startsWith(DRAFT_SYNC_ROOT)) return draftSync(request, url, env);
        if (pathname.startsWith("/personal-model/v1/")) {
            return personalModel(request, env, pathname);
        }
        if (pathname === "/.well-known/assetlinks.json" && request.method === "GET") return androidAssociation();
        if (pathname === "/personal-gemma/authorized" && request.method === "GET") return returnToAndroid(url);
        if (pathname !== "/" && pathname !== "/Yboard.apk") {
            return new Response(null, { status: 404 });
        }
        if (request.method !== "GET" && request.method !== "HEAD") {
            return new Response(null, { status: 405, headers: { Allow: "GET, HEAD" } });
        }

        const location = await latestApkUrl().catch(() => null);
        const headers = new Headers({ "Cache-Control": "no-store" });
        if (location) {
            headers.set("Location", location);
            return new Response(null, { status: 302, headers });
        }

        const message = request.method === "HEAD" ? null : "Yboard download temporarily unavailable. Try again shortly.";
        return new Response(message, { status: 502, headers });
    },
};
