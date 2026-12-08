import assert from "node:assert/strict";
import { test } from "node:test";
import worker from "./download.mjs";

test("encrypted drafts stay private, retry safely, and leave only a receipt after import", async () => {
    const stored = new Map();
    const env = {
        PERSONAL_ACCESS_EMAIL: "owner@example.com", PERSONAL_ACCESS_AUDIENCE: "app",
        TRAINING_IMPORT_KEY: "I".repeat(43), PERSONAL_PUBLISH_KEY: "P".repeat(43),
        TRAINING_INBOX: {
            async get(name) { return stored.get(name)?.value ?? null; },
            async getWithMetadata(name) {
                const item = stored.get(name);
                return item ? { value: new Blob([item.value]).stream(), metadata: item.metadata } : { value: null };
            },
            async put(name, value, options) {
                assert.ok(options.expirationTtl > 0);
                stored.set(name, { value, metadata: options.metadata });
            },
            async delete(name) { stored.delete(name); },
            async list({ prefix }) {
                return { keys: [...stored.keys()].filter(name => name.startsWith(prefix)).map(name => ({ name })), list_complete: true };
            },
        },
    };
    const id = "ab15c008-d247-4460-99fd-edb58f74013c";
    const access = { access: { aud: "app", async getIdentity() { return { email: "owner@example.com" }; } } };
    const phone = new URL(`/draft-sync/v1/${id}`, "https://yboard-model.yoavmor.com");
    const inbox = new URL("/draft-sync/v1/", "https://yboard.yoavmor.com");
    const importHeaders = { Authorization: `Bearer ${env.TRAINING_IMPORT_KEY}` };
    const envelope = Buffer.alloc(500);
    envelope.write("YBT1");
    const put = (context, bytes = envelope) => worker.fetch(new Request(phone, {
        method: "PUT", headers: { "Content-Length": String(bytes.length) }, body: bytes,
    }), env, context);

    assert.equal((await put()).status, 401);
    assert.equal((await put(access, Buffer.alloc(500))).status, 400);
    assert.equal((await put(access)).status, 202);
    assert.equal((await put(access)).status, 202);
    assert.equal((await worker.fetch(new Request(phone), env, access)).status, 405);
    assert.equal((await worker.fetch(new Request(inbox), env)).status, 401);
    assert.equal((await worker.fetch(new Request(inbox, {
        headers: { Authorization: `Bearer ${env.PERSONAL_PUBLISH_KEY}` },
    }), env)).status, 401);
    assert.deepEqual(await (await worker.fetch(new Request(inbox, { headers: importHeaders }), env)).json(),
        { batches: [id], cursor: null });
    const item = new URL(id, inbox);
    const result = await worker.fetch(new Request(item, { headers: importHeaders }), env);
    const digest = result.headers.get("X-Yboard-Batch-SHA256");
    assert.deepEqual(Buffer.from(await result.arrayBuffer()), envelope);
    const ack = () => worker.fetch(new Request(item, { method: "DELETE",
        headers: { ...importHeaders, "X-Yboard-Batch-SHA256": digest } }), env);
    assert.equal((await ack()).status, 204);
    assert.equal((await ack()).status, 204);
    assert.equal((await put(access)).status, 200);
    assert.deepEqual([...stored.keys()], [`receipt/${id}`]);
});
