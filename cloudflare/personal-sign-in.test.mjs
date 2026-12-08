import assert from "node:assert/strict";
import { test } from "node:test";
import worker from "./download.mjs";

const owner = "owner@example.com";
const audience = "yboard-access-audience";
const root = "https://yboard-model.yoavmor.com/personal-model/v1/";
const manifest = { sha256: "a".repeat(64), bytes: 256 };
const env = {
    PERSONAL_ACCESS_AUDIENCE: audience, PERSONAL_ACCESS_EMAIL: owner,
    PERSONAL_DOWNLOAD_KEY: "D".repeat(43), PERSONAL_PUBLISH_KEY: "P".repeat(43),
    PERSONAL_MODELS: {
        async getWithMetadata() { return { value: new Blob([new Uint8Array(256)]).stream(), metadata: manifest }; },
    },
};
const identity = (email, aud = audience) => ({ access: { aud, async getIdentity() { return { email }; } } });
const send = (path, context, { headers, method = "GET" } = {}) =>
    worker.fetch(new Request(root + path, { headers, method }), env, context);

test("the protected host authorizes only Cloudflare's identity for the expected owner and audience", async () => {
    assert.equal((await send("manifest.json")).status, 401);
    assert.equal((await send("manifest.json", identity("other@example.com"))).status, 401);
    assert.equal((await send("manifest.json", identity(owner, "other-app"))).status, 401);
    assert.equal((await send("manifest.json", identity(undefined))).status, 401);
    assert.equal((await send("manifest.json", undefined, {
        headers: { "Cf-Access-Authenticated-User-Email": owner, Authorization: `Bearer ${env.PERSONAL_DOWNLOAD_KEY}` },
    })).status, 401);

    const authorized = identity(owner);
    const metadata = await send("manifest.json", authorized);
    assert.equal(metadata.status, 200);
    assert.deepEqual(await metadata.json(), manifest);
    const path = `${manifest.sha256}.gguf`;
    const model = await send(path, authorized);
    assert.equal(model.headers.get("Cache-Control"), "private, no-store");
    assert.equal((await model.arrayBuffer()).byteLength, 256);
    assert.equal((await send(path, authorized, {
        headers: { Authorization: `Bearer ${env.PERSONAL_PUBLISH_KEY}` }, method: "PUT",
    })).status, 405);
});
