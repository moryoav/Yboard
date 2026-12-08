import { verifiedOwner } from "./personal-sign-in.mjs";

const ROOT = "/personal-model/v1/";
const MANIFEST = "manifest.json";
const CURRENT = "current";
const BASE_SHA256 = "0c4a546e737759fd7c60f4c34704f12cc3273222ba44a5bc3d6ba9d6053a9f9f";
const MAX_BYTES = 16 * 1024 * 1024;
const HASH = /^[0-9a-f]{64}$/;
const KEY = /^[A-Za-z0-9_-]{43}$/;
const PRIVATE = { "Cache-Control": "private, no-store", "X-Content-Type-Options": "nosniff" };

export function hasBearerKey(request, secret) {
    if (!KEY.test(secret ?? "")) return false;
    const header = request.headers.get("Authorization") ?? "";
    if (!header.startsWith("Bearer ") || header.length !== secret.length + 7) return false;
    let difference = 0;
    for (let i = 0; i < secret.length; i++) difference |= header.charCodeAt(i + 7) ^ secret.charCodeAt(i);
    return difference === 0;
}

function status(code) {
    return new Response(null, { status: code, headers: PRIVATE });
}

async function publish(request, models, sha256) {
    const size = Number(request.headers.get("Content-Length"));
    if (!Number.isSafeInteger(size) || size < 256 || size > MAX_BYTES) return status(413);
    const bytes = await request.arrayBuffer();
    if (bytes.byteLength !== size || new DataView(bytes).getUint32(0, false) !== 0x47475546) return status(400);
    const digest = new Uint8Array(await crypto.subtle.digest("SHA-256", bytes));
    if (Array.from(digest, value => value.toString(16).padStart(2, "0")).join("") !== sha256) return status(422);

    const manifest = {
        schemaVersion: 1,
        baseSha256: BASE_SHA256,
        sha256,
        bytes: size,
        createdAt: new Date().toISOString(),
    };
    // Store the binary and its manifest together, including across KV edge caches.
    await models.put(CURRENT, bytes, { metadata: manifest });
    return Response.json(manifest, { status: 201, headers: PRIVATE });
}

export async function personalModel(request, env, pathname, { emailOnly = false, access } = {}) {
    const publishing = request.method === "PUT";
    const reading = request.method === "GET" || request.method === "HEAD";
    if (emailOnly) {
        if (!reading) return status(405);
        if (!(await verifiedOwner(access, env))) return status(401);
    } else {
        if (!publishing && !reading) return status(405);
        const canPublish = hasBearerKey(request, env?.PERSONAL_PUBLISH_KEY);
        if (publishing ? !canPublish : !canPublish && !hasBearerKey(request, env?.PERSONAL_DOWNLOAD_KEY)) return status(401);
    }

    const name = pathname.slice(ROOT.length);
    const sha256 = name.endsWith(".gguf") ? name.slice(0, -5) : "";
    const validObject = HASH.test(sha256);
    if (!validObject && (publishing || name !== MANIFEST)) return status(404);
    const models = env.PERSONAL_MODELS;
    if (!models) return status(503);
    if (publishing) return publish(request, models, sha256);
    const { value, metadata } = await models.getWithMetadata(CURRENT, { type: "stream", cacheTtl: 30 });
    if (!value || !metadata) return status(404);
    if (name === MANIFEST || request.method === "HEAD" || sha256 !== metadata.sha256) await value.cancel();
    if (name === MANIFEST) {
        return request.method === "HEAD" ? status(200) : Response.json(metadata, { headers: PRIVATE });
    }
    if (sha256 !== metadata.sha256) return status(404);
    return new Response(request.method === "HEAD" ? null : value, {
        headers: { ...PRIVATE, "Content-Type": "application/octet-stream", "Content-Length": String(metadata.bytes) },
    });
}
