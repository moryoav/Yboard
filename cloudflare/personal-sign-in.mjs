const APP = "com.yboard.keyboard";
const CERTIFICATE = "23:FE:35:18:C9:A5:6B:2F:29:0A:2C:93:2F:4D:D8:A4:BD:EE:A9:83:5F:0D:1E:79:3A:51:35:05:25:D5:B9:B4";
const BASE64URL = /^[A-Za-z0-9_-]+$/;

export async function verifiedOwner(access, env) {
    const audience = env.PERSONAL_ACCESS_AUDIENCE;
    const owner = env.PERSONAL_ACCESS_EMAIL?.toLowerCase();
    if (!audience || !owner || access?.aud !== audience) return false;
    try {
        const identity = await access.getIdentity();
        return identity?.email?.toLowerCase() === owner;
    } catch {
        return false;
    }
}

export function androidAssociation() {
    return Response.json([{
        relation: ["delegate_permission/common.handle_all_urls"],
        target: { namespace: "android_app", package_name: APP, sha256_cert_fingerprints: [CERTIFICATE] },
    }], { headers: { "Cache-Control": "public, max-age=300" } });
}

export function returnToAndroid(url) {
    const code = url.searchParams.get("code") ?? "";
    const error = url.searchParams.get("error") ?? "";
    const state = url.searchParams.get("state") ?? "";
    let content = "<h1>Sign in to Personal Gemma</h1><p>Open Yboard to start signing in.</p>";
    if (BASE64URL.test(state) && state.length === 43 &&
        ((code && code.length <= 2048 && /^[A-Za-z0-9_:.~/-]+$/.test(code)) || /^[a-z_]{1,40}$/.test(error))) {
        const params = new URLSearchParams(code ? { code, state } : { error, state });
        const link = `intent://${url.host}${url.pathname}?${params}#Intent;scheme=https;package=${APP};end`;
        content = `<h1>Finish signing in</h1><a href="${link.replaceAll("&", "&amp;")}">Open Yboard</a>`;
    }
    return new Response(`<!doctype html><html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1"><title>Personal Gemma</title>
<style>
:root { color-scheme: light dark; font: 100% system-ui; }
body { display: grid; justify-content: center; margin: 0; padding: 12vh 1.5rem 2rem; }
main { max-width: 28rem; }
h1 { font-size: 1.75rem; line-height: 1.2; margin: 0 0 1.5rem; }
a { display: inline-block; border-radius: 1.5rem; padding: .75rem 1.25rem; background: #4935c7; color: white; font-weight: 600; text-decoration: none; }
a:hover, a:focus-visible { background: #3823a7; }
</style></head><body><main>${content}</main></body></html>`, {
        headers: {
            "Content-Type": "text/html; charset=utf-8", "Cache-Control": "private, no-store",
            "Referrer-Policy": "no-referrer", "X-Content-Type-Options": "nosniff",
            "Content-Security-Policy": "default-src 'none'; style-src 'unsafe-inline'; frame-ancestors 'none'; base-uri 'none'",
        },
    });
}
