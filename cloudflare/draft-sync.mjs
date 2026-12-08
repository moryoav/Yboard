import { hasBearerKey } from "./personal-model.mjs";
import { verifiedOwner } from "./personal-sign-in.mjs";

export const DRAFT_SYNC_ROOT = "/draft-sync/v1/";
const PENDING = "batch/";
const RECEIPT = "receipt/";
const BATCH_ID = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;
const HASH = /^[0-9a-f]{64}$/;
const DAY = 86_400;
const MAX_BYTES = 128 * 1024;
const MIN_BYTES = 4 + 384 + 12 + 16;
const PRIVATE = { "Cache-Control": "private, no-store", "X-Content-Type-Options": "nosniff" };

function status(code) {
    return new Response(null, { status: code, headers: PRIVATE });
}

async function readEnvelope(request, size) {
    const reader = request.body?.getReader();
    if (!reader) return null;
    const result = new Uint8Array(size);
    let offset = 0;
    try {
        for (;;) {
            const { done, value } = await reader.read();
            if (done) break;
            if (offset + value.byteLength > size) return null;
            result.set(value, offset);
            offset += value.byteLength;
        }
        return offset === size && new DataView(result.buffer).getUint32(0) === 0x59425431 ? result : null;
    } finally {
        await reader.cancel();
    }
}

async function enqueue(request, inbox, id) {
    const size = Number(request.headers.get("Content-Length"));
    if (!Number.isSafeInteger(size) || size <= MIN_BYTES || size > MAX_BYTES) return status(413);
    const bytes = await readEnvelope(request, size);
    if (!bytes) return status(400);
    const digest = new Uint8Array(await crypto.subtle.digest("SHA-256", bytes));
    const sha256 = Array.from(digest, value => value.toString(16).padStart(2, "0")).join("");
    const receipt = await inbox.get(RECEIPT + id);
    if (receipt) return status(receipt === sha256 ? 200 : 409);
    const waiting = await inbox.getWithMetadata(PENDING + id, { type: "stream" });
    if (waiting.value) {
        await waiting.value.cancel();
        return status(waiting.metadata?.sha256 === sha256 ? 202 : 409);
    }
    await inbox.put(PENDING + id, bytes.buffer, { expirationTtl: 7 * DAY, metadata: { sha256, size } });
    return status(202);
}

async function importBatch(request, url, inbox, id) {
    if (request.method === "GET" && !id) {
        const list = await inbox.list({ prefix: PENDING, limit: 32, cursor: url.searchParams.get("cursor") || undefined });
        return Response.json({ batches: list.keys.map(key => key.name.slice(PENDING.length)),
            cursor: list.list_complete ? null : list.cursor }, { headers: PRIVATE });
    }
    if (request.method === "GET") {
        const { value, metadata } = await inbox.getWithMetadata(PENDING + id, { type: "stream" });
        if (!value || !metadata) return status(404);
        return new Response(value, { headers: { ...PRIVATE, "Content-Type": "application/octet-stream",
            "Content-Length": String(metadata.size), "X-Yboard-Batch-SHA256": metadata.sha256 } });
    }
    if (request.method !== "DELETE" || !id) return status(405);
    const digest = request.headers.get("X-Yboard-Batch-SHA256");
    if (!HASH.test(digest ?? "")) return status(400);
    const receipt = await inbox.get(RECEIPT + id);
    if (receipt && receipt !== digest) return status(409);
    // Unraid sends this only after the corresponding import transaction commits.
    if (!receipt) await inbox.put(RECEIPT + id, digest, { expirationTtl: 30 * DAY });
    await inbox.delete(PENDING + id);
    return status(204);
}

export async function draftSync(request, url, env, access, phone = false) {
    const id = url.pathname.slice(DRAFT_SYNC_ROOT.length);
    if (id && !BATCH_ID.test(id)) return status(404);
    const inbox = env.TRAINING_INBOX;
    if (!inbox) return status(503);
    if (phone) {
        if (request.method !== "PUT" || !id) return status(405);
        if (!(await verifiedOwner(access, env))) return status(401);
        return enqueue(request, inbox, id);
    }
    if (!hasBearerKey(request, env.TRAINING_IMPORT_KEY)) return status(401);
    return importBatch(request, url, inbox, id);
}
